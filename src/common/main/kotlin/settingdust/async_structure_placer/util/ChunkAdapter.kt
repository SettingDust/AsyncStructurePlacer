package settingdust.async_structure_placer.util

import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkAccess

/**
 * Adapter for chunk-related operations that differ across Minecraft versions
 */
interface ChunkAdapter {
    companion object : ChunkAdapter by ServiceLoaderUtil.findService() {
        /**
         * Static method for Java Mixin compatibility
         */
        @JvmStatic
        fun checkStructureStartsOrAfter(chunk: ChunkAccess): Boolean {
            return isStructureStartsOrAfter(chunk)
        }
    }

    /**
     * Touch structure starts phase for a chunk, ensuring it's loaded to that phase
     */
    fun touchStructureStarts(level: ServerLevel, pos: ChunkPos)

    /**
     * Get empty chunk at the given position
     */
    fun getEmptyChunk(level: ServerLevel, pos: ChunkPos): ChunkAccess?

    /**
     * Get chunk at STRUCTURE_STARTS phase
     */
    fun getStructureStartsChunk(level: ServerLevel, pos: ChunkPos): ChunkAccess?
    
    /**
     * Get chunk at STRUCTURE_REFERENCES phase
     */
    fun getStructureReferencesChunk(level: ServerLevel, pos: ChunkPos): ChunkAccess?

    /**
     * Check if chunk status is at or after STRUCTURE_STARTS
     */
    fun isStructureStartsOrAfter(chunk: ChunkAccess): Boolean
    
    /**
     * Check if chunk status is at or after FEATURES (structure placement stage)
     */
    fun isFeaturesOrAfter(chunk: ChunkAccess): Boolean
}
