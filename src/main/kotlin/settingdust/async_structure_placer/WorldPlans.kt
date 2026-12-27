package settingdust.async_structure_placer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.future
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.levelgen.structure.StructureSet
import net.minecraft.world.level.levelgen.structure.StructureStart
import org.slf4j.LoggerFactory
import settingdust.async_structure_placer.StructureCatalog.Group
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

@Suppress("CAST_NEVER_SUCCEEDS") // IndexedStart is added by Mixin.
internal fun StructureStart.indexed() = apply {
    PieceIndex.build(pieces)?.let { (this as IndexedStart).aspSetPieceIndex(it) }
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

    private val origins = CandidateOrigins(level.chunkSource.generatorState)
    private val selector = StructureSelector(level)
    private val dimension = level.dimension().location()
    private val policy = PredictionTargets(origins, dimension)

    private val cache = PlanCache<PlanKey, StartAction>(
        dispatcher = Dispatchers.Default.limitedParallelism(2),
        predictionDispatcher = Dispatchers.Default.limitedParallelism(PREDICTION_PARALLELISM),
        capacity = 256
    )
    // Keep chunk orchestration responsive while both layout slots are computing.
    private val queries = Dispatchers.Default.limitedParallelism(2)
    private val storage = PlanStorage(level, cache.scope)

    private val planner = OriginPlanner(storage, origins, cache) { group, pos -> request(group, pos) }

    private val lifecycle = StageLifecycle { cache.close() }

    private val predictions = Predictions<PlanKey>(
        cache,
        coordinator = queries,
        expand = { request(it.group, it.pos, demand = false) },
        failed = { key, error -> log.warn("[ASP] prediction failed dimension={} key={}", dimension, key, error) }
    )

    private val predictedGroups get() = catalog.predicted
    @Volatile private var catalog = StructureCatalog(level, selector)

    @Synchronized
    fun invalidatePredictions() {
        synchronized(cache) {
            catalog = StructureCatalog(level, selector)
            cache.invalidateStarts()
        }
        previous = emptySet()
        predictions.update({ false }) { emptySet() }
    }

    @Volatile private var previous = emptySet<ChunkPos>()

    fun isReady(id: ResourceLocation, pos: ChunkPos) = predictedGroups[id]?.let {
        cache.ready(PlanKey(it, pos))
    } ?: false

    @Synchronized
    fun predict(players: Set<ChunkPos>) {
        if (!lifecycle.open || players == previous) return
        val snapshot = players.toSet()
        previous = snapshot
        predictions.update(keep = { policy.keep(it, snapshot) }) { targets(snapshot) }
    }

    private fun targets(players: Set<ChunkPos>) = policy.select(players, predictedGroups.values)

    private fun request(group: Group, pos: ChunkPos, demand: Boolean = true) = cache.request(PlanKey(group, pos), demand) {
        try {
            storage.load(group.id, pos).actionOrNull()?.let { return@request it }
            val result = selector.select(group.set, pos)
            if (result === Selection.Unresolved) group.unresolved()
            if (group.requiresExtendedReferences && result is Selection.Planned) result.start.indexed()
            result.action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            log.error("[ASP] plan failed dimension=$dimension set=${group.id} origin=$pos", error)
            throw error
        }
    }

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
        chunk: ChunkAccess, owners: PlanCache<PlanKey, StartAction>.Starts, snapshot: StructureCatalog
    ): CompletableFuture<PreparedStarts> {
        val pos = chunk.pos
        val existing = chunk.allStarts.values.filter { it.isValid }.map { it.structure }.toSet()
        // Never initialize the catalog or wait for its lazy lock on a generation worker.
        val mode = if (snapshot.ready) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT
        return cache.scope.future(queries, start = mode) {
            planner.starts(snapshot, pos, existing, owners)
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

    private fun savedView(chunk: ChunkAccess): CompletableFuture<RemoteView> {
        val origins = (chunk as LocalView).aspView().origins
        if (origins.isEmpty()) return CompletableFuture.completedFuture(RemoteView.EMPTY)
        val target = chunk.pos
        return cache.scope.future(queries) { planner.restore(origins, target) }
    }

    private fun prepareView(chunk: ChunkAccess) = cache.scope.future(queries) {
        planner.discover(catalog, chunk.pos)
    }

    override fun close() = lifecycle.close {
        synchronized(this) { predictions.close() }
        cache.cancelPredictionsOutside { false }
    }
}
