package settingdust.async_structure_placer.v1_21.util

import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.chunk.ChunkGenerator
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager
import net.minecraft.world.level.saveddata.SavedData
import settingdust.async_structure_placer.util.StructureTaskQueue

class PlannedStructureData(
    private val level: ServerLevel,
    private val structureTemplateManager: StructureTemplateManager
) : SavedData() {
    companion object {
        private const val DATA_ID = "async_structure_placer_planned_structures"

        @JvmStatic
        fun get(
            level: ServerLevel,
            generator: ChunkGenerator,
            structureTemplateManager: StructureTemplateManager
        ): PlannedStructureData {
            val data = level.dataStorage.computeIfAbsent(
                SavedData.Factory(
                    { PlannedStructureData(level, structureTemplateManager) },
                    { tag, registry -> load(level, generator, structureTemplateManager, tag) },
                    null
                ),
                DATA_ID
            )
            StructureTaskQueue.registerDirtyCallback(level.dimension().location()) { data.setDirty() }
            settingdust.async_structure_placer.asyncjigsaw.AsyncJigsawPlanner.registerDirtyCallback(level.dimension().location()) { data.setDirty() }
            return data
        }

        private fun load(
            level: ServerLevel,
            generator: ChunkGenerator,
            structureTemplateManager: StructureTemplateManager,
            tag: CompoundTag
        ): PlannedStructureData {
            val data = PlannedStructureData(level, structureTemplateManager)
            val context = StructurePieceSerializationContext(
                level.server.resourceManager,
                level.registryAccess(),
                level.server.structureTemplateManager
            )
            StructureTaskQueue.load(
                level.dimension().location(),
                context,
                tag,
                level,
                generator,
                structureTemplateManager
            )
            settingdust.async_structure_placer.asyncjigsaw.AsyncJigsawPlanner.load(level.dimension().location(), context, tag, level, generator, structureTemplateManager)
            return data
        }
    }

    override fun save(
        tag: CompoundTag,
        registry: HolderLookup.Provider
    ): CompoundTag {
        val context = StructurePieceSerializationContext(
            level.server.resourceManager,
            level.registryAccess(),
            structureTemplateManager
        )
        val saved = StructureTaskQueue.save(level.dimension().location(), context)
        if (saved.contains("tasks")) {
            tag.put("tasks", saved.getList("tasks", Tag.TAG_COMPOUND.toInt()))
        }
        
        // Save AsyncJigsawPlanner tasks
        val planningSaved = settingdust.async_structure_placer.asyncjigsaw.AsyncJigsawPlanner.save(level.dimension().location(), context)
        if (planningSaved.contains("planning_tasks")) {
            tag.put("planning_tasks", planningSaved.getList("planning_tasks", Tag.TAG_COMPOUND.toInt()))
        }
        return tag
    }
}
