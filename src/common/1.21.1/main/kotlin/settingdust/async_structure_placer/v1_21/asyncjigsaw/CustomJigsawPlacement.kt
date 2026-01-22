package settingdust.async_structure_placer.v1_21.asyncjigsaw

import com.google.common.collect.Lists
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
import net.minecraft.util.SequencedPriorityIterator
import net.minecraft.world.level.LevelHeightAccessor
import net.minecraft.world.level.block.JigsawBlock
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.chunk.ChunkGenerator
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.levelgen.RandomState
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
                        { piece -> onPieceGenerated(piece, false) }  // isFirst=false for remaining
                    )
                }
            } else {
                // Sync mode: generate all pieces synchronously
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
                    { piece -> onPieceGenerated(piece, false) }  // isFirst=false for remaining
                )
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
     * Stream-based piece placement - calls callback immediately when each piece is added
     */
    private fun addPiecesStreaming(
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
        onPieceGenerated: (PoolElementStructurePiece) -> Unit
    ) {
        val placer = Placer(
            pools, maxDepth, chunkGenerator, structureTemplateManager,
            random, onPieceGenerated  // Pass callback to placer
        )

        placer.tryPlacingChildren(
            startPiece, collisionDetector, 0, useExpansionHack,
            level, randomState, aliasLookup, liquidSettings
        )

        while (placer.placing.hasNext()) {
            val state = placer.placing.next()
            placer.tryPlacingChildren(
                state.piece, state.collisionDetector, state.depth, useExpansionHack,
                level, randomState, aliasLookup, liquidSettings
            )
        }
    }

    private data class PieceState(
        val piece: PoolElementStructurePiece,
        val collisionDetector: SpatialCollisionDetector,
        val depth: Int
    )

    /**
     * Modified Placer that calls callback immediately when piece is created
     */
    private class Placer(
        private val pools: Registry<StructureTemplatePool>,
        private val maxDepth: Int,
        private val chunkGenerator: ChunkGenerator,
        private val structureTemplateManager: StructureTemplateManager,
        private val random: RandomSource,
        private val onPieceGenerated: (PoolElementStructurePiece) -> Unit  // Streaming callback
    ) {
        val placing = SequencedPriorityIterator<PieceState>()

        fun tryPlacingChildren(
            piece: PoolElementStructurePiece,
            collisionDetector: SpatialCollisionDetector,
            depth: Int,
            useExpansionHack: Boolean,
            level: LevelHeightAccessor,
            randomState: RandomState,
            poolAliasLookup: PoolAliasLookup,
            liquidSettings: LiquidSettings
        ) {
            val element = piece.element
            val piecePos = piece.position
            val rotation = piece.rotation
            val projection = element.projection
            val rigid = projection == StructureTemplatePool.Projection.RIGID
            val boundingBox = piece.boundingBox
            val minY = boundingBox.minY()

            for (jigsaw in element.getShuffledJigsawBlocks(structureTemplateManager, piecePos, rotation, random)) {
                val direction = JigsawBlock.getFrontFacing(jigsaw.state())
                val jigsawPos = jigsaw.pos()
                val targetPos = jigsawPos.relative(direction)
                val yOffset = jigsawPos.y - minY
                var groundLevel = -1

                val poolKey = readPoolKey(jigsaw, poolAliasLookup)
                val poolHolder = pools.getHolder(poolKey)

                if (poolHolder.isEmpty) {
                    LOGGER.warn("Empty or non-existent pool: {}", poolKey.location())
                    continue
                }

                val pool = poolHolder.get()
                if (pool.value().size() == 0 && !pool.`is`(Pools.EMPTY)) {
                    LOGGER.warn("Empty or non-existent pool: {}", poolKey.location())
                    continue
                }

                val fallback = pool.value().fallback
                if (fallback.value().size() == 0 && !fallback.`is`(Pools.EMPTY)) {
                    LOGGER.warn(
                        "Empty or non-existent fallback pool: {}",
                        fallback.unwrapKey().map { it.location().toString() }.orElse("<unregistered>")
                    )
                    continue
                }

                val targetInside = boundingBox.isInside(targetPos)

                val templates = Lists.newArrayList<StructurePoolElement>()
                if (depth != maxDepth) {
                    templates.addAll(pool.value().getShuffledTemplates(random))
                }
                templates.addAll(fallback.value().getShuffledTemplates(random))

                val priority = jigsaw.nbt()?.getInt("placement_priority") ?: 0

                for (template in templates) {
                    if (template == EmptyPoolElement.INSTANCE) {
                        break
                    }

                    for (templateRotation in Rotation.getShuffled(random)) {
                        val templateJigsaws = template.getShuffledJigsawBlocks(
                            structureTemplateManager, BlockPos.ZERO, templateRotation, random
                        )
                        val templateBox =
                            template.getBoundingBox(structureTemplateManager, BlockPos.ZERO, templateRotation)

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
                                val newBox =
                                    template.getBoundingBox(structureTemplateManager, newPiecePos, templateRotation)
                                val newMinY = newBox.minY()
                                val templateProjection = template.projection
                                val templateRigid = templateProjection == StructureTemplatePool.Projection.RIGID
                                val templateJigsawY = templateJigsawPos.y
                                val verticalOffset =
                                    yOffset - templateJigsawY + JigsawBlock.getFrontFacing(jigsaw.state()).stepY

                                val finalY: Int = if (rigid && templateRigid) {
                                    minY + verticalOffset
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
                                    // Create new expanded box for collision check WITHOUT modifying movedBox
                                    BoundingBox(
                                        movedBox.minX(),
                                        movedBox.minY(),
                                        movedBox.minZ(),
                                        movedBox.maxX(),
                                        movedBox.minY() + expandedHeight,
                                        movedBox.maxZ()
                                    )
                                } else {
                                    movedBox
                                }

                                // Collision detection using Octree with expanded box
                                // Insert uses original movedBox to avoid blocking future placements
                                if (!collisionDetector.intersects(collisionBox)) {
                                    // Insert ORIGINAL box (not expanded) into collision detector
                                    collisionDetector.insert(movedBox)

                                    val pieceGroundDelta = piece.groundLevelDelta
                                    val newGroundDelta = if (templateRigid) {
                                        pieceGroundDelta - verticalOffset
                                    } else {
                                        template.groundLevelDelta
                                    }

                                    val newPiece = PoolElementStructurePiece(
                                        structureTemplateManager, template, movedPos,
                                        newGroundDelta, templateRotation, movedBox, liquidSettings
                                    )

                                    val junctionY: Int = if (rigid) {
                                        minY + yOffset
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

                                    piece.addJunction(
                                        JigsawJunction(
                                            targetPos.x, junctionY - yOffset + pieceGroundDelta,
                                            targetPos.z, verticalOffset, templateProjection
                                        )
                                    )
                                    newPiece.addJunction(
                                        JigsawJunction(
                                            jigsawPos.x, junctionY - templateJigsawY + newGroundDelta,
                                            jigsawPos.z, -verticalOffset, projection
                                        )
                                    )

                                    // STREAM: Call callback immediately when piece is created!
                                    onPieceGenerated(newPiece)

                                    if (depth + 1 <= maxDepth) {
                                        placing.add(PieceState(newPiece, collisionDetector, depth + 1), priority)
                                    }

                                    // Found a valid placement, move to next jigsaw
                                    break
                                }
                            }
                        }
                    }
                }
            }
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
}
