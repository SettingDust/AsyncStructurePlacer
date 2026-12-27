package test;

import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.placement.*;
import settingdust.async_structure_placer.CandidateOrigins;
import settingdust.async_structure_placer.PredictionTargets;
import settingdust.async_structure_placer.StructureCatalog;
import settingdust.async_structure_placer.StructureSelector;
import com.mojang.datafixers.util.Either;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.Pools;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.pools.*;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.*;
import settingdust.async_structure_placer.JigsawStructureAccess;
import settingdust.async_structure_placer.RangeDiagnostics;
import settingdust.async_structure_placer.RangeConfidence;
import settingdust.async_structure_placer.RootBounds;
import settingdust.async_structure_placer.StructureProfile;

/** Compare candidate enumeration with vanilla, including negative cells and non-grid placements. */
final class CandidateSurvey {
    static final boolean ENABLED = Boolean.getBoolean("asp.candidateSurvey");

    static void run(MinecraftServer server) {
        int dimensions = 0;
        for (var level : server.getAllLevels()) {
            dimensions++;
            var state = level.getChunkSource().getGeneratorState();
            var candidates = new CandidateOrigins(state);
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
        checkIsolation(server.overworld());
        System.out.println("ASP_SURVEY_OK");
    }

    private static StructureProfile checkRoots(net.minecraft.server.level.ServerLevel level) {
        var projection = StructureTemplatePool.Projection.RIGID;
        var custom = new SinglePoolElement(Either.right(new StructureTemplate()),
                Holder.direct(new StructureProcessorList(List.of())), projection, Optional.empty()) {
            @Override public BoundingBox getBoundingBox(StructureTemplateManager manager, BlockPos pos, Rotation rotation) {
                return new BoundingBox(0, 0, 0, 4, 4, 4);
            }
        };
        var composite = new ListPoolElement(List.of(custom), projection);
        var direct = profile(level, custom);
        var nested = profile(level, composite);
        if (!direct.getEstimated() || !nested.getEstimated() || direct.getRoot().getExtent() != 48
                || nested.getRoot().getExtent() != 4) throw new AssertionError(List.of(direct, nested));
        return nested;
    }

    private static StructureProfile profile(net.minecraft.server.level.ServerLevel level, StructurePoolElement element) {
        var fallback = level.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL).getHolderOrThrow(Pools.EMPTY);
        var pool = new StructureTemplatePool(fallback, List.of(Pair.of(element, 1)));
        var village = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                .get(net.minecraft.resources.ResourceLocation.withDefaultNamespace("village_plains"));
        var settings = new Structure.StructureSettings(village.biomes());
        Structure structure = new JigsawStructure(settings, Holder.direct(pool), 1,
                ((JigsawStructureAccess) village).aspStartHeight(), false);
        return StructureProfile.Companion.analyze(level, structure, (JigsawStructureAccess) structure);
    }

    private static void checkDiagnostics(net.minecraft.server.level.ServerLevel level, StructureCatalog.Group healthy) {
        var messages = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        var id = healthy.getId();
        var dimension = level.dimension().location();
        var warnings = new RangeDiagnostics(dimension, (message, error) -> messages.add(message));
        var root = new RootBounds(0, 0);
        var known = new StructureProfile(24, 256, root, 12, false);
        var estimate = checkRoots(level);
        var group = new StructureCatalog.Group(id, healthy.getSet(), healthy.getPlacement(), List.of(known, estimate), true, warnings);
        var saved = new StructureCatalog.Group(id, healthy.getSet(), null, List.of(), false, warnings);
        if (group.getConfidence() != RangeConfidence.ESTIMATED || group.getRadius() != 17
                || saved.getConfidence() != RangeConfidence.UNKNOWN || saved.getRequiresExtendedReferences()
                || new StructureCatalog.Group(id, healthy.getSet(), healthy.getPlacement(), List.of(known), true, warnings)
                    .getConfidence() != RangeConfidence.KNOWN) throw new AssertionError("range confidence");
        java.util.stream.IntStream.range(0, 64).parallel().forEach(i -> group.unresolved());
        if (messages.size() != 1 || !messages.peek().contains("dimension=" + dimension + " set=" + id + " reason=UNRESOLVED")
                || !messages.peek().contains("radiusChunks=17")) throw new AssertionError(messages);
        for (int i = 0; i < 2; i++) warnings.warn(id.toString(), RangeDiagnostics.Reason.ANALYSIS_FAILED, null, null);
        warnings.warn("test:other", RangeDiagnostics.Reason.UNRESOLVED, 17, null);
        new RangeDiagnostics(dimension, (message, error) -> messages.add(message))
                .warn(id.toString(), RangeDiagnostics.Reason.UNRESOLVED, 17, null);
        if (messages.size() != 4) throw new AssertionError(messages);
        System.out.println("ASP_DIAGNOSTICS_OK");
    }

    private static void checkIsolation(net.minecraft.server.level.ServerLevel level) {
        var groups = new StructureCatalog(level, new StructureSelector(level)).getPredicted();
        var policy = new PredictionTargets(new CandidateOrigins(level.getChunkSource().getGeneratorState()),
                level.dimension().location());
        if (groups.containsKey(net.minecraft.resources.ResourceLocation.withDefaultNamespace("woodland_mansions")))
            throw new AssertionError("mansion prediction");
        var healthy = groups.values().iterator().next();
        checkDiagnostics(level, healthy);
        var players = Set.of(new ChunkPos(-3, 7));
        var expected = List.copyOf(policy.select(players, List.of(healthy)));
        if (expected.isEmpty()) throw new AssertionError("empty control");
        int[] checks = {0};
        var broken = new RandomSpreadStructurePlacement(16, 4, RandomSpreadType.LINEAR, 42) {
            RuntimeException failure = new IllegalStateException("injected placement failure");
            @Override protected boolean isPlacementChunk(net.minecraft.world.level.chunk.ChunkGeneratorStructureState s, int x, int z) {
                if (++checks[0] == 3) throw failure;
                return true;
            }
        };
        var failed = new StructureCatalog.Group(net.minecraft.resources.ResourceLocation.withDefaultNamespace("broken"),
                healthy.getSet(), broken, List.of(new StructureProfile(0, 0, new RootBounds(0, 0), 0, false)),
                true, new RangeDiagnostics(level.dimension().location(), (message, error) -> { throw new AssertionError(message); }));
        var actual = List.copyOf(policy.select(players, List.of(failed, healthy)));
        if (checks[0] != 3 || !actual.equals(expected)) throw new AssertionError("prediction isolation");
        checks[0] = 0;
        broken.failure = new java.util.concurrent.CancellationException();
        try {
            policy.select(players, List.of(healthy, failed));
            throw new AssertionError("swallowed cancellation");
        } catch (java.util.concurrent.CancellationException e) {
            if (e != broken.failure) throw e;
        }
    }
}
