package test;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.time.Duration;
import jdk.jfr.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.*;
import net.minecraft.world.level.levelgen.structure.StructureStart;

public final class EntityTimes {
    private static final String OUTPUT = System.getProperty("asp.entityTrace");
    private static final ThreadLocal<Context> CONTEXT = new ThreadLocal<>();
    private static final java.lang.management.ThreadMXBean CPU = ManagementFactory.getThreadMXBean();
    private static Recording recording;
    private static Path destination;

    @Name("asp.EntityPhase") @StackTrace(false)
    public static final class Phase extends Event {
        public String structure, origin, chunk, type, phase;
        public long cpu;
    }

    private static final class Context {
        String structure, origin, chunk, type;
        Phase active;
        boolean loading;
        long since;
        Context parent;
    }

    public static void start(int round, int worlds) throws Exception {
        if (OUTPUT == null) return;
        destination = Path.of(worlds == 1 ? OUTPUT : OUTPUT.replaceFirst("[.]jfr$", "-" + round + ".jfr"));
        recording = new Recording(Configuration.getConfiguration("profile"));
        recording.enable(Phase.class);
        for (String event : new String[]{"JavaMonitorEnter", "JavaMonitorWait", "ThreadPark", "ClassLoad"})
            recording.enable("jdk." + event).withThreshold(Duration.ofMillis(1)).withStackTrace();
        recording.enable("jdk.SafepointBegin");
        recording.enable("jdk.SafepointEnd");
        recording.enable("jdk.GCPhasePause");
        recording.start();
    }

    public static void stop() throws Exception {
        if (recording == null) return;
        try (var r = recording) {
            r.stop();
            r.dump(destination);
        } finally { recording = null; }
    }

    public static void begin(WorldGenLevel level, StructureStart start, ChunkPos chunk) {
        if (OUTPUT == null) return;
        var c = new Context();
        c.parent = CONTEXT.get();
        c.structure = String.valueOf(level.registryAccess().registryOrThrow(Registries.STRUCTURE).getKey(start.getStructure()));
        c.origin = start.getChunkPos().toString();
        c.chunk = chunk.toString();
        CONTEXT.set(c);
    }

    public static void end() {
        if (OUTPUT == null) return;
        var c = CONTEXT.get();
        if (c.active != null) throw new AssertionError("unfinished entity phase");
        if (c.parent == null) CONTEXT.remove(); else CONTEXT.set(c.parent);
    }

    public static void creating(String id) {
        var c = CONTEXT.get();
        if (c == null) return;
        c.type = id;
        phase("create");
    }

    public static void load(boolean entering) {
        var c = CONTEXT.get();
        if (c == null || c.active == null) return;
        if (entering && "create".equals(c.active.phase)) {
            c.loading = true;
            phase("nbt");
        } else if (!entering && c.loading && "nbt".equals(c.active.phase)) {
            c.loading = false;
            phase("resume");
        }
    }

    public static void phase(String name) {
        var c = CONTEXT.get();
        if (c == null) return;
        if (c.active != null) {
            c.active.end();
            c.active.cpu = CPU.getCurrentThreadCpuTime() - c.since;
            c.active.commit();
            c.active = null;
        }
        if (name == null) return;
        var e = new Phase();
        e.structure = c.structure;
        e.origin = c.origin;
        e.chunk = c.chunk;
        e.type = c.type;
        e.phase = name;
        c.active = e;
        c.since = CPU.getCurrentThreadCpuTime();
        e.begin();
    }
}