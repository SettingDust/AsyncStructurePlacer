package settingdust.async_structure_placer

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructureStart
import settingdust.async_structure_placer.StructureCatalog.Group

// Group identity isolates pending plans and cached misses across a resource reload.
internal data class PlanKey(val group: Group, val pos: ChunkPos) {
    val id get() = group.id
}

/** One coordinator per dimension. Catalogs can change while requests are in flight. */
internal class OriginPlanner(
    private val storage: PlanStorage,
    private val origins: CandidateOrigins,
    private val cache: PlanCache<PlanKey, StartAction>,
    private val request: (Group, ChunkPos) -> Deferred<StartAction>
) {
    private val decisions = Array(64) { Mutex() }

    suspend fun starts(
        snapshot: StructureCatalog, pos: ChunkPos, existing: Set<Structure>,
        owners: PlanCache<PlanKey, StartAction>.Starts
    ): PreparedStarts = coroutineScope {
        val saved = storage.savedSetsAt(pos)
        val coordinated = snapshot.components.mapNotNull { component ->
            val active = activeGroups(component, pos)
            if (active.size < 2) return@mapNotNull null
            if (active.none { it.requiresExtendedReferences || it.id in saved }) {
                // Avoid installing any local winner ahead of an earlier vanilla set.
                for (group in active) owners.reserve(PlanKey(group, pos))
                return@mapNotNull active to null
            }
            active to async { select(active, pos, existing = existing) }
        }
        val independent = snapshot.atOrigin(saved).mapNotNull { group ->
            if (coordinated.any { group in it.first }) return@mapNotNull null
            if (group.members.any { it in existing }) return@mapNotNull null
            val extended = group.requiresExtendedReferences && group.placement != null && origins.contains(group.placement, pos)
            // Saved layouts still own their origins after a datapack shrinks the set.
            if (extended || group.id in saved) {
                async {
                    group.id to resolve(group.id, pos, request(group, pos).await(), consume = extended)
                }
            } else {
                // A miss or failed local prediction leaves the normal vanilla attempt intact.
                val key = PlanKey(group, pos)
                val plan = if (group.canPredict && !group.requiresExtendedReferences && group.placement != null &&
                    origins.contains(group.placement, pos)) owners.take(key) else cache.claim(key)
                if (plan == null) return@mapNotNull null
                async(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        group.id to plan.await()
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                        group.id to StartAction.PassThrough
                    }
                }
            }
        }.awaitAll()
        val shared = coordinated.mapNotNull { it.second }.awaitAll()
        val prepared = PreparedStarts(storage.unidentifiedSets())
        for ((id, action) in independent) prepared.add(id, action)
        for (choices in shared) for ((group, action) in choices) prepared.add(group.id, action)
        prepared
    }

    suspend fun discover(snapshot: StructureCatalog, target: ChunkPos): RemoteView = coroutineScope {
        val candidates = linkedSetOf<PlanKey>()
        for (origin in storage.at(target)) {
            if (target.getChessboardDistance(origin.pos) <= 8) continue
            val group = snapshot.savedGroup(origin.id)
            candidates.add(PlanKey(group, origin.pos))
        }
        for (group in snapshot.groups) {
            if (!group.requiresExtendedReferences) continue
            origins.forEach(group.placement ?: continue, target, group.radius, minDistance = 9) { pos, _ ->
                candidates.add(PlanKey(group, pos))
            }
        }
        val shared = mutableMapOf<Pair<List<Group>, ChunkPos>, Deferred<Map<Group, StartAction>>>()
        val matches = candidates.map { key ->
            val component = snapshot.componentOf(key.group)
            if (component != null) {
                val choice = shared.getOrPut(component to key.pos) {
                    async { select(activeGroups(component, key.pos), key.pos, target) }
                }
                return@map async {
                    val start = choice.await()[key.group]?.layout
                    if (start != null && start.covers(target)) Origin(key.id, key.pos) to start else null
                }
            }
            async {
                val plan = request(key.group, key.pos).await()
                val start = resolve(key.id, key.pos, plan, plan.layout?.covers(target) == true).layout
                if (start != null && start.covers(target)) Origin(key.id, key.pos) to start else null
            }
        }.awaitAll().filterNotNull()
        if (matches.isEmpty()) RemoteView.EMPTY else {
            val (origins, starts) = matches.unzip()
            RemoteView(origins, starts)
        }
    }

    // Missing references mean no history. Never discover or regenerate a missing saved start.
    suspend fun restore(origins: List<Origin>, target: ChunkPos): RemoteView {
        val starts = origins.mapNotNull { origin ->
            val stored = storage.load(origin.id, origin.pos)
            (stored as? StoredPlan.Saved)?.start?.takeIf { it.covers(target) }
        }
        return RemoteView(origins, starts)
    }

    private suspend fun activeGroups(component: List<Group>, pos: ChunkPos) = component.filter { group ->
        storage.exists(group.id, pos) || group.placement?.let { origins.contains(it, pos) } == true
    }

    private suspend fun select(
        active: List<Group>, pos: ChunkPos, target: ChunkPos? = null, existing: Set<Structure> = emptySet()
    ): Map<Group, StartAction> {
        if (active.isEmpty()) return emptyMap()
        val plans = mutableMapOf<Group, StartAction>()
        // Never await a layout under the commit lock. A reload can change the winning prefix.
        val lock = decisions[pos.hashCode() and 63]
        while (true) {
            val missing = lock.withLock {
                val saved = active.mapNotNull { g -> storage.load(g.id, pos).actionOrNull()?.let { g to it } }.toMap()
                val selected = linkedMapOf<Group, StartAction>()
                val seen = existing.toMutableSet()
                for ((index, group) in active.withIndex()) {
                    val pinned = saved[group]
                    if (group.members.any { it in existing } || (pinned == null && group.members.any { it in seen })) {
                        selected[group] = StartAction.Suppress
                        continue
                    }
                    val plan = pinned ?: plans[group] ?: return@withLock group
                    val chosen = plan.winner
                    // A newly valid earlier winner must not invalidate a later consumed set.
                    val conflict = pinned == null && chosen != null && active.drop(index + 1).any { later ->
                        val winner = saved[later]?.layout
                        winner != null && (chosen in later.members || chosen == winner.structure)
                    }
                    if (conflict) selected[group] = StartAction.Suppress else {
                        selected[group] = plan
                        if (chosen != null) seen.add(chosen)
                    }
                }
                val extended = active.any { it.requiresExtendedReferences || it in saved }
                return selected.mapValues { (g, plan) ->
                    // A consumed local winner can suppress a distant structure after reload.
                    val start = plan.layout ?: return@mapValues plan
                    val consume = if (target == null) extended else g.requiresExtendedReferences && start.covers(target)
                    if (consume && g !in saved) resolve(g.id, pos, plan, consume = true) else plan
                }
            }
            plans[missing] = request(missing, pos).await()
        }
    }

    // A different catalog can win between computation and publication, even for a cached miss.
    private suspend fun resolve(id: ResourceLocation, pos: ChunkPos, plan: StartAction, consume: Boolean): StartAction {
        val stored = if (consume && plan is StartAction.Install) storage.saveIfAbsent(id, pos, plan.start)
            else storage.load(id, pos)
        return stored.actionOrNull() ?: plan
    }

    private fun StructureStart.covers(target: ChunkPos) = isValid && boundingBox.intersects(
        target.minBlockX, target.minBlockZ, target.maxBlockX, target.maxBlockZ
    )
}
