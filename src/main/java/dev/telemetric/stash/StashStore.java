package dev.telemetric.stash;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonWriter;
import dev.telemetric.Telemetric;
import dev.telemetric.config.AtomicFiles;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Saved stash pages, kept in {@code config/telemetric/saved/stash.json} per player UUID and per {@link StashMode}.
 * <pre>{@code
 * { "version": 1, "players": { "<uuid>": { "normal": { "pageCount": 9,
 *     "pages": { "1": { "savedAt": 1731550000000, "slots": [ <item json or null> x45 ] } } } } } }
 * }</pre>
 * The item JSON is the vanilla {@code ItemStack} codec output (see {@code StashAdapter}).
 */
public final class StashStore {

    private static final int VERSION = 1;

    private final Path file;
    private final Map<String, EnumMap<StashMode, StashBook>> players = new HashMap<>();
    private boolean loaded;
    /** Volatile: a failed write on the saver thread sets it again. */
    private volatile boolean dirty;
    /** Writes the file off the client thread: a full stash is several MB and closing it would stutter otherwise. */
    private final ExecutorService saver = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "telemetric-stash-save");
        t.setDaemon(true);
        return t;
    });

    public StashStore(Path file) {
        this.file = file;
    }

    public StashBook book(String player, StashMode mode) {
        ensureLoaded();
        return players.computeIfAbsent(player, k -> new EnumMap<>(StashMode.class))
                .computeIfAbsent(mode, k -> new StashBook());
    }

    public void markDirty() { dirty = true; }

    /** Writes unsaved changes in the background. A failed write stays dirty, so the next save tries again. */
    public void saveIfDirty() {
        if (!dirty) return;
        dirty = false;
        String json;
        try {
            json = toJson(); // on the caller's (client) thread: the books aren't thread-safe
        } catch (IOException e) {
            dirty = true;
            Telemetric.LOGGER.error("Could not serialise the stash", e);
            return;
        }
        saver.execute(() -> {
            try {
                AtomicFiles.writeString(file, json);
            } catch (IOException | RuntimeException e) {
                dirty = true;
                Telemetric.LOGGER.error("Could not save {}", file, e);
            }
        });
    }

    /** Game exit: saves and waits (at most 5 s) until everything is on disk. */
    public void saveNow() {
        saveIfDirty();
        try {
            saver.submit(() -> { }).get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            Telemetric.LOGGER.warn("Stash save didn't finish in time: {}", e.toString());
        }
    }

    private String toJson() throws IOException {
        StringWriter out = new StringWriter();
        try (JsonWriter w = new JsonWriter(out)) {
            w.beginObject().name("version").value(VERSION).name("players").beginObject();
            for (Map.Entry<String, EnumMap<StashMode, StashBook>> player : players.entrySet()) {
                w.name(player.getKey()).beginObject();
                for (Map.Entry<StashMode, StashBook> book : player.getValue().entrySet()) {
                    w.name(book.getKey().key());
                    writeBook(w, book.getValue());
                }
                w.endObject();
            }
            w.endObject().endObject();
        }
        return out.toString();
    }

    private static void writeBook(JsonWriter w, StashBook book) throws IOException {
        w.beginObject().name("pageCount").value(book.pageCount());
        if (book.isKnownEmpty()) w.name("empty").value(true);
        w.name("pages").beginObject();
        for (Map.Entry<Integer, StashPage> e : book.pages().entrySet()) {
            StashPage page = e.getValue();
            w.name(Integer.toString(e.getKey())).beginObject().name("savedAt").value(page.savedAt());
            w.name("slots").beginArray();
            for (int i = 0; i < StashPage.SLOTS; i++) {
                String item = page.slot(i);
                if (item == null) w.nullValue();
                else w.jsonValue(item); // already JSON text
            }
            w.endArray().endObject();
        }
        w.endObject();
        if (!book.names().isEmpty()) {
            w.name("names").beginObject();
            for (Map.Entry<Integer, String> e : book.names().entrySet()) {
                w.name(Integer.toString(e.getKey())).value(e.getValue());
            }
            w.endObject();
        }
        w.endObject();
    }

    private void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        if (!Files.isRegularFile(file)) return;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject playersJson = root.getAsJsonObject("players");
            if (playersJson == null) return;
            for (Map.Entry<String, JsonElement> pe : playersJson.entrySet()) {
                EnumMap<StashMode, StashBook> books = new EnumMap<>(StashMode.class);
                for (Map.Entry<String, JsonElement> be : pe.getValue().getAsJsonObject().entrySet()) {
                    StashMode mode = StashMode.byKey(be.getKey());
                    if (mode != null) books.put(mode, bookFromJson(be.getValue().getAsJsonObject()));
                }
                players.put(pe.getKey(), books);
            }
        } catch (RuntimeException | IOException e) {
            Telemetric.LOGGER.error("Could not read {} — starting with an empty stash cache", file, e);
            AtomicFiles.backupCorrupt(file);
        }
    }

    private static StashBook bookFromJson(JsonObject b) {
        StashBook book = new StashBook();
        JsonObject pages = b.getAsJsonObject("pages");
        if (pages != null) {
            for (Map.Entry<String, JsonElement> e : pages.entrySet()) {
                int index;
                try {
                    index = Integer.parseInt(e.getKey());
                } catch (NumberFormatException ex) {
                    continue;
                }
                JsonObject pj = e.getValue().getAsJsonObject();
                JsonArray arr = pj.getAsJsonArray("slots");
                if (arr == null) continue;
                String[] slots = new String[StashPage.SLOTS];
                for (int i = 0; i < Math.min(arr.size(), StashPage.SLOTS); i++) {
                    JsonElement el = arr.get(i);
                    slots[i] = el == null || el.isJsonNull() ? null : el.toString();
                }
                long savedAt = pj.has("savedAt") ? pj.get("savedAt").getAsLong() : 0L;
                book.put(index, new StashPage(slots, savedAt));
            }
        }
        if (b.has("pageCount")) book.setPageCount(b.get("pageCount").getAsInt());
        if (b.has("empty") && b.get("empty").getAsBoolean() && book.pageCount() == 0) book.markEmpty();
        JsonObject names = b.getAsJsonObject("names");
        if (names != null) {
            for (Map.Entry<String, JsonElement> e : names.entrySet()) {
                try {
                    book.setName(Integer.parseInt(e.getKey()), e.getValue().getAsString());
                } catch (RuntimeException ignored) {
                    // skip a broken entry
                }
            }
        }
        return book;
    }
}
