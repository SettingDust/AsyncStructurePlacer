package settingdust.async_structure_placer.v1_21.asyncjigsaw

import com.mojang.serialization.Codec
import com.mojang.serialization.MapCodec
import com.mojang.serialization.codecs.RecordCodecBuilder
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider
import net.minecraft.world.level.levelgen.structure.StructureType
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasBinding
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings
import settingdust.async_structure_placer.async_jigsaw.AsyncJigsawStructureType
import java.util.*
import settingdust.async_structure_placer.async_jigsaw.AsyncJigsawStructure as BaseAsyncJigsawStructure

/**
 * 1.21.1 implementation of async Jigsaw structure
 */
class AsyncJigsawStructure(
    settings: StructureSettings,
    override val startPool: Holder<StructureTemplatePool>,
    override val startJigsawName: Optional<ResourceLocation>,
    override val maxDepth: Int,
    override val startHeight: HeightProvider,
    override val useExpansionHack: Boolean,
    override val projectStartToHeightmap: Optional<Heightmap.Types>,
    override val maxDistanceFromCenter: Int,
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

    override fun type(): StructureType<*> {
        return AsyncJigsawStructureType
    }
}

