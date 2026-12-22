package test;

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import java.nio.file.*;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.*;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.storage.LevelStorageSource;
import settingdust.async_structure_placer.*;

public class Probe implements PreLaunchEntrypoint {
    public static volatile ChunkPos delayed;
    public static volatile boolean checked;

    private static void verifyIndex(net.minecraft.world.level.levelgen.structure.StructureStart start) {
        var index = ((IndexedStart) (Object) start).aspPieceIndex();
        if (index == null) throw new AssertionError("missing piece index");
        var pieces = start.getPieces();
        var box = start.getBoundingBox();
        if (index.candidates(pieces, box) != pieces) throw new AssertionError("multi-chunk clip");
        long scanned = 0, indexed = 0;
        for (int x = box.minX() >> 4; x <= (box.maxX() >> 4); x++) {
            for (int z = box.minZ() >> 4; z <= (box.maxZ() >> 4); z++) {
                var clip = new net.minecraft.world.level.levelgen.structure.BoundingBox(
                    x * 16, -63, z * 16, x * 16 + 15, 319, z * 16 + 15);
                var candidates = index.candidates(pieces, clip);
                var expected = pieces.stream().filter(p -> p.getBoundingBox().intersects(clip)).toList();
                var actual = candidates.stream().filter(p -> p.getBoundingBox().intersects(clip)).toList();
                if (!expected.equals(actual)) throw new AssertionError("piece order at " + x + "," + z);
                scanned += pieces.size();
                indexed += candidates.size();
            }
        }
        if (indexed >= scanned) throw new AssertionError("no pruning");
        System.out.println("ASP_INDEX scanned=" + scanned + " candidates=" + indexed);
    }

    private static void verifySharing() {
        var queue = new java.util.ArrayDeque<Runnable>();
        var dispatcher = kotlinx.coroutines.ExecutorsKt.from((java.util.concurrent.Executor) queue::add);
        var cache = new PlanCache<String, Integer>(dispatcher, dispatcher, 2);
        var computations = new java.util.concurrent.atomic.AtomicInteger();
        var plan = cache.request("a", continuation -> { computations.incrementAndGet(); return 42; });
        var shared = cache.request("a", continuation -> { computations.incrementAndGet(); return 0; });
        if (plan != shared) throw new AssertionError("deduplication");
        var cancelled = cache.collect(List.of(plan), List::getFirst);
        var observer = cache.<Integer>collect(List.of(shared), List::getFirst);
        cancelled.cancel(false);
        while (!queue.isEmpty()) queue.remove().run();
        if (computations.get() != 1) throw new AssertionError("expected exactly one computation");
        if (observer.getNow(0) != 42) throw new AssertionError("cancellation leaked");
        var failed = cache.request("b", continuation -> { throw new IllegalStateException(); });
        var failure = cache.collect(List.of(failed), List::getFirst);
        while (!queue.isEmpty()) queue.remove().run();
        if (!failure.isCompletedExceptionally()) throw new AssertionError("failure swallowed");
        var retry = cache.<Integer>collect(List.of(cache.request("b", continuation -> 1)), List::getFirst);
        while (!queue.isEmpty()) queue.remove().run();
        if (retry.getNow(0) != 1) throw new AssertionError("failed plan cached");
        var queued = cache.request("c", continuation -> { throw new AssertionError("ran after close"); });
        var waiting = cache.collect(List.of(queued), List::getFirst);
        cache.close();
        while (!queue.isEmpty()) queue.remove().run();
        if (!waiting.isCancelled() || !queued.isCancelled()) throw new AssertionError("level cancellation");
    }

