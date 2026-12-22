package test;

import com.mojang.authlib.GameProfile;
import kotlinx.coroutines.Deferred;
import net.minecraft.network.*;
import net.minecraft.network.protocol.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.server.network.*;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.*;
import settingdust.async_structure_placer.PlanOwner;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import java.util.concurrent.locks.LockSupport;

/** The player is the only source of route chunk demand. */
public final class Route {
    public static final boolean ENABLED = System.getProperty("asp.route") != null;
    public static final boolean OFF = "off".equals(System.getProperty("asp.route")) || Boolean.getBoolean("asp.routeOff");
    private static final String MODE = System.getProperty("asp.route", "");
    private static final boolean LONG = "long".equals(MODE);
    private static final boolean ON_JOIN = Boolean.getBoolean("asp.predictOnJoin");
    public static final boolean NOISE = Boolean.getBoolean("asp.noiseRoute");
    public static final boolean RANGE = Boolean.getBoolean("asp.routeRange");
    private int lead = 64;
    public static int range(int original) {
        var route = current;
        return route == null ? original : route.lead;
    }
    private final Map<Structure, String> members = new IdentityHashMap<>();
    private record Origin(String group, long pos) {}
    private final Map<Origin, Sample> vanilla = new ConcurrentHashMap<>();
    private volatile int maxRank;
    public static void ranked(int size) {
        var route = current;
        if (route != null && RANGE) route.maxRank = Math.max(route.maxRank, size);
    }
    private static final int HOLD = Integer.getInteger("asp.holdTicks", 0);
    private final RouteStages stages = Boolean.getBoolean("asp.routeStages") ? new RouteStages() : null;

    public static RouteStages stages(ChunkPos pos) {
        var r = current;
        return r != null && pos.x >= START - 12 && pos.x <= START + 20 && Math.abs(pos.z - Z) <= 16 ? r.stages : null;
    }

    private long joined, submittedJoin;
    private static final boolean TURN = "turn".equals(MODE);
    private static final boolean RETURN = "return".equals(MODE);
    private static final int START = Integer.getInteger("asp.routeStart", 4096);
    private static final int Z = Integer.getInteger("asp.routeStartZ", 2);
    private static final int LENGTH = LONG ? 480 : 96;
    private static final int PAUSE = RETURN ? Integer.getInteger("asp.pauseTicks", 0) : 0;
    private static final int TRAVEL_TICKS = RANGE ? Integer.getInteger("asp.routeTicks", 1280)
            : LONG ? 1600 : NOISE ? 1280 : 640;
    private static volatile Route current;
    private final AdmissionTrace admission = NOISE && !OFF ? new AdmissionTrace() : null;
    static AdmissionTrace admission() {
        var route = current;
        return route == null ? null : route.admission;
    }
    private final Map<Deferred<?>, Sample> tasks = new IdentityHashMap<>();
    private final Set<Long> expected = new LinkedHashSet<>();
    private final Map<Long, Sample> misses = new ConcurrentHashMap<>();
    private final Map<Long, Long> features = new ConcurrentHashMap<>();
    private final Structure local;
    private final long begin = System.nanoTime();
    private record Visit(long pos, long time) {}
    private final List<Visit> visits = new ArrayList<>(), snapshots = new CopyOnWriteArrayList<>();
    private final Map<StructureStart, Set<Long>> placements = new ConcurrentHashMap<>();
    private long endpoint, pivot, arrival;
    private final ThreadLocal<?> job;
    private final Map<Object, Cost> costs = new ConcurrentHashMap<>();
    private static final ThreadLocal<Cost> activeCost = new ThreadLocal<>();
    private static final class Cost { long start, cpu; int parents; }
    private double ms(long t) { return t == 0 ? -1 : (t - begin) / 1e6; }

    public static void snapshot(Set<ChunkPos> players) {
        var r = current;
        if (r != null) for (var p : players) r.snapshots.add(new Visit(p.toLong(), System.nanoTime()));
    }

    public static void placed(StructureStart start, ChunkPos pos) {
        var r = current;
        if (r != null) r.placements.computeIfAbsent(start, k -> ConcurrentHashMap.newKeySet()).add(pos.toLong());
    }

    public static void parent() {
        if (current == null) return;
        var cost = activeCost.get();
        if (cost != null) cost.parents++;
    }

