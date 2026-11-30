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

    private static WeighedSoundEvents build(Identifier id, SoundEdit edit, WeighedSoundEvents original) {
        if (edit.kind() == SoundEdit.Kind.MUTE) return SoundManager.INTENTIONALLY_EMPTY_SOUND_EVENT;
        WeighedSoundEvents events = new WeighedSoundEvents(id, null);
        if (original != null) ((WeighedSoundEventsAccessor) events).telemetric$setSubtitle(original.getSubtitle());
        if (edit.kind() == SoundEdit.Kind.SOUND) {
            events.addSound(new Swap(Identifier.parse(edit.sound()), edit.volume(), edit.pitch()));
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

    /** Plays one of another event's sounds (looked up without edits, so swaps never chain or loop). */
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

    private static String stem(Identifier path) {
        if (!Telemetric.MOD_ID.equals(path.getNamespace())) return null;
        String p = path.getPath();
        if (!p.startsWith(EDIT_PREFIX) || !p.endsWith(EDIT_SUFFIX)) return null;
        return p.substring(EDIT_PREFIX.length(), p.length() - EDIT_SUFFIX.length());
    }

    private static Path editFile(Identifier path) throws IOException {
        String stem = stem(path);
        for (String ext : new String[]{"ogg", "wav"}) {
            Path p = SoundEdits.audioPath(stem + "." + ext);
            if (p != null && Files.isRegularFile(p)) return p;
        }
        throw new IOException("Sound Editor file missing: " + path);
    }

    /** Opens an edit file for streaming. The sound engine calls this off-thread. */
    public static AudioStream openStream(Identifier path) throws IOException {
        Path file = editFile(path);
        return file.getFileName().toString().endsWith(".wav") ? SoundFiles.wav(file)
                : new JOrbisAudioStream(Files.newInputStream(file));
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
        if (in instanceof FiniteAudioStream f) return f.readAll();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            ByteBuffer chunk = in.read(64 * 1024);
            if (!chunk.hasRemaining()) break;
            byte[] b = new byte[chunk.remaining()];
            chunk.get(b);
            out.write(b);
        }
        byte[] all = out.toByteArray();
        ByteBuffer buf = BufferUtils.createByteBuffer(all.length);
        buf.put(all).flip();
        return buf;
    }

    /** The sound engine reloads or shuts down: drop our buffers and lookups (the packs may have changed). */
    public static void clearBuffers() {
        for (CompletableFuture<SoundBuffer> f : BUFFERS.values()) {
            if (f.isDone() && !f.isCompletedExceptionally()) f.join().discardAlBuffer();
        }
        BUFFERS.clear();
        BUILT.clear();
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
