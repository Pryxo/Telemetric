package dev.telemetric.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.telemetric.Telemetric;
import dev.telemetric.config.AtomicFiles;
import dev.telemetric.config.ModPaths;
import dev.telemetric.data.LootTable.BossLoot;
import dev.telemetric.data.LootTable.Drop;
import dev.telemetric.game.MojangSessionAdapter;
import dev.telemetric.tracking.LootTracker;
import dev.telemetric.tracking.PityScopes;
import dev.telemetric.tracking.TrackingStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

final class DropReporter implements LootTracker.Listener {

    private static final DropReporter INSTANCE = new DropReporter();
    private static final Set<String> GROUPS = Set.of("irradiated", "gilded", "royal", "bloodshot", "voidbound", "unholy");
    private static final Path FILE = ModPaths.TRACKING.resolve("drop-queue.json");
    private static final int MAX_QUEUE = 500;
    private static final long MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000;
    private static final long ACK_TIMEOUT_MS = 30_000;
    private static final long RETRY_MIN_MS = 5_000;
    /** A leaderboard's contribution boost counts for drops of that boss this long after the kill (bag, bonus chest). */
    private static final long CONTRIBUTION_MS = 30 * 60_000;

    private final Deque<JsonObject> queue = new ArrayDeque<>();
    private boolean loaded, enabled;
    private String inFlight;
    private long sentAt, retryAt;
    /** The last counted kill and your contribution boost on its leaderboard (client thread). */
    private BossLoot lastKill;
    private int lastContribution;
    private long lastKillAt;

    private DropReporter() {}

    static DropReporter get() {
        return INSTANCE;
    }

    @Override
    public void onKill(BossLoot loot, int contributionBoost) {
        lastKill = loot;
        lastContribution = contributionBoost;
        lastKillAt = System.currentTimeMillis();
    }

    @Override
    public void onDrop(Drop drop, int pityAt, String from) {
        try {
            record(drop, pityAt, from);
        } catch (RuntimeException e) {
            Telemetric.LOGGER.debug("[Telemetric] drop not queued: {}", e.toString());
        }
    }

    private void record(Drop drop, int pityAt, String from) {
        String group = drop.lootKey().toLowerCase(Locale.ROOT);
        if (drop.shiny() || drop.isCompanion() || !drop.tracked() || !GROUPS.contains(group)) {
            Telemetric.debug("Drop report: {} skipped (shiny, companion, untracked or rarity {})", drop.key(), group);
            return;
        }
        if (drop.isMobDrop()) { // a clear mob's kill isn't always seen, so its pity can't be trusted
            Telemetric.debug("Drop report: {} skipped, mob drop", drop.key());
            return;
        }
        PityScopes scopes = PityScopes.get();
        if (!scopes.resolved()) { // the scope may still be the last character's, so the mode could be wrong
            Telemetric.debug("Drop report: {} skipped, character not resolved (scope {})", drop.key(), scopes.scope());
            return;
        }
        TrackingStore store = LootTracker.get().store();
        if (!store.settle(drop.key())) {
            Telemetric.debug("Drop report: {} skipped, first drop in scope {}", drop.key(), store.pityScope());
            return;
        }
        String account = account();
        if (account == null) {
            Telemetric.debug("Drop report: {} skipped, no account", drop.key());
            return;
        }
        JsonObject o = new JsonObject();
        o.addProperty("type", "drop");
        o.addProperty("ref", Long.toHexString(ThreadLocalRandom.current().nextLong() | Long.MIN_VALUE));
        o.addProperty("item", drop.key().toLowerCase(Locale.ROOT));
        if (!drop.name().isBlank()) o.addProperty("name", drop.name());
        o.addProperty("rarity", group);
        o.addProperty("kind", drop.kind());
        o.addProperty("pity", Math.max(1, pityAt));
        if (from != null && !from.isBlank() && !"?".equals(from)) o.addProperty("source", from);
        int boost = LootTracker.tabLootBoost();
        if (boost > 0) o.addProperty("loot_boost", boost);
        int contribution = contribution(drop);
        if (contribution > 0) o.addProperty("contribution", contribution);
        String mode = scopes.scope().toLowerCase(Locale.ROOT);
        int colon = mode.indexOf(':');
        o.addProperty("mode", colon > 0 ? mode.substring(0, colon) : mode);
        double chance = drop.chance() / 100; // Boss.json is in percent, the server wants 0..1
        if (chance > 0 && chance <= 1) o.addProperty("chance", chance);
        o.addProperty("at", System.currentTimeMillis());
        o.addProperty("account", account);
        synchronized (this) {
            load();
            queue.addLast(o);
            while (queue.size() > MAX_QUEUE) queue.pollFirst();
            save();
        }
        flush();
    }

