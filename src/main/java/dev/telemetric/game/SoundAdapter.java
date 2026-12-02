package dev.telemetric.game;

import dev.telemetric.Telemetric;
import dev.telemetric.config.ModPaths;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Plays UI sounds by id: vanilla {@code "entity.player.levelup"}, a resource pack's {@code "ns:path"}, or
 * {@code "file:<name>"} = an own OGG/WAV/MP3 file imported into {@link ModPaths#SOUNDS} with {@link #pickFile}.
 */
public final class SoundAdapter {

    /** Id prefix for imported sound files. */
    public static final String FILE_PREFIX = "file:";
    private static final long MAX_FILE_BYTES = 15L << 20;
    /** Imported files are cut off (with a short fade) after this long. */
    private static final float MAX_FILE_SECONDS = 10f;

    private SoundAdapter() {}

    /**
     * Plays a sound on the UI channel (not positional). File sounds ignore {@code pitch}.
     *
     * @return false if the id is malformed or no loaded sound / imported file has it (then nothing plays)
     */
    public static boolean play(String id, float volume, float pitch) {
        if (id == null) return false;
        String trimmed = id.trim();
        if (trimmed.regionMatches(true, 0, FILE_PREFIX, 0, FILE_PREFIX.length())) {
            Path file = fileOf(trimmed.substring(FILE_PREFIX.length()));
            if (file == null || !Files.isRegularFile(file) || !SoundFiles.isSupported(file)) return false;
            SoundFiles.play(file, volume, MAX_FILE_SECONDS);
            return true;
        }
        Identifier sound = Identifier.tryParse(trimmed);
        if (sound == null) return false;
        SoundManager manager = Minecraft.getInstance().getSoundManager();
        if (manager.getSoundEvent(sound) == null) return false;
        manager.play(SimpleSoundInstance.forUI(SoundEvent.createVariableRangeEvent(sound), pitch, volume));
        return true;
    }

    /**
     * Opens a file picker for an OGG/WAV/MP3 file, copies it into {@link ModPaths#SOUNDS} and hands its
     * {@code "file:<name>"} id to {@code chosen}, or an error message to {@code failed}. Both run on the client thread;
     * nothing is called on cancel.
     */
    public static void pickFile(String title, Consumer<String> chosen, Consumer<String> failed) {
        FileDialogs.open(title, new String[]{"*.ogg", "*.wav", "*.mp3"}, "Audio (OGG, WAV, MP3)", source -> {
            String result, error = null;
            try {
                result = importFile(source);
            } catch (IOException | RuntimeException e) {
                Telemetric.LOGGER.warn("Sound file not imported from {}: {}", source, e.toString());
                result = null;
                error = "Could not use that file";
            }
            if (result == null && error == null) error = "Use an OGG, WAV or MP3 file of at most 15 MB";
            String id = result, message = error;
            Minecraft.getInstance().execute(() -> {
                if (id != null) chosen.accept(id);
                else failed.accept(message);
            });
        });
    }

    /** @return the {@code file:} id, or null if the file type / size is not allowed */
    private static String importFile(Path source) throws IOException {
        if (!SoundFiles.isSupported(source) || Files.size(source) > MAX_FILE_BYTES) return null;
        String name = source.getFileName().toString().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
        Path target = ModPaths.SOUNDS.resolve(name);
        Files.createDirectories(ModPaths.SOUNDS);
        if (!source.toAbsolutePath().normalize().equals(target.toAbsolutePath().normalize())) {
            Files.write(target, Files.readAllBytes(source));
        }
        return FILE_PREFIX + name;
    }

    /** @return the imported file for {@code name}, or null if the name would leave the sounds folder */
    private static Path fileOf(String name) {
        if (name.isBlank()) return null;
        Path file = ModPaths.SOUNDS.resolve(name).normalize();
        return file.startsWith(ModPaths.SOUNDS.normalize()) ? file : null;
    }
}
