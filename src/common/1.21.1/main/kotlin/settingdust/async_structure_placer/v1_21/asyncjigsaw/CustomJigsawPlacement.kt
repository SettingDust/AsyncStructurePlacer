package settingdust.async_structure_placer.v1_21.asyncjigsaw

import com.mojang.logging.LogUtils
import kotlinx.coroutines.*
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.Registry
import net.minecraft.core.registries.Registries
import net.minecraft.data.worldgen.Pools
import net.minecraft.resources.ResourceKey
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.RandomSource
import net.minecraft.world.level.LevelHeightAccessor
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.chunk.ChunkGenerator
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.levelgen.RandomState
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager
import settingdust.async_structure_placer.async_jigsaw.AbstractPlacementWorker
import settingdust.async_structure_placer.util.SpatialCollisionDetector
import settingdust.async_structure_placer.util.TieredTaskScheduler
import java.util.*

/**
 * Custom Jigsaw placement logic with streaming piece generation
 * Based on vanilla JigsawPlacement but modified to call callback for each piece as it's generated
 */
object CustomJigsawPlacement {
    private val LOGGER = LogUtils.getLogger()
    private val asyncScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /**
     * Expand jigsaw structure with streaming piece generation
     * Each piece will be passed to onPieceGenerated callback immediately as it's generated
     */
    fun expandJigsaw(
        context: Structure.GenerationContext,
        startPool: Holder<StructureTemplatePool>,
        startJigsawName: Optional<ResourceLocation>,
        maxDepth: Int,
        pos: BlockPos,
        useExpansionHack: Boolean,
        projectStartToHeightmap: Optional<Heightmap.Types>,
        maxDistanceFromCenter: Int,
        poolAliasLookup: PoolAliasLookup,
        dimensionPadding: DimensionPadding,
        liquidSettings: LiquidSettings,
        onPieceGenerated: (PoolElementStructurePiece) -> Unit
    ) {
        expandJigsawInternal(
            context, startPool, startJigsawName, maxDepth, pos,
            useExpansionHack, projectStartToHeightmap, maxDistanceFromCenter,
            poolAliasLookup, dimensionPadding, liquidSettings,
            onPieceGenerated = { piece, _ -> onPieceGenerated(piece) },
            asyncRemaining = false
        )
    }

    /**
     * Expand jigsaw with first piece synchronous, remaining async
     * Returns Job for async generation, or null if only 1 piece
     */
    fun expandJigsawSyncFirst(
        context: Structure.GenerationContext,
        startPool: Holder<StructureTemplatePool>,
        startJigsawName: Optional<ResourceLocation>,
        maxDepth: Int,
        pos: BlockPos,
        useExpansionHack: Boolean,
        projectStartToHeightmap: Optional<Heightmap.Types>,
        maxDistanceFromCenter: Int,
        poolAliasLookup: PoolAliasLookup,
        dimensionPadding: DimensionPadding,
        liquidSettings: LiquidSettings,
        onPieceGenerated: (PoolElementStructurePiece, Boolean) -> Unit
    ): Job? {
        return expandJigsawInternal(
            context, startPool, startJigsawName, maxDepth, pos,
            useExpansionHack, projectStartToHeightmap, maxDistanceFromCenter,
            poolAliasLookup, dimensionPadding, liquidSettings,
            onPieceGenerated = onPieceGenerated,
            asyncRemaining = true
        )
    }

