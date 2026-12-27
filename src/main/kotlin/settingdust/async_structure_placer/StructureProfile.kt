package settingdust.async_structure_placer

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.server.level.ServerLevel
import net.minecraft.util.RandomSource
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment
import net.minecraft.world.level.levelgen.structure.pools.*
import kotlin.math.abs

internal data class RootBounds(val extent: Int, val offset: Int) {
    fun union(other: RootBounds) = RootBounds(maxOf(extent, other.extent), maxOf(offset, other.offset))

    companion object {
        fun of(box: BoundingBox, named: Boolean): RootBounds {
            // A named anchor can be anywhere in the rotated box, including in another
            // palette. Bound both extremes instead of sampling one shuffled connector.
            fun axis(low: Int, high: Int): RootBounds {
                if (named) return RootBounds(high - low, Math.ceilDiv(high - low, 2))
                // Java divides world coordinates toward zero. Cover both signs of the origin.
                return RootBounds(maxOf(abs(low), abs(high)), Math.ceilDiv(abs(low + high), 2))
            }
            return axis(box.minX(), box.maxX()).union(axis(box.minZ(), box.maxZ()))
        }
    }
}

internal data class StructureProfile(
    val depth: Int, val distance: Int, val root: RootBounds, val margin: Int, val estimated: Boolean
) {
    val radius = Math.ceilDiv(maxOf(root.extent, root.offset + distance) + margin, 16)

    companion object {
        fun analyze(level: ServerLevel, structure: Structure, range: JigsawStructureAccess): StructureProfile {
            val registry = level.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL)
            val pools = mutableSetOf(range.aspPool().value())
            var estimated = false
            // The root can be remapped by a random alias. Include every possible target.
            for (binding in range.aspAliases()) {
                binding.allTargets().forEach { key ->
                    val pool = registry.getOptional(key).orElse(null)
                    if (pool == null) estimated = true else pools.add(pool)
                }
            }
            val random = RandomSource.create(0L)
            var bounds = RootBounds(0, 0)
            var hasRoot = false
            var custom = false
            for (element in pools.flatMap { it.getShuffledTemplates(random) }.distinct()) {
                if (element === EmptyPoolElement.INSTANCE) continue
                hasRoot = true
                // Composite children and feature writes are opaque. Do not widen their search budget.
                when (element.javaClass) {
                    SinglePoolElement::class.java, LegacySinglePoolElement::class.java -> Unit
                    ListPoolElement::class.java, FeaturePoolElement::class.java -> estimated = true
                    else -> custom = true
                }
                for (rotation in Rotation.values()) {
                    val box = element.getBoundingBox(level.structureManager, BlockPos.ZERO, rotation)
                    bounds = bounds.union(RootBounds.of(box, range.aspAnchor().isPresent))
                }
            }
            // Custom elements may have position-dependent boxes. Keep the old allowance as a floor.
            if (custom) bounds = bounds.union(RootBounds(48, 48))
            val margin = if (structure.terrainAdaptation() == TerrainAdjustment.NONE) 0 else 12
            return StructureProfile(range.aspDepth(), range.aspDistance(), bounds, margin, estimated || custom || !hasRoot)
        }
    }
}

internal fun Structure.jigsawProfile(level: ServerLevel): StructureProfile =
    StructureProfile.analyze(level, this, this as JigsawStructureAccess)