    private static void verifyPromotionFailure() {
        var queue = new java.util.ArrayDeque<Runnable>();
        var dispatcher = kotlinx.coroutines.ExecutorsKt.from((java.util.concurrent.Executor) queue::add);
        Runnable drain = () -> { while (!queue.isEmpty()) queue.remove().run(); };
        try (var cache = new PlanCache<String, Integer>(dispatcher, dispatcher, 2)) {
            var failure = new IllegalStateException("injected prediction failure");
            cache.request("early", false, c -> { throw failure; });
            drain.run();
            if (cache.claim("early") != null) throw new AssertionError("failed prediction retained");
            var fresh = cache.<Integer>collect(List.of(cache.request("early", c -> 7)), List::getFirst);
            drain.run();
            if (fresh.getNow(0) != 7) throw new AssertionError("demand failed after prediction");

            var prediction = cache.request("shared", false, c -> { throw failure; });
            var demand = cache.request("shared", c -> { throw new AssertionError("duplicate work"); });
            var owner = cache.beginStarts();
            if (demand != prediction || owner.take("shared") != demand) throw new AssertionError("promotion");
            prediction.invokeOnCompletion(error -> {
                if (!cache.reserved("shared")) throw new AssertionError("failure gap");
                return kotlin.Unit.INSTANCE;
            });
            var first = cache.collect(List.of(demand), List::getFirst);
            var second = cache.collect(List.of(prediction), List::getFirst);
            cache.cancelPredictionsOutside(k -> false);
            drain.run();
            for (var waiter : List.of(first, second)) {
                if (!waiter.isCompletedExceptionally()) throw new AssertionError("failure lost");
                try {
                    waiter.join();
                    throw new AssertionError("unexpected success");
                } catch (java.util.concurrent.CompletionException error) {
                    Throwable cause = error.getCause();
                    while (cause.getCause() != null) cause = cause.getCause();
                    if (cause != failure) throw new AssertionError("wrong failure", error);
                }
            }
            if (!cache.contains("shared") || cache.claim("shared") != null) throw new AssertionError("fallback gap");
            owner.finish(false);
            if (cache.contains("shared")) throw new AssertionError("poisoned cache");
            var retry = cache.request("shared", c -> 42);
            if (cache.request("shared", c -> 0) != retry) throw new AssertionError("retry not shared");
            var result = cache.<Integer>collect(List.of(retry), List::getFirst);
            drain.run();
            if (result.getNow(0) != 42) throw new AssertionError("retry failed");
            var closing = cache.request("closing", false, c -> { throw new AssertionError("ran after close"); });
            var waiting = cache.collect(List.of(cache.claim("closing")), List::getFirst);
            cache.close();
            drain.run();
            if (!waiting.isCancelled() || !closing.isCancelled()) throw new AssertionError("shutdown lost");
        }
        System.out.println("ASP_PROMOTION_FAILURE_OK");
    }

    private static void verifyDispatch() {
        var near = new java.util.ArrayDeque<Runnable>();
        var far = new java.util.ArrayDeque<Runnable>();
        var cache = new PlanCache<String, Integer>(
                kotlinx.coroutines.ExecutorsKt.from((java.util.concurrent.Executor) near::add),
                kotlinx.coroutines.ExecutorsKt.from((java.util.concurrent.Executor) far::add), 4);
        var controls = new java.util.ArrayDeque<Runnable>();
        var predictions = new Predictions<String>(cache,
                kotlinx.coroutines.ExecutorsKt.from((java.util.concurrent.Executor) controls::add),
                key -> cache.request(key, false, c -> 42), (key, error) -> { throw new AssertionError(error); });
        predictions.update(() -> java.util.Set.of("check"));
        while (!controls.isEmpty()) controls.remove().run();
        while (!far.isEmpty()) far.remove().run();
        if (!cache.ready("check") || !near.isEmpty()) throw new AssertionError("prediction used demand dispatcher");
        var p = cache.request("p", false, c -> 42);
        var a = cache.request("a", c -> 1);
        var b = cache.request("b", c -> 2);
        if (cache.claim("missing") != null || cache.claim("p") != p || near.size() != 2 || far.size() != 1)
            throw new AssertionError("promotion rescheduled prediction");
        while (!near.isEmpty()) near.remove().run();
        if (!a.isCompleted() || !b.isCompleted() || p.isCompleted()) throw new AssertionError("dispatch isolation");
        cache.close();
        predictions.close();
        while (!controls.isEmpty()) controls.remove().run();
        while (!far.isEmpty()) far.remove().run();
        if (!p.isCancelled()) throw new AssertionError("prediction outlived level");
        System.out.println("ASP_DISPATCH_OK");
    }

