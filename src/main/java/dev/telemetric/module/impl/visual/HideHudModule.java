package dev.telemetric.module.impl.visual;

import dev.telemetric.game.HudHideAdapter;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.BooleanSetting;

/**
 * Hides HUD elements in chosen situations. Each toggle hides every Telemetric HUD element (vanilla HUD stays) while
 * Telos covers the screen with that full-screen title image: the black fade (e.g. right after a boss kill), the white
 * flash, or the TV static frames. Game access goes through {@link HudHideAdapter}.
 */
public final class HideHudModule extends Module {

    private final BooleanSetting blackScreen = add(new BooleanSetting("During Black Screen",
            "Hide Telemetric's HUD elements while the server's black fade covers the screen", true));
    private final BooleanSetting whiteScreen = add(new BooleanSetting("During White Screen",
            "Hide Telemetric's HUD elements while the server's white flash covers the screen", true));
    private final BooleanSetting staticScreen = add(new BooleanSetting("During Static",
            "Hide Telemetric's HUD elements while the server's TV static covers the screen", true));

    public HideHudModule() {
        super("Hide HUD", "Hides Telemetric's HUD elements in chosen situations, like the black screen after a boss kill",
                Category.INVENTORY);
        syncOn(() -> HudHideAdapter.setHideDuring(
                        isEnabled() && blackScreen.get(),
                        isEnabled() && whiteScreen.get(),
                        isEnabled() && staticScreen.get()),
                blackScreen, whiteScreen, staticScreen);
    }
}
