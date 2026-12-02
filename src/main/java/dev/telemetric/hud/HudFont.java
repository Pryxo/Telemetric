package dev.telemetric.hud;

import dev.telemetric.setting.impl.EnumSetting;
import dev.telemetric.ui.render.font.FontChoice;

/** A HUD element's Text Style → Font. Saved by enum name, never rename. */
public enum HudFont implements EnumSetting.Nameable {
    /** Misc → HUD → Font. */
    DEFAULT("HUD Default", null),
    INTER("Inter", FontChoice.INTER),
    CONSOLE_SANS("Console Sans", FontChoice.CONSOLE_SANS),
    MINECRAFT("Minecraft", FontChoice.MINECRAFT);

    private final String displayName;
    private final FontChoice font;

    HudFont(String displayName, FontChoice font) {
        this.displayName = displayName;
        this.font = font;
    }

    /** The font this picks, or null for {@link #DEFAULT}. */
    public FontChoice font() {
        return font;
    }

    @Override
    public String displayName() {
        return displayName;
    }
}
