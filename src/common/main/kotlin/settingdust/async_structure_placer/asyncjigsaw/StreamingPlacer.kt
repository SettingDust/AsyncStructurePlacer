package settingdust.async_structure_placer.asyncjigsaw

import net.minecraft.core.SectionPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.util.RandomSource
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.levelgen.WorldgenRandom
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.StructurePiece
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.util.ChunkAdapter
import settingdust.async_structure_placer.util.toChunkRange
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * 流式放置器 - 监听区块加载并流式放置结构 pieces
 */
object StreamingPlacer {
    private val pendingStructures = ConcurrentHashMap<Pair<String, ChunkPos>, MutableStructureStart>()

    // Track which pieces have been placed in which chunks: (dimension, structurePos) -> (pieceIndex -> Set<ChunkPos>)
    private val placedPiecesPerChunk =
        ConcurrentHashMap<Pair<String, ChunkPos>, ConcurrentHashMap<Int, MutableSet<ChunkPos>>>()

    /**
     * 当规划完成时调用
     */
    @JvmStatic
    fun onPlanningCompleted(level: ServerLevel, structureStart: MutableStructureStart) {
        val dimension = level.dimension().location().toString()
        val key = dimension to structureStart.chunkPos

        pendingStructures[key] = structureStart
        placedPiecesPerChunk.getOrPut(key) { ConcurrentHashMap() }

        AsyncStructurePlacer.LOGGER.info(
            "Structure planning completed at {}, ready for streaming placement",
            structureStart.chunkPos
        )

        // 立即检查已加载的区块
        checkAndPlaceForLoadedChunks(level, structureStart)
    }

