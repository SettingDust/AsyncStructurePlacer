package settingdust.async_structure_placer.util

import kotlinx.coroutines.Deferred
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.levelgen.RandomState
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructureStart

interface MinecraftAdapter {
    companion object : MinecraftAdapter by ServiceLoaderUtil.findService()

    fun id(namespace: String, path: String): ResourceLocation

    fun touchStructureStarts(level: ServerLevel, pos: ChunkPos)

    fun getEmptyChunk(level: ServerLevel, pos: ChunkPos): ChunkAccess?

    fun getStructureStartsChunk(level: ServerLevel, pos: ChunkPos): ChunkAccess?

    fun getRandomState(level: ServerLevel): RandomState

    fun createPlaceholder(structure: Structure, pos: ChunkPos): StructureStart

    fun replacePlaceholders(level: ServerLevel, chunk: ChunkAccess, tasks: Map<Pair<Structure, ChunkPos>, Deferred<StructureStart>>)
}