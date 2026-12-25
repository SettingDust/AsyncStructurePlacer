package test;

import java.nio.file.*;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import settingdust.async_structure_placer.*;

public final class DemandTrial {
    public static final boolean ENABLED = Boolean.getBoolean("asp.demandTrial");
    private static final ChunkPos POS = new ChunkPos(346, 5);
    private static final ResourceLocation SET = ResourceLocation.withDefaultNamespace("villages");
    private static final ChunkPos OUTSIDE = new ChunkPos(POS.x + 8, POS.z);
    private static volatile DemandTrial active;
    private static CompoundTag baseline;

    private final Structure reject, fallback, control;
    private final StringBuffer attempts = new StringBuffer();
    private volatile OriginFilter prepared;
    private final Set<ResourceLocation> expected;

    private DemandTrial(ServerLevel level, int round) {
        expected = round == 4 ? Set.of(SET) : Set.of();
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        reject = registry.get(ResourceLocation.withDefaultNamespace("reject"));
        fallback = registry.get(ResourceLocation.withDefaultNamespace("small"));
        control = registry.get(ResourceLocation.withDefaultNamespace("control_mine"));
    }

    // Flat worlds expose villages and strongholds. Give both sets the same placement.
    static void pack(Path small, Path strongholds, int round) throws Exception {
        var template = Files.readString(small);
        Files.writeString(small.resolveSibling("reject.json"), template.replace("minecraft:plains", "minecraft:the_end"));
        if (round > 2) {
            var invalid = com.google.gson.JsonParser.parseString(template).getAsJsonObject();
            invalid.addProperty("size", 0);
            Files.writeString(small, invalid.toString());
        }
        Files.writeString(small.resolveSibling("control_mine.json"), """
                {"type":"minecraft:mineshaft","biomes":"minecraft:plains","mineshaft_type":"normal",
                 "spawn_overrides":{},"step":"underground_structures"}
                """);
        var set = """
                {"placement":{"type":"minecraft:random_spread","salt":10387312,"spacing":34,"separation":8},
                 "structures":[%s]}
                """;
        Files.writeString(strongholds, set.formatted("""
                {"structure":"minecraft:control_mine","weight":1}
                """));
        Files.writeString(strongholds.resolveSibling("villages.json"), set.formatted("""
                {"structure":"minecraft:reject","weight":7},{"structure":"minecraft:small","weight":1}
                """));
    }

    public static <T> CompletableFuture<T> observeStarts(ChunkAccess chunk, CompletableFuture<T> future) {
        var trial = active;
        if (trial == null || !POS.equals(chunk.getPos())) return future;
        return future.thenApply(result -> {
            var filter = (OriginFilter) chunk;
            if (!filter.aspBlockedSets().isEmpty()) throw new AssertionError("filter before publication");
            trial.prepared = filter;
            return result;
        });
    }

    public static void observe(Structure structure, ChunkPos pos, boolean planning) {
        var trial = active;
        if (trial == null) return;
        if (OUTSIDE.equals(pos) && (structure == trial.reject || structure == trial.fallback || structure == trial.control))
            throw new AssertionError("generation outside placement");
        if (!POS.equals(pos)) return;
        if (structure == trial.reject) trial.attempts.append(planning ? "R" : "r");
        if (structure == trial.fallback) trial.attempts.append(planning ? "F" : "f");
        if (structure == trial.control) {
            if (planning || trial.prepared == null || !trial.prepared.aspBlockedSets().equals(trial.expected))
                throw new AssertionError("wrong filter during vanilla generation");
            trial.attempts.append("c");
        }
    }

    static void run(ServerLevel level, int round) throws Exception {
        var trial = new DemandTrial(level, round);
        active = trial;
        try { trial.check(level, round); } finally { active = null; }
    }

    private void check(ServerLevel level, int round) throws Exception {
        boolean predicted = round % 2 == 0, valid = round <= 2;
        var plans = ((PlanOwner) level).aspPlans();
        var layouts = PredictionChecks.layouts(level);
        if (predicted) {
            plans.predict(Set.of(POS));
            FallbackOwners.await(() -> plans.isReady(SET, POS), "prediction not ready");
            plans.predict(Set.of());
            if (!attempts.toString().equals("RF")) throw new AssertionError("prediction order " + attempts);
        }
        if (level.getChunkSource().getChunk(POS.x, POS.z, ChunkStatus.STRUCTURE_STARTS, false) != null)
            throw new AssertionError("warm origin");
        var chunk = level.getChunk(POS.x, POS.z, ChunkStatus.STRUCTURE_STARTS);
        var start = chunk.getStartForStructure(fallback);
        var mine = chunk.getStartForStructure(control);
        var order = attempts.toString();
        if (prepared != chunk || !prepared.aspBlockedSets().equals(expected)
                || !(predicted ? order.equals("RFc") : order.equals("rfc") || order.equals("crf"))
                || mine == null || !mine.isValid() || chunk.getStartForStructure(reject) != null
                || (valid ? start == null || !start.isValid() : start != null))
            throw new AssertionError("round=" + round + " order=" + order + " blocked=" + ((OriginFilter) chunk).aspBlockedSets());
        if (valid) {
            var tag = start.createTag(StructurePieceSerializationContext.fromLevel(level), POS);
            if (!predicted) baseline = tag;
            else if (!tag.equals(baseline)) throw new AssertionError("weighted fallback layout");
        }
        var outside = level.getChunk(OUTSIDE.x, OUTSIDE.z, ChunkStatus.STRUCTURE_STARTS);
        if (!((OriginFilter) outside).aspBlockedSets().isEmpty() || !outside.getAllStarts().isEmpty())
            throw new AssertionError("non-candidate filtered or populated");
        if (!layouts.equals(PredictionChecks.layouts(level))) throw new AssertionError("local layout persisted");
        System.out.println("ASP_DEMAND_OK round=" + round + " order=" + order + " blocked=" + expected);
    }
}
