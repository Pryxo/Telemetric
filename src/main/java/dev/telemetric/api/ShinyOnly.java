package dev.telemetric.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Shiny Only mode, as the API server keeps it ({@link TelemetricServer}, server {@code docs/protocol.md}). A player
 * turns it on with {@code /tm shiny-only} for the ironman / group ironman character they're playing; it can never be
 * turned off. The server asks Telos which character that is and pushes {@code shiny}: the players online on a
 * Shiny Only character right now ({@link #isPlayer}) and every Shiny Only character id ({@link #isCharacter}). Mode
 * icons of those players get the shiny colours. Which character you're on yourself is tracked by the mod (the pity
 * tracker's character binding, {@code ShinyOnlyAdapter}) and sent with {@link #report}; the server only asks Telos on
 * {@link #request}. No Minecraft imports.
 */
public final class ShinyOnly {

    /** Full-UUID strings, lowercase with dashes. Replaced whole on every push. */
    private static volatile Set<String> players = Set.of();
    private static volatile Set<String> characters = Set.of();
    /** Account the open socket said hello as. */
    private static volatile String self;
    /** Gets the answer to the last {@link #request}, or null when none is waiting. */
    private static volatile Consumer<Result> pending;
    /** Set on every welcome, taken by {@link #takeReconnected}. */
    private static volatile boolean reconnected;

    /** Answer to {@code shiny_only}: the character, or the server's reason ({@code not ironman}, ...). */
    public record Result(boolean ok, String character, String reason) {}

    private ShinyOnly() {}

    /** {@code uuid} (Minecraft account) is online on a Shiny Only character right now. */
    public static boolean isPlayer(String uuid) {
        return uuid != null && players.contains(normalize(uuid));
    }

    /** {@code id} (Telos character id) is Shiny Only. */
    public static boolean isCharacter(String id) {
        return id != null && characters.contains(normalize(id));
    }

    /** A player name (any case) belongs to someone on a Shiny Only character. Names come from {@link ModUsers}. */
    public static boolean isPlayerName(String name) {
        if (name == null || name.isEmpty()) return false;
        for (String u : players) {
            if (name.equalsIgnoreCase(ModUsers.nameOf(u))) return true;
        }
        return false;
    }

    /** True while anyone is on a Shiny Only character (lets callers skip work). */
    public static boolean any() {
        return !players.isEmpty();
    }

    /** You are on a Shiny Only character right now. */
    public static boolean selfActive() {
        String s = self;
        return s != null && players.contains(s);
    }

    /** A request is waiting for Telos. */
    public static boolean waiting() {
        return pending != null;
    }

    /**
     * Asks the server to make the character you're playing Shiny Only. {@code answer} runs once on the server's
     * thread. False if the link is down or not verified (nothing was sent).
     */
    public static boolean request(Consumer<Result> answer) {
        if (!TelemetricServer.connected() || !TelemetricServer.verified()) return false;
        pending = answer;
        JsonObject o = new JsonObject();
        o.addProperty("type", "shiny_only");
        if (TelemetricServer.sendText(o.toString())) return true;
        pending = null;
        return false;
    }

    /**
     * Tells the server which Shiny Only character you're on ({@code id}, null = none), as the mod tracks it itself
     * ({@code shiny_character}, no Telos lookup). False if nothing was sent (link down or not verified).
     */
    public static boolean report(String id) {
        if (!TelemetricServer.connected() || !TelemetricServer.verified()) return false;
        JsonObject o = new JsonObject();
        o.addProperty("type", "shiny_character");
        if (id == null) o.add("character", com.google.gson.JsonNull.INSTANCE);
        else o.addProperty("character", id);
        return TelemetricServer.sendText(o.toString());
    }

    /** True once after every (re)connect: the server needs {@link #report} again. */
    public static boolean takeReconnected() {
        if (!reconnected) return false;
        reconnected = false;
        return true;
    }

    static void onHello(String uuid) {
        self = normalize(uuid);
        reconnected = true;
    }

    static void onList(JsonObject o) {
        players = read(o, "players");
        characters = read(o, "characters");
    }

    static void onResult(JsonObject o) {
        Consumer<Result> answer = pending;
        pending = null;
        if (answer == null) return;
        boolean ok = o.has("ok") && o.get("ok").getAsBoolean();
        String character = o.has("character") ? o.get("character").getAsString() : null;
        String reason = o.has("reason") ? o.get("reason").getAsString() : null;
        answer.accept(new Result(ok, character, reason));
    }

    /** Link gone: nobody is known to be shiny; a waiting request gets no answer. */
    static void clear() {
        players = Set.of();
        Consumer<Result> answer = pending;
        pending = null;
        if (answer != null) answer.accept(new Result(false, null, "disconnected"));
    }

    private static Set<String> read(JsonObject o, String key) {
        if (!o.has(key) || !o.get(key).isJsonArray()) return Set.of();
        JsonArray arr = o.getAsJsonArray(key);
        Set<String> out = new HashSet<>(arr.size() * 2);
        for (var e : arr) if (e.isJsonPrimitive()) out.add(normalize(e.getAsString()));
        return Set.copyOf(out);
    }

    private static String normalize(String uuid) {
        String u = uuid.toLowerCase(Locale.ROOT);
        if (u.length() == 32) {
            u = u.substring(0, 8) + "-" + u.substring(8, 12) + "-" + u.substring(12, 16) + "-" + u.substring(16, 20)
                    + "-" + u.substring(20);
        }
        return u;
    }
}
