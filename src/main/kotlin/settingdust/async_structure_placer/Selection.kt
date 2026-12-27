package settingdust.async_structure_placer

import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.levelgen.structure.StructureSet.StructureSelectionEntry
import net.minecraft.world.level.levelgen.structure.StructureStart

/** Outcome of drawing from one weighted set, before considering other sets or disk. */
internal sealed interface Selection {
    class Planned(val start: StructureStart) : Selection
    class Vanilla(val entry: StructureSelectionEntry) : Selection
    data object Exhausted : Selection
    data object Unresolved : Selection
}

/** Missing is the only state that permits a new layout. */
internal sealed interface StoredPlan {
    data object Missing : StoredPlan
    class Saved(val start: StructureStart) : StoredPlan
    data object Unreadable : StoredPlan
}

/** The action for one set. Only Install can contribute a remote reference. */
internal sealed interface StartAction {
    class Install(val start: StructureStart, val restored: Boolean) : StartAction {
        init { require(start.isValid) }
    }
    class Delegate(val entry: StructureSelectionEntry) : StartAction
    data object Suppress : StartAction
    data object PassThrough : StartAction
}

internal fun Selection.action(): StartAction = when (this) {
    is Selection.Planned -> StartAction.Install(start, restored = false)
    is Selection.Vanilla -> StartAction.Delegate(entry)
    Selection.Exhausted -> StartAction.Suppress
    Selection.Unresolved -> StartAction.PassThrough
}

internal fun StoredPlan.actionOrNull(): StartAction? = when (this) {
    StoredPlan.Missing -> null
    is StoredPlan.Saved -> StartAction.Install(start, restored = true)
    StoredPlan.Unreadable -> StartAction.Suppress
}

internal val StartAction.layout get() = (this as? StartAction.Install)?.start

internal val StartAction.winner get() = when (this) {
    is StartAction.Install -> start.structure
    is StartAction.Delegate -> entry.structure().value()
    StartAction.Suppress, StartAction.PassThrough -> null
}

/** Collect decisions without touching the chunk until the host resumes STARTS. */
internal class PreparedStarts(unidentified: Set<ResourceLocation>) {
    val blocked = unidentified.toMutableSet()
    val starts = mutableListOf<StructureStart>()
    val winners = mutableMapOf<ResourceLocation, StructureSelectionEntry>()

    fun add(id: ResourceLocation, action: StartAction) {
        when (action) {
            is StartAction.Install -> {
                starts.add(action.start)
                // An old winner may no longer be a member of this set.
                if (action.restored) blocked.add(id)
            }
            is StartAction.Delegate -> winners[id] = action.entry
            StartAction.Suppress -> blocked.add(id)
            StartAction.PassThrough -> Unit
        }
    }
}
