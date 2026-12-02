package dev.telemetric.sound;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sound Finder: while recording, remembers every sound event the game plays (one entry per id, with how often and when
 * it was last heard), so the Sound Editor can list them and you can find the one you want to replace. In memory only.
 */
public final class SoundRecorder {

    /** Oldest ids are dropped past this. */
    public static final int MAX_SOUNDS = 500;

    /** One recorded sound event. */
    public record Heard(String id, int count, long firstMs, long lastMs) {}

    private static final Map<String, Heard> HEARD = new LinkedHashMap<>();
    private static volatile boolean recording;
    private static volatile int version;

    private SoundRecorder() {}

    public static boolean recording() {
        return recording;
    }

    public static void setRecording(boolean on) {
        recording = on;
        version++;
    }

    /** Called for every sound the game starts (not the Sound Editor's own previews). */
    public static synchronized void record(String id) {
        if (!recording || id == null) return;
        long now = System.currentTimeMillis();
        Heard old = HEARD.get(id);
        if (old == null) {
            if (HEARD.size() >= MAX_SOUNDS) {
                String oldest = null;
                long t = Long.MAX_VALUE;
                for (Heard h : HEARD.values()) if (h.lastMs() < t) { t = h.lastMs(); oldest = h.id(); }
                HEARD.remove(oldest);
            }
            HEARD.put(id, new Heard(id, 1, now, now));
        } else {
            HEARD.put(id, new Heard(id, old.count() + 1, old.firstMs(), now));
        }
        version++;
    }

    public static synchronized void clear() {
        HEARD.clear();
        version++;
    }

    public static synchronized Heard get(String id) {
        return HEARD.get(id);
    }

    public static synchronized int size() {
        return HEARD.size();
    }

    /** Newest first by when it was first heard, so tiles only move when a sound you haven't heard yet plays. */
    public static synchronized List<Heard> newestFirst() {
        List<Heard> out = new ArrayList<>(HEARD.values());
        out.sort(Comparator.comparingLong(Heard::firstMs).reversed());
        return out;
    }

    /** Most played first (ties: heard most recently first). */
    public static synchronized List<Heard> mostPlayed() {
        List<Heard> out = new ArrayList<>(HEARD.values());
        out.sort(Comparator.comparingInt(Heard::count).reversed()
                .thenComparing(Comparator.comparingLong(Heard::lastMs).reversed()));
        return out;
    }

    /** Bumps on every change (new sound, clear, start/stop). */
    public static int version() {
        return version;
    }

    /** "3s ago", "2m ago", "1h ago". */
    public static String ago(long ms) {
        long s = Math.max(0, (System.currentTimeMillis() - ms) / 1000);
        if (s < 60) return s + "s ago";
        if (s < 3600) return s / 60 + "m ago";
        return s / 3600 + "h ago";
    }
}
