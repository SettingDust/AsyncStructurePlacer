package test;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import kotlinx.coroutines.Deferred;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.*;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import settingdust.async_structure_placer.*;

/** One real STARTS request at a time. Only the selected overworld mansion key is intercepted. */
public final class DemandTrial {
    public static final boolean ENABLED = Boolean.getBoolean("asp.demandTrial");
    private static final Map<ChunkPos, Result> baseline = new HashMap<>();
    private record Result(String order, CompoundTag tag) {}
    private enum Case { OUTSIDE, VALID, INVALID, REPEAT, READY_INVALID, FAIL_BEFORE, FAIL_PROMOTED, FAIL_REQUIRED }
    private static volatile DemandTrial active;
    private final ServerLevel level;
    private final WorldPlans plans;
    private final ChunkPos pos;
    private final Case scenario;
    private final boolean required;
    private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    private final CountDownLatch registered = new CountDownLatch(1);
    private final StringBuffer order = new StringBuffer();
    private volatile Deferred<?> submitted, prediction, claimed;
    private volatile boolean filtered, failed, checked;
    private volatile long begin, end, prep;
    private volatile Object reserved;

    static void pack(Path root) throws Exception {
        var dir = root.resolve("data/minecraft/worldgen");
        Files.createDirectories(dir.resolve("structure_set"));
        Files.createDirectories(dir.resolve("structure"));
        Files.writeString(dir.resolve("structure/reject.json"), """
                {"type":"minecraft:woodland_mansion","biomes":"minecraft:the_end",
                 "spawn_overrides":{},"step":"surface_structures"}
                """);
        Files.writeString(dir.resolve("structure_set/woodland_mansions.json"), """
                {"placement":{"type":"minecraft:random_spread","salt":10387319,"spacing":80,
                 "separation":20,"spread_type":"triangular"},
                 "structures":[{"structure":"minecraft:reject","weight":7},{"structure":"minecraft:mansion","weight":1}]}
                """);
        // Independent vanilla set at every mansion candidate, including rejected origins.
        Files.writeString(dir.resolve("structure/control_mine.json"), """
                {"type":"minecraft:mineshaft","biomes":"#minecraft:is_overworld",
                 "mineshaft_type":"normal","spawn_overrides":{},"step":"underground_structures"}
                """);
        Files.writeString(dir.resolve("structure_set/control_mines.json"), """
                {"placement":{"type":"minecraft:random_spread","salt":10387319,"spacing":80,
                 "separation":20,"spread_type":"triangular"},
                 "structures":[{"structure":"minecraft:control_mine","weight":1}]}
                """);
    }

    private DemandTrial(ServerLevel level, ChunkPos pos, Case scenario, boolean required) {
        this.level = level;
        plans = ((PlanOwner)level).aspPlans();
        this.pos = pos;
        this.scenario = scenario;
        this.required = required;
    }

    private boolean matches(Object key) {
        return key.getClass().getName().endsWith("WorldPlans$Key") && pos.equals(Route.read(key, "getPos"))
                && MansionTrial.SET.equals(Route.read(key, "getId"));
    }

    static void request(Object key, boolean demand, Deferred<?> task) {
        var t = active;
        if (t == null || !t.matches(key)) return;
        if (demand) t.submitted = task; else t.prediction = task;
        if (!demand) t.registered.countDown();
    }

