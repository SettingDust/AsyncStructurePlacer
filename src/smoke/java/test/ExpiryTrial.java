package test;

import kotlinx.coroutines.Deferred;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import settingdust.async_structure_placer.WorldPlans;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

public final class ExpiryTrial {
    private static final String ORDER = System.getProperty("asp.expiryTrial");
    public static final boolean ENABLED = ORDER != null;
    private static final ChunkPos A = new ChunkPos(10896, 2), B = new ChunkPos(10888, 50), C = new ChunkPos(10236, 25);
    private static final ThreadLocal<Attempt> current = new ThreadLocal<>();
    private static volatile ExpiryTrial trial;
    private final Map<ChunkPos, List<Attempt>> attempts = new ConcurrentHashMap<>();
    private final boolean cancel;
    private final String scenario;
    private final CompletableFuture<Long> arrival = new CompletableFuture<>();

    private ExpiryTrial(String scenario, boolean cancel) {
        this.scenario = scenario;
        this.cancel = cancel;
    }

    private static final class Attempt {
        final CompletableFuture<Void> started = new CompletableFuture<>();
        final CompletableFuture<Long> done = new CompletableFuture<>();
        int parents, pieces;
        boolean aborted;
        long cpu;
    }

    public static boolean active() { return trial != null; }
    public static boolean control() { return active() && !trial.cancel; }

    public static Set<?> select(Set<?> keys) {
        var result = new LinkedHashSet<>();
        for (var key : keys) {
            if (!Route.read(key, "getId").toString().equals("minecraft:villages")) continue;
            var pos = (ChunkPos) Route.read(key, "getPos");
            if (pos.equals(A) || pos.equals(B) || pos.equals(C)) result.add(key);
        }
        return result;
    }

    private Attempt attempt(ChunkPos pos, int index) {
        var list = attempts.computeIfAbsent(pos, ignored -> new ArrayList<>());
        synchronized (list) {
            if (index < 0) index = list.isEmpty() || list.getLast().done.isDone() ? list.size() : list.size() - 1;
            while (list.size() <= index) list.add(new Attempt());
            return list.get(index);
        }
    }

    public static void record(Object key, Deferred<?> task) {
        var pos = (ChunkPos) Route.read(key, "getPos");
        System.out.println("ASP_EXPIRY_SUBMIT " + pos);
        var attempt = trial.attempt(pos, -1);
        task.invokeOnCompletion(error -> {
            attempt.aborted = error instanceof CancellationException;
            if (error != null && !attempt.aborted) attempt.done.completeExceptionally(error);
            else attempt.done.complete(System.nanoTime());
            return kotlin.Unit.INSTANCE;
        });
    }

    public static StructureStart generate(ChunkPos pos, Supplier<StructureStart> work) {
        var run = trial;
        if (!Set.of(A, B, C).contains(pos)) return work.get();
        if (pos.equals(C)) run.arrival.complete(System.nanoTime());
        var task = run.attempt(pos, -1);
        current.set(task);
        var bean = java.lang.management.ManagementFactory.getThreadMXBean();
        long cpu = bean.getCurrentThreadCpuTime();
        try {
            var start = work.get();
            if (start.isValid()) task.pieces = start.getPieces().size();
            return start;
        } finally {
            task.cpu += bean.getCurrentThreadCpuTime() - cpu;
            current.remove();
        }
    }

    public static void expanded() {
        var task = current.get();
        if (task != null && ++task.parents == 1) task.started.complete(null);
    }

    static void run(ServerLevel level) throws Exception {
        if (level.getSeed() != 0 || !(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator))
            throw new AssertionError("terrain");
        boolean first = ORDER.equals("reverse");
        for (var scenario : List.of("flight", "teleport", "return", "leave")) {
            for (boolean cancel : new boolean[]{first, !first}) {
                System.out.println("ASP_EXPIRY_START " + scenario + " cancel=" + cancel);
                trial = new ExpiryTrial(scenario, cancel);
                try { trial.measure(level); } finally { trial = null; }
            }
            first = !first;
        }
        System.out.println("ASP_EXPIRY_OK");
    }

    private void measure(ServerLevel level) throws Exception {
        var a = attempt(A, 0);
        var b = attempt(B, 0);
        var home = Set.of(new ChunkPos(A.x, 26));
        try (var plans = new WorldPlans(level)) {
            plans.predict(home);
            CompletableFuture.allOf(a.started, b.started).get(60, TimeUnit.SECONDS);
            if (scenario.equals("flight")) {
                for (int dx : new int[]{18, 36, 54, 72, 90}) {
                    Thread.sleep(1000);
                    plans.predict(Set.of(new ChunkPos(A.x + dx, 26)));
                }
            }
            Thread.sleep(1000);
            if (a.done.isDone() || b.done.isDone()) throw new AssertionError("tasks already ended");
            long event = System.nanoTime();
            plans.predict(switch (scenario) {
                case "flight" -> Set.of(new ChunkPos(A.x + 108, 26));
                case "leave" -> Set.of();
                default -> Set.of(C);
            });
            long back = 0;
            if (scenario.equals("return")) {
                Thread.sleep(1000);
                back = System.nanoTime();
                plans.predict(home);
            }
            long endA = a.done.get(240, TimeUnit.SECONDS), endB = b.done.get(240, TimeUnit.SECONDS);
            if (a.aborted != cancel || b.aborted != cancel || endA < event || endB < event)
                throw new AssertionError("expiration " + a.aborted + "/" + b.aborted);
            double newMs = scenario.equals("teleport") ? (arrival.get(60, TimeUnit.SECONDS) - event) / 1e6 : -1;
            var lastA = a;
            var lastB = b;
            if (scenario.equals("return") && cancel) {
                lastA = attempt(A, 1);
                lastB = attempt(B, 1);
            }
            long complete = Math.max(lastA.done.get(240, TimeUnit.SECONDS), lastB.done.get(240, TimeUnit.SECONDS));
            if ((!cancel || back != 0) && (lastA.pieces != 10786 || lastB.pieces != 8822))
                throw new AssertionError("pieces " + lastA.pieces + "/" + lastB.pieces);
            System.out.printf(Locale.ROOT, "ASP_EXPIRY scenario=%s cancel=%b stopMs=%.3f/%.3f cpuMs=%.2f parents=%d/%d newMs=%.3f backMs=%.3f pieces=%d/%d%n",
                    scenario, cancel, (endA-event)/1e6, (endB-event)/1e6,
                    (a.cpu+b.cpu+(lastA == a ? 0 : lastA.cpu+lastB.cpu))/1e6, a.parents, b.parents, newMs,
                    back == 0 ? -1 : (complete-back)/1e6, lastA.pieces, lastB.pieces);
        } finally {
            var other = attempts.get(C);
            if (other != null) other.getFirst().done.get(60, TimeUnit.SECONDS);
        }
    }
}
