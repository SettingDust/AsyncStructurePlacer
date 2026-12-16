package settingdust.async_structure_placer.async_jigsaw

import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.WorldGenRegion
import net.minecraft.util.RandomSource
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.WorldGenLevel
import net.minecraft.world.level.levelgen.WorldgenRandom
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.StructurePiece
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.util.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * 流式放置器 - 监听区块加载并流式放置结构 pieces
 */
object StreamingPlacer {
    /**
     * 当规划完成时调用
     */
    @JvmStatic
    fun onPlanningCompleted(level: ServerLevel, structureStart: MutableStructureStart) {
        val dimension = level.dimension().location()
        val context = AsyncStructureContext.get(dimension)

        // Ensure persistent data is linked
        context.ensurePersistentData(level)

        context.pendingStructures[structureStart.chunkPos] = structureStart
        ensurePlacementMap(context, structureStart)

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
    fun onPieceAdded(
        level: WorldGenLevel,
        structureStart: MutableStructureStart,
        piece: StructurePiece
    ) {
        val dimension = level.level.dimension().location()
        val context = AsyncStructureContext.get(dimension)

        // Initialize placement tracking for this piece
        val placementMap = ensurePlacementMap(context, structureStart)
        val pieceIndex = structureStart.pieces.indexOf(piece)
        if (pieceIndex < 0) return

        val chunkRange = piece.boundingBox.toChunkRange()

        chunkRange.forEach { chunkPos ->
            try {
                val existingChunk = level.chunkSource.getChunkNow(chunkPos.x, chunkPos.z)
                val chunk = when {
                    existingChunk != null -> existingChunk
                    chunkPos == structureStart.chunkPos -> null
                    else -> ChunkAdapter.getEmptyChunk(level, chunkPos)
                }

                if (chunk != null) {
                    // 1. Add structure reference
                    val sectionPos = SectionPos.bottomOf(chunk)
                    level.level.structureManager().addReferenceForStructure(
                        sectionPos,
                        structureStart.structure,
                        ChunkPos.asLong(structureStart.chunkPos.x, structureStart.chunkPos.z),
                        chunk
                    )

                    // 3. If chunk is at FEATURES stage, place immediately on main thread
                    if (ChunkAdapter.isFeaturesOrAfter(chunk)) {
                        val placedChunks = placementMap[pieceIndex] ?: return@forEach
                        if (!placedChunks.contains(chunkPos)) {
                            placePieceForChunk(level, structureStart, piece, chunkPos, pieceIndex, placedChunks)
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
            if (chunk != null && ChunkAdapter.isFeaturesOrAfter(chunk)) {
                checkAndPlacePieces(level, structureStart, chunkPos)
            }
        }
    }

    /**
     * 检查并放置涉及指定区块的 pieces
     * 只需要区块加载即可放置,不需要等待piece的所有区块都加载
     */
    private fun checkAndPlacePieces(level: WorldGenLevel, structureStart: MutableStructureStart, chunkPos: ChunkPos) {
        val dimension = level.level.dimension().location()
        val context = AsyncStructureContext.get(dimension)
        val placementMap = ensurePlacementMap(context, structureStart)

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
            context.pendingStructures.remove(structureStart.chunkPos)
            context.placedPiecesPerChunk.remove(structureStart.chunkPos)

            // Clean up persistent history as structure is fully generated
            context.blockPlacementHistory.remove(structureStart.structure to structureStart.chunkPos)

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

    private fun placePieceForChunk(
        level: WorldGenLevel,
        structureStart: MutableStructureStart,
        piece: StructurePiece,
        chunkPos: ChunkPos,
        pieceIndex: Int,
        placedChunks: MutableSet<ChunkPos>
    ) {
        if (level is WorldGenRegion) {
            // Run directly on current thread (worker thread)
            doPlacePiece(level, structureStart, piece, chunkPos, pieceIndex, placedChunks)
        } else {
            // Schedule on main thread to avoid PalettedContainer threading issues
            level.getLevel().server.execute {
                doPlacePiece(level, structureStart, piece, chunkPos, pieceIndex, placedChunks)
            }
        }
    }

    private fun doPlacePiece(
        level: WorldGenLevel,
        structureStart: MutableStructureStart,
        piece: StructurePiece,
        chunkPos: ChunkPos,
        pieceIndex: Int,
        placedChunks: MutableSet<ChunkPos>
    ) {
        // Set generation context for feature tracking
        AsyncStructureContext.currentGenerationContext.set(structureStart.structure to structureStart.chunkPos)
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

            // Create thread-safe random instance per piece using world seed + position
            // createPieceRandom requires ServerLevel for seed. level.getLevel() provides it.
            val pieceRandom = createPieceRandom(level.getLevel(), piece, chunkPos)

            val context = AsyncStructureContext.get(level.getLevel().dimension().location())

            // Feature Rollback: Undo placement to reveal ground for correct adaptation
            val adaptBox = BoundingBox(
                piece.boundingBox.minX(),
                piece.boundingBox.minY(),
                piece.boundingBox.minZ(),
                piece.boundingBox.maxX(),
                piece.boundingBox.maxY(),
                piece.boundingBox.maxZ()
            )

            context.rollback(level, structureStart.structure, structureStart.chunkPos, adaptBox)

            // Apply terrain adaptation
            // Only for Jigsaw pieces which might have terrain adjustment
            if (piece is PoolElementStructurePiece) {
                // We need to use a specialized terrain adapter that can handle partial chunks if needed
                // But generally terrain adaptation happens on the whole piece bounds.
                // However, we only have access to the current chunk's blocks.
                // If the piece spans multiple chunks, we might be adapting terrain in a chunk that is not fully loaded?
                // checkAndPlaceForLoadedChunks ensures we only place in loaded chunks.
                // TerrainAdapter checks block accessibility.

                TerrainAdapter.adapt(level, piece, structureStart.structure)
            }

            // Place the piece
            // postProcess places blocks.
            // We need to ensure it only modifies the current chunk or we handle cross-chunk writes safely.
            // With StructureManagerMixin, cross-chunk writes are redirected to ServerLevel if needed,
            // or we rely on WorldGenRegion throwing/ignoring if out of bounds.
            // But WorldGenRegion allows some margin.
            piece.postProcess(
                level,
                level.getLevel().structureManager(),
                level.getLevel().chunkSource.generator,
                pieceRandom,
                chunkBox,
                structureStart.chunkPos,
                structureStart.pieces.first().boundingBox.bottomCenter()
            )

            placedChunks.add(chunkPos)
        } finally {
            AsyncStructureContext.currentGenerationContext.remove()
        }
    }

    /**
     * Update chunk references for a single chunk
     */
    private fun updateChunkReferencesForChunk(
        level: WorldGenLevel,
        structureStart: MutableStructureStart,
        chunkPos: ChunkPos
    ) {
        val chunk = if (level is ServerLevel) {
            level.chunkSource.getChunkNow(chunkPos.x, chunkPos.z)
        } else {
            if (level.hasChunk(chunkPos.x, chunkPos.z)) level.getChunk(chunkPos.x, chunkPos.z) else null
        }

        if (chunk != null) {
            val sectionPos = SectionPos.bottomOf(chunk)
            level.getLevel().structureManager().addReferenceForStructure(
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
    fun cleanup(dimension: net.minecraft.resources.ResourceLocation, centerChunk: ChunkPos, radius: Int) {
        val context = AsyncStructureContext.get(dimension)
        context.pendingStructures.keys.removeIf { pos ->
            abs(pos.x - centerChunk.x) > radius || abs(pos.z - centerChunk.z) > radius
        }
        context.placedPiecesPerChunk.keys.removeIf { pos ->
            abs(pos.x - centerChunk.x) > radius || abs(pos.z - centerChunk.z) > radius
        }
    }

    @JvmStatic
    fun onChunkFeatures(level: WorldGenLevel, chunkPos: ChunkPos) {
        val dimension = level.level.dimension().location()
        val context = AsyncStructureContext.get(dimension)

        // Get structures that have parts in this chunk
        // We can iterate pending structures to find any that intersect this chunk
        val structures = context.pendingStructures.values.toList()

        for (structureStart in structures) {
            checkAndPlacePieces(level, structureStart, chunkPos)
        }
    }

    private fun ensurePlacementMap(
        context: DimensionStructureContext,
        structureStart: MutableStructureStart
    ): ConcurrentHashMap<Int, MutableSet<ChunkPos>> {
        val placementMap = context.placedPiecesPerChunk.getOrPut(structureStart.chunkPos) { ConcurrentHashMap() }
        for (index in structureStart.pieces.indices) {
            placementMap.putIfAbsent(index, ConcurrentHashMap.newKeySet())
        }
        return placementMap
    }

    private fun BoundingBox.bottomCenter(): BlockPos = BlockPos((maxX() - minX()) / 2, minY(), (maxZ() - minZ()) / 2)
}

