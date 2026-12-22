package settingdust.async_structure_placer

import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement

/** Placement candidates only. Callers decide which sets to plan and how far to search. */
internal class CandidateOrigins(private val state: ChunkGeneratorStructureState) {
    fun contains(placement: StructurePlacement, pos: ChunkPos) =
        placement.isStructureChunk(state, pos.x, pos.z)

    inline fun forEach(
        placement: StructurePlacement, center: ChunkPos, radius: Int, minDistance: Int = 0,
        visit: (ChunkPos, Int) -> Unit
    ) {
        when (placement) {
            is RandomSpreadStructurePlacement -> {
                val spacing = placement.spacing()
                // X then Z preserves the tie order of equally ranked predictions.
                val xs = Math.floorDiv(center.x - radius, spacing)..Math.floorDiv(center.x + radius, spacing)
                val zs = Math.floorDiv(center.z - radius, spacing)..Math.floorDiv(center.z + radius, spacing)
                for (x in xs) for (z in zs) {
                    val pos = placement.getPotentialStructureChunk(state.levelSeed, x * spacing, z * spacing)
                    accept(placement, center, pos, radius, minDistance, visit)
                }
            }
            is ConcentricRingsStructurePlacement -> {
                val positions = checkNotNull(state.getRingPositionsFor(placement)) { "Missing ring positions" }
                for (pos in positions.distinct()) accept(placement, center, pos, radius, minDistance, visit)
            }
            else -> error("Unsupported structure placement: ${placement.javaClass.name}")
        }
    }

    private inline fun accept(
        placement: StructurePlacement, center: ChunkPos, pos: ChunkPos, radius: Int, minDistance: Int,
        visit: (ChunkPos, Int) -> Unit
    ) {
        val distance = center.getChessboardDistance(pos)
        if (distance in minDistance..radius && contains(placement, pos)) visit(pos, distance)
    }
}
