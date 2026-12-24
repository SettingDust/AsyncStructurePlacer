package test;

import com.google.common.hash.Hashing;
import com.google.gson.JsonParser;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Predicate;
import settingdust.async_structure_placer.JigsawPlanner;
import settingdust.async_structure_placer.JigsawStructureAccess;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.structure.*;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;

/** Minecraft 1.21.1 layout oracle, independent of WorldPlans and chunk generation. */
public final class JigsawBaseline {
    private static final ThreadLocal<Layer> ACTIVE = new ThreadLocal<>();

    private static final class Layer {
        final StructurePieceSerializationContext context;
        final CompoundTag snapshot = new CompoundTag();

        final boolean independent;

        Layer(StructurePieceSerializationContext context, boolean independent) {
            this.independent = independent;
            this.context = context;
        }

        StructureStart capture(java.util.function.Supplier<StructureStart> generate) {
            ACTIVE.set(this);
            try {
                return generate.get();
            } finally {
                ACTIVE.remove();
            }
        }
    }

    public static void firstLayer(List<?> pieces, net.minecraft.util.RandomSource random, boolean independent) {
        var layer = ACTIVE.get();
        if (layer == null) return;
        if (layer.independent != independent) throw new AssertionError("Unexpected Jigsaw expansion path");
        ACTIVE.remove();
        var tags = new ListTag();
        for (var piece : pieces) tags.add(((PoolElementStructurePiece) piece).createTag(layer.context));
        layer.snapshot.put("pieces", tags.copy());
        layer.snapshot.putInt("draws", ((net.minecraft.world.level.levelgen.WorldgenRandom) random).getCount());
    }
    static final boolean ENABLED = Boolean.getBoolean("asp.jigsawBaseline");

    static void pack(Path pack) throws IOException {
        var dir = Files.createDirectories(pack.resolve("data/asp_smoke/worldgen/structure"));
        try (var reader = new InputStreamReader(JigsawBaseline.class.getResourceAsStream("/village.json"), StandardCharsets.UTF_8)) {
            var village = JsonParser.parseReader(reader).getAsJsonObject();
            village.addProperty("max_distance_from_center", 112);
            for (int depth : new int[]{0, 1}) {
                village.addProperty("size", depth);
                Files.writeString(dir.resolve("depth_" + depth + ".json"), village.toString());
            }
            new JigsawFixtures(pack).write(dir, village);
        }
    }

    static void run(ServerLevel level) {
        if (level.getSeed() != 0) throw new AssertionError("Unexpected seed " + level.getSeed());
        check(level, "minecraft:village_plains", 346, 5, true, "5532, 64, 84", 117,
                "1eda547edee8333bcc5b09933b582916");
        check(level, "minecraft:village_plains", -105, -79, true, "-1685, 71, -1269", 126,
                "56d215994e778a9aa210e1c276691df0");
        check(level, "minecraft:trial_chambers", -33, 17, true, "-537, -40, 263", 269,
                "6266d6c22a95a6e2e8057639f5ee694f");
        check(level, "minecraft:ancient_city", 41, -27, true, "656, -27, -436", 94,
                "4338fdfe02473fad3ff83ae9647a6c81");
        check(level, "asp_smoke:depth_0", -105, -79, true, "-1685, 71, -1269", 0,
                "f1d3f31c48bd247b79e889e37f7f27c9");
        check(level, "asp_smoke:depth_1", -105, -79, true, "-1685, 71, -1269", 14,
                "eed32078a45d3c23afd078c9544619de");
        check(level, "minecraft:village_plains", 346, 5, false, "none", 0,
                "f1d3f31c48bd247b79e889e37f7f27c9");
        directed(level, "-272, 64, 141", "61431865cd1cf06b65e79c03a210f348", "left_first", "left", "nested");
        directed(level, "-272, 64, 141", "b5bacab4ea8c38c2778830ad56d31f98", "right_first", "right", "nested");
        directed(level, "-270, 64, 144", "4ad0d1d1e670dddcec193f7268f686f9",
                "priority", "a", "b", "c", "b_end", "urgent", "a_end", "c_end");
        System.out.println("ASP_JIGSAW_BASELINE_OK");
    }

    private static void directed(ServerLevel level, String point, String digest, String... order) {
        String root = "asp_smoke:" + order[0];
        var children = check(level, root, -17, 9, true, point, order.length, digest);
        var actual = children.stream().map(tag -> ((CompoundTag) tag).getCompound("pool_element")
                .getString("location")).toList();
        var ids = List.of(order).stream().map(name -> "asp_smoke:" + name).toList();
        if (!ids.equals(actual)) throw new AssertionError(root + " expected " + ids + " got " + actual);
        System.out.println("ASP_DIRECTED " + actual);
    }

