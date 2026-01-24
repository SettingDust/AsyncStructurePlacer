package settingdust.async_structure_placer.structure_predictor

import kotlinx.coroutines.flow.asFlow
import net.minecraft.core.Holder
import net.minecraft.core.RegistryAccess
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.LevelHeightAccessor
import net.minecraft.world.level.chunk.ChunkGenerator
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState
import net.minecraft.world.level.levelgen.LegacyRandomSource
import net.minecraft.world.level.levelgen.RandomState
import net.minecraft.world.level.levelgen.WorldgenRandom
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructureSet.StructureSelectionEntry
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.AsyncStructurePlacerConfig
import settingdust.async_structure_placer.util.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max

object StructurePredictor {
    private val warnedPlacements = ConcurrentHashMap.newKeySet<Class<*>>()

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
        heightAccessor: LevelHeightAccessor,
        centerChunk: ChunkPos? = null
    ): List<StructureInfo> {
        val possibleSets = state.possibleStructureSets()
        val config = AsyncStructurePlacerConfig.instance
        val defaultRange = config.defaultPredicationRange.get()

        return possibleSets.asFlow().concurrent().flatMap { holder ->
            val result = mutableListOf<StructureInfo>()
            val set = holder.value()
            val placement = set.placement()
            val entries = set.structures()

            // Calculate max range for this structure set
            val setRange = entries.maxOfOrNull { entry ->
                entry.structure().unwrapKey().map { key -> config.predicationRange[key.location()] ?: defaultRange }
                    .orElse(defaultRange)
            } ?: defaultRange

            fun processChunk(pos: ChunkPos) {
                // Filter by distance if center is provided and specific range is set
                if (centerChunk != null) {
                    val dist =
                        max(abs(pos.x - centerChunk.x), abs(pos.z - centerChunk.z))
                    if (dist > setRange) return
                }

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
                            if (heightAccessor is ServerLevel) {
                                val chunk = ChunkAdapter.getStructureStartsChunk(heightAccessor, pos, false)
                                val start = chunk?.getStartForStructure(entry.structure().value())
                                if (start != null && start.isValid) {
                                    return@let
                                }
                            }
                            result.add(StructureInfo(pos, entry.structure(), stub))
                        }
                    }
                }
            }

            val strategy = StructurePlacementStrategyRegistry.get(placement::class.java)
            if (strategy != null) {
                val potentialChunks = strategy.getPotentialChunks(
                    placement,
                    state,
                    seed,
                    minChunkX,
                    minChunkZ,
                    maxChunkX,
                    maxChunkZ
                )
                for (cp in potentialChunks) {
                    processChunk(cp)
                }
            } else {
                // Fallback: iterate all chunks in range if no strategy is available
                // This is slow, so we should warn about it (maybe once per placement type)
                val type = placement::class.java
                if (warnedPlacements.add(type)) {
                    AsyncStructurePlacer.LOGGER.warn(
                        "No optimization strategy found for structure placement type: {}. Using slow fallback.",
                        type.name
                    )
                }
                for (x in minChunkX..maxChunkX) {
                    for (z in minChunkZ..maxChunkZ) {
                        processChunk(ChunkPos(x, z))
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
}