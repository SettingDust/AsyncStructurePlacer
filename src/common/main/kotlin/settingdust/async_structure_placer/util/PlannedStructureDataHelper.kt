package settingdust.async_structure_placer.util

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.chunk.ChunkGenerator
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager
import settingdust.async_structure_placer.async_jigsaw.AsyncJigsawPlanner
import settingdust.async_structure_placer.structure_predictor.StructureTaskQueue

object PlannedStructureDataHelper {
    private const val TAG_TASKS = "tasks"
    private const val TAG_PLANNING_TASKS = "planning_tasks"

    fun registerCallbacks(dimension: ResourceLocation, setDirty: () -> Unit) {
        StructureTaskQueue.registerDirtyCallback(dimension, setDirty)
        AsyncJigsawPlanner.registerDirtyCallback(dimension, setDirty)
    }

    fun load(
        dimension: ResourceLocation,
        context: StructurePieceSerializationContext,
        tag: CompoundTag,
        level: ServerLevel,
        generator: ChunkGenerator,
        structureTemplateManager: StructureTemplateManager
    ) {
        StructureTaskQueue.load(
            dimension,
            context,
            tag,
            level,
            generator,
            structureTemplateManager
        )
        AsyncJigsawPlanner.load(
            dimension,
            context,
            tag,
            level,
            generator,
            structureTemplateManager
        )
    }

    fun save(
        dimension: ResourceLocation,
        context: StructurePieceSerializationContext,
        tag: CompoundTag
    ): CompoundTag {
        val saved = StructureTaskQueue.save(dimension, context)
        if (saved.contains(TAG_TASKS)) {
            tag.put(TAG_TASKS, saved.getList(TAG_TASKS, Tag.TAG_COMPOUND.toInt()))
        }

        // Save AsyncJigsawPlanner tasks
        val planningSaved = AsyncJigsawPlanner.save(dimension, context)
        if (planningSaved.contains(TAG_PLANNING_TASKS)) {
            tag.put(TAG_PLANNING_TASKS, planningSaved.getList(TAG_PLANNING_TASKS, Tag.TAG_COMPOUND.toInt()))
        }
        return tag
    }
}
