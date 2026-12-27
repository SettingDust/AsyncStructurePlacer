package test;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import settingdust.async_structure_placer.LocalView;

final class MixedSelection {
    private static final ChunkPos ORIGIN = new ChunkPos(346, 5);
    private static final ChunkPos TARGET = new ChunkPos(345, 20);

    static void pack(Path structure, Path smallSet, int round) throws IOException {
        boolean shared = round == 23 || round == 24 || round >= 35;
        boolean custom = round >= 29;
        boolean hut = round == 19 || round == 20 || shared || custom;
        Boundary.reject = round == 33 || round == 34;
        if (hut) {
            Files.writeString(structure.resolveSibling("plains_hut.json"), """
                    {"type":"%s","biomes":"minecraft:plains",
                     "spawn_overrides":{},"step":"surface_structures"}
                    """.formatted(custom ? "asp:boundary" : "minecraft:swamp_hut"));
        } else {
            Files.writeString(structure.resolveSibling("reject_mine.json"), """
                    {"type":"minecraft:mineshaft","biomes":"%s","mineshaft_type":"normal",
                     "spawn_overrides":{},"step":"underground_structures"}
                    """.formatted(round >= 25 ? "minecraft:plains" : "minecraft:the_end"));
        }
        if (round == 21 || round == 22) {
            // Keep the set eligible in plains but build no village pieces.
            var empty = JsonParser.parseString(Files.readString(structure)).getAsJsonObject();
            empty.addProperty("size", 0);
            Files.writeString(structure, empty.toString());
        }
        // Seed 0 draws 3 of 8 at ORIGIN, so the first entry is always attempted.
        boolean villageFirst = round <= 16 || round == 25 || round == 26 || round == 29 || round == 30;
        String other = hut ? "plains_hut" : "reject_mine";
        String first = villageFirst ? "village_plains" : other;
        String second = villageFirst ? other : "village_plains";
        Files.writeString(shared ? smallSet : smallSet.resolveSibling("villages.json"), """
                {"placement":{"type":"minecraft:random_spread","spacing":34,"separation":8,"salt":10387312},
                 "structures":[{"structure":"minecraft:%s","weight":7},{"structure":"minecraft:%s","weight":1}]}
                """.formatted(first, second));
        if (shared) Files.writeString(smallSet.resolveSibling("villages.json"), """
                {"placement":{"type":"minecraft:random_spread","spacing":34,"separation":8,"salt":10387312},
                 "structures":[{"structure":"minecraft:village_plains","weight":1}]}
                """);
    }

    static void run(ServerLevel level, int round) {
        var source = level.getChunkSource();
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        var village = registry.get(ResourceLocation.withDefaultNamespace("village_plains"));
        var vanilla = new ProtoChunk(ORIGIN, UpgradeData.EMPTY, level, level.registryAccess().registryOrThrow(Registries.BIOME), null);
        source.getGenerator().createStructures(level.registryAccess(), source.getGeneratorState(),
                level.structureManager(), vanilla, level.getStructureManager());
        var expected = vanilla.getAllStarts();
        Boundary.calls.set(0);
        // Unknown-first fallback and unsafe shared sets retain vanilla’s eight-chunk reach.
        boolean reaches = round <= 18 || (round >= 23 && round <= 26) || round == 29 || round == 30;
        var hut = registry.get(ResourceLocation.withDefaultNamespace("plains_hut"));
        var winners = switch ((round - 15) / 2) {
            case 2, 8 -> Set.of(hut);
            case 3 -> Set.of();
            case 4, 10 -> Set.of(hut, village);
            case 6 -> Set.of(registry.get(ResourceLocation.withDefaultNamespace("reject_mine")));
            default -> Set.of(village);
        };
        if (level.getSeed() != 0 || !expected.keySet().equals(winners))
            throw new AssertionError("mixed vanilla round=" + round + " starts=" + expected.keySet());
        if (source.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.EMPTY, false) != null)
            throw new AssertionError("warm mixed origin");

