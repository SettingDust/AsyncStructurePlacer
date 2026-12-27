package settingdust.async_structure_placer

import kotlinx.coroutines.CancellationException
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.ChunkPos
import org.slf4j.LoggerFactory
import settingdust.async_structure_placer.StructureCatalog.Group

/** Ranks speculative work only. Required origin discovery never uses these budgets. */
internal class PredictionTargets(private val origins: CandidateOrigins, private val dimension: ResourceLocation) {
    private companion object {
        private const val PLANNING_RADIUS = 64
        private const val MAX_TARGETS = 64
        private const val FALLBACK_CHECKS_PER_SET = 4096
        private const val RETENTION_MARGIN = 8
        private val log = LoggerFactory.getLogger("async_structure_placer")
    }

    fun keep(key: PlanKey, players: Set<ChunkPos>): Boolean {
        val limit = key.group.radius + PLANNING_RADIUS + RETENTION_MARGIN
        return players.any { it.getChessboardDistance(key.pos) <= limit }
    }

    // Give each distinct player position a turn before taking a second candidate.
    fun select(players: Set<ChunkPos>, eligible: Collection<Group>): Set<PlanKey> {
        val queues = players.map { rankedTargets(it, eligible) }
        val result = linkedSetOf<PlanKey>()
        while (result.size < MAX_TARGETS && queues.any { it.hasNext() }) {
            for (queue in queues) {
                while (queue.hasNext()) if (result.add(queue.next())) break
                if (result.size == MAX_TARGETS) break
            }
        }
        return result
    }

    private fun rankedTargets(player: ChunkPos, eligible: Collection<Group>): Iterator<PlanKey> {
        val distances = mutableMapOf<PlanKey, Int>()
        for (group in eligible) {
            val placement = group.placement ?: continue
            try {
                origins.forEach(placement, player, group.radius + PLANNING_RADIUS,
                    fallbackBudget = FALLBACK_CHECKS_PER_SET) { pos, distance ->
                    distances[PlanKey(group, pos)] = distance - group.radius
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
}
