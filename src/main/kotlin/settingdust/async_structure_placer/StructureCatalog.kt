package settingdust.async_structure_placer

import kotlinx.coroutines.CancellationException
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructureSet
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure
import settingdust.async_structure_placer.RangeDiagnostics.Reason
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap

/** One resource generation. Analysis stays lazy so cold discovery runs on the query dispatcher. */
internal class StructureCatalog(private val level: ServerLevel, private val selector: StructureSelector) {
    private val diagnostics = RangeDiagnostics(level.dimension().location())

    // Reference identity is part of the plan cache key. Never share groups across reloads.
    class Group(
        val id: ResourceLocation, val set: StructureSet,
        val placement: RandomSpreadStructurePlacement?, profiles: List<StructureProfile>,
        val canPredict: Boolean, private val diagnostics: RangeDiagnostics
    ) {
        val confidence = when {
            profiles.isEmpty() -> RangeConfidence.UNKNOWN
            profiles.any { it.estimated } -> RangeConfidence.ESTIMATED
            else -> RangeConfidence.KNOWN
        }
        private val scanRadius = profiles.maxOfOrNull { it.radius }
        val radius get() = checkNotNull(scanRadius) { "No search radius for saved-only set $id" }
        val requiresExtendedReferences = scanRadius != null && scanRadius > 8

        fun unresolved() {
            if (requiresExtendedReferences) diagnostics.warn(id.toString(), Reason.UNRESOLVED, radius)
        }

        val members = set.structures().map { it.structure().value() }
    }

    private class Analysis(val groups: List<Group>, val shared: Map<Group, List<Group>>) {
        val components = shared.values.distinct()
        val byId = groups.associateBy { it.id }
    }

    private val analysis = lazy { analyzeGroups() }
    val ready get() = analysis.isInitialized()
    val groups get() = analysis.value.groups
    val components get() = analysis.value.components
    val predicted by lazy { groups.filter { it.canPredict }.associateBy { it.id } }

    fun componentOf(group: Group) = analysis.value.shared[group]

    // Only registered, previously saved sets may bypass current planning eligibility.
    private val restored = ConcurrentHashMap<ResourceLocation, Group>()
    fun savedGroup(id: ResourceLocation) = analysis.value.byId[id] ?: restored.computeIfAbsent(id) {
        val set = level.registryAccess().registryOrThrow(Registries.STRUCTURE_SET).getOptional(it).orElseThrow()
        Group(it, set, null, emptyList(), canPredict = false, diagnostics = diagnostics)
    }

    fun atOrigin(saved: List<ResourceLocation>): List<Group> {
        if (saved.isEmpty()) return groups
        val extra = saved.filterNot { it in analysis.value.byId }.map(::savedGroup)
        return if (extra.isEmpty()) groups else groups + extra
    }

    // Include vanilla-only sets in the graph. Installing a later winner can suppress an earlier vanilla set.
    private fun analyzeGroups(): Analysis {
        val sets = level.chunkSource.generatorState.possibleStructureSets().toList()
        val owners = IdentityHashMap<Structure, MutableSet<Int>>()
        for ((index, holder) in sets.withIndex()) {
            for (entry in holder.value().structures()) {
                owners.getOrPut(entry.structure().value()) { mutableSetOf() }.add(index)
            }
        }
        val visited = BooleanArray(sets.size)
        val admitted = arrayOfNulls<Group>(sets.size)
        val shared = mutableMapOf<Group, List<Group>>()
        for (root in sets.indices) {
            if (visited[root]) continue
            val component = mutableListOf<Int>()
            val queue = ArrayDeque(listOf(root))
            visited[root] = true
            while (queue.isNotEmpty()) {
                val index = queue.removeFirst()
                component.add(index)
                for (entry in sets[index].value().structures()) {
                    for (next in owners.getValue(entry.structure().value())) {
                        if (visited[next]) continue
                        visited[next] = true
                        queue.add(next)
                    }
                }
            }
            component.sort()
            val groups = component.mapNotNull { index ->
                val holder = sets[index]
                val id = holder.unwrapKey().orElse(null)?.location()
                if (id == null) {
                    if (holder.value().structures().any { it.structure().value() is JigsawStructure })
                        diagnostics.warn("<unkeyed:$index>", Reason.UNKEYED)
                    return@mapNotNull null
                }
                analyzeGroup(id, holder.value(), component.size > 1)
            }
            if (groups.size != component.size) {
                for (group in groups) if (group.requiresExtendedReferences || group.confidence == RangeConfidence.ESTIMATED)
                    diagnostics.warn(group.id.toString(), Reason.SHARED, group.radius)
                continue
            }
            for ((offset, group) in groups.withIndex()) {
                if (group.confidence == RangeConfidence.ESTIMATED)
                    diagnostics.warn(group.id.toString(), Reason.ESTIMATED, group.radius)
                admitted[component[offset]] = group
                if (groups.size > 1) shared[group] = groups
            }
        }
        return Analysis(admitted.filterNotNull(), shared)
    }

    private fun analyzeGroup(id: ResourceLocation, set: StructureSet, shared: Boolean): Group? {
        val members = set.structures().map { it.structure().value() }
        val name = id.toString()
        if (members.any { it is JigsawStructure && !selector.isJigsaw(it) })
            diagnostics.warn(name, Reason.UNSUPPORTED_JIGSAW)
        val jigsaws = members.filter(selector::isJigsaw)
        if (jigsaws.isEmpty()) return null
        val placement = set.placement() as? RandomSpreadStructurePlacement
        if (placement == null) {
            diagnostics.warn(name, Reason.PLACEMENT)
            return null
        }
        return try {
            if (shared && !members.all(selector::canResolve)) {
                diagnostics.warn(name, Reason.SHARED)
                return null
            }
            Group(id, set, placement, jigsaws.map { it.jigsawProfile(level) }, canPredict = true, diagnostics = diagnostics)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            diagnostics.warn(name, Reason.ANALYSIS_FAILED, error = error)
            null
        }
    }
}
