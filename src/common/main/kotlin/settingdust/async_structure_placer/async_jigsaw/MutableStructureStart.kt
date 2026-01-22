package settingdust.async_structure_placer.async_jigsaw

import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructurePiece
import net.minecraft.world.level.levelgen.structure.StructureStart
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer
import settingdust.async_structure_placer.AsyncStructurePlacer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * 可变的 StructureStart，支持异步流式添加 StructurePiece
 */
class MutableStructureStart(
    structure: Structure,
    chunkPos: ChunkPos,
    references: Int = 0
) : StructureStart(structure, chunkPos, references, PiecesContainer(emptyList())) {
    
    private val pieces = CopyOnWriteArrayList<StructurePiece>()
    private val lock = ReentrantReadWriteLock()
    @Volatile
    private var boundingBoxCache: BoundingBox? = null
    @Volatile
    private var completed = false

    /**
     * 添加一个 piece 到结构中
     */
    fun addPiece(piece: StructurePiece) {
        lock.write {
            if (completed) {
                AsyncStructurePlacer.LOGGER.warn("Attempted to add piece to completed structure at {}", chunkPos)
                return
            }
            pieces.add(piece)
            boundingBoxCache = null // 清除缓存，强制重新计算
            AsyncStructurePlacer.LOGGER.debug("Added piece to structure at {}, total pieces: {}", chunkPos, pieces.size)
        }
    }

    /**
     * 标记规划完成
     */
    fun markCompleted() {
        lock.write {
            completed = true
            AsyncStructurePlacer.LOGGER.info("Structure at {} planning completed with {} pieces", chunkPos, pieces.size)
        }
    }

    /**
     * 检查规划是否完成
     */
    fun isCompleted(): Boolean = completed

    override fun getPieces(): List<StructurePiece> {
        return pieces.toList()
    }

    override fun getBoundingBox(): BoundingBox {
        var box = boundingBoxCache
        if (box == null) {
            lock.read {
                box = boundingBoxCache
                if (box == null) {
                    lock.write {
                        if (boundingBoxCache == null) {
                            val container = PiecesContainer(pieces.toList())
                            boundingBoxCache = structure.adjustBoundingBox(container.calculateBoundingBox())
                        }
                        box = boundingBoxCache
                    }
                }
            }
        }
        return box ?: BoundingBox.infinite()
    }

    override fun isValid(): Boolean {
        return pieces.isNotEmpty()
    }
    
    /**
     * Override createTag to use parent's serialization with updated PiecesContainer
     */
    override fun createTag(
        context: net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext,
        chunkPos: ChunkPos
    ): net.minecraft.nbt.CompoundTag {
        // Update parent's pieceContainer with current pieces
        pieceContainer = PiecesContainer(pieces.toList())
        
        // Use parent's native serialization
        return super.createTag(context, chunkPos)
    }

    /**
     * 获取涉及指定区块的 pieces
     */
    fun getPiecesForChunk(chunkPos: ChunkPos): List<StructurePiece> {
        val minX = chunkPos.minBlockX
        val maxX = chunkPos.maxBlockX
        val minZ = chunkPos.minBlockZ
        val maxZ = chunkPos.maxBlockZ
        
        return pieces.filter { piece ->
            val box = piece.boundingBox
            box.maxX() >= minX && box.minX() <= maxX &&
            box.maxZ() >= minZ && box.minZ() <= maxZ
        }
    }
}
