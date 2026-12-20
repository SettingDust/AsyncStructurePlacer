package settingdust.async_structure_placer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.future.future
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.levelgen.LegacyRandomSource
import net.minecraft.world.level.levelgen.WorldgenRandom
import net.minecraft.world.level.levelgen.structure.StructureSet
import net.minecraft.world.level.levelgen.structure.StructureStart
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement
import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicLong

interface PlanOwner {
    fun aspPlans(): WorldPlans
}

interface LocalView {
    fun aspSetStarts(starts: List<StructureStart>)
    fun aspStarts(): List<StructureStart>
}

class WorldPlans(private val level: ServerLevel) : AutoCloseable {
    companion object {
        private val log = LoggerFactory.getLogger("async_structure_placer")

        init {
            // Vanilla exposes its rotation map before filling it. Warm it once
            // under the JVM class initialization lock before workers can run.
            com.mojang.math.OctahedralGroup.values().forEach { it.rotate(net.minecraft.core.Direction.UP) }
        }
    }

    private val state = level.chunkSource.generatorState
    private val generator = level.chunkSource.generator
    private val dimension = level.dimension().location()
    private val generated = AtomicLong()
    private val restored = AtomicLong()
    private val rejected = AtomicLong()
    private val remoteViews = AtomicLong()
    private val reused = AtomicLong()

    // Group identity isolates queued checks and cached misses across a resource reload.
    private data class Key(val group: Group, val pos: ChunkPos) {
        val id get() = group.id
    }

    private val cache = PlanCache<Key, StructureStart>(
        dispatcher = Dispatchers.Default.limitedParallelism(2),
        predictionDispatcher = Dispatchers.Default.limitedParallelism(1),
        capacity = 256
    )
    // Keep chunk orchestration responsive while both layout slots are computing.
    private val queries = Dispatchers.Default.limitedParallelism(2)
    private val storage = PlanStorage(level, cache.scope)

    private val predictions = Predictions<Key, Iterator<() -> StructureStart>>(
        cache,
        check = { key ->
            if (storage.exists(key.id, key.pos)) null else {
                val group = key.group
                // hasNext runs the weighted selection up to the first yield, never the layout.
                candidates(group.set, key.pos, split = true).also { it.hasNext() }
            }
        },
        expand = { request(it.group, it.pos, demand = false) },
        failed = { key, error -> log.warn("[ASP] prediction failed dimension={} key={}", dimension, key, error) }
    )

    private val predictedGroups get() = catalog.predicted
    private inner class Catalog {
        val groups by lazy { analyzeGroups() }
        val byId by lazy { groups.associateBy { it.id } }
        val predicted by lazy {
            groups.filter { group ->
                group.radius > 8 && group.set.structures().all { it.structure().value().javaClass == JigsawStructure::class.java }
            }.associateBy { it.id }
        }
    }
    @Volatile private var catalog = Catalog()
    private val groups get() = catalog.groups

    fun invalidatePredictions() {
        catalog = Catalog()
        previous = emptyMap()
        predictions.update { emptyMap() }
    }

    @Volatile private var previous = emptyMap<ChunkPos, Int>()

    fun isPrepared(id: ResourceLocation, pos: ChunkPos) = predictedGroups[id]?.let {
        predictions.prepared(Key(it, pos))
    } ?: false

    fun isReady(id: ResourceLocation, pos: ChunkPos) = predictedGroups[id]?.let {
        cache.ready(Key(it, pos))
    } ?: false

    @JvmOverloads
    fun predict(players: Set<ChunkPos>, speed: Int = 1) = predict(players.associateWith { speed })

    fun predict(players: Map<ChunkPos, Int>) {
        if (players == previous) return
        val snapshot = players.toMap()
        previous = snapshot
        predictions.update { targets(snapshot) }
    }

