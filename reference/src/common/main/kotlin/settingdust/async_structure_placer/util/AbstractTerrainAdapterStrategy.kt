package settingdust.async_structure_placer.util

import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.level.WorldGenLevel
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructurePiece
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool
import kotlin.math.exp
import kotlin.math.max

abstract class AbstractTerrainAdapterStrategy : TerrainAdapterStrategy {
    protected val BEARD_KERNEL_RADIUS = 12

    override fun adapt(level: WorldGenLevel, piece: StructurePiece, structure: Structure) {
        val structureAdjustment = structure.terrainAdaptation()
        if (structureAdjustment == TerrainAdjustment.NONE) return

        var groundDelta = 0

        if (piece is PoolElementStructurePiece) {
            val projection = piece.element.projection
            if (projection == StructureTemplatePool.Projection.RIGID) {
                groundDelta = piece.groundLevelDelta
            } else {
                return
            }
        }

        val box = piece.boundingBox

        val minX = box.minX() - BEARD_KERNEL_RADIUS
        val maxX = box.maxX() + BEARD_KERNEL_RADIUS
        val minZ = box.minZ() - BEARD_KERNEL_RADIUS
        val maxZ = box.maxZ() + BEARD_KERNEL_RADIUS

        val pieceY = box.minY() + groundDelta
        val centerX = (box.minX() + box.maxX()) / 2
        val centerZ = (box.minZ() + box.maxZ()) / 2
        val fillState = findGroundState(level, centerX, centerZ, pieceY)

        for (x in minX..maxX) {
            for (z in minZ..maxZ) {
                val dx = max(0, max(box.minX() - x, x - box.maxX()))
                val dz = max(0, max(box.minZ() - z, z - box.maxZ()))

                handleAdjustment(level, x, z, pieceY, dx, dz, structureAdjustment, fillState)
            }
        }
    }

    protected abstract fun handleAdjustment(
        level: WorldGenLevel,
        x: Int,
        z: Int,
        pieceY: Int,
        dx: Int,
        dz: Int,
        adjustment: TerrainAdjustment,
        fillState: BlockState?
    )

    protected fun computeBeardContribution(x: Int, y: Int, z: Int): Double {
        val d0 = Mth.lengthSquared(x.toDouble(), y.toDouble() + 0.5, z.toDouble())
        return exp(-d0 / 16.0)
    }

    protected fun getBuryContribution(x: Double, y: Double, z: Double): Double {
        val d0 = Mth.length(x, y, z)
        return Mth.clampedMap(d0, 0.0, 6.0, 1.0, 0.0)
    }

    protected fun findGroundState(level: WorldGenLevel, x: Int, z: Int, startY: Int): BlockState? {
        val mutablePos = BlockPos.MutableBlockPos(x, startY, z)
        for (y in startY downTo level.minBuildHeight) {
            mutablePos.setY(y)
            val state = level.getBlockState(mutablePos)
            if (!state.isAir && state.isCollisionShapeFullBlock(level, mutablePos)) {
                return state
            }
        }
        return null
    }

    protected fun fillColumn(level: WorldGenLevel, x: Int, z: Int, topY: Int, bottomY: Int, fillState: BlockState?) {
        if (fillState == null) return

        val mutablePos = BlockPos.MutableBlockPos(x, topY, z)
        
        // Fill the column
        for (y in topY downTo bottomY) {
            mutablePos.setY(y)
            val state = level.getBlockState(mutablePos)
            
            // If it's air or not a full block (vegetation), replace it.
            // But stop if we hit a full block (that is not the one we are placing? No, we merge)
            if (state.isAir || !state.isCollisionShapeFullBlock(level, mutablePos)) {
                level.setBlock(mutablePos, fillState, 3)
            } else {
                // We hit solid ground.
                break
            }
        }
    }
}
