package settingdust.async_structure_placer.async_jigsaw

import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate

data class PlacementTask(
    val jigsaw: StructureTemplate.StructureBlockInfo,
    val parentPiece: PoolElementStructurePiece,
    val parentRigid: Boolean,
    val parentMinY: Int,
    val depth: Int
)