    // Give each distinct player position a turn before taking a second candidate.
    private fun targets(players: Map<ChunkPos, Int>): Map<Key, Boolean> {
        val eligible = predictedGroups.values
        val queues = players.map { (player, speed) ->
            val distances = mutableMapOf<Key, Int>()
            for (group in eligible) {
                val placement = group.placement
                val lead = group.lead(speed.coerceIn(1, 8))
                val radius = maxOf(64, group.radius + lead + minOf(placement.spacing(), 32))
                cells(player.x, player.z, radius, placement.spacing()) { x, z ->
                    val pos = placement.getPotentialStructureChunk(state.levelSeed, x, z)
                    val distance = player.getChessboardDistance(pos)
                    if (distance <= radius && placement.isStructureChunk(state, pos.x, pos.z)) {
                        distances[Key(group, pos)] = distance - group.radius - lead
                    }
                }
            }
            distances.entries.sortedBy { it.value }.take(64).iterator()
        }
        val result = linkedMapOf<Key, Boolean>()
        while (result.size < 64 && queues.any { it.hasNext() }) {
            for (queue in queues) {
                while (queue.hasNext()) {
                    val (key, distance) = queue.next()
                    val old = result.putIfAbsent(key, distance <= 0)
                    if (old == null) break
                    if (distance <= 0) result[key] = true
                }
                if (result.size == 64) break
            }
        }
        return result
    }

    private class Group(
        val id: ResourceLocation, val set: StructureSet,
        val placement: RandomSpreadStructurePlacement, val profiles: List<StructureProfile>
    ) {
        val radius = profiles.maxOf { it.radius }.takeIf { it > 8 } ?: 0
        private val baseline = profiles.maxOf { minOf(it.depth, Math.ceilDiv(it.distance, 16)) }.coerceIn(4, 32)
        private val layoutMillis = AtomicLong()

        fun record(millis: Long) {
            // React to expensive layouts immediately, decay gradually for mixed structure sets.
            layoutMillis.updateAndGet { maxOf(millis, it * 7 / 8) }
        }

        fun lead(speed: Int): Int {
            val travel = Math.ceilDiv(layoutMillis.get() * speed, 1000L) + 4
            return maxOf(baseline, travel.coerceAtMost(64).toInt())
        }
    }

    private fun analyzeGroups() =
        state.possibleStructureSets().mapNotNull { holder ->
            val id = holder.unwrapKey().orElse(null)?.location() ?: return@mapNotNull null
            val set = holder.value()
            val placement = set.placement() as? RandomSpreadStructurePlacement ?: return@mapNotNull null
            val profiles = set.structures().map { entry ->
                val structure = entry.structure().value()
                val range = structure as? JigsawRange ?: return@mapNotNull null
                StructureProfile.analyze(level, structure, range)
            }
            Group(id, set, placement, profiles)
        }.also { sets ->
            log.info("[ASP] planner active dimension={} sets={}", dimension, sets.size)
            for (group in sets) {
                val ranges = group.set.structures().zip(group.profiles).joinToString { (entry, profile) ->
                    "${entry.structure().unwrapKey().orElse(null)?.location()}=$profile"
                }
                log.info(
                    "[ASP] dimension={} set={} searchChunks={} spacing={} separation={} profiles=[{}]",
                    dimension, group.id, group.radius, group.placement.spacing(), group.placement.separation(), ranges
                )
            }
        }

    private fun request(group: Group, pos: ChunkPos, demand: Boolean = true) = cache.request(Key(group, pos), demand) {
        val begin = System.nanoTime()
        try {
            val saved = storage.load(group.id, pos)
            val fromDisk = saved != null
            val start = saved ?: generate(group, pos)
            if ((fromDisk || group.radius > 0) && start.isValid) {
                // StructureStart is final until the runtime mixin adds IndexedStart.
                @Suppress("CAST_NEVER_SUCCEEDS")
                PieceIndex.build(start.pieces)?.let { (start as IndexedStart).aspSetPieceIndex(it) }
            }
            val elapsed = (System.nanoTime() - begin) / 1_000_000
            val source = if (fromDisk) "disk" else "generated"
            if (start.isValid) {
                val count = (if (fromDisk) restored else generated).incrementAndGet()
                if (group.radius > 0 || count == 1L) {
                    log.info(
                        "[ASP] plan source={} dimension={} set={} origin={} structure={} pieces={} elapsedMs={}",
                        source, dimension, group.id, pos, structureId(start), start.pieces.size, elapsed
                    )
                }
            } else {
                rejected.incrementAndGet()
            }
            start
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            log.error("[ASP] plan failed dimension=$dimension set=${group.id} origin=$pos", error)
            throw error
        }
    }