    private static void verifyPredictions() {
        var queue = new java.util.ArrayDeque<Runnable>();
        var dispatcher = kotlinx.coroutines.ExecutorsKt.from((java.util.concurrent.Executor) queue::add);
        var cache = new PlanCache<String, Integer>(dispatcher, dispatcher, 4);
        var errors = new java.util.ArrayList<Exception>();
        var controls = new java.util.ArrayDeque<Runnable>();
        var coordinator = kotlinx.coroutines.ExecutorsKt.from((java.util.concurrent.Executor) controls::add);
        Runnable refresh = () -> { while (!controls.isEmpty()) controls.remove().run(); };
        Runnable drain = () -> {
            do {
                refresh.run();
                if (!queue.isEmpty()) queue.remove().run();
            } while (!queue.isEmpty() || !controls.isEmpty());
        };
        var predictions = new Predictions<String>(cache, coordinator, key -> cache.request(key, false, c -> 42),
                (key, error) -> { errors.add(error); return kotlin.Unit.INSTANCE; });
        // Cancellation detaches cache keys immediately, but the queued jobs still own both permits.
        predictions.update(() -> new java.util.LinkedHashSet<>(List.of("away1", "away2")));
        refresh.run();
        predictions.update(key -> false, () -> java.util.Set.of("away1"));
        refresh.run();
        if (queue.size() != 2 || cache.contains("away1") || cache.contains("away2"))
            throw new AssertionError("expired predictions released permits before completion");
        queue.removeLast().run();
        refresh.run();
        if (queue.size() != 2 || !cache.contains("away1") || cache.ready("away1"))
            throw new AssertionError("one completion must allow a replacement");
        drain.run();
        if (!cache.ready("away1") || cache.contains("away2") || !errors.isEmpty())
            throw new AssertionError("late cancellation affected replacement");
        System.out.println("ASP_EXPIRY_PERMITS_OK");

        predictions.update(() -> java.util.Set.of("obsolete"));
        predictions.update(() -> new java.util.LinkedHashSet<>(List.of("slow", "fast", "next", "old")));
        refresh.run();
        if (!cache.contains("slow") || !cache.contains("fast") || cache.contains("next") || cache.contains("obsolete"))
            throw new AssertionError("prediction budget");
        queue.removeLast().run(); // Finish fast while slow remains queued.
        refresh.run();
        if (!cache.ready("fast") || !cache.contains("next") || cache.ready("slow"))
            throw new AssertionError("blocked by first prediction");
        var ranked = new java.util.ArrayList<String>();
        predictions.update(() -> { ranked.add("moved"); return java.util.Set.of("replaced"); });
        refresh.run();
        predictions.update(() -> { ranked.add("latest"); return java.util.Set.of("freshTarget"); });
        refresh.run();
        if (!ranked.equals(List.of("moved", "latest")) || queue.size() != 2 || cache.contains("freshTarget"))
            throw new AssertionError("ranking blocked by busy workers");
        var required = cache.request("slow", c -> 0);
        var result = cache.<Integer>collect(List.of(required), List::getFirst);
        drain.run();
        if (result.getNow(0) != 42 || cache.contains("old") || cache.contains("replaced")
                || !cache.ready("freshTarget") || !errors.isEmpty())
            throw new AssertionError("prediction handoff " + errors);
        // Drive the prediction loop ahead of the queued plans to make admission deterministic.
        var hit = cache.request("hit", false, continuation -> 7);
        if (cache.request("hit", continuation -> 0) != hit) throw new AssertionError("promotion replaced plan");
        var miss = cache.request("miss", continuation -> { throw new IllegalStateException(); });
        predictions.update(() -> java.util.Set.of("stale"));
        refresh.run();
        if (cache.contains("stale")) throw new AssertionError("prediction admitted during demand");
        predictions.update(() -> new java.util.LinkedHashSet<>(List.of("fresh", "second")));
        refresh.run();
        queue.removeLast().run(); // Fail one demand, leaving the promoted prediction pending.
        refresh.run();
        if (!miss.isCancelled() || hit.isCompleted() || !cache.contains("fresh") || cache.contains("second"))
            throw new AssertionError("promotion must count once");
        drain.run();
        if (!hit.isCompleted() || cache.contains("stale") || !cache.ready("fresh"))
            throw new AssertionError("stale prediction or failed wakeup");
        System.out.println("ASP_ADMISSION_OK");
        cache.request("load0", continuation -> 0);
        cache.request("load1", continuation -> 0);
        predictions.update(() -> java.util.Set.of("background"));
        refresh.run();
        for (int i = 1; i <= 128; i++) {
            cache.request("load" + (i + 1), continuation -> 0);
            queue.remove().run(); // Always leave two real demands outstanding.
            refresh.run();
            if (queue.size() != 2 || cache.contains("background")) throw new AssertionError("early admission " + i);
        }
        queue.remove().run();
        refresh.run();
        if (!cache.contains("background") || cache.ready("background") || queue.size() != 2)
            throw new AssertionError("unused capacity during single demand");
        drain.run();
        if (!cache.ready("background")) throw new AssertionError("prediction did not recover");
        System.out.println("ASP_CONTINUOUS_OK handoffs=128");
        var expired = cache.request("expired", false, c -> { throw new AssertionError("expired ran"); });
        var promoted = cache.request("promoted", false, c -> 17);
        if (cache.claim("promoted") != promoted) throw new AssertionError("claim");
        cache.cancelPredictionsOutside(key -> false);
        if (!expired.isCancelled() || cache.claim("expired") != null || promoted.isCancelled())
            throw new AssertionError("expiration changed ownership");
        var replacement = cache.request("expired", c -> 19);
        while (!queue.isEmpty()) queue.remove().run();
        if (cache.claim("expired") != replacement || cache.claim("promoted") != promoted)
            throw new AssertionError("late cleanup removed active task");
        predictions.update(() -> java.util.Set.of("closed"));
        cache.close();
        predictions.close();
        drain.run();
        if (cache.contains("closed")) throw new AssertionError("prediction ran after close");
    }

