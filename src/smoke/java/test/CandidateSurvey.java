package test;

import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.placement.*;

/** Measures placement eligibility only. Never requests chunks or calls Structure.generate. */
final class CandidateSurvey {
    static final boolean ENABLED = Boolean.getBoolean("asp.candidateSurvey");
    private static final int[] RADII = {8, 32, 40, 64, 128, 256};
    private static final int[] MOVES = {1, 16, 32};

    static void run(MinecraftServer server) {
        int dimensions = 0;
        var types = new TreeSet<String>();
        for (var level : server.getAllLevels()) {
            dimensions++;
            var dim = level.dimension().location();
            var state = level.getChunkSource().getGeneratorState();
            var candidates = new settingdust.async_structure_placer.CandidateOrigins(state);
            compareRanges(level, candidates);
            var totals = new int[RADII.length][2 + 2 * MOVES.length];
            for (var holder : state.possibleStructureSets()) {
                var id = holder.unwrapKey().orElseThrow().location();
                var placement = holder.value().placement();
                var members = new TreeSet<String>();
                for (var entry : holder.value().structures()) {
                    var name = entry.structure().value().getClass().getSimpleName();
                    members.add(name);
                    types.add(name);
                }
                var origins = new LinkedHashSet<ChunkPos>();
                int max = RADII[RADII.length - 1], east = max + MOVES[MOVES.length - 1];
                if (placement instanceof RandomSpreadStructurePlacement spread) {
                    int step = spread.spacing();
                    for (int x = Math.floorDiv(-max, step); x <= east / step; x++)
                        for (int z = Math.floorDiv(-max, step); z <= max / step; z++)
                            origins.add(spread.getPotentialStructureChunk(level.getSeed(), x * step, z * step));
                } else if (placement instanceof ConcentricRingsStructurePlacement rings) {
                    origins.addAll(Objects.requireNonNull(state.getRingPositionsFor(rings)));
                } else throw new AssertionError(placement);

                var rows = new int[RADII.length][totals[0].length];
                var check = new HashSet<ChunkPos>();
                for (var p : origins) {
                    boolean eligible = placement.isStructureChunk(state, p.x, p.z);
                    if (eligible && Math.max(Math.abs(p.x), Math.abs(p.z)) <= 40) check.add(p);
                    for (int i = 0; i < RADII.length; i++) {
                        int r = RADII[i];
                        if (Math.abs(p.z) > r) continue;
                        boolean inside = Math.abs(p.x) <= r;
                        if (inside) rows[i][0]++;
                        if (!eligible) continue;
                        if (inside) rows[i][1]++;
                        for (int j = 0; j < MOVES.length; j++)
                            if (Math.abs(p.x - MOVES[j]) <= r) rows[i][2 + j * 2 + (inside ? 0 : 1)]++;
                    }
                }
                for (int x = -40; x <= 40; x++) for (int z = -40; z <= 40; z++)
                    if (placement.isStructureChunk(state, x, z) != check.remove(new ChunkPos(x, z)))
                        throw new AssertionError(id + " at " + x + "," + z);
                if (!check.isEmpty()) throw new AssertionError(check);
                // Keep the independent grid/ring enumeration above as the ordering oracle.
                for (int radius : RADII) {
                    var center = new ChunkPos(0, 0);
                    var expected = origins.stream().filter(p -> center.getChessboardDistance(p) <= radius
                            && placement.isStructureChunk(state, p.x, p.z)).toList();
                    for (int min : new int[] {0, 9}) {
                        var actual = new ArrayList<ChunkPos>();
                        candidates.forEach(placement, center, radius, min, (pos, distance) -> {
                            if (distance != center.getChessboardDistance(pos) || !candidates.contains(placement, pos))
                                throw new AssertionError(id + " invalid candidate " + pos);
                            actual.add(pos);
                            return kotlin.Unit.INSTANCE;
                        });
                        if (!actual.equals(expected.stream().filter(p -> center.getChessboardDistance(p) >= min).toList()))
                            throw new AssertionError(id + " candidate order or coverage " + min + ".." + radius);
                    }
                }
                System.out.printf("ASP_SET dim=%s id=%s classes=%s placement=%s%n", dim, id, members, placement.getClass().getSimpleName());
                for (int i = 0; i < RADII.length; i++) {
                    for (int j = 0; j < rows[i].length; j++) totals[i][j] += rows[i][j];
                    System.out.printf("ASP_CAND dim=%s id=%s r=%d counts=%s%n", dim, id, RADII[i], Arrays.toString(rows[i]));
                }
            }
            for (int i = 0; i < RADII.length; i++)
                System.out.printf("ASP_TOTAL dim=%s seed=%d r=%d counts=%s%n", dim, level.getSeed(), RADII[i], Arrays.toString(totals[i]));
        }
        if (dimensions != 3 || types.size() != net.minecraft.core.registries.BuiltInRegistries.STRUCTURE_TYPE.size())
            throw new AssertionError("dimensions=" + dimensions + " types=" + types);
        System.out.println("ASP_SURVEY_OK " + types);
    }

