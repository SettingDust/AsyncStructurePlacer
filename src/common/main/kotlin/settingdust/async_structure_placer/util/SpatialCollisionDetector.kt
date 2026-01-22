package settingdust.async_structure_placer.util

import net.minecraft.world.level.levelgen.structure.BoundingBox
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Spatial collision detector using Octree for O(log n) collision detection
 * Optimized for Jigsaw structure placement with full 3D spatial partitioning
 * Thread-safe with fine-grained locking per octree node
 */
class SpatialCollisionDetector(
    private val minX: Int,
    private val minZ: Int,
    private val maxX: Int,
    private val maxZ: Int,
    private val minY: Int = Int.MIN_VALUE,
    private val maxY: Int = Int.MAX_VALUE
) {
    private val root = OctreeNode(minX, minY, minZ, maxX, maxY, maxZ)
    
    /**
     * Check if given bounding box intersects with any existing box
     * Applies 0.25 deflation to match vanilla behavior
     */
    fun intersects(box: BoundingBox): Boolean {
        return root.intersects(box)
    }
    
    /**
     * Find the first box that intersects with the given box (for debugging)
     * Returns null if no intersection found
     */
    fun findIntersectingBox(box: BoundingBox): BoundingBox? {
        return root.findIntersectingBox(box)
    }
    
    /**
     * Insert a bounding box into the spatial index
     * Returns false if insertion would cause collision
     */
    fun insert(box: BoundingBox): Boolean {
        if (intersects(box)) {
            return false
        }
        root.insert(box)
        return true
    }
    
    /**
     * Atomically check for intersection with checkBox and insert insertBox if valid
     * Synchronized to prevent race conditions between check and insert
     * Returns true if inserted successfully, false if collision detected
     */
    @Synchronized
    fun checkAndInsert(checkBox: BoundingBox, insertBox: BoundingBox): Boolean {
        if (intersects(checkBox)) {
            return false
        }
        root.insert(insertBox)
        return true
    }
    
    /**
     * Atomically check for intersection and insert if valid
     * Synchronized to prevent race conditions between check and insert
     * Returns true if inserted successfully, false if collision detected
     */
    @Synchronized
    fun tryInsert(box: BoundingBox): Boolean {
        return checkAndInsert(box, box)
    }
    
    /**
     * Get total number of boxes in the index
     */
    fun size(): Int = root.size()
    
    /**
     * Clear all boxes from the index
     */
    fun clear() {
        root.clear()
    }
}

/**
 * Octree node for 3D spatial partitioning with fine-grained locking
 * Each node has its own read-write lock for concurrent access
 * Subdivides space in all three dimensions (X, Y, Z)
 */
