package settingdust.async_structure_placer.util

import net.minecraft.core.BlockPos
import net.minecraft.core.RegistryAccess
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.NbtUtils
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import java.util.ArrayList

object AsyncStructureDataHelper {
    private const val TAG_HISTORY = "History"

    fun registerCallbacks(dimension: ResourceLocation, setDirty: () -> Unit) {
        AsyncStructureContext.get(dimension).setDirtyCallback(setDirty)
    }

    fun save(dimension: ResourceLocation, tag: CompoundTag, registryAccess: RegistryAccess): CompoundTag {
        val context = AsyncStructureContext.get(dimension)
        val historyList = ListTag()
        val registry = registryAccess.registryOrThrow(Registries.STRUCTURE)

        context.blockPlacementHistory.forEach { (key, records) ->
            val structure = key.first
            val chunkPos = key.second

            val entryTag = CompoundTag()
            entryTag.putString("Structure", registry.getKey(structure).toString())
            entryTag.putLong("ChunkPos", chunkPos.toLong())

            val recordsTag = ListTag()
            synchronized(records) {
                records.forEach { record ->
                    val recordTag = CompoundTag()
                    recordTag.putLong("Pos", record.pos.asLong())
                    recordTag.put("OldState", NbtUtils.writeBlockState(record.oldState))
                    recordTag.put("NewState", NbtUtils.writeBlockState(record.newState))
                    recordsTag.add(recordTag)
                }
            }
            entryTag.put("Records", recordsTag)
            historyList.add(entryTag)
        }

        tag.put(TAG_HISTORY, historyList)
        return tag
    }

    fun load(dimension: ResourceLocation, tag: CompoundTag, level: ServerLevel) {
        val context = AsyncStructureContext.get(dimension)
        val historyList = tag.getList(TAG_HISTORY, Tag.TAG_COMPOUND.toInt())

        for (i in 0 until historyList.size) {
            val entryTag = historyList.getCompound(i)
            val structureKey = ResourceLocation.tryParse(entryTag.getString("Structure"))
            val structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE).get(structureKey) ?: continue
            val chunkPos = ChunkPos(entryTag.getLong("ChunkPos"))

            val recordsTag = entryTag.getList("Records", Tag.TAG_COMPOUND.toInt())
            val records = ArrayList<BlockChangeRecord>()

            for (j in 0 until recordsTag.size) {
                val recordTag = recordsTag.getCompound(j)
                val pos = BlockPos.of(recordTag.getLong("Pos"))
                val oldState = NbtUtils.readBlockState(level.holderLookup(BuiltInRegistries.BLOCK.key()), recordTag.getCompound("OldState"))
                val newState = NbtUtils.readBlockState(level.holderLookup(BuiltInRegistries.BLOCK.key()), recordTag.getCompound("NewState"))
                records.add(BlockChangeRecord(pos, oldState, newState))
            }

            context.blockPlacementHistory[structure to chunkPos] = records
        }
    }
}
