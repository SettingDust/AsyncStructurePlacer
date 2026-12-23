package test;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import kotlinx.coroutines.Deferred;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.*;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import settingdust.async_structure_placer.PlanOwner;

public final class MansionTrial {
    static final boolean ENABLED = Boolean.getBoolean("asp.mansionTrial");
    public static final ResourceLocation SET = ResourceLocation.withDefaultNamespace("woodland_mansions");
    private static final CountDownLatch entered = new CountDownLatch(2), releaseA = new CountDownLatch(1),
            releaseB = new CountDownLatch(1), doneB = new CountDownLatch(1);
    private static final AtomicInteger calls = new AtomicInteger();
    private static final Set<BlockPos> footings = ConcurrentHashMap.newKeySet();
    private static volatile int round;
    private static volatile ChunkPos a, b;
    private static volatile Deferred<?> prediction, demand, unrelated;
    private static volatile StructureStart computed;
    private static Path source, relative, root;
    private static CompoundTag expected;
    private static final Map<BlockPos, BlockState> blocks = new HashMap<>();
    private static final Set<BlockPos> supports = new HashSet<>();
    private static final List<ChunkPos> samples = new ArrayList<>();

    public static boolean planning() { return DemandTrial.ENABLED || round > 1; }

    // Other supported sets (e.g. trial chambers) may legitimately persist in these worlds.
    static List<Path> savedMansions(Path root) throws java.io.IOException {
        if (!Files.exists(root)) return List.of();
        var saved = new ArrayList<Path>();
        try (var files = Files.walk(root)) {
            for (var file : files.filter(p -> p.toString().endsWith(".nbt")).toList()) {
                var set = Files.readString(file.resolveSibling("set.txt"));
                if (SET.toString().equals(set)) saved.add(file);
                else System.out.println("ASP_OTHER_SAVE set=" + set + " file=" + file.getFileName());
            }
        }
        return saved;
    }
    public static void foundation(BlockPos p) { footings.add(p); }

    static void prepare(int mode, Path world) throws Exception {
        round = mode;
        root = world.resolve("async_structure_placer/v2");
        footings.clear();
        calls.set(0);
        if (DemandTrial.ENABLED) return;
        if (LocalMansions.ENABLED) return;
        if (mode != 3) return;
        var dir = Files.createDirectories(root.resolve(relative).getParent());
        Files.copy(source, dir.resolve(source.getFileName()));
        Files.copy(source.resolveSibling("set.txt"), dir.resolve("set.txt"));
    }