    private record Target(Object set, ChunkPos pos, int score) {}
    private record Group(Object id, RandomSpreadStructurePlacement placement, int radius) {}

    // Read the live catalog without adding public production APIs for a smoke experiment.
    private static Object getter(Object instance, String name) throws ReflectiveOperationException {
        var method = instance.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(instance);
    }

    private static void compareRanges(net.minecraft.server.level.ServerLevel level,
                                      settingdust.async_structure_placer.CandidateOrigins origins) {
        try (var plans = new settingdust.async_structure_placer.WorldPlans(level)) {
            var predicted = (Map<?, ?>) getter(plans, "getPredictedGroups");
            var groups = new ArrayList<Group>();
            for (var entry : predicted.entrySet()) {
                var group = entry.getValue();
                groups.add(new Group(entry.getKey(), (RandomSpreadStructurePlacement) getter(group, "getPlacement"),
                        (int) getter(group, "getRadius")));
            }
            var targets = plans.getClass().getDeclaredMethod("targets", Set.class);
            targets.setAccessible(true);
            for (var start : List.of(new ChunkPos(0, 0), new ChunkPos(-128, -64), new ChunkPos(10828, 2))) {
                for (int lead : new int[]{64, 128, 256}) {
                    int total = 0, selected = 0, full = 0, changed = 0, beyond = 0, maxScore = -1;
                    var unique = new HashSet<Target>();
                    var bySet = new TreeMap<String, Integer>();
                    for (int dx = 0; dx <= 96; dx++) {
                        var player = new ChunkPos(start.x + dx, start.z);
                        var ranked = new ArrayList<Target>();
                        for (var group : groups) {
                            origins.forEach(group.placement, player, group.radius + lead, 0, (pos, distance) -> {
                                ranked.add(new Target(group.id, pos, distance - group.radius));
                                return kotlin.Unit.INSTANCE;
                            });
                        }
                        ranked.sort(Comparator.comparingInt(Target::score));
                        var top = ranked.subList(0, Math.min(64, ranked.size()));
                        var baseline = new ArrayList<Target>();
                        for (var key : (Set<?>) targets.invoke(plans, Set.of(player))) {
                            var pos = (ChunkPos) getter(key, "getPos");
                            var id = getter(key, "getId");
                            int radius = (int) getter(predicted.get(id), "getRadius");
                            baseline.add(new Target(id, pos, player.getChessboardDistance(pos) - radius));
                        }
                        if (!top.subList(0, baseline.size()).equals(baseline) || lead == 64 && !top.equals(baseline))
                            throw new AssertionError("production order " + player + " lead=" + lead);
                        total += ranked.size();
                        selected += top.size();
                        if (baseline.size() == 64) full++;
                        if (!top.equals(baseline)) changed++;
                        for (var t : top) {
                            if (t.score > 64) beyond++;
                            maxScore = Math.max(maxScore, t.score);
                            if (unique.add(new Target(t.set, t.pos, 0))) bySet.merge(t.set.toString(), 1, Integer::sum);
                        }
                    }
                    System.out.printf("ASP_RANGE dim=%s start=%d,%d lead=%d groups=%d total=%d selected=%d full64=%d changed=%d beyond=%d maxScore=%d unique=%d sets=%s%n",
                            level.dimension().location(), start.x, start.z, lead, groups.size(), total, selected, full,
                            changed, beyond, maxScore, unique.size(), bySet);
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
