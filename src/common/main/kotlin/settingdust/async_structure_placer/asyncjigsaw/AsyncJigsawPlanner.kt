package settingdust.async_structure_placer.asyncjigsaw

import kotlinx.coroutines.*
import net.minecraft.core.BlockPos
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.levelgen.structure.Structure
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.util.ServiceLoaderUtil
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

object AsyncJigsawPlanner {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val planningTasks = ConcurrentHashMap<ChunkPos, Job>()
    
    // Store dimension -> (structure, chunkPos) -> MutableStructureStart for persistence
    private val structureStarts = ConcurrentHashMap<ResourceLocation, ConcurrentHashMap<Pair<Structure, ChunkPos>, MutableStructureStart>>()
    private val dirtyCallbacks = ConcurrentHashMap<ResourceLocation, () -> Unit>()
    
    private val dirtyStructures = ConcurrentHashMap<ResourceLocation, MutableSet<Pair<Structure, ChunkPos>>>()
    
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
        dirtyCallbacks[dimension] = callback
    }
    
    private fun markDirty(dimension: ResourceLocation) {
        dirtyCallbacks[dimension]?.invoke()
    }
    
    private fun markStructureDirty(dimension: ResourceLocation, structure: Structure, pos: ChunkPos) {
        dirtyStructures.getOrPut(dimension) { ConcurrentHashMap.newKeySet() }.add(structure to pos)
        markDirty(dimension)
    }

    /**
     * Start async planning for a structure - pieces will be added to mutableStart as they are generated
     */
    @JvmStatic
    fun startPlanning(
        structure: AsyncJigsawStructure,
        chunkPos: ChunkPos,
        context: Structure.GenerationContext,
        mutableStart: MutableStructureStart,
        level: ServerLevel?  // Pass level directly, don't rely on ThreadLocal in async context
    ): Job {
        // Register in persistence storage
        if (level != null) {
            val dimension = level.dimension().location()
            val dimensionStarts = structureStarts.getOrPut(dimension) { ConcurrentHashMap() }
            dimensionStarts[structure to chunkPos] = mutableStart
            markStructureDirty(dimension, structure, chunkPos)
        }
        
        // Check if already planning
        val existing = planningTasks[chunkPos]
        if (existing != null) {
            AsyncStructurePlacer.LOGGER.debug("Reusing existing planning task for structure at {}", chunkPos)
            return existing
        }
        
        // Create new planning task
        return planningTasks.getOrPut(chunkPos) {
            AsyncStructurePlacer.LOGGER.info("Starting NEW async planning for structure at {}", chunkPos)
            
            scope.launch {
                try {
                    // Execute jigsaw expansion asynchronously, adding pieces to mutableStart
                    planJigsawAsync(structure, context, mutableStart, level)
                    
                    mutableStart.markCompleted()
                    
                    // Mark dirty when completed (will skip saving completed tasks)
                    if (level != null) {
                        markStructureDirty(level.dimension().location(), structure, chunkPos)
                    }
                    
                    AsyncStructurePlacer.LOGGER.info("Async planning completed for structure at {} with {} pieces", chunkPos, mutableStart.pieces.size)
                } catch (e: Exception) {
                    AsyncStructurePlacer.LOGGER.error("Failed to plan structure at {}", chunkPos, e)
                }
            }
        }
    }

    /**
     * Execute Jigsaw expansion asynchronously - adds pieces to mutableStart as they are generated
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
        
        AsyncStructurePlacer.LOGGER.debug("Planning jigsaw structure at {}", startPos)
        
        // Use adapter to perform Jigsaw expansion with streaming callback
        adapter.expandJigsaw(structure, context, startPos) { piece ->
            // This callback is called for EACH piece as it's generated
            mutableStart.addPiece(piece)
            AsyncStructurePlacer.LOGGER.debug("Piece generated and added at {} to structure at {}", piece.position, mutableStart.chunkPos)
            
            // Streaming placement: check if piece can be placed immediately
            if (level != null) {
                StreamingPlacer.onPieceAdded(level, mutableStart, piece)
            }
        }
        
        AsyncStructurePlacer.LOGGER.info("Completed planning with {} pieces", mutableStart.pieces.size)
    }

    /**
     * Get planning task
     */
    @JvmStatic
    fun get(chunkPos: ChunkPos):Job? {
        return planningTasks[chunkPos]
    }

    /**
     * Remove planning task
     */
    @JvmStatic
    fun remove(chunkPos: ChunkPos) {
        planningTasks.remove(chunkPos)
        AsyncStructurePlacer.LOGGER.debug("Removed planning task for {}", chunkPos)
    }

    /**
     * Cleanup planning tasks that are far from all given positions
     * A task is removed only if it's beyond radius from ALL positions (union logic)
     */
    @JvmStatic
    fun cleanup(positions: List<ChunkPos>, radius: Int) {
        if (positions.isEmpty()) return
        
        val removed = planningTasks.keys.removeIf { taskPos ->
            // Remove only if beyond radius from ALL positions
            positions.all { playerPos ->
                abs(taskPos.x - playerPos.x) > radius ||
                abs(taskPos.z - playerPos.z) > radius
            }
        }
        if (removed) {
            AsyncStructurePlacer.LOGGER.debug("Cleaned up planning tasks beyond radius {} from {} positions", radius, positions.size)
        }
    }
    
    /**
     * Save incomplete planning tasks to NBT - OPTIMIZED: 增量保存
     */
    @JvmStatic
    fun save(dimension: ResourceLocation, context: net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext): net.minecraft.nbt.CompoundTag {
        val tag = net.minecraft.nbt.CompoundTag()
        val list = net.minecraft.nbt.ListTag()
        val dimensionStarts = structureStarts[dimension] ?: return tag
        val structureRegistry = context.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE)
        
        // 获取 dirty 结构集合
        val dirtySet = dirtyStructures[dimension] ?: emptySet<Pair<Structure, ChunkPos>>()
        
        var savedCount = 0
        for (entry in dimensionStarts.entries) {
            val (structure, pos) = entry.key
            val mutableStart = entry.value
            
            // 仅保存 dirty 且未完成的任务
            if (entry.key in dirtySet && !mutableStart.isCompleted()) {
                val taskTag = net.minecraft.nbt.CompoundTag()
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
        
        // 清理 dirty 标记
        dirtyStructures[dimension]?.clear()
        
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
        context: net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext,
        tag: net.minecraft.nbt.CompoundTag,
        level: ServerLevel,
        generator: net.minecraft.world.level.chunk.ChunkGenerator,
        structureTemplateManager: net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager
    ) {
        val list = tag.getList("planning_tasks", net.minecraft.nbt.Tag.TAG_COMPOUND.toInt())
        val structureRegistry = context.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE)
        val dimensionStarts = structureStarts.getOrPut(dimension) { ConcurrentHashMap() }
        
        for (i in 0 until list.size) {
            val taskTag = list.getCompound(i)
            val structureId = net.minecraft.resources.ResourceLocation.tryParse(taskTag.getString("structure")) ?: continue
            val structure = structureRegistry.get(structureId) ?: continue
            val pos = ChunkPos(taskTag.getInt("x"), taskTag.getInt("z"))
            
            // Load StructureStart from native format
            if (taskTag.contains("data")) {
                val data = taskTag.getCompound("data")
                val loadedStart = net.minecraft.world.level.levelgen.structure.StructureStart.loadStaticStart(context, data, level.seed)
                
                if (loadedStart != null && loadedStart.isValid) {
                    // Convert to MutableStructureStart
                    val mutableStart = MutableStructureStart(structure, pos, 0)
                    for (piece in loadedStart.pieces) {
                        mutableStart.addPiece(piece)
                    }
                    
                    dimensionStarts[structure to pos] = mutableStart
                    
                    // Resume planning if it's AsyncJigsawStructure
                    if (structure is AsyncJigsawStructure && !mutableStart.isCompleted()) {
                        val generationContext = Structure.GenerationContext(
                            context.registryAccess(),
                            generator,
                            generator.biomeSource,
                            settingdust.async_structure_placer.util.MinecraftAdapter.getRandomState(level),
                            structureTemplateManager,
                            level.seed,
                            pos,
                            level,
                            { structure.biomes().contains(it) }
                        )
                        
                        // Restart the planning task
                        startPlanning(structure, pos, generationContext, mutableStart, level)
                        AsyncStructurePlacer.LOGGER.info("Resumed incomplete planning task for {} at {} with {} existing pieces", structure, pos, mutableStart.pieces.size)
                    }
                }
            }
        }
        
        AsyncStructurePlacer.LOGGER.info("Loaded {} planning tasks for {}", list.size, dimension)
    }
}
