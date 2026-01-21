package settingdust.async_structure_placer.v1_21.util

import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.RandomState
import settingdust.async_structure_placer.util.MinecraftAdapter

class MinecraftAdapter : MinecraftAdapter {
    override fun id(namespace: String, path: String) = ResourceLocation.fromNamespaceAndPath(namespace, path)

    override fun touchStructureStarts(level: ServerLevel, pos: ChunkPos) {
        level.chunkSource.getChunkFuture(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS, true)
    }

    override fun getEmptyChunk(level: ServerLevel, pos: ChunkPos): ChunkAccess? {
        return level.chunkSource.getChunk(pos.x, pos.z, ChunkStatus.EMPTY, true)
    }

    override fun getStructureStartsChunk(level: ServerLevel, pos: ChunkPos): ChunkAccess? {
        return level.chunkSource.getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS, true)
    }

    override fun getRandomState(level: ServerLevel): RandomState {
        return level.chunkSource.generatorState.randomState()
    }
}