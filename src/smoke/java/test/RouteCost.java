package test;

import java.lang.management.ManagementFactory;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;

/** Synchronous thread deltas, scoped to the instrumented normal-terrain route. */
public final class RouteCost {
    private static final com.sun.management.ThreadMXBean THREADS =
            ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean.class);
    private static final com.sun.management.OperatingSystemMXBean OS =
            ManagementFactory.getPlatformMXBean(com.sun.management.OperatingSystemMXBean.class);
    private static final ThreadLocal<Span> RANK = new ThreadLocal<>();
    private static volatile RouteCost current;
    private final LongAdder count = new LongAdder(), wall = new LongAdder(), cpu = new LongAdder(),
            bytes = new LongAdder(), layoutCpu = new LongAdder(), layoutBytes = new LongAdder();
    private final long start = System.nanoTime(), process = OS.getProcessCpuTime(), allocated = THREADS.getTotalThreadAllocatedBytes();

    public static void start() {
        if (!Boolean.getBoolean("asp.routeCost")) return;
        if (!THREADS.isThreadCpuTimeEnabled() || !THREADS.isThreadAllocatedMemoryEnabled())
            throw new IllegalStateException("thread counters unavailable");
        current = new RouteCost();
    }

    private record Span(RouteCost owner, long wall, long cpu, long bytes) {}

    public static void beginRank() {
        var owner = current;
        if (owner != null) RANK.set(new Span(owner, System.nanoTime(), THREADS.getCurrentThreadCpuTime(),
                THREADS.getCurrentThreadAllocatedBytes()));
    }

    public static void endRank() {
        if (current == null) return;
        var span = RANK.get();
        if (span == null) return;
        RANK.remove();
        var owner = span.owner;
        owner.wall.add(System.nanoTime() - span.wall);
        owner.cpu.add(THREADS.getCurrentThreadCpuTime() - span.cpu);
        owner.bytes.add(THREADS.getCurrentThreadAllocatedBytes() - span.bytes);
        owner.count.increment();
    }

    static long allocated() { return current == null ? -1 : THREADS.getCurrentThreadAllocatedBytes(); }

    static void layout(long bytes, long cpu) {
        var owner = current;
        if (owner == null || bytes < 0) return;
        owner.layoutCpu.add(cpu);
        owner.layoutBytes.add(THREADS.getCurrentThreadAllocatedBytes() - bytes);
    }

    static void stop() {
        var r = current;
        current = null;
        if (r == null) return;
        System.out.printf(Locale.ROOT, "ASP_COST wallMs=%.3f processMs=%.3f bytes=%d ranks=%d rankWallMs=%.3f rankCpuMs=%.3f rankBytes=%d layoutCpuMs=%.3f layoutBytes=%d%n",
                (System.nanoTime()-r.start)/1e6, (OS.getProcessCpuTime()-r.process)/1e6,
                THREADS.getTotalThreadAllocatedBytes()-r.allocated, r.count.sum(), r.wall.sum()/1e6,
                r.cpu.sum()/1e6, r.bytes.sum(), r.layoutCpu.sum()/1e6, r.layoutBytes.sum());
    }
}