    /**
     * Internal implementation - handles both sync and sync-first modes
     */
    private fun expandJigsawInternal(
        context: Structure.GenerationContext,
        startPool: Holder<StructureTemplatePool>,
        startJigsawName: Optional<ResourceLocation>,
        maxDepth: Int,
        pos: BlockPos,
        useExpansionHack: Boolean,
        projectStartToHeightmap: Optional<Heightmap.Types>,
        maxDistanceFromCenter: Int,
        poolAliasLookup: PoolAliasLookup,
        dimensionPadding: DimensionPadding,
        liquidSettings: LiquidSettings,
        onPieceGenerated: (PoolElementStructurePiece, Boolean) -> Unit,
        asyncRemaining: Boolean
    ): Job? {
        val registryAccess = context.registryAccess()
        val chunkGenerator = context.chunkGenerator()
        val structureTemplateManager = context.structureTemplateManager()
        val heightAccessor = context.heightAccessor()
        val random = context.random()
        val seed = context.seed()
        val poolRegistry = registryAccess.registryOrThrow(Registries.TEMPLATE_POOL)

        val rotation = Rotation.getRandom(random)
        val pool = startPool.unwrapKey()
            .flatMap { poolRegistry.getOptional(poolAliasLookup.lookup(it)) }
            .orElse(startPool.value())

        val element = pool.getRandomTemplate(random)
        if (element == EmptyPoolElement.INSTANCE) {
            return null
        }

        // Calculate starting position
        val startPos: BlockPos = if (startJigsawName.isPresent) {
            val jigsawName = startJigsawName.get()
            val namedJigsaw = getRandomNamedJigsaw(element, jigsawName, pos, rotation, structureTemplateManager, random)
            if (namedJigsaw.isEmpty) {
                LOGGER.error(
                    "No starting jigsaw {} found in start pool {}", jigsawName,
                    startPool.unwrapKey().map { it.location().toString() }.orElse("<unregistered>")
                )
                return null
            }
            namedJigsaw.get()
        } else {
            pos
        }

        val offset = startPos.subtract(pos)
        val piecePos = pos.subtract(offset)

        // Create first piece
        val firstPiece = PoolElementStructurePiece(
            structureTemplateManager, element, piecePos,
            element.groundLevelDelta, rotation,
            element.getBoundingBox(structureTemplateManager, piecePos, rotation),
            liquidSettings
        )

        val boundingBox = firstPiece.boundingBox
        val centerX = (boundingBox.maxX() + boundingBox.minX()) / 2
        val centerZ = (boundingBox.maxZ() + boundingBox.minZ()) / 2

        // Calculate Y position
        val yPos = if (projectStartToHeightmap.isPresent) {
            pos.y + chunkGenerator.getFirstFreeHeight(
                centerX, centerZ, projectStartToHeightmap.get(),
                heightAccessor, context.randomState()
            )
        } else {
            piecePos.y
        }

        val groundDelta = boundingBox.minY() + firstPiece.groundLevelDelta
        firstPiece.move(0, yPos - groundDelta, 0)

        // STREAM: Callback for first piece immediately (isFirst=true)
        onPieceGenerated(firstPiece, true)

        // Continue placing children if max depth > 0
        if (maxDepth > 0) {
            val adjustedY = yPos + offset.y
            // Initialize spatial collision detector with structure bounds
            val boundMinX = centerX - maxDistanceFromCenter
            val boundMaxX = centerX + maxDistanceFromCenter + 1
            val boundMinY = (adjustedY - maxDistanceFromCenter).coerceAtLeast(heightAccessor.minBuildHeight + dimensionPadding.bottom())
            val boundMaxY = (adjustedY + maxDistanceFromCenter + 1).coerceAtMost(heightAccessor.maxBuildHeight - dimensionPadding.top())
            val boundMinZ = centerZ - maxDistanceFromCenter
            val boundMaxZ = centerZ + maxDistanceFromCenter + 1

            val collisionDetector = SpatialCollisionDetector(boundMinX, boundMinZ, boundMaxX, boundMaxZ, boundMinY, boundMaxY)
            // Insert first piece into collision detector
            collisionDetector.insert(boundingBox)

            if (asyncRemaining) {
                // Async mode: spawn coroutine for remaining pieces
                return asyncScope.launch {
                    addPiecesStreaming(
                        context.randomState(),
                        maxDepth,
                        useExpansionHack,
                        chunkGenerator,
                        structureTemplateManager,
                        heightAccessor,
                        random,
                        poolRegistry,
                        firstPiece,
                        collisionDetector,
                        poolAliasLookup,
                        liquidSettings,
                        { piece -> onPieceGenerated(piece, false) },  // isFirst=false for remaining
                        seed
                    )
                }
            } else {
                // Sync mode: run in blocking context
                runBlocking {
                    addPiecesStreaming(
                        context.randomState(),
                        maxDepth,
                        useExpansionHack,
                        chunkGenerator,
                        structureTemplateManager,
                        heightAccessor,
                        random,
                        poolRegistry,
                        firstPiece,
                        collisionDetector,
                        poolAliasLookup,
                        liquidSettings,
                        { piece -> onPieceGenerated(piece, false) },  // isFirst=false for remaining
                        seed
                    )
                }
            }
        }

        return null  // No async job if maxDepth == 0
    }

