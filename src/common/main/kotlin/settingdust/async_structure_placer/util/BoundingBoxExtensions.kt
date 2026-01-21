package settingdust.async_structure_placer.util

import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.levelgen.structure.BoundingBox

/**
 * 区块范围数据类,用于表示 BoundingBox 覆盖的区块范围
 */
data class ChunkRange(
    val minChunkX: Int,
    val maxChunkX: Int,
    val minChunkZ: Int,
    val maxChunkZ: Int
) {
    /**
     * 遍历范围内的所有区块位置
     */
    inline fun forEach(action: (ChunkPos) -> Unit) {
        for (x in minChunkX..maxChunkX) {
            for (z in minChunkZ..maxChunkZ) {
                action(ChunkPos(x, z))
            }
        }
    }
    
    /**
     * 收集范围内的所有区块位置到列表
     */
    fun toList(): List<ChunkPos> {
        val result = mutableListOf<ChunkPos>()
        forEach { result.add(it) }
        return result
    }
    
    /**
     * 计算范围内的区块数量
     */
    fun count(): Int = (maxChunkX - minChunkX + 1) * (maxChunkZ - minChunkZ + 1)
}

/**
 * 将 BoundingBox 转换为区块范围
 */
fun BoundingBox.toChunkRange(): ChunkRange {
    return ChunkRange(
        minChunkX = minX() shr 4,
        maxChunkX = maxX() shr 4,
        minChunkZ = minZ() shr 4,
        maxChunkZ = maxZ() shr 4
    )
}

/**
 * 检查 BoundingBox 是否与指定区块相交
 */
fun BoundingBox.intersectsChunk(chunkPos: ChunkPos): Boolean {
    val minX = chunkPos.minBlockX
    val maxX = chunkPos.maxBlockX
    val minZ = chunkPos.minBlockZ
    val maxZ = chunkPos.maxBlockZ
    
    return maxX() >= minX && minX() <= maxX &&
           maxZ() >= minZ && minZ() <= maxZ
}
