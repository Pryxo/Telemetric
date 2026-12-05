package dev.telemetric.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.telemetric.Telemetric;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Auction prices of every Telos item from our server's bulk route {@code GET /market/prices?range=..} (one request,
 * both economies). The answer is kept in memory for {@link #TTL_MS}; {@link #refreshIfDue} (called each tick by Item
 * Prices) asks again once it is older, {@link #refresh} asks right away (e.g. when the Settings window closes). Never
 * more than one request at a time; a failed one waits {@link #RETRY_MS}. See {@code docs/visual.md} → Item Prices.
 */
public final class MarketPrices {

    /** How long an answer is used before it is asked for again. */
    public static final long TTL_MS = 60 * 60_000L;
    /** Wait after a failed request before the next automatic try. */
    private static final long RETRY_MS = 5 * 60_000L;
    /** A forced refresh within this time of the last answer for the same range is skipped (window opened and closed). */
    private static final long FORCE_MIN_GAP_MS = 10_000L;
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    /** Ranges the server knows, as sent in {@code ?range=}. */
    public enum Range {
        D7("d7", "7 Days"), D14("d14", "14 Days"), D30("d30", "30 Days"), SEASON("season", "This Season"),
        LAST_SEASON("last_season", "Last Season"), ALL("all", "All Time");

        public final String id, label;

        Range(String id, String label) {
            this.id = id;
            this.label = label;
        }
    }

    /**
     * One item in one economy. {@code highest}, {@code lowest}, {@code avg} and {@code median} are -1 when the range
     * had no sales; {@code lastPrice} / {@code lastAt} (Unix ms) are the newest sale ever, -1 if none.
     */
    public record Stats(long lastPrice, long lastAt, int sales, long highest, long lowest, long avg, long median) {}

    /** Both economies of one item; either is null if the item was never listed there. */
    public record Entry(Stats normal, Stats seasonal) {}

    /** One answer: the item keys ({@code weapon/sword/t1}, no namespace) and when it arrived. */
    public record Snapshot(Range range, Map<String, Entry> items, long receivedAt) {}

    private static volatile Snapshot snapshot;
    private static volatile boolean loading;
    private static volatile long failedAt;
    private static volatile Range loadingRange;

    private MarketPrices() {}

    /** The current answer, or null before the first one arrived. */
    public static Snapshot snapshot() {
        return snapshot;
    }

    /** Prices of an item key ({@code telos:weapon/sword/t1} or without namespace), or null. */
    public static Entry get(String key) {
        Snapshot s = snapshot;
        if (s == null || key == null) return null;
        int colon = key.indexOf(':');
        return s.items().get((colon >= 0 ? key.substring(colon + 1) : key).toLowerCase(Locale.ROOT));
    }

    public static boolean isLoading() {
        return loading;
    }

    /** Asks for {@code range} if there is no answer for it yet or the answer is older than {@link #TTL_MS}. */
    public static void refreshIfDue(Range range) {
        if (loading) return;
        long now = System.currentTimeMillis();
        if (now - failedAt < RETRY_MS) return;
        Snapshot s = snapshot;
        if (s != null && s.range() == range && now - s.receivedAt() < TTL_MS) return;
        fetch(range);
    }

    /** Asks for {@code range} now, unless that answer is only seconds old or the same request is already running. */
    public static void refresh(Range range) {
        Snapshot s = snapshot;
        if (loading && loadingRange == range) return;
        if (s != null && s.range() == range && System.currentTimeMillis() - s.receivedAt() < FORCE_MIN_GAP_MS) return;
        if (loading) return; // a request for another range is running: refreshIfDue picks this one up next tick
        fetch(range);
    }

    private static void fetch(Range range) {
        loading = true;
        loadingRange = range;
        HttpRequest req = HttpRequest.newBuilder(URI.create(TelosApi.BASE + "/market/prices?range=" + range.id))
                .timeout(TIMEOUT).header("User-Agent", "Telemetric").header("Accept", "application/json").GET().build();
        HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).whenComplete((res, t) -> {
            try {
                if (t != null || res.statusCode() != 200) {
                    Telemetric.LOGGER.debug("Market prices ({}) failed: {}", range.id,
                            t != null ? t.toString() : "HTTP " + res.statusCode());
                    failedAt = System.currentTimeMillis();
                    return;
                }
                snapshot = new Snapshot(range, parse(res.body()), System.currentTimeMillis());
                failedAt = 0;
            } catch (RuntimeException e) {
                Telemetric.LOGGER.warn("Market prices ({}) unreadable", range.id, e);
                failedAt = System.currentTimeMillis();
            } finally {
                loading = false;
            }
        });
    }

    static Map<String, Entry> parse(String body) {
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        Map<String, Entry> out = new HashMap<>();
        JsonElement items = root.get("items");
        if (items == null || !items.isJsonArray()) return out;
        for (JsonElement e : items.getAsJsonArray()) {
            if (!e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            JsonElement key = o.get("key");
            if (key == null || !key.isJsonPrimitive()) continue;
            Stats n = stats(o.get("normal")), s = stats(o.get("seasonal"));
            if (n != null || s != null) out.put(key.getAsString().toLowerCase(Locale.ROOT), new Entry(n, s));
        }
        return out;
    }

    private static Stats stats(JsonElement e) {
        if (e == null || !e.isJsonObject()) return null;
        JsonObject o = e.getAsJsonObject();
        long lastPrice = -1, lastAt = -1;
        JsonElement last = o.get("last");
        if (last != null && last.isJsonObject()) {
            lastPrice = num(last.getAsJsonObject().get("price"));
            lastAt = num(last.getAsJsonObject().get("at"));
        }
        return new Stats(lastPrice, lastAt, (int) Math.max(0, num(o.get("sales"))), num(o.get("highest")),
                num(o.get("lowest")), num(o.get("avg")), num(o.get("median")));
    }

    /** A JSON number rounded to a long, -1 for null or missing. */
    private static long num(JsonElement e) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) return -1;
        return Math.round(e.getAsDouble());
    }
}
