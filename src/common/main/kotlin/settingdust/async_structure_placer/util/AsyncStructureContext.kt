package settingdust.async_structure_placer.util

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructureStart
import settingdust.async_structure_placer.async_jigsaw.MutableStructureStart
import java.util.*
import java.util.concurrent.ConcurrentHashMap

class DimensionStructureContext {
    // AsyncJigsawPlanner state
    val planningTasks = ConcurrentHashMap<ChunkPos, Job>()
    val structureStarts = ConcurrentHashMap<Pair<Structure, ChunkPos>, MutableStructureStart>()
    val dirtyStructures = ConcurrentHashMap.newKeySet<Pair<Structure, ChunkPos>>()

    // StructureTaskQueue state
    val predictionTasks = ConcurrentHashMap<Pair<Structure, ChunkPos>, Deferred<StructureStart>>()
    val playerLastPositions = ConcurrentHashMap<UUID, ChunkPos>()

    // StreamingPlacer state
    val pendingStructures = ConcurrentHashMap<ChunkPos, MutableStructureStart>()
    // (pieceIndex -> Set<ChunkPos>)
    val placedPiecesPerChunk = ConcurrentHashMap<ChunkPos, ConcurrentHashMap<Int, MutableSet<ChunkPos>>>()

    // Common dirty callback
    private var dirtyCallback: (() -> Unit)? = null

    fun setDirtyCallback(callback: () -> Unit) {
        this.dirtyCallback = callback
    }

    fun markDirty() {
        dirtyCallback?.invoke()
    }
}

object AsyncStructureContext {
    private val contexts = ConcurrentHashMap<ResourceLocation, DimensionStructureContext>()

    fun get(dimension: ResourceLocation): DimensionStructureContext {
        return contexts.getOrPut(dimension) { DimensionStructureContext() }
    }
    
    fun remove(dimension: ResourceLocation) {
        contexts.remove(dimension)
    }
}