    public static Deferred<?> claim(Object key, Deferred<?> task) {
        var t = active;
        if (t == null || !t.matches(key)) return task;
        t.claimed = task;
        t.checked = true;
        if (t.scenario != Case.OUTSIDE) t.reserved = key;
        if (task != null) { t.release.countDown(); return task; }
        if (!t.required) return null;
        var group = Route.read(key, "getGroup");
        var placement = (RandomSpreadStructurePlacement)Route.read(group, "getPlacement");
        if (!placement.isStructureChunk(t.level.getChunkSource().getGeneratorState(), t.pos.x, t.pos.z)) return null;
        try {
            var request = WorldPlans.class.getDeclaredMethod("request", group.getClass(), ChunkPos.class, boolean.class);
            request.setAccessible(true);
            return (Deferred<?>)request.invoke(t.plans, group, t.pos, true);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    public static CompletableFuture<List<StructureStart>> observeStarts(ChunkAccess chunk, CompletableFuture<List<StructureStart>> future) {
        var t = active;
        if (t == null || !chunk.getPos().equals(t.pos)) return future;
        return future.thenApply(starts -> {
            t.filtered = ((OriginFilter)chunk).aspBlockedSets().contains(MansionTrial.SET);
            t.prep = System.nanoTime();
            return starts;
        });
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) throw new AssertionError("demand timeout");
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }

    public static StructureStart generate(Structure structure, ChunkPos pos, Supplier<StructureStart> original) {
        var t = active;
        if (t == null || !pos.equals(t.pos)) return original.get();
        if (!t.failed && (t.scenario == Case.FAIL_BEFORE || t.scenario == Case.FAIL_PROMOTED ||
                (t.scenario == Case.FAIL_REQUIRED && t.required))) {
            t.entered.countDown();
            await(t.release);
            t.failed = true;
            throw new IllegalStateException("intentional mansion planning fault " + t.scenario);
        }
        if (t.begin == 0) t.begin = System.nanoTime();
        if (t.reserved != null && !FallbackOwners.blocks(t.plans, t.reserved)) throw new AssertionError("early release");
        var id = t.level.registryAccess().registryOrThrow(Registries.STRUCTURE).getKey(structure);
        t.order.append(id.getPath().equals("reject") ? "R" : "M");
        try { return original.get(); } finally { t.end = System.nanoTime(); }
    }

    private void check(int round) {
        active = this;
        try {
            boolean before = scenario == Case.FAIL_BEFORE, promoted = scenario == Case.FAIL_PROMOTED;
            boolean ready = required && scenario == Case.READY_INVALID;
            boolean control = scenario == Case.REPEAT || scenario == Case.READY_INVALID;
            if (before || promoted) {
                plans.predict(Set.of(pos));
                await(registered);
                await(entered);
                if (before) {
                    release.countDown();
                    var done = new CountDownLatch(1);
                    prediction.invokeOnCompletion(e -> { done.countDown(); return kotlin.Unit.INSTANCE; });
                    await(done);
                }
            } else if (ready) {
                plans.predict(Set.of(pos));
                await(registered);
                var done = new CountDownLatch(1);
                prediction.invokeOnCompletion(e -> { done.countDown(); return kotlin.Unit.INSTANCE; });
                await(done);
                if (!plans.isReady(MansionTrial.SET, pos)) throw new AssertionError("invalid prediction not ready");
            } else release.countDown();
            if (level.getChunkSource().getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS, false) != null)
                throw new AssertionError("warm origin " + pos);
            long start = System.nanoTime();
            var chunk = level.getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS);
            long finish = System.nanoTime();
            var mansion = level.registryAccess().registryOrThrow(Registries.STRUCTURE).get(ResourceLocation.withDefaultNamespace("mansion"));
            var layout = chunk.getStartForStructure(mansion);
            boolean valid = layout != null && layout.isValid();
            var tag = valid ? layout.createTag(StructurePieceSerializationContext.fromLevel(level), pos) : null;
            var result = new Result(order.toString(), tag);
            boolean outside = scenario == Case.OUTSIDE, invalid = scenario == Case.INVALID || control;
            var mine = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                    .get(ResourceLocation.withDefaultNamespace("control_mine"));
            var other = chunk.getStartForStructure(mine);
            if ((other != null && other.isValid()) == outside) throw new AssertionError("control mine at " + pos);
            if ((!required || promoted) && !outside && (reserved == null || !FallbackOwners.blocks(plans, reserved)))
                throw new AssertionError("missing completed reservation " + scenario);
            boolean submit = required && !outside && !promoted && !ready;
            boolean fault = before || promoted || (scenario == Case.FAIL_REQUIRED && required);
            if (!checked || prep == 0 || (submitted != null) != submit || failed != fault ||
                    (claimed != null) != (promoted || ready) || ((promoted || ready) && claimed != prediction) ||
                    (fault && !(before || promoted ? prediction : submitted).isCancelled()) ||
                    valid != (!outside && !invalid) || filtered != (required && invalid) ||
                    outside != order.isEmpty() || (invalid && order.length() != 2))
                throw new AssertionError(scenario + " " + pos + " order=" + order + " valid=" + valid + " checked=" + checked + " filtered=" + filtered);
            if (round == 1) baseline.put(pos, result);
            var ref = baseline.get(pos);
            String expected = ref.order;
            if (!expected.equals(result.order) || !Objects.equals(ref.tag, tag)) throw new AssertionError("different " + scenario + " " + pos);
            System.out.printf(Locale.ROOT, "ASP_DEMAND round=%d mode=%s case=%s pos=%d,%d order=%s filtered=%s totalMs=%.3f prepMs=%.3f genMs=%.3f%n",
                    round, required ? "required" : "fallback", scenario, pos.x, pos.z, order, filtered,
                    (finish-start)/1e6, (prep-start)/1e6, (end-begin)/1e6);
        } finally { release.countDown(); active = null; }
    }

    static void run(ServerLevel level, int round, Path root) throws Exception {
        boolean required = round == 2 || round == 3;
        var generator = level.getChunkSource().getGenerator();
        var state = level.getChunkSource().getGeneratorState();
        var spread = (RandomSpreadStructurePlacement)level.registryAccess().registryOrThrow(Registries.STRUCTURE_SET)
                .get(MansionTrial.SET).placement();
        var mansion = level.registryAccess().registryOrThrow(Registries.STRUCTURE).get(ResourceLocation.withDefaultNamespace("mansion"));
        var yes = new ArrayList<ChunkPos>();
        var no = new ArrayList<ChunkPos>();
        for (int i = 4; i < 516 && (yes.size() < 9 || no.size() < 8); i++) {
            var p = spread.getPotentialStructureChunk(level.getSeed(), i * spread.spacing(), 0);
            if (!spread.isStructureChunk(state, p.x, p.z)) continue;
            var layout = mansion.generate(level.registryAccess(), generator, generator.getBiomeSource(),
                    state.randomState(), level.getStructureManager(), level.getSeed(), p, 0, level, mansion.biomes()::contains);
            (layout.isValid() ? yes : no).add(p);
        }
        if (yes.size() < 9 || no.size() < 8) throw new AssertionError("not enough origins " + yes.size());
        var edge = yes.getFirst();
        var outside = new ChunkPos(edge.x + 8, edge.z);
        if (spread.isStructureChunk(state, outside.x, outside.z)) throw new AssertionError(outside);
        new DemandTrial(level, outside, Case.OUTSIDE, required).check(round);
        for (int i = 0; i < 6; i++) {
            new DemandTrial(level, no.get(i), Case.INVALID, required).check(round);
            new DemandTrial(level, yes.get(i), Case.VALID, required).check(round);
        }
        new DemandTrial(level, no.get(6), Case.REPEAT, required).check(round);
        new DemandTrial(level, no.get(7), Case.READY_INVALID, required).check(round);
        for (var scenario : List.of(Case.FAIL_REQUIRED, Case.FAIL_BEFORE, Case.FAIL_PROMOTED)) {
            int i = 6 + scenario.ordinal() - Case.FAIL_BEFORE.ordinal();
            new DemandTrial(level, yes.get(i), scenario, required).check(round);
        }
        if (baseline.values().stream().noneMatch(r -> r.tag != null && r.order.equals("RM"))) throw new AssertionError("no fallback");
        if (!MansionTrial.savedMansions(root).isEmpty()) throw new AssertionError("local mansion persisted");
        System.out.println("ASP_DEMAND_OK round=" + round);
    }
}
