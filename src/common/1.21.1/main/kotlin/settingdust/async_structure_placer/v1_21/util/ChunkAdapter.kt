package settingdust.async_structure_placer.v1_21.util

import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.chunk.status.ChunkStatus
import settingdust.async_structure_placer.util.ChunkAdapter

class ChunkAdapter : ChunkAdapter {
    override fun getEmptyChunk(level: ServerLevel, pos: ChunkPos): ChunkAccess? {
        return level.getChunk(pos.x, pos.z, ChunkStatus.EMPTY, true)
    }

    override fun getStructureStartsChunk(level: ServerLevel, pos: ChunkPos, required: Boolean): ChunkAccess? {
        return level.getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS, required)
    }

    override fun isStructureStartsOrAfter(chunk: ChunkAccess): Boolean {
        return chunk.persistedStatus.isOrAfter(ChunkStatus.STRUCTURE_STARTS)
    }
    
    override fun isFeaturesOrAfter(chunk: ChunkAccess): Boolean {
        return chunk.persistedStatus.isOrAfter(ChunkStatus.FEATURES)
    }
}
