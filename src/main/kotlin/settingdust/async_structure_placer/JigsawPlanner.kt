package settingdust.async_structure_placer

import kotlinx.coroutines.Job
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.levelgen.WorldGenerationContext
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext
import net.minecraft.world.level.levelgen.structure.Structure.GenerationStub
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.shapes.BooleanOp
import net.minecraft.world.phys.shapes.Shapes
import java.util.Optional
import java.util.function.Predicate

/** Only ASP supplies this predicate to Structure.generate. Vanilla still performs the biome check. */
internal class JigsawPlanner(
    private val settings: JigsawStructureAccess,
    private val job: Job,
    private val biome: Predicate<Holder<Biome>>
) : Predicate<Holder<Biome>> {
    override fun test(value: Holder<Biome>) = biome.test(value)

    fun plan(input: GenerationContext): Optional<GenerationStub> {
        val random = input.random()
        val generator = input.chunkGenerator()
        val height = input.heightAccessor()
        val templates = input.structureTemplateManager()
        val y = settings.aspStartHeight().sample(random, WorldGenerationContext(generator, height))
        val start = input.chunkPos().getBlockAt(0, y, 0)
        val aliases = PoolAliasLookup.create(settings.aspAliases(), start, input.seed())
        val pools = input.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL)
        val rotation = Rotation.getRandom(random)
        val holder = settings.aspPool()
        val pool = holder.unwrapKey().map(aliases::lookup).flatMap(pools::getOptional).orElse(holder.value())
        val element = pool.getRandomTemplate(random)
        if (element === EmptyPoolElement.INSTANCE) return Optional.empty()

        val name = settings.aspAnchor().orElse(null)
        val offset = if (name == null) BlockPos.ZERO else {
            val anchor = element.getShuffledJigsawBlocks(templates, start, rotation, random).firstOrNull {
                ResourceLocation.tryParse(it.nbt()!!.getString("name")) == name
            } ?: return Optional.empty()
            anchor.pos().subtract(start)
        }
        val origin = start.subtract(offset)
        val box = element.getBoundingBox(templates, origin, rotation)
        val root = PoolElementStructurePiece(templates, element, origin, element.groundLevelDelta,
            rotation, box, settings.aspLiquids())
        // Preserve truncation toward zero for negative odd sums.
        val x = (box.minX() + box.maxX()) / 2
        val z = (box.minZ() + box.maxZ()) / 2
        val ground = settings.aspProjection().map {
            y + generator.getFirstFreeHeight(x, z, it, height, input.randomState())
        }.orElse(origin.y)
        root.move(0, ground - box.minY() - root.groundLevelDelta, 0)
        val centerY = ground + offset.y
        return Optional.of(GenerationStub(BlockPos(x, centerY, z)) { builder ->
            if (settings.aspDepth() == 0) return@GenerationStub
            val d = settings.aspDistance()
            val padding = settings.aspPadding()
            val low = maxOf(centerY - d, height.minBuildHeight + padding.bottom())
            val high = minOf(centerY + d + 1, height.maxBuildHeight - padding.top())
            val bounds = AABB((x - d).toDouble(), low.toDouble(), (z - d).toDouble(),
                (x + d + 1).toDouble(), high.toDouble(), (z + d + 1).toDouble())
            val space = Shapes.join(Shapes.create(bounds), Shapes.create(AABB.of(root.boundingBox)), BooleanOp.ONLY_FIRST)
            JigsawExpansion(input, aliases, settings, job).run(root, space).forEach(builder::addPiece)
        })
    }
}
