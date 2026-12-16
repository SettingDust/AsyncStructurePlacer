package settingdust.async_structure_placer.mixin;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Replace StructureTemplate.Palette's cache HashMap with ConcurrentHashMap
 * for thread-safe access during parallel structure generation
 */
@Mixin(StructureTemplate.Palette.class)
public class StructureTemplatePaletteMixin {
    @Mutable
    @Shadow
    @Final
    private Map<Block, List<StructureTemplate.StructureBlockInfo>> cache;

    /**
     * Initialize cache as ConcurrentHashMap instead of HashMap
     */
    @Redirect(
            method = "<init>",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate$Palette;cache:Ljava/util/Map;",
                    opcode = Opcodes.PUTFIELD))
    private void initConcurrentCache(
            StructureTemplate.Palette instance,
            Map<Block, List<StructureTemplate.StructureBlockInfo>> value) {
        cache = new ConcurrentHashMap<>();
    }
}
