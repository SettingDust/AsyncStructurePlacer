package test;

import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.world.level.ChunkPos;

/** Record events without logging or resolving keys on scheduler threads. */
public final class AdmissionTrace {
    private record Event(long time, String action, Object value) {}
    private final Queue<Event> events = new ConcurrentLinkedQueue<>();

    public static void event(String action, Object value) {
        var trace = Route.admission();
        if (trace != null) trace.events.add(new Event(System.nanoTime(), action, value));
    }

    private static String name(Object key) {
        var pos = (ChunkPos) Route.read(key, "getPos");
        return Route.read(key, "getId") + "/" + pos.x + "," + pos.z;
    }

    void report(long zero) {
        var sorted = new ArrayList<>(events);
        sorted.sort(Comparator.comparingLong(Event::time));
        int submissions = 0;
        Object candidate = null;
        boolean slot = false;
        for (var e : sorted) {
            var value = e.value;
            switch (e.action) {
                case "rank" -> {
                    var list = (Set<?>)value;
                    value = String.join(";", list.stream().map(AdmissionTrace::name).toList());
                }
                case "acquire" -> {
                    if (candidate != null) throw new AssertionError("concurrent candidate loops");
                    candidate = value;
                }
                case "slot" -> slot = true;
                case "submit", "skip" -> {
                    if (!slot || candidate == null || (value != null && !value.equals(candidate)))
                        throw new AssertionError("admission order " + e.action);
                    if (value != null) submissions++;
                    value = candidate;
                    candidate = null;
                    slot = false;
                }
            }
            if (value != null && !e.action.equals("rank")) value = name(value);
            System.out.printf(Locale.ROOT, "ASP_GATE us=%d action=%s value=%s%n",
                    (e.time - zero) / 1000, e.action, value);
        }
        if (submissions == 0) throw new AssertionError("no observed admission");
    }
}