        boolean originFirst = round % 2 == 1;
        var early = originFirst ? level.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.STRUCTURE_STARTS) : null;
        var edge = level.getChunk(TARGET.x, TARGET.z, ChunkStatus.STRUCTURE_REFERENCES);
        var remote = ((LocalView) edge).aspStarts().stream().filter(s -> ORIGIN.equals(s.getChunkPos())).toList();
        var context = StructurePieceSerializationContext.fromLevel(level);
        if (remote.size() != (reaches ? 1 : 0) || reaches && (remote.getFirst().getStructure() != village
                || !remote.getFirst().createTag(context, ORIGIN).equals(expected.get(village).createTag(context, ORIGIN))))
            throw new AssertionError("mixed remote round=" + round + " starts=" + remote);

        var placed = level.getChunk(TARGET.x, TARGET.z, ChunkStatus.FEATURES);
        var query = level.structureManager().startsForStructure(TARGET, s -> s == village).stream()
                .filter(s -> ORIGIN.equals(s.getChunkPos())).toList();
        if (!query.equals(remote) || edge.getReferencesForStructure(village).contains(ORIGIN.toLong()))
            throw new AssertionError("mixed query " + query);
        long markers = BlockPos.betweenClosedStream(TARGET.getMinBlockX(), level.getMinBuildHeight(), TARGET.getMinBlockZ(),
                TARGET.getMaxBlockX(), level.getMaxBuildHeight() - 1, TARGET.getMaxBlockZ()).map(placed::getBlockState)
                .filter(b -> b.is(Blocks.DIRT_PATH) || b.is(Blocks.COBBLESTONE) || b.is(Blocks.OAK_PLANKS)).count();
        if (markers != (reaches ? 133 : 0)) throw new AssertionError("mixed markers " + markers);
        if (!originFirst && Boundary.calls.get() != 0) throw new AssertionError("early custom call");
        if (!originFirst && source.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.EMPTY, false) != null)
            throw new AssertionError("mixed remote request loaded origin");

        var origin = originFirst ? early : level.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.STRUCTURE_STARTS);
        var actual = origin.getAllStarts();
        if (Boundary.calls.get() != (round >= 31 ? 1 : 0))
            throw new AssertionError("custom calls=" + Boundary.calls.get());
        var filter = (settingdust.async_structure_placer.OriginFilter) origin;
        var villages = ResourceLocation.withDefaultNamespace("villages");
        boolean exhausted = round == 21 || round == 22;
        // A remote-first layout is restored at STARTS, so the original set is explicitly blocked.
        if (filter.aspBlockedSets().contains(villages) != (exhausted || reaches && !originFirst))
            throw new AssertionError("incorrect set ownership " + round + " " + filter.aspBlockedSets());
        var delegated = filter.aspVanillaWinners();
        if (round == 19 || round == 20 || round == 23 || round == 24) {
            var id = round <= 20 ? villages : ResourceLocation.withDefaultNamespace("strongholds");
            var entry = delegated.get(id);
            if (delegated.size() != 1 || entry == null || entry.structure().value() != hut || filter.aspBlockedSets().contains(id))
                throw new AssertionError("incorrect hut delegation " + round + " " + delegated);
        } else if (!delegated.isEmpty()) throw new AssertionError("unexpected delegation " + round + " " + delegated);
        if (!actual.keySet().equals(expected.keySet()) || reaches && actual.get(village) != remote.getFirst())
            throw new AssertionError("mixed starts " + actual.keySet());
        expected.forEach((structure, start) -> {
            if (!start.createTag(context, ORIGIN).equals(actual.get(structure).createTag(context, ORIGIN)))
                throw new AssertionError("mixed NBT " + registry.getKey(structure));
        });
        System.out.printf("ASP_MIX_SELECT_OK round=%d originFirst=%s starts=%s query=%d markers=%d%n",
                round, originFirst, actual.keySet().stream().map(registry::getKey).toList(), query.size(), markers);
    }
}
