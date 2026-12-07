package dev.telemetric.api;

import dev.telemetric.Telemetric;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The party half of the {@link TelemetricServer} link. Party traffic is binary WebSocket frames (big-endian, strings
 * are a {@code u8} length + UTF-8); the byte layout is the "Parties" section of the server's {@code docs/protocol.md}.
 * Commands return a future with the server's result code. State ({@link #party()}, {@link #statuses()},
 * {@link #invites()}) is replaced whole on every frame, so readers on any thread see a consistent snapshot.
 * Events go to the one {@link Listener} ({@code PartyModule}); it's called on the socket thread.
 * No Minecraft imports.
 */
public final class PartyClient {

    // opcodes, client to server
    private static final byte CREATE = 0x01, INVITE = 0x02, ACCEPT = 0x03, DECLINE = 0x04, LEAVE = 0x05, KICK = 0x06,
            TRANSFER = 0x07, PERMS = 0x08, SUMMON = 0x09, DISBAND = 0x0A, STATUS = 0x10, PRESENCE = 0x11;
    // opcodes, server to client
    private static final int RESULT = 0x81, PARTY = 0x82, STATUSES = 0x83, INVITES = 0x84, SUMMONED = 0x85;

    /** Server result codes, plus negative client-side ones. */
    public static final int OK = 0, NOT_VERIFIED = 1, NOT_IN_PARTY = 2, ALREADY_IN_PARTY = 3, NO_PERMISSION = 4,
            NOT_FOUND = 5, PARTY_FULL = 6, NO_INVITE = 7, NOT_MEMBER = 8, BAD_REQUEST = 9, SELF = 10,
            TARGET_UNVERIFIED = 11, COOLDOWN = 12, TARGET_OUTDATED = 13, ALREADY_MEMBER = 14,
            NOT_CONNECTED = -1, UNSUPPORTED = -2, TIMEOUT = -3;

    /** Member permission bits (the leader has all of them anyway). */
    public static final int PERM_INVITE = 1, PERM_KICK = 2, PERM_SUMMON = 4, PERM_ALL = 7;

    /** Event kinds in a party frame. */
    public static final int EV_CREATED = 1, EV_JOINED = 2, EV_LEFT = 3, EV_KICKED = 4, EV_LEADER = 5, EV_PERMS = 6,
            EV_DISBANDED = 7, EV_TIMED_OUT = 8, EV_ONLINE = 9, EV_OFFLINE = 10;

    /** Longest strings the server accepts, in UTF-8 bytes. */
    private static final int MAX_NAME = 16, MAX_REGION = 16, MAX_REALM = 32, MAX_AREA = 48, MAX_FONT = 32;
    /** Status level: 8 bits in the level byte + 5 high bits in the flags byte. */
    private static final int MAX_LEVEL = 0x1FFF;
    private static final long REPLY_TIMEOUT_MS = 10_000;

    /** @param uuid lower-case dashed UUID */
    public record Member(String uuid, String name, int perms, boolean online) {
        public boolean can(int perm) {
            return (perms & perm) != 0;
        }
    }

    /** @param members leader first */
    public record Party(int id, int roster, int maxSize, List<Member> members) {
        public Member leader() {
            return members.getFirst();
        }

        public Member member(String name) {
            for (Member m : members) if (m.name().equalsIgnoreCase(name)) return m;
            return null;
        }

        /** True if {@code name} is the leader or has {@code perm}. */
        public boolean allowed(String name, int perm) {
            Member m = member(name);
            return m != null && (m == leader() || m.can(perm));
        }
    }

    /** A party event: what happened, who did it, who it happened to ("" if nobody). */
    public record Event(int kind, String actor, String subject) {}

    /**
     * What a member shares. {@code hasPos} false: the coordinates are not shared.
     *
     * @param classIndex 0 = unknown, else 1 + index in {@code TelosCharacter.CLASSES}
     * @param inDungeon  {@code area} is the dungeon's name
     * @param atBoss     {@code area} is the realm boss they are at (flag bit 4; never set together with inDungeon)
     * @param modeGlyph  code point of their Tab "Class" mode icon (glow / group colour variant included), 0 if none
     * @param modeFont   that glyph's font, "" if none
     */
    public record Status(int hp, int maxHp, int x, int y, int z, boolean hasPos, boolean inDungeon, boolean atBoss,
                         int level,
                         int classIndex, String region, String realm, String area, int modeGlyph, String modeFont,
                         long receivedAt) {}

    /** @param expiresAt local {@link System#currentTimeMillis()} time */
    public record Invite(int partyId, String leader, String inviter, long expiresAt) {}

    public record Summon(int id, String fromUuid, String from, String region, String realm) {}

    public interface Listener {
        /**
         * A new party frame. {@code before} / {@code after} may be null (no party). {@code resumed}: the first frame
         * after (re)connecting, i.e. the party we were still in; its events are old and left out then.
         */
        void onParty(Party before, Party after, List<Event> events, boolean resumed);

        void onInvites(List<Invite> before, List<Invite> after);

        void onSummon(Summon summon);

        /** The link (re)connected or dropped: all party state was cleared. */
        void onReset();
    }

    private static volatile Party party;
    private static volatile Map<String, Status> statuses = Map.of();
    private static volatile List<Invite> invites = List.of();
    private static volatile boolean supported;
    /**
     * The server sends a party we are still in right after {@code welcome}; a party frame before this time (and
     * before any other party frame) is that one.
     */
    private static volatile long freshUntil;
    private static final long RESUME_MS = 3_000;
    private static volatile Listener listener;
    private static final AtomicInteger NEXT_REQ = new AtomicInteger();
    private static final Map<Integer, CompletableFuture<Integer>> PENDING = new ConcurrentHashMap<>();

    private PartyClient() {}

    public static void setListener(Listener l) {
        listener = l;
    }

    /** Your party, or null. */
    public static Party party() {
        return party;
    }

    /** Member UUID to their last shared status (members who never shared are missing). */
    public static Map<String, Status> statuses() {
        return statuses;
    }

    /** Open invites, oldest first. */
    public static List<Invite> invites() {
        long now = System.currentTimeMillis();
        List<Invite> out = new ArrayList<>();
        for (Invite i : invites) if (i.expiresAt() > now) out.add(i);
        return out;
    }

    /** Connected, and the server offers parties. */
    public static boolean available() {
        return supported && TelemetricServer.connected();
    }

    // ---- commands ----

    public static CompletableFuture<Integer> create() {
        return request(CREATE, null);
    }

    public static CompletableFuture<Integer> invite(String name) {
        return request(INVITE, b -> str(b, name, MAX_NAME));
    }

    public static CompletableFuture<Integer> accept(int partyId) {
        return request(ACCEPT, b -> b.putInt(partyId));
    }

    public static CompletableFuture<Integer> decline(int partyId) {
        return request(DECLINE, b -> b.putInt(partyId));
    }

    public static CompletableFuture<Integer> leave() {
        return request(LEAVE, null);
    }

    public static CompletableFuture<Integer> kick(String uuid) {
        return request(KICK, b -> uuid(b, uuid));
    }

    public static CompletableFuture<Integer> transfer(String uuid) {
        return request(TRANSFER, b -> uuid(b, uuid));
    }

    public static CompletableFuture<Integer> setPerms(String uuid, int perms) {
        return request(PERMS, b -> uuid(b, uuid).put((byte) (perms & PERM_ALL)));
    }

    /** Teleports the party to you: {@code region} / {@code realm} are where you are. */
    public static CompletableFuture<Integer> summon(String region, String realm) {
        return request(SUMMON, b -> str(str(b, region, MAX_REGION), realm, MAX_REALM));
    }

    public static CompletableFuture<Integer> disband() {
        return request(DISBAND, null);
    }

    /** Sends what you share with the party. No reply; dropped while not connected. */
    public static void sendStatus(int hp, int maxHp, int x, int y, int z, boolean hasPos, boolean inDungeon,
                                  boolean atBoss, int level,
                                  int classIndex, String region, String realm, String area, int modeGlyph,
                                  String modeFont) {
        if (!available()) return;
        // Level is 13 bits: low byte in the level byte, high 5 bits in flag bits 3-7 (the server only relays them).
        int lvl = Math.clamp(level, 0, MAX_LEVEL);
        int flags = (hasPos ? 1 : 0) | (inDungeon ? 2 : 0) | (atBoss && !inDungeon ? 4 : 0) | ((lvl >> 8) << 3);
        ByteBuffer b = ByteBuffer.allocate(1 + 17 + 3 + MAX_REGION + MAX_REALM + MAX_AREA + 5 + MAX_FONT);
        b.put(STATUS).putShort((short) clampU16(hp)).putShort((short) clampU16(maxHp))
                .putInt(hasPos ? x : 0).putShort((short) Math.clamp(hasPos ? y : 0, Short.MIN_VALUE, Short.MAX_VALUE))
                .putInt(hasPos ? z : 0).put((byte) flags).put((byte) (lvl & 0xFF))
                .put((byte) Math.clamp(classIndex, 0, 6));
        str(str(str(b, region, MAX_REGION), realm, MAX_REALM), area, MAX_AREA);
        str(b.putInt(modeGlyph), modeGlyph == 0 ? "" : modeFont, MAX_FONT);
        TelemetricServer.sendBinary(finish(b));
    }

    /** Chat text for a result code. */
    public static String message(int code) {
        return switch (code) {
            case OK -> "Done.";
            case NOT_VERIFIED -> "Parties need a verified Minecraft account (restart the game if it was just signed in).";
            case NOT_IN_PARTY -> "You are not in a party.";
            case ALREADY_IN_PARTY -> "You are already in a party. Leave it first.";
            case NO_PERMISSION -> "You don't have permission for that in this party.";
            case NOT_FOUND -> "That player isn't on Telos with Telemetric.";
            case PARTY_FULL -> "The party is full.";
            case NO_INVITE -> "That invite has expired.";
            case NOT_MEMBER -> "That player isn't in your party.";
            case SELF -> "You can't do that to yourself.";
            case TARGET_UNVERIFIED -> "That player's account isn't verified, so they can't join parties.";
            case COOLDOWN -> "Wait a few seconds before summoning again.";
            case TARGET_OUTDATED -> "That player's Telemetric is too old for parties.";
            case ALREADY_MEMBER -> "That player is already in your party.";
            case NOT_CONNECTED -> "Not connected to the Telemetric server.";
            case UNSUPPORTED -> "The Telemetric server doesn't support parties yet.";
            case TIMEOUT -> "The Telemetric server didn't answer.";
            default -> "Request refused (code " + code + ").";
        };
    }

    // ---- link events (TelemetricServer) ----

    /** {@code welcome} arrived. The server re-sends any party we are still in, so start empty. */
    static void onWelcome(boolean partySupported) {
        supported = partySupported;
        reset();
        freshUntil = System.currentTimeMillis() + RESUME_MS;
        synchronized (PRESENCE_LOCK) {
            sentInGame = null; // a new socket starts as "not on Telos" on the server
        }
        sendPresence();
        if (partySupported) PartyChat.onWelcome();
    }

    /** The link dropped. */
    static void onDisconnect() {
        supported = false;
        reset();
        synchronized (PRESENCE_LOCK) {
            sentInGame = null;
        }
    }

    // ---- presence ----

    /**
     * Leaving Telos is reported this long after it happened, so a realm switch that briefly drops the world doesn't show
     * you as offline to your party. Coming back is reported right away.
     */
    private static final long AWAY_DELAY_MS = 10_000;
    private static volatile boolean inGame;
    /** Client thread only. */
    private static long lastOnTelos;
    /** What this socket last told the server; null = nothing yet. Guarded by {@link #PRESENCE_LOCK}. */
    private static Boolean sentInGame;
    private static final Object PRESENCE_LOCK = new Object();

    /**
     * Every client tick: whether this game is in a world on Telos. The server only shows you as online in your party
     * while it is, not just while the game (and so this link) is running.
     */
    public static void tickPresence(boolean onTelos) {
        long now = System.currentTimeMillis();
        if (onTelos) lastOnTelos = now;
        inGame = onTelos || (inGame && now - lastOnTelos < AWAY_DELAY_MS);
        sendPresence(); // cheap when nothing changed
    }

    /** Tells the server {@link #inGame} unless this socket already knows it. Client thread or socket thread. */
    private static void sendPresence() {
        synchronized (PRESENCE_LOCK) {
            boolean want = inGame;
            if (!available() || (sentInGame != null && sentInGame == want)) return;
            if (TelemetricServer.sendBinary(new byte[] {PRESENCE, (byte) (want ? 1 : 0)})) sentInGame = want;
        }
    }

    private static void reset() {
        boolean had = party != null || !invites.isEmpty();
        party = null;
        statuses = Map.of();
        invites = List.of();
        PartyChat.onReset();
        for (CompletableFuture<Integer> f : PENDING.values()) f.complete(NOT_CONNECTED);
        PENDING.clear();
        Listener l = listener;
        if (had && l != null) l.onReset();
    }

    /** One binary frame from the server. Malformed frames are logged and dropped. */
    static void onFrame(ByteBuffer b) {
        try {
            int op = b.get() & 0xFF;
            switch (op) {
                case RESULT -> {
                    int req = b.getShort() & 0xFFFF;
                    int code = b.get() & 0xFF;
                    CompletableFuture<Integer> f = PENDING.remove(req);
                    if (f != null) f.complete(code);
                }
                case PARTY -> onParty(b);
                case STATUSES -> onStatuses(b);
                case INVITES -> onInvites(b);
                case SUMMONED -> {
                    Summon s = new Summon(b.getInt(), uuid(b), str(b), str(b), str(b));
                    Listener l = listener;
                    if (l != null) l.onSummon(s);
                }
                case PartyChat.KEYS -> PartyChat.onKeys(b);
                case PartyChat.CHATS -> PartyChat.onChats(b);
                default -> { } // unknown frames are ignored
            }
        } catch (BufferUnderflowException | IllegalArgumentException e) {
            Telemetric.LOGGER.debug("[Telemetric] Bad party frame: {}", e.toString());
        }
    }

    private static void onParty(ByteBuffer b) {
        int id = b.getInt();
        int n = b.get() & 0xFF;
        List<Event> events = new ArrayList<>(n);
        for (int i = 0; i < n; i++) events.add(new Event(b.get() & 0xFF, str(b), str(b)));
        Party next = null;
        if (id != 0) {
            int roster = b.getShort() & 0xFFFF;
            int max = b.get() & 0xFF;
            int count = b.get() & 0xFF;
            List<Member> members = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String uuid = uuid(b);
                String name = str(b);
                int perms = b.get() & 0xFF;
                boolean online = (b.get() & 1) != 0;
                members.add(new Member(uuid, name, perms, online));
            }
            if (members.isEmpty()) return;
            next = new Party(id, roster, max, List.copyOf(members));
            for (Member m : members) ModUsers.learn(m.uuid(), m.name());
        }
        Party before = party;
        boolean resumed = next != null && System.currentTimeMillis() < freshUntil;
        freshUntil = 0;
        if (resumed) events = List.of();
        party = next;
        if (next == null) {
            statuses = Map.of();
        } else if (before == null || before.id() != next.id()) {
            statuses = Map.of();
        } else {
            // keep statuses of members who are still here
            Map<String, Status> kept = new HashMap<>();
            for (Member m : next.members()) {
                Status s = statuses.get(m.uuid());
                if (s != null) kept.put(m.uuid(), s);
            }
            statuses = Collections.unmodifiableMap(kept);
        }
        Listener l = listener;
        if (l != null) l.onParty(before, next, events, resumed);
    }

    private static void onStatuses(ByteBuffer b) {
        int id = b.getInt();
        int roster = b.getShort() & 0xFFFF;
        Party p = party;
        // A frame for an older roster: member indices may not match, the next one will.
        if (p == null || p.id() != id || p.roster() != roster) return;
        int n = b.get() & 0xFF;
        long now = System.currentTimeMillis();
        Map<String, Status> next = new HashMap<>();
        for (int i = 0; i < n; i++) {
            int index = b.get() & 0xFF;
            int hp = b.getShort() & 0xFFFF, max = b.getShort() & 0xFFFF;
            int x = b.getInt(), y = b.getShort(), z = b.getInt();
            int flags = b.get() & 0xFF;
            boolean hasPos = (flags & 1) != 0, inDungeon = (flags & 2) != 0, atBoss = !inDungeon && (flags & 4) != 0;
            int level = (b.get() & 0xFF) | ((flags >> 3) << 8), cls = b.get() & 0xFF;
            String region = str(b), realm = str(b), area = str(b);
            int glyph = b.getInt();
            String font = str(b);
            if (index >= p.members().size()) continue;
            String uuid = p.members().get(index).uuid();
            Status old = statuses.get(uuid);
            Status s = new Status(hp, max, x, y, z, hasPos, inDungeon, atBoss, level, cls, region, realm, area, glyph, font, now);
            // unchanged entries keep their time, so "last update" stays meaningful
            if (old != null && sameStatus(old, s)) s = old;
            next.put(uuid, s);
        }
        statuses = Collections.unmodifiableMap(next);
    }

    private static boolean sameStatus(Status a, Status b) {
        return a.hp() == b.hp() && a.maxHp() == b.maxHp() && a.x() == b.x() && a.y() == b.y() && a.z() == b.z()
                && a.hasPos() == b.hasPos() && a.inDungeon() == b.inDungeon() && a.atBoss() == b.atBoss() && a.level() == b.level()
                && a.classIndex() == b.classIndex() && a.region().equals(b.region()) && a.realm().equals(b.realm())
                && a.area().equals(b.area()) && a.modeGlyph() == b.modeGlyph() && a.modeFont().equals(b.modeFont());
    }

    private static void onInvites(ByteBuffer b) {
        int n = b.get() & 0xFF;
        long now = System.currentTimeMillis();
        List<Invite> next = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int pid = b.getInt();
            String leader = str(b), inviter = str(b);
            int secs = b.getShort() & 0xFFFF;
            next.add(new Invite(pid, leader, inviter, now + secs * 1000L));
        }
        List<Invite> before = invites;
        invites = List.copyOf(next);
        Listener l = listener;
        if (l != null) l.onInvites(before, invites);
    }

    // ---- encoding ----

    @FunctionalInterface
    private interface Body {
        void write(ByteBuffer b);
    }

    private static CompletableFuture<Integer> request(byte op, Body body) {
        if (!TelemetricServer.connected()) return CompletableFuture.completedFuture(NOT_CONNECTED);
        if (!supported) return CompletableFuture.completedFuture(UNSUPPORTED);
        int req = NEXT_REQ.updateAndGet(v -> (v + 1) & 0xFFFF);
        ByteBuffer b = ByteBuffer.allocate(128);
        b.put(op).putShort((short) req);
        if (body != null) body.write(b);
        CompletableFuture<Integer> f = new CompletableFuture<Integer>()
                .completeOnTimeout(TIMEOUT, REPLY_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        PENDING.put(req, f);
        f.whenComplete((v, e) -> PENDING.remove(req, f));
        if (!TelemetricServer.sendBinary(finish(b))) f.complete(NOT_CONNECTED);
        return f;
    }

    /** Party chat: {@code blob} is already encrypted ({@link PartyChat}). */
    static CompletableFuture<Integer> sendChat(byte[] blob) {
        if (!TelemetricServer.connected()) return CompletableFuture.completedFuture(NOT_CONNECTED);
        if (!supported) return CompletableFuture.completedFuture(UNSUPPORTED);
        int req = NEXT_REQ.updateAndGet(v -> (v + 1) & 0xFFFF);
        ByteBuffer b = ByteBuffer.allocate(3 + blob.length);
        b.put(PartyChat.CHAT).putShort((short) req).put(blob);
        CompletableFuture<Integer> f = new CompletableFuture<Integer>()
                .completeOnTimeout(TIMEOUT, REPLY_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        PENDING.put(req, f);
        f.whenComplete((v, e) -> PENDING.remove(req, f));
        if (!TelemetricServer.sendBinary(b.array())) f.complete(NOT_CONNECTED);
        return f;
    }

    private static byte[] finish(ByteBuffer b) {
        byte[] out = new byte[b.position()];
        b.flip().get(out);
        return out;
    }

    private static int clampU16(int v) {
        return Math.clamp(v, 0, 0xFFFF);
    }

    /** Writes {@code s} as {@code u8} length + UTF-8, cut to {@code max} bytes on a character boundary. */
    private static ByteBuffer str(ByteBuffer b, String s, int max) {
        byte[] bytes = utf8(s == null ? "" : s, max);
        return b.put((byte) bytes.length).put(bytes);
    }

    static byte[] utf8(String s, int max) {
        // drop control characters: the server refuses strings with them
        StringBuilder clean = new StringBuilder(s.length());
        s.codePoints().filter(c -> !Character.isISOControl(c)).forEach(clean::appendCodePoint);
        String t = clean.toString();
        byte[] bytes = t.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= max) return bytes;
        int end = max;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) end--; // don't cut a multi-byte character
        byte[] out = new byte[end];
        System.arraycopy(bytes, 0, out, 0, end);
        return out;
    }

    private static ByteBuffer uuid(ByteBuffer b, String uuid) {
        UUID u = UUID.fromString(uuid);
        return b.putLong(u.getMostSignificantBits()).putLong(u.getLeastSignificantBits());
    }

    private static String uuid(ByteBuffer b) {
        return new UUID(b.getLong(), b.getLong()).toString().toLowerCase(Locale.ROOT);
    }

    static String readUuid(ByteBuffer b) {
        return uuid(b);
    }

    private static String str(ByteBuffer b) {
        int len = b.get() & 0xFF;
        byte[] bytes = new byte[len];
        b.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
