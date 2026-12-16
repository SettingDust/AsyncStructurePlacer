package settingdust.async_structure_placer

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.StructurePiece

interface IndexedStart {
    fun aspSetPieceIndex(index: PieceIndex)
    fun aspPieceIndex(): PieceIndex?
}

/** Built before publication. Only the placement loop uses these ordered XZ candidates. */
class PieceIndex private constructor(private val source: List<StructurePiece>) {
    private val chunks = Long2ObjectOpenHashMap<MutableList<StructurePiece>>()

    companion object {
        fun build(pieces: List<StructurePiece>): PieceIndex? {
            // Custom pieces may move during postProcess. Bound the cost of unusually wide templates.
            if (pieces.size < 64) return null
            val index = PieceIndex(pieces)
            var remaining = pieces.size.toLong() * 16
            for (piece in pieces) {
                if (piece.javaClass != PoolElementStructurePiece::class.java) return null
                val box = piece.boundingBox
                val xs = (box.minX() shr 4)..(box.maxX() shr 4)
                val zs = (box.minZ() shr 4)..(box.maxZ() shr 4)
                remaining -= (xs.last - xs.first + 1L) * (zs.last - zs.first + 1L)
                if (remaining < 0) return null
                for (x in xs) for (z in zs) {
                    index.chunks.computeIfAbsent(ChunkPos.asLong(x, z)) { ArrayList(4) }.add(piece)
                }
            }
            return index
        }
    }

    fun candidates(pieces: List<StructurePiece>, clip: BoundingBox): List<StructurePiece> {
        val x = clip.minX() shr 4
        val z = clip.minZ() shr 4
        if (pieces !== source || x != (clip.maxX() shr 4) || z != (clip.maxZ() shr 4)) return pieces
        return chunks.get(ChunkPos.asLong(x, z)) ?: emptyList()
    }
}
