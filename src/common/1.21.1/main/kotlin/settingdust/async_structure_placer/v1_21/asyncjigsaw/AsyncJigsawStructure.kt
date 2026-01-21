package settingdust.async_structure_placer.v1_21.asyncjigsaw

import com.mojang.serialization.Codec
import com.mojang.serialization.MapCodec
import com.mojang.serialization.codecs.RecordCodecBuilder
import kotlinx.coroutines.delay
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
import net.minecraft.world.level.levelgen.structure.StructureStart
import net.minecraft.world.level.levelgen.structure.StructureType
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasBinding
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.asyncjigsaw.AsyncJigsawPlanner
import settingdust.async_structure_placer.asyncjigsaw.AsyncJigsawStructureType
import settingdust.async_structure_placer.asyncjigsaw.MutableStructureStart
import java.util.*
import java.util.function.Predicate
import settingdust.async_structure_placer.asyncjigsaw.AsyncJigsawStructure as BaseAsyncJigsawStructure

/**
 * 1.21.1 implementation of async Jigsaw structure
 */
class AsyncJigsawStructure(
    settings: StructureSettings,
    val startPool: Holder<StructureTemplatePool>,
    val startJigsawName: Optional<ResourceLocation>,
    val maxDepth: Int,
    val startHeight: HeightProvider,
    val useExpansionHack: Boolean,
    val projectStartToHeightmap: Optional<Heightmap.Types>,
    val maxDistanceFromCenter: Int,
    val poolAliases: List<PoolAliasBinding>,
    val dimensionPadding: DimensionPadding,
    val liquidSettings: LiquidSettings
) : BaseAsyncJigsawStructure(settings) {

    val poolAliasLookup: PoolAliasLookup by lazy {
        PoolAliasLookup.create(poolAliases, BlockPos.ZERO, 0L)
    }

    companion object {
        val MAP_CODEC: MapCodec<AsyncJigsawStructure> = RecordCodecBuilder.mapCodec { instance ->
            instance.group(
                settingsCodec(instance),
                StructureTemplatePool.CODEC.fieldOf("start_pool").forGetter { it.startPool },
                ResourceLocation.CODEC.optionalFieldOf("start_jigsaw_name").forGetter { it.startJigsawName },
                Codec.intRange(0, 256).fieldOf("size").forGetter { it.maxDepth },
                HeightProvider.CODEC.fieldOf("start_height").forGetter { it.startHeight },
                Codec.BOOL.fieldOf("use_expansion_hack").forGetter { it.useExpansionHack },
                Heightmap.Types.CODEC.optionalFieldOf("project_start_to_heightmap").forGetter { it.projectStartToHeightmap },
                Codec.intRange(1, 2048).fieldOf("max_distance_from_center").forGetter { it.maxDistanceFromCenter },
                Codec.list(PoolAliasBinding.CODEC).optionalFieldOf("pool_aliases", emptyList()).forGetter { it.poolAliases },
                DimensionPadding.CODEC.optionalFieldOf("dimension_padding", JigsawStructure.DEFAULT_DIMENSION_PADDING).forGetter { it.dimensionPadding },
                LiquidSettings.CODEC.optionalFieldOf("liquid_settings", JigsawStructure.DEFAULT_LIQUID_SETTINGS).forGetter { it.liquidSettings }
            ).apply(instance, ::AsyncJigsawStructure)
        }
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
        AsyncJigsawPlanner.startPlanning(this, chunkPos, context, mutableStart, level)

        // For locate command, wait for at least one piece
        runBlocking {
            var attempts = 0
            while (attempts < 100 && mutableStart.pieces.isEmpty()) {
                delay(100)
                attempts++
            }
        }

        if (mutableStart.pieces.isEmpty()) {
            AsyncStructurePlacer.LOGGER.warn("No pieces generated for async_jigsaw at {}", chunkPos)
            return StructureStart.INVALID_START
        }

        AsyncStructurePlacer.LOGGER.info("Generated async_jigsaw at {} with {} pieces (more may be added)", chunkPos, mutableStart.pieces.size)
        return mutableStart
    }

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
            GenerationStub(centerPos) { piecesBuilder ->
                // This callback is not used when generate() is overridden
                AsyncStructurePlacer.LOGGER.debug("GenerationStub callback invoked (should not happen with overridden generate)")
            }
        )
    }

    override fun type(): StructureType<*> {
        return AsyncJigsawStructureType
    }
}
