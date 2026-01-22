package settingdust.async_structure_placer.v1_21.asyncjigsaw

import com.google.common.collect.Lists
import com.mojang.logging.LogUtils
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.Registry
import net.minecraft.core.registries.Registries
import net.minecraft.data.worldgen.Pools
import net.minecraft.resources.ResourceKey
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.RandomSource
import net.minecraft.world.level.LevelHeightAccessor
import net.minecraft.world.level.block.JigsawBlock
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.chunk.ChunkGenerator
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.levelgen.LegacyRandomSource
import net.minecraft.world.level.levelgen.RandomState
import net.minecraft.world.level.levelgen.WorldgenRandom
import net.minecraft.world.level.levelgen.structure.BoundingBox
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.pools.*
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager
import settingdust.async_structure_placer.util.SpatialCollisionDetector
import java.util.*
import java.util.concurrent.ConcurrentLinkedQueue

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
        val branchSemaphore = Semaphore(maxConcurrentBranches)

        val placer = TieredPlacer(
            pools, maxDepth, chunkGenerator, structureTemplateManager,
            onPieceGenerated, branchSemaphore
        )

        placer.place(
            startPiece, collisionDetector, useExpansionHack,
            level, randomState, aliasLookup, liquidSettings, null, seed
        )
    }

    /**
     * Tiered placer that executes placement tasks layer by layer
     * Ensures all tasks at depth N are completed before starting depth N+1
     */
    private class TieredPlacer(
        private val pools: Registry<StructureTemplatePool>,
        private val maxDepth: Int,
        private val chunkGenerator: ChunkGenerator,
        private val structureTemplateManager: StructureTemplateManager,
        private val onPieceGenerated: (PoolElementStructurePiece) -> Unit,
        private val branchSemaphore: Semaphore
    ) {

        suspend fun place(
            startPiece: PoolElementStructurePiece,
            collisionDetector: SpatialCollisionDetector,
            useExpansionHack: Boolean,
            level: LevelHeightAccessor,
            randomState: RandomState,
            poolAliasLookup: PoolAliasLookup,
            liquidSettings: LiquidSettings,
            playerPos: BlockPos?,
            seed: Long
        ) = coroutineScope {
            // Initial collection of tasks from the start piece (depth 0 -> generates depth 1 tasks)
            var currentLayerTasks = collectTasksFromPiece(startPiece, seed, 0)
            var currentDepth = 0

            while (currentDepth < maxDepth && currentLayerTasks.isNotEmpty()) {
                val nextLayerTasks = ConcurrentLinkedQueue<PlacementTask>()
                
                LOGGER.info("Processing depth {} with {} tasks", currentDepth + 1, currentLayerTasks.size)

                val jobs = currentLayerTasks.map { task ->
                    launch {
                        branchSemaphore.acquire()
                        try {
                            val newTasks = processTask(
                                task, collisionDetector, useExpansionHack,
                                level, randomState, poolAliasLookup, liquidSettings, playerPos, seed
                            )
                            nextLayerTasks.addAll(newTasks)
                        } finally {
                            branchSemaphore.release()
                        }
                    }
                }

                // Wait for all tasks in current layer to complete
                jobs.joinAll()

                // Move to next layer
                currentLayerTasks = nextLayerTasks.toList()
                currentDepth++
            }
        }

        /**
         * Collect potential placement tasks from a piece
         */
        private fun collectTasksFromPiece(
            piece: PoolElementStructurePiece,
            seed: Long,
            depth: Int
        ): List<PlacementTask> {
            val element = piece.element
            val piecePos = piece.position
            val rotation = piece.rotation
            val projection = element.projection
            val rigid = projection == StructureTemplatePool.Projection.RIGID
            val boundingBox = piece.boundingBox
            val minY = boundingBox.minY()

            // Deterministic random for shuffling jigsaws
            val branchRandom = WorldgenRandom(LegacyRandomSource(seed))
            branchRandom.setLargeFeatureSeed(seed, piecePos.x, piecePos.z)
            
            val jigsaws = element.getShuffledJigsawBlocks(structureTemplateManager, piecePos, rotation, branchRandom)
            
            return jigsaws.map { jigsaw ->
                PlacementTask(
                    jigsaw,
                    piece,
                    rigid,
                    minY,
                    depth
                )
            }
        }

        /**
         * Process a single jigsaw task
         * Returns list of new tasks generated by the placed piece
         */
        private fun processTask(
            task: PlacementTask,
            collisionDetector: SpatialCollisionDetector,
            useExpansionHack: Boolean,
            level: LevelHeightAccessor,
            randomState: RandomState,
            poolAliasLookup: PoolAliasLookup,
            liquidSettings: LiquidSettings,
            playerPos: BlockPos?,
            seed: Long
        ): List<PlacementTask> {
            val jigsaw = task.jigsaw
            val parentPiece = task.parentPiece
            val depth = task.depth
            val parentRigid = task.parentRigid
            val parentMinY = task.parentMinY

            // Fork random for this branch using jigsaw position
            val jigsawPos = jigsaw.pos()
            val branchRandom = WorldgenRandom(LegacyRandomSource(seed))
            branchRandom.setLargeFeatureSeed(seed, jigsawPos.x, jigsawPos.z)

            val direction = JigsawBlock.getFrontFacing(jigsaw.state())
            val targetPos = jigsawPos.relative(direction)
            val yOffset = jigsawPos.y - parentMinY
            var groundLevel = -1

            val poolKey = readPoolKey(jigsaw, poolAliasLookup)
            val poolHolder = pools.getHolder(poolKey)
            
            if (poolHolder.isEmpty) {
                LOGGER.warn("Empty or non-existent pool: {}", poolKey.location())
                return emptyList()
            }

            val pool = poolHolder.get()
            if (pool.value().size() == 0 && !pool.`is`(Pools.EMPTY)) {
                LOGGER.warn("Empty or non-existent pool: {}", poolKey.location())
                return emptyList()
            }

            val fallback = pool.value().fallback
            if (fallback.value().size() == 0 && !fallback.`is`(Pools.EMPTY)) {
                LOGGER.warn("Empty or non-existent fallback pool: {}", fallback.unwrapKey().map { it.location().toString() }.orElse("<unregistered>"))
                return emptyList()
            }

            val templates = Lists.newArrayList<StructurePoolElement>()
            if (depth < maxDepth) {
                templates.addAll(pool.value().getShuffledTemplates(branchRandom))
            }
            templates.addAll(fallback.value().getShuffledTemplates(branchRandom))
            
            if (templates.isEmpty()) {
                return emptyList()
            }

            for (template in templates) {
                if (template == EmptyPoolElement.INSTANCE) {
                    break
                }

                for (templateRotation in Rotation.getShuffled(branchRandom)) {
                    val templateJigsaws = template.getShuffledJigsawBlocks(
                        structureTemplateManager, BlockPos.ZERO, templateRotation, branchRandom
                    )
                    val templateBox = template.getBoundingBox(structureTemplateManager, BlockPos.ZERO, templateRotation)

                    val expansion = if (useExpansionHack && templateBox.ySpan <= 16) {
                        calculateExpansion(
                            templateJigsaws,
                            templateBox,
                            poolAliasLookup,
                            pools,
                            structureTemplateManager
                        )
                    } else {
                        0
                    }

                    for (templateJigsaw in templateJigsaws) {
                        if (JigsawBlock.canAttach(jigsaw, templateJigsaw)) {
                            val templateJigsawPos = templateJigsaw.pos()
                            val newPiecePos = targetPos.subtract(templateJigsawPos)
                            val newBox = template.getBoundingBox(structureTemplateManager, newPiecePos, templateRotation)
                            val newMinY = newBox.minY()
                            val templateProjection = template.projection
                            val templateRigid = templateProjection == StructureTemplatePool.Projection.RIGID
                            val templateJigsawY = templateJigsawPos.y
                            val verticalOffset = yOffset - templateJigsawY + JigsawBlock.getFrontFacing(jigsaw.state()).stepY

                            val finalY: Int = if (parentRigid && templateRigid) {
                                parentMinY + verticalOffset
                            } else {
                                if (groundLevel == -1) {
                                    groundLevel = chunkGenerator.getFirstFreeHeight(
                                        jigsawPos.x, jigsawPos.z,
                                        Heightmap.Types.WORLD_SURFACE_WG, level, randomState
                                    )
                                }
                                groundLevel - templateJigsawY
                            }

                            val yMove = finalY - newMinY
                            val movedBox = newBox.moved(0, yMove, 0)
                            val movedPos = newPiecePos.offset(0, yMove, 0)

                            // Create collision box for expansion hack
                            val collisionBox = if (expansion > 0) {
                                val expandedHeight = Math.max(expansion + 1, movedBox.maxY() - movedBox.minY())
                                BoundingBox(
                                    movedBox.minX(), movedBox.minY(), movedBox.minZ(),
                                    movedBox.maxX(), movedBox.minY() + expandedHeight, movedBox.maxZ()
                                )
                            } else {
                                movedBox
                            }

                            // ATOMIC CHECK AND INSERT
                            // Use checkAndInsert to check collision with expanded box but only insert the actual structure box
                            // This matches the behavior of the sequential implementation and avoids blocking valid placements
                            if (collisionDetector.checkAndInsert(collisionBox, movedBox)) {
                                // Insert actual box is already done by checkAndInsert


                                val pieceGroundDelta = parentPiece.groundLevelDelta
                                val newGroundDelta = if (templateRigid) {
                                    pieceGroundDelta - verticalOffset
                                } else {
                                    template.groundLevelDelta
                                }

                                val newPiece = PoolElementStructurePiece(
                                    structureTemplateManager, template, movedPos,
                                    newGroundDelta, templateRotation, movedBox, liquidSettings
                                )

                                val junctionY: Int = if (parentRigid) {
                                    parentMinY + yOffset
                                } else if (templateRigid) {
                                    finalY + templateJigsawY
                                } else {
                                    if (groundLevel == -1) {
                                        groundLevel = chunkGenerator.getFirstFreeHeight(
                                            jigsawPos.x, jigsawPos.z,
                                            Heightmap.Types.WORLD_SURFACE_WG, level, randomState
                                        )
                                    }
                                    groundLevel + verticalOffset / 2
                                }

                                parentPiece.addJunction(
                                    JigsawJunction(
                                        targetPos.x, junctionY - yOffset + pieceGroundDelta,
                                        targetPos.z, verticalOffset, templateProjection
                                    )
                                )
                                newPiece.addJunction(
                                    JigsawJunction(
                                        jigsawPos.x, junctionY - templateJigsawY + newGroundDelta,
                                        jigsawPos.z, -verticalOffset, parentPiece.element.projection
                                    )
                                )

                                onPieceGenerated(newPiece)
                                
                                // Collect new tasks from this piece for next layer
                                if (depth + 1 < maxDepth) {
                                    return collectTasksFromPiece(newPiece, seed, depth + 1)
                                }
                                return emptyList()
                            }
                        }
                    }
                }
            }
            
            return emptyList()
        }

        private fun calculateExpansion(
            jigsaws: List<StructureTemplate.StructureBlockInfo>,
            boundingBox: BoundingBox,
            poolAliasLookup: PoolAliasLookup,
            pools: Registry<StructureTemplatePool>,
            structureTemplateManager: StructureTemplateManager
        ): Int {
            return jigsaws.stream()
                .mapToInt { jigsaw ->
                    if (!boundingBox.isInside(jigsaw.pos().relative(JigsawBlock.getFrontFacing(jigsaw.state())))) {
                        0
                    } else {
                        val poolKey = readPoolKey(jigsaw, poolAliasLookup)
                        val pool = pools.getHolder(poolKey)
                        val fallback = pool.map { it.value().fallback }

                        val poolSize = pool.map { it.value().getMaxSize(structureTemplateManager) }.orElse(0)
                        val fallbackSize = fallback.map { it.value().getMaxSize(structureTemplateManager) }.orElse(0)

                        poolSize.coerceAtLeast(fallbackSize)
                    }
                }
                .max()
                .orElse(0)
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
