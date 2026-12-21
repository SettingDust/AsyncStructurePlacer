package test;

import java.lang.management.ManagementFactory;
import java.util.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/** Exclusive intervals. The task retains only scalar measurements, never a world or start. */
public final class PlacementTimes {
    private static final java.lang.management.ThreadMXBean CPU = ManagementFactory.getThreadMXBean();
    private static final ThreadLocal<PlacementTimes> ACTIVE = new ThreadLocal<>();
    private static final String[] NAMES = {"rest", "index", "piece", "template", "process", "write", "after",
            "edge", "neighbor", "entity", "mirror", "rotate"};
    private final long[] wall = new long[NAMES.length], cpu = new long[NAMES.length];
    private final int[] count = new int[NAMES.length], stack = new int[64];
    private int depth, candidates, written;
    private long lastWall, lastCpu;
    private final String id, origin;
    private final int total;
    private final PlacementTimes previous;

    public PlacementTimes(WorldGenLevel level, StructureStart start) {
        previous = ACTIVE.get();
        id = String.valueOf(level.registryAccess().registryOrThrow(Registries.STRUCTURE).getKey(start.getStructure()));
        var p = start.getChunkPos();
        origin = p.x + "," + p.z;
        candidates = total = start.getPieces().size();
        ACTIVE.set(this);
        lastCpu = CPU.getCurrentThreadCpuTime();
        if (lastCpu < 0) throw new AssertionError("thread CPU unavailable");
        lastWall = System.nanoTime();
    }

    private void charge() {
        long now = System.nanoTime(), cycles = CPU.getCurrentThreadCpuTime();
        wall[stack[depth]] += now - lastWall;
        cpu[stack[depth]] += cycles - lastCpu;
        lastWall = now;
        lastCpu = cycles;
    }

    public static void enter(int part) {
        var t = ACTIVE.get();
        if (t == null) return;
        t.charge();
        t.stack[++t.depth] = part;
        t.count[part]++;
    }
    public static void leave(int part, int value) {
        var t = ACTIVE.get();
        if (t == null) return;
        if (t.stack[t.depth] != part) throw new AssertionError("unbalanced placement " + part);
        t.charge();
        t.depth--;
        if (part == 1) t.candidates = value;
        if (part == 5) t.written += value;
    }
    public static void finish() {
        var t = ACTIVE.get();
        t.charge();
        if (t.depth != 0) throw new AssertionError("unfinished placement");
        if (t.previous == null) ACTIVE.remove(); else ACTIVE.set(t.previous);
    }

    public void report(String owner, long grant, long zero, long waiter, int seq) {
        var line = new StringBuilder(String.format(Locale.ROOT,
                "ASP_PLACE waiter=%d owner=%s grantNs=%d seq=%d id=%s origin=%s total=%d candidates=%d written=%d",
                (int)waiter, owner, grant-zero, seq, id, origin, total, candidates, written));
        for (int i = 0; i < NAMES.length; i++)
            line.append(" ").append(NAMES[i]).append("=").append(count[i]).append("/").append(wall[i]).append("/").append(cpu[i]);
        System.out.println(line);
    }
}