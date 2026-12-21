package test;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.storage.LevelResource;
import settingdust.async_structure_placer.WorldPlans;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;

final class PredictionChecks {
    private static List<java.nio.file.Path> layouts(ServerLevel level) throws java.io.IOException {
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
        var predicted = planner.prepareStarts(blank).join().stream()
                .filter(s -> s.isValid() && s.getStructure() == local).findFirst().orElseThrow();
        var actual = level.getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS).getStartForStructure(local);
        if (actual != predicted) throw new AssertionError("local prediction regenerated");
        if (!layouts(level).equals(baseline)) throw new AssertionError("local layout persisted");
        System.out.println("ASP_LOCAL_REUSE_OK distance=40 origin=" + pos);
    }

    static void verify(ServerLevel level, ResourceLocation id, RandomSpreadStructurePlacement placement) throws Exception {
        var players = new LinkedHashSet<ChunkPos>();
        var baseline = layouts(level); // Server initialization may already have committed spawn layouts.
        try (var planner = new WorldPlans(level)) {
            // Time the real selection path without layout work or a server tick in the sample.
            var select = WorldPlans.class.getDeclaredMethod("targets", Set.class);
            select.setAccessible(true);
            for (int count : new int[]{1, 4, 16, 64}) {
                while (players.size() < count) {
                    int i = players.size();
                    var pos = placement.getPotentialStructureChunk(level.getSeed(), (100 + 10 * i) * placement.spacing(), 0);
                    players.add(pos);
                }
                var times = new long[100];
                int selected = 0;
                for (int i = -10; i < times.length; i++) {
                    long begin = System.nanoTime();
                    var queue = (Set<?>) select.invoke(planner, players);
                    if (i >= 0) times[i] = System.nanoTime() - begin;
                    selected = queue.size();
                    if (selected > 64 || selected < count) throw new AssertionError("budget: " + selected);
                    if (i == 0) {
                        var first = new HashSet<ChunkPos>();
                        for (var key : queue) {
                            var get = key.getClass().getDeclaredMethod("getPos");
                            get.setAccessible(true);
                            first.add((ChunkPos) get.invoke(key));
                            if (first.size() == count) break;
                        }
                        if (!first.equals(players)) throw new AssertionError("unfair first round: " + first);
                    }
                }
                Arrays.sort(times);
                System.out.printf(Locale.ROOT, "ASP_SCHEDULE players=%d targets=%d medianUs=%.1f p95Us=%.1f%n",
                        count, selected, times[49] / 1000., times[94] / 1000.);
            }
            var nearby = new LinkedHashSet<>(players.stream().limit(4).toList());
            var first = nearby.iterator().next();
            nearby.add(new ChunkPos(first.x + 1, first.z));
            var selected = (Set<?>) select.invoke(planner, nearby);
            if (selected.size() > 64) throw new AssertionError("overlap budget");
            nearby.remove(new ChunkPos(first.x + 1, first.z));
            long begin = System.nanoTime();
            planner.predict(nearby);
            while (!nearby.stream().allMatch(pos -> planner.isReady(id, pos))) {
                if (System.nanoTime() - begin > TimeUnit.SECONDS.toNanos(60)) throw new AssertionError("four layouts timeout");
                Thread.sleep(5);
            }
            long elapsed = System.nanoTime() - begin;
            planner.invalidatePredictions();
            for (var p : nearby) {
                if (planner.isReady(id, p)) throw new AssertionError("stale prediction");
                if (level.getChunkSource().getChunk(p.x, p.z, ChunkStatus.STRUCTURE_STARTS, false) != null)
                    throw new AssertionError("loaded origin " + p);
            }
            if (!layouts(level).equals(baseline)) throw new AssertionError("speculation persisted");
            System.out.printf(Locale.ROOT, "ASP_MULTI_OK players=4 readyMs=%.1f%n", elapsed / 1e6);
        }
    }
}
