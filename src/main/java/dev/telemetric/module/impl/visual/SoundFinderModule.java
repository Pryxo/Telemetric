package dev.telemetric.module.impl.visual;

import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.KeybindSetting;
import dev.telemetric.sound.SoundRecorder;
import dev.telemetric.ui.sound.SoundEditorScreen;

/**
 * Sound Finder: while on, records every sound the game plays. The Sound Editor's "Sound Finder" view lists them
 * (newest first) so you can play each one and replace the right one. See {@code docs/visual.md}.
 */
public final class SoundFinderModule extends Module {

    private final BooleanSetting clearOnStart = add(new BooleanSetting("Clear On Start",
            "Start with an empty list every time recording is turned on", true));
    private final KeybindSetting openKey = add(new KeybindSetting("Open Finder", "Key that opens the Sound Finder",
            KeybindSetting.NONE).onPress(SoundEditorScreen::openFinder));

    public SoundFinderModule() {
        super("Sound Finder", "Records every sound that plays so you can find the one to replace", Category.INVENTORY);
        add(new ActionSetting("Open Sound Finder", "The recorded sounds in the Sound Editor: play, replace, mute",
                SoundEditorScreen::openFinder));
    }

    @Override
    protected void onEnable() {
        if (clearOnStart.get()) SoundRecorder.clear();
        SoundRecorder.setRecording(true);
    }

    @Override
    protected void onDisable() {
        SoundRecorder.setRecording(false);
    }

    public int openKey() {
        return openKey.get();
    }
}
