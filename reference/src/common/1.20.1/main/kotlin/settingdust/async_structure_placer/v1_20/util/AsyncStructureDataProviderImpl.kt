package settingdust.async_structure_placer.v1_20.util

import net.minecraft.server.level.ServerLevel
import settingdust.async_structure_placer.util.AsyncStructureDataProvider

class AsyncStructureDataProviderImpl : AsyncStructureDataProvider {
    override fun ensureLoaded(level: ServerLevel) {
        AsyncStructureData.get(level)
    }
}
