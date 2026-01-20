package settingdust.async_structure_placer.util

import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import net.minecraft.core.BlockPos
import net.minecraft.core.QuartPos
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkGenerator
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState
import net.minecraft.world.level.levelgen.LegacyRandomSource
import net.minecraft.world.level.levelgen.RandomState
import net.minecraft.world.level.levelgen.WorldgenRandom
import net.minecraft.world.level.levelgen.structure.StructureSet.StructureSelectionEntry
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement

object StructurePredictor {
    data class StructureInfo(val pos: BlockPos, val id: ResourceLocation)

    @JvmStatic
    @JvmOverloads
    fun predictStructuresInRect(
        generator: ChunkGenerator,
        state: ChunkGeneratorStructureState,
        randomState: RandomState,
        seed: Long,
        minChunkX: Int,
        minChunkZ: Int,
        maxChunkX: Int,
        maxChunkZ: Int,
        biomePrefilter: Boolean = true
    ): List<StructureInfo> = runBlocking {
        predictStructuresInRectAsync(
            generator,
            state,
            randomState,
            seed,
            minChunkX,
            minChunkZ,
            maxChunkX,
            maxChunkZ,
            biomePrefilter
        )
    }

    suspend fun predictStructuresInRectAsync(
        generator: ChunkGenerator,
        state: ChunkGeneratorStructureState,
        randomState: RandomState,
        seed: Long,
        minChunkX: Int,
        minChunkZ: Int,
        maxChunkX: Int,
        maxChunkZ: Int,
        biomePrefilter: Boolean = true
    ): List<StructureInfo> {
        val biomeSource = generator.biomeSource
        val possibleSets = state.possibleStructureSets()

        return possibleSets.asFlow().concurrent().flatMap { holder ->
            val result = mutableListOf<StructureInfo>()
            val set = holder.value()
            val placement = set.placement()
            val entries = set.structures()

            fun processChunk(cp: ChunkPos) {
                if (cp.x in minChunkX..maxChunkX && cp.z in minChunkZ..maxChunkZ) {
                    if (placement.isStructureChunk(state, cp.x, cp.z)) {
                        val match = selectWeightedStructure(entries, seed, cp, generator, randomState, biomePrefilter)
                        match?.structure()?.unwrapKey()?.ifPresent {
                            result.add(StructureInfo(placement.getLocatePos(cp), it.location()))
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
        biomePrefilter: Boolean
    ): StructureSelectionEntry? {
        if (entries.isEmpty()) return null
        if (entries.size == 1) {
            val entry = entries[0]
            return if (isValidBiome(entry, pos, generator, randomState, biomePrefilter)) entry else null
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
            if (isValidBiome(entry, pos, generator, randomState, biomePrefilter)) {
                return entry
            }

            availableEntries.removeAt(selectedIndex)
            totalWeight -= entry.weight()
        }

        return null
    }

    private fun isValidBiome(
        entry: StructureSelectionEntry,
        pos: ChunkPos,
        generator: ChunkGenerator,
        randomState: RandomState,
        biomePrefilter: Boolean
    ): Boolean {
        if (!biomePrefilter) return true
        val locatePos = pos.middleBlockPosition(64) // 粗略估算定位点
        val qx = QuartPos.fromBlock(locatePos.x)
        val qz = QuartPos.fromBlock(locatePos.z)
        val sample = generator.biomeSource.getNoiseBiome(qx, QuartPos.fromBlock(64), qz, randomState.sampler())
        return entry.structure().value().biomes().contains(sample)
    }

    private fun ChunkPos.middleBlockPosition(y: Int) = BlockPos(getMiddleBlockX(), y, getMiddleBlockZ())
}