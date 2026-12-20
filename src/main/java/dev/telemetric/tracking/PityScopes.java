package dev.telemetric.tracking;

import dev.telemetric.Telemetric;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.game.ServerInfoAdapter;
import dev.telemetric.game.TelosCharacter;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Which pity pool the character you're playing counts into. Telos shares pity per mode: every normal character
 * shares one pool, every seasonal character another, and each hardcore character has its own.
 * Group characters (ruleset {@code group_type/<colour>} glyphs) are tracked like hardcore ones, one pool each.
 * The scope keys are {@code normal}, {@code seasonal}, {@code hardcore:<id>} and {@code group:<id>}.
 * <p>
 * The mode comes from the Tab "Class" glyph ({@link TelosCharacter}). All hardcore characters share that glyph, so a
 * hardcore character is recognised by its <i>signature</i>: class, level, Fame, Tier Points and the four fragment
 * counts from the Tab list. Those values can't change while you play another character, so when you come back the
 * signature matches the one stored when you left. While you play, the bound character's signature is kept up to date.
 * <p>
 * Rebinding only happens after the hub (where characters are picked; realm and dungeon changes keep the character)
 * or at login, once the Tab values have been
 * stable for {@link #SETTLE_MS} (up to {@link #INCOMPLETE_SETTLE_MS} while the level or a stat is still missing, which
 * happens on a laggy join). It picks (1) a stored character with exactly this signature, or else (2) the closest
 * stored character of that class whose level isn't above yours ({@link #closest}; fame or fragments may have changed
 * on the way, e.g. a dungeon reward), or else (3) a new character. There's no "the one played before" rule: every
 * class switch goes through the hub, so that would always be the last character. Until then the previous scope stays in use. A
 * half-loaded Tab list never overwrites the stored signature of the character being played.
 * A known limit: a hardcore character the tracker has never seen, with the same class and at least the level of a
 * stored one that it shares a Tab stat with (or that was played last), is taken for that one.
 */
public final class PityScopes {

    public static final String NORMAL = "normal", SEASONAL = "seasonal", HARDCORE_PREFIX = "hardcore:",
            GROUP_PREFIX = "group:";
    /** The signature prefix of group characters. Hardcore signatures have none, so stored ones keep matching. */
    private static final String GROUP_SIG = "group|";
    private static final long SETTLE_MS = 2000;
    /** How long to wait for missing Tab stats before binding anyway (a character might never show one). */
    private static final long INCOMPLETE_SETTLE_MS = 10_000;
    private static final String[] SIGNATURE_STATS = {"Fame", "Tier Points",
            "Irradiated Fragments", "Gilded Fragments", "Royal Fragments", "Bloodshot Fragments"};

    private static final PityScopes INSTANCE = new PityScopes();

    public static PityScopes get() {
        return INSTANCE;
    }

    /** A stored hardcore character: id, last seen signature, and class plus level for the continuation check. */
    public record HardcoreChar(String id, String signature, String className, int level, long lastSeen) {}

    private volatile String scope = NORMAL;
    /** Whether the Tab "Class" glyph told us the mode on the last tick (false means the scope is only the fallback). */
    private volatile boolean modeKnown;
    private TrackingStore store;
    private Object world;
    /** The hardcore character being played now (null if not on hardcore or not resolved yet). */
    private HardcoreChar bound;
    /** Whether a rebind is pending (after a world change). */
    private boolean pending = true;
    private String settleSignature;
    private long settleSince;

    private PityScopes() {}

    /** The pity scope to count into right now. */
    public String scope() {
        return scope;
    }

    /** True if the current mode was read from the Tab list, false if {@link #scope()} is only a fallback. */
    public boolean modeKnown() {
        return modeKnown;
    }

    /**
     * True if {@link #scope()} is the character you're playing now: the mode is known and, on hardcore / group, the
     * character is bound. Right after joining (and while its Tab stats settle) the scope is still the last or fallback
     * one even though {@link #modeKnown()} is already true.
     */
    public synchronized boolean resolved() {
        return modeKnown && !pending;
    }

    /** {@code scope} is one hardcore or group character ({@code hardcore:<id>} / {@code group:<id>}), not a shared pool. */
    public static boolean isCharacterScope(String scope) {
        return scope != null && (scope.startsWith(HARDCORE_PREFIX) || scope.startsWith(GROUP_PREFIX));
    }

    /** A readable name for a scope ("Normal", "Seasonal", "Hardcore Knight"). */
    public static String label(String scope, TrackingStore store) {
        if (SEASONAL.equals(scope)) return "Seasonal";
        if (scope != null && scope.startsWith(HARDCORE_PREFIX)) {
            HardcoreChar c = store.hardcoreChar(scope.substring(HARDCORE_PREFIX.length()));
            return c == null || c.className().isEmpty() ? "Hardcore" : "Hardcore " + c.className();
        }
        if (scope != null && scope.startsWith(GROUP_PREFIX)) {
            HardcoreChar c = store.hardcoreChar(scope.substring(GROUP_PREFIX.length()));
            return c == null || c.className().isEmpty() ? "Group" : "Group " + c.className();
        }
        return "Normal";
    }

