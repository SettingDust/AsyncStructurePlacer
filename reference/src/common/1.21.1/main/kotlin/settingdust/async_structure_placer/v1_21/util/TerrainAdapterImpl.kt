package settingdust.async_structure_placer.v1_21.util

import net.minecraft.core.BlockPos
import net.minecraft.world.level.WorldGenLevel
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment
import settingdust.async_structure_placer.util.AbstractTerrainAdapterStrategy
import kotlin.math.max

class TerrainAdapterImpl : AbstractTerrainAdapterStrategy() {

    override fun handleAdjustment(
        level: WorldGenLevel,
        x: Int,
        z: Int,
        pieceY: Int,
        dx: Int,
        dz: Int,
        adjustment: TerrainAdjustment,
        fillState: BlockState?
    ) {
        when (adjustment) {
            TerrainAdjustment.BURY -> {
                val contribution = computeBeardContribution(dx, 0, dz)
                if (contribution > 0.01) {
                    val topY = pieceY
                    val bottomY = max(level.minBuildHeight, pieceY - 20)
                    fillColumn(level, x, z, topY, bottomY, fillState)
                }
            }

            TerrainAdjustment.BEARD_THIN, TerrainAdjustment.BEARD_BOX -> {
                val contribution = computeBeardContribution(dx, 0, dz)
                if (contribution > 0.001) {
                    val topY = pieceY - 1
                    val bottomY = max(level.minBuildHeight, pieceY - 10)

                    for (y in topY downTo bottomY) {
                        val pos = BlockPos(x, y, z)
                        val state = level.getBlockState(pos)
                        if (state.isAir || !state.isCollisionShapeFullBlock(level, pos)) {
                            val dy = pieceY - y
                            val beardY = computeBeardContribution(dx, dy, dz)

                            if (beardY > 0.1) {
                                level.setBlock(pos, fillState ?: Blocks.STONE.defaultBlockState(), 3)
                            }
                        } else {
                            break
                        }
                    }
                }
            }

            TerrainAdjustment.ENCAPSULATE -> {
                val contribution = getBuryContribution(dx.toDouble() / 2.0, 0.0, dz.toDouble() / 2.0)
                if (contribution > 0.01) {
                    val topY = pieceY
                    val bottomY = max(level.minBuildHeight, pieceY - 20)
                    fillColumn(level, x, z, topY, bottomY, fillState)
                }
            }

            TerrainAdjustment.NONE -> {}
        }
    }
}

