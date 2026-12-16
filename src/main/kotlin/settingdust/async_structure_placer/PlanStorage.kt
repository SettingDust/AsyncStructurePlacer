package settingdust.async_structure_placer

import com.google.common.hash.Hashing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.minecraft.nbt.NbtAccounter
import net.minecraft.nbt.NbtIo
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.dimension.DimensionType
import net.minecraft.world.level.levelgen.structure.StructureStart
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext
import net.minecraft.world.level.storage.LevelResource
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Publish a complete plan before allowing any of its chunks to advance. */
internal class PlanStorage(private val level: ServerLevel) {
    private val root = DimensionType.getStorageFolder(level.dimension(), level.server.getWorldPath(LevelResource.ROOT))
        .resolve("async_structure_placer/v1")
    private val context = StructurePieceSerializationContext.fromLevel(level)

    suspend fun resolve(id: ResourceLocation, pos: ChunkPos, generate: () -> StructureStart): StructureStart {
        val hash = Hashing.murmur3_128().hashString("${level.seed}:$id", Charsets.UTF_8)
        val directory = root.resolve(hash.toString())
        val path = directory.resolve("${pos.x}.${pos.z}.nbt")
        val tag = withContext(Dispatchers.IO) {
            if (Files.exists(path)) NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap()) else null
        }
        if (tag != null) {
            if (tag.getString("id") == "INVALID") return StructureStart.INVALID_START
            return checkNotNull(StructureStart.loadStaticStart(context, tag, level.seed)) { "Invalid plan $path" }
        }
        val start = generate()
        withContext(Dispatchers.IO) {
            Files.createDirectories(directory)
            val temp = Files.createTempFile(directory, "plan-", ".tmp")
            try {
                NbtIo.writeCompressed(start.createTag(context, pos), temp)
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE)
            } finally {
                Files.deleteIfExists(temp)
            }
        }
        return start
    }
}
