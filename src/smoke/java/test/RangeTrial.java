package test;

import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.concurrent.*;
import kotlin.Unit;
import kotlinx.coroutines.Deferred;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import settingdust.async_structure_placer.*;

/** Drain each snapshot to measure reuse when workers have enough time between positions. */
public final class RangeTrial {
    public static final boolean ENABLED = Boolean.getBoolean("asp.rangeTrial");
    private static volatile RangeTrial active;
    private volatile Object requested;
    private volatile Deferred<?> observed;
    private volatile boolean checked;

    public static void demand(Object key, Deferred<?> task) {
        var run = active;
        if (run != null && key.equals(run.requested)) {
            run.observed = task;
            run.checked = true;
        }
    }
    private record Mode(int lead, int cap) {}
    static final List<Mode> MODES = List.of(new Mode(64, 64), new Mode(128, 128),
            new Mode(128, 256), new Mode(128, Integer.MAX_VALUE));
    private record Target(Object key, ChunkPos pos, int score) {}
    private final Set<Object> computed = new HashSet<>();
    private final List<Deferred<?>> batch = new ArrayList<>();
    private final Set<ChunkPos> visited = new HashSet<>();
    private final List<Long> waits = new ArrayList<>();
    private final com.sun.management.OperatingSystemMXBean os =
            (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private int predictions, valid, repeated, hits, evicted, resident, cachedPieces;
    private long peakUsed, cpu, elapsed;

    // Called under the cache lock. Predictions submits only absent keys.
    public static void submitted(Object key, boolean demand, Deferred<?> task) {
        var run = active;
        if (demand) { demand(key, task); return; }
        if (run == null || !key.getClass().getName().endsWith("WorldPlans$Key")) return;
        run.batch.add(task);
        if (!run.computed.add(key)) run.repeated++;
    }

    private static Object field(Object instance, String name) throws ReflectiveOperationException {
        var f = instance.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(instance);
    }

    // Signal after the last submission, including the all-cached case.
    private static final class Snapshot extends AbstractSet<Object> {
        final List<Object> keys;
        final CountDownLatch drained = new CountDownLatch(1);
        Snapshot(List<Object> keys) { this.keys = keys; }
        public int size() { return keys.size(); }
        public Iterator<Object> iterator() {
            var it = keys.iterator();
            return new Iterator<>() {
                public boolean hasNext() {
                    boolean more = it.hasNext();
                    if (!more) drained.countDown();
                    return more;
                }
                public Object next() { return it.next(); }
            };
        }
    }

    static void run(ServerLevel level, int round) throws Exception {
        var run = new RangeTrial();
        active = run;
        int index = Boolean.getBoolean("asp.rangeReverse") ? MODES.size() - round : round - 1;
        try { run.measure(level, MODES.get(index)); } finally { active = null; }
    }

    @SuppressWarnings("unchecked")
    private void measure(ServerLevel level, Mode mode) throws Exception {
        var plans = ((PlanOwner)level).aspPlans();
        var origins = new CandidateOrigins(level.getChunkSource().getGeneratorState());
        var groups = (Map<?, ?>) Route.read(plans, "getPredictedGroups");
        var cache = (PlanCache<Object, PlanResult>) field(plans, "cache");
        var queue = (Predictions<Object>) field(plans, "predictions");
        var ready = (Map<Object, Deferred<PlanResult>>) field(cache, "ready");
        var keyCtor = Class.forName(WorldPlans.class.getName() + "$Key").getDeclaredConstructors()[0];
        keyCtor.setAccessible(true);
        var production = WorldPlans.class.getDeclaredMethod("targets", Set.class);
        production.setAccessible(true);
        if (level.getSeed() != 0 || groups.isEmpty()) throw new AssertionError("unexpected fixture");
        for (int dx = 0; dx <= 96; dx += 16) {
            var player = new ChunkPos(10828 + dx, 2);
            var ranked = new ArrayList<Target>();
            for (var group : groups.values()) {
                var placement = (RandomSpreadStructurePlacement) Route.read(group, "getPlacement");
                int radius = (int) Route.read(group, "getRadius");
                origins.forEach(placement, player, radius + 128, 0, (pos, distance) -> {
                    try { ranked.add(new Target(keyCtor.newInstance(group, pos), pos, distance - radius)); }
                    catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                    return Unit.INSTANCE;
                });
            }
            ranked.sort(Comparator.comparingInt(Target::score));
            var keys = ranked.stream().filter(t -> t.score <= mode.lead).limit(mode.cap).map(Target::key).toList();
            if (mode.lead == 64 && !keys.equals(new ArrayList<>((Set<?>) production.invoke(plans, Set.of(player)))))
                throw new AssertionError("production order");
            var snapshot = new Snapshot(keys);
            long start = System.nanoTime(), before = os.getProcessCpuTime();
            queue.update(() -> snapshot);
            if (!snapshot.drained.await(5, TimeUnit.MINUTES)) throw new AssertionError("submission timeout");
            var done = new CountDownLatch(batch.size());
            for (var task : batch) task.invokeOnCompletion(error -> { done.countDown(); return Unit.INSTANCE; });
            if (!done.await(2, TimeUnit.MINUTES)) throw new AssertionError("completion timeout");
            cpu += os.getProcessCpuTime() - before;
            elapsed += System.nanoTime() - start;
            predictions += batch.size();
            for (var task : batch) if (((PlanResult)task.getCompleted()).getStart().isValid()) valid++;
            batch.clear();
            synchronized (cache) {
                resident = ready.size();
                cachedPieces = ready.values().stream().mapToInt(t -> {
                    var layout = t.getCompleted().getStart();
                    return layout.isValid() ? layout.getPieces().size() : 0;
                }).sum();
            }
            if (resident > 256 || predictions == 0) throw new AssertionError("cache accounting");
            peakUsed = Math.max(peakUsed, ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
            System.out.printf("ASP_DRAIN lead=%d cap=%d dx=%d targets=%d plans=%d valid=%d repeat=%d ready=%d pieces=%d cpuMs=%d wallMs=%d heapMiB=%d%n",
                    mode.lead, mode.cap, dx, keys.size(), predictions, valid, repeated, resident, cachedPieces,
                    cpu / 1000000, elapsed / 1000000, peakUsed >> 20);
            // Fixed demand samples, including distances outside the baseline prediction window.
            for (int min : new int[]{0, 48, 64, 96}) {
                int count = 0;
                for (var t : ranked) {
                    if (player.getChessboardDistance(t.pos) < min || !visited.add(t.pos)) continue;
                    if (level.hasChunk(t.pos.x, t.pos.z)) throw new AssertionError("already loaded " + t.pos);
                    // Iteration avoids promoting the probed key in the access-ordered cache.
                    Deferred<PlanResult> expected = null;
                    synchronized (cache) {
                        for (var entry : ready.entrySet()) if (entry.getKey().equals(t.key)) expected = entry.getValue();
                    }
                    boolean hit = expected != null;
                    checked = false;
                    observed = null;
                    requested = t.key;
                    if (hit) hits++; else if (computed.contains(t.key)) evicted++;
                    long begin = System.nanoTime();
                    var chunk = level.getChunk(t.pos.x, t.pos.z, ChunkStatus.STRUCTURE_STARTS);
                    long ns = System.nanoTime() - begin;
                    requested = null;
                    if (!checked || hit && expected != observed) throw new AssertionError("unverified claim " + t);
                    if (hit) {
                        var layout = expected.getCompleted().getStart();
                        if (layout.isValid() && chunk.getStartForStructure(layout.getStructure()) != layout)
                            throw new AssertionError("layout not published " + t);
                    }
                    var digest = com.google.common.hash.Hashing.murmur3_128().newHasher();
                    var context = net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext.fromLevel(level);
                    chunk.getAllStarts().values().stream().filter(s -> s.isValid())
                            .map(s -> s.createTag(context, t.pos).toString()).sorted().forEach(digest::putUnencodedChars);
                    waits.add(ns);
                    System.out.printf("ASP_RANGE_START dx=%d band=%d key=%s pos=%d,%d ready=%s us=%d digest=%s%n",
                            dx, min, Route.read(t.key, "getId"), t.pos.x, t.pos.z, hit, ns / 1000, digest.hash());
                    if (++count == 3) break;
                }
                if (count != 3) throw new AssertionError("short probe band");
            }
        }
        Collections.sort(waits);
        System.out.printf("ASP_RANGE_RUN lead=%d cap=%d plans=%d valid=%d repeat=%d unique=%d hits=%d evicted=%d requests=%d medianUs=%d p95Us=%d cpuMs=%d wallMs=%d heapMiB=%d%n",
                mode.lead, mode.cap, predictions, valid, repeated, computed.size(), hits, evicted, waits.size(),
                (waits.get(waits.size()/2-1) + waits.get(waits.size()/2))/2000, waits.get((int)Math.ceil(.95*waits.size())-1)/1000,
                cpu/1000000, elapsed/1000000, peakUsed >> 20);
    }
}