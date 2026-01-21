package settingdust.async_structure_placer.asyncjigsaw

import net.minecraft.core.SectionPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.util.RandomSource
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.StructurePiece
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.util.ChunkAdapter
import settingdust.async_structure_placer.util.intersectsChunk
import settingdust.async_structure_placer.util.toChunkRange
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * 流式放置器 - 监听区块加载并流式放置结构 pieces
 */
object StreamingPlacer {
    private val pendingStructures = ConcurrentHashMap<Pair<String, ChunkPos>, MutableStructureStart>()
    private val placedPieces = ConcurrentHashMap<Pair<String, ChunkPos>, MutableSet<Int>>()

    /**
     * 当规划完成时调用
     */
    @JvmStatic
    fun onPlanningCompleted(level: ServerLevel, structureStart: MutableStructureStart) {
        val dimension = level.dimension().location().toString()
        val key = dimension to structureStart.chunkPos

        pendingStructures[key] = structureStart
        placedPieces.getOrPut(key) { ConcurrentHashMap.newKeySet() }

        AsyncStructurePlacer.LOGGER.info("Structure planning completed at {}, ready for streaming placement", structureStart.chunkPos)

        // 立即检查已加载的区块
        checkAndPlaceForLoadedChunks(level, structureStart)
    }

    /**
     * Called when a piece is added to MutableStructureStart during async planning
     * Adds references and places pieces in already-loaded chunks
     * With StructureManagerMixin, cross-region access errors are avoided
     */
    @JvmStatic
    fun onPieceAdded(level: ServerLevel, structureStart: MutableStructureStart, piece: PoolElementStructurePiece) {
        val chunkRange = piece.boundingBox.toChunkRange()
        
        // 批量处理所有受影响的区块
        chunkRange.forEach { chunkPos ->
            try {
                // Load chunk to STRUCTURE_REFERENCES stage to add reference
                // StructureManagerMixin ensures this uses ServerLevel, avoiding cross-region errors
                val chunk = ChunkAdapter.getStructureReferencesChunk(level, chunkPos)
                
                if (chunk != null) {
                    // 1. Add structure reference
                    val sectionPos = SectionPos.bottomOf(chunk)
                    level.structureManager().addReferenceForStructure(
                        sectionPos,
                        structureStart.structure,
                        ChunkPos.asLong(structureStart.chunkPos.x, structureStart.chunkPos.z),
                        chunk
                    )
                    
                    // 2. Mark chunk as dirty to save reference
                    chunk.setUnsaved(true)
                    
                    // 3. If chunk is at FEATURES stage, place immediately
                    if (ChunkAdapter.isFeaturesOrAfter(chunk)) {
                        val chunkBox = BoundingBox(
                            chunkPos.minBlockX,
                            piece.boundingBox.minY(),
                            chunkPos.minBlockZ,
                            chunkPos.maxBlockX,
                            piece.boundingBox.maxY(),
                            chunkPos.maxBlockZ
                        )
                        
                        if (piece.boundingBox.intersects(chunkBox)) {
                            // Create thread-safe random instance per piece using world seed + position
                            val pieceRandom = createPieceRandom(level, piece, chunkPos)
                            piece.postProcess(
                                level,
                                level.structureManager(),
                                level.chunkSource.generator,
                                pieceRandom,
                                chunkBox,
                                chunkPos,
                                piece.boundingBox.center
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                AsyncStructurePlacer.LOGGER.error(
                    "Failed to process piece at {} for chunk {}",
                    piece.position, chunkPos, e
                )
            }
        }
    }

    /**
     * Called when chunk is loaded - REACTIVATED
     * 处理区块加载后的结构放置
     */
    @JvmStatic
    fun onChunkLoad(level: ServerLevel, chunk: ChunkAccess) {
        // 仅在 FEATURES 阶段处理
        if (!ChunkAdapter.isFeaturesOrAfter(chunk)) return
        
        val dimension = level.dimension().location().toString()
        val chunkPos = chunk.pos
        
        // 查询该区块相关的所有待放置结构
        val relevantStructures = pendingStructures.filter { (key, start) ->
            key.first == dimension && start.boundingBox.intersectsChunk(chunkPos)
        }
        
        for ((key, start) in relevantStructures) {
            // 获取该区块内的 pieces
            val piecesInChunk = start.getPiecesForChunk(chunkPos)
            val placed = placedPieces.getOrPut(key) { ConcurrentHashMap.newKeySet() }
            
            for (piece in piecesInChunk) {
                val index = start.pieces.indexOf(piece)
                if (index >= 0 && !placed.contains(index)) {
                    // 检查 piece 的所有区块是否就绪
                    if (areAllChunksLoaded(level, piece)) {
                        placePiece(level, start, piece, index, placed)
                    }
                }
            }
        }
    }

    /**
     * 检查已加载的区块并放置 - OPTIMIZED
     */
    private fun checkAndPlaceForLoadedChunks(level: ServerLevel, structureStart: MutableStructureStart) {
        val chunkRange = structureStart.boundingBox.toChunkRange()
        
        chunkRange.forEach { chunkPos ->
            val chunk = level.chunkSource.getChunkNow(chunkPos.x, chunkPos.z)
            if (chunk != null && ChunkAdapter.isStructureStartsOrAfter(chunk)) {
                checkAndPlacePieces(level, structureStart, chunkPos)
            }
        }
    }

    /**
     * 检查并放置涉及指定区块的 pieces
     */
    private fun checkAndPlacePieces(level: ServerLevel, structureStart: MutableStructureStart, chunkPos: ChunkPos) {
        val dimension = level.dimension().location().toString()
        val key = dimension to structureStart.chunkPos
        val placed = placedPieces[key] ?: return
        
        val piecesForChunk = structureStart.getPiecesForChunk(chunkPos)

        for (piece in piecesForChunk) {
            val globalIndex = structureStart.pieces.indexOf(piece)
            if (globalIndex >= 0 && !placed.contains(globalIndex)) {
                // 检查 piece 的所有区块是否都已加载
                if (areAllChunksLoaded(level, piece)) {
                    placePiece(level, structureStart, piece, globalIndex, placed)
                }
            }
        }
        
        // 如果所有 pieces 都已放置，清理
        if (structureStart.isCompleted() && placed.size == structureStart.pieces.size) {
            pendingStructures.remove(key)
            placedPieces.remove(key)
            AsyncStructurePlacer.LOGGER.info("Structure at {} fully placed and removed from queue", structureStart.chunkPos)
        }
    }

    /**
     * 检查 piece 的所有区块是否都已加载 - OPTIMIZED
     */
    private fun areAllChunksLoaded(level: ServerLevel, piece: StructurePiece): Boolean {
        val chunkRange = piece.boundingBox.toChunkRange()
        
        // 使用 forEach 提前退出
        var allLoaded = true
        chunkRange.forEach { chunkPos ->
            val chunk = level.chunkSource.getChunkNow(chunkPos.x, chunkPos.z)
            if (chunk == null || !ChunkAdapter.isStructureStartsOrAfter(chunk)) {
                allLoaded = false
                return@forEach
            }
        }
        return allLoaded
    }

    /**
     * 放置单个 piece
     */
    private fun placePiece(
        level: ServerLevel,
        structureStart: MutableStructureStart,
        piece: StructurePiece,
        pieceIndex: Int,
        placed: MutableSet<Int>
    ) {
        try {
            val box = piece.boundingBox
            val chunkPos = ChunkPos(box.minX() shr 4, box.minZ() shr 4)
            val blockPos = box.center
            
            // Create thread-safe random instance per piece using world seed + position
            val pieceRandom = createPieceRandom(level, piece, chunkPos)
            
            // 调用原版放置逻辑
            piece.postProcess(
                level,
                level.structureManager(),
                level.chunkSource.generator,
                pieceRandom,
                box,
                chunkPos,
                blockPos
            )
            
            placed.add(pieceIndex)
            AsyncStructurePlacer.LOGGER.info("Placed piece {} of structure at {}", pieceIndex, structureStart.chunkPos)
            
            // 更新区块的结构 reference
            updateChunkReferences(level, structureStart, piece)
            
        } catch (e: Exception) {
            AsyncStructurePlacer.LOGGER.error("Failed to place piece {} of structure at {}", pieceIndex, structureStart.chunkPos, e)
        }
    }

    /**
     * 更新区块的结构 reference - OPTIMIZED
     */
    private fun updateChunkReferences(
        level: ServerLevel,
        structureStart: MutableStructureStart,
        piece: StructurePiece
    ) {
        val chunkRange = piece.boundingBox.toChunkRange()
        
        chunkRange.forEach { chunkPos ->
            val chunk = level.chunkSource.getChunkNow(chunkPos.x, chunkPos.z)
            if (chunk != null) {
                val sectionPos = SectionPos.bottomOf(chunk)
                level.structureManager().addReferenceForStructure(
                    sectionPos,
                    structureStart.structure,
                    ChunkPos.asLong(structureStart.chunkPos.x, structureStart.chunkPos.z),
                    chunk
                )
            }
        }
    }

    /**
     * Update chunk references for a single chunk
     */
    private fun updateChunkReferencesForChunk(
        level: ServerLevel,
        structureStart: MutableStructureStart,
        piece: StructurePiece,
        chunkPos: ChunkPos
    ) {
        val chunk = level.chunkSource.getChunkNow(chunkPos.x, chunkPos.z)
        if (chunk != null) {
            val sectionPos = SectionPos.bottomOf(chunk)
            level.structureManager().addReferenceForStructure(
                sectionPos,
                structureStart.structure,
                ChunkPos.asLong(structureStart.chunkPos.x, structureStart.chunkPos.z),
                chunk
            )
        }
    }

    /**
     * Create a thread-safe Random instance for piece placement
     * Uses deterministic seed based on world seed, piece position, and chunk position
     */
    private fun createPieceRandom(level: ServerLevel, piece: StructurePiece, chunkPos: ChunkPos): RandomSource {
        val seed = level.seed
        val pos = piece.boundingBox.center
        // Combine world seed with piece position and chunk for deterministic but unique random
        val pieceSeed = seed xor 
                       (pos.x.toLong() shl 32 or pos.z.toLong()) xor
                       (chunkPos.x.toLong() shl 16 or chunkPos.z.toLong())
        return RandomSource.create(pieceSeed)
    }
    
    /**
     * 清理指定维度的待放置结构
     */
    @JvmStatic
    fun cleanup(dimension: String, centerChunk: ChunkPos, radius: Int) {
        pendingStructures.keys.removeIf { (dim, pos) ->
            dim == dimension && (
                abs(pos.x - centerChunk.x) > radius ||
                abs(pos.z - centerChunk.z) > radius
            )
        }
    }
}
