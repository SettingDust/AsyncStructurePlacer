package settingdust.async_structure_placer

import com.google.common.hash.Hashing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.minecraft.nbt.NbtAccounter
import net.minecraft.nbt.NbtIo
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.dimension.DimensionType
import net.minecraft.world.level.levelgen.structure.StructureStart
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext
import net.minecraft.world.level.storage.LevelResource
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/** Only layouts consumed by world generation are durable. Predictions and misses are session-local. */
internal class PlanStorage(private val level: ServerLevel, scope: CoroutineScope) {
    private val context = StructurePieceSerializationContext.fromLevel(level)
    private val root = DimensionType.getStorageFolder(level.dimension(), level.server.getWorldPath(LevelResource.ROOT))
        .resolve("async_structure_placer/v2")
        .resolve(Hashing.murmur3_128().hashLong(level.seed).toString())

    data class Origin(val id: ResourceLocation, val pos: ChunkPos)
    private data class Entry(val origin: Origin, val x0: Int, val z0: Int, val x1: Int, val z1: Int) {
        val name get() = "${origin.pos.x}.${origin.pos.z}.$x0.$z0.$x1.$z1.nbt"
        fun covers(p: ChunkPos) = p.x in x0..x1 && p.z in z0..z1
    }

    // Bounds live in the filename so reopening a dimension never deserializes every layout.
    private class Index {
        val paths = ConcurrentHashMap<Origin, Path>()
        private val regions = ConcurrentHashMap<Long, MutableSet<Entry>>()

        fun add(entry: Entry, path: Path) {
            for (x in (entry.x0 shr 5)..(entry.x1 shr 5)) for (z in (entry.z0 shr 5)..(entry.z1 shr 5)) {
                regions.computeIfAbsent(ChunkPos.asLong(x, z)) { ConcurrentHashMap.newKeySet() }.add(entry)
            }
            paths[entry.origin] = path
        }

        fun at(pos: ChunkPos) = regions[ChunkPos.asLong(pos.regionX, pos.regionZ)].orEmpty()
            .filter { it.covers(pos) }.map { it.origin }
            .sortedWith(compareBy({ it.id }, { it.pos.x }, { it.pos.z }))
    }

    private val index = scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
        val result = Index()
        if (Files.isDirectory(root)) Files.list(root).use { dirs ->
            dirs.filter { Files.isRegularFile(it.resolve("set.txt")) }.forEach { dir ->
                val id = ResourceLocation.parse(Files.readString(dir.resolve("set.txt")))
                Files.newDirectoryStream(dir, "*.nbt").use { files ->
                    for (file in files) {
                        val n = file.fileName.toString().removeSuffix(".nbt").split('.').map(String::toInt)
                        require(n.size == 6) { "Malformed layout path: $file" }
                        val origin = Origin(id, ChunkPos(n[0], n[1]))
                        result.add(Entry(origin, n[2], n[3], n[4], n[5]), file)
                    }
                }
            }
        }
        result
    }

    suspend fun at(pos: ChunkPos) = index.await().at(pos)
    suspend fun exists(id: ResourceLocation, pos: ChunkPos) = index.await().paths.containsKey(Origin(id, pos))

    suspend fun load(id: ResourceLocation, pos: ChunkPos): StructureStart? {
        val path = index.await().paths[Origin(id, pos)] ?: return null
        val tag = withContext(Dispatchers.IO) { NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap()) }
        return checkNotNull(StructureStart.loadStaticStart(context, tag, level.seed)) { "Invalid layout $path" }
    }

    private val locks = Array(32) { Mutex() }

    suspend fun pin(id: ResourceLocation, start: StructureStart) {
        if (!start.isValid) return
        val origin = Origin(id, start.chunkPos)
        val entries = index.await()
        if (entries.paths.containsKey(origin)) return
        locks[id.hashCode() and 31].withLock {
            if (entries.paths.containsKey(origin)) return
            val box = start.boundingBox
            val entry = Entry(origin, box.minX() shr 4, box.minZ() shr 4, box.maxX() shr 4, box.maxZ() shr 4)
            withContext(Dispatchers.IO) {
                val dir = root.resolve(Hashing.murmur3_128().hashString(id.toString(), Charsets.UTF_8).toString())
                Files.createDirectories(dir)
                val manifest = dir.resolve("set.txt")
                if (!Files.exists(manifest)) publish(manifest) { Files.writeString(it, id.toString()) }
                val path = dir.resolve(entry.name)
                publish(path) { NbtIo.writeCompressed(start.createTag(context, start.chunkPos), it) }
                entries.add(entry, path)
            }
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
