package dev.telemetric.module.common;

import dev.telemetric.game.SoundAdapter;
import dev.telemetric.setting.Setting;
import dev.telemetric.setting.SettingBundle;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.GroupToggleSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.setting.impl.TextSetting;
import dev.telemetric.ui.notification.Toasts;

import java.util.List;

/**
 * Reusable "play a sound" settings: a group toggle with sound id, volume, pitch and a Test button, optionally an
 * "Add Custom Sound" button that imports an own OGG/WAV/MP3 file (id becomes {@code file:<name>}, see {@link SoundAdapter}).
 * Config keys are {@code <name>}, {@code <name> Id}, {@code <name> Volume} and {@code <name> Pitch}.
 */
public final class SoundCue implements SettingBundle {

    private final GroupToggleSetting toggle;
    private final TextSetting id;
    private final NumberSetting volume;
    private final NumberSetting pitch;
    private final ActionSetting test;
    private final ActionSetting file; // null unless custom files are allowed

    public SoundCue(String name, String when, String defaultSound) {
        this(name, when, defaultSound, false);
    }

    /** @param customFiles true = add an "Add Custom Sound" button (pick an own OGG/WAV/MP3 file) */
    public SoundCue(String name, String when, String defaultSound, boolean customFiles) {
        toggle = new GroupToggleSetting(name, "Play a sound " + when.toLowerCase(java.util.Locale.ROOT)
                + " (right-click: pick the sound)", true);
        id = toggle.child(new TextSetting(name + " Id",
                "Sound id, e.g. entity.player.levelup or a resource pack's namespace:path", defaultSound, 96)
                .withLabel("Sound"));
        volume = toggle.child(new NumberSetting(name + " Volume", "Loudness", 1.0, 0.05, 1.0, 0.05)
                .withLabel("Volume"));
        pitch = toggle.child(new NumberSetting(name + " Pitch", "Higher = brighter", 1.0, 0.5, 2.0, 0.05)
                .withLabel("Pitch"));
        test = toggle.child(new ActionSetting(name + " Test", "Play the sound now", this::test)
                .withLabel("Test Sound"));
        file = !customFiles ? null : toggle.child(new ActionSetting(name + " File",
                "Pick your own OGG, WAV or MP3 file (max 15 MB, cut after 10 s; Pitch is ignored). It is copied to "
                        + "config/telemetric/custom/sounds. Type a sound id into Sound to go back", this::pickFile)
                .withLabel("Add Custom Sound"));
    }

    @Override
    public List<Setting<?>> settings() {
        return file == null ? List.of(toggle, id, volume, pitch, test) : List.of(toggle, id, volume, pitch, test, file);
    }

    public boolean isEnabled() {
        return toggle.get();
    }

    public void play() {
        if (toggle.get()) SoundAdapter.play(id.get(), volume.getFloat(), pitch.getFloat());
    }

    private void pickFile() {
        SoundAdapter.pickFile("Custom sound", picked -> {
            id.set(picked);
            Toasts.success("Sound set: " + picked.substring(SoundAdapter.FILE_PREFIX.length()));
            test();
        }, Toasts::error);
    }

    private void test() {
        if (!SoundAdapter.play(id.get(), volume.getFloat(), pitch.getFloat())) {
            Toasts.error("Unknown sound: " + id.get());
        }
    }
}
