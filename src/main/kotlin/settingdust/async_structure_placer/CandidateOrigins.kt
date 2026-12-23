package settingdust.async_structure_placer

import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement

/** Placement candidates only. Callers decide which sets to plan and how far to search. */
internal class CandidateOrigins(private val state: ChunkGeneratorStructureState) {
    fun contains(placement: RandomSpreadStructurePlacement, pos: ChunkPos) =
        placement.isStructureChunk(state, pos.x, pos.z)

    inline fun forEach(
        placement: RandomSpreadStructurePlacement, center: ChunkPos, radius: Int, minDistance: Int = 0,
        visit: (ChunkPos, Int) -> Unit
    ) {
        val spacing = placement.spacing()
        // X then Z preserves the tie order of equally ranked predictions.
        val xs = Math.floorDiv(center.x - radius, spacing)..Math.floorDiv(center.x + radius, spacing)
        val zs = Math.floorDiv(center.z - radius, spacing)..Math.floorDiv(center.z + radius, spacing)
        for (x in xs) for (z in zs) {
            val pos = placement.getPotentialStructureChunk(state.levelSeed, x * spacing, z * spacing)
            val distance = center.getChessboardDistance(pos)
            if (distance in minDistance..radius && contains(placement, pos)) visit(pos, distance)
        }
    }
}
