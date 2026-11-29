package dev.telemetric.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import dev.telemetric.Telemetric;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Modules the user has already seen in the ClickGUI. A module that isn't in here is "new" and gets the NEW highlight
 * until its row is hovered. Global, not per profile: {@code config/telemetric/settings/seen_modules.json}, a JSON
 * array of module names.
 * <p>
 * First run (no file yet): a fresh install marks every module as seen (no wall of NEW badges); an existing install
 * marks only the modules its saved profiles already know, so the modules this update added show as new.
 */
public final class SeenModules {

    private static final Path FILE = ModPaths.SETTINGS.resolve("seen_modules.json");
    private static Set<String> names = new LinkedHashSet<>();
    private static boolean dirty;

    private SeenModules() {}

    /**
     * Loads the file, or seeds it on the first run.
     *
     * @param all   every registered module name
     * @param known module names found in the saved profiles before this start (empty = fresh install)
     */
    public static synchronized void init(Collection<String> all, Collection<String> known) {
        names = new LinkedHashSet<>();
        if (Files.exists(FILE)) {
            try {
                JsonElement root = JsonParser.parseString(Files.readString(FILE, StandardCharsets.UTF_8));
                if (root.isJsonArray()) {
                    for (JsonElement e : root.getAsJsonArray()) if (e.isJsonPrimitive()) names.add(e.getAsString());
                    return;
                }
            } catch (Exception e) {
                Telemetric.LOGGER.warn("Could not read {}", FILE, e);
                AtomicFiles.backupCorrupt(FILE);
            }
            names.addAll(all); // unreadable: better no badges than all badges
        } else {
            names.addAll(known.isEmpty() ? all : known);
        }
        dirty = true;
        save();
    }

    public static synchronized boolean isNew(String module) {
        return !names.contains(module);
    }

    public static synchronized void markSeen(String module) {
        if (names.add(module)) dirty = true;
    }

    /** Writes pending changes (called when the ClickGUI closes and on shutdown). */
    public static synchronized void save() {
        if (!dirty) return;
        JsonArray arr = new JsonArray();
        names.forEach(arr::add);
        try {
            AtomicFiles.writeString(FILE, arr.toString());
            dirty = false;
        } catch (Exception e) {
            Telemetric.LOGGER.warn("Could not write {}", FILE, e);
        }
    }
}
