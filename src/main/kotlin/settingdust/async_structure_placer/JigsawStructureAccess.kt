package settingdust.async_structure_placer

import net.minecraft.core.Holder
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasBinding

interface JigsawStructureAccess {
    fun aspDistance(): Int
    fun aspDepth(): Int
    fun aspPool(): Holder<StructureTemplatePool>
    fun aspNamedAnchor(): Boolean
    fun aspAliases(): List<PoolAliasBinding>
}
