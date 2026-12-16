package settingdust.async_structure_placer

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.levelgen.structure.StructureType
import settingdust.async_structure_placer.async_jigsaw.AsyncJigsawStructureType

object AsyncStructurePlacerStructureTypes {
    val ASYNC_JIGSAW by lazy {
        BuiltInRegistries.STRUCTURE_TYPE.getHolderOrThrow(
            ResourceKey.create(
                Registries.STRUCTURE_TYPE,
                AsyncStructurePlacerKeys.ASYNC_JIGSAW
            )
        )
    }

    fun register(register: (id: ResourceLocation, structureType: StructureType<*>) -> Unit) {
        register(AsyncStructurePlacerKeys.ASYNC_JIGSAW, AsyncJigsawStructureType)
    }
}