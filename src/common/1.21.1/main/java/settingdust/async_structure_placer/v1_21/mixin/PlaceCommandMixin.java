package settingdust.async_structure_placer.v1_21.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.commands.PlaceCommand;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import settingdust.async_structure_placer.async_jigsaw.AsyncJigsawPlanner;

@Mixin(PlaceCommand.class)
public class PlaceCommandMixin {
    
    @WrapMethod(method = "placeStructure")
    private static int async_structure_placer$wrapPlaceStructure(
            CommandSourceStack source,
            Holder.Reference<Structure> structure,
            BlockPos pos,
            Operation<Integer> original
    ) throws CommandSyntaxException {
        ServerLevel level = source.getLevel();
        AsyncJigsawPlanner.setCurrentLevel(level);
        
        try {
            return original.call(source, structure, pos);
        } finally {
            AsyncJigsawPlanner.setCurrentLevel(null);
        }
    }
}
