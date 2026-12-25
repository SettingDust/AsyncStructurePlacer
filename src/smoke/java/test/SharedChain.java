package test;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import settingdust.async_structure_placer.LocalView;

final class SharedChain {
    private static final ChunkPos ORIGIN = new ChunkPos(346, 5);
    private static final ChunkPos TARGET = new ChunkPos(345, 20);

    static void pack(Path structure, Path smallSet, int round) throws IOException {
        if (round != 11 && round != 12) return;
        Files.copy(structure.resolveSibling("small.json"), structure.resolveSibling("bridge.json"));
        // A installs small (X), so B skips bridge (Z) and C can install village_plains (Y).
        // Seed 0 picks the first equal-weight entry in both B and C at ORIGIN.
        var set = """
                {"placement":{"type":"minecraft:random_spread","spacing":34,"separation":8,"salt":10387312},
                 "structures":[%s]}
                """;
        var entry = """
                {"structure":"minecraft:%s","weight":1}
                """;
        var x = entry.formatted("small");
        var z = entry.formatted("bridge");
        var y = entry.formatted("village_plains");
        Files.writeString(smallSet, set.formatted(x));
        Files.writeString(smallSet.resolveSibling("chain.json"), set.formatted(z + "," + x));
        Files.writeString(smallSet.resolveSibling("villages.json"), set.formatted(y + "," + z));

        // Keep vanilla flat terrain and dimensions, but expose all three sets in order.
        var preset = smallSet.getParent().resolveSibling("world_preset").resolve("flat.json");
        Files.createDirectories(preset.getParent());
        try (var reader = new InputStreamReader(SharedChain.class.getResourceAsStream(
                "/data/minecraft/worldgen/world_preset/flat.json"), StandardCharsets.UTF_8)) {
            var flat = JsonParser.parseReader(reader).getAsJsonObject();
            flat.getAsJsonObject("dimensions").getAsJsonObject("minecraft:overworld").getAsJsonObject("generator")
                    .getAsJsonObject("settings").add("structure_overrides", JsonParser.parseString("""
                            ["minecraft:strongholds","minecraft:chain","minecraft:villages"]
                            """));
            Files.writeString(preset, flat.toString());
        }
    }

    private static ProtoChunk vanilla(ServerLevel level, ChunkGeneratorStructureState state) {
        var chunk = new ProtoChunk(ORIGIN, UpgradeData.EMPTY, level, level.registryAccess().registryOrThrow(Registries.BIOME), null);
        level.getChunkSource().getGenerator().createStructures(level.registryAccess(), state, level.structureManager(),
                chunk, level.getStructureManager());
        return chunk;
    }

    static void run(ServerLevel level, int round) {
        var source = level.getChunkSource();
        var state = source.getGeneratorState();
        var sets = state.possibleStructureSets();
        var order = sets.stream().map(h -> h.unwrapKey().orElseThrow().location().getPath()).toList();
        if (level.getSeed() != 0 || !order.equals(List.of("strongholds", "chain", "villages")))
            throw new AssertionError("shared chain fixture " + order);
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        var x = registry.get(ResourceLocation.withDefaultNamespace("small"));
        var z = registry.get(ResourceLocation.withDefaultNamespace("bridge"));
        var y = registry.get(ResourceLocation.withDefaultNamespace("village_plains"));
        var isolated = ChunkGeneratorStructureState.createForFlat(source.randomState(), level.getSeed(),
                source.getGenerator().getBiomeSource(), java.util.stream.Stream.of(sets.get(1)));
        if (!vanilla(level, isolated).getAllStarts().keySet().equals(Set.of(z)))
            throw new AssertionError("isolated B did not choose Z");
        var expected = vanilla(level, state).getAllStarts();
        if (!expected.keySet().equals(Set.of(x, y))) throw new AssertionError("vanilla chain " + expected.keySet());
        if (source.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.EMPTY, false) != null) throw new AssertionError("warm origin");

        boolean first = round == 11;
        var early = first ? level.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.STRUCTURE_STARTS) : null;
        var edge = level.getChunk(TARGET.x, TARGET.z, ChunkStatus.STRUCTURE_REFERENCES);
        var remote = ((LocalView) edge).aspStarts().stream().filter(s -> ORIGIN.equals(s.getChunkPos())).toList();
        var context = StructurePieceSerializationContext.fromLevel(level);
        if (remote.size() != 1 || remote.getFirst().getStructure() != y
                || !remote.getFirst().createTag(context, ORIGIN).equals(expected.get(y).createTag(context, ORIGIN)))
            throw new AssertionError("shared chain remote layout " + remote);
        var placed = level.getChunk(TARGET.x, TARGET.z, ChunkStatus.FEATURES);
        var query = level.structureManager().startsForStructure(TARGET, s -> s == y).stream()
                .filter(s -> ORIGIN.equals(s.getChunkPos())).toList();
        if (!query.equals(remote) || edge.getReferencesForStructure(y).contains(ORIGIN.toLong()))
            throw new AssertionError("shared chain query " + query);
        long markers = BlockPos.betweenClosedStream(TARGET.getMinBlockX(), level.getMinBuildHeight(), TARGET.getMinBlockZ(),
                TARGET.getMaxBlockX(), level.getMaxBuildHeight() - 1, TARGET.getMaxBlockZ()).map(placed::getBlockState)
                .filter(b -> b.is(Blocks.DIRT_PATH) || b.is(Blocks.COBBLESTONE) || b.is(Blocks.OAK_PLANKS)).count();
        if (markers != 133) throw new AssertionError("shared chain markers " + markers);
        if (!first && source.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.EMPTY, false) != null)
            throw new AssertionError("remote query or placement loaded origin");

        var actual = (first ? early : level.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.STRUCTURE_STARTS)).getAllStarts();
        if (!actual.keySet().equals(expected.keySet()) || actual.get(y) != remote.getFirst())
            throw new AssertionError("shared chain starts " + actual.keySet());
        expected.forEach((structure, start) -> {
            if (!start.createTag(context, ORIGIN).equals(actual.get(structure).createTag(context, ORIGIN)))
                throw new AssertionError("shared chain NBT " + registry.getKey(structure));
        });
        System.out.printf("ASP_SHARED_CHAIN_OK originFirst=%s starts=%d query=%d markers=%d%n",
                first, actual.size(), query.size(), markers);
    }
}
