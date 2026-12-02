package dev.telemetric.ui.render.font;

import dev.telemetric.setting.impl.EnumSetting;

/**
 * A font for Misc → Interface → Font, Misc → HUD → Font and HUD Text Style → Font. Saved by enum name, never rename.
 * Add a font: put its Regular + Bold files in {@code assets/telemetric/uifont/} (+ license) and add a constant here;
 * {@link UiFont} loads every non-vanilla choice.
 */
public enum FontChoice implements EnumSetting.Nameable {
    INTER("Inter", "inter-regular.ttf", "inter-bold.ttf"),
    CONSOLE_SANS("Console Sans", "console-sans-regular.otf", "console-sans-bold.otf"),
    /** Vanilla's font (drawn by Minecraft, not {@link UiFont}). */
    MINECRAFT("Minecraft", null, null);

    private final String displayName;
    final String regularFile, boldFile;

    FontChoice(String displayName, String regularFile, String boldFile) {
        this.displayName = displayName;
        this.regularFile = regularFile;
        this.boldFile = boldFile;
    }

    /** True for Minecraft's own font. */
    public boolean vanilla() {
        return regularFile == null;
    }

    @Override
    public String displayName() {
        return displayName;
    }
}
