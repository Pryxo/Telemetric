package dev.telemetric.sound;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.telemetric.Telemetric;
import dev.telemetric.config.AtomicFiles;
import dev.telemetric.config.ModPaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The Sound Editor's saved changes: {@code config/telemetric/custom/sound-editor/edits.json} plus the audio files in
 * {@code files/}. Audio files are always stored under a name made from their content hash ({@code <hash>.ogg|wav}),
 * never under the picked file's name. Pure Java.
 * <p>
 * Reads are lock-free (an immutable snapshot, also read from the sound threads); writes happen on the client thread.
 * {@link #version()} goes up on every change so the sound side can rebuild its lookups.
 */
public final class SoundEdits {

    public static final Path DIR = ModPaths.SOUND_EDITOR;
    public static final Path FILES = DIR.resolve("files");
    private static final Path FILE = DIR.resolve("edits.json");

    public static final long MAX_FILE_BYTES = 15L * 1024 * 1024;
    private static final Pattern STORED_NAME = Pattern.compile("[0-9a-f]{20}\\.(ogg|wav)");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static volatile Map<String, SoundEdit> edits = Map.of();
    private static volatile int version;
    private static volatile boolean loaded;

    private SoundEdits() {}

    public static synchronized void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        if (!Files.isRegularFile(FILE)) return;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(FILE, StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject list = root.getAsJsonObject("edits");
            Map<String, SoundEdit> read = new TreeMap<>();
            if (list != null) {
                for (Map.Entry<String, JsonElement> e : list.entrySet()) {
                    SoundEdit edit = fromJson(e.getKey(), e.getValue());
                    if (edit != null && edit.isValid()) read.put(edit.id(), edit);
                }
            }
            edits = Map.copyOf(read);
            version++;
        } catch (IOException | RuntimeException e) {
            Telemetric.LOGGER.warn("Sound Editor edits unreadable, starting empty: {}", e.toString());
            AtomicFiles.backupCorrupt(FILE);
        }
    }

    public static Map<String, SoundEdit> all() {
        if (!loaded) ensureLoaded(); // called on every sound lookup: no lock once loaded
        return edits;
    }

    public static SoundEdit get(String id) {
        return all().get(id);
    }

    public static int version() {
        return version;
    }

    public static void put(SoundEdit edit) {
        putAll(java.util.List.of(edit));
    }

    /** Adds or replaces these edits (invalid ones are skipped) and saves. */
    public static synchronized void putAll(Collection<SoundEdit> add) {
        ensureLoaded();
        Map<String, SoundEdit> next = new TreeMap<>(edits);
        for (SoundEdit e : add) if (e != null && e.isValid()) next.put(e.id(), e);
        commit(next);
    }

    public static synchronized void remove(String id) {
        ensureLoaded();
        if (!edits.containsKey(id)) return;
        Map<String, SoundEdit> next = new TreeMap<>(edits);
        next.remove(id);
        commit(next);
    }

    public static synchronized void clear() {
        ensureLoaded();
        commit(new TreeMap<>());
    }

    private static void commit(Map<String, SoundEdit> next) {
        edits = Map.copyOf(next);
        version++;
        save();
        pruneFiles();
    }

    /**
     * Copies audio data into {@link #FILES} under its content-hash name.
     *
     * @return the stored file name
     * @throws IOException with a message for the player if the data isn't a usable OGG / WAV file
     */
    public static String storeAudio(byte[] data) throws IOException {
        if (data.length > MAX_FILE_BYTES) throw new IOException("File is larger than 15 MB");
        String ext = audioType(data);
        if (ext == null) throw new IOException("Not an OGG or WAV file");
        String name = hash(data) + "." + ext;
        Path target = FILES.resolve(name);
        if (!Files.isRegularFile(target) || Files.size(target) != data.length) {
            Files.createDirectories(FILES);
            Path tmp = FILES.resolve(name + ".tmp");
            Files.write(tmp, data);
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        return name;
    }

    /** The stored audio file for a name from {@link #storeAudio}, or null if the name isn't one of ours. */
    public static Path audioPath(String storedName) {
        return isStoredName(storedName) ? FILES.resolve(storedName) : null;
    }

    public static boolean isStoredName(String name) {
        return name != null && STORED_NAME.matcher(name).matches();
    }

    /** {@code "ogg"} / {@code "wav"} from the file's magic bytes, or null. */
    public static String audioType(byte[] d) {
        if (d.length >= 4 && d[0] == 'O' && d[1] == 'g' && d[2] == 'g' && d[3] == 'S') return "ogg";
        if (d.length >= 12 && d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F'
                && d[8] == 'W' && d[9] == 'A' && d[10] == 'V' && d[11] == 'E') return "wav";
        return null;
    }

    private static String hash(byte[] data) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(data);
            return HexFormat.of().formatHex(h).substring(0, 20);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void save() {
        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        JsonObject list = new JsonObject();
        for (SoundEdit e : edits.values()) list.add(e.id(), toJson(e));
        root.add("edits", list);
        try {
            AtomicFiles.writeString(FILE, GSON.toJson(root));
        } catch (IOException e) {
            Telemetric.LOGGER.warn("Sound Editor edits not saved: {}", e.toString());
        }
    }

    /** Deletes stored audio files no edit uses any more. */
    private static void pruneFiles() {
        if (!Files.isDirectory(FILES)) return;
        Set<String> used = new HashSet<>();
        for (SoundEdit e : edits.values()) if (e.file() != null) used.add(e.file());
        try (DirectoryStream<Path> dir = Files.newDirectoryStream(FILES)) {
            for (Path p : dir) {
                String n = p.getFileName().toString();
                if (isStoredName(n) && !used.contains(n)) Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            Telemetric.LOGGER.warn("Sound Editor files not cleaned up: {}", e.toString());
        }
    }

    static JsonObject toJson(SoundEdit e) {
        JsonObject o = new JsonObject();
        o.addProperty("type", e.kind().key());
        if (e.file() != null) o.addProperty("file", e.file());
        if (e.label() != null) o.addProperty("label", e.label());
        if (e.sound() != null) o.addProperty("sound", e.sound());
        if (e.volume() != 1f) o.addProperty("volume", e.volume());
        if (e.pitch() != 1f) o.addProperty("pitch", e.pitch());
        return o;
    }

    static SoundEdit fromJson(String id, JsonElement el) {
        if (el == null || !el.isJsonObject()) return null;
        JsonObject o = el.getAsJsonObject();
        SoundEdit.Kind kind = SoundEdit.Kind.byKey(str(o, "type"));
        if (kind == null) return null;
        String label = str(o, "label");
        if (label != null && label.length() > 64) label = label.substring(0, 64);
        float volume, pitch;
        try {
            volume = o.has("volume") ? o.get("volume").getAsFloat() : 1f;
            pitch = o.has("pitch") ? o.get("pitch").getAsFloat() : 1f;
        } catch (RuntimeException e) {
            return null;
        }
        if (!Float.isFinite(volume)) volume = 1f;
        if (!Float.isFinite(pitch)) pitch = 1f;
        return new SoundEdit(id == null ? null : id.toLowerCase(Locale.ROOT), kind, str(o, "file"), label,
                str(o, "sound"), volume, pitch);
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || !e.isJsonPrimitive() ? null : e.getAsString();
    }

}
