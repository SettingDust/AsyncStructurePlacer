package test;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import settingdust.async_structure_placer.*;

/** Observe the actual production cache without adding any admission hooks. */
final class FallbackOwners {
    private enum Mode { RESERVED, WAITER_RETRY, FAIL_RETRY, CANCEL_RETRY }

    static void verify(ServerLevel level, ChunkPos pos) throws Exception {
        var id = ResourceLocation.withDefaultNamespace("strongholds");
        var small = level.registryAccess().registryOrThrow(Registries.STRUCTURE_SET).get(id);
        var local = small.structures().getFirst().structure().value();
        var placement = (RandomSpreadStructurePlacement) small.placement();
        var next = placement.getPotentialStructureChunk(level.getSeed(), pos.x + 2 * placement.spacing(), pos.z);
        var players = new LinkedHashSet<>(List.of(pos, next));
        for (var mode : Mode.values()) try (var plans = new WorldPlans(level)) {
            var cache = cache(plans);
            var queue = List.copyOf(PredictionChecks.targets(plans, players));
            var key = PredictionChecks.localKey(queue, pos);
            // Admission visits keys in order. A later entry proves the reserved key was checked.
            var later = queue.get(queue.indexOf(key) + 1);
            var blank = new ProtoChunk(pos, UpgradeData.EMPTY, level,
                level.registryAccess().registryOrThrow(Registries.BIOME), null);
            var outcome = new CompletableFuture<ChunkAccess>();
            var entered = new CompletableFuture<Void>();
            var waiter = plans.generateStarts(blank, Runnable::run, starts -> { entered.complete(null); return outcome; });
            try {
                entered.get(60, TimeUnit.SECONDS);
                if (mode == Mode.WAITER_RETRY && !waiter.cancel(false)) throw new AssertionError("waiter");
                plans.predict(players);
                await(() -> cache.contains(later), mode + " prediction stalled");
                if (outcome.isDone() || !cache.reserved(key) || cache.claim(key) != null)
                    throw new AssertionError(mode + " unprotected fallback");
                if (mode == Mode.RESERVED) {
                    outcome.complete(blank);
                    if (waiter.join() != blank || !cache.reserved(key)) throw new AssertionError("lost completed fallback");
                    plans.invalidatePredictions();
                    if (cache.reserved(key)) throw new AssertionError("reload leak");
                    continue;
                }
                if (mode == Mode.FAIL_RETRY) outcome.completeExceptionally(new IllegalStateException("test"));
                else outcome.cancel(false);
                if (!waiter.isCompletedExceptionally() || cache.contains(key)) throw new AssertionError(mode + " owner leak");
                plans.predict(Set.of());
                plans.predict(Set.of(pos));
                await(() -> plans.isReady(id, pos), mode + " retry timeout");
                if (PredictionChecks.starts(plans, blank).stream().noneMatch(s -> s.isValid() && s.getStructure() == local))
                    throw new AssertionError(mode + " retry missed local start");
            } finally { outcome.cancel(false); }
        }
    }

    static void await(BooleanSupplier done, String message) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!done.getAsBoolean()) {
            if (System.nanoTime() >= deadline) throw new AssertionError(message);
            try { Thread.sleep(5); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
        }
    }

    static boolean blocks(WorldPlans plans, Object key) {
        return cache(plans).reserved(key);
    }

    @SuppressWarnings("unchecked")
    static PlanCache<Object, ?> cache(WorldPlans plans) {
        try {
            var field = WorldPlans.class.getDeclaredField("cache");
            field.setAccessible(true);
            return (PlanCache<Object, ?>) field.get(plans);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    static void check() {
        var dispatcher = kotlinx.coroutines.Dispatchers.getDefault();
        try (var cache = new PlanCache<Integer, Integer>(dispatcher, dispatcher, 2)) {
            var stale = cache.beginStarts();
            stale.take(0);
            cache.invalidateStarts();
            var a = cache.beginStarts();
            var b = cache.beginStarts();
            a.take(0);
            b.take(0);
            stale.finish(true);
            a.finish(false);
            if (!cache.contains(0) || cache.contains(1)) throw new AssertionError("overlap or isolation");
            b.finish(false);
            if (cache.contains(0)) throw new AssertionError("stale completion");
            for (int i = 0; i < 3; i++) {
                var ticket = cache.beginStarts();
                ticket.take(i);
                ticket.finish(true);
            }
            if (cache.contains(0) || !cache.contains(1) || !cache.contains(2) || cache.claim(1) != null)
                throw new AssertionError("capacity or fake hit");
        }
    }
}