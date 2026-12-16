package settingdust.async_structure_placer.structure_predictor

import kotlinx.coroutines.*
import net.minecraft.core.RegistryAccess
import net.minecraft.core.registries.Registries
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkGenerator
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState
import net.minecraft.world.level.levelgen.RandomState
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.StructureStart
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager
import settingdust.async_structure_placer.AsyncStructurePlacer
import settingdust.async_structure_placer.AsyncStructurePlacerConfig
import settingdust.async_structure_placer.util.AsyncStructureContext
import settingdust.async_structure_placer.util.ChunkAdapter
import kotlin.jvm.optionals.getOrNull
import kotlin.math.abs
import kotlin.system.measureTimeMillis

object StructureTaskQueue {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob() + CoroutineName("StructureTaskQueue"))

    @JvmStatic
    fun registerDirtyCallback(dimension: ResourceLocation, callback: () -> Unit) {
        AsyncStructureContext.get(dimension).setDirtyCallback(callback)
    }

    private fun markDirty(dimension: ResourceLocation) {
        AsyncStructureContext.get(dimension).markDirty()
    }

    @JvmStatic
    fun tick(level: ServerLevel) {
        val dimension = level.dimension().location()
        val players = level.players()
        val generator = level.chunkSource.generator
        val structureState = level.chunkSource.generatorState
        val randomState = level.chunkSource.randomState()
        val seed = level.seed
        val registryAccess = level.registryAccess()
        val structureTemplateManager = level.server.structureManager

        val context = AsyncStructureContext.get(dimension)
        val lastPositions = context.playerLastPositions

        val allPlayerPositions = players.map { it.chunkPosition() }

        for (player in players) {
            val currentPos = player.chunkPosition()
            val lastPos = lastPositions[player.uuid]

            if (lastPos == null || abs(currentPos.x - lastPos.x) > 4 || abs(currentPos.z - lastPos.z) > 4) {
                lastPositions[player.uuid] = currentPos

                // Predict radius set from config
                val radius = AsyncStructurePlacerConfig.instance.defaultPredicationRange.get()

                AsyncStructurePlacer.LOGGER.debug(
                    "Player {} moved to {}, triggering prediction in radius {} around {}",
                    player.name.string,
                    currentPos,
                    radius,
                    currentPos
                )

                cleanup(dimension, allPlayerPositions, 32)
                queuePrediction(
                    level,
                    generator,
                    structureState,
                    randomState,
                    seed,
                    currentPos.x - radius,
                    currentPos.z - radius,
                    currentPos.x + radius,
                    currentPos.z + radius,
                    registryAccess,
                    structureTemplateManager
                )
            }
        }

        // Every 300 ticks cleanup distant tasks
        if (level.server.tickCount % 300 == 0) {
            // Cleanup tasks that are far from ALL players (union logic)
            cleanup(dimension, allPlayerPositions, 32)
        }
    }

    @JvmStatic
    fun queuePrediction(
        level: ServerLevel,
        generator: ChunkGenerator,
        state: ChunkGeneratorStructureState,
        randomState: RandomState,
        seed: Long,
        minChunkX: Int,
        minChunkZ: Int,
        maxChunkX: Int,
        maxChunkZ: Int,
        registryAccess: RegistryAccess,
        structureTemplateManager: StructureTemplateManager,
        centerChunk: ChunkPos? = null
    ) {
        val dimension = level.dimension().location()
        scope.launch {
            val predictions = StructurePredictor.predictStructures(
                generator,
                state,
                randomState,
                seed,
                minChunkX,
                minChunkZ,
                maxChunkX,
                maxChunkZ,
                registryAccess,
                structureTemplateManager,
                level,
                centerChunk
            )

            if (predictions.isNotEmpty()) {
                AsyncStructurePlacer.LOGGER.info(
                    "Predicted {} structures in range [{}, {}] to [{}, {}] in {}",
                    predictions.size,
                    minChunkX,
                    minChunkZ,
                    maxChunkX,
                    maxChunkZ,
                    dimension
                )
            }

            for (info in predictions) {
                val structure = info.holder.value()
                val deferred = getOrStart(dimension, structure, info.pos) {
                    var start: StructureStart = StructureStart.INVALID_START
                    val time = measureTimeMillis {
                        val piecesBuilder = info.stub.piecesBuilder
                        start = StructureStart(structure, info.pos, 0, piecesBuilder.build())
                    }

                    AsyncStructurePlacer.LOGGER.info(
                        "Generated {} in {}ms at {}",
                        info.holder.unwrapKey().getOrNull()?.location() ?: structure,
                        time,
                        start.boundingBox.center
                    )

                    return@getOrStart start
                }

                launch {
                    val start = deferred.await()
                    if (start.isValid) {
                        level.server.execute {
                            val chunk = ChunkAdapter.getStructureStartsChunk(level, info.pos)
                            if (chunk != null) {
                                chunk.setStartForStructure(structure, start)
                                chunk.isUnsaved = true
                                markDirty(dimension)
                            }
                        }
                    }
                }
            }
        }
    }

    @JvmStatic
    fun getOrStart(
        dimension: ResourceLocation,
        structure: Structure,
        pos: ChunkPos,
        factory: suspend () -> StructureStart
    ): Deferred<StructureStart> {
        val context = AsyncStructureContext.get(dimension)
        val dimensionTasks = context.predictionTasks
        var newlyAdded = false
        val deferred = dimensionTasks.getOrPut(structure to pos) {
            newlyAdded = true
            AsyncStructurePlacer.LOGGER.debug("New prediction task added: {} at {} in {}", structure, pos, dimension)
            scope.async {
                try {
                    val start = factory()
                    if (start.isValid) markDirty(dimension)
                    start
                } catch (e: Exception) {
                    StructureStart.INVALID_START
                }
            }
        }
        if (newlyAdded) markDirty(dimension)
        return deferred
    }

    @JvmStatic
    fun get(dimension: ResourceLocation, structure: Structure, pos: ChunkPos): Deferred<StructureStart>? =
        AsyncStructureContext.get(dimension).predictionTasks[structure to pos]

    @JvmStatic
    fun remove(dimension: ResourceLocation, structure: Structure, pos: ChunkPos) {
        if (AsyncStructureContext.get(dimension).predictionTasks.remove(structure to pos) != null) {
            markDirty(dimension)
        }
    }

    @JvmStatic
    fun cleanup(dimension: ResourceLocation, positions: List<ChunkPos>, radius: Int) {
        if (positions.isEmpty()) return
        val context = AsyncStructureContext.get(dimension)
        val dimensionTasks = context.predictionTasks
        val removed = dimensionTasks.keys.removeIf { (_, taskPos) ->
            // Remove only if beyond radius from ALL positions (union logic)
            positions.all { playerPos ->
                abs(taskPos.x - playerPos.x) > radius || abs(taskPos.z - playerPos.z) > radius
            }
        }
        if (removed) markDirty(dimension)
    }

    @JvmStatic
    fun save(dimension: ResourceLocation, context: StructurePieceSerializationContext): CompoundTag {
        val tag = CompoundTag()
        val list = ListTag()
        val dimensionTasks = AsyncStructureContext.get(dimension).predictionTasks
        val structureRegistry = context.registryAccess().registryOrThrow(Registries.STRUCTURE)

        for (taskEntry in dimensionTasks.entries) {
            val key = taskEntry.key
            val structure = key.first
            val pos = key.second
            val deferred = taskEntry.value

            val entry = CompoundTag()
            val structureId = structureRegistry.getKey(structure) ?: continue
            entry.putString("id", structureId.toString())
            entry.putInt("x", pos.x)
            entry.putInt("z", pos.z)

            if (deferred.isCompleted) {
                val start = runBlocking { deferred.await() }
                if (start.isValid) {
                    entry.put("data", start.createTag(context, pos))
                    entry.putBoolean("completed", true)
                } else continue
            } else {
                entry.putBoolean("completed", false)
            }
            list.add(entry)
        }
        tag.put("tasks", list)
        return tag
    }

    @JvmStatic
    fun load(
        dimension: ResourceLocation,
        context: StructurePieceSerializationContext,
        tag: CompoundTag,
        level: ServerLevel,
        generator: ChunkGenerator,
        structureTemplateManager: StructureTemplateManager
    ) {
        val list = tag.getList("tasks", Tag.TAG_COMPOUND.toInt())
        val dimensionTasks = AsyncStructureContext.get(dimension).predictionTasks
        val structureRegistry = context.registryAccess().registryOrThrow(Registries.STRUCTURE)
        val seed = level.seed

        for (i in 0 until list.size) {
            val entry = list.getCompound(i)
            val structureId = ResourceLocation.tryParse(entry.getString("id")) ?: continue
            val structure = structureRegistry.get(structureId) ?: continue
            val pos = ChunkPos(entry.getInt("x"), entry.getInt("z"))

            if (entry.getBoolean("completed")) {
                val data = entry.getCompound("data")
                val start = StructureStart.loadStaticStart(context, data, seed)
                if (start != null && start.isValid) {
                    dimensionTasks[structure to pos] = CompletableDeferred(start)
                }
            } else {
                // If not completed before, restart generation after reload
                getOrStart(dimension, structure, pos) {
                    structure.generate(
                        context.registryAccess(),
                        generator,
                        generator.biomeSource,
                        level.chunkSource.randomState(),
                        structureTemplateManager,
                        seed,
                        pos,
                        0,
                        ChunkAdapter.getEmptyChunk(level, pos)!!
                    ) { structure.biomes().contains(it) }
                }
            }
        }
    }

    @JvmStatic
    fun awaitAll(dimension: ResourceLocation, currentChunk: ChunkPos, radius: Int) {
        val dimensionTasks = AsyncStructureContext.get(dimension).predictionTasks
        val tasksToWait = dimensionTasks.filter { (key, _) ->
            val pos = key.second
            abs(pos.x - currentChunk.x) <= radius && abs(pos.z - currentChunk.z) <= radius
        }.values

        if (tasksToWait.isEmpty()) return

        runBlocking {
            tasksToWait.forEach { it.await() }
        }
    }

    @JvmStatic
    fun <T> await(deferred: Deferred<T>): T = runBlocking { deferred.await() }
}
