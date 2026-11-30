package dev.telemetric.api;

import dev.telemetric.Telemetric;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * End-to-end encrypted party chat over the {@link PartyClient} link. The server only stores each member's public key
 * and relays opaque blobs; it can't read messages. Byte layout: "Party chat" in the server's {@code docs/protocol.md}.
 * <p>
 * Every player has one X25519 key pair, kept in {@code saved/party-chat-key.txt} so both game instances of an account
 * and every reconnect use the same one. A message gets a fresh random AES-256 key; the text is encrypted once with it
 * (AES-GCM) and that key is wrapped for each member (you included) with the AES-GCM key derived from the X25519
 * agreement between sender and member (HKDF-SHA256). Pair keys are cached per peer key, so a message costs one AES
 * pass over the text plus one tiny AES pass per member — far below a millisecond.
 * <p>
 * Trust: keys come from the server, so a malicious server could swap them (no key verification step). A member whose
 * key changes during a session is reported through {@link Listener#onKeyChanged}. No Minecraft imports.
 */
public final class PartyChat {

    static final byte CHAT_KEY = 0x12, CHAT = 0x13;
    static final int KEYS = 0x86, CHATS = 0x87;

    /** Longest message text, in UTF-8 bytes (a full Minecraft chat line). */
    public static final int MAX_TEXT = 256;
    private static final int VERSION = 1, KEY_LEN = 32, NONCE = 12, TAG_BITS = 128;
    private static final int WRAPPED = KEY_LEN + TAG_BITS / 8;
    /** Server refuses blobs above this (MAX_CHAT in the server's party.rs). */
    private static final int MAX_BLOB = 3072;
    /** Message ids remembered so a re-sent backlog (reconnect) shows nothing twice. */
    private static final int SEEN_MAX = 256;
    private static final byte[] X25519_X509_PREFIX = HexFormat.of().parseHex("302a300506032b656e032100");
    private static final byte[] HKDF_INFO = "telemetric party chat v1".getBytes(StandardCharsets.US_ASCII);

    /** @param mine you sent it (the server echoes it back, which also confirms delivery) */
    public record Message(String fromUuid, String fromName, String text, long sentAt, boolean mine) {}

    public interface Listener {
        /** A message for you. Socket thread. */
        void onMessage(Message message);

        /** A party member's chat key changed during this session (new install, or a server swapping keys). */
        void onKeyChanged(String name);
    }

    private static final SecureRandom RNG = new SecureRandom();
    private static volatile Listener listener;
    private static volatile Path keyFile;
    /** Lazily loaded / created; guarded by the class lock. */
    private static PrivateKey privateKey;
    private static byte[] publicRaw;
    /** Member UUID to raw public key, for the current party. */
    private static volatile Map<String, byte[]> keys = Map.of();
    /** First key seen per member this session (key-change warning). */
    private static final Map<String, byte[]> FIRST_KEYS = new ConcurrentHashMap<>();
    /** Hex of a peer's public key to the AES key shared with it. */
    private static final Map<String, SecretKeySpec> PAIR_KEYS = new ConcurrentHashMap<>();
    private static final LinkedHashSet<String> SEEN = new LinkedHashSet<>();

    private PartyChat() {}

    /** {@code PartyModule}: where the key pair lives, and who hears about messages. */
    public static void init(Path file, Listener l) {
        keyFile = file;
        listener = l;
    }

    /** In a party, on a server that relays chat, with a key. */
    public static boolean available() {
        return PartyClient.available() && PartyClient.party() != null && ensureKey();
    }

    /** Members (you included) whose mod can read party chat. */
    public static int readers() {
        PartyClient.Party p = PartyClient.party();
        if (p == null) return 0;
        Map<String, byte[]> k = keys;
        int n = 0;
        for (PartyClient.Member m : p.members()) if (k.containsKey(m.uuid())) n++;
        return n;
    }

    /**
     * Encrypts {@code text} for every party member with a key and sends it. Completes with a {@link PartyClient}
     * result code ({@code OK} once the server took it).
     */
    public static CompletableFuture<Integer> send(String text) {
        PartyClient.Party p = PartyClient.party();
        String me = TelemetricServer.selfUuid();
        if (p == null) return CompletableFuture.completedFuture(PartyClient.NOT_IN_PARTY);
        if (me == null || !ensureKey()) return CompletableFuture.completedFuture(PartyClient.NOT_CONNECTED);
        byte[] plain = PartyClient.utf8(text.strip(), MAX_TEXT);
        if (plain.length == 0) return CompletableFuture.completedFuture(PartyClient.BAD_REQUEST);
        try {
            Map<String, byte[]> k = new HashMap<>(keys);
            k.put(me, publicRaw()); // always readable by yourself, even before the server echoed your key
            byte[] msgKey = random(KEY_LEN), nonce = random(NONCE);
            byte[] meBytes = uuidBytes(me);
            byte[] ct = gcm(Cipher.ENCRYPT_MODE, msgKey, nonce, meBytes, plain);
            ByteBuffer b = ByteBuffer.allocate(MAX_BLOB);
            int countAt = 1 + NONCE;
            b.put((byte) VERSION).put(nonce).put((byte) 0);
            int n = 0;
            for (PartyClient.Member m : p.members()) {
                byte[] pub = k.get(m.uuid());
                if (pub == null) continue;
                byte[] wn = random(NONCE);
                byte[] rb = uuidBytes(m.uuid());
                byte[] wrapped = gcm(Cipher.ENCRYPT_MODE, pairKey(pub).getEncoded(), wn, concat(rb, meBytes), msgKey);
                if (b.remaining() < 16 + NONCE + WRAPPED + ct.length) break;
                b.put(rb).put(wn).put(wrapped);
                n++;
            }
            b.put(countAt, (byte) n);
            if (b.remaining() < ct.length) return CompletableFuture.completedFuture(PartyClient.BAD_REQUEST);
            b.put(ct);
            byte[] blob = new byte[b.position()];
            b.flip().get(blob);
            return PartyClient.sendChat(blob);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            Telemetric.LOGGER.warn("[Telemetric] Party chat encrypt failed: {}", e.toString());
            return CompletableFuture.completedFuture(PartyClient.BAD_REQUEST);
        }
    }

    // ---- link events (PartyClient) ----

    /** A socket said {@code welcome} with parties: tell the server our public key. */
    static void onWelcome() {
        if (!ensureKey()) return;
        byte[] pub = publicRaw();
        byte[] frame = new byte[1 + KEY_LEN];
        frame[0] = CHAT_KEY;
        System.arraycopy(pub, 0, frame, 1, KEY_LEN);
        TelemetricServer.sendBinary(frame);
    }

    static void onReset() {
        keys = Map.of();
    }

    static void onKeys(ByteBuffer b) {
        b.getInt(); // party id
        int n = b.get() & 0xFF;
        Map<String, byte[]> out = new HashMap<>();
        for (int i = 0; i < n; i++) {
            String uuid = PartyClient.readUuid(b);
            byte[] pub = new byte[KEY_LEN];
            b.get(pub);
            out.put(uuid, pub);
            byte[] first = FIRST_KEYS.putIfAbsent(uuid, pub);
            if (first != null && !Arrays.equals(first, pub)) {
                FIRST_KEYS.put(uuid, pub);
                Listener l = listener;
                if (l != null) l.onKeyChanged(nameOf(uuid));
            }
        }
        keys = Map.copyOf(out);
    }

    static void onChats(ByteBuffer b) {
        int pid = b.getInt();
        int n = b.get() & 0xFF;
        String me = TelemetricServer.selfUuid();
        for (int i = 0; i < n; i++) {
            long seq = b.getInt() & 0xFFFFFFFFL;
            String from = PartyClient.readUuid(b);
            long at = b.getLong();
            byte[] blob = new byte[b.getShort() & 0xFFFF];
            b.get(blob);
            if (!firstTime(pid + ":" + seq + ":" + at) || me == null) continue;
            String text = open(blob, me, from);
            if (text == null) continue; // not addressed to us (sent before we joined) or not readable
            Listener l = listener;
            if (l != null) l.onMessage(new Message(from, nameOf(from), text, at, from.equals(me)));
        }
    }

    // ---- crypto ----

    /** The text of {@code blob} if it holds a key wrapped for {@code me}, else null. */
    private static String open(byte[] blob, String me, String from) {
        try {
            ByteBuffer b = ByteBuffer.wrap(blob);
            if ((b.get() & 0xFF) != VERSION) return null;
            byte[] nonce = new byte[NONCE];
            b.get(nonce);
            int n = b.get() & 0xFF;
            byte[] meBytes = uuidBytes(me), fromBytes = uuidBytes(from);
            byte[] wrapNonce = null, wrapped = null;
            for (int i = 0; i < n; i++) {
                byte[] rb = new byte[16], wn = new byte[NONCE], w = new byte[WRAPPED];
                b.get(rb).get(wn).get(w);
                if (Arrays.equals(rb, meBytes)) {
                    wrapNonce = wn;
                    wrapped = w;
                }
            }
            if (wrapped == null) return null;
            byte[] senderPub = from.equals(me) ? publicRaw() : keys.get(from);
            if (senderPub == null) return null;
            byte[] msgKey = gcm(Cipher.DECRYPT_MODE, pairKey(senderPub).getEncoded(), wrapNonce,
                    concat(meBytes, fromBytes), wrapped);
            byte[] ct = new byte[b.remaining()];
            b.get(ct);
            String text = new String(gcm(Cipher.DECRYPT_MODE, msgKey, nonce, fromBytes, ct), StandardCharsets.UTF_8);
            // no colour codes or control characters from other players
            StringBuilder clean = new StringBuilder(text.length());
            text.codePoints().filter(c -> c != '§' && !Character.isISOControl(c)).forEach(clean::appendCodePoint);
            return clean.toString();
        } catch (GeneralSecurityException | RuntimeException e) {
            return null;
        }
    }

    private static byte[] gcm(int mode, byte[] key, byte[] nonce, byte[] aad, byte[] data) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, nonce));
        c.updateAAD(aad);
        return c.doFinal(data);
    }

    /** AES key shared with the owner of {@code peerRaw}: HKDF-SHA256 over the X25519 secret, bound to both keys. */
    private static SecretKeySpec pairKey(byte[] peerRaw) throws GeneralSecurityException {
        String id = HexFormat.of().formatHex(peerRaw);
        SecretKeySpec cached = PAIR_KEYS.get(id);
        if (cached != null) return cached;
        PrivateKey priv;
        byte[] mine;
        synchronized (PartyChat.class) {
            priv = privateKey;
            mine = publicRaw;
        }
        KeyAgreement ka = KeyAgreement.getInstance("X25519");
        ka.init(priv);
        ka.doPhase(publicKey(peerRaw), true);
        byte[] secret = ka.generateSecret();
        boolean mineFirst = Arrays.compareUnsigned(mine, peerRaw) <= 0;
        byte[] info = concat(HKDF_INFO, mineFirst ? mine : peerRaw, mineFirst ? peerRaw : mine, new byte[] {1});
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
        byte[] prk = mac.doFinal(secret);
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        SecretKeySpec key = new SecretKeySpec(mac.doFinal(info), "AES");
        if (PAIR_KEYS.size() > 256) PAIR_KEYS.clear();
        PAIR_KEYS.put(id, key);
        return key;
    }

    private static PublicKey publicKey(byte[] raw) throws GeneralSecurityException {
        return KeyFactory.getInstance("X25519").generatePublic(new X509EncodedKeySpec(concat(X25519_X509_PREFIX, raw)));
    }

    private static synchronized byte[] publicRaw() {
        return publicRaw;
    }

    /** Loads the key pair from {@link #keyFile}, or creates and saves one. False if neither worked. */
    private static synchronized boolean ensureKey() {
        if (privateKey != null) return true;
        Path file = keyFile;
        if (file == null) return false;
        try {
            if (Files.isRegularFile(file)) {
                String[] parts = Files.readString(file, StandardCharsets.US_ASCII).trim().split("\\s+");
                if (parts.length == 2) {
                    KeyFactory kf = KeyFactory.getInstance("X25519");
                    privateKey = kf.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(parts[0])));
                    publicRaw = Base64.getDecoder().decode(parts[1]);
                    if (publicRaw.length == KEY_LEN) return true;
                }
                Telemetric.LOGGER.warn("[Telemetric] Party chat key file is broken, making a new one");
            }
            KeyPair kp = KeyPairGenerator.getInstance("X25519").generateKeyPair();
            byte[] x509 = kp.getPublic().getEncoded();
            privateKey = kp.getPrivate();
            publicRaw = Arrays.copyOfRange(x509, x509.length - KEY_LEN, x509.length);
            Files.createDirectories(file.getParent());
            Files.writeString(file, Base64.getEncoder().encodeToString(privateKey.getEncoded()) + "\n"
                    + Base64.getEncoder().encodeToString(publicRaw) + "\n", StandardCharsets.US_ASCII);
            return true;
        } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
            Telemetric.LOGGER.warn("[Telemetric] Party chat key unavailable: {}", e.toString());
            privateKey = null;
            publicRaw = null;
            return false;
        }
    }

    // ---- helpers ----

    private static boolean firstTime(String id) {
        synchronized (SEEN) {
            if (!SEEN.add(id)) return false;
            if (SEEN.size() > SEEN_MAX) SEEN.remove(SEEN.iterator().next());
            return true;
        }
    }

    private static String nameOf(String uuid) {
        PartyClient.Party p = PartyClient.party();
        if (p != null) for (PartyClient.Member m : p.members()) if (m.uuid().equals(uuid)) return m.name();
        return "?";
    }

    private static byte[] random(int n) {
        byte[] b = new byte[n];
        RNG.nextBytes(b);
        return b;
    }

    private static byte[] uuidBytes(String uuid) {
        UUID u = UUID.fromString(uuid);
        return ByteBuffer.allocate(16).putLong(u.getMostSignificantBits()).putLong(u.getLeastSignificantBits()).array();
    }

    private static byte[] concat(byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        byte[] out = new byte[len];
        int off = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, off, p.length);
            off += p.length;
        }
        return out;
    }
}
