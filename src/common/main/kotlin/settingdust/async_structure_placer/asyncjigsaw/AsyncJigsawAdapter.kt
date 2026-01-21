package settingdust.async_structure_placer.asyncjigsaw

import net.minecraft.core.BlockPos
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.Structure

/**
 * AsyncJigsaw structure adapter interface - handles version-specific API differences
 */
interface AsyncJigsawAdapter {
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
}
