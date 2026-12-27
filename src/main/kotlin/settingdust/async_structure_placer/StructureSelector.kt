package settingdust.async_structure_placer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.levelgen.LegacyRandomSource
import net.minecraft.world.level.levelgen.WorldgenRandom
import net.minecraft.world.level.levelgen.structure.StructureSet
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.structures.*
import java.util.function.Predicate

/** Selects one structure in vanilla draw order. Storage and cross-set exclusions belong to the caller. */
internal class StructureSelector(private val level: ServerLevel) {
    private val generator = level.chunkSource.generator
    private val state = level.chunkSource.generatorState

    private enum class Capability { JIGSAW, GENERATION_POINT, IMPOSSIBLE, UNKNOWN }

    // Range analysis must not probe non-Jigsaw members of independent sets.
    fun isJigsaw(structure: Structure) =
        structure.javaClass == JigsawStructure::class.java && structure is JigsawStructureAccess

    fun canResolve(structure: Structure) = capability(structure) != Capability.UNKNOWN

    private fun capability(structure: Structure): Capability {
        if (isJigsaw(structure)) return Capability.JIGSAW
        return when (structure.javaClass) {
            // These exact vanilla classes defer building their pieces until after the biome check.
            BuriedTreasureStructure::class.java,
            DesertPyramidStructure::class.java,
            EndCityStructure::class.java,
            IglooStructure::class.java,
            JungleTempleStructure::class.java,
            NetherFortressStructure::class.java,
            NetherFossilStructure::class.java,
            OceanMonumentStructure::class.java,
            OceanRuinStructure::class.java,
            RuinedPortalStructure::class.java,
            ShipwreckStructure::class.java,
            StrongholdStructure::class.java,
            SwampHutStructure::class.java,
            WoodlandMansionStructure::class.java -> Capability.GENERATION_POINT
            // A mineshaft builds its pieces during point discovery. Only a provable miss is safe.
            MineshaftStructure::class.java -> if (generator.biomeSource.possibleBiomes().none(structure.biomes()::contains))
                Capability.IMPOSSIBLE else Capability.UNKNOWN
            else -> Capability.UNKNOWN
        }
    }

    suspend fun select(set: StructureSet, pos: ChunkPos): Selection {
        val entries = set.structures().toMutableList()
        val random = WorldgenRandom(LegacyRandomSource(0))
        random.setLargeFeatureSeed(state.levelSeed, pos.x, pos.z)
        while (entries.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            var ticket = random.nextInt(entries.sumOf { it.weight() })
            val index = entries.indexOfFirst { ticket -= it.weight(); ticket < 0 }
            val entry = entries.removeAt(index)
            val structure = entry.structure().value()
            // Keep every weight until drawn. Unknown candidates require vanilla to replay the entire set.
            when (capability(structure)) {
                Capability.UNKNOWN -> return Selection.Unresolved
                Capability.IMPOSSIBLE -> continue
                Capability.GENERATION_POINT -> if (hasGenerationPoint(structure, pos)) return Selection.Vanilla(entry)
                Capability.JIGSAW -> planJigsaw(structure, pos)?.let { return it }
            }
        }
        return Selection.Exhausted
    }

    private fun hasGenerationPoint(structure: Structure, pos: ChunkPos): Boolean {
        val context = Structure.GenerationContext(
            level.registryAccess(), generator, generator.biomeSource, state.randomState(),
            level.structureManager, state.levelSeed, pos, level, Predicate(structure.biomes()::contains)
        )
        return structure.findValidGenerationPoint(context).isPresent
    }

    private suspend fun planJigsaw(structure: Structure, pos: ChunkPos): Selection.Planned? {
        val predicate = JigsawPlanner(structure as JigsawStructureAccess, currentCoroutineContext().job,
            Predicate(structure.biomes()::contains))
        val start = structure.generate(
            level.registryAccess(), generator, generator.biomeSource, state.randomState(),
            level.structureManager, state.levelSeed, pos, 0, level, predicate
        )
        currentCoroutineContext().ensureActive()
        if (!start.isValid) return null
        start.boundingBox // populate the lazy bounds before sharing
        return Selection.Planned(start)
    }
}
