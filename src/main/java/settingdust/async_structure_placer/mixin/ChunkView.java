package settingdust.async_structure_placer.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import settingdust.async_structure_placer.LocalView;
import java.util.List;

@Mixin(ChunkAccess.class)
abstract class ChunkView implements LocalView {
    @Unique private volatile List<StructureStart> asp$starts = List.of();

    @Override public void aspSetStarts(List<StructureStart> starts) {
        if ((Object) this instanceof ImposterProtoChunk proxy) {
            ((LocalView) proxy.getWrapped()).aspSetStarts(starts);
        } else {
            asp$starts = List.copyOf(starts);
        }
    }

    @Override public List<StructureStart> aspStarts() {
        return (Object) this instanceof ImposterProtoChunk proxy
                ? ((LocalView) proxy.getWrapped()).aspStarts() : asp$starts;
    }
}
