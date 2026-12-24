package test;

import settingdust.async_structure_placer.*;

/** Observe the actual production cache without adding any admission hooks. */
final class FallbackOwners {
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