    private fun getRandomNamedJigsaw(
        element: StructurePoolElement,
        startJigsawName: ResourceLocation,
        pos: BlockPos,
        rotation: Rotation,
        structureTemplateManager: StructureTemplateManager,
        random: RandomSource
    ): Optional<BlockPos> {
        val jigsaws = element.getShuffledJigsawBlocks(structureTemplateManager, pos, rotation, random)

        for (jigsaw in jigsaws) {
            val name = ResourceLocation.tryParse(jigsaw.nbt()!!.getString("name"))
            if (startJigsawName == name) {
                return Optional.of(jigsaw.pos())
            }
        }

        return Optional.empty()
    }

    /**
     * Stream-based piece placement with tiered parallel branch processing
     * Replaces recursive async spawning with depth-based synchronization
     */
    private suspend fun addPiecesStreaming(
        randomState: RandomState,
        maxDepth: Int,
        useExpansionHack: Boolean,
        chunkGenerator: ChunkGenerator,
        structureTemplateManager: StructureTemplateManager,
        level: LevelHeightAccessor,
        random: RandomSource,
        pools: Registry<StructureTemplatePool>,
        startPiece: PoolElementStructurePiece,
        collisionDetector: SpatialCollisionDetector,
        aliasLookup: PoolAliasLookup,
        liquidSettings: LiquidSettings,
        onPieceGenerated: (PoolElementStructurePiece) -> Unit,
        seed: Long
    ) = coroutineScope {
        // Limit max concurrent branches to avoid resource exhaustion
        val maxConcurrentBranches = 32
        val scheduler = TieredTaskScheduler<PlacementTask>(maxDepth, maxConcurrentBranches)

        val worker = PlacementWorker(
            pools, maxDepth, chunkGenerator, structureTemplateManager,
            level, randomState, aliasLookup, liquidSettings,
            onPieceGenerated, seed, useExpansionHack, collisionDetector
        )

        val initialTasks = worker.collectTasksFromPiece(startPiece, 0)

        scheduler.execute(initialTasks) { task ->
            worker.processTask(task)
        }
    }

    /**
     * Worker class that handles the business logic of jigsaw placement
     * Decoupled from scheduling logic
     */
    private class PlacementWorker(
        pools: Registry<StructureTemplatePool>,
        maxDepth: Int,
        chunkGenerator: ChunkGenerator,
        structureTemplateManager: StructureTemplateManager,
        level: LevelHeightAccessor,
        randomState: RandomState,
        private val poolAliasLookup: PoolAliasLookup,
        private val liquidSettings: LiquidSettings,
        onPieceGenerated: (PoolElementStructurePiece) -> Unit,
        seed: Long,
        useExpansionHack: Boolean,
        collisionDetector: SpatialCollisionDetector
    ) : AbstractPlacementWorker(
        pools, maxDepth, chunkGenerator, structureTemplateManager, level,
        randomState, onPieceGenerated, seed, useExpansionHack, collisionDetector
    ) {
        override fun readPoolKey(jigsaw: StructureTemplate.StructureBlockInfo): ResourceKey<StructureTemplatePool> {
            val nbt = jigsaw.nbt() ?: throw IllegalStateException("$jigsaw nbt was null")
            val poolKey = Pools.parseKey(nbt.getString("pool"))
            return poolAliasLookup.lookup(poolKey)
        }

        override fun createPiece(
            template: StructurePoolElement,
            pos: BlockPos,
            groundLevelDelta: Int,
            rotation: Rotation,
            box: BoundingBox
        ): PoolElementStructurePiece {
            return PoolElementStructurePiece(
                structureTemplateManager, template, pos,
                groundLevelDelta, rotation, box, liquidSettings
            )
        }
    }

    private fun readPoolKey(
        blockInfo: StructureTemplate.StructureBlockInfo,
        aliasLookup: PoolAliasLookup
    ): ResourceKey<StructureTemplatePool> {
        val nbt = blockInfo.nbt() ?: throw IllegalStateException("$blockInfo nbt was null")
        val poolKey = Pools.parseKey(nbt.getString("pool"))
        return aliasLookup.lookup(poolKey)
    }

    private data class PlacementTask(
        val jigsaw: StructureTemplate.StructureBlockInfo,
        val parentPiece: PoolElementStructurePiece,
        val parentRigid: Boolean,
        val parentMinY: Int,
        val depth: Int
    )
}
