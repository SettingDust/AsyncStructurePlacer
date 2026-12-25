package test;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.storage.LevelResource;
import settingdust.async_structure_placer.*;

/** Compare fresh-world request orders, then reopen one world across a village configuration change. */
public final class RemoteTrial {
    public static final boolean ENABLED = Boolean.getBoolean("asp.remoteTrial");
    private static final ChunkPos ORIGIN = new ChunkPos(346, 5);
    private static final ResourceLocation SET = ResourceLocation.withDefaultNamespace("villages");
    private static final AtomicInteger generated = new AtomicInteger(), speculative = new AtomicInteger();
    private static volatile Structure village;
    private static CompoundTag baseline;
    private static List<BlockState> states;

    public static void requested(boolean demand) {
        if (!demand) speculative.incrementAndGet();
    }

    public static void generating(Structure structure, ChunkPos pos) {
        if (structure == village && ORIGIN.equals(pos)) generated.incrementAndGet();
    }

    private static boolean loaded(ServerLevel level) {
        return level.getChunkSource().getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.EMPTY, false) != null;
    }

    static void run(ServerLevel level, int round) throws Exception {
        village = level.registryAccess().registryOrThrow(Registries.STRUCTURE).get(ResourceLocation.withDefaultNamespace("village_plains"));
        if (round >= 7 && round <= 9) {
            history(level, round);
            return;
        }
        boolean first = round % 2 == 0, far = round > 2;
        var target = far ? new ChunkPos(345, 20) : new ChunkPos(356, 5);
        var plans = ((PlanOwner)level).aspPlans();
        var root = level.getServer().getWorldPath(LevelResource.ROOT).resolve("async_structure_placer/v2");
        if (Files.exists(root)) try (var files = Files.walk(root)) {
            if (files.anyMatch(p -> p.getFileName().toString().startsWith("346.5."))) throw new AssertionError("saved origin");
        }
        if (loaded(level) || plans.isReady(SET, ORIGIN) || level.getSeed() != 0) throw new AssertionError("warm origin");
        generated.set(0);
        if (round >= 13) {
            sharedRace(level, root, round == 13);
            return;
        }
        if (round == 10) {
            reloadWindow(level);
            return;
        }
        if (round > 4) {
            race(level, root, round == 6);
            return;
        }
        var early = first ? level.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.STRUCTURE_STARTS).getStartForStructure(village) : null;
        if (first && (early == null || !early.isValid() || generated.get() != 1)) throw new AssertionError("origin first");
        var edge = level.getChunk(target.x, target.z, ChunkStatus.STRUCTURE_REFERENCES);
        var matches = ((LocalView)edge).aspStarts().stream().filter(s -> s.getStructure() == village && s.getChunkPos().equals(ORIGIN)).toList();
        if (matches.size() != 1 || generated.get() != 1 || (!first && loaded(level))) throw new AssertionError("discovery " + matches.size() + " calls=" + generated + " loaded=" + loaded(level));
        var remote = matches.getFirst();
        if (!remote.getBoundingBox().intersects(target.getMinBlockX(), target.getMinBlockZ(), target.getMaxBlockX(), target.getMaxBlockZ()))
            throw new AssertionError("no intersection");
        var context = StructurePieceSerializationContext.fromLevel(level);
        var tag = remote.createTag(context, ORIGIN);
        if (!first && !far) {
            for (var stage : List.of(ChunkStatus.BIOMES, ChunkStatus.NOISE, ChunkStatus.SURFACE, ChunkStatus.CARVERS)) {
                level.getChunk(target.x, target.z, stage);
                var origin = level.getChunkSource().getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.EMPTY, false);
                System.out.printf("ASP_REMOTE_STAGE target=%s origin=%s%n", stage,
                        origin == null ? "absent" : origin.getPersistedStatus());
            }
        }
        var placed = level.getChunk(target.x, target.z, ChunkStatus.FEATURES);
        boolean afterFeatures = loaded(level);
        var query = level.structureManager().startsForStructure(target, s -> s == village).stream()
                .filter(s -> s.getChunkPos().equals(ORIGIN)).toList();
        if (far && !first && (afterFeatures || loaded(level))) throw new AssertionError("far placement loaded origin");
        if (!query.equals(List.of(remote)) || edge.getReferencesForStructure(village).contains(ORIGIN.toLong()))
            throw new AssertionError("missing query or leaked vanilla reference");
        var blocks = BlockPos.betweenClosedStream(target.getMinBlockX(), level.getMinBuildHeight(), target.getMinBlockZ(),
                target.getMaxBlockX(), level.getMaxBuildHeight() - 1, target.getMaxBlockZ()).map(placed::getBlockState).toList();
        long markers = blocks.stream().filter(b -> b.is(Blocks.DIRT_PATH) || b.is(Blocks.COBBLESTONE) || b.is(Blocks.OAK_PLANKS)).count();
        if (markers == 0 || blocks.size() != level.getHeight() * 256) throw new AssertionError("placement");
        var center = level.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.STRUCTURE_STARTS).getStartForStructure(village);
        if (remote != center || (first && early != center) || generated.get() != 1 || speculative.get() != 0)
            throw new AssertionError("reuse calls=" + generated + " speculative=" + speculative);
        if (!first) { baseline = tag; states = blocks; }
        if (!tag.equals(baseline) || !blocks.equals(states)) throw new AssertionError("order changed layout or placement");
        var hash = com.google.common.hash.Hashing.murmur3_128().newHasher();
        hash.putUnencodedChars(tag.toString());
        for (var state : blocks) hash.putInt(net.minecraft.world.level.block.Block.getId(state));
        System.out.printf("ASP_REMOTE_OK target=%s originFirst=%s pieces=%d calls=%d speculative=%d loadedAfterFeatures=%s query=%d blocks=%d markers=%d digest=%s%n",
                target, first, remote.getPieces().size(), generated.get(), speculative.get(), afterFeatures, query.size(), blocks.size(), markers, hash.hash());
    }

    private static void history(ServerLevel level, int round) {
        var old = level.getChunk(345, 20, ChunkStatus.FEATURES);
        checkHistory(level, old, false, round == 7);
        if (round >= 8) {
            var fresh = level.getChunk(356, 5, ChunkStatus.FEATURES);
            checkHistory(level, fresh, true, round == 8);
            checkHistory(level, old, false, false);
        }
        if (round < 9) level.getChunkSource().save(true);
        System.out.println("ASP_REMOTE_HISTORY_OK round=" + round);
    }

    private static void checkHistory(ServerLevel level, ChunkAccess chunk, boolean expected, boolean mark) {
        var target = chunk.getPos();
        var marker = target.getMiddleBlockPosition(80);
        if (mark) chunk.setBlockState(marker, Blocks.EMERALD_BLOCK.defaultBlockState(), false);
        if (!chunk.getBlockState(marker).is(Blocks.EMERALD_BLOCK)) throw new AssertionError("lost marker " + target);
        var local = ((LocalView) chunk).aspStarts().stream()
                .filter(s -> s.getStructure() == village && ORIGIN.equals(s.getChunkPos())).toList();
        var query = level.structureManager().startsForStructure(target, s -> s == village).stream()
                .filter(s -> ORIGIN.equals(s.getChunkPos())).toList();
        if (local.size() != (expected ? 1 : 0) || !query.equals(local)
                || chunk.getReferencesForStructure(village).contains(ORIGIN.toLong()))
            throw new AssertionError("history " + target + " local=" + local.size() + " query=" + query.size());
    }

    private static volatile Gate gate;

    private static final class Gate {
        final CompletableFuture<StructureStart> layout = new CompletableFuture<>();
        final CompletableFuture<Void> release = new CompletableFuture<>();
        final CompletableFuture<Boolean> suspended = new CompletableFuture<>();
        volatile String installThread;
    }

    public static void observed(ChunkPos pos, CompletableFuture<?> starts) {
        var current = gate;
        if (current != null && ORIGIN.equals(pos)) current.suspended.complete(!starts.isDone());
    }

    public static void installed(ChunkPos pos, Structure structure) {
        var current = gate;
        if (current != null && structure == village && ORIGIN.equals(pos))
            current.installThread = Thread.currentThread().getName();
    }

    public static void generated(StructureStart start) {
        var current = gate;
        if (current != null && start.isValid() && start.getStructure() == village && ORIGIN.equals(start.getChunkPos())) {
            if (!current.layout.complete(start)) throw new AssertionError("duplicate village layout");
            current.release.orTimeout(90, TimeUnit.SECONDS).join();
        }
    }

    private static CompletableFuture<ChunkAccess> request(ServerLevel level, ChunkPos pos, ChunkStatus status) {
        return CompletableFuture.supplyAsync(() -> level.getChunkSource().getChunkFuture(pos.x, pos.z, status, true))
                .thenCompose(f -> f).thenApply(result -> result.orElseThrow(() -> new AssertionError("unloaded " + pos)));
    }

    private static <T> T await(ServerLevel level, CompletableFuture<T> future) {
        future.orTimeout(30, TimeUnit.SECONDS);
        level.getServer().managedBlock(() -> {
            level.getChunkSource().pollTask();
            return future.isDone();
        });
        return future.join();
    }

    private static void reload(ServerLevel level, CompoundTag layout) throws Exception {
        var server = level.getServer();
        var key = ResourceLocation.parse(layout.getList("Children", 10).getCompound(0)
                .getCompound("pool_element").getString("location"));
        var template = level.getStructureManager().get(key).orElseThrow().save(new CompoundTag()).copy();
        if (reloadLevel != null) template.getList("size", 3).set(0, IntTag.valueOf(128));
        for (var block : template.getList("blocks", 10)) {
            var nbt = ((CompoundTag) block).getCompound("nbt");
            if (nbt.contains("pool")) nbt.putString("pool", "minecraft:empty");
        }
        var file = server.getWorldPath(LevelResource.DATAPACK_DIR).resolve("extended/data/minecraft/structure")
                .resolve(key.getPath() + ".nbt");
        Files.createDirectories(file.getParent());
        NbtIo.writeCompressed(template, file);
        server.reloadResources(server.getPackRepository().getSelectedIds()).join();
    }

    private static volatile ServerLevel reloadLevel;

    public static boolean predictingDuringReload() { return reloadLevel != null; }

    private static void checkRadius(WorldPlans plans, int expected) throws ReflectiveOperationException {
        var field = WorldPlans.class.getDeclaredField("catalog");
        field.setAccessible(true);
        var groups = (Map<?, ?>) Probe.read(field.get(plans), "getPredicted");
        var radius = (int) Probe.read(groups.get(SET), "getRadius");
        if (radius != expected) throw new AssertionError("village radius=" + radius + " expected=" + expected);
    }

    public static void beforeTemplateClear() throws Exception {
        var level = reloadLevel;
        if (level == null) return;
        var plans = ((PlanOwner) level).aspPlans();
        checkRadius(plans, 18);
        plans.predict(Set.of(ORIGIN));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!plans.isReady(SET, ORIGIN)) {
            if (System.nanoTime() - deadline >= 0) throw new AssertionError("reload prediction timeout");
            Thread.sleep(10);
        }
        var start = gate.layout.getNow(null);
        if (start == null || start.getPieces().size() != 1696) throw new AssertionError("old prediction");
        reloadLevel = null;
    }

    private static void reloadWindow(ServerLevel level) throws Exception {
        gate = new Gate();
        gate.release.complete(null);
        reloadLevel = level;
        try {
            reload(level, baseline);
            if (reloadLevel != null) throw new AssertionError("missed template reload");
        } finally {
            reloadLevel = null;
            gate = null;
        }
        var plans = ((PlanOwner) level).aspPlans();
        if (plans.isReady(SET, ORIGIN)) throw new AssertionError("stale reload prediction");
        checkRadius(plans, 21);
        var start = level.getChunk(ORIGIN.x, ORIGIN.z, ChunkStatus.STRUCTURE_STARTS).getStartForStructure(village);
        if (start == null || start.getPieces().size() != 1) throw new AssertionError("stale village start");
        System.out.println("ASP_REMOTE_RELOAD_WINDOW_OK radius=18->21 pieces=1696->1");
    }

    static void sharedPack(Path structure, Path sets) throws Exception {
        var set = """
                {"placement":{"type":"minecraft:random_spread","salt":10387312,"spacing":34,"separation":8},
                 "structures":[%s]}
                """;
        var entry = """
                {"structure":"minecraft:%s","weight":%d}
                """;
        var small = entry.formatted("small", 1);
        Files.writeString(sets, set.formatted(small));
        Files.writeString(sets.resolveSibling("villages.json"),
                set.formatted(entry.formatted("village_plains", 7) + "," + small));
        Files.writeString(structure.resolveSibling("small.json"), """
                {"type":"minecraft:jigsaw","biomes":"minecraft:plains","max_distance_from_center":48,"size":2,
                 "start_height":{"absolute":0},"project_start_to_heightmap":"WORLD_SURFACE_WG",
                 "start_jigsaw_name":"minecraft:probe_start","start_pool":"minecraft:probe_pool",
                 "step":"surface_structures","spawn_overrides":{},"use_expansion_hack":false}
                """);
        var pool = sets.getParent().resolveSibling("template_pool").resolve("probe_pool.json");
        Files.createDirectories(pool.getParent());
        Files.writeString(pool, """
                {"fallback":"minecraft:empty","elements":[{"weight":1,"element":{
                 "element_type":"minecraft:single_pool_element","processors":"minecraft:empty","projection":"rigid",
                 "location":"minecraft:village/plains/town_centers/plains_meeting_point_1"}}]}
                """);
    }

    private static void sharedRace(ServerLevel level, Path root, boolean oldFirst) throws Exception {
        var old = new Gate();
        var fresh = new Gate();
        var small = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                .get(ResourceLocation.withDefaultNamespace("small"));
        gate = old;
        try {
            var edge = request(level, new ChunkPos(345, 20), ChunkStatus.STRUCTURE_REFERENCES);
            var large = await(level, old.layout);
            if (large.getPieces().size() != 1696 || edge.isDone() || loaded(level)) throw new AssertionError("old request");
            var key = ResourceLocation.withDefaultNamespace("village/plains/town_centers/plains_meeting_point_1");
            var template = level.getStructureManager().get(key).orElseThrow().save(new CompoundTag()).copy();
            for (var block : template.getList("blocks", 10)) {
                var nbt = ((CompoundTag) block).getCompound("nbt");
                if (nbt.contains("pool")) {
                    nbt.putString("name", "minecraft:probe_start");
                    break;
                }
            }
            var server = level.getServer();
            var file = server.getWorldPath(LevelResource.DATAPACK_DIR).resolve("extended/data/minecraft/structure")
                    .resolve(key.getPath() + ".nbt");
            Files.createDirectories(file.getParent());
            NbtIo.writeCompressed(template, file);
            server.reloadResources(server.getPackRepository().getSelectedIds()).join();
            gate = fresh;
            village = small;
            var center = request(level, ORIGIN, ChunkStatus.STRUCTURE_STARTS);
            var local = await(level, fresh.layout);
            if (local.getPieces().size() != 19 || center.isDone() || !await(level, fresh.suspended))
                throw new AssertionError("fresh request");
            (oldFirst ? old : fresh).release.complete(null);
            await(level, oldFirst ? edge : center);
            (oldFirst ? fresh : old).release.complete(null);
            var starts = await(level, center).getAllStarts();
            var view = ((LocalView) await(level, edge)).aspStarts();
            var winner = oldFirst ? large : local;
            if (starts.size() != 1 || starts.get(winner.getStructure()) != winner
                    || (oldFirst ? !view.equals(List.of(large)) : !view.isEmpty()))
                throw new AssertionError("shared starts=" + starts + " view=" + view);
            try (var files = Files.walk(root)) {
                var saved = files.filter(p -> p.getFileName().toString().startsWith("346.5.")).toList();
                var id = oldFirst ? "minecraft:villages" : "minecraft:strongholds";
                if (saved.size() != 1 || !Files.readString(saved.getFirst().resolveSibling("set.txt")).equals(id)
                        || !winner.createTag(StructurePieceSerializationContext.fromLevel(level), ORIGIN)
                                .equals(NbtIo.readCompressed(saved.getFirst(), NbtAccounter.unlimitedHeap())))
                    throw new AssertionError("shared disk " + saved);
            }
            System.out.printf("ASP_SHARED_RACE_OK oldFirst=%s pieces=%d remote=%d%n",
                    oldFirst, winner.getPieces().size(), view.size());
        } finally {
            gate = null;
            old.release.complete(null);
            fresh.release.complete(null);
        }
    }

    private static void race(ServerLevel level, Path root, boolean oldFirst) throws Exception {
        var old = new Gate();
        var fresh = new Gate();
        var context = StructurePieceSerializationContext.fromLevel(level);
        gate = old;
        try {
            var edge = request(level, new ChunkPos(356, 5), ChunkStatus.STRUCTURE_REFERENCES);
            var large = await(level, old.layout);
            if (large.getPieces().size() != 1696 || edge.isDone()) throw new AssertionError("old layout");
            reload(level, large.createTag(context, ORIGIN));
            gate = fresh;
            var center = request(level, ORIGIN, ChunkStatus.STRUCTURE_STARTS);
            var small = await(level, fresh.layout);
            if (!await(level, fresh.suspended)) throw new AssertionError("origin starts already done");
            if (small.getPieces().size() != 1 || center.isDone() || fresh.installThread != null)
                throw new AssertionError("reloaded layout");

            (oldFirst ? old : fresh).release.complete(null);
            await(level, oldFirst ? edge : center);
            (oldFirst ? fresh : old).release.complete(null);
            var local = await(level, center).getStartForStructure(village);
            var worker = FabricLoader.getInstance().isModLoaded("c2me") ? "c2me-worker" : "Worker-Main";
            if (fresh.installThread == null || !fresh.installThread.startsWith(worker))
                throw new AssertionError("reload install oldFirst=" + oldFirst + " expected=" + worker
                        + " thread=" + fresh.installThread);
            var remote = ((LocalView) await(level, edge)).aspStarts().stream()
                    .filter(s -> s.getStructure() == village && ORIGIN.equals(s.getChunkPos())).toList();
            if (local != (oldFirst ? large : small) || generated.get() != 2
                    || (oldFirst ? remote.size() != 1 || remote.getFirst() != local : !remote.isEmpty()))
                throw new AssertionError("reload winner oldFirst=" + oldFirst + " remote=" + remote.size() + " calls=" + generated);
            try (var files = Files.walk(root)) {
                var saved = files.filter(p -> p.getFileName().toString().startsWith("346.5.") && p.toString().endsWith(".nbt")).toList();
                if (saved.size() != 1 || !Files.readString(saved.getFirst().resolveSibling("set.txt")).equals(SET.toString())
                        || !local.createTag(context, ORIGIN).equals(NbtIo.readCompressed(saved.getFirst(), NbtAccounter.unlimitedHeap())))
                    throw new AssertionError("reload disk layout " + saved);
            }
            System.out.printf("ASP_REMOTE_RELOAD_OK oldFirst=%s pieces=%d remote=%d installThread=%s%n",
                    oldFirst, local.getPieces().size(), remote.size(), fresh.installThread);
        } finally {
            gate = null;
            old.release.complete(null);
            fresh.release.complete(null);
        }
    }
}
