package dev.telemetric.game;

import com.google.common.hash.HashCode;
import com.google.common.hash.Hashing;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.telemetric.Telemetric;
import dev.telemetric.config.ModPaths;
import dev.telemetric.mixin.DownloadedPackSourceAccessor;
import dev.telemetric.mixin.ServerPackManagerAccessor;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.resources.server.DownloadedPackSource;
import net.minecraft.client.resources.server.PackLoadFeedback;
import net.minecraft.client.resources.server.PackReloadConfig;
import net.minecraft.client.resources.server.ServerPackManager;
import net.minecraft.server.packs.repository.Pack;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Server Pack Cache. Works inside vanilla's server-pack system ({@link DownloadedPackSource} / {@link ServerPackManager}),
 * so the Telos pack always stays a real server pack: loaded from vanilla's own {@code downloads/} cache, hash-checked,
 * never listed in the Resource Packs screen, never copied anywhere.
 * <ul>
 *   <li><b>Remember</b>: while on Telos, the active server packs (id, url, SHA-1, cached file) are saved to
 *       {@code config/telemetric/saved/server-packs.json}.</li>
 *   <li><b>Preload</b>: on the first resource load at startup the saved packs (file SHA-1 re-checked) are added to the
 *       manager as already active, so they are part of the startup load.</li>
 *   <li><b>Reuse</b>: when Telos pushes a pack that is already active with the same id + hash, the server gets
 *       accepted/downloaded/applied straight away and nothing reloads. A changed hash goes through vanilla as usual.</li>
 *   <li><b>Pop grace</b>: pops from Telos are held back {@value #POP_GRACE_MS} ms, so a pop + re-push of the same pack
 *       (server switch) doesn't reload.</li>
 *   <li><b>Keep</b>: on disconnect the Telos packs stay active; they're dropped when joining another server, a server
 *       with packs disabled or a singleplayer world.</li>
 * </ul>
 * {@code ServerPackData} and its status enums are package-private, so they're reached by reflection (unobfuscated names).
 */
public final class ServerPackAdapter {

    private ServerPackAdapter() {}

    private static final Path FILE = ModPaths.SERVER_PACKS;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    static final long POP_GRACE_MS = 10_000;

    private record Entry(UUID id, String url, String hash, String path) {}

    // Settings are pushed by ServerPackCacheModule and also kept in FILE, so the startup preload doesn't depend on
    // when the module config is loaded.
    private static boolean enabled, preload = true, keep = true;
    private static List<Entry> saved = new ArrayList<>();

    private static boolean sessionTelos, preloadDone;
    private static final Map<Object, Long> deferredPops = new IdentityHashMap<>();
    private static int tickCounter;

    static {
        load();
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(client -> tick());
    }

    // ---------------------------------------------------------------- module side

    public static void configure(boolean enabled, boolean preload, boolean keep) {
        if (enabled == ServerPackAdapter.enabled && preload == ServerPackAdapter.preload && keep == ServerPackAdapter.keep) return;
        ServerPackAdapter.enabled = enabled;
        ServerPackAdapter.preload = preload;
        ServerPackAdapter.keep = keep;
        write();
        if (!sessionTelos && (!enabled || !keep)) dropKept(); // packs only we keep alive go away right now
    }

    /** "Forget Cached Pack": drops kept packs (when not on Telos) and the saved entries. */
    public static void forget() {
        if (!sessionTelos) dropKept();
        saved = new ArrayList<>();
        write();
    }

    public static int savedCount() {
        return saved.size();
    }

    private static boolean active() {
        return enabled && Data.OK;
    }

    // ---------------------------------------------------------------- hooks

    /** {@code ConnectScreen.startConnecting}: main thread, before any packet of the new connection. */
    public static void onConnecting(ServerData server) {
        boolean telos = server != null && ServerGate.isTelosAddress(server.ip);
        sessionTelos = telos && server.getResourcePackStatus() != ServerData.ServerPackStatus.DISABLED;
        if (!sessionTelos) dropKept();
    }

    /** Lambda of {@code DownloadedPackSource#createRepositorySource}: the first call is the startup resource load. */
    public static void preloadOnce(DownloadedPackSource source) {
        if (preloadDone) return;
        preloadDone = true;
        if (!active() || !preload || saved.isEmpty()) return;
        try {
            List<Object> datas = new ArrayList<>();
            List<PackReloadConfig.IdAndPath> paths = new ArrayList<>();
            for (Entry e : saved) {
                Path file = Path.of(e.path());
                if (!Files.isRegularFile(file)) continue;
                HashCode hash = HashCode.fromString(e.hash());
                @SuppressWarnings("deprecation") // the hash the server sends is SHA-1
                HashCode actual = com.google.common.io.Files.asByteSource(file.toFile()).hash(Hashing.sha1());
                if (!hash.equals(actual)) {
                    Telemetric.LOGGER.info("Server Pack Cache: {} changed on disk, not preloading it", file.getFileName());
                    continue;
                }
                Object data = Data.create(e.id(), URI.create(e.url()).toURL(), hash);
                Data.PATH.set(data, file);
                Data.DOWNLOAD.set(data, Data.DONE);
                Data.ACTIVATION.set(data, Data.ACTIVE);
                Data.ACCEPTED.setBoolean(data, true);
                datas.add(data);
                paths.add(new PackReloadConfig.IdAndPath(e.id(), file));
            }
            if (datas.isEmpty()) return;
            DownloadedPackSourceAccessor acc = (DownloadedPackSourceAccessor) source;
            List<Pack> packs = acc.telemetric$loadRequestedPacks(paths);
            if (packs == null) {
                Telemetric.LOGGER.warn("Server Pack Cache: cached pack failed to open, skipping preload");
                return;
            }
            acc.telemetric$setPackSource(DownloadedPackSourceAccessor.telemetric$configureSource(packs));
            ((ServerPackManagerAccessor) acc.telemetric$manager()).telemetric$packs().addAll(datas);
            Telemetric.LOGGER.info("Server Pack Cache: preloaded {} Telos server pack(s)", datas.size());
        } catch (Exception ex) {
            Telemetric.LOGGER.warn("Server Pack Cache: preload failed", ex);
        }
    }

    /** {@code ServerPackManager#pushPack}: true = answered here (same pack already active), vanilla skipped. */
    public static boolean reuseOnPush(ServerPackManager manager, UUID id, HashCode hash) {
        if (!active() || !sessionTelos || hash == null) return false;
        ServerPackManagerAccessor m = (ServerPackManagerAccessor) manager;
        if (m.telemetric$promptStatus() != ServerPackManager.PackPromptStatus.ALLOWED) return false;
        try {
            for (Object p : m.telemetric$packs()) {
                if (!id.equals(Data.ID.get(p)) || Data.isRemoved(p) || !hash.equals(Data.HASH.get(p))
                        || Data.ACTIVATION.get(p) != Data.ACTIVE) continue;
                deferredPops.remove(p);
                PackLoadFeedback feedback = m.telemetric$feedback();
                feedback.reportUpdate(id, PackLoadFeedback.Update.ACCEPTED);
                feedback.reportUpdate(id, PackLoadFeedback.Update.DOWNLOADED);
                feedback.reportFinalResult(id, PackLoadFeedback.FinalResult.APPLIED);
                Telemetric.debug("Server Pack Cache: reused active pack {}", id);
                return true;
            }
        } catch (ReflectiveOperationException ex) {
            Telemetric.LOGGER.warn("Server Pack Cache: reuse failed", ex);
        }
        return false;
    }

    /**
     * {@code ServerPackManager#popPack} ({@code id}) / {@code #popAll} ({@code null}) while on Telos: active packs are
     * held back for {@link #POP_GRACE_MS}, everything else is removed like vanilla. True = handled here.
     */
    public static boolean deferPop(ServerPackManager manager, UUID id) {
        if (!active() || !sessionTelos) return false;
        ServerPackManagerAccessor m = (ServerPackManagerAccessor) manager;
        long now = System.currentTimeMillis();
        try {
            for (Object p : m.telemetric$packs()) {
                if (Data.isRemoved(p) || (id != null && !id.equals(Data.ID.get(p)))) continue;
                if (Data.ACTIVATION.get(p) == Data.ACTIVE && Data.HASH.get(p) != null) deferredPops.putIfAbsent(p, now);
                else Data.remove(p);
            }
        } catch (ReflectiveOperationException ex) {
            Telemetric.LOGGER.warn("Server Pack Cache: pop failed", ex);
            return false;
        }
        m.telemetric$registerForUpdate();
        return true;
    }

    /**
     * {@code DownloadedPackSource#cleanupAfterDisconnect}: with Keep on, active Telos packs stay and the rest is popped.
     * True = handled here, vanilla skipped.
     */
    public static boolean cleanupKeeping(DownloadedPackSource source) {
        if (sessionTelos && active()) saveActive();
        sessionTelos = false;
        deferredPops.clear(); // kept: they stay active; not kept: vanilla's popAll removes them
        if (!active() || !keep) return false;
        DownloadedPackSourceAccessor acc = (DownloadedPackSourceAccessor) source;
        ServerPackManager manager = acc.telemetric$manager();
        ServerPackManagerAccessor m = (ServerPackManagerAccessor) manager;
        boolean kept = false;
        try {
            for (Object p : m.telemetric$packs()) {
                if (Data.isRemoved(p)) continue;
                if (Data.ACTIVATION.get(p) == Data.ACTIVE && isSaved(p)) kept = true;
                else Data.remove(p);
            }
        } catch (ReflectiveOperationException ex) {
            Telemetric.LOGGER.warn("Server Pack Cache: keep failed", ex);
            return false;
        }
        if (!kept) return false; // nothing of ours: plain vanilla cleanup
        m.telemetric$registerForUpdate();
        acc.telemetric$setPackFeedback(DownloadedPackSourceAccessor.telemetric$logOnlyFeedback());
        manager.resetPromptStatus();
        return true;
    }

    /** Removes the kept/preloaded Telos packs (one resource reload). Joining another server or a local world. */
    public static void dropKept() {
        deferredPops.clear();
        ServerPackManagerAccessor m = manager();
        if (m == null || !Data.OK) return;
        boolean any = false;
        try {
            for (Object p : m.telemetric$packs()) {
                if (!Data.isRemoved(p) && isSaved(p)) {
                    Data.remove(p);
                    any = true;
                }
            }
        } catch (ReflectiveOperationException ex) {
            Telemetric.LOGGER.warn("Server Pack Cache: drop failed", ex);
        }
        if (any) m.telemetric$registerForUpdate();
    }

    private static void tick() {
        if (!Data.OK) return;
        if (!deferredPops.isEmpty()) {
            ServerPackManagerAccessor m = manager();
            long now = System.currentTimeMillis();
            boolean changed = false;
            for (Iterator<Map.Entry<Object, Long>> it = deferredPops.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<Object, Long> e = it.next();
                if (now - e.getValue() < POP_GRACE_MS) continue;
                Object key = e.getKey(); // IdentityHashMap entries are invalid after it.remove()
                it.remove();
                try {
                    Data.remove(key);
                    changed = true;
                } catch (ReflectiveOperationException ex) {
                    Telemetric.LOGGER.warn("Server Pack Cache: pop failed", ex);
                }
            }
            if (changed && m != null) m.telemetric$registerForUpdate();
        }
        if (sessionTelos && active() && ++tickCounter % 20 == 0) saveActive();
    }

    // ---------------------------------------------------------------- state

    private static ServerPackManagerAccessor manager() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return null;
        DownloadedPackSource source = mc.getDownloadedPackSource();
        if (source == null) return null;
        return (ServerPackManagerAccessor) ((DownloadedPackSourceAccessor) source).telemetric$manager();
    }

    /** Saves the active packs once nothing is downloading or reloading (all live packs active). */
    private static void saveActive() {
        ServerPackManagerAccessor m = manager();
        if (m == null) return;
        List<Entry> now = new ArrayList<>();
        try {
            for (Object p : m.telemetric$packs()) {
                if (Data.isRemoved(p)) continue;
                if (Data.ACTIVATION.get(p) != Data.ACTIVE) return; // still in progress
                Object hash = Data.HASH.get(p);
                Object path = Data.PATH.get(p);
                if (hash == null || path == null) continue; // unverifiable or not a download
                now.add(new Entry((UUID) Data.ID.get(p), Data.URL.get(p).toString(), hash.toString(),
                        ((Path) path).toAbsolutePath().toString()));
            }
        } catch (ReflectiveOperationException ex) {
            return;
        }
        if (now.isEmpty() || now.equals(saved)) return;
        saved = now;
        write();
        Telemetric.debug("Server Pack Cache: saved {} pack(s)", now.size());
    }

    private static boolean isSaved(Object p) throws ReflectiveOperationException {
        Object id = Data.ID.get(p);
        Object hash = Data.HASH.get(p);
        if (hash == null) return false;
        String h = hash.toString();
        for (Entry e : saved) if (e.id().equals(id) && e.hash().equalsIgnoreCase(h)) return true;
        return false;
    }

    private static void load() {
        if (!Files.isRegularFile(FILE)) return;
        try {
            JsonObject o = JsonParser.parseString(Files.readString(FILE, StandardCharsets.UTF_8)).getAsJsonObject();
            if (o.has("enabled")) enabled = o.get("enabled").getAsBoolean();
            if (o.has("preload")) preload = o.get("preload").getAsBoolean();
            if (o.has("keep")) keep = o.get("keep").getAsBoolean();
            List<Entry> list = new ArrayList<>();
            if (o.has("packs")) for (JsonElement el : o.getAsJsonArray("packs")) {
                JsonObject p = el.getAsJsonObject();
                list.add(new Entry(UUID.fromString(p.get("id").getAsString()), p.get("url").getAsString(),
                        p.get("hash").getAsString(), p.get("path").getAsString()));
            }
            saved = list;
        } catch (Exception ex) {
            Telemetric.LOGGER.warn("Server Pack Cache: could not read {}", FILE, ex);
        }
    }

    private static void write() {
        JsonObject o = new JsonObject();
        o.addProperty("enabled", enabled);
        o.addProperty("preload", preload);
        o.addProperty("keep", keep);
        JsonArray packs = new JsonArray();
        for (Entry e : saved) {
            JsonObject p = new JsonObject();
            p.addProperty("id", e.id().toString());
            p.addProperty("url", e.url());
            p.addProperty("hash", e.hash());
            p.addProperty("path", e.path());
            packs.add(p);
        }
        o.add("packs", packs);
        try {
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, GSON.toJson(o), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            Telemetric.LOGGER.warn("Server Pack Cache: could not write {}", FILE, ex);
        }
    }

    // ---------------------------------------------------------------- ServerPackData (package-private in vanilla)

    private static final class Data {
        static final boolean OK;
        static Constructor<?> NEW;
        static Field ID, URL, HASH, PATH, DOWNLOAD, ACTIVATION, ACCEPTED;
        static Method IS_REMOVED, SET_REMOVAL;
        static Object DONE, ACTIVE, SERVER_REMOVED;

        static {
            boolean ok = false;
            try {
                String base = "net.minecraft.client.resources.server.ServerPackManager$";
                Class<?> c = Class.forName(base + "ServerPackData");
                Class<?> removal = Class.forName(base + "RemovalReason");
                NEW = c.getDeclaredConstructor(UUID.class, java.net.URL.class, HashCode.class);
                ID = c.getDeclaredField("id");
                URL = c.getDeclaredField("url");
                HASH = c.getDeclaredField("hash");
                PATH = c.getDeclaredField("path");
                DOWNLOAD = c.getDeclaredField("downloadStatus");
                ACTIVATION = c.getDeclaredField("activationStatus");
                ACCEPTED = c.getDeclaredField("promptAccepted");
                IS_REMOVED = c.getDeclaredMethod("isRemoved");
                SET_REMOVAL = c.getDeclaredMethod("setRemovalReasonIfNotSet", removal);
                for (var member : new java.lang.reflect.AccessibleObject[]{NEW, ID, URL, HASH, PATH, DOWNLOAD,
                        ACTIVATION, ACCEPTED, IS_REMOVED, SET_REMOVAL}) member.setAccessible(true);
                DONE = constant(Class.forName(base + "PackDownloadStatus"), "DONE");
                ACTIVE = constant(Class.forName(base + "ActivationStatus"), "ACTIVE");
                SERVER_REMOVED = constant(removal, "SERVER_REMOVED");
                ok = true;
            } catch (ReflectiveOperationException | RuntimeException ex) {
                Telemetric.LOGGER.warn("Server Pack Cache: vanilla server-pack internals changed, feature off", ex);
            }
            OK = ok;
        }

        private static Object constant(Class<?> type, String name) throws NoSuchFieldException {
            for (Object c : type.getEnumConstants()) if (((Enum<?>) c).name().equals(name)) return c;
            throw new NoSuchFieldException(type.getName() + "." + name);
        }

        static Object create(UUID id, URL url, HashCode hash) throws ReflectiveOperationException {
            return NEW.newInstance(id, url, hash);
        }

        static boolean isRemoved(Object p) throws ReflectiveOperationException {
            return (boolean) IS_REMOVED.invoke(p);
        }

        static void remove(Object p) throws ReflectiveOperationException {
            SET_REMOVAL.invoke(p, SERVER_REMOVED);
        }
    }
}
