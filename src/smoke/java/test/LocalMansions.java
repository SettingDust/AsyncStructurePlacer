package test;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import kotlinx.coroutines.Deferred;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.*;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import settingdust.async_structure_placer.*;

/** One fresh server per path. Never wait for a worker while holding the cache monitor. */
public final class LocalMansions {
    public static final boolean ENABLED = Boolean.getBoolean("asp.localMansions");
    enum Mode { VANILLA, READY, MISS, REQUIRED, CANCEL, PAIR }
    private static volatile LocalMansions active;
    private final Mode mode;
    private final ChunkPos a;
    private final WorldPlans plans;
    private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    private final CountDownLatch pair = new CountDownLatch(2);
    private final AtomicInteger attempts = new AtomicInteger(), claims = new AtomicInteger();
    private volatile Deferred<?> prediction, claimed, required;
    private volatile StructureStart generated;
    private volatile ChunkPos b;
    private volatile Thread first, second;
    private volatile long beginA, endA, beginB, endB;
    private volatile StructureStart other;
    private CompoundTag serial;

    private LocalMansions(ServerLevel level, ChunkPos a, int round) {
        this.mode = Mode.values()[round - 1];
        this.a = a;
        plans = ((PlanOwner)level).aspPlans();
    }

    private boolean target(Object key) {
        return key.getClass().getName().endsWith("WorldPlans$Key") && a.equals(Probe.read(key, "getPos"))
                && MansionTrial.SET.equals(Probe.read(key, "getId"));
    }

    static void request(Object key, boolean demand, Deferred<?> task) {
        var t = active;
        if (t == null || !t.target(key)) return;
        if (demand) t.required = task;
        else t.prediction = task;
    }

    public static Deferred<?> claim(Object key, Deferred<?> task) {
        var t = active;
        if (t == null || !t.target(key)) return task;
        t.claims.incrementAndGet();
        t.claimed = task;
        if (t.mode != Mode.REQUIRED || task != null) return task;
        // Test only. The production Group type and request method are private.
        try {
            var group = Probe.read(key, "getGroup");
            var request = WorldPlans.class.getDeclaredMethod("request", group.getClass(), ChunkPos.class, boolean.class);
            request.setAccessible(true);
            return (Deferred<?>)request.invoke(t.plans, group, t.a, true);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) throw new AssertionError("timeout " + active.mode);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    static StructureStart generate(ChunkPos pos, Supplier<StructureStart> original) {
        var t = active;
        if (t == null || !(pos.equals(t.a) || pos.equals(t.b))) return original.get();
        if (pos.equals(t.b)) {
            t.second = Thread.currentThread();
            t.pair.countDown();
            await(t.pair);
            t.beginB = System.nanoTime();
            t.other = original.get();
            t.endB = System.nanoTime();
            return t.other;
        }
        int attempt = t.attempts.incrementAndGet();
        t.first = Thread.currentThread();
        if (t.mode == Mode.PAIR) {
            t.pair.countDown();
            await(t.pair);
        } else if (attempt == 1 && t.mode == Mode.CANCEL) {
            t.entered.countDown();
            await(t.release);
        }
        t.beginA = System.nanoTime();
        t.generated = original.get();
        t.endA = System.nanoTime();
        return t.generated;
    }

    private void locateSecond(ServerLevel level, Structure mansion) {
        var generator = level.getChunkSource().getGenerator();
        var state = level.getChunkSource().getGeneratorState();
        var spread = (RandomSpreadStructurePlacement)level.registryAccess().registryOrThrow(Registries.STRUCTURE_SET)
                .get(MansionTrial.SET).placement();
        for (int i = 4; i < 516; i++) {
            var pos = spread.getPotentialStructureChunk(level.getSeed(), i * spread.spacing(), spread.spacing() * 5);
            if (!spread.isStructureChunk(state, pos.x, pos.z)) continue;
            var start = mansion.generate(level.registryAccess(), generator, generator.getBiomeSource(),
                    state.randomState(), level.getStructureManager(), level.getSeed(), pos, 0, level, mansion.biomes()::contains);
            if (!start.isValid()) continue;
            serial = start.createTag(StructurePieceSerializationContext.fromLevel(level), pos);
            b = pos;
            return;
        }
        throw new AssertionError("second mansion not found");
    }

    private void ready(ChunkPos pos) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!plans.isReady(MansionTrial.SET, pos)) {
            if (System.nanoTime() > end) throw new AssertionError("not ready " + pos);
            Thread.sleep(5);
        }
    }

    static StructureStart run(ServerLevel level, Structure mansion, ChunkPos pos, int round) throws Exception {
        var t = new LocalMansions(level, pos, round);
        active = t;
        try {
            switch (t.mode) {
                case READY -> { t.plans.predict(Set.of(pos)); t.ready(pos); }
                case CANCEL -> {
                    t.plans.predict(Set.of(pos));
                    await(t.entered);
                    t.plans.predict(Set.of());
                    if (!t.prediction.isCancelled()) throw new AssertionError("not expired");
                    var done = new CountDownLatch(1);
                    t.prediction.invokeOnCompletion(error -> { done.countDown(); return kotlin.Unit.INSTANCE; });
                    t.release.countDown();
                    await(done);
                    if (t.plans.isReady(MansionTrial.SET, pos)) throw new AssertionError("cancelled result cached");
                }
                case PAIR -> {
                    t.locateSecond(level, mansion);
                    t.plans.predict(new LinkedHashSet<>(List.of(pos, t.b)));
                    t.ready(pos);
                    t.ready(t.b);
                    long overlap = Math.min(t.endA, t.endB) - Math.max(t.beginA, t.beginB);
                    if (overlap <= 0 || t.first == t.second || t.other == null || !t.serial.equals(t.other.createTag(
                            StructurePieceSerializationContext.fromLevel(level), t.b))) throw new AssertionError("parallel mismatch");
                    System.out.printf(Locale.ROOT, "ASP_LOCAL_PAIR a=%s b=%s piecesB=%d overlapMs=%.3f%n",
                            pos, t.b, t.other.getPieces().size(), overlap / 1e6);
                }
                default -> {}
            }
            if (level.getChunkSource().getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS, false) != null)
                throw new AssertionError("preloaded origin");
            var start = level.getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS).getStartForStructure(mansion);
            boolean hit = t.mode == Mode.READY || t.mode == Mode.PAIR;
            if (start == null || start != t.generated || t.attempts.get() != (t.mode == Mode.CANCEL ? 2 : 1)
                    || t.claims.get() != (t.mode == Mode.VANILLA ? 0 : 1)
                    || (hit ? t.prediction == null || t.claimed != t.prediction || t.prediction.isCancelled() : t.claimed != null)
                    || (t.required != null) != (t.mode == Mode.REQUIRED)
                    || (t.prediction != null) != (hit || t.mode == Mode.CANCEL))
                throw new AssertionError(t.mode + " attempts=" + t.attempts + " claims=" + t.claims + " claimed=" + t.claimed);
            return start;
        } finally { t.release.countDown(); }
    }

    static void verify(Path root, String digest) throws Exception {
        var t = active;
        active = null;
        if (!MansionTrial.savedMansions(root).isEmpty()) throw new AssertionError("local mansion persisted");
        System.out.printf("ASP_LOCAL mode=%s attempts=%d claims=%d thread=%s digest=%s%n",
                t.mode, t.attempts.get(), t.claims.get(), t.first.getName(), digest);
    }
}
