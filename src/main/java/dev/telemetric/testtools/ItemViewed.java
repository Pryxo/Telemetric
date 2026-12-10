package dev.telemetric.testtools;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.telemetric.Telemetric;
import dev.telemetric.config.ModPaths;
import dev.telemetric.ui.notification.Toasts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Item Explorer "Viewed": the item ids you marked as seen ({@code saved/item-explorer-viewed.json}). Every id of
 * {@code /realm item list} that is not in it is <i>new</i> and listed at the top of the explorer's sidebar until you
 * press Viewed. The first list ever received becomes the baseline (nothing is new on first use).
 */
public final class ItemViewed {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static Set<String> seen;
    private static boolean hasFile;
    private static List<String> fresh = List.of();
    private static Set<String> freshSet = Set.of();
    private static int freshVersion = -1, seenRev, freshRev = -1;
    private static int toastedVersion = -1;

    private ItemViewed() {}

    private static synchronized void load() {
        if (seen != null) return;
        seen = new HashSet<>();
        if (!Files.exists(ModPaths.ITEM_VIEWED)) return;
        try {
            JsonElement root = JsonParser.parseString(Files.readString(ModPaths.ITEM_VIEWED, StandardCharsets.UTF_8));
            JsonElement arr = root.isJsonObject() ? root.getAsJsonObject().get("items") : null;
            if (arr != null && arr.isJsonArray()) for (JsonElement e : arr.getAsJsonArray()) seen.add(e.getAsString());
            hasFile = true;
        } catch (Exception e) {
            Telemetric.LOGGER.warn("Could not read {}", ModPaths.ITEM_VIEWED, e);
        }
    }

    private static synchronized void save() {
        JsonArray arr = new JsonArray();
        for (String id : new TreeSet<>(seen)) arr.add(id);
        JsonObject root = new JsonObject();
        root.add("items", arr);
        try {
            Files.createDirectories(ModPaths.ITEM_VIEWED.getParent());
            Files.writeString(ModPaths.ITEM_VIEWED, GSON.toJson(root), StandardCharsets.UTF_8);
            hasFile = true;
        } catch (IOException e) {
            Telemetric.LOGGER.warn("Could not save {}", ModPaths.ITEM_VIEWED, e);
        }
    }

    /** Items of the current list you haven't marked as viewed, in list order. */
    public static synchronized List<String> newItems() {
        load();
        List<String> items = RealmCatalog.items();
        if (items.isEmpty()) return List.of();
        if (!hasFile) { // first list ever: everything there now is the baseline
            seen.addAll(items);
            seenRev++;
            save();
        }
        if (freshVersion != RealmCatalog.version() || freshRev != seenRev) {
            List<String> out = new ArrayList<>();
            for (String id : items) if (!seen.contains(id)) out.add(id);
            fresh = List.copyOf(out);
            freshSet = Set.copyOf(out);
            freshVersion = RealmCatalog.version();
            freshRev = seenRev;
        }
        return fresh;
    }

    public static boolean isNew(String id) {
        newItems();
        return freshSet.contains(id);
    }

    /** Marks every item of the current list as viewed (they stop being new). */
    public static synchronized void markViewed() {
        load();
        seen.addAll(RealmCatalog.items());
        seenRev++;
        save();
    }

    /** Called when a new item list arrives: one toast per list that has new items. */
    static void onList() {
        List<String> n = newItems();
        if (n.isEmpty() || toastedVersion == RealmCatalog.version()) return;
        toastedVersion = RealmCatalog.version();
        Toasts.info(n.size() + " new item" + (n.size() == 1 ? "" : "s") + " in /realm item list");
    }
}
