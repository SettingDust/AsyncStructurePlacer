package test;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import settingdust.async_structure_placer.WorldPlans;
import java.util.Set;
import java.util.concurrent.*;
import java.util.function.Supplier;

public final class CancellationChecks {
    private static volatile CancellationChecks test;
    private final ChunkPos origin;
    private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    private final CompletableFuture<Boolean> cancelled = new CompletableFuture<>();
    private volatile Thread worker;
    private int expanded;

    private CancellationChecks(ChunkPos origin) { this.origin = origin; }

    public static StructureStart observe(ChunkPos pos, Supplier<StructureStart> generate) {
        var check = test;
        if (check == null || !pos.equals(check.origin)) return generate.get();
        check.worker = Thread.currentThread();
        try {
            var start = generate.get();
            if (start.isValid()) check.cancelled.complete(false);
            return start;
        } catch (CancellationException expected) {
            check.cancelled.complete(true);
            throw expected;
        } finally { check.worker = null; }
    }

    public static void afterParent() {
        var check = test;
        if (check == null || Thread.currentThread() != check.worker || ++check.expanded != 1) return;
        check.entered.countDown();
        try {
            if (!check.release.await(30, TimeUnit.SECONDS)) throw new AssertionError("release timeout");
        } catch (InterruptedException e) { throw new AssertionError(e); }
    }

    static void verify(ServerLevel level, ChunkPos origin) throws Exception {
        var id = ResourceLocation.withDefaultNamespace("villages");
        // Fixture influence 18, start at 82, retain through 90 (Chebyshev distance).
        for (int distance : new int[]{90, 91, -1}) {
            var check = new CancellationChecks(origin);
            try (var plans = new WorldPlans(level)) {
                test = check;
                try {
                    plans.predict(Set.of(origin));
                    if (!check.entered.await(45, TimeUnit.SECONDS)) throw new AssertionError("no expansion");
                    var other = new ChunkPos(origin.x - 200, origin.z);
                    var edge = new ChunkPos(origin.x + distance, origin.z + distance);
                    plans.predict(distance < 0 ? Set.of() : Set.of(other, edge));
                } finally { check.release.countDown(); }
                boolean stopped = check.cancelled.get(45, TimeUnit.SECONDS);
                if (stopped != (distance != 90) || (stopped && check.expanded != 1))
                    throw new AssertionError("distance=" + distance + " expanded=" + check.expanded);
                if (stopped && plans.isReady(id, origin)) throw new AssertionError("published cancelled start");
                if (stopped) plans.predict(Set.of(origin));
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
                while (!plans.isReady(id, origin)) {
                    if (System.nanoTime() > end) throw new AssertionError("no complete layout after return");
                    Thread.sleep(5);
                }
                plans.predict(Set.of());
                if (!plans.isReady(id, origin)) throw new AssertionError("lost completed layout");
                System.out.println("ASP_CANCEL_OK distance=" + distance + " stopped=" + stopped);
            } finally { test = null; }
        }
    }
}
