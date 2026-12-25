package settingdust.async_structure_placer.mixin;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import settingdust.async_structure_placer.LocalView;
import settingdust.async_structure_placer.Origin;
import settingdust.async_structure_placer.RemoteView;

import java.util.LinkedHashSet;
import java.util.List;

@Mixin(ChunkSerializer.class)
abstract class ChunkReferences {
    @Unique private static final String ASP_REFERENCES = "async_structure_placer:references";

    @Inject(method = "write", at = @At("RETURN"), require = 1)
    private static void asp$write(ServerLevel level, ChunkAccess chunk, CallbackInfoReturnable<CompoundTag> cir) {
        var origins = ((LocalView) chunk).aspView().getOrigins();
        if (origins.isEmpty()) return;
        var list = new ListTag();
        for (var origin : origins) {
            var entry = new CompoundTag();
            entry.putString("set", origin.getId().toString());
            entry.putLong("pos", origin.getPos().toLong());
            list.add(entry);
        }
        cir.getReturnValue().put(ASP_REFERENCES, list);
    }

    @Inject(method = "read", at = @At("RETURN"), require = 1)
    private static void asp$read(ServerLevel level, PoiManager poi, RegionStorageInfo info, ChunkPos target,
                                 CompoundTag tag, CallbackInfoReturnable<ProtoChunk> cir) {
        var list = tag.getList(ASP_REFERENCES, Tag.TAG_COMPOUND);
        if (list.isEmpty()) return;
        var origins = new LinkedHashSet<Origin>();
        for (int i = 0; i < list.size(); i++) {
            var entry = list.getCompound(i);
            var id = ResourceLocation.tryParse(entry.getString("set"));
            if (id == null || !entry.contains("pos", Tag.TAG_LONG)) continue;
            var pos = new ChunkPos(entry.getLong("pos"));
            if (target.getChessboardDistance(pos) > 8) origins.add(new Origin(id, pos));
        }
        ((LocalView) cir.getReturnValue()).aspSetView(new RemoteView(List.copyOf(origins), List.of()));
    }
}
