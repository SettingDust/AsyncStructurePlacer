package settingdust.async_structure_placer.util

import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emptyFlow
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.RegistryAccess
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.LevelHeightAccessor
import net.minecraft.world.level.chunk.ChunkGenerator
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState
import net.minecraft.world.level.levelgen.LegacyRandomSource
import net.minecraft.world.level.levelgen.RandomState
import net.minecraft.world.level.levelgen.WorldgenRandom
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructureSet.StructureSelectionEntry
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager

object StructurePredictor {
    data class StructureInfo(
        val pos: ChunkPos,
        val holder: Holder<Structure>,
        val stub: Structure.GenerationStub
    )

    suspend fun predictStructures(
        generator: ChunkGenerator,
        state: ChunkGeneratorStructureState,
        randomState: RandomState,
        seed: Long,
        minChunkX: Int,
        minChunkZ: Int,
        maxChunkX: Int,
        maxChunkZ: Int,
        registryAccess: RegistryAccess,
        structureTemplateManager: StructureTemplateManager,
        heightAccessor: LevelHeightAccessor
    ): List<StructureInfo> {
        val biomeSource = generator.biomeSource
        val possibleSets = state.possibleStructureSets()

        return possibleSets.asFlow().concurrent().flatMap { holder ->
            val result = mutableListOf<StructureInfo>()
            val set = holder.value()
            val placement = set.placement()
            val entries = set.structures()

            fun processChunk(pos: ChunkPos) {
                if (pos.x in minChunkX..maxChunkX && pos.z in minChunkZ..maxChunkZ) {
                    if (placement.isStructureChunk(state, pos.x, pos.z)) {
                        val stubResult = selectWeightedStructure(
                            entries,
                            seed,
                            pos,
                            generator,
                            randomState,
                            registryAccess,
                            structureTemplateManager,
                            heightAccessor
                        )
                        stubResult?.let { (entry, stub) ->
                            result.add(StructureInfo(pos, entry.structure(), stub))
                        }
                    }
                }
            }

            if (placement is ConcentricRingsStructurePlacement) {
                val ring = state.getRingPositionsFor(placement) ?: return@flatMap emptyFlow()
                for (cp in ring) {
                    processChunk(cp)
                }
            } else if (placement is RandomSpreadStructurePlacement) {
                val spacing = placement.spacing()
                val startI = Math.floorDiv(minChunkX, spacing)
                val endI = Math.floorDiv(maxChunkX, spacing)
                val startJ = Math.floorDiv(minChunkZ, spacing)
                val endJ = Math.floorDiv(maxChunkZ, spacing)

                for (i in startI..endI) {
                    for (j in startJ..endJ) {
                        val candidate = placement.getPotentialStructureChunk(seed, i * spacing, j * spacing)
                        processChunk(candidate)
                    }
                }
            }
            result.asFlow()
        }.toList()
    }

    private fun selectWeightedStructure(
        entries: List<StructureSelectionEntry>,
        seed: Long,
        pos: ChunkPos,
        generator: ChunkGenerator,
        randomState: RandomState,
        registryAccess: RegistryAccess,
        structureTemplateManager: StructureTemplateManager,
        heightAccessor: LevelHeightAccessor
    ): Pair<StructureSelectionEntry, Structure.GenerationStub>? {
        if (entries.isEmpty()) return null
        if (entries.size == 1) {
            val entry = entries[0]
            val stub = findStub(
                entry,
                seed,
                pos,
                generator,
                randomState,
                registryAccess,
                structureTemplateManager,
                heightAccessor
            )
            return if (stub != null) entry to stub else null
        }

        val random = WorldgenRandom(LegacyRandomSource(0L))
        random.setLargeFeatureSeed(seed, pos.x, pos.z)

        val availableEntries = entries.toMutableList()
        var totalWeight = availableEntries.sumOf { it.weight() }

        while (availableEntries.isNotEmpty()) {
            var threshold = random.nextInt(totalWeight)
            var selectedIndex = -1
            for (i in availableEntries.indices) {
                threshold -= availableEntries[i].weight()
                if (threshold < 0) {
                    selectedIndex = i
                    break
                }
            }

            val entry = availableEntries[selectedIndex]
            val stub = findStub(
                entry,
                seed,
                pos,
                generator,
                randomState,
                registryAccess,
                structureTemplateManager,
                heightAccessor
            )
            if (stub != null) {
                return entry to stub
            }

            availableEntries.removeAt(selectedIndex)
            totalWeight -= entry.weight()
        }

        return null
    }

    private fun findStub(
        entry: StructureSelectionEntry,
        seed: Long,
        pos: ChunkPos,
        generator: ChunkGenerator,
        randomState: RandomState,
        registryAccess: RegistryAccess,
        structureTemplateManager: StructureTemplateManager,
        heightAccessor: LevelHeightAccessor
    ): Structure.GenerationStub? {
        val structure = entry.structure().value()
        val context = Structure.GenerationContext(
            registryAccess,
            generator,
            generator.biomeSource,
            randomState,
            structureTemplateManager,
            seed,
            pos,
            heightAccessor
        ) { structure.biomes().contains(it) }
        return structure.findValidGenerationPoint(context).orElse(null)
    }

    private fun ChunkPos.middleBlockPosition(y: Int) = BlockPos(middleBlockX, y, middleBlockZ)
}