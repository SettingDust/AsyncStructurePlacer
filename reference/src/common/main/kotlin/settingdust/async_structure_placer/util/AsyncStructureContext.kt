package settingdust.async_structure_placer.util

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.WorldGenLevel
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructureStart
import settingdust.async_structure_placer.async_jigsaw.MutableStructureStart
import java.util.*
import java.util.concurrent.ConcurrentHashMap

data class BlockChangeRecord(
    val pos: BlockPos,
    val oldState: BlockState,
    val newState: BlockState
)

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

    // Feature/Block tracking state
    val blockPlacementHistory = ConcurrentHashMap<Pair<Structure, ChunkPos>, MutableList<BlockChangeRecord>>()

    fun ensurePersistentData(level: ServerLevel) {
        ServiceLoaderUtil.findService<AsyncStructureDataProvider>()?.ensureLoaded(level)
    }

    // Common dirty callback
    private var dirtyCallback: (() -> Unit)? = null

    fun setDirtyCallback(callback: () -> Unit) {
        this.dirtyCallback = callback
    }

    fun markDirty() {
        dirtyCallback?.invoke()
    }

    fun rollback(level: WorldGenLevel, structure: Structure, chunkPos: ChunkPos, box: BoundingBox) {
        val records = blockPlacementHistory[structure to chunkPos] ?: return
        synchronized(records) {
            val iterator = records.listIterator(records.size)
            while (iterator.hasPrevious()) {
                val record = iterator.previous()
                if (box.isInside(record.pos)) {
                    level.setBlock(record.pos, record.oldState, Block.UPDATE_CLIENTS) // Update client and prevent neighbor updates
                }
            }
        }
    }
}

interface AsyncStructureDataProvider {
    fun ensureLoaded(level: ServerLevel)
}

object AsyncStructureContext {
    private val contexts = ConcurrentHashMap<ResourceLocation, DimensionStructureContext>()

    fun get(dimension: ResourceLocation): DimensionStructureContext {
        return contexts.getOrPut(dimension) { DimensionStructureContext() }
    }
    
    fun remove(dimension: ResourceLocation) {
        contexts.remove(dimension)
    }

    fun onWorldQuit() {
        contexts.clear()
        currentGenerationContext.remove()
        placingFeatureLevel.remove()
    }

    val currentGenerationContext = ThreadLocal<Pair<Structure, ChunkPos>?>()
    val placingFeatureLevel = ThreadLocal<WorldGenLevel?>()
}
