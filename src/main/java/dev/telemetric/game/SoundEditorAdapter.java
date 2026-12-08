package dev.telemetric.game;

import com.mojang.blaze3d.audio.SoundBuffer;
import dev.telemetric.Telemetric;
import dev.telemetric.mixin.SoundManagerAccessor;
import dev.telemetric.mixin.WeighedSoundEventsAccessor;
import dev.telemetric.sound.SoundCatalog;
import dev.telemetric.sound.SoundCatalog.SoundInfo;
import dev.telemetric.sound.SoundCatalog.Variant;
import dev.telemetric.sound.SoundEdit;
import dev.telemetric.sound.SoundEdits;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.FiniteAudioStream;
import net.minecraft.client.sounds.JOrbisAudioStream;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.client.sounds.Weighted;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Util;
import net.minecraft.util.valueproviders.ConstantFloat;
import org.lwjgl.BufferUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Sound Editor's link to the sound engine.
 * <ul>
 *   <li>{@link #catalog()}: every loaded sound event with its files and the resource pack each file comes from.</li>
 *   <li>{@link #edited}: called from {@code SoundManagerMixin} whenever a sound event is looked up. An edited event
 *   resolves to your file ({@code telemetric:sounds/edit/<hash>.ogg}, opened by {@code SoundBufferLibraryMixin}
 *   through {@link #openStream} / {@link #completeBuffer}), another event's sounds, or silence. Works for every sound
 *   the game or the server plays, positional ones included.</li>
 *   <li>Preview playback ({@link #play}), with or without your edit.</li>
 * </ul>
 */
public final class SoundEditorAdapter {

    private static final String EDIT_PREFIX = "sounds/edit/", EDIT_SUFFIX = ".ogg";
    /** Files above this stream from disk; smaller ones are decoded once and kept in memory like vanilla sounds. */
    private static final long STREAM_BYTES = 1024 * 1024;

    private static volatile boolean enabled = true;
    private static volatile int builtVersion = -1;
    private static final Map<Identifier, WeighedSoundEvents> BUILT = new ConcurrentHashMap<>();
    private static final Map<Identifier, CompletableFuture<SoundBuffer>> BUFFERS = new ConcurrentHashMap<>();
    private static SoundCatalog catalog;
    private static SoundInstance preview;

    private SoundEditorAdapter() {}

    /** Sound Editor module on/off: off = every sound plays as normal (edits are kept). */
    public static void setEnabled(boolean on) {
        enabled = on;
    }

    // ---- sound engine hooks ----

    /** The edited version of {@code id}, or null to keep {@code original}. */
    public static WeighedSoundEvents edited(Identifier id, WeighedSoundEvents original) {
        if (!enabled) return null;
        Map<String, SoundEdit> all = SoundEdits.all();
        if (all.isEmpty()) return null;
        int v = SoundEdits.version();
        if (v != builtVersion) {
            BUILT.clear();
            builtVersion = v;
            preload(all);
        }
        SoundEdit edit = all.get(id.toString());
        if (edit == null) return null;
        WeighedSoundEvents built = BUILT.get(id);
        if (built == null) {
            built = build(id, edit, original);
            BUILT.put(id, built);
        }
        return built;
    }

    /**
     * Starts decoding every in-memory edit file in the background, like vanilla's preload, so an edited sound plays on
     * time the first time instead of waiting for its decode.
     */
    private static void preload(Map<String, SoundEdit> all) {
        for (SoundEdit edit : all.values()) {
            if (edit.kind() != SoundEdit.Kind.FILE || edit.file() == null || edit.file().indexOf('.') < 0) continue;
            Path file = SoundEdits.audioPath(edit.file());
            try {
                if (file == null || Files.size(file) > STREAM_BYTES) continue;
            } catch (IOException e) {
                continue;
            }
            String stem = edit.file().substring(0, edit.file().indexOf('.'));
            completeBuffer(Identifier.fromNamespaceAndPath(Telemetric.MOD_ID, EDIT_PREFIX + stem + EDIT_SUFFIX));
        }
    }

    private static WeighedSoundEvents build(Identifier id, SoundEdit edit, WeighedSoundEvents original) {
        if (edit.kind() == SoundEdit.Kind.MUTE) return SoundManager.INTENTIONALLY_EMPTY_SOUND_EVENT;
        WeighedSoundEvents events = new WeighedSoundEvents(id, null);
        if (original != null) ((WeighedSoundEventsAccessor) events).telemetric$setSubtitle(original.getSubtitle());
        if (edit.kind() == SoundEdit.Kind.SOUND) {
            events.addSound(new Swap(Identifier.parse(edit.sound()), edit.volume(), edit.pitch()));
            return events;
        }
        if (edit.kind() == SoundEdit.Kind.ADJUST) { // the original itself (unedited registry entry), scaled
            events.addSound(new Swap(id, edit.volume(), edit.pitch()));
            return events;
        }
        String stem = edit.file().substring(0, edit.file().indexOf('.'));
        Path file = SoundEdits.audioPath(edit.file());
        long size;
        try {
            size = Files.size(file);
        } catch (IOException e) {
            size = 0;
        }
        events.addSound(new Sound(Identifier.fromNamespaceAndPath(Telemetric.MOD_ID, "edit/" + stem),
                ConstantFloat.of(edit.volume()), ConstantFloat.of(edit.pitch()), 1, Sound.Type.FILE,
                size > STREAM_BYTES, false, attenuation(original)));
        return events;
    }

    /** The original's hearing distance, so a replaced positional sound carries as far as before. */
    private static int attenuation(WeighedSoundEvents original) {
        if (original == null) return 16;
        for (Weighted<Sound> w : ((WeighedSoundEventsAccessor) original).telemetric$getList()) {
            if (w instanceof Sound s) return s.getAttenuationDistance();
        }
        return 16;
    }

    /** Plays one of another event's (or, for an Adjust, its own) sounds, looked up without edits so swaps never chain or loop. */
    private record Swap(Identifier target, float volume, float pitch) implements Weighted<Sound> {
        @Override
        public int getWeight() {
            return 1;
        }

        @Override
        public Sound getSound(RandomSource random) {
            WeighedSoundEvents events = registry().get(target);
            if (events == null) return SoundManager.EMPTY_SOUND;
            Sound s = events.getSound(random);
            if (s == SoundManager.EMPTY_SOUND || s == SoundManager.INTENTIONALLY_EMPTY_SOUND) return s;
            if (volume == 1f && pitch == 1f) return s;
            return new Sound(s.getLocation(), r -> s.getVolume().sample(r) * volume, r -> s.getPitch().sample(r) * pitch,
                    s.getWeight(), s.getType(), s.shouldStream(), s.shouldPreload(), s.getAttenuationDistance());
        }

        @Override
        public void preloadIfRequired(SoundEngine engine) {}
    }

    public static boolean isEditPath(Identifier path) {
        return stem(path) != null;
    }

    private static final RandomSource PITCH_RANDOM = RandomSource.create(); // ConstantFloat ignores it

    /**
     * Pitch for a sound that resolved to one of your files ({@code telemetric:edit/<hash>}): only the edit's own Pitch,
     * without the pitch the game or server sent with it (servers often play sounds at 1.2–2×, which made replacements
     * sound higher than in the preview). NaN for every other sound (vanilla pitch).
     */
    public static float fixedPitch(SoundInstance instance) {
        if (!enabled) return Float.NaN;
        Sound sound = instance.getSound();
        if (sound == null) return Float.NaN;
        Identifier loc = sound.getLocation();
        if (!Telemetric.MOD_ID.equals(loc.getNamespace()) || !loc.getPath().startsWith("edit/")) return Float.NaN;
        return Math.clamp(sound.getPitch().sample(PITCH_RANDOM), SoundEdit.MIN_PITCH, SoundEdit.MAX_PITCH);
    }

    /**
     * Gain the engine's 0..1 clamp cut off from an edited sound: vanilla clamps {@code instance.getVolume()} to 1 before
     * the volume sliders, so an edit above 100 % on a sound that already plays at 1 was silently undone. Returns the
     * factor to multiply the clamped gain by ({@code min(raw, editVolume)}, so a server's own volume above 1 — which
     * only means "audible further away" — is never boosted on its own), or 1 for no boost.
     */
    public static float volumeBoost(SoundInstance instance, float rawVolume) {
        if (!enabled || rawVolume <= 1f) return 1f;
        SoundEdit edit = SoundEdits.all().get(instance.getIdentifier().toString());
        if (edit == null || edit.kind() == SoundEdit.Kind.MUTE || edit.volume() <= 1f) return 1f;
        if (instance instanceof Preview pv && pv.fixed != null) return 1f; // "play the original" preview
        return Math.min(rawVolume, edit.volume());
    }

    private static String stem(Identifier path) {
        if (!Telemetric.MOD_ID.equals(path.getNamespace())) return null;
        String p = path.getPath();
        if (!p.startsWith(EDIT_PREFIX) || !p.endsWith(EDIT_SUFFIX)) return null;
        return p.substring(EDIT_PREFIX.length(), p.length() - EDIT_SUFFIX.length());
    }

    private static Path editFile(Identifier path) throws IOException {
        String stem = stem(path);
        for (String ext : new String[]{"ogg", "wav", "mp3"}) {
            Path p = SoundEdits.audioPath(stem + "." + ext);
            if (p != null && Files.isRegularFile(p)) return p;
        }
        throw new IOException("Sound Editor file missing: " + path);
    }

    /** Opens an edit file for streaming. The sound engine calls this off-thread. */
    public static AudioStream openStream(Identifier path) throws IOException {
        Path file = editFile(path);
        return SoundFiles.decode(file);
    }

    /** Decodes an edit file once into a buffer (kept until the next sound reload, like vanilla's). */
    public static CompletableFuture<SoundBuffer> completeBuffer(Identifier path) {
        return BUFFERS.computeIfAbsent(path, p -> CompletableFuture.supplyAsync(() -> {
            try (AudioStream in = openStream(p)) {
                return new SoundBuffer(readAll(in), in.getFormat());
            } catch (IOException e) {
                Telemetric.LOGGER.warn("Sound Editor file not played: {}", e.toString());
                throw new UncheckedIOException(e);
            }
        }, Util.ioPool()));
    }

    private static ByteBuffer readAll(AudioStream in) throws IOException {
        ByteBuffer buf;
        if (in instanceof FiniteAudioStream f) {
            buf = f.readAll();
        } else {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[64 * 1024];
            while (true) {
                ByteBuffer chunk = in.read(b.length);
                int n = chunk.remaining();
                if (n == 0) break;
                chunk.get(b, 0, n);
                out.write(b, 0, n);
            }
            byte[] all = out.toByteArray();
            buf = BufferUtils.createByteBuffer(all.length);
            buf.put(all).flip();
        }
        skipLeadingSilence(buf, in.getFormat());
        return buf;
    }

    /** Near-silent level (16-bit sample) and the bit of lead-in kept before the first sound, in seconds. */
    private static final int SILENCE_LEVEL = 64;
    private static final float LEAD_IN_SECONDS = 0.005f;

    /**
     * Moves {@code buf}'s position past the near-silent start that converters and recordings often leave in a file,
     * which would otherwise make the replacement play late. Only for 16-bit little-endian PCM (what both decoders give).
     */
    private static void skipLeadingSilence(ByteBuffer buf, javax.sound.sampled.AudioFormat format) {
        if (format.getSampleSizeInBits() != 16 || format.isBigEndian()
                || format.getEncoding() != javax.sound.sampled.AudioFormat.Encoding.PCM_SIGNED) return;
        int frame = format.getChannels() * 2;
        if (frame <= 0) return;
        ByteBuffer le = buf.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int start = buf.position(), end = buf.limit() - (buf.limit() - start) % frame;
        int first = -1;
        for (int i = start; i < end && first < 0; i += 2) {
            if (Math.abs(le.getShort(i)) > SILENCE_LEVEL) first = i - (i - start) % frame;
        }
        if (first < 0) return; // all silent: leave it
        int lead = (int) (format.getSampleRate() * LEAD_IN_SECONDS) * frame;
        buf.position(Math.max(start, first - lead));
    }

    /** The sound engine reloads or shuts down: drop our buffers and lookups (the packs may have changed). */
    public static void clearBuffers() {
        for (CompletableFuture<SoundBuffer> f : BUFFERS.values()) {
            if (f.isDone() && !f.isCompletedExceptionally()) f.join().discardAlBuffer();
        }
        BUFFERS.clear();
        BUILT.clear();
        builtVersion = -1; // preload again on the next lookup
        catalog = null;
    }

    // ---- catalog ----

    /** An event's own sounds, in order (the same order as {@link SoundInfo#variants()}). */
    private static List<Sound> sounds(WeighedSoundEvents events) {
        List<Sound> out = new ArrayList<>();
        for (Weighted<Sound> w : ((WeighedSoundEventsAccessor) events).telemetric$getList()) {
            if (w instanceof Sound s) out.add(s);
        }
        return out;
    }

    private static Map<Identifier, WeighedSoundEvents> registry() {
        return ((SoundManagerAccessor) Minecraft.getInstance().getSoundManager()).telemetric$getRegistry();
    }

    /** Every loaded sound event (cached until the next resource reload). */
    public static SoundCatalog catalog() {
        if (catalog != null) return catalog;
        ResourceManager resources = Minecraft.getInstance().getResourceManager();
        List<SoundInfo> list = new ArrayList<>();
        for (Map.Entry<Identifier, WeighedSoundEvents> e : registry().entrySet()) {
            WeighedSoundEvents events = e.getValue();
            Component sub = events.getSubtitle();
            List<Variant> variants = new ArrayList<>();
            for (Sound s : sounds(events)) {
                if (s.getType() == Sound.Type.SOUND_EVENT) {
                    variants.add(new Variant(s.getLocation().toString(), "", false, true));
                } else {
                    variants.add(variant(resources, s.getPath()));
                }
            }
            list.add(new SoundInfo(e.getKey().toString(), sub == null ? "" : sub.getString(), List.copyOf(variants)));
        }
        catalog = new SoundCatalog(list);
        return catalog;
    }

    private static Variant variant(ResourceManager resources, Identifier path) {
        String file = "assets/" + path.getNamespace() + "/" + path.getPath();
        Optional<Resource> res;
        try {
            res = resources.getResource(path);
        } catch (RuntimeException e) {
            res = Optional.empty();
        }
        if (res.isEmpty()) return new Variant(file, "Missing", false, false);
        PackLocationInfo pack = res.get().source().location();
        boolean server = pack.source() == PackSource.SERVER;
        return new Variant(file, server ? "Server pack" : pack.title().getString(), server, false);
    }

    // ---- preview ----

    /**
     * Plays a sound event like the game would (with your edit) or as it originally sounds.
     *
     * @return false if no such sound is loaded
     */
    public static boolean play(String id, boolean original) {
        Identifier sound = Identifier.tryParse(id);
        if (sound == null || !registry().containsKey(sound)) return false;
        stop();
        preview = new Preview(sound, original ? registry().get(sound) : null, -1);
        Minecraft.getInstance().getSoundManager().play(preview);
        return true;
    }

    /** Plays one file of a sound event (its {@code index}-th variant), always the original. */
    public static boolean playVariant(String id, int index) {
        Identifier sound = Identifier.tryParse(id);
        WeighedSoundEvents events = sound == null ? null : registry().get(sound);
        if (events == null) return false;
        stop();
        preview = new Preview(sound, events, index);
        Minecraft.getInstance().getSoundManager().play(preview);
        return true;
    }

    public static void stop() {
        if (preview != null) Minecraft.getInstance().getSoundManager().stop(preview);
        preview = null;
    }

    public static boolean isPlaying() {
        return preview != null && Minecraft.getInstance().getSoundManager().isActive(preview);
    }

    /** Sound Finder: every sound the engine starts (from {@code SoundEngineMixin}); our own previews are skipped. */
    public static void onPlay(SoundInstance sound) {
        if (!dev.telemetric.sound.SoundRecorder.recording() || sound instanceof Preview) return;
        dev.telemetric.sound.SoundRecorder.record(sound.getIdentifier().toString());
    }

    /** A non-positional preview sound. With {@code fixed}, it resolves straight from that (unedited) event. */
    private static final class Preview extends AbstractSoundInstance {
        private final WeighedSoundEvents fixed;
        private final int variant;

        Preview(Identifier id, WeighedSoundEvents fixed, int variant) {
            super(id, SoundSource.MASTER, SoundInstance.createUnseededRandom());
            this.fixed = fixed;
            this.variant = variant;
            this.relative = true;
            this.attenuation = Attenuation.NONE;
        }

        @Override
        public WeighedSoundEvents resolve(SoundManager manager) {
            if (fixed == null) return super.resolve(manager);
            List<Sound> files = sounds(fixed);
            if (variant >= 0 && variant < files.size()) {
                Sound s = files.get(variant);
                if (s.getType() == Sound.Type.SOUND_EVENT) {
                    WeighedSoundEvents linked = registry().get(s.getLocation());
                    sound = linked == null ? SoundManager.EMPTY_SOUND : linked.getSound(random);
                } else {
                    sound = s;
                }
            } else {
                sound = fixed.getSound(random);
            }
            return fixed;
        }
    }
}