    private fun structureId(start: StructureStart) =
        level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE)
            .getKey(start.structure)

    // The iterator owns the weighted draw and each stub owns its mutable placement RNG.
    // Only the winning cache computation may consume the iterator, once, in order.
    private fun candidates(set: StructureSet, pos: ChunkPos, split: Boolean) = sequence<() -> StructureStart> {
        val entries = set.structures().toMutableList()
        val random = WorldgenRandom(LegacyRandomSource(0))
        random.setLargeFeatureSeed(state.levelSeed, pos.x, pos.z)
        while (entries.isNotEmpty()) {
            var ticket = random.nextInt(entries.sumOf { it.weight() })
            val index = entries.indexOfFirst { ticket -= it.weight(); ticket < 0 }
            val structure = entries.removeAt(index).structure().value()
            if (!split || structure.javaClass != JigsawStructure::class.java) {
                yield {
                    structure.generate(
                        level.registryAccess(), generator, generator.biomeSource, state.randomState(),
                        level.structureManager, state.levelSeed, pos, 0, level, structure.biomes()::contains
                    )
                }
                continue
            }
            val context = Structure.GenerationContext(
                level.registryAccess(), generator, generator.biomeSource, state.randomState(),
                level.structureManager, state.levelSeed, pos, level, structure.biomes()::contains
            )
            val stub = structure.findValidGenerationPoint(context).orElse(null) ?: continue
            yield { StructureStart(structure, pos, 0, stub.piecesBuilder.build()) }
        }
    }.iterator()

    private suspend fun generate(group: Group, pos: ChunkPos): StructureStart {
        val begin = System.nanoTime()
        val prepared = predictions.take(Key(group, pos))
        if (prepared != null) reused.incrementAndGet()
        val attempts = prepared ?: candidates(group.set, pos, split = false)
        for (expand in attempts) {
            currentCoroutineContext().ensureActive()
            val start = expand()
            if (start.isValid) {
                group.record((System.nanoTime() - begin) / 1_000_000)
                start.boundingBox // populate the lazy bounds before sharing
                return start
            }
        }
        return StructureStart.INVALID_START
    }

    fun prepareStarts(chunk: ChunkAccess): CompletableFuture<List<StructureStart>> {
        val pos = chunk.pos
        val existing = chunk.allStarts.values.filter { it.isValid }.map { it.structure }.toSet()
        return cache.scope.future(queries) {
            groups.mapNotNull { group ->
                if (group.set.structures().any { it.structure().value() in existing }) return@mapNotNull null
                // A saved start still owns its origin after a datapack shrinks the set.
                val extended = group.radius > 8 && group.placement.isStructureChunk(state, pos.x, pos.z)
                if (!extended && !storage.exists(group.id, pos)) return@mapNotNull null
                async {
                    request(group, pos).await().also { if (group.radius > 0) storage.pin(group.id, it) }
                }
            }.awaitAll()
        }
    }

    fun prepareView(chunk: ChunkAccess) = view(chunk.pos, discover = true)
    fun restoreView(chunk: ChunkAccess) = view(chunk.pos, discover = false)

    private fun view(target: ChunkPos, discover: Boolean): CompletableFuture<List<StructureStart>> = cache.scope.future(queries) {
        val snapshot = catalog
        val candidates = linkedSetOf<Key>()
        for (origin in storage.at(target)) {
            if (target.getChessboardDistance(origin.pos) <= 8) continue
            val group = snapshot.byId[origin.id] ?: continue
            candidates.add(Key(group, origin.pos))
        }
        if (discover) for (group in snapshot.groups) {
            if (group.radius <= 8) continue
            val placement = group.placement
            cells(target.x, target.z, group.radius, placement.spacing()) { x, z ->
                val pos = placement.getPotentialStructureChunk(state.levelSeed, x, z)
                if (target.getChessboardDistance(pos) in 9..group.radius &&
                    placement.isStructureChunk(state, pos.x, pos.z)
                ) candidates.add(Key(group, pos))
            }
        }
        candidates.map { key ->
            async {
                val start = request(key.group, key.pos).await()
                if (!start.isValid || !start.boundingBox.intersects(
                        target.minBlockX, target.minBlockZ, target.maxBlockX, target.maxBlockZ
                    )) return@async null
                if (discover) storage.pin(key.id, start)
                start
            }
        }.awaitAll().filterNotNull().also { matches ->
            if (matches.isNotEmpty()) {
                val count = remoteViews.incrementAndGet()
                if (count == 1L || count % 256 == 0L) {
                    log.info("[ASP] remote view dimension={} target={} matches={} views={}", dimension, target, matches.size, count)
                }
            }
        }
    }

    override fun close() {
        cache.close()
        predictions.close()
        log.info(
            "[ASP] closing dimension={} generated={} restored={} invalid={} remoteViews={} predictionsReused={}",
            dimension, generated, restored, rejected, remoteViews, reused
        )
    }
}
