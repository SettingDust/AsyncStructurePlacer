package test;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.*;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.storage.LevelResource;
import settingdust.async_structure_placer.WorldPlans;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class PredictionChecks {
    static List<net.minecraft.world.level.levelgen.structure.StructureStart> starts(WorldPlans plans,
            net.minecraft.world.level.chunk.ChunkAccess chunk) {
        return starts(plans, chunk, Runnable::run);
    }

    private static List<net.minecraft.world.level.levelgen.structure.StructureStart> starts(WorldPlans plans,
            net.minecraft.world.level.chunk.ChunkAccess chunk, java.util.concurrent.Executor resume) {
        var result = new ArrayList<net.minecraft.world.level.levelgen.structure.StructureStart>();
        plans.generateStarts(chunk, resume, starts -> {
            result.addAll(starts);
            return java.util.concurrent.CompletableFuture.completedFuture(chunk);
        }).join();
        return result;
    }

    static List<java.nio.file.Path> layouts(ServerLevel level) throws java.io.IOException {
        var root = level.getServer().getWorldPath(LevelResource.ROOT).resolve("async_structure_placer/v2");
        if (!Files.exists(root)) return List.of();
        try (var files = Files.walk(root)) {
            return files.filter(p -> p.toString().endsWith(".nbt")).sorted().toList();
        }
    }

    static void verifyLocal(ServerLevel level, net.minecraft.world.level.levelgen.structure.StructureSet small,
                            net.minecraft.world.level.levelgen.structure.Structure local) throws Exception {
        var placement = (RandomSpreadStructurePlacement) small.placement();
        var pos = placement.getPotentialStructureChunk(level.getSeed(), -2048, 0);
        var planner = ((settingdust.async_structure_placer.PlanOwner) level).aspPlans();
        var id = ResourceLocation.withDefaultNamespace("strongholds");
        var baseline = layouts(level);
        planner.predict(Set.of(new ChunkPos(pos.x + 40, pos.z)));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        while (!planner.isReady(id, pos)) {
            if (System.nanoTime() >= deadline) throw new AssertionError("local prediction timeout");
            Thread.sleep(10);
        }
        planner.predict(Set.of());
        if (level.getChunkSource().getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS, false) != null)
            throw new AssertionError("prediction loaded local origin");
        var blank = level.getChunk(pos.x, pos.z, ChunkStatus.EMPTY);
        var predicted = starts(planner, blank, task -> { throw new AssertionError("ready prediction queued"); }).stream()
                .filter(s -> s.isValid() && s.getStructure() == local).findFirst().orElseThrow();
        var actual = level.getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS).getStartForStructure(local);
        if (actual != predicted) throw new AssertionError("local prediction regenerated");
        if (!layouts(level).equals(baseline)) throw new AssertionError("local layout persisted");
        System.out.println("ASP_LOCAL_REUSE_OK distance=40 origin=" + pos);
        FallbackOwners.verify(level, pos);
        for (var mode : Mode.values()) {
            var target = placement.getPotentialStructureChunk(level.getSeed(), -3072 - 1024 * mode.ordinal(), 0);
            verifyClaim(level, planner, local, target, mode);
        }
        if (!layouts(level).equals(baseline)) throw new AssertionError("local fallback persisted");
    }

    private enum Mode { PROMOTE, FAIL_BEFORE, FAIL_PROMOTED }
    private static volatile Attempt active;

    private static final class Attempt {
        final Mode mode;
        final ChunkPos pos;
        final Structure local;
        final WorldPlans plans;
        final Object key;
        final CountDownLatch entered = new CountDownLatch(1);
        volatile boolean claimed, reserved;
        final AtomicInteger predictions = new AtomicInteger(), vanilla = new AtomicInteger();
        volatile StructureStart result;

        Attempt(Mode mode, ChunkPos pos, Structure local, WorldPlans plans) throws Exception {
            this.mode = mode;
            this.pos = pos;
            this.local = local;
            this.plans = plans;
            key = localKey(targets(plans, Set.of(pos)), pos);
        }
    }

    public static StructureStart observe(Structure structure, ChunkPos pos, boolean planning, Supplier<StructureStart> generate) {
        var a = active;
        if (a == null || a.local != structure || !a.pos.equals(pos)) return generate.get();
        if (planning) {
            a.predictions.incrementAndGet();
            a.entered.countDown();
            if (a.mode != Mode.FAIL_BEFORE) {
                // take() reserves and promotes under the same cache monitor.
                var cache = FallbackOwners.cache(a.plans);
                FallbackOwners.await(() -> cache.reserved(a.key), "missing STARTS claim");
                a.claimed = true;
                a.plans.predict(Set.of());
            }
            if (a.mode != Mode.PROMOTE) throw new IllegalStateException("injected " + a.mode);
        } else {
            a.vanilla.incrementAndGet();
            a.reserved = FallbackOwners.blocks(a.plans, a.key);
        }
        return a.result = generate.get();
    }

    private static void verifyClaim(ServerLevel level, WorldPlans plans, Structure local, ChunkPos pos, Mode mode) throws Exception {
        var gen = level.getChunkSource().getGenerator();
        var direct = local.generate(level.registryAccess(), gen, gen.getBiomeSource(),
                level.getChunkSource().getGeneratorState().randomState(), level.getStructureManager(),
                level.getSeed(), pos, 0, level, local.biomes()::contains);
        var a = new Attempt(mode, pos, local, plans);
        active = a;
        try {
            plans.predict(Set.of(pos));
            if (!a.entered.await(60, TimeUnit.SECONDS)) throw new AssertionError("no prediction " + pos);
            if (mode == Mode.FAIL_BEFORE) {
                var cache = FallbackOwners.cache(plans);
                FallbackOwners.await(() -> !cache.contains(a.key), "failure still pending");
            }
            var actual = level.getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS).getStartForStructure(local);
            var ctx = StructurePieceSerializationContext.fromLevel(level);
            if (a.claimed != (mode != Mode.FAIL_BEFORE) || a.predictions.get() != 1
                    || a.vanilla.get() != (mode == Mode.PROMOTE ? 0 : 1)
                    || (mode != Mode.PROMOTE && (!a.reserved || !FallbackOwners.blocks(plans, a.key)))
                    || actual == null || !actual.isValid() || actual != a.result
                    || !actual.createTag(ctx, pos).equals(direct.createTag(ctx, pos)))
                throw new AssertionError(mode + " at " + pos + " predicted=" + a.predictions + " vanilla=" + a.vanilla);
            System.out.println("ASP_LOCAL_CLAIM_OK " + mode + " origin=" + pos + " vanilla=" + a.vanilla);
        } finally { active = null; plans.predict(Set.of()); }
    }

    static Set<?> targets(WorldPlans plans, Set<ChunkPos> players) throws ReflectiveOperationException {
        var select = WorldPlans.class.getDeclaredMethod("targets", Set.class);
        select.setAccessible(true);
        return (Set<?>) select.invoke(plans, players);
    }

    static Object localKey(Collection<?> keys, ChunkPos pos) {
        var id = ResourceLocation.withDefaultNamespace("strongholds");
        return keys.stream().filter(k -> pos.equals(Probe.read(k, "getPos")) && id.equals(Probe.read(k, "getId")))
                .findFirst().orElseThrow();
    }

    static void verify(ServerLevel level, ResourceLocation id, RandomSpreadStructurePlacement placement) throws Exception {
        var players = new LinkedHashSet<ChunkPos>();
        var baseline = layouts(level); // Server initialization may already have committed spawn layouts.
        try (var planner = new WorldPlans(level)) {
            for (int count : new int[]{1, 4, 16, 64}) {
                while (players.size() < count) {
                    int i = players.size();
                    var pos = placement.getPotentialStructureChunk(level.getSeed(), (100 + 10 * i) * placement.spacing(), 0);
                    players.add(pos);
                }
                var queue = targets(planner, players);
                if (queue.size() > 64 || queue.size() < count) throw new AssertionError("budget: " + queue.size());
                var first = new ArrayList<ChunkPos>();
                for (var key : queue) {
                    first.add((ChunkPos) Probe.read(key, "getPos"));
                    if (first.size() == count) break;
                }
                if (!first.equals(List.copyOf(players))) throw new AssertionError("unfair first round: " + first);
            }
            var nearby = new LinkedHashSet<>(players.stream().limit(4).toList());
            var first = nearby.iterator().next();
            nearby.add(new ChunkPos(first.x + 1, first.z));
            var selected = targets(planner, nearby);
            if (selected.size() > 64) throw new AssertionError("overlap budget");
            nearby.remove(new ChunkPos(first.x + 1, first.z));
            long begin = System.nanoTime();
            planner.predict(nearby);
            while (!nearby.stream().allMatch(pos -> planner.isReady(id, pos))) {
                if (System.nanoTime() - begin > TimeUnit.SECONDS.toNanos(60)) throw new AssertionError("four layouts timeout");
                Thread.sleep(5);
            }
            planner.invalidatePredictions();
            for (var p : nearby) {
                if (planner.isReady(id, p)) throw new AssertionError("stale prediction");
                if (level.getChunkSource().getChunk(p.x, p.z, ChunkStatus.STRUCTURE_STARTS, false) != null)
                    throw new AssertionError("loaded origin " + p);
            }
            if (!layouts(level).equals(baseline)) throw new AssertionError("speculation persisted");
            System.out.println("ASP_MULTI_OK players=4");
        }
    }
}
