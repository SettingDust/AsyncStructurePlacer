package test;

import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.placement.*;

/** Compare candidate enumeration with vanilla, including negative cells and non-grid placements. */
final class CandidateSurvey {
    static final boolean ENABLED = Boolean.getBoolean("asp.candidateSurvey");

    static void run(MinecraftServer server) {
        int dimensions = 0;
        for (var level : server.getAllLevels()) {
            dimensions++;
            var state = level.getChunkSource().getGeneratorState();
            var candidates = new settingdust.async_structure_placer.CandidateOrigins(state);
            int checked = 0;
            for (var holder : state.possibleStructureSets()) {
                var placement = holder.value().placement();
                checked++;
                var center = new ChunkPos(-3, 7);
                var expected = new ArrayList<ChunkPos>();
                for (int x = center.x - 40; x <= center.x + 40; x++)
                    for (int z = center.z - 40; z <= center.z + 40; z++)
                        if (placement.isStructureChunk(state, x, z)) expected.add(new ChunkPos(x, z));
                if (placement.getClass() == RandomSpreadStructurePlacement.class) {
                    int spacing = ((RandomSpreadStructurePlacement) placement).spacing();
                    expected.sort(Comparator.comparingInt((ChunkPos p) -> Math.floorDiv(p.x, spacing))
                            .thenComparingInt(p -> Math.floorDiv(p.z, spacing)));
                } else {
                    expected.sort(Comparator.comparingInt(center::getChessboardDistance));
                }
                var id = holder.unwrapKey().orElseThrow().location();
                int radius = 40;
                for (int min : new int[] {0, 9}) {
                    var actual = new ArrayList<ChunkPos>();
                    candidates.forEach(placement, center, radius, min, Integer.MAX_VALUE, (pos, distance) -> {
                        if (distance != center.getChessboardDistance(pos) || !candidates.contains(placement, pos))
                            throw new AssertionError(id + " invalid candidate " + pos);
                        actual.add(pos);
                        return kotlin.Unit.INSTANCE;
                    });
                    if (!actual.equals(expected.stream().filter(p -> center.getChessboardDistance(p) >= min).toList()))
                        throw new AssertionError(id + " candidate order or coverage " + min + ".." + radius);
                }
            }
            if (checked == 0) throw new AssertionError(level.dimension());
            int[] checks = {0};
            var custom = new RandomSpreadStructurePlacement(16, 4, RandomSpreadType.LINEAR, 42) {
                @Override protected boolean isPlacementChunk(net.minecraft.world.level.chunk.ChunkGeneratorStructureState s, int x, int z) {
                    checks[0]++;
                    return true;
                }
            };
            var center = new ChunkPos(-17, -2);
            for (int min : new int[] {0, 9}) {
                for (int budget : new int[] {0, 17, Integer.MAX_VALUE}) {
                    checks[0] = 0;
                    var seen = new HashSet<ChunkPos>();
                    candidates.forEach(custom, center, 12, min, budget, (pos, distance) -> {
                        if (distance != center.getChessboardDistance(pos) || distance < min || distance > 12
                                || (budget == 17 && distance > Math.max(2, min)) || !seen.add(pos))
                            throw new AssertionError("invalid custom candidate " + pos);
                        return kotlin.Unit.INSTANCE;
                    });
                    int expected = Math.min(budget, 25 * 25 - (min == 0 ? 0 : 17 * 17));
                    if (checks[0] != expected || seen.size() != expected) throw new AssertionError("custom coverage");
                }
            }
        }
        if (dimensions != 3) throw new AssertionError(dimensions);
        checkIsolation(((settingdust.async_structure_placer.PlanOwner) server.overworld()).aspPlans());
        System.out.println("ASP_SURVEY_OK");
    }

    private static void checkIsolation(Object plans) {
        try {
            var groups = (Map<?, ?>) Probe.read(plans, "getPredictedGroups");
            if (groups.containsKey(net.minecraft.resources.ResourceLocation.withDefaultNamespace("woodland_mansions")))
                throw new AssertionError("mansion prediction");
            var healthy = groups.values().iterator().next();
            var constructor = healthy.getClass().getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            var rank = plans.getClass().getDeclaredMethod("rankedTargets", ChunkPos.class, Collection.class);
            rank.setAccessible(true);
            var center = new ChunkPos(-3, 7);
            var expected = new ArrayList<>();
            ((Iterator<?>) rank.invoke(plans, center, List.of(healthy))).forEachRemaining(expected::add);
            if (expected.isEmpty()) throw new AssertionError("empty control");
            int[] checks = {0};
            var broken = new RandomSpreadStructurePlacement(16, 4, RandomSpreadType.LINEAR, 42) {
                RuntimeException failure = new IllegalStateException("injected placement failure");
                @Override protected boolean isPlacementChunk(net.minecraft.world.level.chunk.ChunkGeneratorStructureState s, int x, int z) {
                    if (++checks[0] == 3) throw failure;
                    return true;
                }
            };
            var failed = constructor.newInstance(net.minecraft.resources.ResourceLocation.withDefaultNamespace("broken"),
                    Probe.read(healthy, "getSet"), broken, List.of(), true);
            var actual = new ArrayList<>();
            ((Iterator<?>) rank.invoke(plans, center, List.of(failed, healthy))).forEachRemaining(actual::add);
            if (checks[0] != 3 || !actual.equals(expected)) throw new AssertionError("prediction isolation");
            checks[0] = 0;
            broken.failure = new java.util.concurrent.CancellationException();
            try {
                rank.invoke(plans, center, List.of(healthy, failed));
                throw new AssertionError("swallowed cancellation");
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() != broken.failure) throw e;
            }
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
}
