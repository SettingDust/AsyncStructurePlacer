package settingdust.async_structure_placer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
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
    private val storage = PlanStorage(level)
    private val dimension = level.dimension().location()
    private val generated = AtomicLong()
    private val restored = AtomicLong()
    private val rejected = AtomicLong()
    private val remoteViews = AtomicLong()
    private val reused = AtomicLong()

    private data class Key(val id: ResourceLocation, val pos: ChunkPos)

    private val cache = PlanCache<Key, StructureStart>(Dispatchers.Default.limitedParallelism(2), 256)

    private val predictions = Predictions<Key, Iterator<() -> StructureStart>>(
        cache.scope, cache::contains,
        check = { key ->
            if (storage.exists(key.id, key.pos)) null else {
                val group = predictedGroups.getValue(key.id)
                // hasNext runs the weighted selection up to the first yield, never the layout.
                candidates(group.set, key.pos, split = true).also { it.hasNext() }
            }
        },
        expand = { request(predictedGroups.getValue(it.id), it.pos) },
        failed = { key, error -> log.warn("[ASP] prediction failed dimension={} key={}", dimension, key, error) }
    )

    private val predictedGroups by lazy {
        groups.filter { group ->
            group.radius > 8 && group.set.structures().all { it.structure().value().javaClass == JigsawStructure::class.java }
        }.associateBy { it.id }
    }

    private var previous = emptySet<ChunkPos>()
    private var previousSpeed = 1

    fun isPrepared(id: ResourceLocation, pos: ChunkPos) = predictions.prepared(Key(id, pos))

    // Only immutable positions cross from the server tick to the planner.
    @JvmOverloads
    fun predict(players: Set<ChunkPos>, speed: Int = 1) {
        if (players == previous && speed == previousSpeed) return
        previousSpeed = speed
        previous = players.toSet()
        val snapshot = previous
        predictions.update {
            val distances = mutableMapOf<Key, Int>()
            for (group in predictedGroups.values) {
                val placement = group.placement
                val lead = group.lead(speed)
                val radius = maxOf(64, group.radius + lead + minOf(placement.spacing(), 32))
                for (player in snapshot) {
                    cells(player.x, player.z, radius, placement.spacing()) { x, z ->
                        val pos = placement.getPotentialStructureChunk(state.levelSeed, x, z)
                        val distance = player.getChessboardDistance(pos)
                        if (distance <= radius && placement.isStructureChunk(state, pos.x, pos.z)) {
                            distances.merge(Key(group.id, pos), distance - group.radius - lead, ::minOf)
                        }
                    }
                }
            }
            distances.entries.sortedBy { it.value }.take(64).associate { it.key to (it.value <= 0) }
        }
    }

    private data class Group(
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

    private val groups by lazy {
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
    }

    private fun request(group: Group, pos: ChunkPos) = cache.request(Key(group.id, pos)) {
        val begin = System.nanoTime()
        var fromDisk = false
        try {
            val start = if (group.radius == 0) generate(group, pos) else {
                fromDisk = true
                storage.resolve(group.id, pos) {
                    fromDisk = false
                    generate(group, pos)
                }
            }
            if (group.radius > 0 && start.isValid) {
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
        val prepared = predictions.take(Key(group.id, pos))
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
        val tasks = groups.mapNotNull { group ->
            if (group.set.structures().any { chunk.getStartForStructure(it.structure().value())?.isValid == true }) null
            else if (group.placement.isStructureChunk(state, pos.x, pos.z)) request(group, pos)
            else null
        }
        return cache.collect(tasks) { it }
    }

    fun prepareView(chunk: ChunkAccess): CompletableFuture<List<StructureStart>> {
        val target = chunk.pos
        val tasks = mutableListOf<Deferred<StructureStart>>()
        for (group in groups) {
            if (group.radius <= 8) continue
            val placement = group.placement
            cells(target.x, target.z, group.radius, placement.spacing()) { x, z ->
                val pos = placement.getPotentialStructureChunk(state.levelSeed, x, z)
                if (target.getChessboardDistance(pos) in 9..group.radius &&
                    placement.isStructureChunk(state, pos.x, pos.z)
                ) {
                    tasks += request(group, pos)
                }
            }
        }
        return cache.collect(tasks) { results ->
            results.filter {
                it.isValid && it.boundingBox.intersects(
                    target.minBlockX, target.minBlockZ, target.maxBlockX, target.maxBlockZ
                )
            }.also { matches ->
                if (matches.isNotEmpty()) {
                    val count = remoteViews.incrementAndGet()
                    if (count == 1L || count % 256 == 0L) {
                        for (start in matches) {
                            log.info(
                                "[ASP] remote view dimension={} target={} origin={} structure={} distanceChunks={} views={}",
                                dimension,
                                target,
                                start.chunkPos,
                                structureId(start),
                                target.getChessboardDistance(start.chunkPos),
                                count
                            )
                        }
                    }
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
