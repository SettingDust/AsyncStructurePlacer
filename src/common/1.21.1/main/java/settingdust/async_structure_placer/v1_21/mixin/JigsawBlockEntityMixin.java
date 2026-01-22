package settingdust.async_structure_placer.v1_21.mixin;

import net.minecraft.world.level.block.entity.JigsawBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Unique;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Optimize JointType.byName from O(n) to O(1) using HashMap cache
 */
@Mixin(JigsawBlockEntity.JointType.class)
public class JigsawBlockEntityMixin {
    
    @Unique
    private static final Map<String, JigsawBlockEntity.JointType> async_structure_placer$BY_NAME_CACHE = new HashMap<>();
    
    /**
     * @author AsyncStructurePlacer
     * @reason Optimize from O(n) stream filter to O(1) HashMap lookup for better performance
     */
    @Overwrite
    public static Optional<JigsawBlockEntity.JointType> byName(String name) {
        // Lazy initialization of cache on first access
        if (async_structure_placer$BY_NAME_CACHE.isEmpty()) {
            for (JigsawBlockEntity.JointType type : JigsawBlockEntity.JointType.values()) {
                async_structure_placer$BY_NAME_CACHE.put(type.getSerializedName(), type);
            }
        }
        
        // O(1) lookup instead of O(n) stream filter
        return Optional.ofNullable(async_structure_placer$BY_NAME_CACHE.get(name));
    }
}
