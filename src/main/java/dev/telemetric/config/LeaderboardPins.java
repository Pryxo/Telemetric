package dev.telemetric.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import dev.telemetric.Telemetric;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Status leaderboards the player pinned in {@code /tm leaderboard}; they stay at the top of the status list. Global,
 * not per profile: {@link ModPaths#LEADERBOARD_PINS}, a JSON array of status IDs in pin order. Read on first use,
 * written on every change.
 */
public final class LeaderboardPins {

    private static Set<String> ids;

    private LeaderboardPins() {}

    private static Set<String> ids() {
        if (ids != null) return ids;
        ids = new LinkedHashSet<>();
        if (Files.exists(ModPaths.LEADERBOARD_PINS)) {
            try {
                JsonElement root = JsonParser.parseString(Files.readString(ModPaths.LEADERBOARD_PINS, StandardCharsets.UTF_8));
                if (root.isJsonArray()) {
                    for (JsonElement e : root.getAsJsonArray()) if (e.isJsonPrimitive()) ids.add(e.getAsString());
                }
            } catch (Exception e) {
                Telemetric.LOGGER.warn("Could not read {}", ModPaths.LEADERBOARD_PINS, e);
                AtomicFiles.backupCorrupt(ModPaths.LEADERBOARD_PINS);
            }
        }
        return ids;
    }

    public static synchronized boolean isPinned(String id) {
        return ids().contains(id);
    }

    /** Pinned IDs, oldest pin first. */
    public static synchronized List<String> all() {
        return new ArrayList<>(ids());
    }

    /** Pins or unpins {@code id} and saves. */
    public static synchronized void toggle(String id) {
        if (!ids().remove(id)) ids.add(id);
        save();
    }

    private static void save() {
        JsonArray arr = new JsonArray();
        ids.forEach(arr::add);
        try {
            AtomicFiles.writeString(ModPaths.LEADERBOARD_PINS, arr.toString());
        } catch (Exception e) {
            Telemetric.LOGGER.warn("Could not write {}", ModPaths.LEADERBOARD_PINS, e);
        }
    }
}
