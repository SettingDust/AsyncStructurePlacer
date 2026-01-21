package settingdust.async_structure_placer.v1_21.asyncjigsaw

import kotlinx.coroutines.Job
import net.minecraft.core.BlockPos
import net.minecraft.world.level.levelgen.WorldGenerationContext
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.Structure
import settingdust.async_structure_placer.asyncjigsaw.AsyncJigsawAdapter

/**
 * 1.21.1 implementation of AsyncJigsaw adapter
 */
class AsyncJigsawAdapter : AsyncJigsawAdapter {
    override fun expandJigsaw(
        structure: settingdust.async_structure_placer.asyncjigsaw.AsyncJigsawStructure,
        context: Structure.GenerationContext,
        startPos: BlockPos,
        onPieceGenerated: (PoolElementStructurePiece) -> Unit
    ) {
        val asyncStructure = structure as AsyncJigsawStructure

        // Calculate starting height
        val startY = asyncStructure.startHeight.sample(
            context.random(),
            WorldGenerationContext(context.chunkGenerator(), context.heightAccessor())
        )
        
        val actualStartPos = BlockPos(startPos.x, startY, startPos.z)
        
        // Call custom Jigsaw expansion with streaming callback
        CustomJigsawPlacement.expandJigsaw(
            context,
            asyncStructure.startPool,
            asyncStructure.startJigsawName,
            asyncStructure.maxDepth,
            actualStartPos,
            asyncStructure.useExpansionHack,
            asyncStructure.projectStartToHeightmap,
            asyncStructure.maxDistanceFromCenter,
            asyncStructure.poolAliasLookup,
            asyncStructure.dimensionPadding,
            asyncStructure.liquidSettings,
            onPieceGenerated
        )
    }
    
    override fun expandJigsawSyncFirst(
        structure: settingdust.async_structure_placer.asyncjigsaw.AsyncJigsawStructure,
        context: Structure.GenerationContext,
        startPos: BlockPos,
        onPieceGenerated: (PoolElementStructurePiece, Boolean) -> Unit
    ): Job? {
        val asyncStructure = structure as AsyncJigsawStructure

        // Calculate starting height
        val startY = asyncStructure.startHeight.sample(
            context.random(),
            WorldGenerationContext(context.chunkGenerator(), context.heightAccessor())
        )
        
        val actualStartPos = BlockPos(startPos.x, startY, startPos.z)
        
        // Call custom Jigsaw expansion with sync-first mode
        return CustomJigsawPlacement.expandJigsawSyncFirst(
            context,
            asyncStructure.startPool,
            asyncStructure.startJigsawName,
            asyncStructure.maxDepth,
            actualStartPos,
            asyncStructure.useExpansionHack,
            asyncStructure.projectStartToHeightmap,
            asyncStructure.maxDistanceFromCenter,
            asyncStructure.poolAliasLookup,
            asyncStructure.dimensionPadding,
            asyncStructure.liquidSettings,
            onPieceGenerated
        )
    }
}