    private static StructureStart timed(Cost cost, Supplier<StructureStart> original) {
        var bean = java.lang.management.ManagementFactory.getThreadMXBean();
        long allocated = RouteCost.allocated();
        long cpu = bean.getCurrentThreadCpuTime();
        if (cost.start == 0) cost.start = System.nanoTime();
        activeCost.set(cost);
        try { return original.get(); }
        finally {
            activeCost.remove();
            long elapsed = bean.getCurrentThreadCpuTime() - cpu;
            cost.cpu += elapsed;
            RouteCost.layout(allocated, elapsed);
        }
    }

    private static final class Sample {
        final ChunkPos pos;
        final String group;
        final boolean predicted;
        final long submitted = System.nanoTime();
        volatile long demand, done;
        volatile StructureStart layout;
        volatile boolean cancelled;
        Cost cost = new Cost();
        int radius;
        volatile int pieces = -1;
        String hit = "unused";
        boolean resident;
        Sample(ChunkPos pos, String group, boolean predicted) {
            this.pos = pos; this.group = group; this.predicted = predicted;
        }
        void finish(StructureStart start) {
            done = System.nanoTime();
            pieces = start.isValid() ? start.getPieces().size() : 0;
            layout = start;
        }
    }

    private Route(ServerLevel level) throws ReflectiveOperationException {
        var field = Class.forName("settingdust.async_structure_placer.PlanningCancellation").getDeclaredField("current");
        field.setAccessible(true);
        job = (ThreadLocal<?>) field.get(null);
        local = level.getChunkSource().getGeneratorState().possibleStructureSets().stream()
                .filter(h -> h.unwrapKey().orElseThrow().location().getPath().equals("strongholds"))
                .findFirst().orElseThrow().value().structures().getFirst().structure().value();
        if (RANGE) {
            var groups = (Map<?, ?>) read(((PlanOwner) level).aspPlans(), "getPredictedGroups");
            groups.forEach((id, group) -> {
                var set = (StructureSet) read(group, "getSet");
                for (var entry : set.structures()) {
                    if (members.put(entry.structure().value(), id.toString()) != null)
                        throw new AssertionError("ambiguous set " + id);
                }
            });
        }
    }

    public static boolean active() { return current != null; }
    public static void feature(ChunkPos pos) {
        var r = current;
        if (r != null) r.features.putIfAbsent(pos.toLong(), System.nanoTime());
    }

