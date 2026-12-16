package settingdust.async_structure_placer

import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.levelgen.LegacyRandomSource
import net.minecraft.world.level.levelgen.WorldgenRandom
import net.minecraft.world.level.levelgen.structure.StructureSet
import net.minecraft.world.level.levelgen.structure.StructureStart
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

interface PlanOwner {
    fun aspPlans(): WorldPlans
}

interface LocalView {
    fun aspSetStarts(starts: List<StructureStart>)
    fun aspStarts(): List<StructureStart>
}

class WorldPlans(private val level: ServerLevel) : AutoCloseable {
    companion object {
        init {
            // Vanilla exposes its rotation map before filling it. Warm it once
            // under the JVM class initialization lock before workers can run.
            com.mojang.math.OctahedralGroup.values().forEach { it.rotate(net.minecraft.core.Direction.UP) }
        }
    }

    private val state = level.chunkSource.generatorState
    private val generator = level.chunkSource.generator
    private val storage = PlanStorage(level)
    private val workers = Executors.newFixedThreadPool(2) { task ->
        Thread(task, "Jigsaw planning ${level.dimension().location()}").apply { isDaemon = true }
    }
    private data class Key(val id: ResourceLocation, val pos: ChunkPos)
    private val cache = PlanCache<Key, StructureStart>(workers, 256)

    private data class Group(
        val id: ResourceLocation, val set: StructureSet,
        val placement: RandomSpreadStructurePlacement, val radius: Int
    )

    private val groups by lazy {
        state.possibleStructureSets().mapNotNull { holder ->
            val id = holder.unwrapKey().orElse(null)?.location() ?: return@mapNotNull null
            val set = holder.value()
            val placement = set.placement() as? RandomSpreadStructurePlacement ?: return@mapNotNull null
            val distance = set.structures().maxOf { entry ->
                val jigsaw = entry.structure().value() as? JigsawRange ?: return@mapNotNull null
                jigsaw.aspDistance()
            }
            // Vanilla structures already have a local reference path. For extended
            // packs allow a 48-block root offset plus the terrain adjustment.
            val radius = if (distance <= 116) 0 else Math.ceilDiv(distance + 48 + 12, 16)
            Group(id, set, placement, radius)
        }
    }

    private fun request(group: Group, pos: ChunkPos) = cache.request(Key(group.id, pos)) {
        if (group.radius == 0) generate(group.set, pos)
        else storage.resolve(group.id, pos) { generate(group.set, pos) }
    }

    // Preserve vanilla weighted removal and biome rejection, including retries.
    private fun generate(set: StructureSet, pos: ChunkPos): StructureStart {
        val entries = set.structures().toMutableList()
        val random = WorldgenRandom(LegacyRandomSource(0))
        random.setLargeFeatureSeed(state.levelSeed, pos.x, pos.z)
        while (entries.isNotEmpty()) {
            var ticket = random.nextInt(entries.sumOf { it.weight() })
            val index = entries.indexOfFirst { ticket -= it.weight(); ticket < 0 }
            val structure = entries.removeAt(index).structure().value()
            val start = structure.generate(
                level.registryAccess(), generator, generator.biomeSource, state.randomState(),
                level.structureManager, state.levelSeed, pos, 0, level, structure.biomes()::contains
            )
            if (start.isValid) {
                start.boundingBox // populate the lazy bounds before sharing
                return start
            }
        }
        return StructureStart.INVALID_START
    }

    fun prepareStarts(chunk: ChunkAccess): CompletableFuture<List<StructureStart>> {
        val pos = chunk.pos
        return gather(groups.mapNotNull { group ->
            if (group.set.structures().any { chunk.getStartForStructure(it.structure().value())?.isValid == true }) null
            else if (group.placement.isStructureChunk(state, pos.x, pos.z)) request(group, pos)
            else null
        })
    }

    fun prepareView(chunk: ChunkAccess): CompletableFuture<List<StructureStart>> {
        val target = chunk.pos
        val tasks = mutableListOf<CompletableFuture<StructureStart>>()
        for (group in groups) {
            if (group.radius <= 8) continue
            val placement = group.placement
            cells(target.x, target.z, group.radius, placement.spacing()) { x, z ->
                val pos = placement.getPotentialStructureChunk(state.levelSeed, x, z)
                if (target.getChessboardDistance(pos) in 9..group.radius &&
                    placement.isStructureChunk(state, pos.x, pos.z)) {
                    tasks += request(group, pos)
                }
            }
        }
        return gather(tasks).thenApply { results ->
            results.filter { it.isValid && it.boundingBox.intersects(
                target.minBlockX, target.minBlockZ, target.maxBlockX, target.maxBlockZ
            ) }
        }
    }

    override fun close() = workers.shutdown()
}
