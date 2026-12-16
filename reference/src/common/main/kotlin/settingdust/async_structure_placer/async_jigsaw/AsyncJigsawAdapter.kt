package settingdust.async_structure_placer.async_jigsaw

import kotlinx.coroutines.Job
import net.minecraft.core.BlockPos
import net.minecraft.world.level.levelgen.WorldGenerationContext
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.Structure
import settingdust.async_structure_placer.util.ServiceLoaderUtil

/**
 * AsyncJigsaw structure adapter interface - handles version-specific API differences
 */
interface AsyncJigsawAdapter {
    companion object : AsyncJigsawAdapter by ServiceLoaderUtil.findService<AsyncJigsawAdapter>()!! {
        fun calculateGenerationPoint(
            structure: AsyncJigsawStructure,
            context: Structure.GenerationContext,
            startPos: BlockPos
        ): BlockPos {
            // Calculate starting height
            val startY = structure.startHeight.sample(
                context.random(),
                WorldGenerationContext(
                    context.chunkGenerator(),
                    context.heightAccessor()
                )
            )

            return BlockPos(startPos.x, startY, startPos.z)
        }
    }

    /**
     * Perform Jigsaw expansion with streaming piece generation
     * Each piece generated will be immediately passed to the callback
     */
    fun expandJigsaw(
        structure: AsyncJigsawStructure,
        context: Structure.GenerationContext,
        startPos: BlockPos,
        onPieceGenerated: (PoolElementStructurePiece) -> Unit
    )

    /**
     * Perform Jigsaw expansion with first piece synchronous, remaining pieces async
     * First piece will be generated synchronously on calling thread
     * Remaining pieces will be generated asynchronously in background
     * 
     * @param onPieceGenerated callback with (piece, isFirst) - isFirst=true for first piece only
     * @return Job for async generation of remaining pieces, or null if only 1 piece
     */
    fun expandJigsawSyncFirst(
        structure: AsyncJigsawStructure,
        context: Structure.GenerationContext,
        startPos: BlockPos,
        onPieceGenerated: (PoolElementStructurePiece, Boolean) -> Unit
    ): Job?
}
