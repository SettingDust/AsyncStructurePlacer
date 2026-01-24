package settingdust.async_structure_placer.async_jigsaw

import kotlinx.coroutines.*
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkGenerator
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructureStart
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.util.AsyncStructureContext
import settingdust.async_structure_placer.util.MinecraftAdapter
import settingdust.async_structure_placer.util.ServiceLoaderUtil
import kotlin.math.abs

object AsyncJigsawPlanner {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob() + CoroutineName("AsyncJigsawPlanner"))
    
    private val adapter: AsyncJigsawAdapter by lazy { ServiceLoaderUtil.findService() }
    
    // ThreadLocal to pass ServerLevel from Mixin to planning
    private val currentLevel = ThreadLocal<ServerLevel>()

    /**
     * Set the current ServerLevel for this thread (called by Mixin)
     */
    @JvmStatic
    fun setCurrentLevel(level: ServerLevel?) {
        if (level != null) {
            currentLevel.set(level)
        } else {
            currentLevel.remove()
        }
    }

    /**
     * Get the current ServerLevel from ThreadLocal
     */
    @JvmStatic
    fun getCurrentLevel(): ServerLevel? {
        return currentLevel.get()
    }
    
    /**
     * Register dirty callback for persistence
     */
    @JvmStatic
    fun registerDirtyCallback(dimension: ResourceLocation, callback: () -> Unit) {
        AsyncStructureContext.get(dimension).setDirtyCallback(callback)
    }
    
    private fun markDirty(dimension: ResourceLocation) {
        AsyncStructureContext.get(dimension).markDirty()
    }
    
    private fun markStructureDirty(dimension: ResourceLocation, structure: Structure, pos: ChunkPos) {
        val context = AsyncStructureContext.get(dimension)
        context.dirtyStructures.add(structure to pos)
        context.markDirty()
    }

    /**
     * Start planning with first piece synchronously on main thread, then continue async
     * This ensures locate command can immediately find the structure
     */
    @JvmStatic
    fun startPlanningSyncFirst(
        structure: AsyncJigsawStructure,
        chunkPos: ChunkPos,
        context: Structure.GenerationContext,
        mutableStart: MutableStructureStart,
        level: ServerLevel?
    ): Job {
        return startPlanningInternal(structure, chunkPos, context, mutableStart, level, isSyncFirst = true)
    }
    
    /**
     * Start async planning for a structure - pieces will be added to mutableStart as they are generated
     * Used for resuming incomplete structures from save data
     */
    @JvmStatic
    fun startPlanning(
        structure: AsyncJigsawStructure,
        chunkPos: ChunkPos,
        context: Structure.GenerationContext,
        mutableStart: MutableStructureStart,
        level: ServerLevel?  // Pass level directly, don't rely on ThreadLocal in async context
    ): Job {
        return startPlanningInternal(structure, chunkPos, context, mutableStart, level, isSyncFirst = false)
    }

    private fun startPlanningInternal(
        structure: AsyncJigsawStructure,
        chunkPos: ChunkPos,
        context: Structure.GenerationContext,
        mutableStart: MutableStructureStart,
        level: ServerLevel?,
        isSyncFirst: Boolean
    ): Job {
        val dimension = level?.dimension()?.location() ?: MinecraftAdapter.id(AsyncStructurePlacer.ID, "dummy")
        val structureContext = AsyncStructureContext.get(dimension)

        // Register in persistence storage
        if (level != null) {
            structureContext.structureStarts[structure to chunkPos] = mutableStart
            markStructureDirty(dimension, structure, chunkPos)
        }
        
        // Check if already planning
        val existing = structureContext.planningTasks[chunkPos]
        if (existing != null) {
            AsyncStructurePlacer.LOGGER.debug("Reusing existing planning task for structure at {}", chunkPos)
            return existing
        }
        
        // Use a simple placeholder position - Adapter will calculate correct height
        val startPos = BlockPos(context.chunkPos().minBlockX, 64, context.chunkPos().minBlockZ)
        
        // Create new planning task
        return structureContext.planningTasks.getOrPut(chunkPos) {
             if (isSyncFirst) {
                 // Sync First Logic
                 val existingPiecePositions = mutableStart.pieces.map { it.boundingBox.center }.toMutableSet()
                 
                 // Synchronously generate first piece and schedule remaining async
                 val job = adapter.expandJigsawSyncFirst(structure, context, startPos) { piece, isFirst ->
                    val pieceCenter = piece.boundingBox.center
                    if (pieceCenter !in existingPiecePositions) {
                        mutableStart.addPiece(piece)
                        existingPiecePositions.add(pieceCenter)
                        
                        if (isFirst) {
                            AsyncStructurePlacer.LOGGER.info("First piece generated synchronously at {}", pieceCenter)
                        }
                        
                        // Trigger placement check for each piece
                        if (level != null) {
                            StreamingPlacer.onPieceAdded(level, mutableStart, piece)
                        }
                    }
                 }
                 
                 // Return async wrapper job
                 scope.launch {
                    try {
                        job?.join()
                        completePlanning(structure, chunkPos, mutableStart, level, dimension)
                    } catch (e: Exception) {
                         AsyncStructurePlacer.LOGGER.error("Failed to plan structure at {}", chunkPos, e)
                    }
                 }
             } else {
                 // Pure Async Logic
                 AsyncStructurePlacer.LOGGER.info("Starting NEW async planning for structure at {}", chunkPos)
                 scope.launch {
                    try {
                        planJigsawAsync(structure, context, mutableStart, level)
                        completePlanning(structure, chunkPos, mutableStart, level, dimension)
                    } catch (e: Exception) {
                        AsyncStructurePlacer.LOGGER.error("Failed to plan structure at {}", chunkPos, e)
                    }
                 }
             }
        }
    }
    
    private fun completePlanning(
        structure: AsyncJigsawStructure,
        chunkPos: ChunkPos,
        mutableStart: MutableStructureStart,
        level: ServerLevel?,
        dimension: ResourceLocation
    ) {
        mutableStart.markCompleted()
        if (level != null) {
             markStructureDirty(dimension, structure, chunkPos)
        }
        AsyncStructurePlacer.LOGGER.info("Planning completed for structure at {} with {} pieces", chunkPos, mutableStart.pieces.size)
    }

    /**
     * Execute Jigsaw expansion asynchronously - adds pieces to mutableStart as they are generated
     * Supports resumption by skipping pieces that already exist
     */
    private suspend fun planJigsawAsync(
        structure: AsyncJigsawStructure,
        context: Structure.GenerationContext,
        mutableStart: MutableStructureStart,
        level: ServerLevel?
    ) = withContext(Dispatchers.Default) {
        val startPos = context.chunkPos().let {
            BlockPos(it.minBlockX, 64, it.minBlockZ)
        }
        
        // Track existing pieces to avoid duplicates
        val existingPiecePositions = mutableStart.pieces.map { it.boundingBox.center }.toSet()
        val existingPieceCount = existingPiecePositions.size
        
        AsyncStructurePlacer.LOGGER.debug("Planning jigsaw structure at {} (resuming with {} existing pieces)", startPos, existingPieceCount)
        
        var newPieceCount = 0
        
        // Use adapter to perform Jigsaw expansion with streaming callback
        adapter.expandJigsaw(structure, context, startPos) { piece ->
            // Skip pieces that already exist (by position)
            val pieceCenter = piece.boundingBox.center
            if (pieceCenter !in existingPiecePositions) {
                // This callback is called for EACH piece as it's generated
                mutableStart.addPiece(piece)
                newPieceCount++
                AsyncStructurePlacer.LOGGER.debug("New piece generated and added at {} to structure at {}", piece.position, mutableStart.chunkPos)
                
                // Streaming placement: check if piece can be placed immediately
                if (level != null) {
                    StreamingPlacer.onPieceAdded(level, mutableStart, piece)
                }
            } else {
                AsyncStructurePlacer.LOGGER.debug("Skipping duplicate piece at {}", pieceCenter)
            }
        }
        
        AsyncStructurePlacer.LOGGER.info("Completed planning with {} total pieces ({} existing + {} new)", 
            mutableStart.pieces.size, existingPieceCount, newPieceCount)
    }

    /**
     * Get planning task
     */
    @JvmStatic
    fun get(chunkPos: ChunkPos): Job? {
        // Warning: This method is unsafe as it doesn't specify dimension.
        // It tries to find the task in ANY dimension, which might return wrong task if multiple dimensions have same ChunkPos.
        // Kept for backward compatibility if needed, but should be avoided.
        // Ideally we should use currentLevel if available
        val level = getCurrentLevel()
        if (level != null) {
            return AsyncStructureContext.get(level.dimension().location()).planningTasks[chunkPos]
        }
        return null
    }

    /**
     * Remove planning task
     */
    @JvmStatic
    fun remove(chunkPos: ChunkPos) {
        val level = getCurrentLevel()
        if (level != null) {
            AsyncStructureContext.get(level.dimension().location()).planningTasks.remove(chunkPos)
            AsyncStructurePlacer.LOGGER.debug("Removed planning task for {}", chunkPos)
        }
    }
    
    @JvmStatic
    fun cleanup(dimension: ResourceLocation, positions: List<ChunkPos>, radius: Int) {
         if (positions.isEmpty()) return
         
         val context = AsyncStructureContext.get(dimension)
         val removed = context.planningTasks.keys.removeIf { taskPos ->
            positions.all { playerPos ->
                abs(taskPos.x - playerPos.x) > radius ||
                abs(taskPos.z - playerPos.z) > radius
            }
         }
         
         if (removed) {
            AsyncStructurePlacer.LOGGER.debug("Cleaned up planning tasks beyond radius {} from {} positions in {}", radius, positions.size, dimension)
         }
    }
    
    /**
     * Save incomplete planning tasks to NBT - OPTIMIZED: Incremental save
     */
    @JvmStatic
    fun save(dimension: ResourceLocation, context: StructurePieceSerializationContext): CompoundTag {
        val tag = CompoundTag()
        val list = ListTag()
        val structureContext = AsyncStructureContext.get(dimension)
        val dimensionStarts = structureContext.structureStarts
        val structureRegistry = context.registryAccess().registryOrThrow(Registries.STRUCTURE)
        
        // Get dirty structure set
        val dirtySet = structureContext.dirtyStructures
        
        var savedCount = 0
        for (entry in dimensionStarts.entries) {
            val (structure, pos) = entry.key
            val mutableStart = entry.value
            
            // Only save dirty and incomplete tasks (supports resume)
            if ((entry.key in dirtySet) && !mutableStart.isCompleted()) {
                val taskTag = CompoundTag()
                val structureId = structureRegistry.getKey(structure) ?: continue
                taskTag.putString("structure", structureId.toString())
                taskTag.putInt("x", pos.x)
                taskTag.putInt("z", pos.z)
                
                // Use StructureStart's native serialization (includes PiecesContainer)
                if (mutableStart.isValid) {
                    taskTag.put("data", mutableStart.createTag(context, pos))
                }
                
                list.add(taskTag)
                savedCount++
            }
        }
        
        // Clear dirty flag
        structureContext.dirtyStructures.clear()
        
        tag.put("planning_tasks", list)
        AsyncStructurePlacer.LOGGER.info("Saved {} incomplete planning tasks for {} (incremental)", savedCount, dimension)
        return tag
    }
    
    /**
     * Load and resume incomplete planning tasks from NBT
     */
    @JvmStatic
    fun load(
        dimension: ResourceLocation,
        context: StructurePieceSerializationContext,
        tag: CompoundTag,
        level: ServerLevel,
        generator: ChunkGenerator,
        structureTemplateManager: StructureTemplateManager
    ) {
        val list = tag.getList("planning_tasks", Tag.TAG_COMPOUND.toInt())
        val structureRegistry = context.registryAccess().registryOrThrow(Registries.STRUCTURE)
        val structureContext = AsyncStructureContext.get(dimension)
        val dimensionStarts = structureContext.structureStarts
        
        for (i in 0 until list.size) {
            val taskTag = list.getCompound(i)
            val structureId = ResourceLocation.tryParse(taskTag.getString("structure")) ?: continue
            val structure = structureRegistry.get(structureId) ?: continue
            val pos = ChunkPos(taskTag.getInt("x"), taskTag.getInt("z"))
            
            // Load StructureStart from native format
            if (taskTag.contains("data")) {
                val data = taskTag.getCompound("data")
                val loadedStart = StructureStart.loadStaticStart(context, data, level.seed)
                
                if (loadedStart != null && loadedStart.isValid) {
                    // Convert to MutableStructureStart
                    val mutableStart = MutableStructureStart(structure, pos, 0)
                    val existingPieceCount = loadedStart.pieces.size
                    for (piece in loadedStart.pieces) {
                        mutableStart.addPiece(piece)
                    }
                    
                    dimensionStarts[structure to pos] = mutableStart
                    
                    // Resume structure generation from where it left off
                    if (structure is AsyncJigsawStructure) {
                        if (mutableStart.isCompleted()) {
                            // Already completed planning, only placement remains
                            AsyncStructurePlacer.LOGGER.info("Restored completed structure for {} at {} with {} pieces", 
                                structure, pos, existingPieceCount)
                            
                            StreamingPlacer.onPlanningCompleted(level, mutableStart)
                            
                            // Trigger placement for already-loaded chunks
                            for (piece in mutableStart.pieces) {
                                StreamingPlacer.onPieceAdded(level, mutableStart, piece as PoolElementStructurePiece)
                            }
                        } else {
                            // Incomplete planning - continue generation
                            AsyncStructurePlacer.LOGGER.info("Restoring incomplete planning for {} at {} with {} existing pieces, will continue generation", 
                                structure, pos, existingPieceCount)
                            
                            val generationContext = Structure.GenerationContext(
                                context.registryAccess(),
                                generator,
                                generator.biomeSource,
                                settingdust.async_structure_placer.util.MinecraftAdapter.getRandomState(level),
                                structureTemplateManager,
                                level.seed,
                                pos,
                                level
                            ) { structure.biomes().contains(it) }

                            startPlanning(structure, pos, generationContext, mutableStart, level)
                        }
                    }
                }
            }
        }
        
        AsyncStructurePlacer.LOGGER.info("Loaded {} planning tasks for {}", list.size, dimension)
    }
}