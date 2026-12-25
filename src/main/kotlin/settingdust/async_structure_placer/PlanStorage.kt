package settingdust.async_structure_placer

import com.google.common.hash.Hashing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.minecraft.core.registries.Registries
import net.minecraft.nbt.NbtAccounter
import net.minecraft.nbt.NbtIo
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.dimension.DimensionType
import net.minecraft.world.level.levelgen.structure.StructureStart
import net.minecraft.core.BlockPos
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext
import net.minecraft.world.level.storage.LevelResource
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.lang.ref.WeakReference

/** Only layouts consumed by world generation are durable. Predictions and misses are session-local. */
internal class PlanStorage(private val level: ServerLevel, scope: CoroutineScope) {
    private val log = org.slf4j.LoggerFactory.getLogger("async_structure_placer")
    private val context = StructurePieceSerializationContext.fromLevel(level)
    private val root = DimensionType.getStorageFolder(level.dimension(), level.server.getWorldPath(LevelResource.ROOT))
        .resolve("async_structure_placer/v2")
        .resolve(Hashing.murmur3_128().hashLong(level.seed).toString())

    data class Origin(val id: ResourceLocation, val pos: ChunkPos)
    private data class Entry(val origin: Origin, val x0: Int, val z0: Int, val x1: Int, val z1: Int) {
        val name get() = "${origin.pos.x}.${origin.pos.z}.$x0.$z0.$x1.$z1.nbt"
        fun covers(p: ChunkPos) = p.x in x0..x1 && p.z in z0..z1
    }

    // Keep the same start while any chunk or plan still holds it, without retaining every layout.
    private class Saved(val path: Path, start: StructureStart?) {
        @Volatile var live = start?.let { WeakReference(it) }
            private set

        @Synchronized
        fun adopt(decoded: StructureStart): StructureStart =
            live?.get() ?: decoded.also { live = WeakReference(it) }
    }

    // Well-formed filenames keep the ordinary startup path free of layout deserialization.
    private class Index {
        val saved = ConcurrentHashMap<Origin, Saved>()
        val blocked = mutableSetOf<Origin>()
        val unidentified = mutableSetOf<ResourceLocation>()
        val savedSets = ConcurrentHashMap<ChunkPos, List<ResourceLocation>>()

        fun record(origin: Origin) {
            savedSets.compute(origin.pos) { _, ids ->
                when {
                    ids == null -> listOf(origin.id)
                    origin.id in ids -> ids
                    else -> ids + origin.id
                }
            }
        }
        private val regions = ConcurrentHashMap<Long, MutableSet<Entry>>()

        fun add(entry: Entry, path: Path, start: StructureStart? = null) {
            for (x in (entry.x0 shr 5)..(entry.x1 shr 5)) for (z in (entry.z0 shr 5)..(entry.z1 shr 5)) {
                regions.computeIfAbsent(ChunkPos.asLong(x, z)) { ConcurrentHashMap.newKeySet() }.add(entry)
            }
            saved[entry.origin] = Saved(path, start)
            record(entry.origin)
        }

        fun at(pos: ChunkPos) = regions[ChunkPos.asLong(pos.regionX, pos.regionZ)].orEmpty()
            .filter { it.covers(pos) }.map { it.origin }
            .sortedWith(compareBy({ it.id }, { it.pos.x }, { it.pos.z }))
    }

    private fun directory(id: ResourceLocation) =
        root.resolve(Hashing.murmur3_128().hashString(id.toString(), Charsets.UTF_8).toString())

    private fun parseEntry(id: ResourceLocation, file: Path): Entry? {
        val parts = file.fileName.toString().removeSuffix(".nbt").split('.')
        if (parts.size != 6) return null
        val n = parts.map { it.toIntOrNull() ?: return null }
        if (n[4].toLong() - n[2] !in 0L..4096L || n[5].toLong() - n[3] !in 0L..4096L) return null
        return Entry(Origin(id, ChunkPos(n[0], n[1])), n[2], n[3], n[4], n[5])
    }

