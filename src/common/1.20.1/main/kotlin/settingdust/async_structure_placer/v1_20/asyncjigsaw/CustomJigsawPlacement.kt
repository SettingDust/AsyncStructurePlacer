package settingdust.async_structure_placer.v1_20.asyncjigsaw

import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool
import java.util.*

/**
 * Custom Jigsaw placement logic with streaming piece generation
 * Based on vanilla JigsawPlacement but modified to call callback for each piece
 */
object CustomJigsawPlacement {
    
    /**
     * Expand jigsaw structure with streaming piece generation
     * Each piece will be passed to onPieceGenerated callback as it's generated
     */
    fun expandJigsaw(
        context: Structure.GenerationContext,
        startPool: Holder<StructureTemplatePool>,
        startJigsawName: Optional<ResourceLocation>,
        maxDepth: Int,
        startPos: BlockPos,
        useExpansionHack: Boolean,
        projectStartToHeightmap: Optional<Heightmap.Types>,
        maxDistanceFromCenter: Int,
        onPieceGenerated: (PoolElementStructurePiece) -> Unit
    ) {
        // TODO: Implement custom Jigsaw expansion logic
        // For now, use vanilla implementation and call callback for each piece
        
        val stub = net.minecraft.world.level.levelgen.structure.structures.JigsawPlacement.addPieces(
            context,
            startPool,
            startJigsawName,
            maxDepth,
            startPos,
            useExpansionHack,
            projectStartToHeightmap,
            maxDistanceFromCenter
        )
        
        if (stub.isPresent) {
            val piecesBuilder = stub.get().piecesBuilder
            piecesBuilder.build().pieces().forEach { piece ->
                if (piece is PoolElementStructurePiece) {
                    onPieceGenerated(piece)
                }
            }
        }
    }
}