    static Object read(Object key, String getter) {
        try {
            var method = key.getClass().getDeclaredMethod(getter);
            method.setAccessible(true);
            return method.invoke(key);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    // Called under the PlanCache monitor. Count the first consumer of each shared task.
    public static void record(Object key, boolean demand, Deferred<?> plan) {
        var r = current;
        if (r == null) return;
        long now = System.nanoTime();
        if (plan == null) {
            if (read(key, "getId").toString().equals("minecraft:strongholds")) {
                var pos = (ChunkPos) read(key, "getPos");
                r.misses.computeIfAbsent(pos.toLong(), ignored -> {
                    var miss = new Sample(pos, "local", false);
                    miss.radius = (int) read(read(key, "getGroup"), "getRadius");
                    return miss;
                });
            }
            return;
        }
        synchronized (r.tasks) {
            var s = r.tasks.computeIfAbsent(plan, p -> {
                var pos = (ChunkPos) read(key, "getPos");
                String id = read(key, "getId").toString();
                String group = RANGE ? id : switch (id) {
                    case "minecraft:strongholds" -> "local";
                    case "minecraft:villages" -> "extended";
                    default -> id;
                };
                var sample = new Sample(pos, group, !demand);
                if (!demand) AdmissionTrace.event("submit", key);
                sample.radius = (int) read(read(key, "getGroup"), "getRadius");
                sample.cost = r.costs.computeIfAbsent(p, ignored -> new Cost());
                p.invokeOnCompletion(error -> {
                    if (error == null) sample.finish(((settingdust.async_structure_placer.PlanResult) p.getCompleted()).getStart());
                    else if (error instanceof CancellationException) {
                        sample.cancelled = true;
                        sample.done = System.nanoTime();
                    }
                    return kotlin.Unit.INSTANCE;
                });
                return sample;
            });
            if (demand && s.demand == 0) {
                s.hit = !s.predicted ? "miss" : plan.isCompleted() ? "ready" : "running";
                s.demand = now;
            }
        }
    }

    public static StructureStart generate(Structure structure, ChunkPos pos, Supplier<StructureStart> original) {
        var r = current;
        if (r == null) return original.get();
        Object job = r.job.get();
        if (job != null) return timed(r.costs.computeIfAbsent(job, ignored -> new Cost()), original);
        if (RANGE) {
            var group = r.members.get(structure);
            if (group == null) return original.get();
            // One vanilla weighted selection can call generate for several members.
            var sample = r.vanilla.computeIfAbsent(new Origin(group, pos.toLong()), ignored -> {
                var miss = new Sample(pos, group, false);
                miss.hit = "miss";
                miss.demand = miss.submitted;
                return miss;
            });
            var result = timed(sample.cost, original);
            sample.finish(result);
            return result;
        }
        if (r.local != structure) return original.get();
        var s = r.misses.get(pos.toLong());
        if (s == null || StackWalker.getInstance().walk(frames -> frames.noneMatch(f ->
                f.getClassName().equals("net.minecraft.world.level.chunk.ChunkGenerator")))) return original.get();
        s.hit = "miss";
        s.demand = s.submitted;
        var start = timed(s.cost, original);
        s.finish(start);
        return start;
    }

    public static void run(ServerLevel level, int round, int worlds) throws Exception {
        if (NOISE && (!(level.getChunkSource().getGenerator() instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator)
                || level.getSeed() != 0)) throw new AssertionError("expected normal noise terrain with seed 0");
        var server = level.getServer();
        var source = level.getChunkSource();
        var tick = MinecraftServer.class.getDeclaredField("tickCount");
        tick.setAccessible(true);
        var profile = new GameProfile(new UUID(0, 12345), "Route");
        var player = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
        var connection = new Connection(PacketFlow.SERVERBOUND) {
            @Override public void send(Packet<?> packet, PacketSendListener listener, boolean flush) {}
        };
        new ServerGamePacketListenerImpl(server, connection, player, CommonListenerCookie.createInitial(profile, false));
        source.setViewDistance(6);
        source.setSimulationDistance(3);
        player.moveTo(START * 16 + 8, 90, Z * 16 + 8, 0, 0);
        var route = new Route(level);
        if (RANGE) {
            int fixed = Integer.getInteger("asp.routeLead", 0);
            if (fixed == 0 && worlds != 5) throw new IllegalArgumentException("expected five comparison worlds");
            route.lead = fixed != 0 ? fixed : (round == 3 || round == 4 ? 128 : 64);
            System.out.printf("ASP_RANGE_ROUTE round=%d lead=%d start=%d ticks=%d%n", round, route.lead, START, TRAVEL_TICKS);
        }
        try (var recording = RouteRecording.start(round, worlds)) {
            RouteCost.start();
            current = route;
            level.addNewPlayer(player);
            try {
                route.joined = System.nanoTime();
                if (ON_JOIN) {
                    if (OFF) throw new IllegalArgumentException("predictOnJoin requires predictions");
                    var positions = new LinkedHashSet<ChunkPos>();
                    for (var member : level.players()) positions.add(member.chunkPosition());
                    ((PlanOwner) level).aspPlans().predict(positions);
                    route.submittedJoin = System.nanoTime();
                    if (route.snapshots.size() != 1 || route.snapshots.getFirst().pos != player.chunkPosition().toLong())
                        throw new AssertionError("missing join snapshot");
                }
                int finish = TRAVEL_TICKS + PAUSE + 240;
                long stalled = 0;
                for (int i = -HOLD; i <= finish; i++) {
                    long until = System.nanoTime() + 50_000_000;
                    tick.setInt(server, server.getTickCount() + 1);
                    int half = TRAVEL_TICKS / 2;
                    int moving = Math.clamp(i - Math.clamp(i - half, 0, PAUSE), 0, TRAVEL_TICKS);
                    double distance = moving * (double) LENGTH / TRAVEL_TICKS;
                    double second = Math.max(0, distance - LENGTH / 2.0);
                    double x = START + distance - (RETURN ? 2 : TURN ? 1 : 0) * second;
                    double z = Z + (TURN ? second : 0);
                    player.moveTo(x * 16 + 8, 90, z * 16 + 8, 0, 0);
                    long key = player.chunkPosition().toLong();
                    if (i == half + PAUSE) route.pivot = System.nanoTime();
                    if (i == TRAVEL_TICKS + PAUSE) route.arrival = System.nanoTime();
                    if (i == -HOLD || key != route.endpoint) {
                        route.endpoint = key;
                        route.expected.add(key);
                        route.visits.add(new Visit(key, System.nanoTime()));
                    }
                    source.move(player);
                    level.tick(() -> true);
                    do {
                        if (!source.pollTask() && !server.pollTask()) LockSupport.parkNanos(250_000);
                    } while (System.nanoTime() < until);
                    if (i % 160 == 0) System.out.printf("ASP_ROUTE_TICK tick=%d features=%d%n", i, route.features.size());
                    if (NOISE && !route.features.containsKey(key)) {
                        long start = System.nanoTime();
                        while (!route.features.containsKey(key)) {
                            if (System.nanoTime() - start > 600_000_000_000L)
                                throw new AssertionError("stalled at " + player.chunkPosition());
                            long next = System.nanoTime() + 50_000_000;
                            tick.setInt(server, server.getTickCount() + 1);
                            level.tick(() -> true);
                            do {
                                if (!source.pollTask() && !server.pollTask()) LockSupport.parkNanos(250_000);
                            } while (System.nanoTime() < next);
                        }
                        long elapsed = System.nanoTime() - start;
                        stalled += elapsed;
                        System.out.printf(Locale.ROOT, "ASP_STOP tick=%d ms=%.3f%n", i, elapsed / 1e6);
                    }
                }
                if (NOISE) System.out.printf(Locale.ROOT, "ASP_STALL ms=%.3f%n", stalled / 1e6);
                RouteCost.stop();
                route.report(level);
                if (route.admission != null) route.admission.report(route.begin);
            } finally {
                current = null;
                RouteCost.stop();
                level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
            }
        }
    }

    private void report(ServerLevel level) throws Exception {
        var plans = ((PlanOwner)level).aspPlans();
        var field = plans.getClass().getDeclaredField("cache");
        field.setAccessible(true);
        var cache = field.get(plans);
        var ready = cache.getClass().getDeclaredField("ready");
        ready.setAccessible(true);
        synchronized (cache) {
            var resident = (Map<?, ?>)ready.get(cache);
            tasks.forEach((p, s) -> s.resident = resident.containsValue(p));
        }
        var context = net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext.fromLevel(level);
        List<Sample> samples;
        synchronized (tasks) { samples = new ArrayList<>(tasks.values()); }
        samples.addAll(vanilla.values());
        misses.values().stream().filter(s -> s.demand != 0).forEach(samples::add);
        samples.sort(Comparator.comparingLong(s -> s.submitted));
        // Noise worlds also finish spawn-region tasks that started before instrumentation.
        if (NOISE) samples.removeIf(s -> s.pos.x < START - lead - s.radius || s.pos.x > START + LENGTH + lead + s.radius);
        var aborted = new HashSet<String>();
        for (var s : samples) {
            var key = s.group + "/" + s.pos.toLong();
            boolean retry = aborted.remove(key);
            if (s.cancelled) aborted.add(key);
            if (s.demand != 0 && (s.layout == null || s.cost.start == 0)) throw new AssertionError("missing demand " + key);
            long eligible = snapshots.stream().filter(v -> new ChunkPos(v.pos).getChessboardDistance(s.pos) <= lead + s.radius)
                    .mapToLong(Visit::time).findFirst().orElse(0);
            var targets = s.layout == null ? Set.<Long>of() : placements.getOrDefault(s.layout, Set.of());
            var target = targets.stream().filter(features::containsKey).min(Comparator.comparingLong(features::get)).orElse(null);
            String digest = "-";
            if (s.demand != 0 && s.pieces > 0) digest = com.google.common.hash.Hashing.murmur3_128()
                    .hashUnencodedChars(s.layout.createTag(context, s.pos).toString()).toString();
            System.out.printf(Locale.ROOT, "ASP_TRACE group=%s pos=%d,%d hit=%s predicted=%b pieces=%d resident=%b cancel=%b retry=%b parents=%d cpu=%.3f t0=%.3f t1=%.3f t2=%.3f t3=%.3f t4=%.3f t5=%.3f target=%s digest=%s%n",
                    s.group, s.pos.x, s.pos.z, s.hit, s.predicted, s.pieces, s.resident, s.cancelled, retry, s.cost.parents,
                    s.cost.cpu / 1e6, ms(eligible), ms(s.submitted), ms(s.cost.start), ms(s.demand), ms(s.done),
                    target == null ? -1 : ms(features.get(target)), target, digest);
            log(s, s.resident);
        }
        int covered = 0;
        for (long pos : expected) if (features.containsKey(pos)) covered++;
        if (covered != expected.size()) throw new AssertionError("route coverage " + covered + "/" + expected.size());
        if (covered != (RETURN ? LENGTH / 2 : LENGTH) + 1 || visits.size() != LENGTH + 1)
            throw new AssertionError("unexpected route geometry");
        var late = visits.stream().mapToLong(v -> Math.max(0, features.get(v.pos) - v.time)).sorted().toArray();
        if (NOISE) {
            var moving = visits.stream().skip(9).mapToLong(v -> Math.max(0, features.get(v.pos) - v.time)).sorted().toArray();
            System.out.printf(Locale.ROOT, "ASP_MOVING n=%d late=%d p50=%.3f p95=%.3f max=%.3f%n",
                    moving.length, Arrays.stream(moving).filter(t -> t > 0).count(),
                    moving[(moving.length - 1) / 2] / 1e6, moving[(moving.length * 95 - 1) / 100] / 1e6,
                    moving[moving.length - 1] / 1e6);
        }
        if (ON_JOIN && snapshots.size() < 2) throw new AssertionError("missing periodic snapshot");
        // Use the same nine centerline chunks and include synchronous join overhead.
        long firstBatch = visits.stream().limit(9).mapToLong(v -> features.get(v.pos)).max().orElseThrow();
        if (stages != null) {
            stages.window(begin, joined, new ChunkPos(START, Z));
            visits.stream().limit(9).forEach(v -> System.out.printf(Locale.ROOT,
                    "ASP_VISIT x=%d visit=%.3f finish=%.3f%n", new ChunkPos(v.pos).x, ms(v.time), ms(features.get(v.pos))));
            visits.stream().limit(9).forEach(v -> stages.report(v.pos, joined));
            var early = samples.stream().filter(s -> s.predicted && s.cost.start > 0 && s.cost.start <= firstBatch).toList();
            long cpu = early.stream().filter(s -> s.done > 0 && s.done <= firstBatch).mapToLong(s -> s.cost.cpu).sum();
            long total = early.stream().mapToLong(s -> s.cost.cpu).sum();
            System.out.printf(Locale.ROOT, "ASP_EARLY started=%d cpuMin=%.3f cpuMax=%.3f%n",
                    early.size(), cpu / 1e6, total / 1e6);
        }
        System.out.printf(Locale.ROOT, "ASP_JOIN immediate=%b hold=%d joined=%.3f submitMs=%.3f firstSnapshot=%.3f periodic=%.3f spawnMs=%.3f firstNineMs=%.3f%n",
                ON_JOIN, HOLD, ms(joined), ON_JOIN ? (submittedJoin - joined) / 1e6 : 0.0,
                snapshots.isEmpty() ? -1 : ms(snapshots.getFirst().time),
                snapshots.size() <= (ON_JOIN ? 1 : 0) ? -1 : ms(snapshots.get(ON_JOIN ? 1 : 0).time),
                (features.get(visits.getFirst().pos) - joined) / 1e6, (firstBatch - joined) / 1e6);
        long predicted = tasks.values().stream().filter(s -> s.predicted).count();
        if (OFF != (predicted == 0)) throw new AssertionError("prediction switch " + predicted);
        if (RANGE && maxRank != lead) throw new AssertionError("max candidates " + maxRank);
        System.out.printf(Locale.ROOT, "ASP_ROUTE_OK mode=%s off=%b keep=%b pause=%d predicted=%d covered=%d/%d features=%d pivotMs=%.2f arrivalMs=%.2f endpointFirstMs=%.2f late=%d maxLateMs=%.2f backLateMs=%.2f%n",
                MODE, OFF, Boolean.getBoolean("asp.keepPredictions"), PAUSE, predicted, covered, expected.size(), features.size(),
                ms(pivot), ms(arrival), ms(features.get(endpoint)), Arrays.stream(late).filter(v -> v > 0).count(),
                late[late.length - 1]/1e6, visits.stream().filter(v -> v.time >= pivot).mapToLong(v -> Math.max(0, features.get(v.pos) - v.time)).max().orElse(0)/1e6);
    }

    private void log(Sample s, boolean resident) {
        System.out.printf(Locale.ROOT, "ASP_ROUTE group=%s pos=%d,%d hit=%s pieces=%d resident=%b waitMs=%.3f taskMs=%.3f submitMs=%.3f demandMs=%.3f%n",
                s.group, s.pos.x, s.pos.z, s.hit, s.pieces, resident,
                s.demand == 0 || s.hit.equals("ready") ? 0.0 : (s.done - s.demand) / 1e6,
                s.done == 0 ? -1.0 : (s.done - s.submitted) / 1e6, (s.submitted - begin) / 1e6,
                s.demand == 0 ? -1.0 : (s.demand - begin) / 1e6);
    }
}