    // Only malformed names require opening NBT during discovery. Never rewrite the evidence.
    private fun recoverEntry(id: ResourceLocation, file: Path, result: Index): Entry? {
        val parts = file.fileName.toString().removeSuffix(".nbt").split('.', limit = 3)
        val x = parts.first().toIntOrNull()
        val z = parts.getOrNull(1)?.toIntOrNull()
        var origin = if (x != null && z != null) Origin(id, ChunkPos(x, z)) else null
        try {
            val tag = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap())
            require(tag.contains("ChunkX", 3) && tag.contains("ChunkZ", 3))
            val saved = Origin(id, ChunkPos(tag.getInt("ChunkX"), tag.getInt("ChunkZ")))
            origin = saved
            val box = decode(tag, saved.pos).boundingBox
            val entry = Entry(saved, box.minX() shr 4, box.minZ() shr 4, box.maxX() shr 4, box.maxZ() shr 4)
            require(entry.x1.toLong() - entry.x0 in 0L..4096L && entry.z1.toLong() - entry.z0 in 0L..4096L)
            log.warn("[ASP] Recovered layout index from {} for {}", file, saved)
            return entry
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (origin != null) result.blocked.add(origin) else result.unidentified.add(id)
            log.warn("[ASP] Cannot recover {}. Blocking new layouts for {}", file, origin ?: id, error)
            return null
        }
    }

    private val index = scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
        val result = Index()
        if (Files.notExists(root)) return@async result
        val sets = level.registryAccess().registryOrThrow(Registries.STRUCTURE_SET).keySet().groupBy(::directory)
        Files.list(root).use { dirs ->
            dirs.forEach { dir ->
                val id = sets[dir]?.singleOrNull()
                if (id == null) {
                    sets[dir]?.let { result.unidentified.addAll(it) }
                    log.warn("[ASP] No unique registered structure set for {}", dir)
                    return@forEach
                }
                // Finish enumeration before indexing so a late I/O error cannot hide duplicates.
                val files = try {
                    Files.newDirectoryStream(dir, "*.nbt").use { it.toList() }
                } catch (error: Exception) {
                    if (error !is IOException && error !is DirectoryIteratorException) throw error
                    result.unidentified.add(id)
                    log.warn("[ASP] Cannot scan {}. Blocking new layouts for {} in {}", dir, id, level.dimension().location(), error)
                    return@forEach
                }
                val manifest = dir.resolve("set.txt")
                val declared = try { Files.readString(manifest) } catch (_: IOException) { null }
                if (declared != id.toString()) log.warn("[ASP] Invalid or missing {}. Using directory identity {}", manifest, id)
                for (file in files) {
                    val entry = parseEntry(id, file) ?: recoverEntry(id, file, result) ?: continue
                    if (result.saved.containsKey(entry.origin)) {
                        result.blocked.add(entry.origin)
                        log.warn("[ASP] Duplicate layouts for {}. Skipping both files", entry.origin)
                    } else result.add(entry, file)
                }
            }
        }
        result.blocked.forEach(result::record)
        result
    }

    suspend fun at(pos: ChunkPos) = index.await().at(pos)
    suspend fun savedSetsAt(pos: ChunkPos) = index.await().savedSets[pos].orEmpty()
    suspend fun unidentifiedSets(): Set<ResourceLocation> = index.await().unidentified

    suspend fun exists(id: ResourceLocation, pos: ChunkPos): Boolean {
        val entries = index.await()
        val origin = Origin(id, pos)
        return entries.saved.containsKey(origin) || origin in entries.blocked
    }

    private fun decode(tag: net.minecraft.nbt.CompoundTag, pos: ChunkPos): StructureStart {
        val start = requireNotNull(StructureStart.loadStaticStart(context, tag, level.seed))
        val children = tag.getList("Children", 10)
        require(start.isValid && start.chunkPos == pos && start.pieces.size == children.size)
        // Vanilla reconstructs pool bounds from the template, losing the expansion hack’s extra height.
        for ((i, piece) in start.pieces.withIndex()) {
            if (piece !is PoolElementStructurePiece) continue
            val bb = children.getCompound(i).getIntArray("BB")
            require(bb.size == 6)
            val box = piece.boundingBox
            require(box.minX() == bb[0] && box.minY() == bb[1] && box.minZ() == bb[2] &&
                box.maxX() == bb[3] && box.maxY() <= bb[4] && box.maxZ() == bb[5])
            if (box.maxY() < bb[4]) box.encapsulate(BlockPos(bb[3], bb[4], bb[5]))
        }
        return start
    }

    // Only a missing file permits a fresh layout. Keep read failures distinct from generation misses.
    suspend fun load(id: ResourceLocation, pos: ChunkPos): PlanResult? {
        val entries = index.await()
        val origin = Origin(id, pos)
        if (origin in entries.blocked) return PlanResult(StructureStart.INVALID_START, id)
        val saved = entries.saved[origin] ?: return if (id in entries.unidentified)
            PlanResult(StructureStart.INVALID_START, id) else null
        saved.live?.get()?.let { return PlanResult(it, blockedSet = id) }
        val path = saved.path
        return try {
            val tag = withContext(Dispatchers.IO) { NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap()) }
            val start = saved.adopt(decode(tag, pos).indexed())
            // Vanilla cannot recognize an old start once it leaves the current set.
            PlanResult(start, blockedSet = id)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            log.warn("[ASP] Skipping unreadable saved layout dimension={} set={} origin={} path={}",
                level.dimension().location(), id, pos, path, error)
            PlanResult(StructureStart.INVALID_START, id)
        }
    }

    private val locks = Array(32) { Mutex() }

    // A different catalog can win between computation and publication, even for a cached miss.
    suspend fun resolve(id: ResourceLocation, pos: ChunkPos, plan: PlanResult, consume: Boolean): PlanResult {
        val start = plan.start
        val origin = Origin(id, pos)
        val entries = index.await()
        if (!consume || !start.isValid || entries.saved.containsKey(origin)) return load(id, pos) ?: plan
        return locks[id.hashCode() and 31].withLock {
            load(id, pos)?.let { return@withLock it }
            val box = start.boundingBox
            val entry = Entry(origin, box.minX() shr 4, box.minZ() shr 4, box.maxX() shr 4, box.maxZ() shr 4)
            withContext(Dispatchers.IO) {
                val dir = directory(id)
                Files.createDirectories(dir)
                val manifest = dir.resolve("set.txt")
                if (!Files.exists(manifest)) publish(manifest) { Files.writeString(it, id.toString()) }
                val path = dir.resolve(entry.name)
                publish(path) { NbtIo.writeCompressed(start.createTag(context, start.chunkPos), it) }
                entries.add(entry, path, start)
            }
            plan
        }
    }

    private fun publish(path: Path, write: (Path) -> Unit) {
        val temp = Files.createTempFile(path.parent, "plan-", ".tmp")
        try {
            write(temp)
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