    public static void request(Object key, boolean required, Deferred<?> task) {
        if (DemandTrial.ENABLED) { DemandTrial.request(key, required, task); return; }
        if (LocalMansions.ENABLED) { LocalMansions.request(key, required, task); return; }
        if (round != 2 || !key.getClass().getName().endsWith("WorldPlans$Key")) return;
        if (!SET.equals(Probe.read(key, "getId"))) return;
        var pos = Probe.read(key, "getPos");
        if (b.equals(pos) && !required) unrelated = task;
        if (!a.equals(pos)) return;
        if (!required) prediction = task;
        else if (demand == null) {
            demand = task;
            releaseA.countDown();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(90, TimeUnit.SECONDS)) throw new AssertionError("mansion timeout " + latch);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    public static StructureStart generate(ChunkPos pos, Supplier<StructureStart> original) {
        if (LocalMansions.ENABLED) return LocalMansions.generate(pos, original);
        if (round == 2 && pos.equals(b)) {
            entered.countDown();
            try { await(releaseB); return original.get(); }
            finally { doneB.countDown(); }
        }
        if (!pos.equals(a)) return original.get();
        calls.incrementAndGet();
        if (round == 2) {
            entered.countDown();
            await(releaseA);
        }
        return computed = original.get();
    }

    private static CompoundTag tag(ServerLevel level, StructureStart start) {
        return start.createTag(StructurePieceSerializationContext.fromLevel(level), a);
    }

    private static void locate(ServerLevel level, Structure mansion) {
        var generator = level.getChunkSource().getGenerator();
        var state = level.getChunkSource().getGeneratorState();
        var spread = (RandomSpreadStructurePlacement)level.registryAccess().registryOrThrow(Registries.STRUCTURE_SET)
                .get(SET).placement();
        for (int i = 4; i < 516; i++) {
            var pos = spread.getPotentialStructureChunk(level.getSeed(), i * spread.spacing(), 0);
            if (!spread.isStructureChunk(state, pos.x, pos.z)) continue;
            var start = mansion.generate(level.registryAccess(), generator, generator.getBiomeSource(),
                    state.randomState(), level.getStructureManager(), level.getSeed(), pos, 0, level, mansion.biomes()::contains);
            if (!start.isValid()) continue;
            a = pos;
            b = spread.getPotentialStructureChunk(level.getSeed(), (i + 4) * spread.spacing(), 0);
            expected = tag(level, start);
            System.out.printf("ASP_MANSION_LOCATED a=%s b=%s pieces=%d%n", a, b, start.getPieces().size());
            return;
        }
        throw new AssertionError("no mansion");
    }

    static void run(ServerLevel level) throws Exception {
        if (DemandTrial.ENABLED) { DemandTrial.run(level, round, root); return; }
        var mansion = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                .get(ResourceLocation.withDefaultNamespace("mansion"));
        if (round == 1) locate(level, mansion);
        if (LocalMansions.ENABLED) {
            var start = LocalMansions.run(level, mansion, a, round);
            if (!expected.equals(tag(level, start))) throw new AssertionError("local layout mismatch");
            sample(level, start);
            LocalMansions.verify(root, digest());
            return;
        }
        var plans = ((PlanOwner)level).aspPlans();
        StructureStart start;
        try {
            if (round == 2) {
                plans.predict(new LinkedHashSet<>(List.of(a, b)));
                await(entered);
            }
            for (var p : List.of(a, b))
                if (level.getChunkSource().getChunk(p.x, p.z, ChunkStatus.STRUCTURE_STARTS, false) != null)
                    throw new AssertionError("preloaded " + p);
            start = level.getChunk(a.x, a.z, ChunkStatus.STRUCTURE_STARTS).getStartForStructure(mansion);
            if (round == 2 && (prediction == null || prediction != demand || start != computed ||
                    unrelated == null || unrelated.isCompleted() || doneB.getCount() == 0))
                throw new AssertionError("promotion or isolation");
        } finally {
            if (round == 2) {
                releaseA.countDown();
                releaseB.countDown();
            }
        }
        if (round == 2) {
            await(doneB);
            var saved = savedMansions(root);
            if (saved.size() != 1 || !saved.getFirst().getFileName().toString().startsWith(a.x + "." + a.z + "."))
                throw new AssertionError("unexpected persisted origins " + saved);
            source = saved.getFirst();
            relative = root.relativize(source);
        }
        if (start == null || !expected.equals(tag(level, start)) || calls.get() != (round == 3 ? 0 : 1))
            throw new AssertionError("round=" + round + " calls=" + calls + " start=" + start);
        sample(level, start);
        System.out.printf("ASP_MANSION round=%d origin=%s pieces=%d calls=%d chunks=%d states=%d supports=%d%n",
                round, a, start.getPieces().size(), calls.get(), samples.size(), blocks.size(), supports.size());
        if (round == 3) {
            if (Files.mismatch(source, root.resolve(relative)) != -1) throw new AssertionError("rewritten layout");
            System.out.println("ASP_MANSION_DIGEST " + digest());
        }
    }

    private static String digest() {
        var hash = com.google.common.hash.Hashing.murmur3_128().newHasher();
        hash.putUnencodedChars(expected.toString());
        blocks.keySet().stream().sorted().forEach(p -> hash.putLong(p.asLong())
                .putUnencodedChars(blocks.get(p).toString()));
        supports.stream().sorted().forEach(p -> hash.putLong(p.asLong()));
        return hash.hash().toString();
    }

    private static void sample(ServerLevel level, StructureStart start) {
        var box = start.getBoundingBox();
        var candidates = new ArrayList<ChunkPos>();
        if (round == 1) {
            for (int x = box.minX() >> 4; x <= box.maxX() >> 4; x++)
                for (int z = box.minZ() >> 4; z <= box.maxZ() >> 4; z++) candidates.add(new ChunkPos(x, z));
            candidates.sort(Comparator.comparingInt(a::getChessboardDistance));
        } else candidates.addAll(samples);
        var actual = new HashMap<BlockPos, BlockState>();
        var foundations = new HashSet<BlockPos>();
        int planks = 0;
        var chunks = new LinkedHashMap<ChunkPos, net.minecraft.world.level.chunk.ChunkAccess>();
        for (var pos : candidates) chunks.put(pos, level.getChunk(pos.x, pos.z, ChunkStatus.FEATURES));
        if (round == 1) samples.addAll(candidates);
        for (var pos : candidates) {
            var chunk = chunks.get(pos);
            for (int x = pos.getMinBlockX(); x <= pos.getMaxBlockX(); x++)
                for (int z = pos.getMinBlockZ(); z <= pos.getMaxBlockZ(); z++)
                    for (int y = box.minY(); y <= box.maxY(); y++) {
                        var p = new BlockPos(x, y, z);
                        var state = chunk.getBlockState(p);
                        actual.put(p, state);
                        if (state.is(Blocks.DARK_OAK_PLANKS)) planks++;
                    }
            for (var p : footings) if (new ChunkPos(p).equals(pos)) {
                if (!chunk.getBlockState(p).is(Blocks.COBBLESTONE)) throw new AssertionError(p);
                foundations.add(p);
            }
        }
        if (foundations.isEmpty() || planks == 0) throw new AssertionError("empty sample " + planks);
        if (round == 1) { blocks.putAll(actual); supports.addAll(foundations); }
        if (!blocks.equals(actual) || !supports.equals(foundations))
            throw new AssertionError("placement mismatch " + foundations.size());
    }
}
