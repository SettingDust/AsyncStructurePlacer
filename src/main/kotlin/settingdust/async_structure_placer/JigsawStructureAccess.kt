package settingdust.async_structure_placer

import net.minecraft.core.Holder
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings
import java.util.Optional
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasBinding

interface JigsawStructureAccess {
    fun aspDistance(): Int
    fun aspDepth(): Int
    fun aspPool(): Holder<StructureTemplatePool>
    fun aspAnchor(): Optional<ResourceLocation>
    fun aspStartHeight(): HeightProvider
    fun aspProjection(): Optional<Heightmap.Types>
    fun aspExpansionHack(): Boolean
    fun aspPadding(): DimensionPadding
    fun aspLiquids(): LiquidSettings
    fun aspAliases(): List<PoolAliasBinding>
}
