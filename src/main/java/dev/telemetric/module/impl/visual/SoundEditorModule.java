package dev.telemetric.module.impl.visual;

import dev.telemetric.game.SoundEditorAdapter;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.KeybindSetting;
import dev.telemetric.ui.sound.SoundEditorScreen;

/**
 * Sound Editor: an explorer for every sound event the game and the server's resource pack have. Play them, replace
 * them with your own file or another sound, or mute them.
 * Turning the module off plays everything as normal again (your edits are kept). See {@code docs/visual.md}.
 */
public final class SoundEditorModule extends Module {

    private final KeybindSetting openKey = add(new KeybindSetting("Open Editor", "Key that opens the Sound Editor",
            KeybindSetting.NONE).onPress(SoundEditorScreen::open));

    public SoundEditorModule() {
        super("Sound Editor", "Browse, play and replace every game and server sound", Category.INVENTORY);
        add(new ActionSetting("Open Sound Editor", "Explorer for every sound: play, replace, mute",
                SoundEditorScreen::open));
        addMember(new SoundFinderModule(), true, false);
        syncOn(() -> SoundEditorAdapter.setEnabled(isEnabled()));
    }

    @Override
    protected boolean isEnabledByDefault() {
        return true;
    }

    public int openKey() {
        return openKey.get();
    }
}
