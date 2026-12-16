package settingdust.async_structure_placer.v1_21.util

import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.saveddata.SavedData
import settingdust.async_structure_placer.util.AsyncStructureDataHelper

class AsyncStructureData(private val level: ServerLevel) : SavedData() {
    companion object {
        private const val DATA_ID = "async_structure_placer_data"

        @JvmStatic
        fun get(level: ServerLevel): AsyncStructureData {
            val data = level.dataStorage.computeIfAbsent(
                SavedData.Factory(
                    { AsyncStructureData(level) },
                    { tag, _ -> load(tag, level) },
                    null
                ),
                DATA_ID
            )
            AsyncStructureDataHelper.registerCallbacks(level.dimension().location()) { data.setDirty() }
            return data
        }

        private fun load(tag: CompoundTag, level: ServerLevel): AsyncStructureData {
            val data = AsyncStructureData(level)
            AsyncStructureDataHelper.load(level.dimension().location(), tag, level)
            return data
        }
    }

    override fun save(tag: CompoundTag, registry: HolderLookup.Provider): CompoundTag {
        return AsyncStructureDataHelper.save(level.dimension().location(), tag, level.registryAccess())
    }
}
