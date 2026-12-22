package dev.telemetric.game;

import dev.telemetric.config.ModPaths;
import com.mojang.blaze3d.platform.NativeImage;
import dev.telemetric.Telemetric;
import dev.telemetric.data.TelosData;
import dev.telemetric.data.TelosData.Bag;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The player's own picture (PNG/APNG/JPG/GIF) and sound (OGG/WAV/MP3) for loot bag drops.
 * <p>
 * Files live in {@code config/telemetric/custom/bags/<key>.<ext>}, keyed by the bags in {@code data/tables/rarities.json}.
 * They are imported through a native file picker, so players never need to find the folder. Telos shows a drop as a
 * totem pop; {@code GameRendererMixin} hands the stack to {@link #onDropAnimation}, which switches it to the bag's
 * banner model (or nothing) while {@link PopPicture} draws the picture itself. GIF / APNG frames are swapped every
 * rendered frame ({@link #onFrame}; long clips stream, see {@link AnimatedPicture}), Shiny Effect applies
 * {@link ShinyEffect}, and Play Full Clip holds the pop on screen until the clip has played once.
 * <p>
 * {@code SoundEngineMixin} asks {@link #replaceDropSound} about each {@code noise:player.bags.create_<sound>}, and a
 * custom file plays instead if there is one ({@link SoundFiles}).
 * <p>
 * Decoding runs on a background thread; the result is cached until the file changes.
 */
public final class CustomBagAdapter {

    public static final Path DIR = ModPaths.BAGS;
    private static final String DROP_SOUND = "noise:player.bags.create_";
    private static final String[] IMAGE_EXT = {"gif", "png", "jpg", "jpeg", "mp4"}, SOUND_EXT = {"ogg", "wav", "mp3"};
    private static final long MAX_FILE_BYTES = 15L << 20, MAX_GIF_BYTES = 50L << 20, ANIM_MS = 4000, PREVIEW_REOPEN_TICKS = 40;
    /** Item model of a pop without the banner ({@code minecraft:empty}: the picture is all there is). */
    private static final String NO_BANNER_MODEL = "bags/none";
    /** Pop tick count where it's fully on screen (vanilla's curve is flat there); Play Full Clip holds it here. */
    private static final int HOLD_TICKS = 21;
    /** Share of transparent pixels from which a picture gets extruded walls instead of a plain slab. */
    private static final float TRANSPARENT_SHARE = 0.10f;

    /**
     * Module settings. Null means off. {@code stopOnWorldChange} false: a custom sound that the game stopped on a world
     * or dimension change resumes where it was. {@code maxPx}: longest side pictures decode at (Picture Quality).
     * {@code style} gives each bag's own look (by bag key, never null).
     */
    public record Settings(boolean stopOnWorldChange, int maxPx, Function<String, Style> style) {}

    /**
     * One bag's settings. {@code scale}: size of the drop pop while it shows a custom picture (1 = normal).
     * {@code maxSoundSeconds}: where a custom sound is cut off. {@code shiny}: strength of the animated shiny effect
     * ({@link ShinyEffect}), 0 = off. {@code fullClip}: the pop waits until the GIF / APNG has played once.
     */
    public record Style(float volume, boolean showBanner, float scale, float thickness, float animSpeed, float shiny,
                        float maxSoundSeconds, boolean fullClip) {}

    private static volatile Settings settings;
    /** Scale for the pop on screen right now (1 unless it shows a custom picture). */
    private static volatile float popScale = 1f;
    /** Depth of the custom picture (1 = model default), applied as a Z scale on top of popScale. */
    private static volatile float popDepth = 1f;
    /** Pop playback speed right now (1 unless it shows a custom picture) and the tick progress carried between ticks. */
    private static volatile float popSpeed = 1f, popTickAcc = 0f;

    /** The custom sound playing right now (for resuming it after a world change), or null. */
    private record Playing(Path file, long startMs, float volume, float maxSeconds) {}

    private static Playing playing;
    private static Object lastLevel;

    private static final String TOTEM_SOUND = "minecraft:item.totem.use";
    /** How long a totem sound waits for its bag drop, and how long after a custom drop totem sounds stay muted. */
    private static final long TOTEM_WAIT_MS = 150, TOTEM_MUTE_MS = 1500;
    /** When the last drop with a custom sound was seen (0 = never). */
    private static volatile long lastCustomDropMs;
    /** A held-back totem sound that plays after {@link #TOTEM_WAIT_MS} unless a custom-sound drop shows up. */
    private static SoundInstance pendingTotem;
    private static long pendingTotemMs;
    private static boolean replayingTotem;

    private record Decoded(FileTime mtime, int maxPx, AnimatedPicture picture) {}

    private static int maxPx() {
        Settings s = settings;
        return s == null ? ImageFrames.MAX_SIZE : s.maxPx();
    }

    private static final Map<String, Decoded> CACHE = new HashMap<>();
    private static final Set<String> DECODING = new HashSet<>();
    /** Pictures decoded at the same time. */
    private static final java.util.concurrent.Semaphore DECODERS = new java.util.concurrent.Semaphore(2);
    /** Bag key → modified time of a picture file that failed to decode (not retried until the file changes). */
    private static final Map<String, FileTime> FAILED = new HashMap<>();

    /**
     * The pop on screen right now: its picture's playback (null for a still) and/or the shiny effect ({@code shiny} =
     * strength, 0 = off). {@code holdUntil}: the pop stays fully on screen until then (Play Full Clip; 0 = no hold).
     */
    private record Anim(AnimatedPicture picture, AnimatedPicture.Playback playback, long start, float shiny,
                        long durationMs, long holdUntil) {}

    private static Anim anim;
    private static boolean previewing, ticking;
    private static Screen reopen;
    private static int reopenIn;

    private CustomBagAdapter() {}

    public static void setSettings(Settings s) {
        settings = s;
        ensureTicker();
        if (s != null && ServerGate.onTelos()) warmAll();
    }

    private static void warmAll() {
        for (Bag bag : TelosData.BAGS.get().list()) {
            Path img = file(bag.key(), IMAGE_EXT);
            if (img != null) warm(bag.key(), img);
        }
    }

    /** Decoded pictures stay this long after the module was turned off or you left Telos. */
    private static final long KEEP_MS = 30_000;
    private static boolean wasWanted;
    private static long lastWantedMs;

    /** Decoded pictures (up to ~64 MB each) are only kept while bags can drop: loaded on joining Telos, freed after leaving. */
    private static void tickMemory() {
        boolean wanted = settings != null && ServerGate.onTelos();
        if (wanted && !wasWanted) warmAll();
        wasWanted = wanted;
        long now = System.currentTimeMillis();
        if (wanted || previewing || anim != null) {
            lastWantedMs = now;
            return;
        }
        if (now - lastWantedMs < KEEP_MS) return;
        List<Decoded> old;
        synchronized (CACHE) {
            if (CACHE.isEmpty()) return;
            old = List.copyOf(CACHE.values());
            CACHE.clear();
        }
        old.forEach(CustomBagAdapter::close);
    }

    /** The bag's custom file with one of these extensions, or null. */
    private static Path file(String key, String[] exts) {
        for (String ext : exts) {
            Path p = DIR.resolve(key + "." + ext);
            if (Files.isRegularFile(p)) return p;
        }
        return null;
    }

    public static boolean hasImage(String key) {
        return file(key, IMAGE_EXT) != null;
    }

    public static boolean hasSound(String key) {
        return file(key, SOUND_EXT) != null;
    }

    /** The bag's picture file failed to decode (and hasn't changed since). */
    public static boolean imageFailed(String key) {
        synchronized (FAILED) {
            return FAILED.containsKey(key);
        }
    }

    public static boolean isProcessing(String key) {
        synchronized (DECODING) {
            return DECODING.contains(key);
        }
    }

    /** Opens a native file picker (off the render thread), then copies the chosen file in as the bag's picture. */
    public static void pickImage(Bag bag, Consumer<String> result) {
        pick("Picture for the " + bag.label() + " bag", new String[]{"*.png", "*.jpg", "*.jpeg", "*.gif", "*.mp4"},
                "Images / video (PNG, APNG, JPG, GIF, MP4)", path -> {
                    String error = importFile(bag.key(), path, IMAGE_EXT, result); // success is reported once decoded
                    if (error != null) result.accept(error);
                });
    }

    /** Opens a native file picker, then copies the chosen file in as the bag's drop sound. */
    public static void pickSound(Bag bag, Consumer<String> result) {
        pick("Drop sound for the " + bag.label() + " bag", new String[]{"*.ogg", "*.wav", "*.mp3"}, "Audio (OGG, WAV, MP3)",
                path -> result.accept(importFile(bag.key(), path, SOUND_EXT, null)));
    }

    /** Deletes the bag's picture or sound. */
    public static boolean clear(Bag bag, boolean image) {
        boolean any = false;
        for (String ext : image ? IMAGE_EXT : SOUND_EXT) {
            try {
                any |= Files.deleteIfExists(DIR.resolve(bag.key() + "." + ext));
            } catch (IOException e) {
                Telemetric.LOGGER.warn("Custom bag file not deleted: {}", e.toString());
            }
        }
        if (image) dropCache(bag.key());
        return any;
    }

    /**
     * @param decoded for pictures: told the decode result later (see {@link #warm(String, Path, Consumer)})
     * @return null if the file was copied in, otherwise an error message for the player
     */
    private static String importFile(String key, Path source, String[] exts, Consumer<String> decoded) {
        try {
            String name = source.getFileName().toString().toLowerCase(Locale.ROOT);
            String ext = name.substring(name.lastIndexOf('.') + 1);
            if (!List.of(exts).contains(ext)) return "Unsupported file type ." + ext;
            long max = ext.equals("gif") || ext.equals("png") ? MAX_GIF_BYTES : MAX_FILE_BYTES; // png: may be APNG
            if (Files.size(source) > max) return "File is larger than " + (max >> 20) + " MB";
            byte[] data = Files.readAllBytes(source); // read first: the source may be one of the files deleted below
            Files.createDirectories(DIR);
            for (String e : exts) Files.deleteIfExists(DIR.resolve(key + "." + e));
            Path target = DIR.resolve(key + "." + (ext.equals("jpeg") ? "jpg" : ext));
            Files.write(target, data);
            if (exts == IMAGE_EXT) {
                dropCache(key);
                warm(key, target, decoded);
            }
            return null;
        } catch (IOException | RuntimeException e) {
            Telemetric.LOGGER.warn("Custom bag file not imported from {}: {}", source, e.toString());
            return "Could not use that file";
        }
    }

    private static void pick(String title, String[] patterns, String description, Consumer<Path> chosen) {
        Thread t = new Thread(() -> {
            String path;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer filters = stack.mallocPointer(patterns.length);
                for (String p : patterns) filters.put(stack.UTF8(p));
                filters.flip();
                path = TinyFileDialogs.tinyfd_openFileDialog(title, "", filters, description, false);
            }
            if (path != null) chosen.accept(Path.of(path)); // copy on this thread, not the render thread
        }, "telemetric-file-picker");
        t.setDaemon(true);
        t.start();
    }

    private static void dropCache(String key) {
        Decoded old;
        synchronized (CACHE) {
            old = CACHE.remove(key);
        }
        if (old != null) Minecraft.getInstance().execute(() -> close(old)); // it may still be on screen this frame
    }

    private static void close(Decoded d) {
        if (anim != null && anim.picture() == d.picture()) stopAnim();
        d.picture().close();
    }

    /** The cached frames if they're decoded and still fresh. Otherwise starts decoding and returns null. */
    private static Decoded frames(String key, Path file) {
        FileTime mtime;
        try {
            mtime = Files.getLastModifiedTime(file);
        } catch (IOException e) {
            return null;
        }
        synchronized (CACHE) {
            Decoded d = CACHE.get(key);
            if (d != null && d.mtime().equals(mtime) && d.maxPx() == maxPx()) return d;
        }
        warm(key, file);
        return null;
    }

    private static void warm(String key, Path file) {
        warm(key, file, null);
    }

    /**
     * Decodes on a background thread, one at a time per bag. {@code done} (may be null) gets null once the picture is
     * ready, or an error message for the player, on the client thread. A file that failed isn't retried until it changes.
     */
    private static void warm(String key, Path file, Consumer<String> done) {
        synchronized (DECODING) {
            if (!DECODING.add(key)) {
                if (done != null) done.accept(null);
                return;
            }
        }
        Thread t = new Thread(() -> {
            String error = null;
            try {
                FileTime mtime = Files.getLastModifiedTime(file);
                synchronized (FAILED) {
                    if (done == null && mtime.equals(FAILED.get(key))) return; // known bad file: don't retry every pop
                }
                int px = maxPx();
                synchronized (CACHE) {
                    Decoded d = CACHE.get(key);
                    if (d != null && d.mtime().equals(mtime) && d.maxPx() == px) return;
                }
                AnimatedPicture picture;
                DECODERS.acquireUninterruptibly();
                try {
                    picture = AnimatedPicture.load(file, px);
                } catch (IOException | RuntimeException e) {
                    synchronized (FAILED) {
                        FAILED.put(key, mtime);
                    }
                    throw e;
                } finally {
                    DECODERS.release();
                }
                synchronized (FAILED) {
                    FAILED.remove(key);
                }
                Decoded fresh = new Decoded(mtime, px, picture), old;
                synchronized (CACHE) {
                    old = CACHE.put(key, fresh);
                }
                if (old != null) Minecraft.getInstance().execute(() -> close(old));
            } catch (IOException | RuntimeException e) {
                Telemetric.LOGGER.warn("Custom bag picture {} not decoded", key, e);
                boolean mp4 = file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".mp4");
                error = !mp4 ? "Picture could not be decoded"
                        : e instanceof IOException && e.getMessage() != null && e.getMessage().startsWith("MP4")
                        ? e.getMessage() // names the file's H.264 profile
                        : "MP4 could not be decoded - re-encode as H.264 Baseline profile (see tooltip)";
            } finally {
                if (done != null) {
                    String msg = error;
                    Minecraft.getInstance().execute(() -> done.accept(msg));
                }
                synchronized (DECODING) {
                    DECODING.remove(key);
                }
            }
        }, "telemetric-bag-decode");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY); // runs while you join: don't compete with the game
        t.start();
    }

    /** {@code GameRendererMixin}: a totem pop is about to show {@code stack}. */
    public static void onDropAnimation(ItemStack stack) {
        popScale = 1f;
        popDepth = 1f;
        popSpeed = 1f;
        popTickAcc = 0f;
        PopPicture.end();
        stopAnim();
        Settings s = settings;
        if (s == null || !ServerGate.onTelos() && !previewing) return;
        Identifier model = stack.get(DataComponents.ITEM_MODEL);
        Bag bag = model == null ? null : TelosData.BAGS.get().byTotem().get(model.getPath());
        if (bag != null && hasSound(bag.key())) customDropSeen();
        Path file = bag == null ? null : file(bag.key(), IMAGE_EXT);
        if (file == null) return;
        Decoded d = frames(bag.key(), file);
        if (d == null) return; // still decoding, so the default totem shows this time
        try {
            Style st = s.style().apply(bag.key());
            float shiny = st.shiny();
            AnimatedPicture pic = d.picture();
            PopPicture.show(shiny > 0 ? ShinyEffect.apply(pic.first(), 0, shiny) : pic.first());
            PopPicture.begin(pic.transparentShare >= TRANSPARENT_SHARE);
            String custom = st.showBanner() ? "bags/" + bag.model() : NO_BANNER_MODEL;
            stack.set(DataComponents.ITEM_MODEL, Identifier.fromNamespaceAndPath(Telemetric.MOD_ID, custom));
            popScale = st.scale();
            popDepth = Math.max(0.02f, st.thickness());
            popSpeed = Math.clamp(st.animSpeed(), 0.05f, 1f);
            if (pic.animated() || shiny > 0) {
                long now = System.currentTimeMillis(), duration = (long) (ANIM_MS / popSpeed), hold = 0;
                boolean full = st.fullClip() && pic.animated();
                if (full) {
                    hold = now + pic.totalMs;
                    // after the hold the pop needs HOLD_TICKS more (slowed) ticks to fly out
                    duration = Math.max(duration, pic.totalMs + (long) (HOLD_TICKS * 50 / popSpeed) + 250);
                }
                anim = new Anim(pic, pic.animated() ? pic.play(!full) : null, now, shiny, duration, hold);
                lastFrame = 0;
            }
        } catch (RuntimeException e) {
            Telemetric.LOGGER.warn("Custom bag picture not shown: {}", e.toString());
        }
    }

    private static void ensureTicker() {
        if (ticking) return;
        ticking = true;
        ClientTickEvents.END_CLIENT_TICK.register(mc -> tick());
    }

    /** {@code ScreenEffectRendererMixin}: how much to scale the totem pop on screen. */
    public static float popScale() {
        return popScale;
    }

    /** {@code ScreenEffectRendererMixin}: extra Z scale (Picture Thickness) for the totem pop. */
    public static float popDepth() {
        return popDepth;
    }

    /** {@code ScreenEffectRendererMixin}: draws the custom picture with the pop's pose (nothing for ordinary pops). */
    public static void submitPicture(PoseStack pose, SubmitNodeCollector collector) {
        PopPicture.submit(pose, collector);
    }

    /**
     * {@code ScreenEffectRendererMixin} (pop tick, {@code ticks} = vanilla's countdown): true = let vanilla count this
     * tick down. At Animation Speed below 100 % only every 1/speed-th tick counts, so the pop stays on screen longer;
     * Play Full Clip stops the countdown at {@link #HOLD_TICKS} until the clip has played.
     */
    public static boolean popTickAdvances(int ticks) {
        if (ticks <= 0) {
            popSpeed = 1f;
            popTickAcc = 0f;
            return true;
        }
        if (holding(ticks)) return false;
        float sp = popSpeed;
        if (sp >= 1f) return true;
        float acc = popTickAcc + sp;
        if (acc < 1f) {
            popTickAcc = acc;
            return false;
        }
        popTickAcc = acc - 1f;
        return true;
    }

    /** {@code ScreenEffectRendererMixin}: the partial tick for the pop, slowed by Animation Speed, 0 while held. */
    public static float popPartialTick(float partialTick, int ticks) {
        if (holding(ticks)) return 0f;
        float sp = popSpeed;
        return sp >= 1f ? partialTick : popTickAcc + partialTick * sp;
    }

    private static boolean holding(int ticks) {
        Anim a = anim;
        return a != null && ticks <= HOLD_TICKS && a.holdUntil() > System.currentTimeMillis();
    }

    private static void stopAnim() {
        Anim a = anim;
        anim = null;
        if (a != null && a.playback() != null) a.playback().close();
        ShinyEffect.release();
        lastFrame = -1;
    }

    private static final long SHINY_FRAME_MS = 16;
    /** Frame of the running animation last put on the texture (-1 = none) and when the shiny was last redrawn. */
    private static long lastFrame = -1, lastShinyMs;

    /** {@code GameRendererMixin}, once per rendered frame: puts the current GIF / APNG frame (and shiny) on screen. */
    public static void onFrame() {
        Anim a = anim;
        if (a == null) return;
        long now = System.currentTimeMillis(), elapsed = now - a.start();
        if (elapsed > a.durationMs()) {
            stopAnim();
            return;
        }
        try {
            NativeImage frame = a.playback() != null ? a.playback().image(elapsed) : a.picture().first();
            long index = a.playback() != null ? a.playback().shown() : 0;
            boolean changed = index != lastFrame;
            // shiny changes every frame, so it's redrawn at most every SHINY_FRAME_MS (high-FPS cost)
            if (a.shiny() > 0) {
                if (changed || now - lastShinyMs >= SHINY_FRAME_MS) {
                    PopPicture.show(ShinyEffect.apply(frame, elapsed, a.shiny()));
                    lastShinyMs = now;
                }
            } else if (changed) {
                PopPicture.show(frame);
            }
            lastFrame = index;
        } catch (RuntimeException e) {
            Telemetric.LOGGER.warn("Custom bag animation stopped: {}", e.toString());
            stopAnim();
        }
    }

    /** Reopens the screen that a preview closed, resumes stopped sounds (frames are swapped in {@link #onFrame}). */
    private static void tick() {
        tickWorldChange();
        tickPendingTotem();
        tickMemory();
        if (reopen != null && --reopenIn <= 0) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.screen == null) mc.setScreen(reopen);
            reopen = null;
        }
    }

    /** {@code SoundEngineMixin}: true if the custom file plays instead of this vanilla sound. */
    public static boolean replaceDropSound(Identifier soundId) {
        Settings s = settings;
        if (s == null || !soundId.toString().startsWith(DROP_SOUND)) return false;
        if (!ServerGate.onTelos() && !previewing) return false;
        Bag bag = TelosData.BAGS.get().bySound().get(soundId.toString().substring(DROP_SOUND.length()));
        Path file = bag == null ? null : file(bag.key(), SOUND_EXT);
        if (file == null) return false;
        Style st = s.style().apply(bag.key());
        SoundFiles.play(file, st.volume(), st.maxSoundSeconds());
        playing = new Playing(file, System.currentTimeMillis(), st.volume(), st.maxSoundSeconds());
        customDropSeen();
        return true;
    }

    /**
     * {@code SoundEngineMixin}: true = mute this {@code item.totem.use}. Telos plays it with every bag pop, so it would
     * sound over a custom file. Near a custom-sound drop it's muted; otherwise it's held back for
     * {@link #TOTEM_WAIT_MS} (the drop may come right after it) and played normally if no custom drop showed up.
     */
    public static boolean muteTotemSound(SoundInstance sound) {
        if (replayingTotem || settings == null || !TOTEM_SOUND.equals(sound.getIdentifier().toString())) return false;
        if (!ServerGate.onTelos() && !previewing) return false;
        if (System.currentTimeMillis() - lastCustomDropMs < TOTEM_MUTE_MS) return true;
        if (!anyCustomSound()) return false;
        if (pendingTotem == null) {
            pendingTotem = sound;
            pendingTotemMs = System.currentTimeMillis();
        }
        return true;
    }

    private static boolean anyCustomSound() {
        for (Bag bag : TelosData.BAGS.get().list()) if (hasSound(bag.key())) return true;
        return false;
    }

    private static void customDropSeen() {
        lastCustomDropMs = System.currentTimeMillis();
        pendingTotem = null;
    }

    /** Plays a held-back totem sound once its wait is over (no custom-sound drop came). */
    private static void tickPendingTotem() {
        SoundInstance s = pendingTotem;
        if (s == null || System.currentTimeMillis() - pendingTotemMs < TOTEM_WAIT_MS) return;
        pendingTotem = null;
        replayingTotem = true;
        try {
            Minecraft.getInstance().getSoundManager().play(s);
        } catch (RuntimeException e) {
            Telemetric.LOGGER.debug("Held-back totem sound not played: {}", e.toString());
        } finally {
            replayingTotem = false;
        }
    }

    /**
     * The game stops every sound when the world / dimension changes. With Stop On World Change off, a custom sound
     * that was still inside its length cap starts again where it was.
     */
    private static void tickWorldChange() {
        Object level = Minecraft.getInstance().level;
        if (level == lastLevel) return;
        boolean switched = lastLevel != null && level != null;
        lastLevel = level;
        Playing p = playing;
        if (p == null) return;
        float elapsed = (System.currentTimeMillis() - p.startMs()) / 1000f;
        Settings s = settings;
        if (!switched || s == null || s.stopOnWorldChange() || elapsed >= p.maxSeconds()) {
            playing = null;
            SoundFiles.stop();
            return;
        }
        SoundFiles.play(p.file(), p.volume(), p.maxSeconds(), elapsed);
    }

    /** Plays the bag's drop pop and sound right now (closes the open screen while the pop shows, at least 2 s). */
    public static void preview(Bag bag) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        ItemStack stack = new ItemStack(Items.PAPER);
        stack.set(DataComponents.ITEM_MODEL, Identifier.fromNamespaceAndPath("telos", bag.totem()));
        reopen = mc.screen;
        reopenIn = (int) PREVIEW_REOPEN_TICKS;
        mc.setScreen(null);
        previewing = true;
        try {
            mc.gameRenderer.displayItemActivation(stack);
            Anim a = anim;
            if (a != null) reopenIn = (int) Math.max(PREVIEW_REOPEN_TICKS, a.durationMs() / 50);
            Identifier sound = Identifier.parse(DROP_SOUND + bag.sound());
            if (!replaceDropSound(sound)) SoundAdapter.play(sound.toString(), 1f, 1f);
        } finally {
            previewing = false;
        }
    }

    /** True while {@link #preview} is running. Drop counters have to ignore it. */
    public static boolean isPreviewing() {
        return previewing;
    }
}
