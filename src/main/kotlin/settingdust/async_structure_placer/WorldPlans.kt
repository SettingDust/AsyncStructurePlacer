package settingdust.async_structure_placer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.future.future
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure
import net.minecraft.resources.ResourceLocation
import net.minecraft.core.registries.Registries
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
import java.util.concurrent.Executor
import java.util.function.Function

interface PlanOwner {
    fun aspPlans(): WorldPlans
}

interface TemplateVersion {
    fun aspTemplateVersion(): Any
}

class RemoteView(origins: List<Origin>, starts: List<StructureStart>) {
    val origins = java.util.List.copyOf(origins)
    val starts = java.util.List.copyOf(starts)

    companion object {
        @JvmField val EMPTY = RemoteView(emptyList(), emptyList())
    }
}

interface LocalView {
    fun aspSetView(view: RemoteView)
    fun aspView(): RemoteView
    fun aspStarts(): List<StructureStart>
}

/** Per-origin exclusions for vanilla createStructures, never serialized as starts. */
interface OriginFilter {
    fun aspBlockSets(ids: Set<ResourceLocation>)
    fun aspBlockedSets(): Set<ResourceLocation>
}

// Any indexed save or completed rejection owns the set. A failed prediction leaves it to vanilla.
internal data class PlanResult(val start: StructureStart, val blockedSet: ResourceLocation? = null)

@Suppress("CAST_NEVER_SUCCEEDS") // IndexedStart is added by Mixin.
internal fun StructureStart.indexed() = apply {
    PieceIndex.build(pieces)?.let { (this as IndexedStart).aspSetPieceIndex(it) }
}

class WorldPlans(private val level: ServerLevel) : AutoCloseable {
    companion object {
        private const val PLANNING_RADIUS = 64
        private const val MAX_TARGETS = 64
        private const val FALLBACK_CHECKS_PER_SET = 4096
        private const val RETENTION_MARGIN = 8
        private val log = LoggerFactory.getLogger("async_structure_placer")

        init {
            // Vanilla exposes its rotation map before filling it. Warm it once
            // under the JVM class initialization lock before workers can run.
            com.mojang.math.OctahedralGroup.values().forEach { it.rotate(net.minecraft.core.Direction.UP) }
        }
    }

    private val state = level.chunkSource.generatorState
    private val origins = CandidateOrigins(state)
    private val generator = level.chunkSource.generator
    private val dimension = level.dimension().location()

    // Group identity isolates pending plans and cached misses across a resource reload.
    private data class Key(val group: Group, val pos: ChunkPos) {
        val id get() = group.id
    }

    private val cache = PlanCache<Key, PlanResult>(
        dispatcher = Dispatchers.Default.limitedParallelism(2),
        predictionDispatcher = Dispatchers.Default.limitedParallelism(PREDICTION_PARALLELISM),
        capacity = 256
    )
    // Keep chunk orchestration responsive while both layout slots are computing.
    private val queries = Dispatchers.Default.limitedParallelism(2)
    private val storage = PlanStorage(level, cache.scope)
    private val lifecycle = StageLifecycle { cache.close() }

    private val predictions = Predictions<Key>(
        cache,
        coordinator = queries,
        expand = { request(it.group, it.pos, demand = false) },
        failed = { key, error -> log.warn("[ASP] prediction failed dimension={} key={}", dimension, key, error) }
    )

    private val predictedGroups get() = catalog.predicted
    private inner class Catalog {
        private val analysis = lazy { analyzeGroups() }
        val groups by analysis
        val ready get() = analysis.isInitialized()
        private val byId by lazy { groups.associateBy { it.id } }
        // Storage already resolved these IDs against the registry, independently of placement.
        private val restored = java.util.concurrent.ConcurrentHashMap<ResourceLocation, Group>()
        fun savedGroup(id: ResourceLocation) = byId[id] ?: restored.computeIfAbsent(id) {
            val set = level.registryAccess().registryOrThrow(Registries.STRUCTURE_SET).getOptional(it).orElseThrow()
            Group(it, set, null, emptyList(), canPredict = false)
        }

        fun atOrigin(saved: List<ResourceLocation>): List<Group> {
            if (saved.isEmpty()) return groups
            val extra = saved.filterNot { it in byId }.map(::savedGroup)
            return if (extra.isEmpty()) groups else groups + extra
        }
        val predicted by lazy { groups.filter { it.canPredict }.associateBy { it.id } }
    }
    @Volatile private var catalog = Catalog()

    @Synchronized
    fun invalidatePredictions() {
        synchronized(cache) {
            catalog = Catalog()
            cache.invalidateStarts()
        }
        previous = emptySet()
        predictions.update({ false }) { emptySet() }
    }

    @Volatile private var previous = emptySet<ChunkPos>()

    fun isReady(id: ResourceLocation, pos: ChunkPos) = predictedGroups[id]?.let {
        cache.ready(Key(it, pos))
    } ?: false

