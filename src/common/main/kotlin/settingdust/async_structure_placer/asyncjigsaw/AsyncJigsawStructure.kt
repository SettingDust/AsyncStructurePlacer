package settingdust.async_structure_placer.asyncjigsaw

import net.minecraft.world.level.levelgen.structure.Structure

/**
 * Abstract base class for async Jigsaw structures - implemented by version-specific classes
 */
abstract class AsyncJigsawStructure(
    settings: StructureSettings
) : Structure(settings)
