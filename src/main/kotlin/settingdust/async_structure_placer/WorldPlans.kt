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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.structures.*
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

/** Per-origin selection for vanilla createStructures, never serialized as starts. */
interface OriginFilter {
    fun aspSelectSets(ids: Set<ResourceLocation>, winners: Map<ResourceLocation, StructureSet.StructureSelectionEntry>)
    fun aspBlockedSets(): Set<ResourceLocation>
    fun aspVanillaWinners(): Map<ResourceLocation, StructureSet.StructureSelectionEntry>
}

// Any indexed save or completed rejection owns the set. A failed prediction leaves it to vanilla.
internal data class PlanResult(
    val start: StructureStart,
    val blockedSet: ResourceLocation? = null,
    val vanillaWinner: Pair<ResourceLocation, StructureSet.StructureSelectionEntry>? = null
)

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

    // Only overlapping sets share a decision. Keep vanilla iteration order inside each component.
    private fun components(groups: List<Group>): Map<Group, List<Group>> {
        val eligible = groups.filter { group ->
            group.canPredict && group.members.all { it.javaClass == JigsawStructure::class.java && it is JigsawStructureAccess || canSelect(it) }
        }
        val byMember = mutableMapOf<Structure, MutableList<Group>>()
        for (group in eligible) for (member in group.members) {
            byMember.getOrPut(member) { mutableListOf() }.add(group)
        }
        val result = mutableMapOf<Group, List<Group>>()
        for (root in eligible) {
            if (root in result || root.members.none { byMember.getValue(it).size > 1 }) continue
            val connected = mutableSetOf(root)
            val queue = ArrayDeque(listOf(root))
            while (queue.isNotEmpty()) {
                for (member in queue.removeFirst().members) {
                    for (next in byMember.getValue(member)) if (connected.add(next)) queue.add(next)
                }
            }
            val ordered = eligible.filter { it in connected }
            for (group in ordered) result[group] = ordered
        }
        return result
    }

    private val decisions = Array(64) { Mutex() }

    private inner class OriginPlanner(val active: List<Group>, val pos: ChunkPos) {
        suspend fun select(target: ChunkPos?, existing: Set<Structure> = emptySet()): Map<Group, PlanResult> {
            if (active.isEmpty()) return emptyMap()
            val plans = mutableMapOf<Group, PlanResult>()
            // Never await a layout under the commit lock. A reload can change the winning prefix.
            val lock = decisions[pos.hashCode() and 63]
            while (true) {
                val missing = lock.withLock {
                    val saved = active.mapNotNull { g -> storage.load(g.id, pos)?.let { g to it } }.toMap()
                    val selected = linkedMapOf<Group, PlanResult>()
                    val seen = existing.toMutableSet()
                    for ((index, group) in active.withIndex()) {
                        val pinned = saved[group]
                        val blocked = PlanResult(StructureStart.INVALID_START, group.id)
                        if (group.members.any { it in existing } || (pinned == null && group.members.any { it in seen })) {
                            selected[group] = blocked
                            continue
                        }
                        val plan = pinned ?: plans[group] ?: return@withLock group
                        val chosen = plan.vanillaWinner?.second?.structure()?.value()
                            ?: plan.start.takeIf { it.isValid }?.structure
                        // A newly valid earlier winner must not invalidate a later consumed set.
                        val conflict = pinned == null && chosen != null && active.drop(index + 1).any { later ->
                            val winner = saved[later]?.start
                            winner != null && winner.isValid && (chosen in later.members || chosen == winner.structure)
                        }
                        if (conflict) selected[group] = blocked else {
                            selected[group] = plan
                            if (chosen != null) seen.add(chosen)
                        }
                    }
                    val extended = active.any { it.requiresExtendedReferences || it in saved }
                    return selected.mapValues { (g, plan) ->
                        // A consumed local winner can suppress a distant structure after reload.
                        val consume = if (target == null) extended else g.requiresExtendedReferences && plan.start.covers(target)
                        if (plan.start.isValid && consume && g !in saved) storage.resolve(g.id, pos, plan, true) else plan
                    }
                }
                plans[missing] = request(missing, pos).await()
            }
        }
    }

    private suspend fun activeGroups(component: List<Group>, pos: ChunkPos) = component.filter { group ->
        storage.exists(group.id, pos) || group.placement?.let { origins.contains(it, pos) } == true
    }

    private val lifecycle = StageLifecycle { cache.close() }

    private val predictions = Predictions<Key>(
        cache,
        coordinator = queries,
        expand = { request(it.group, it.pos, demand = false) },
        failed = { key, error -> log.warn("[ASP] prediction failed dimension={} key={}", dimension, key, error) }
    )

    private val predictedGroups get() = catalog.predicted
    private inner class Catalog {
        private val analysis = lazy { analyzeGroups().let { it to components(it) } }
        val groups get() = analysis.value.first
        val shared get() = analysis.value.second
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
        val members = set.structures().map { it.structure().value() }
    }

    // These exact vanilla classes defer building their pieces until after the biome check.
    private fun canSelect(structure: Structure): Boolean = when (structure.javaClass) {
        BuriedTreasureStructure::class.java,
        DesertPyramidStructure::class.java,
        EndCityStructure::class.java,
        IglooStructure::class.java,
        JungleTempleStructure::class.java,
        NetherFortressStructure::class.java,
        NetherFossilStructure::class.java,
        OceanMonumentStructure::class.java,
        OceanRuinStructure::class.java,
        RuinedPortalStructure::class.java,
        ShipwreckStructure::class.java,
        StrongholdStructure::class.java,
        SwampHutStructure::class.java,
        WoodlandMansionStructure::class.java -> true
        // A mineshaft builds its pieces during point discovery. Only a provable miss is safe.
        MineshaftStructure::class.java -> generator.biomeSource.possibleBiomes().none(structure.biomes()::contains)
        else -> false
    }

    private fun analyzeGroups() =
        state.possibleStructureSets().mapNotNull { holder ->
            val id = holder.unwrapKey().orElse(null)?.location() ?: return@mapNotNull null
            val set = holder.value()
            val placement = set.placement() as? RandomSpreadStructurePlacement ?: return@mapNotNull null
            val members = set.structures()
            if (members.isEmpty()) return@mapNotNull null
            val structures = members.map { it.structure().value() }
            val jigsaws = structures.filter { it.javaClass == JigsawStructure::class.java && it is JigsawStructureAccess }
            val profiles = try {
                jigsaws.map { it.jigsawProfile(level) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log.warn("[ASP] Failed to analyze set={} dimension={}. Only saved layouts will be used by ASP",
                    id, dimension, error)
                return@mapNotNull Group(id, set, placement, emptyList(), canPredict = false)
            }
            Group(id, set, placement, profiles, canPredict = profiles.isNotEmpty())
        }.also { sets ->
            log.debug("[ASP] planner active dimension={} sets={}", dimension, sets.size)
        }

    private fun request(group: Group, pos: ChunkPos, demand: Boolean = true) = cache.request(Key(group, pos), demand) {
        try {
            storage.load(group.id, pos)?.let { return@request it }
            val result = generate(group, pos)
            if (group.requiresExtendedReferences && result.start.isValid) result.start.indexed()
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            log.error("[ASP] plan failed dimension=$dimension set=${group.id} origin=$pos", error)
            throw error
        }
    }

    private suspend fun generate(group: Group, pos: ChunkPos): PlanResult {
        val entries = group.set.structures().toMutableList()
        val random = WorldgenRandom(LegacyRandomSource(0))
        random.setLargeFeatureSeed(state.levelSeed, pos.x, pos.z)
        while (entries.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            var ticket = random.nextInt(entries.sumOf { it.weight() })
            val index = entries.indexOfFirst { ticket -= it.weight(); ticket < 0 }
            val entry = entries.removeAt(index)
            val structure = entry.structure().value()
            val biome = java.util.function.Predicate(structure.biomes()::contains)
            if (structure !is JigsawStructureAccess) {
                // Keep even impossible candidates in the draw until vanilla would remove them.
                if (structure is MineshaftStructure) continue
                val context = Structure.GenerationContext(
                    level.registryAccess(), generator, generator.biomeSource, state.randomState(),
                    level.structureManager, state.levelSeed, pos, level, biome
                )
                if (structure.findValidGenerationPoint(context).isEmpty) continue
                // Leave the set unblocked so vanilla owns construction and publication.
                return PlanResult(StructureStart.INVALID_START, vanillaWinner = group.id to entry)
            }
            val predicate = JigsawPlanner(structure, currentCoroutineContext().job, biome)
            val start = structure.generate(
                level.registryAccess(), generator, generator.biomeSource, state.randomState(),
                level.structureManager, state.levelSeed, pos, 0, level, predicate
            )
            currentCoroutineContext().ensureActive()
            if (start.isValid) {
                start.boundingBox // populate the lazy bounds before sharing
                return PlanResult(start)
            }
        }
        return PlanResult(StructureStart.INVALID_START, group.id)
    }

    private class PreparedStarts(
        val blocked: Set<ResourceLocation>, val starts: List<StructureStart>,
        val winners: Map<ResourceLocation, StructureSet.StructureSelectionEntry>
    )

    fun generateStarts(
        chunk: ChunkAccess,
        resume: Executor,
        vanilla: Function<List<StructureStart>, CompletableFuture<ChunkAccess>>
    ): CompletableFuture<ChunkAccess> = lifecycle.track {
        val (owners, snapshot) = synchronized(cache) { cache.beginStarts() to catalog }
        try {
            val prepared = prepareStarts(chunk, owners, snapshot)
            val publish = Function<PreparedStarts, CompletableFuture<ChunkAccess>> { result ->
                (chunk as OriginFilter).aspSelectSets(result.blocked, result.winners)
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
            val saved = storage.savedSetsAt(pos)
            val coordinated = snapshot.shared.values.distinct().mapNotNull { component ->
                val active = activeGroups(component, pos)
                if (active.size < 2) return@mapNotNull null
                if (active.none { it.requiresExtendedReferences || it.id in saved }) {
                    // Avoid installing any local winner ahead of an earlier vanilla set.
                    for (group in active) owners.reserve(Key(group, pos))
                    return@mapNotNull active to null
                }
                active to async { OriginPlanner(active, pos).select(null, existing).values }
            }
            val independent = snapshot.atOrigin(saved).mapNotNull { group ->
                if (coordinated.any { group in it.first }) return@mapNotNull null
                if (group.members.any { it in existing }) return@mapNotNull null
                val extended = group.requiresExtendedReferences && group.placement != null && origins.contains(group.placement, pos)
                // Saved layouts still own their origins after a datapack shrinks the set.
                if (extended || group.id in saved) {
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
            val results = if (coordinated.isEmpty()) independent
                else independent + coordinated.mapNotNull { it.second }.awaitAll().flatten()
            // Unknown origins block vanilla fallback without creating a cache entry for every chunk.
            val blocked = storage.unidentifiedSets() + results.mapNotNull { it.blockedSet }
            PreparedStarts(blocked, results.map { it.start }, results.mapNotNull { it.vanillaWinner }.toMap())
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
        val shared = mutableMapOf<Pair<List<Group>, ChunkPos>, kotlinx.coroutines.Deferred<Map<Group, PlanResult>>>()
        val matches = candidates.map { key ->
            val component = snapshot.shared[key.group]
            if (component != null) {
                val choice = shared.getOrPut(component to key.pos) {
                    async { OriginPlanner(activeGroups(component, key.pos), key.pos).select(target) }
                }
                return@map async {
                    val start = choice.await()[key.group]?.start
                    if (start != null && start.covers(target)) Origin(key.id, key.pos) to start else null
                }
            }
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