private class OctreeNode(
    val minX: Int,
    val minY: Int,
    val minZ: Int,
    val maxX: Int,
    val maxY: Int,
    val maxZ: Int,
    val maxDepth: Int = 8,
    val maxBoxesPerNode: Int = 8,
    private val depth: Int = 0
) {
    // Fine-grained lock per node for concurrent access
    private val lock = ReentrantReadWriteLock()
    
    // Bounding boxes stored in this node
    private val boxes = mutableListOf<BoundingBox>()
    
    // Child nodes (null until subdivided)
    // Layout: [TNW, TNE, TSW, TSE, BNW, BNE, BSW, BSE]
    // T=Top, B=Bottom, N=North, S=South, W=West, E=East
    private var children: Array<OctreeNode?>? = null
    
    /**
     * Check if any box in this subtree intersects with given box
     * Uses read lock for thread-safe concurrent reads
     */
    fun intersects(box: BoundingBox): Boolean = lock.read {
        // Quick 3D bounds rejection (outside lock)
        if (box.maxX() < minX || box.minX() > maxX ||
            box.maxY() < minY || box.minY() > maxY ||
            box.maxZ() < minZ || box.minZ() > maxZ) {
            return false
        }
        
        // Check boxes at this level
        for (existing in boxes) {
            if (boxesIntersect(box, existing)) {
                return true
            }
        }
        
        // Check children if subdivided (recursive read locks)
        children?.let { childArray ->
            for (child in childArray) {
                if (child != null && child.intersects(box)) {
                    return true
                }
            }
        }
        
        return false
    }
    
    /**
     * Find the first box that intersects with the given box (for debugging)
     * Uses read lock for thread-safe concurrent reads
     * Returns null if no intersection found
     */
    fun findIntersectingBox(box: BoundingBox): BoundingBox? = lock.read {
        // Quick 3D bounds rejection
        if (box.maxX() < minX || box.minX() > maxX ||
            box.maxY() < minY || box.minY() > maxY ||
            box.maxZ() < minZ || box.minZ() > maxZ) {
            return null
        }
        
        // Check boxes at this level
        for (existing in boxes) {
            if (boxesIntersect(box, existing)) {
                return existing
            }
        }
        
        // Check children if subdivided
        children?.let { childArray ->
            for (child in childArray) {
                child?.findIntersectingBox(box)?.let { return it }
            }
        }
        
        return null
    }
    
    /**
     * Insert a box into this subtree
     * Uses write lock for thread-safe modifications
     */
    fun insert(box: BoundingBox) {
        // Determine target child index first (outside any lock)
        val currentChildren = lock.read { children }
        
        if (currentChildren != null) {
            val childIndex = getChildIndex(box)
            if (childIndex != -1) {
                // Recursively insert into child (no parent lock held)
                currentChildren[childIndex]?.insert(box)
                return
            }
            // Box spans multiple children, must store at this level
            lock.write {
                boxes.add(box)
            }
            return
        }
        
        // No children yet, need write lock to modify
        lock.write {
            // Double-check children (might have changed)
            if (children != null) {
                val childIndex = getChildIndex(box)
                if (childIndex != -1) {
                    // Another thread created children, delegate
                    val targetChild = children!![childIndex]
                    // Release lock and retry
                    return@write
                }
                // Box spans multiple children
                boxes.add(box)
                return
            }
            
            // Still no children, add to this node
            boxes.add(box)
            
            // Subdivide if we exceeded capacity and haven't reached max depth
            if (boxes.size > maxBoxesPerNode && depth < maxDepth && canSubdivide()) {
                subdivide()
            }
        }
        
        // Retry if children were created by another thread
        if (currentChildren == null && lock.read { children } != null) {
            insert(box)  // Retry with new structure
        }
    }
    
    /**
     * Get total number of boxes in this subtree
     * Uses read lock for thread-safe access
     */
    fun size(): Int = lock.read {
        var count = boxes.size
        children?.forEach { child ->
            if (child != null) {
                count += child.size()
            }
        }
        return count
    }
    
    /**
     * Clear all boxes from this subtree
     * Uses write lock for thread-safe modifications
     */
    fun clear() = lock.write {
        boxes.clear()
        children = null
    }
    
    /**
     * Check if two bounding boxes intersect (including all 3 axes)
     * Applies 0.25 deflation to the NEW box (a) to match vanilla behavior
     * This allows structures to be placed closer together (within 0.25 blocks)
     */
    private fun boxesIntersect(a: BoundingBox, b: BoundingBox): Boolean {
        // Deflate the NEW box by 0.25 on all sides
        val deflate = 0.25
        val aMinX = a.minX() + deflate
        val aMaxX = a.maxX() - deflate
        val aMinY = a.minY() + deflate
        val aMaxY = a.maxY() - deflate
        val aMinZ = a.minZ() + deflate
        val aMaxZ = a.maxZ() - deflate
        
        // Check 3D intersection
        return aMinX < b.maxX() && aMaxX > b.minX() &&
               aMinY < b.maxY() && aMaxY > b.minY() &&
               aMinZ < b.maxZ() && aMaxZ > b.minZ()
    }
    
    /**
     * Get child index for a box (0-7), or -1 if it spans multiple children
     * Octree layout:
     * 0=TNW, 1=TNE, 2=TSW, 3=TSE (Top layer)
     * 4=BNW, 5=BNE, 6=BSW, 7=BSE (Bottom layer)
     */
    private fun getChildIndex(box: BoundingBox): Int {
        val midX = (minX + maxX) / 2
        val midY = (minY + maxY) / 2
        val midZ = (minZ + maxZ) / 2
        
        val fitsLeft = box.maxX() <= midX
        val fitsRight = box.minX() >= midX
        val fitsTop = box.minY() >= midY
        val fitsBottom = box.maxY() <= midY
        val fitsFront = box.maxZ() <= midZ  // North
        val fitsBack = box.minZ() >= midZ   // South
        
        return when {
            fitsTop && fitsLeft && fitsFront -> 0    // TNW
            fitsTop && fitsRight && fitsFront -> 1   // TNE
            fitsTop && fitsLeft && fitsBack -> 2     // TSW
            fitsTop && fitsRight && fitsBack -> 3    // TSE
            fitsBottom && fitsLeft && fitsFront -> 4 // BNW
            fitsBottom && fitsRight && fitsFront -> 5 // BNE
            fitsBottom && fitsLeft && fitsBack -> 6  // BSW
            fitsBottom && fitsRight && fitsBack -> 7 // BSE
            else -> -1  // Spans multiple children
        }
    }
    
    /**
     * Check if node is large enough to subdivide in all 3 dimensions
     */
    private fun canSubdivide(): Boolean {
        val width = maxX - minX
        val height = maxY - minY
        val depth = maxZ - minZ
        return width >= 4 && height >= 4 && depth >= 4  // Minimum 2x2x2 per child
    }
    
    /**
     * Subdivide this node into 8 children (octree)
     */
    private fun subdivide() {
        val midX = (minX + maxX) / 2
        val midY = (minY + maxY) / 2
        val midZ = (minZ + maxZ) / 2
        
        children = arrayOf(
            // Top layer (higher Y)
            OctreeNode(minX, midY, minZ, midX, maxY, midZ, maxDepth, maxBoxesPerNode, depth + 1), // TNW
            OctreeNode(midX, midY, minZ, maxX, maxY, midZ, maxDepth, maxBoxesPerNode, depth + 1), // TNE
            OctreeNode(minX, midY, midZ, midX, maxY, maxZ, maxDepth, maxBoxesPerNode, depth + 1), // TSW
            OctreeNode(midX, midY, midZ, maxX, maxY, maxZ, maxDepth, maxBoxesPerNode, depth + 1), // TSE
            // Bottom layer (lower Y)
            OctreeNode(minX, minY, minZ, midX, midY, midZ, maxDepth, maxBoxesPerNode, depth + 1), // BNW
            OctreeNode(midX, minY, minZ, maxX, midY, midZ, maxDepth, maxBoxesPerNode, depth + 1), // BNE
            OctreeNode(minX, minY, midZ, midX, midY, maxZ, maxDepth, maxBoxesPerNode, depth + 1), // BSW
            OctreeNode(midX, minY, midZ, maxX, midY, maxZ, maxDepth, maxBoxesPerNode, depth + 1)  // BSE
        )
        
        // Redistribute existing boxes to children
        val toRedistribute = boxes.toList()
        boxes.clear()
        
        for (box in toRedistribute) {
            val childIndex = getChildIndex(box)
            if (childIndex != -1) {
                children!![childIndex]!!.insert(box)
            } else {
                // Box spans multiple children, keep at this level
                boxes.add(box)
            }
        }
    }
}
