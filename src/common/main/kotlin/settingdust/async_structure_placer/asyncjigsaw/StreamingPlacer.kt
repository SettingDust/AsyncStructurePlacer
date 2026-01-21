package settingdust.async_structure_placer.asyncjigsaw

import net.minecraft.core.SectionPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.StructurePiece
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.util.ChunkAdapter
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
        AsyncStructurePlacer.LOGGER.debug("Piece added to structure at {}: {}", structureStart.chunkPos, piece.position)
        
        val box = piece.boundingBox
        val minChunkX = box.minX() shr 4
        val maxChunkX = box.maxX() shr 4
        val minChunkZ = box.minZ() shr 4
        val maxChunkZ = box.maxZ() shr 4
        
        // Process each chunk in the piece's range
        for (x in minChunkX..maxChunkX) {
            for (z in minChunkZ..maxChunkZ) {
                val chunkPos = ChunkPos(x, z)
                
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
                        
                        AsyncStructurePlacer.LOGGER.debug(
                            "Added structure reference for piece at {} to chunk {}",
                            piece.position, chunkPos
                        )
                        
                        // 3. If chunk is at FEATURES stage, place immediately
                        if (ChunkAdapter.isFeaturesOrAfter(chunk)) {
                            val chunkBox = BoundingBox(
                                chunkPos.minBlockX,
                                box.minY(),
                                chunkPos.minBlockZ,
                                chunkPos.maxBlockX,
                                box.maxY(),
                                chunkPos.maxBlockZ
                            )
                            
                            if (box.intersects(chunkBox)) {
                                piece.postProcess(
                                    level,
                                    level.structureManager(),
                                    level.chunkSource.generator,
                                    level.random,
                                    chunkBox,
                                    chunkPos,
                                    box.center
                                )
                                
                                AsyncStructurePlacer.LOGGER.info(
                                    "Placed piece at {} in chunk {} (streaming placement)",
                                    piece.position, chunkPos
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
    }

    /**
     * Called when chunk is loaded
     */
    @JvmStatic
    fun onChunkLoad(level: ServerLevel, chunk: ChunkAccess) {
        // TODO: Streaming placer needs to be redesigned after removing MutableStructureStart
        // Currently disabled as planning now returns List<PoolElementStructurePiece> instead of MutableStructureStart
        AsyncStructurePlacer.LOGGER.debug("StreamingPlacer.onChunkLoad temporarily disabled")
    }

    /**
     * 检查已加载的区块并放置
     */
    private fun checkAndPlaceForLoadedChunks(level: ServerLevel, structureStart: MutableStructureStart) {
        val boundingBox = structureStart.boundingBox
        val minChunkX = boundingBox.minX() shr 4
        val maxChunkX = boundingBox.maxX() shr 4
        val minChunkZ = boundingBox.minZ() shr 4
        val maxChunkZ = boundingBox.maxZ() shr 4
        
        for (x in minChunkX..maxChunkX) {
            for (z in minChunkZ..maxChunkZ) {
                val chunkPos = ChunkPos(x, z)
                val chunk = level.chunkSource.getChunkNow(x, z)
                if (chunk != null && ChunkAdapter.isStructureStartsOrAfter(chunk)) {
                    checkAndPlacePieces(level, structureStart, chunkPos)
                }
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
     * 检查 piece 的所有区块是否都已加载
     */
    private fun areAllChunksLoaded(level: ServerLevel, piece: StructurePiece): Boolean {
        val box = piece.boundingBox
        val minChunkX = box.minX() shr 4
        val maxChunkX = box.maxX() shr 4
        val minChunkZ = box.minZ() shr 4
        val maxChunkZ = box.maxZ() shr 4
        
        for (x in minChunkX..maxChunkX) {
            for (z in minChunkZ..maxChunkZ) {
                val chunk = level.chunkSource.getChunkNow(x, z)
                if (chunk == null || !ChunkAdapter.isStructureStartsOrAfter(chunk)) {
                    return false
                }
            }
        }
        return true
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
            
            // 调用原版放置逻辑
            piece.postProcess(
                level,
                level.structureManager(),
                level.chunkSource.generator,
                level.random,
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
     * 更新区块的结构 reference
     */
    private fun updateChunkReferences(
        level: ServerLevel,
        structureStart: MutableStructureStart,
        piece: StructurePiece
    ) {
        val box = piece.boundingBox
        val minChunkX = box.minX() shr 4
        val maxChunkX = box.maxX() shr 4
        val minChunkZ = box.minZ() shr 4
        val maxChunkZ = box.maxZ() shr 4
        
        for (x in minChunkX..maxChunkX) {
            for (z in minChunkZ..maxChunkZ) {
                val chunk = level.chunkSource.getChunkNow(x, z)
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
