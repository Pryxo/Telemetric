package dev.telemetric.sound;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * One Sound Editor change to one sound event ({@code id}, e.g. {@code minecraft:entity.player.levelup}).
 *
 * @param kind   what plays instead
 * @param file   {@link Kind#FILE}: stored audio file name in {@link SoundEdits#FILES} ({@code <hash>.ogg|wav|mp3})
 * @param label  {@link Kind#FILE}: the name of the file the player picked (display only)
 * @param sound  {@link Kind#SOUND}: the other sound event id that plays instead
 * @param volume 0..1, multiplies the replacement's own volume
 * @param pitch  0.5..2, multiplies the replacement's own pitch
 */
public record SoundEdit(String id, Kind kind, String file, String label, String sound, float volume, float pitch) {

    public enum Kind {
        /** Your own OGG / WAV / MP3 file. */
        FILE,
        /** Another sound of the game (or the server pack). */
        SOUND,
        /** Silence. */
        MUTE;

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static Kind byKey(String key) {
            for (Kind k : values()) if (k.key().equals(key)) return k;
            return null;
        }
    }

    public static final float MIN_PITCH = 0.5f, MAX_PITCH = 2f;
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    public SoundEdit {
        volume = Math.clamp(volume, 0f, 1f);
        pitch = Math.clamp(pitch, MIN_PITCH, MAX_PITCH);
    }

    public static SoundEdit file(String id, String file, String label) {
        return new SoundEdit(id, Kind.FILE, file, label, null, 1f, 1f);
    }

    public static SoundEdit sound(String id, String sound) {
        return new SoundEdit(id, Kind.SOUND, null, null, sound, 1f, 1f);
    }

    public static SoundEdit mute(String id) {
        return new SoundEdit(id, Kind.MUTE, null, null, null, 1f, 1f);
    }

    public SoundEdit withVolume(float v) {
        return new SoundEdit(id, kind, file, label, sound, v, pitch);
    }

    public SoundEdit withPitch(float p) {
        return new SoundEdit(id, kind, file, label, sound, volume, p);
    }

    public SoundEdit withFile(String newFile) {
        return new SoundEdit(id, kind, newFile, label, sound, volume, pitch);
    }

    /** Short description for the UI ("my_levelup.ogg", "→ block.note_block.pling", "Muted"). */
    public String describe() {
        return switch (kind) {
            case FILE -> label == null || label.isBlank() ? "Custom file" : label;
            case SOUND -> "→ " + shortId(sound);
            case MUTE -> "Muted";
        };
    }

    /** True if every field a sound event needs is there and well-formed. */
    public boolean isValid() {
        if (!isSoundId(id) || kind == null) return false;
        return switch (kind) {
            case FILE -> SoundEdits.isStoredName(file);
            case SOUND -> isSoundId(sound) && !sound.equals(id);
            case MUTE -> true;
        };
    }

    public static boolean isSoundId(String s) {
        return s != null && s.length() <= 256 && ID.matcher(s).matches();
    }

    /** {@code minecraft:x.y} → {@code x.y}; other namespaces keep theirs. */
    public static String shortId(String id) {
        return id != null && id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
    }
}
