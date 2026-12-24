package settingdust.async_structure_placer

import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.core.SectionPos
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.registries.Registries
import net.minecraft.data.worldgen.Pools
import net.minecraft.util.SequencedPriorityIterator
import net.minecraft.world.level.block.JigsawBlock
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext
import net.minecraft.world.level.levelgen.structure.pools.*
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool.Projection.RIGID
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo
import net.minecraft.world.phys.AABB
import java.util.IdentityHashMap

internal class JigsawExpansion(
    private val input: GenerationContext,
    private val aliases: PoolAliasLookup,
    private val settings: JigsawStructureAccess,
    private val job: Job
) {
    /** One sparse 16³ grid per collision domain. Only accepted boxes are indexed. */
    private class Space(val bounds: AABB) {
        private val cells = Long2ObjectOpenHashMap<ArrayList<AABB>>()

        private inline fun forEachCell(box: BoundingBox, visit: (Long) -> Unit) {
            // BoundingBox maxima are inclusive. Arithmetic shifts floor negative coordinates.
            for (x in (box.minX() shr 4)..(box.maxX() shr 4)) {
                for (y in (box.minY() shr 4)..(box.maxY() shr 4)) {
                    for (z in (box.minZ() shr 4)..(box.maxZ() shr 4)) {
                        visit(SectionPos.asLong(x, y, z))
                    }
                }
            }
        }

        // Block maxima are inclusive, while the integral AABB upper bounds are exclusive.
        fun containsXZ(box: BoundingBox): Boolean =
            box.minX() >= bounds.minX && box.maxX() < bounds.maxX &&
                box.minZ() >= bounds.minZ && box.maxZ() < bounds.maxZ

        fun fits(box: BoundingBox): Boolean {
            val test = AABB.of(box).deflate(0.25)
            if (test.minX < bounds.minX || test.maxX > bounds.maxX ||
                test.minY < bounds.minY || test.maxY > bounds.maxY ||
                test.minZ < bounds.minZ || test.maxZ > bounds.maxZ) return false
            forEachCell(box) { key ->
                val occupied = cells.get(key) ?: return@forEachCell
                for (index in occupied.indices) if (occupied[index].intersects(test)) return false
            }
            return true
        }

        fun occupy(box: BoundingBox) {
            val full = AABB.of(box)
            forEachCell(box) { key ->
                val occupied = cells.get(key) ?: ArrayList<AABB>().also { cells.put(key, it) }
                occupied.add(full)
            }
        }
    }

    private class Pending(val piece: PoolElementStructurePiece, val space: Space, val depth: Int)

    private val pools = input.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL)
    private val templates = input.structureTemplateManager()
    private val random = input.random()
    private val queue = SequencedPriorityIterator<Pending>()
    private val pieces = ArrayList<PoolElementStructurePiece>()
    private val expansionHeights = IdentityHashMap<StructurePoolElement, IntArray>()

    fun run(root: PoolElementStructurePiece, bounds: AABB): List<PoolElementStructurePiece> {
        pieces.add(root)
        val outside = Space(bounds)
        outside.occupy(root.boundingBox)
        expand(Pending(root, outside, 0))
        while (queue.hasNext()) expand(queue.next())
        return pieces
    }

    private fun pool(connector: StructureBlockInfo): Holder<StructureTemplatePool>? {
        val key = Pools.parseKey(connector.nbt()!!.getString("pool"))
        return pools.getHolder(aliases.lookup(key)).orElse(null)
    }

    private fun Holder<StructureTemplatePool>.usable() = value().size() > 0 || `is`(Pools.EMPTY)

    private fun expansionHeight(element: StructurePoolElement, rotation: Rotation, connectors: List<StructureBlockInfo>): Int {
        if (!settings.aspExpansionHack()) return 0
        if (element.javaClass != SinglePoolElement::class.java &&
            element.javaClass != LegacySinglePoolElement::class.java) {
            return expansionHeight(element.getBoundingBox(templates, BlockPos.ZERO, rotation), connectors)
        }
        val values = expansionHeights.getOrPut(element) { IntArray(4) { -1 } }
        val index = rotation.ordinal
        if (values[index] >= 0) return values[index]
        val height = expansionHeight(element.getBoundingBox(templates, BlockPos.ZERO, rotation), connectors)
        values[index] = height
        return height
    }

    private fun expansionHeight(box: BoundingBox, connectors: List<StructureBlockInfo>): Int {
        if (box.ySpan > 16) return 0
        var height = 0
        for (connector in connectors) {
            if (!box.isInside(connector.pos().relative(JigsawBlock.getFrontFacing(connector.state())))) continue
            val pool = pool(connector)?.value() ?: continue
            height = maxOf(height, pool.getMaxSize(templates), pool.fallback.value().getMaxSize(templates))
        }
        return height
    }

    private fun expand(pending: Pending) {
        job.ensureActive()
        val parent = pending.piece
        val box = parent.boundingBox
        // Internal connections share one domain per parent, separate from its siblings.
        var inside: Space? = null
        for (from in parent.element.getShuffledJigsawBlocks(templates, parent.position, parent.rotation, random)) {
            val main = pool(from) ?: continue
            if (!main.usable() || !main.value().fallback.usable()) continue
            val next = from.pos().relative(JigsawBlock.getFrontFacing(from.state()))
            val space = if (box.isInside(next)) {
                inside ?: Space(AABB.of(box)).also { inside = it }
            } else pending.space
            // Both shuffles consume random draws before the first attempt.
            val candidates = ArrayList<StructurePoolElement>()
            if (pending.depth != settings.aspDepth()) candidates.addAll(main.value().getShuffledTemplates(random))
            candidates.addAll(main.value().fallback.value().getShuffledTemplates(random))
            connect(parent, pending.depth, from, next, space, candidates)
        }
    }

    private fun connect(
        parent: PoolElementStructurePiece, depth: Int, from: StructureBlockInfo, next: BlockPos,
        space: Space, candidates: List<StructurePoolElement>
    ) {
        val source = from.pos()
        val parentProjection = parent.element.projection
        val bottom = parent.boundingBox.minY()
        val parentY = source.y - bottom
        val expectedFront = JigsawBlock.getFrontFacing(from.state()).opposite
        var surface = -1
        for (element in candidates) {
            if (element === EmptyPoolElement.INSTANCE) return
            for (rotation in Rotation.getShuffled(random)) {
                val connectors = element.getShuffledJigsawBlocks(templates, BlockPos.ZERO, rotation, random)
                val extra = expansionHeight(element, rotation, connectors)
                for (to in connectors) {
                    if (JigsawBlock.getFrontFacing(to.state()) != expectedFront) continue
                    if (!JigsawBlock.canAttach(from, to)) continue
                    val origin = next.subtract(to.pos())
                    val initial = element.getBoundingBox(templates, origin, rotation)
                    val projection = element.projection
                    val childY = to.pos().y
                    val delta = parentY - childY + JigsawBlock.getFrontFacing(from.state()).stepY
                    val rigid = parentProjection == RIGID && projection == RIGID
                    if (!rigid && surface == -1) {
                        // Terrain projection and the expansion hack change only Y.
                        if (!space.containsXZ(initial)) continue
                        surface = input.chunkGenerator().getFirstFreeHeight(source.x, source.z,
                            Heightmap.Types.WORLD_SURFACE_WG, input.heightAccessor(), input.randomState())
                    }
                    val y = if (rigid) bottom + delta else surface - childY
                    val shift = y - initial.minY()
                    val box = initial.moved(0, shift, 0)
                    if (extra > 0) box.encapsulate(BlockPos(box.minX(), y + extra + 1, box.minZ()))
                    if (!space.fits(box)) continue
                    space.occupy(box)

                    val ground = parent.groundLevelDelta
                    val childGround = if (projection == RIGID) ground - delta else element.groundLevelDelta
                    val child = PoolElementStructurePiece(templates, element, origin.offset(0, shift, 0),
                        childGround, rotation, box, settings.aspLiquids())
                    val joint = when {
                        parentProjection == RIGID -> bottom + parentY
                        projection == RIGID -> y + childY
                        else -> surface + delta / 2
                    }
                    parent.addJunction(JigsawJunction(next.x, joint - parentY + ground, next.z, delta, projection))
                    child.addJunction(JigsawJunction(source.x, joint - childY + childGround, source.z, -delta, parentProjection))
                    pieces.add(child)
                    if (depth < settings.aspDepth()) {
                        queue.add(Pending(child, space, depth + 1), from.nbt()!!.getInt("placement_priority"))
                    }
                    return
                }
            }
        }
    }
}
