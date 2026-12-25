package settingdust.async_structure_placer.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import settingdust.async_structure_placer.LocalView;
import settingdust.async_structure_placer.RemoteView;
import java.util.List;
import java.util.Set;
import net.minecraft.resources.ResourceLocation;
import settingdust.async_structure_placer.OriginFilter;

@Mixin(ChunkAccess.class)
abstract class ChunkView implements LocalView, OriginFilter {
    @Unique private volatile RemoteView asp$view = RemoteView.EMPTY;
    @Unique private volatile Set<ResourceLocation> asp$blocked = Set.of();

    @Override public void aspBlockSets(Set<ResourceLocation> ids) {
        asp$blocked = Set.copyOf(ids);
    }

    @Override public Set<ResourceLocation> aspBlockedSets() {
        return asp$blocked;
    }

    @Override public void aspSetView(RemoteView view) {
        if ((Object) this instanceof ImposterProtoChunk proxy) {
            ((LocalView) proxy.getWrapped()).aspSetView(view);
        } else {
            asp$view = view;
        }
    }

    @Override public RemoteView aspView() {
        return (Object) this instanceof ImposterProtoChunk proxy
                ? ((LocalView) proxy.getWrapped()).aspView() : asp$view;
    }

    @Override public List<StructureStart> aspStarts() {
        return aspView().getStarts();
    }
}