    /**
     * Called when a piece is added to MutableStructureStart during async planning
     * Adds references and places pieces in already-loaded chunks
     * With StructureManagerMixin, cross-region access errors are avoided
     */
    @JvmStatic
    fun onPieceAdded(level: ServerLevel, structureStart: MutableStructureStart, piece: StructurePiece) {
        val dimension = level.dimension().location().toString()
        val key = dimension to structureStart.chunkPos

        // Initialize placement tracking for this piece
        val placementMap = placedPiecesPerChunk.getOrPut(key) { ConcurrentHashMap() }
        val pieceIndex = structureStart.pieces.indexOf(piece)
        if (pieceIndex >= 0) {
            placementMap.putIfAbsent(pieceIndex, ConcurrentHashMap.newKeySet())
        }

        val chunkRange = piece.boundingBox.toChunkRange()

        // 批量处理所有受影响的区块
        chunkRange.forEach { chunkPos ->
            try {
                // Load chunk to STRUCTURE_REFERENCES stage to add reference
                // StructureManagerMixin ensures this uses ServerLevel, avoiding cross-region errors
                val chunk = ChunkAdapter.getEmptyChunk(level, chunkPos)

                if (chunk != null) {
                    // 1. Add structure reference
                    val sectionPos = SectionPos.bottomOf(chunk)
                    level.structureManager().addReferenceForStructure(
                        sectionPos,
                        structureStart.structure,
                        ChunkPos.asLong(structureStart.chunkPos.x, structureStart.chunkPos.z),
                        chunk
                    )

                    // 3. If chunk is at FEATURES stage, place immediately on main thread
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
                            // Schedule placement on main thread to avoid PalettedContainer threading issues
                            level.server.execute {
                                try {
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

                                    // Mark this chunk as placed for this piece
                                    if (pieceIndex >= 0) {
                                        placementMap[pieceIndex]?.add(chunkPos)
                                    }
                                } catch (e: Exception) {
                                    AsyncStructurePlacer.LOGGER.error(
                                        "Failed to postProcess piece at {} for chunk {}",
                                        piece.locatorPosition, chunkPos, e
                                    )
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                AsyncStructurePlacer.LOGGER.error(
                    "Failed to process piece at {} for chunk {}",
                    piece.locatorPosition, chunkPos, e
                )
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
     * 只需要区块加载即可放置,不需要等待piece的所有区块都加载
     */
    private fun checkAndPlacePieces(level: ServerLevel, structureStart: MutableStructureStart, chunkPos: ChunkPos) {
        val dimension = level.dimension().location().toString()
        val key = dimension to structureStart.chunkPos
        val placementMap = placedPiecesPerChunk[key] ?: return

        val piecesForChunk = structureStart.getPiecesForChunk(chunkPos)

        for (piece in piecesForChunk) {
            val globalIndex = structureStart.pieces.indexOf(piece)
            if (globalIndex >= 0) {
                val placedChunks = placementMap[globalIndex] ?: continue

                // 如果该 piece 还没在这个区块中放置,则放置
                if (!placedChunks.contains(chunkPos)) {
                    placePieceForChunk(level, structureStart, piece, chunkPos, globalIndex, placedChunks)
                }
            }
        }

        // 如果所有 pieces 都已完全放置,清理
        if (structureStart.isCompleted() && allPiecesFullyPlaced(structureStart, placementMap)) {
            pendingStructures.remove(key)
            placedPiecesPerChunk.remove(key)
            AsyncStructurePlacer.LOGGER.info(
                "Structure at {} fully placed and removed from queue",
                structureStart.chunkPos
            )
        }
    }

    /**
     * 检查所有 pieces 是否已在其涉及的所有区块中完全放置
     */
    private fun allPiecesFullyPlaced(
        structureStart: MutableStructureStart,
        placementMap: ConcurrentHashMap<Int, MutableSet<ChunkPos>>
    ): Boolean {
        for ((pieceIndex, piece) in structureStart.pieces.withIndex()) {
            val placedChunks = placementMap[pieceIndex] ?: return false
            val requiredChunks = piece.boundingBox.toChunkRange()

            // 检查 piece 的所有区块是否都已放置
            requiredChunks.forEach { chunkPos ->
                if (!placedChunks.contains(chunkPos)) {
                    return false
                }
            }
        }
        return true
    }

    /**
     * 为指定区块放置 piece 的一部分(使用 chunkBox 限制)
     * IMPORTANT: Must be called from main thread or scheduled via server.execute
     */
    private fun placePieceForChunk(
        level: ServerLevel,
        structureStart: MutableStructureStart,
        piece: StructurePiece,
        chunkPos: ChunkPos,
        pieceIndex: Int,
        placedChunks: MutableSet<ChunkPos>
    ) {
        // Schedule on main thread to avoid PalettedContainer threading issues
        level.server.execute {
            try {
                // 计算区块的 BoundingBox
                val chunkBox = BoundingBox(
                    chunkPos.minBlockX,
                    level.minBuildHeight,
                    chunkPos.minBlockZ,
                    chunkPos.maxBlockX,
                    level.maxBuildHeight - 1,
                    chunkPos.maxBlockZ
                )

                // 检查 piece 是否与该区块相交
                if (!piece.boundingBox.intersects(chunkBox)) {
                    return@execute
                }

                // Create thread-safe random instance per piece using world seed + position
                val pieceRandom = createPieceRandom(level, piece, chunkPos)

                // 只放置该区块范围内的部分
                piece.postProcess(
                    level,
                    level.structureManager(),
                    level.chunkSource.generator,
                    pieceRandom,
                    chunkBox,
                    chunkPos,
                    piece.boundingBox.center
                )

                // 标记该 piece 已在该区块中放置
                placedChunks.add(chunkPos)

                // 更新该区块的结构 reference
                updateChunkReferencesForChunk(level, structureStart, piece, chunkPos)

            } catch (e: Exception) {
                AsyncStructurePlacer.LOGGER.error(
                    "Failed to place piece {} for chunk {} of structure at {}",
                    pieceIndex, chunkPos, structureStart.chunkPos, e
                )
            }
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
     * Create a WorldgenRandom instance for piece placement
     * Uses Minecraft's standard decoration seed based on chunk position
     * This matches vanilla behavior in ChunkGenerator.applyBiomeDecoration
     */
    private fun createPieceRandom(level: ServerLevel, piece: StructurePiece, chunkPos: ChunkPos): RandomSource {
        val worldgenRandom = WorldgenRandom(level.random)
        worldgenRandom.setLargeFeatureSeed(level.seed, chunkPos.x, chunkPos.z)
        return worldgenRandom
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