    private static void verifyProfiles() {
        // Odd midpoint rounding changes across zero. A named connector can be at either end.
        for (int sign : new int[] {-1, 1}) {
            int a = sign * 11, b = sign * 170;
            var box = new net.minecraft.world.level.levelgen.structure.BoundingBox(
                    Math.min(a, b), 0, -3, Math.max(a, b), 5, 4);
            var plain = RootBounds.Companion.of(box, false);
            var named = RootBounds.Companion.of(box, true);
            if (plain.getExtent() != 170 || plain.getOffset() != 91 ||
                    named.getExtent() != 159 || named.getOffset() != 80) throw new AssertionError("root bounds");
            for (int origin : new int[] {-1600, 0, 1600}) {
                for (int anchor : new int[] {0, a, b}) {
                    int center = (2 * origin + a + b - 2 * anchor) / 2;
                    var profile = new StructureProfile(24, 256, anchor == 0 ? plain : named, 12, false);
                    for (int edge : new int[] {center - 268, center + 268}) {
                        if (Math.abs((edge >> 4) - (origin >> 4)) > profile.getRadius())
                            throw new AssertionError("missed remote chunk");
                    }
                }
            }
        }
        var root = new RootBounds(0, 0);
        if (new StructureProfile(7, 116, root, 12, false).getRadius() != 8 ||
                new StructureProfile(7, 117, root, 12, false).getRadius() != 9 ||
                new StructureProfile(7, 80, new RootBounds(200, 100), 0, false).getRadius() != 13)
            throw new AssertionError("chunk radius");
    }

