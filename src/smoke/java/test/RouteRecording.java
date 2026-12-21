package test;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;

/** One recording per world, spanning the route and player cleanup. */
record RouteRecording(Recording recording, Path destination) implements AutoCloseable {
    static RouteRecording start(int round, int worlds) throws Exception {
        String entity = System.getProperty("asp.entityTrace");
        String output = System.getProperty("asp.routeTrace", entity);
        if (output == null) return null;
        Path destination = Path.of(worlds == 1 ? output : output.replaceFirst("[.]jfr$", "-" + round + ".jfr"));
        var recording = new Recording(Configuration.getConfiguration("profile"));
        try {
            if (entity != null) recording.enable(EntityTimes.Phase.class);
            for (String event : new String[]{"JavaMonitorEnter", "JavaMonitorWait", "ThreadPark", "ClassLoad"})
                recording.enable("jdk." + event).withThreshold(Duration.ofMillis(1)).withStackTrace();
            recording.enable("jdk.SafepointBegin");
            recording.enable("jdk.SafepointEnd");
            recording.enable("jdk.GCPhasePause");
            recording.start();
            return new RouteRecording(recording, destination);
        } catch (RuntimeException | Error failure) {
            recording.close();
            throw failure;
        }
    }

    @Override public void close() throws IOException {
        try (var active = recording) {
            active.stop();
            active.dump(destination);
        }
    }
}