    @Synchronized
    fun predict(players: Set<ChunkPos>) {
        if (!lifecycle.open || players == previous) return
        val snapshot = players.toSet()
        previous = snapshot
        predictions.update(keep = { key ->
            val limit = key.group.radius + PLANNING_RADIUS + RETENTION_MARGIN
            snapshot.any { it.getChessboardDistance(key.pos) <= limit }
        }) { targets(snapshot) }
    }

    private fun rankedTargets(player: ChunkPos, eligible: Collection<Group>): Iterator<Key> {
        val distances = mutableMapOf<Key, Int>()
        for (group in eligible) {
            val placement = group.placement ?: continue
            try {
                origins.forEach(placement, player, group.radius + PLANNING_RADIUS,
                    fallbackBudget = FALLBACK_CHECKS_PER_SET) { pos, distance ->
                    distances[Key(group, pos)] = distance - group.radius
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // A placement can fail after emitting candidates. Keep only complete scans.
                distances.keys.removeIf { it.group === group }
                log.warn("[ASP] Failed to enumerate predictions set={} dimension={} center={}",
                    group.id, dimension, player, error)
            }
        }
        return distances.entries.sortedBy { it.value }.take(MAX_TARGETS).map { it.key }.iterator()
    }

    // Give each distinct player position a turn before taking a second candidate.
    private fun targets(players: Set<ChunkPos>): Set<Key> {
        val eligible = predictedGroups.values
        val queues = players.map { rankedTargets(it, eligible) }
        val result = linkedSetOf<Key>()
        while (result.size < MAX_TARGETS && queues.any { it.hasNext() }) {
            for (queue in queues) {
                while (queue.hasNext()) if (result.add(queue.next())) break
                if (result.size == MAX_TARGETS) break
            }
        }
        return result
    }

    private class Group(
        val id: ResourceLocation, val set: StructureSet,
        val placement: RandomSpreadStructurePlacement?, profiles: List<StructureProfile>,
        val canPredict: Boolean
    ) {
        val radius = profiles.maxOfOrNull { it.radius } ?: 0
        val requiresExtendedReferences = radius > 8
    }

    private fun analyzeGroups() =
        state.possibleStructureSets().mapNotNull { holder ->
            val id = holder.unwrapKey().orElse(null)?.location() ?: return@mapNotNull null
            val set = holder.value()
            val placement = set.placement() as? RandomSpreadStructurePlacement ?: return@mapNotNull null
            val members = set.structures()
            if (members.isEmpty()) return@mapNotNull null
            // Weighted fallback can select any member. Keep unsupported sets for recovery only.
            val supported = members.all {
                val structure = it.structure().value()
                structure.javaClass == JigsawStructure::class.java && structure is JigsawStructureAccess
            }
            val profiles = try {
                if (supported) members.map { it.structure().value().jigsawProfile(level) } else emptyList()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log.warn("[ASP] Failed to analyze set={} dimension={}. Only saved layouts will be used by ASP",
                    id, dimension, error)
                return@mapNotNull Group(id, set, placement, emptyList(), canPredict = false)
            }
            Group(id, set, placement, profiles, canPredict = supported)
        }.also { sets ->
            log.debug("[ASP] planner active dimension={} sets={}", dimension, sets.size)
        }

    private fun request(group: Group, pos: ChunkPos, demand: Boolean = true) = cache.request(Key(group, pos), demand) {
        try {
            storage.load(group.id, pos)?.let { return@request it }
            val start = generate(group, pos)
            if (group.requiresExtendedReferences && start.isValid) start.indexed()
            PlanResult(start, blockedSet = if (start.isValid) null else group.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            log.error("[ASP] plan failed dimension=$dimension set=${group.id} origin=$pos", error)
            throw error
        }
    }

    private suspend fun generate(group: Group, pos: ChunkPos): StructureStart {
        val entries = group.set.structures().toMutableList()
        val random = WorldgenRandom(LegacyRandomSource(0))
        random.setLargeFeatureSeed(state.levelSeed, pos.x, pos.z)
        while (entries.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            var ticket = random.nextInt(entries.sumOf { it.weight() })
            val index = entries.indexOfFirst { ticket -= it.weight(); ticket < 0 }
            val structure = entries.removeAt(index).structure().value()
            val biome = java.util.function.Predicate(structure.biomes()::contains)
            val predicate = if (structure is JigsawStructureAccess) {
                JigsawPlanner(structure, currentCoroutineContext().job, biome)
            } else biome
            val start = structure.generate(
                level.registryAccess(), generator, generator.biomeSource, state.randomState(),
                level.structureManager, state.levelSeed, pos, 0, level, predicate
            )
            currentCoroutineContext().ensureActive()
            if (start.isValid) {
                start.boundingBox // populate the lazy bounds before sharing
                return start
            }
        }
        return StructureStart.INVALID_START
    }

    private class PreparedStarts(val blocked: Set<ResourceLocation>, val starts: List<StructureStart>)

    fun generateStarts(
        chunk: ChunkAccess,
        resume: Executor,
        vanilla: Function<List<StructureStart>, CompletableFuture<ChunkAccess>>
    ): CompletableFuture<ChunkAccess> = lifecycle.track {
        val (owners, snapshot) = synchronized(cache) { cache.beginStarts() to catalog }
        try {
            val prepared = prepareStarts(chunk, owners, snapshot)
            val publish = Function<PreparedStarts, CompletableFuture<ChunkAccess>> { result ->
                (chunk as OriginFilter).aspBlockSets(result.blocked)
                vanilla.apply(result.starts)
            }
            // A completed future runs inline. A pending one must return to the host scheduler.
            val stage = if (prepared.isDone) prepared.thenCompose(publish)
                else prepared.thenComposeAsync(publish, resume)
            stage.whenComplete { _, error ->
                owners.finish(error == null)
            }
        } catch (error: Throwable) {
            owners.finish(false)
            throw error
        }
    }

    private fun prepareStarts(
        chunk: ChunkAccess, owners: PlanCache<Key, PlanResult>.Starts, snapshot: Catalog
    ): CompletableFuture<PreparedStarts> {
        val pos = chunk.pos
        val existing = chunk.allStarts.values.filter { it.isValid }.map { it.structure }.toSet()
        // Never initialize the catalog or wait for its lazy lock on a generation worker.
        val mode = if (snapshot.ready) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT
        return cache.scope.future(queries, start = mode) {
            val results = snapshot.atOrigin(storage.savedSetsAt(pos)).mapNotNull { group ->
                if (group.set.structures().any { it.structure().value() in existing }) return@mapNotNull null
                val extended = group.requiresExtendedReferences && group.placement != null && origins.contains(group.placement, pos)
                // Saved layouts still own their origins after a datapack shrinks the set.
                if (extended || storage.exists(group.id, pos)) {
                    async {
                        storage.resolve(group.id, pos, request(group, pos).await(), consume = extended)
                    }
                } else {
                    // A miss or failed local prediction leaves the normal vanilla attempt intact.
                    val key = Key(group, pos)
                    val plan = if (group.canPredict && !group.requiresExtendedReferences && group.placement != null &&
                        origins.contains(group.placement, pos)) owners.take(key) else cache.claim(key)
                    if (plan == null) return@mapNotNull null
                    async(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            plan.await()
                        } catch (_: Exception) {
                            currentCoroutineContext().ensureActive()
                            PlanResult(StructureStart.INVALID_START)
                        }
                    }
                }
            }.awaitAll()
            // Unknown origins block vanilla fallback without creating a cache entry for every chunk.
            val blocked = storage.unidentifiedSets() + results.mapNotNull { it.blockedSet }
            PreparedStarts(blocked, results.map { it.start })
        }
    }

    fun generateView(
        chunk: ChunkAccess, restore: Boolean, vanilla: java.util.function.Supplier<CompletableFuture<ChunkAccess>>
    ): CompletableFuture<ChunkAccess> = lifecycle.track {
        val result = vanilla.get()
        val plans = if (restore) savedView(chunk) else prepareView(chunk)
        result.thenCombine(plans) { target, view ->
            (target as LocalView).aspSetView(view)
            target
        }
    }

    fun restoreView(chunk: ChunkAccess) = lifecycle.track { savedView(chunk).thenApply { it.starts } }

    // Missing references mean no history. Never discover or regenerate a missing saved start.
    private fun savedView(chunk: ChunkAccess): CompletableFuture<RemoteView> {
        val origins = (chunk as LocalView).aspView().origins
        if (origins.isEmpty()) return CompletableFuture.completedFuture(RemoteView.EMPTY)
        val target = chunk.pos
        return cache.scope.future(queries) {
            val starts = origins.mapNotNull { origin ->
                storage.load(origin.id, origin.pos)?.start?.takeIf { it.covers(target) }
            }
            RemoteView(origins, starts)
        }
    }

    private fun prepareView(chunk: ChunkAccess) = cache.scope.future(queries) {
        val target = chunk.pos
        val snapshot = catalog
        val candidates = linkedSetOf<Key>()
        for (origin in storage.at(target)) {
            if (target.getChessboardDistance(origin.pos) <= 8) continue
            val group = snapshot.savedGroup(origin.id)
            candidates.add(Key(group, origin.pos))
        }
        for (group in snapshot.groups) {
            if (!group.requiresExtendedReferences) continue
            origins.forEach(group.placement ?: continue, target, group.radius, minDistance = 9) { pos, _ ->
                candidates.add(Key(group, pos))
            }
        }
        val matches = candidates.map { key ->
            async {
                val plan = request(key.group, key.pos).await()
                val resolved = storage.resolve(key.id, key.pos, plan, plan.start.covers(target))
                if (resolved.start.covers(target)) Origin(key.id, key.pos) to resolved.start else null
            }
        }.awaitAll().filterNotNull()
        if (matches.isEmpty()) RemoteView.EMPTY else {
            val (origins, starts) = matches.unzip()
            RemoteView(origins, starts)
        }
    }

    private fun StructureStart.covers(target: ChunkPos) = isValid && boundingBox.intersects(
        target.minBlockX, target.minBlockZ, target.maxBlockX, target.maxBlockZ
    )

    override fun close() = lifecycle.close {
        synchronized(this) { predictions.close() }
        cache.cancelPredictionsOutside { false }
    }
}
