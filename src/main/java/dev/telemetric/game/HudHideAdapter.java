package dev.telemetric.game;

import dev.telemetric.mixin.GuiAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * Keeps Telemetric's HUD hidden while Telos covers the screen with a title glyph. The server sends a title of only one
 * glyph, which the pack draws as a full-screen image from {@code telos:glyph/title/}:
 * <ul>
 *   <li>U+15F96 = {@code black.png} (black fade, about 2 s after an Unrest kill)</li>
 *   <li>U+15318 = {@code white.png} (white flash)</li>
 *   <li>U+16288–U+16293 = {@code static1.png}–{@code static12.png} (TV static frames)</li>
 * </ul>
 * Vanilla HUD layers are left alone; {@code HudOverlay} asks {@link #hidden()}.
 */
public final class HudHideAdapter {

    private static final int BLACK = 0x15F96;
    private static final int WHITE = 0x15318;
    private static final int STATIC_FIRST = 0x16288;
    private static final int STATIC_LAST = 0x16293;

    private static volatile boolean duringBlack;
    private static volatile boolean duringWhite;
    private static volatile boolean duringStatic;

    private HudHideAdapter() {}

    /** Which title screens hide Telemetric's HUD (set by the Hide HUD module). */
    public static void setHideDuring(boolean black, boolean white, boolean staticNoise) {
        duringBlack = black;
        duringWhite = white;
        duringStatic = staticNoise;
    }

    /** True while Telemetric's HUD should not be drawn right now. */
    public static boolean hidden() {
        if (!duringBlack && !duringWhite && !duringStatic) return false;
        int glyph = titleGlyph();
        if (glyph < 0) return false;
        return (duringBlack && glyph == BLACK)
                || (duringWhite && glyph == WHITE)
                || (duringStatic && glyph >= STATIC_FIRST && glyph <= STATIC_LAST);
    }

    /** True while any of the full-screen Telos titles (black, white, static) covers the screen. */
    public static boolean fullscreenTitle() {
        int glyph = titleGlyph();
        return glyph == BLACK || glyph == WHITE || (glyph >= STATIC_FIRST && glyph <= STATIC_LAST);
    }

    /** The codepoint of a single-glyph title on screen, or -1. */
    private static int titleGlyph() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui == null) return -1;
        GuiAccessor gui = (GuiAccessor) mc.gui;
        Component title = gui.telemetric$getTitle();
        if (title == null || gui.telemetric$getTitleTime() <= 0) return -1;
        String s = title.getString().strip();
        if (s.isEmpty() || s.codePointCount(0, s.length()) != 1) return -1;
        return s.codePointAt(0);
    }
}