    private static ListTag check(ServerLevel level, String id, int x, int z, boolean accept,
                                 String expectedPoint, int count, String expectedDigest) {
        boolean valid = count > 0;
        var structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE).get(ResourceLocation.parse(id));
        var pos = new ChunkPos(x, z);
        var generator = level.getChunkSource().getGenerator();
        var randomState = level.getChunkSource().getGeneratorState().randomState();
        var context = StructurePieceSerializationContext.fromLevel(level);
        String label = id + " " + pos + " accept=" + accept;
        // Force biome acceptance for layout coverage even outside the natural biome.
        Predicate<Holder<Biome>> biome = ignored -> accept;
        var vanillaLayer = new Layer(context, false);
        var reference = vanillaLayer.capture(() -> structure.generate(level.registryAccess(), generator, generator.getBiomeSource(),
                randomState, level.getStructureManager(), level.getSeed(), pos, 0, level, biome));
        var expected = snapshot(context, reference, pos);
        var input = new Structure.GenerationContext(level.registryAccess(), generator, generator.getBiomeSource(),
                randomState, level.getStructureManager(), level.getSeed(), pos, level,
                new JigsawPlanner((JigsawStructureAccess) structure, kotlinx.coroutines.JobKt.Job(null), biome));
        var oracle = new Structure.GenerationContext(level.registryAccess(), generator, generator.getBiomeSource(),
                randomState, level.getStructureManager(), level.getSeed(), pos, level, biome);
        var original = structure.findValidGenerationPoint(oracle);
        var stub = structure.findValidGenerationPoint(input);
        if (!original.map(Structure.GenerationStub::position).equals(stub.map(Structure.GenerationStub::position))
                || oracle.random().getCount() != input.random().getCount())
            throw new AssertionError(label + " root mismatch: point=" + stub.map(Structure.GenerationStub::position)
                    + " expected=" + original.map(Structure.GenerationStub::position) + " draws="
                    + input.random().getCount() + " expected=" + oracle.random().getCount());
        if (stub.isPresent() != accept || reference.isValid() != valid) throw new AssertionError(label);
        var plannedLayer = new Layer(context, true);
        var result = plannedLayer.capture(() -> stub.map(s -> new StructureStart(structure, pos, 0, s.getPiecesBuilder().build()))
                .filter(StructureStart::isValid).orElse(StructureStart.INVALID_START));
        if (vanillaLayer.snapshot.isEmpty() == valid) throw new AssertionError(label + " unexpected first layer");
        compare(label + " first layer", vanillaLayer.snapshot, plannedLayer.snapshot);
        if (valid) System.out.printf("ASP_FIRST_LAYER %s children=%d draws=%d%n", label,
                vanillaLayer.snapshot.getList("pieces", Tag.TAG_COMPOUND).size() - 1, vanillaLayer.snapshot.getInt("draws"));
        var actual = snapshot(context, result, pos);
        compare(label, expected, actual);
        if (valid) {
            var changed = actual.copy();
            changed.getCompound("start").getList("Children", Tag.TAG_COMPOUND).getCompound(0).putString("rotation", "bad");
            if (!"$.start.Children[0].rotation".equals(difference("$", expected, changed)))
                throw new AssertionError("Missed piece drift: " + label);
        }
        var point = stub.map(s -> s.position().toShortString()).orElse("none");
        var digest = Hashing.murmur3_128().hashString(new StringTagVisitor().visit(expected), StandardCharsets.UTF_8);
        System.out.printf("ASP_JIGSAW %s point=%s pieces=%d digest=%s%n", label, point, reference.getPieces().size(), digest);
        if (!point.equals(expectedPoint) || reference.getPieces().size() != count || !expectedDigest.equals(digest.toString()))
            throw new AssertionError(label + " expected point=" + expectedPoint + " pieces=" + count + " digest=" + expectedDigest);
        return actual.getCompound("start").getList("Children", Tag.TAG_COMPOUND);
    }

    private static CompoundTag snapshot(StructurePieceSerializationContext context, StructureStart start, ChunkPos pos) {
        var tag = new CompoundTag();
        tag.putBoolean("valid", start.isValid());
        tag.put("start", start.createTag(context, pos));
        if (start.isValid()) {
            var b = start.getBoundingBox();
            tag.putIntArray("bounds", new int[]{b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ()});
            var children = tag.getCompound("start").getList("Children", Tag.TAG_COMPOUND);
            if (children.size() != start.getPieces().size()) throw new AssertionError("Incomplete serialization");
            for (int i = 0; i < children.size(); i++) {
                var piece = (PoolElementStructurePiece) start.getPieces().get(i);
                if (children.getCompound(i).getList("junctions", Tag.TAG_COMPOUND).size() != piece.getJunctions().size())
                    throw new AssertionError("Missing junctions at piece " + i);
            }
        }
        return tag;
    }

    static void compare(String label, CompoundTag expected, CompoundTag actual) {
        String path = difference("$", expected, actual);
        if (path != null) throw new AssertionError(label + " first difference at " + path);
    }

    private static String difference(String path, Tag a, Tag b) {
        if (Objects.equals(a, b)) return null;
        if (a instanceof CompoundTag left && b instanceof CompoundTag right) {
            var keys = new TreeSet<>(left.getAllKeys());
            keys.addAll(right.getAllKeys());
            for (String key : keys) {
                String diff = difference(path + "." + key, left.get(key), right.get(key));
                if (diff != null) return diff;
            }
        } else if (a instanceof CollectionTag<?> left && b instanceof CollectionTag<?> right && a.getId() == b.getId()) {
            for (int i = 0; i < Math.min(left.size(), right.size()); i++) {
                String diff = difference(path + "[" + i + "]", left.get(i), right.get(i));
                if (diff != null) return diff;
            }
            return path + ".size";
        }
        return path;
    }
}
