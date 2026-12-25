package settingdust.async_structure_placer;

import com.ishland.c2me.base.common.scheduler.IVanillaChunkManager;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTaskPriorityQueueSorter;
import net.minecraft.server.level.GenerationChunkHolder;
import settingdust.async_structure_placer.mixin.WorldgenMailbox;

import java.util.concurrent.Executor;

public final class StartsExecutor {
    private static volatile boolean useC2me = FabricLoader.getInstance().isModLoaded("c2me-base");

    private StartsExecutor() {}

    public static void execute(ChunkMap map, GenerationChunkHolder holder, Runnable task) {
        if (useC2me) {
            Executor executor = null;
            try {
                executor = C2me.lookup(map, holder);
            } catch (NoClassDefFoundError | IncompatibleClassChangeError incompatible) {
                useC2me = false;
                org.slf4j.LoggerFactory.getLogger("async_structure_placer").warn(
                        "[ASP] Incompatible C2ME scheduler API, using the vanilla worldgen mailbox", incompatible);
            }
            // Never retry an actual submission: it may already own the callback.
            if (executor != null) {
                executor.execute(task);
                return;
            }
        }
        ((WorldgenMailbox) map).asp$worldgenMailbox().tell(ChunkTaskPriorityQueueSorter.message(holder, task));
    }

    // Keep optional API references out of the vanilla class. The stage still owns its region locks.
    private static final class C2me {
        static Executor lookup(ChunkMap map, GenerationChunkHolder holder) {
            if (!((Object) map instanceof IVanillaChunkManager manager)) return null;
            return manager.c2me$getSchedulingManager().positionedExecutor(holder.getPos().toLong());
        }
    }
}
