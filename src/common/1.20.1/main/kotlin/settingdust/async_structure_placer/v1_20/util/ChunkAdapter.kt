package settingdust.async_structure_placer.v1_20.util

import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.chunk.ChunkStatus
import settingdust.async_structure_placer.util.ChunkAdapter

class ChunkAdapter : ChunkAdapter {
    override fun touchStructureStarts(level: ServerLevel, pos: ChunkPos) {
        level.chunkSource.getChunkFuture(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS, true)
    }

    override fun getEmptyChunk(level: ServerLevel, pos: ChunkPos): ChunkAccess? {
        return level.chunkSource.getChunk(pos.x, pos.z, ChunkStatus.EMPTY, true)
    }

    override fun getStructureStartsChunk(level: ServerLevel, pos: ChunkPos): ChunkAccess? {
        return level.chunkSource.getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS, true)
    }
    
    override fun getStructureReferencesChunk(level: ServerLevel, pos: ChunkPos): ChunkAccess? {
        return level.chunkSource.getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_REFERENCES, true)
    }

    override fun isStructureStartsOrAfter(chunk: ChunkAccess): Boolean {
        return chunk.status.isOrAfter(ChunkStatus.STRUCTURE_STARTS)
    }
    
    override fun isFeaturesOrAfter(chunk: ChunkAccess): Boolean {
        return chunk.status.isOrAfter(ChunkStatus.FEATURES)
    }
}
