package test;

import jdk.jfr.consumer.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

/** Standalone reader for recordings produced by -PentityTrace. All times are microseconds. */
public final class EntityReport {
    private static long tid(RecordedEvent e) {
        var thread = e.getThread();
        return thread == null ? -1 : thread.getJavaThreadId();
    }

    public static void main(String[] args) throws Exception {
        for (var file : args) read(Path.of(file));
    }

    private static void read(Path file) throws Exception {
        var phases = new ArrayList<RecordedEvent>();
        var events = new HashMap<Long, List<RecordedEvent>>();
        var global = new ArrayList<RecordedEvent>();
        try (var input = new RecordingFile(file)) {
            while (input.hasMoreEvents()) {
                var e = input.readEvent();
                switch (e.getEventType().getName()) {
                    case "asp.EntityPhase" -> phases.add(e);
                    case "jdk.JavaMonitorEnter", "jdk.ThreadPark", "jdk.JavaMonitorWait", "jdk.ClassLoad" ->
                            events.computeIfAbsent(tid(e), k -> new ArrayList<>()).add(e);
                    case "jdk.GCPhasePause", "jdk.SafepointBegin", "jdk.SafepointEnd" -> global.add(e);
                }
            }
        }
        if (phases.isEmpty()) throw new IllegalStateException("no entity phases in " + file);
        phases.sort(Comparator.comparing(RecordedEvent::getStartTime));
        var zero = phases.getFirst().getStartTime();
        for (var p : phases) {
            long start = Duration.between(zero, p.getStartTime()).toNanos() / 1000;
            long wall = p.getDuration().toNanos() / 1000;
            System.out.printf("P %d %d %s %s %s %s %s %d %d%n", start, tid(p), p.getString("structure"),
                    p.getString("origin").replace(" ", ""), p.getString("chunk").replace(" ", ""),
                    p.getString("type"), p.getString("phase"), wall, p.getLong("cpu") / 1000);
            if (wall < 1000) continue;
            for (var e : events.getOrDefault(tid(p), List.of())) match(zero, p, e);
            for (var e : global) match(zero, p, e);
        }
    }

    private static void match(java.time.Instant zero, RecordedEvent p, RecordedEvent e) {
        var start = p.getStartTime().isAfter(e.getStartTime()) ? p.getStartTime() : e.getStartTime();
        var end = p.getEndTime().isBefore(e.getEndTime()) ? p.getEndTime() : e.getEndTime();
        if (!start.isBefore(end)) return;
        String detail = e.hasField("monitorClass") ? e.getClass("monitorClass").getName()
                : e.hasField("loadedClass") ? e.getClass("loadedClass").getName() : "-";
        String frames = e.getStackTrace() == null ? "-" : e.getStackTrace().getFrames().stream().limit(10)
                .map(f -> f.getMethod().getType().getName() + "." + f.getMethod().getName())
                .collect(java.util.stream.Collectors.joining(","));
        System.out.printf("E %s %d %d %s %s%n", e.getEventType().getName(),
                Duration.between(zero, start).toNanos() / 1000, Duration.between(zero, end).toNanos() / 1000, detail, frames);
    }
}