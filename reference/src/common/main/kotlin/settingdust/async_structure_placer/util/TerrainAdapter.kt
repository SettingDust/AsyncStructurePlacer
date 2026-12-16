package settingdust.async_structure_placer.util

import net.minecraft.core.BlockPos
import net.minecraft.world.level.WorldGenLevel
import net.minecraft.world.level.block.Blocks.AIR
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructurePiece
import java.util.*

interface TerrainAdapterStrategy {
    fun adapt(level: WorldGenLevel, piece: StructurePiece, structure: Structure)
}

object TerrainAdapter {
    private val strategy: TerrainAdapterStrategy by lazy {
        ServiceLoaderUtil.load<TerrainAdapterStrategy>()
            .findFirst()
            .orElseThrow { IllegalStateException("No TerrainAdapterStrategy found") }
    }

    fun adapt(level: WorldGenLevel, piece: StructurePiece, structure: Structure) {
        strategy.adapt(level, piece, structure)
    }
}
