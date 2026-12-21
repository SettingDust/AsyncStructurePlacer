package test;

import java.util.*;
import net.minecraft.world.level.ChunkPos;

/** One C2ME ScheduledTask, identified by object rather than chunk or worker. */
public final class RouteQueue {
    public interface Tracked { RouteQueue aspSmokeQueue(); }
    public static void submit(Object task, int priority) {
        if (task instanceof Tracked t && t.aspSmokeQueue() != null) t.aspSmokeQueue().enqueue(priority);
    }
    public static void attempt(Object task) {
        if (task instanceof Tracked t && t.aspSmokeQueue() != null) t.aspSmokeQueue().lock();
    }
    public static final ThreadLocal<RouteQueue> CURRENT = new ThreadLocal<>();
    private final long created = System.nanoTime();
    private long first, queued, attempt, wait, retry, run;
    private int attempts, priority;
    private boolean invalid;
    // Listener lists are mutable and compare by contents. Each tryLock pass creates a new list.
    private record Identity(Object list) {
        @Override public int hashCode() { return System.identityHashCode(list); }
        @Override public boolean equals(Object other) { return other instanceof Identity i && i.list == list; }
    }
    private static final Map<Identity, Hold> OWNERS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final class Hold {
        volatile long grant, release, stepStart, stepEnd, aspStart, aspEnd;
        long placing, placement;
        int calls;
        final List<PlacementTimes> placements = new ArrayList<>();
        volatile String stage = "unknown";
        volatile long center;
    }
    private record Conflict(Object token, Hold owner, long added) {}
    private final List<Conflict> conflicts = new ArrayList<>();
    private volatile Hold hold;

    public static void register(Object task, Object list) {
        if (task instanceof Tracked t && t.aspSmokeQueue() != null) {
            var h = new Hold();
            t.aspSmokeQueue().hold = h;
            OWNERS.put(new Identity(list), h);
        }
    }
    public static void conflict(Object task, Object token, Object list) {
        if (task instanceof Tracked t && t.aspSmokeQueue() != null)
            t.aspSmokeQueue().conflicts.add(new Conflict(token, OWNERS.get(new Identity(list)), System.nanoTime()));
    }
    public static void grant(boolean success, Object task) {
        if (success && task instanceof Tracked t && t.aspSmokeQueue() != null) {
            var h = t.aspSmokeQueue().hold;
            if (h != null) h.grant = System.nanoTime();
        }
    }
    public static void released(Object list) {
        var h = OWNERS.get(new Identity(list));
        if (h != null) h.release = System.nanoTime();
    }
    public static void forget(Object list) { OWNERS.remove(new Identity(list)); }

    public void step(ChunkPos pos, Object status) {
        hold.center = pos.toLong();
        hold.stage = status.toString();
        hold.stepStart = System.nanoTime();
    }
    public void stepDone() { hold.stepEnd = System.nanoTime(); }
    public void placing(net.minecraft.world.level.WorldGenLevel level,
                        net.minecraft.world.level.levelgen.structure.StructureStart start) {
        hold.placements.add(new PlacementTimes(level, start));
        hold.placing = System.nanoTime();
    }
    public void placed() {
        hold.placement += System.nanoTime() - hold.placing;
        PlacementTimes.finish();
        hold.calls++;
    }
    public void plans(java.util.concurrent.CompletableFuture<?> future) {
        var h = hold;
        if (h == null) return;
        h.aspStart = System.nanoTime();
        future.whenComplete((result, error) -> h.aspEnd = System.nanoTime());
    }

    private static String coords(long pos) {
        var p = new ChunkPos(pos);
        return p.x + "," + p.z;
    }
    private static double at(long t, long zero) { return t == 0 ? -1 : (t-zero)/1e6; }
    private void owners(long pos, long zero) {
        if (conflicts.size() != attempts - 1) throw new AssertionError("missing lock events");
        for (var c : conflicts) {
            var h = c.owner;
            if (h == null || h.release == 0) throw new AssertionError("unresolved owner");
            try {
                long token = (long)c.token.getClass().getMethod("pos").invoke(c.token);
                System.out.printf(Locale.ROOT,
                        "ASP_HOLDER waiter=%s token=%s owner=%s stage=%s added=%.3f grant=%.3f release=%.3f step=%.3f end=%.3f asp=%.3f done=%.3f calls=%d place=%.3f%n",
                        coords(pos), coords(token), coords(h.center), h.stage, at(c.added,zero), at(h.grant,zero),
                        at(h.release,zero), at(h.stepStart,zero), at(h.stepEnd,zero), at(h.aspStart,zero), at(h.aspEnd,zero),
                        h.calls, h.placement / 1e6);
                for (int i = 0; i < h.placements.size(); i++)
                    h.placements.get(i).report(coords(h.center), h.grant, zero, pos, i);
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        }
    }

    public synchronized void enqueue(int p) {
        long now = System.nanoTime();
        if (first == 0) { first = now; priority = p; }
        else if (attempt > queued) retry += now - attempt;
        else invalid = true;
        queued = now;
    }

    public synchronized void lock() {
        long now = System.nanoTime();
        if (queued == 0 || queued <= attempt) invalid = true;
        wait += now - queued;
        attempt = now;
        attempts++;
    }

    public void enter() { run = System.nanoTime(); }

    public synchronized void report(long pos, long zero, long dep, long start) {
        if (invalid || attempts == 0 || run < attempt || start < run) throw new AssertionError("scheduler order");
        owners(pos, zero);
        System.out.printf(Locale.ROOT,
                "ASP_QUEUE x=%d dep=%.3f created=%.3f first=%.3f priority=%d tries=%d queued=%.3f retry=%.3f lastTryToRun=%.3f runToStep=%.3f step=%.3f%n",
                new ChunkPos(pos).x, (dep-zero)/1e6, (created-zero)/1e6, (first-zero)/1e6, priority, attempts,
                wait/1e6, retry/1e6, (run-attempt)/1e6, (start-run)/1e6, (start-zero)/1e6);
    }
}
