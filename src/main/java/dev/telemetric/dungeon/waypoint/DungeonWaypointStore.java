package dev.telemetric.dungeon.waypoint;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.telemetric.Telemetric;
import dev.telemetric.config.AtomicFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Every Dungeon Waypoint, grouped by dungeon <b>name</b> (never by dimension: Telos puts the same dungeon in different
 * dimensions). Kept in {@code config/telemetric/custom/dungeon-waypoints.json}:
 * <pre>
 * { "version": 1, "dungeons": { "goblinlair": { "name": "Goblin Lair", "waypoints": [ {…}, … ] } } }
 * </pre>
 * Client thread only. Changes are saved by {@link #saveIfDirty()}.
 */
public final class DungeonWaypointStore {

    /** One dungeon's waypoints, in list order. */
    public record Dungeon(String name, List<DungeonWaypoint> waypoints) {}

    private final Path file;
    private final Map<String, Dungeon> dungeons = new LinkedHashMap<>();
    private boolean loaded, dirty;

    public DungeonWaypointStore(Path file) {
        this.file = file;
    }

    /** Lower-case letters and digits, leading "The " dropped ("The Aviary" = "aviary"), same as the dungeon rules. */
    public static String key(String dungeonName) {
        return dungeonName == null ? "" : dungeonName.toLowerCase(Locale.ROOT).replaceFirst("^\\s*the\\s+", "")
                .replaceAll("[^a-z0-9]", "");
    }

    /** The waypoints of {@code dungeonName} (live list), empty if none. */
    public List<DungeonWaypoint> of(String dungeonName) {
        load();
        Dungeon d = dungeons.get(key(dungeonName));
        return d == null ? List.of() : d.waypoints();
    }

    /** The dungeon's live list, created if missing. */
    public List<DungeonWaypoint> edit(String dungeonName) {
        load();
        return dungeons.computeIfAbsent(key(dungeonName), k -> new Dungeon(dungeonName, new ArrayList<>())).waypoints();
    }

    /** Names of the dungeons that have at least one waypoint. */
    public List<String> dungeonNames() {
        load();
        List<String> out = new ArrayList<>();
        for (Dungeon d : dungeons.values()) if (!d.waypoints().isEmpty()) out.add(d.name());
        return out;
    }

    public void markDirty() {
        dirty = true;
    }

    public void saveIfDirty() {
        if (!dirty) return;
        dirty = false;
        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        JsonObject all = new JsonObject();
        for (Map.Entry<String, Dungeon> e : dungeons.entrySet()) {
            if (e.getValue().waypoints().isEmpty()) continue;
            all.add(e.getKey(), dungeonJson(e.getValue().name(), e.getValue().waypoints()));
        }
        root.add("dungeons", all);
        try {
            Files.createDirectories(file.getParent());
            AtomicFiles.writeString(file, root.toString());
        } catch (IOException e) {
            Telemetric.LOGGER.error("Could not save {}", file, e);
        }
    }

    private void load() {
        if (loaded) return;
        loaded = true;
        if (!Files.isRegularFile(file)) return;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject all = root.has("dungeons") && root.get("dungeons").isJsonObject()
                    ? root.getAsJsonObject("dungeons") : new JsonObject();
            for (Map.Entry<String, JsonElement> e : all.entrySet()) {
                if (!e.getValue().isJsonObject()) continue;
                Dungeon d = readDungeon(e.getValue().getAsJsonObject(), e.getKey());
                if (d != null) dungeons.put(key(d.name()), d);
            }
        } catch (IOException | RuntimeException e) {
            Telemetric.LOGGER.error("Could not read {}", file, e);
            AtomicFiles.backupCorrupt(file);
        }
    }

    private static JsonObject dungeonJson(String name, List<DungeonWaypoint> list) {
        JsonObject d = new JsonObject();
        d.addProperty("name", name);
        JsonArray arr = new JsonArray();
        for (DungeonWaypoint w : list) arr.add(w.toJson());
        d.add("waypoints", arr);
        return d;
    }

    private static Dungeon readDungeon(JsonObject o, String fallbackName) {
        String name = o.has("name") && o.get("name").isJsonPrimitive() ? o.get("name").getAsString() : fallbackName;
        if (name == null || key(name).isEmpty()) return null;
        List<DungeonWaypoint> list = new ArrayList<>();
        if (o.has("waypoints") && o.get("waypoints").isJsonArray()) {
            for (JsonElement w : o.getAsJsonArray("waypoints")) {
                if (w.isJsonObject()) list.add(DungeonWaypoint.fromJson(w.getAsJsonObject()));
            }
        }
        return new Dungeon(name, list);
    }

    // ---- share (clipboard) ------------------------------------------------------------------------------------------

    /** One dungeon's waypoints as share text: {@code {"name": …, "waypoints": [...]}}. */
    public String export(String dungeonName) {
        return dungeonJson(dungeonName, of(dungeonName)).toString();
    }

    /**
     * Adds the waypoints in share text (from {@link #export}) as new copies, to the dungeon the text names (else
     * {@code fallbackDungeon}). Returns the dungeon and how many were added, or null if the text isn't a share.
     */
    public Dungeon importShare(String text, String fallbackDungeon) {
        JsonObject o;
        try {
            o = JsonParser.parseString(text.trim()).getAsJsonObject();
        } catch (RuntimeException e) {
            return null;
        }
        Dungeon read = readDungeon(o, fallbackDungeon);
        if (read == null || read.waypoints().isEmpty()) return null;
        List<DungeonWaypoint> target = edit(read.name());
        List<DungeonWaypoint> added = new ArrayList<>();
        for (DungeonWaypoint w : read.waypoints()) added.add(w.copy());
        target.addAll(added);
        markDirty();
        return new Dungeon(read.name(), added);
    }
}
