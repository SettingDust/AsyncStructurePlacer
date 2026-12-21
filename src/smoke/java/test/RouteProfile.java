package test;

import jdk.jfr.consumer.*;
import java.nio.file.Path;
import java.util.*;

// Run with java src/smoke/java/test/RouteProfile.java <recordings...>
class RouteProfile {
    public static void main(String[] args) throws Exception {
        for (String name : args) summarize(Path.of(name));
    }

    static void summarize(Path file) throws Exception {
        var samples = new TreeMap<String, Long>();
        var allocations = new TreeMap<String, Long>();
        long pause = 0, longest = 0, pauses = 0, collections = 0;
        try (var reader = new RecordingFile(file)) {
            while (reader.hasMoreEvents()) {
                var event = reader.readEvent();
                switch (event.getEventType().getName()) {
                    case "jdk.GCPhasePause" -> {
                        long ns = event.getDuration().toNanos();
                        pause += ns; longest = Math.max(longest, ns); pauses++;
                    }
                    case "jdk.GarbageCollection" -> collections++;
                    case "jdk.ExecutionSample" -> samples.merge(category(event), 1L, Long::sum);
                    case "jdk.ObjectAllocationSample" -> allocations.merge(category(event), event.getLong("weight"), Long::sum);
                }
            }
        }
        System.out.printf(Locale.ROOT, "%s collections=%d pauses=%d pauseMs=%.2f longestMs=%.2f samples=%s allocationMiB=%s%n",
                file.getFileName(), collections, pauses, pause / 1e6, longest / 1e6, samples,
                allocations.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue() / 1048576).toList());
    }

    static String category(RecordedEvent event) {
        var trace = event.getStackTrace();
        if (trace == null) return "unknown";
        boolean layout = false, height = false, spline = false, chunk = false;
        for (var frame : trace.getFrames()) {
            var method = frame.getMethod();
            if (method == null) continue;
            String type = method.getType().getName(), name = method.getName();
            if (type.endsWith(".WorldPlans") && name.equals("targets")) return "rank";
            layout |= type.equals("test.Route") && name.equals("timed");
            height |= name.equals("getBaseHeight") || name.equals("getFirstFreeHeight") || name.equals("iterateNoiseColumn");
            spline |= type.contains("CubicSpline") || type.contains("DensityFunctions$Spline");
            chunk |= type.contains("ChunkStatusTasks") || type.contains("NoiseBasedChunkGenerator") || type.contains("ChunkStep");
        }
        if (layout && height) return spline ? "heightSpline" : "heightOther";
        if (layout) return "layoutOther";
        return chunk ? "chunk" : "other";
    }
}