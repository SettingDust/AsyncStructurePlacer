package settingdust.async_structure_placer

import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement

/** Placement candidates only. Callers decide which sets to plan and how far to search. */
internal class CandidateOrigins(private val state: ChunkGeneratorStructureState) {
    fun contains(placement: StructurePlacement, pos: ChunkPos) =
        placement.isStructureChunk(state, pos.x, pos.z)

    inline fun forEach(
        placement: StructurePlacement, center: ChunkPos, radius: Int, minDistance: Int = 0,
        fallbackBudget: Int = Int.MAX_VALUE,
        visit: (ChunkPos, Int) -> Unit
    ) {
        // Subclasses may accept more than one origin per grid cell.
        if (placement !is RandomSpreadStructurePlacement || placement.javaClass != RandomSpreadStructurePlacement::class.java) {
            var remaining = fallbackBudget
            for (distance in minDistance..radius) {
                for (dx in -distance..distance) {
                    val stride = if (dx == -distance || dx == distance) 1 else 2 * distance
                    for (dz in -distance..distance step stride) {
                        if (remaining-- <= 0) return
                        val x = center.x + dx
                        val z = center.z + dz
                        if (placement.isStructureChunk(state, x, z)) visit(ChunkPos(x, z), distance)
                    }
                }
            }
            return
        }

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
