package test;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.*;

/** Observed completion order, not a trace of the C2ME scheduler. */
public final class RouteStages {
    private record Key(long pos, ChunkStatus status) {}
    private record Span(ChunkStep step, long start, long end) {}
    private final Map<Key, Span> steps = new ConcurrentHashMap<>();
    private record Request(long time, ChunkStatus status) {}
    private final Map<Long, Request> requests = new ConcurrentHashMap<>();
    private final Map<Long, Long> levels = new ConcurrentHashMap<>();
    private final Map<Long, RouteQueue> tasks = new ConcurrentHashMap<>();

    public void task(long pos) {
        var task = RouteQueue.CURRENT.get();
        if (task != null) tasks.putIfAbsent(pos, task);
    }

    public void level(long pos) {
        levels.putIfAbsent(pos, System.nanoTime());
    }

    public void request(ChunkPos pos, ChunkStatus status) {
        requests.putIfAbsent(pos.toLong(), new Request(System.nanoTime(), status));
    }

    public void record(ChunkStep step, ChunkPos pos, long start, long end) {
        steps.putIfAbsent(new Key(pos.toLong(), step.targetStatus()), new Span(step, start, end));
    }

    private String describe(Key key, long zero) {
        var span = steps.get(key);
        var p = new ChunkPos(key.pos);
        return String.format(Locale.ROOT, "%d,%d/%s/%.3f/%.3f", p.x, p.z, key.status,
                (span.start - zero) / 1e6, (span.end - zero) / 1e6);
    }

    void window(long begin, long joined, ChunkPos start) {
        var span = steps.get(new Key(start.toLong(), ChunkStatus.FEATURES));
        var deps = span.step.accumulatedDependencies();
        int radius = 0;
        for (int d = 1; d <= deps.getRadius(); d++) {
            if (deps.get(d).isOrAfter(ChunkStatus.STRUCTURE_STARTS)) radius = d;
        }
        System.out.printf(Locale.ROOT, "ASP_WINDOW radius=%d joined=%.3f%n", radius, (joined - begin) / 1e6);
        for (var key : steps.keySet()) {
            if (key.status == ChunkStatus.STRUCTURE_STARTS && start.getChessboardDistance(new ChunkPos(key.pos)) > radius)
                System.out.println("ASP_OUTER " + describe(key, begin));
        }
    }

    void report(long pos, long zero) {
        var request = requests.get(pos);
        long level = levels.getOrDefault(pos, 0L);
        System.out.printf(Locale.ROOT, "ASP_REQUEST x=%d levelMs=%.3f status=%s at=%.3f%n", new ChunkPos(pos).x,
                level == 0 ? -1 : (level - zero) / 1e6,
                request == null ? "unknown" : request.status, request == null ? -1 : (request.time - zero) / 1e6);
        var chain = new StringJoiner(";");
        var center = new StringJoiner(";");
        for (var s = ChunkStatus.FEATURES; s != ChunkStatus.EMPTY; s = s.getParent()) {
            var k = new Key(pos, s);
            if (steps.containsKey(k)) center.add(describe(k, zero));
        }
        var key = new Key(pos, ChunkStatus.FEATURES);
        int missing = 0, overlap = 0;
        if (!steps.containsKey(key)) throw new AssertionError("no FEATURES span");
        while (key != null && key.status != ChunkStatus.EMPTY) {
            var span = steps.get(key);
            chain.add(describe(key, zero));
            var deps = span.step.directDependencies();
            int radius = Math.max(0, deps.getRadius());
            var p = new ChunkPos(key.pos);
            Key latest = null;
            for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                int d = Math.max(Math.abs(dx), Math.abs(dz));
                var required = d == 0 ? key.status.getParent() : deps.get(d);
                if (required == ChunkStatus.EMPTY) continue;
                var candidate = new Key(ChunkPos.asLong(p.x + dx, p.z + dz), required);
                var other = steps.get(candidate);
                if (other == null) { missing++; continue; }
                if (other.end > span.start) { overlap++; continue; }
                if (latest == null || other.end > steps.get(latest).end) latest = candidate;
            }
            if (key.status == ChunkStatus.FEATURES && levels.containsKey(pos)) {
                if (latest == null || !tasks.containsKey(pos)) throw new AssertionError("missing C2ME task " + p);
                tasks.get(pos).report(pos, zero, steps.get(latest).end, span.start);
            }
            key = latest;
        }
        System.out.printf("ASP_CHAIN x=%d missing=%d overlap=%d chain=%s center=%s%n",
                new ChunkPos(pos).x, missing, overlap, chain, center);
    }
}