package settingdust.async_structure_placer.structure_predictor

import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement
import java.util.concurrent.ConcurrentHashMap

interface StructurePlacementStrategy<T : StructurePlacement> {
    fun getPotentialChunks(
        placement: T,
        state: ChunkGeneratorStructureState,
        seed: Long,
        minChunkX: Int,
        minChunkZ: Int,
        maxChunkX: Int,
        maxChunkZ: Int
    ): List<ChunkPos>
}

object StructurePlacementStrategyRegistry {
    private val strategies = ConcurrentHashMap<Class<out StructurePlacement>, StructurePlacementStrategy<*>>()

    init {
        register(ConcentricRingsStructurePlacementStrategy)
        register(RandomSpreadStructurePlacementStrategy)
    }

    inline fun <reified T : StructurePlacement> register(strategy: StructurePlacementStrategy<T>) {
        register(T::class.java, strategy)
    }

    fun <T : StructurePlacement> register(type: Class<T>, strategy: StructurePlacementStrategy<T>) {
        strategies[type] = strategy
    }

    inline fun <reified T : StructurePlacement> get(): StructurePlacementStrategy<T>? {
        return get(T::class.java)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : StructurePlacement> get(type: Class<out T>): StructurePlacementStrategy<T>? {
        return strategies[type] as? StructurePlacementStrategy<T>
    }
}

object ConcentricRingsStructurePlacementStrategy : StructurePlacementStrategy<ConcentricRingsStructurePlacement> {
    override fun getPotentialChunks(
        placement: ConcentricRingsStructurePlacement,
        state: ChunkGeneratorStructureState,
        seed: Long,
        minChunkX: Int,
        minChunkZ: Int,
        maxChunkX: Int,
        maxChunkZ: Int
    ): List<ChunkPos> {
        val ring = state.getRingPositionsFor(placement) ?: return emptyList()
        return ring.filter { pos ->
            pos.x in minChunkX..maxChunkX && pos.z in minChunkZ..maxChunkZ
        }
    }
}

object RandomSpreadStructurePlacementStrategy : StructurePlacementStrategy<RandomSpreadStructurePlacement> {
    override fun getPotentialChunks(
        placement: RandomSpreadStructurePlacement,
        state: ChunkGeneratorStructureState,
        seed: Long,
        minChunkX: Int,
        minChunkZ: Int,
        maxChunkX: Int,
        maxChunkZ: Int
    ): List<ChunkPos> {
        val result = mutableListOf<ChunkPos>()
        val spacing = placement.spacing()
        val startI = Math.floorDiv(minChunkX, spacing)
        val endI = Math.floorDiv(maxChunkX, spacing)
        val startJ = Math.floorDiv(minChunkZ, spacing)
        val endJ = Math.floorDiv(maxChunkZ, spacing)

        for (i in startI..endI) {
            for (j in startJ..endJ) {
                val candidate = placement.getPotentialStructureChunk(seed, i * spacing, j * spacing)
                if (candidate.x in minChunkX..maxChunkX && candidate.z in minChunkZ..maxChunkZ) {
                    result.add(candidate)
                }
            }
        }
        return result
    }
}
