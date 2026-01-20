package settingdust.async_structure_placer.v1_21.util

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.runBlocking
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.RandomState
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructureStart
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesContainer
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

    override fun createPlaceholder(structure: Structure, pos: ChunkPos): StructureStart {
        return StructureStart(structure, pos, 0, StructurePiecesContainer(emptyList()))
    }

    override fun replacePlaceholders(
        level: ServerLevel,
        chunk: ChunkAccess,
        tasks: Map<Pair<Structure, ChunkPos>, Deferred<StructureStart>>
    ) {
        val chunkPos = chunk.pos
        val starts = chunk.structureStarts
        for (entry in starts) {
            val structure = entry.key
            val deferred = tasks[structure to chunkPos] ?: continue
            if (deferred.isCompleted) {
                val real = runBlocking { deferred.await() }
                if (real != null && real.isValid) {
                    chunk.setStartForStructure(structure, real)
                }
            }
        }
    }
}