    synchronized void onWelcome(boolean drops) {
        enabled = drops;
        inFlight = null;
        retryAt = 0;
        flush();
    }

    synchronized void onDisconnect() {
        enabled = false;
        inFlight = null;
    }

    synchronized void onAck(String ref, String status, long retrySecs) {
        if (ref == null || !ref.equals(inFlight)) return;
        inFlight = null;
        switch (status) {
            case "stored", "duplicate", "ignored", "invalid" -> {
                remove(ref);
                retryAt = 0;
            }
            default -> retryAt = System.currentTimeMillis() + Math.max(RETRY_MIN_MS, retrySecs * 1000);
        }
        flush();
    }

    synchronized void flush() {
        if (!enabled || !TelemetricServer.connected()) return;
        long now = System.currentTimeMillis();
        if (inFlight != null && now - sentAt < ACK_TIMEOUT_MS) return;
        if (now < retryAt) return;
        load();
        String self = account();
        boolean changed = false;
        JsonObject next = null;
        for (Iterator<JsonObject> it = queue.iterator(); it.hasNext(); ) {
            JsonObject o = it.next();
            if (!o.has("at") || now - o.get("at").getAsLong() > MAX_AGE_MS) {
                it.remove();
                changed = true;
            } else if (next == null && self != null && self.equals(o.get("account").getAsString())) {
                next = o;
            }
        }
        if (changed) save();
        if (next == null) {
            inFlight = null;
            return;
        }
        JsonObject frame = next.deepCopy();
        frame.remove("account");
        if (TelemetricServer.sendText(frame.toString())) {
            inFlight = next.get("ref").getAsString();
            sentAt = now;
        }
    }

    private void remove(String ref) {
        queue.removeIf(o -> ref.equals(o.get("ref").getAsString()));
        save();
    }

    /** Your contribution boost from the last kill if {@code drop} is one of that boss's drops and it was recent, else 0. */
    private int contribution(Drop drop) {
        BossLoot kill = lastKill;
        if (kill == null || lastContribution <= 0 || System.currentTimeMillis() - lastKillAt > CONTRIBUTION_MS) return 0;
        for (Drop d : kill.drops()) if (d.key().equalsIgnoreCase(drop.key())) return lastContribution;
        return 0;
    }

    private static String account() {
        try {
            String u = MojangSessionAdapter.playerUuid();
            return u == null || u.isBlank() ? null : u.replace("-", "").toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void load() {
        if (loaded) return;
        loaded = true;
        if (!Files.isRegularFile(FILE)) return;
        try {
            JsonArray a = JsonParser.parseString(Files.readString(FILE, StandardCharsets.UTF_8)).getAsJsonArray();
            for (JsonElement e : a) {
                if (e.isJsonObject() && e.getAsJsonObject().has("ref") && e.getAsJsonObject().has("account")) {
                    queue.addLast(e.getAsJsonObject());
                }
            }
        } catch (IOException | RuntimeException e) {
            AtomicFiles.backupCorrupt(FILE);
        }
    }

    private void save() {
        JsonArray a = new JsonArray();
        for (JsonObject o : queue) a.add(o);
        try {
            AtomicFiles.writeString(FILE, a.toString());
        } catch (IOException e) {
            Telemetric.LOGGER.debug("[Telemetric] drop queue not saved: {}", e.toString());
        }
    }
}