    /** Client tick (on Telos), before counting: follows the mode and the hardcore character. */
    public synchronized void tick(TrackingStore current) {
        if (current != store) { // a different account, so start over
            store = current;
            bound = null;
            pending = true;
            settleSignature = null;
        }
        Object w = PlayerAdapter.worldToken();
        if (w != world) {
            world = w;
            // realm <-> dungeon keeps the character: you can only switch it in the hub (handled below)
            if (bound == null) pending = true;
            settleSignature = null;
        }
        if (w == null) return;
        // a character can be switched or made in the hub: bind there too, but re-pick whenever the signature changes
        boolean hub = PlayerAdapter.inHub();
        TelosCharacter ch = TelosCharacter.current().orElse(null);
        modeKnown = ch != null && !ch.mode().isEmpty();
        if (!modeKnown) return; // the Tab list isn't there yet or the glyph is unknown, so keep the last scope
        boolean group = "group".equals(ch.mode());
        if (!group && !"hardcore".equals(ch.mode())) {
            setScope(ch.mode()); // normal / seasonal
            bound = null;
            pending = false;
            return;
        }
        String sig = signature(ch, group);
        boolean complete = complete(ch);
        long now = System.currentTimeMillis();
        if (bound != null && !pending && hub) {
            if (sig.equals(bound.signature())) return;
            bound = null; // other stats in the hub = maybe another character, so never overwrite; pick it again
            pending = true;
        }
        if (bound != null && !pending) {
            // a half-loaded Tab list (lag, leaving) must not overwrite the signature the next login has to match
            if (complete && !sig.equals(bound.signature())) bind(new HardcoreChar(bound.id(), sig, ch.className(), ch.level(), now));
            return;
        }
        if (!sig.equals(settleSignature)) {
            settleSignature = sig;
            settleSince = now;
            return;
        }
        if (now - settleSince < (complete ? SETTLE_MS : INCOMPLETE_SETTLE_MS)) return;
        bind(resolve(ch, sig, now));
        pending = false;
    }

    private HardcoreChar resolve(TelosCharacter ch, String sig, long now) {
        HardcoreChar exact = store.hardcoreBySignature(sig);
        if (exact != null) return new HardcoreChar(exact.id(), sig, ch.className(), ch.level(), now);
        // no "the one played before" shortcut: every class switch goes through the hub, so that was always the last
        // character, and a same-class switch would land in its pool. closest() weighs the stats instead.
        HardcoreChar like = closest(ch, sig);
        if (like != null) {
            Telemetric.debug("Pity: {} character {} matched by class and level ({} lvl {})", ch.mode(), like.id(),
                    ch.className(), ch.level());
            return new HardcoreChar(like.id(), sig, ch.className(), ch.level(), now);
        }
        String id = UUID.randomUUID().toString().substring(0, 8);
        Telemetric.debug("Pity: new {} character {} ({} lvl {})", ch.mode(), id, ch.className(), ch.level());
        return new HardcoreChar(id, sig, ch.className(), ch.level(), now);
    }

    private void bind(HardcoreChar c) {
        bound = c;
        store.putHardcoreChar(c);
        setScope((isGroup(c) ? GROUP_PREFIX : HARDCORE_PREFIX) + c.id());
    }

    private static boolean isGroup(HardcoreChar c) {
        return c.signature().startsWith(GROUP_SIG);
    }

    /**
     * The stored character of the same type and class whose level isn't above yours, with the most Tab stats equal to
     * {@code sig} (ties: the one seen last). It needs at least one equal stat, unless it's the character played last
     * (a relog onto it while the Tab list is still half loaded). Null if there's none. A new character starts at
     * level 1, so it never takes over a stored one that got further.
     */
    private HardcoreChar closest(TelosCharacter ch, String sig) {
        boolean group = sig.startsWith(GROUP_SIG);
        String[] now = statsOf(sig);
        List<HardcoreChar> chars = store.hardcoreChars();
        String lastPlayed = null;
        long lastSeen = Long.MIN_VALUE;
        for (HardcoreChar c : chars) {
            if (c.lastSeen() > lastSeen) {
                lastSeen = c.lastSeen();
                lastPlayed = c.id();
            }
        }
        HardcoreChar best = null;
        int bestScore = -1;
        for (HardcoreChar c : chars) {
            if (isGroup(c) != group || !c.className().equals(ch.className())) continue;
            if (ch.level() >= 0 && c.level() > ch.level()) continue; // levels only go up
            String[] was = statsOf(c.signature());
            int score = 0;
            for (int i = 0; i < Math.min(now.length, was.length); i++) {
                if (!now[i].isEmpty() && now[i].equals(was[i])) score++;
            }
            if (score == 0 && !c.id().equals(lastPlayed)) continue;
            if (score > bestScore || score == bestScore && c.lastSeen() > best.lastSeen()) {
                best = c;
                bestScore = score;
            }
        }
        return best;
    }

    /** The Tab stat values of a signature (after class and level). */
    private static String[] statsOf(String sig) {
        String[] parts = sig.split("\\|", -1);
        int skip = sig.startsWith(GROUP_SIG) ? 3 : 2;
        return parts.length <= skip ? new String[0] : Arrays.copyOfRange(parts, skip, parts.length);
    }

    /** Whether the Tab list shows the level and every signature stat yet (it fills in late on a laggy join). */
    private static boolean complete(TelosCharacter ch) {
        if (ch.level() < 0) return false;
        for (String label : SIGNATURE_STATS) {
            if (ServerInfoAdapter.tabStat(label).map(s -> s.value().isBlank()).orElse(true)) return false;
        }
        return true;
    }

    private void setScope(String s) {
        if (!s.equals(scope)) Telemetric.debug("Pity: scope {}", s);
        scope = s;
    }

    private static String signature(TelosCharacter ch, boolean group) {
        StringBuilder b = new StringBuilder(group ? GROUP_SIG : "").append(ch.className()).append('|').append(ch.level());
        for (String label : SIGNATURE_STATS) {
            String v = ServerInfoAdapter.tabStat(label).map(ServerInfoAdapter.TabStat::value).orElse("");
            b.append('|').append(v.strip().toLowerCase(Locale.ROOT));
        }
        return b.toString();
    }
}
