package test;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import settingdust.async_structure_placer.PlanOwner;

final class MixedNoise {
    private static final ChunkPos ORIGIN = new ChunkPos(346, 5);
    private static final ResourceLocation SET = ResourceLocation.withDefaultNamespace("villages");

    static void pack(Path structure, Path smallSet) throws IOException {
        var village = JsonParser.parseString(Files.readString(structure.resolveSibling("small.json"))).getAsJsonObject();
        village.addProperty("biomes", "#minecraft:is_overworld");
        Files.writeString(structure, village.toString());
        Files.writeString(structure.resolveSibling("island_hut.json"), """
                {"type":"minecraft:swamp_hut","biomes":"minecraft:mushroom_fields",
                 "spawn_overrides":{},"step":"surface_structures"}
                """);
        // Seed 0 draws 3 of 8 at ORIGIN, so vanilla tries the hut first.
        Files.writeString(smallSet.resolveSibling("villages.json"), """
                {"placement":{"type":"minecraft:random_spread","spacing":34,"separation":8,"salt":10387312},
                 "structures":[{"structure":"minecraft:island_hut","weight":7},{"structure":"minecraft:village_plains","weight":1}]}
                """);
    }

    static void run(ServerLevel level) throws InterruptedException {
        var source = level.getChunkSource();
        var generator = source.getGenerator();
        var biomes = generator.getBiomeSource();
        var state = source.getGeneratorState();
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        var hut = registry.get(ResourceLocation.withDefaultNamespace("island_hut"));
        var village = registry.get(ResourceLocation.withDefaultNamespace("village_plains"));
        if (level.getSeed() != 0 || biomes.possibleBiomes().stream().noneMatch(hut.biomes()::contains))
            throw new AssertionError("mixed noise fixture must allow the hut somewhere in the overworld");
        var input = new Structure.GenerationContext(level.registryAccess(), generator, biomes, state.randomState(),
                level.getStructureManager(), level.getSeed(), ORIGIN, level, hut.biomes()::contains);
        if (hut.findValidGenerationPoint(input).isPresent())
            throw new AssertionError("hut accepted at " + ORIGIN);

        var vanilla = new ProtoChunk(ORIGIN, UpgradeData.EMPTY, level, level.registryAccess().registryOrThrow(Registries.BIOME), null);
        generator.createStructures(level.registryAccess(), state, level.structureManager(), vanilla, level.getStructureManager());
        var expected = vanilla.getAllStarts();
        if (!expected.containsKey(village) || expected.containsKey(hut))
            throw new AssertionError("mixed noise vanilla starts " + expected.keySet());

        var plans = ((PlanOwner) level).aspPlans();
        plans.predict(Set.of(ORIGIN));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        while (!plans.isReady(SET, ORIGIN)) {
            if (System.nanoTime() >= deadline) throw new AssertionError("mixed noise prediction timeout at " + ORIGIN);
            Thread.sleep(10);
        }
        plans.predict(Set.of());
        if (source.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.EMPTY, false) != null)
            throw new AssertionError("mixed noise prediction loaded origin");
        var blank = level.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.EMPTY);
        var predicted = PredictionChecks.starts(plans, blank).stream()
                .filter(start -> start.isValid() && start.getStructure() == village).findFirst()
                .orElseThrow(() -> new AssertionError("missing mixed noise village prediction"));
        var actual = level.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.STRUCTURE_STARTS).getAllStarts();
        if (actual.get(village) != predicted || !actual.keySet().equals(expected.keySet()))
            throw new AssertionError("mixed noise prediction not reused or unexpected starts " + actual.keySet());
        var context = StructurePieceSerializationContext.fromLevel(level);
        expected.forEach((structure, start) -> {
            if (!start.createTag(context, ORIGIN).equals(actual.get(structure).createTag(context, ORIGIN)))
                throw new AssertionError("mixed noise NBT " + registry.getKey(structure));
        });
        System.out.println("ASP_MIX_NOISE_OK origin=" + ORIGIN + " starts=" + actual.keySet().stream().map(registry::getKey).toList());
    }
}