    @Override public void onPreLaunch() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        verifySharing();
        verifyPromotionFailure();
        verifyDispatch();
        verifyPredictions();
        verifyProfiles();
        if (RangeTrial.ENABLED) {
            int worlds = RangeTrial.MODES.size();
            for (int i = 1; i <= worlds; i++) runWorld(i, worlds);
            System.out.println("ASP_RANGE_OK");
            return;
        }
        if (MansionTrial.ENABLED) {
            int worlds = LocalMansions.ENABLED ? LocalMansions.Mode.values().length : 3;
            if (DemandTrial.ENABLED) worlds = 4;
            for (int i = 1; i <= worlds; i++) runWorld(i, worlds);
            System.out.println("ASP_MANSION_OK");
            return;
        }
        if (RecoveryTrial.ENABLED) {
            var modes = RecoveryTrial.modes();
            for (int i = 1; i <= modes.length; i++) runWorld(i, modes.length);
            System.out.println("ASP_RECOVERY_OK");
            return;
        }
        int worlds = Integer.getInteger("asp.routeWorlds",
                Integer.getInteger("asp.entityWorlds", Route.NOISE ? 2 : 1));
        if (RemoteTrial.ENABLED) worlds = 4;
        for (int round = 1; round <= worlds; round++) runWorld(round, worlds);
    }

    private static void runWorld(int round, int worlds) {
        try {
            var directory = Files.createTempDirectory(Path.of("."), "test-");
            try (var access = LevelStorageSource.createDefault(directory).createAccess("world")) {
                var pack = access.getLevelPath(net.minecraft.world.level.storage.LevelResource.DATAPACK_DIR).resolve("extended");
                var structure = pack.resolve("data/minecraft/worldgen/structure/village_plains.json");
                Files.createDirectories(structure.getParent());
                Files.writeString(pack.resolve("pack.mcmeta"), """
                    {"pack":{"pack_format":48,"description":"test"}}
                    """);
                if (MansionTrial.ENABLED) MansionTrial.prepare(round, access.getLevelPath(net.minecraft.world.level.storage.LevelResource.ROOT));
                if (DemandTrial.ENABLED) DemandTrial.pack(pack);
                if (!CandidateSurvey.ENABLED && !MansionTrial.ENABLED && !RangeTrial.ENABLED && !Route.RANGE) {
                    try (var input = Probe.class.getResourceAsStream("/village.json")) { Files.copy(input, structure); }
                    // The flat preset only includes villages and strongholds. Use the latter as a small Jigsaw set.
                    Files.writeString(structure.resolveSibling("small.json"), Files.readString(structure)
                            .replace("256", "48").replace("24", "2"));
                    var smallSet = structure.getParent().resolveSibling("structure_set").resolve("strongholds.json");
                    Files.createDirectories(smallSet.getParent());
                    Files.writeString(smallSet, """
                            {"structures":[{"structure":"minecraft:small","weight":1}],
                             "placement":{"type":"minecraft:random_spread","spacing":128,"separation":8,"salt":745}}
                            """);
                    if (Route.ENABLED) Files.writeString(smallSet, Files.readString(smallSet).replace("128", "16"));
                    if (ExpiryTrial.ENABLED || Route.NOISE) Files.writeString(structure, Files.readString(structure)
                            .replace("256", System.getProperty("asp.villageDistance", "512"))
                            .replace("24", System.getProperty("asp.villageDepth", "48")));
                    if (RecoveryTrial.ENABLED) RecoveryTrial.prepare(RecoveryTrial.modes()[round - 1],
                            access.getLevelPath(net.minecraft.world.level.storage.LevelResource.ROOT), structure, smallSet);
                }
                var dummy = new TestFunction("asp", "asp", "empty", 60, 0L, true, h -> h.succeed());
                try (var server = GameTestServer.create(Thread.currentThread(), access,
                        ServerPacksSource.createPackRepository(access), List.of(dummy), new BlockPos(0, 80, 0))) {
                    server.initServer();
                    var level = server.overworld();
                    if (RangeTrial.ENABLED) {
                        RangeTrial.run(level, round);
                        return;
                    }
                    if (MansionTrial.ENABLED) {
                        MansionTrial.run(level);
                        return;
                    }
                    if (CandidateSurvey.ENABLED) {
                        CandidateSurvey.run(server);
                        return;
                    }
                    if (RemoteTrial.ENABLED) {
                        RemoteTrial.run(level, round);
                        return;
                    }
                    if (RecoveryTrial.ENABLED) {
                        RecoveryTrial.verify(RecoveryTrial.modes()[round - 1], level);
                        return;
                    }
                    if (ExpiryTrial.ENABLED) {
                        ExpiryTrial.run(level);
                        return;
                    }
                    LimitChecks.verify(level);
                    if (Route.ENABLED) {
                        System.out.printf("ASP_WORLD round=%d seed=%d dir=%s%n", round, level.getSeed(), directory);
                        Route.run(level, round, worlds);
                        return;
                    }
                    var state = level.getChunkSource().getGeneratorState();
                    var small = state.possibleStructureSets().stream().filter(s ->
                            s.unwrapKey().orElseThrow().location().getPath().equals("strongholds")).findFirst().orElseThrow().value();
                    var smallPos = ((RandomSpreadStructurePlacement) small.placement()).getPotentialStructureChunk(level.getSeed(), -1024, 0);
                    var blank = level.getChunk(smallPos.x, smallPos.z, ChunkStatus.EMPTY);
                    var local = small.structures().getFirst().structure().value();
                    if (((PlanOwner) level).aspPlans().previewStarts(blank).join().stream()
                            .anyMatch(start -> start.isValid() && start.getStructure() == local))
                        throw new AssertionError("ASP planned a vanilla-range start");
                    var vanilla = level.getChunk(smallPos.x, smallPos.z, ChunkStatus.STRUCTURE_STARTS).getStartForStructure(local);
                    if (vanilla == null || !vanilla.isValid()) throw new AssertionError("missing vanilla start");
                    System.out.println("ASP_VANILLA_OK " + smallPos);
                    PredictionChecks.verifyLocal(level, small, local);
                    var villages = state.possibleStructureSets().stream().filter(s ->
                            s.unwrapKey().orElseThrow().location().getPath().equals("villages")).findFirst().orElseThrow();
                    var placement = (RandomSpreadStructurePlacement) villages.value().placement();
                    System.out.println("ASP_GENERATE " + server.getWorldData().worldGenOptions().generateStructures());
                    for (var e : villages.value().structures()) {
                        var range = (JigsawStructureAccess) e.structure().value();
                        if (e.structure().unwrapKey().orElseThrow().location().getPath().equals("village_plains")) {
                            var profile = StructureProfile.Companion.analyze(level, e.structure().value(), range);
                            if (profile.getDepth() != 24 || profile.getDistance() != 256 || profile.getMargin() != 12
                                    || profile.getRoot().getExtent() <= 0 || profile.getRadius() <= 16)
                                throw new AssertionError("datapack profile " + profile);
                        }
                        System.out.println("ASP_RANGE " + e.structure().unwrapKey() + " " + ((JigsawStructureAccess) e.structure().value()).aspDistance());
                    }
                    PredictionChecks.verify(level, villages.unwrapKey().orElseThrow().location(), placement);
                    CancellationChecks.verify(level, placement.getPotentialStructureChunk(level.getSeed(), 10 * placement.spacing(), 0));
                    for (int i = 10; i < 30; i++) {
                        var origin = placement.getPotentialStructureChunk(0, i * placement.spacing(), 0);
                        var target = new ChunkPos(origin.x + 10, origin.z);
                        if (i == 10) {
                            var planner = ((PlanOwner) level).aspPlans();
                            var id = villages.unwrapKey().orElseThrow().location();
                            planner.predict(java.util.Set.of(new ChunkPos(origin.x + 24, origin.z)));
                            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
                            while (!planner.isReady(id, origin)) {
                                if (System.nanoTime() >= deadline) throw new AssertionError("prediction timeout");
                                Thread.sleep(10);
                            }
                        }
                        delayed = target;
                        checked = false;
                        var edge = level.getChunk(target.x, target.z, ChunkStatus.STRUCTURE_REFERENCES);
                        if (!checked) throw new AssertionError("reference stage escaped delayed plan");
                        delayed = null; // the separate disk restore below runs after publication
                        var view = ((LocalView) edge).aspStarts();
                        var match = view.stream().filter(s -> s.getChunkPos().equals(origin)).findFirst();
                        if (match.isEmpty()) continue;
                        var start = match.get();
                        if (i == 10) {
                            var gen = level.getChunkSource().getGenerator();
                            var village = start.getStructure();
                            var direct = village.generate(level.registryAccess(), gen, gen.getBiomeSource(),
                                    state.randomState(), server.getStructureManager(), level.getSeed(), origin, 0, level,
                                    village.biomes()::contains);
                            var ctx = net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext.fromLevel(level);
                            if (!start.createTag(ctx, origin).equals(direct.createTag(ctx, origin)))
                                throw new AssertionError("predicted layout differs from direct generation");
                            System.out.println("ASP_PREDICTION_OK " + origin);
                        }
                        verifyIndex(start);
                        System.out.println("ASP_EDGE " + target + " origin=" + origin + " pieces=" + start.getPieces().size());
                        try (var restored = new WorldPlans(level)) {
                            var copy = restored.restoreView(edge).join().stream().filter(s -> s.getChunkPos().equals(origin)).findFirst().orElseThrow();
                            if (copy.getPieces().size() != start.getPieces().size()) throw new AssertionError("reload");
                            verifyIndex(copy);
                        }
                        if (level.getChunkSource().getChunk(origin.x, origin.z, ChunkStatus.STRUCTURE_STARTS, false) != null)
                            throw new AssertionError("origin loaded during discovery");
                        var generated = level.getChunk(target.x, target.z, ChunkStatus.FEATURES);
                        long villageBlocks = BlockPos.betweenClosedStream(target.getMinBlockX(), level.getMinBuildHeight(), target.getMinBlockZ(),
                                target.getMaxBlockX(), level.getMinBuildHeight() + 64, target.getMaxBlockZ())
                            .map(generated::getBlockState)
                            .filter(b -> b.is(net.minecraft.world.level.block.Blocks.DIRT_PATH)
                                || b.is(net.minecraft.world.level.block.Blocks.OAK_PLANKS)
                                || b.is(net.minecraft.world.level.block.Blocks.COBBLESTONE))
                            .count();
                        System.out.println("ASP_BLOCKS " + villageBlocks);
                        if (villageBlocks == 0) continue;
                        QueryChecks.verify(level, generated, start);
                        var center = level.getChunk(origin.x, origin.z, ChunkStatus.STRUCTURE_STARTS);
                        if (center.getStartForStructure(start.getStructure()) != start) throw new AssertionError("plan reuse");
                        System.out.println("ASP_WORLDGEN_OK");
                        return;
                    }
                    throw new AssertionError("no remote village");
                }
            }
        } catch (Exception exception) { throw new RuntimeException(exception); }
    }
}
