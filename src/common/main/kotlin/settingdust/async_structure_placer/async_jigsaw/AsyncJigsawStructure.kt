package settingdust.async_structure_placer.async_jigsaw

import kotlinx.coroutines.runBlocking
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.RegistryAccess
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.LevelHeightAccessor
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.biome.BiomeSource
import net.minecraft.world.level.chunk.ChunkGenerator
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.levelgen.RandomState
import net.minecraft.world.level.levelgen.WorldGenerationContext
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructureStart
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager
import settingdust.async_structure_placer.AsyncStructurePlacer
import java.util.*
import java.util.function.Predicate

/**
 * Abstract base class for async Jigsaw structures - implemented by version-specific classes
 */
abstract class AsyncJigsawStructure(
    settings: StructureSettings
) : Structure(settings) {

    abstract val startPool: Holder<StructureTemplatePool>
    abstract val startJigsawName: Optional<ResourceLocation>
    abstract val maxDepth: Int
    abstract val startHeight: HeightProvider
    abstract val useExpansionHack: Boolean
    abstract val projectStartToHeightmap: Optional<Heightmap.Types>
    abstract val maxDistanceFromCenter: Int

    override fun findGenerationPoint(context: GenerationContext): Optional<GenerationStub> {
        val chunkPos = context.chunkPos()
        val random = context.random()
        val registryAccess = context.registryAccess()

        // Pre-validation: Check if structure can be generated at this location
        val poolRegistry = registryAccess.registryOrThrow(Registries.TEMPLATE_POOL)
        val actualPool = startPool.unwrapKey()
            .flatMap { poolRegistry.getOptional(it) }
            .orElse(startPool.value())

        val randomTemplate = actualPool.getRandomTemplate(random)

        // If empty template, cannot generate here - return empty like vanilla
        if (randomTemplate == EmptyPoolElement.INSTANCE) {
            AsyncStructurePlacer.LOGGER.debug("Cannot generate async_jigsaw at {} - empty template", chunkPos)
            return Optional.empty()
        }

        AsyncStructurePlacer.LOGGER.debug("Validation passed for async_jigsaw at {}", chunkPos)

        // Calculate start position
        val startY = startHeight.sample(
            random,
            WorldGenerationContext(context.chunkGenerator(), context.heightAccessor())
        )

        val centerPos = BlockPos(chunkPos.minBlockX, startY, chunkPos.minBlockZ)

        // Return stub with placeholder callback - actual planning happens in generate()
        return Optional.of(
            GenerationStub(centerPos) {
                // This callback is not used when generate() is overridden
                AsyncStructurePlacer.LOGGER.debug("GenerationStub callback invoked (should not happen with overridden generate)")
            }
        )
    }

    override fun generate(
        registryAccess: RegistryAccess,
        chunkGenerator: ChunkGenerator,
        biomeSource: BiomeSource,
        randomState: RandomState,
        structureTemplateManager: StructureTemplateManager,
        seed: Long,
        chunkPos: ChunkPos,
        references: Int,
        heightAccessor: LevelHeightAccessor,
        validBiome: Predicate<Holder<Biome>>
    ): StructureStart {
        val context = GenerationContext(
            registryAccess, chunkGenerator, biomeSource, randomState,
            structureTemplateManager, seed, chunkPos, heightAccessor, validBiome
        )

        AsyncStructurePlacer.LOGGER.debug("Starting generation for async_jigsaw at {}", chunkPos)

        // Capture ServerLevel from ThreadLocal NOW (before async)
        val level = AsyncJigsawPlanner.getCurrentLevel()

        // Create MutableStructureStart immediately
        val mutableStart = MutableStructureStart(this, chunkPos, references)

        // Start async planning - pieces will be added to mutableStart as they are generated
        AsyncJigsawPlanner.startPlanningSyncFirst(this, chunkPos, context, mutableStart, level)

        // For locate command, wait for at least one piece
        runBlocking {
            var attempts = 0
            while (attempts < 100 && mutableStart.pieces.isEmpty()) {
                kotlinx.coroutines.delay(100)
                attempts++
            }
        }

        if (mutableStart.pieces.isEmpty()) {
            AsyncStructurePlacer.LOGGER.warn("No pieces generated for async_jigsaw at {}", chunkPos)
        }

        return mutableStart
    }
}

