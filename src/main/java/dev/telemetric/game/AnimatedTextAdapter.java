package dev.telemetric.game;

import dev.telemetric.hud.ColorCycle;
import dev.telemetric.hud.ShinyColors;
import dev.telemetric.hud.StatusRankColors;
import dev.telemetric.ui.animation.Durations;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.network.chat.TextColor;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Animated text colours and the wave bob, hooked in through {@code mixin/FontAnimatedColorMixin}.
 * <p>
 * Animated characters use a marker {@link TextColor}: a plain RGB colour whose value is the still gradient, so it
 * serializes and compares like any colour. This class finds markers by identity. The font asks {@link #color} for
 * each glyph and {@link #waveY} for its height. Markers get the moving colour, everything else passes through after
 * one identity-map lookup.
 * <p>
 * Two kinds of markers: the shiny chat cycle ({@link #shiny}, toggled by {@link #setAnimated}) and one set per
 * {@link StatusRankColors.Tier} ({@link #status}, always moving unless animations are off). Status markers only store
 * their tier; the colour comes from the current {@link StatusRankColors.Theme} at draw time.
 * <p>
 * If another mod replaces text rendering, the hook doesn't run and the markers show their still colours. Anything
 * that re-creates the colour (a JSON round trip, say) loses its marker the same way.
 */
public final class AnimatedTextAdapter {

    /** What a marker stands for: the {@code index}-th character of {@code cycle}. */
    private record Marker(ColorCycle cycle, StatusRankColors.Tier tier, int index, boolean wave, boolean chat, int icon) {}

    /** Markers per status tier. Longer than any status line, so the gradient has no seam inside one. */
    private static final int STATUS_CHARS = 64;

    /** Wave height (text pixels, up and down) and phase step per character (radians). */
    private static final float WAVE_PX = 1.0f;
    private static final double WAVE_STEP = 0.6;

    /** Marker to meaning. Filled once in the static block and read-only after, so any thread can read it. */
    private static final Map<TextColor, Marker> MARKERS = new IdentityHashMap<>();

    private static final TextColor[] SHINY = markers(ShinyColors.CYCLE, false, true);
    /** Shiny Only mode icons, one marker per row of the shiny icon sheet. */
    private static final int SHINY_ICON_ROWS = 19, SHINY_ICON_FRAMES = 9, SHINY_ICON_FIRST = 0xE100;
    private static final TextColor[] SHINY_ICON = new TextColor[SHINY_ICON_ROWS];

    static {
        for (int i = 0; i < SHINY_ICON_ROWS; i++) {
            // a value of its own: Style.withColor keeps the old style when the colours are equal (by value), and the
            // pack icons are already white, so a plain white marker would never get set
            SHINY_ICON[i] = TextColor.fromRgb(0xFEFEF0 + i);
            MARKERS.put(SHINY_ICON[i], new Marker(null, null, i, false, false, i));
        }
    }

    /** Font of the animated shiny ironman icons ({@code assets/telemetric/font/shiny_mode.json}). */
    public static final FontDescription SHINY_FONT =
            new FontDescription.Resource(Identifier.fromNamespaceAndPath("telemetric", "shiny_mode"));
    private static final TextColor[][] STATUS = new TextColor[StatusRankColors.Tier.values().length][];

    /** White markers that only wave, for icons inside a wave title. */
    private static final TextColor[] WAVE_ONLY = new TextColor[ShinyColors.CYCLE.cycleChars()];

    static {
        for (int i = 0; i < WAVE_ONLY.length; i++) {
            WAVE_ONLY[i] = TextColor.fromRgb(0xFFFFFF);
            MARKERS.put(WAVE_ONLY[i], new Marker(null, null, i, true, false, -1));
        }
        for (StatusRankColors.Tier t : StatusRankColors.Tier.values()) {
            TextColor[] set = new TextColor[STATUS_CHARS];
            for (int i = 0; i < set.length; i++) {
                set[i] = TextColor.fromRgb(StatusRankColors.cycle(t).still(i));
                MARKERS.put(set[i], new Marker(null, t, i, t.wave, false, -1));
            }
            STATUS[t.ordinal()] = set;
        }
    }

    private static TextColor[] markers(ColorCycle cycle, boolean wave, boolean chat) {
        TextColor[] out = new TextColor[cycle.cycleChars()];
        for (int i = 0; i < out.length; i++) {
            out[i] = TextColor.fromRgb(cycle.still(i)); // fromRgb always returns a new instance
            MARKERS.put(out[i], new Marker(cycle, null, i, wave, chat, -1));
        }
        return out;
    }

    private static volatile boolean animate = true;

    private static volatile boolean wave = true;

    private AnimatedTextAdapter() {}

    /** Turns the wave bob of the #1 status title on or off (Status Title → Top 1 Wave). */
    public static void setWave(boolean on) {
        wave = on;
    }

    /** Turns the shiny chat animation on or off. When off, those markers keep their still gradient. */
    public static void setAnimated(boolean on) {
        animate = on;
    }

    /** Marker colour of the {@code index}-th shiny character of a chat text. */
    public static TextColor shiny(int index) {
        return SHINY[Math.floorMod(index, SHINY.length)];
    }

    /**
     * Marker for a Shiny Only mode icon: the ironman icon {@code cp} gets swapped for its animated shiny version
     * ({@code FontAnimatedColorMixin}). Null for icons without a shiny version (normal, seasonal).
     */
    public static TextColor shinyIcon(int cp) {
        int row = TelosCharacter.shinyIconRow(cp);
        return row < 0 ? null : SHINY_ICON[row];
    }

    /** Hook: the glyph of {@link #SHINY_FONT} to draw for a glyph in {@code style} right now, or -1 to draw it as is. */
    public static int shinyIconChar(Style style) {
        TextColor color = style == null ? null : style.getColor();
        Marker m = color == null ? null : MARKERS.get(color);
        if (m == null || m.icon < 0) return -1;
        return SHINY_ICON_FIRST + m.icon * 16 + shinyIconFrame();
    }

    /** Current frame (0..8) of the shiny icon animation; 0 with animations off. */
    public static int shinyIconFrame() {
        int period = Durations.loop(Durations.SHINY_ICON_LOOP);
        if (period <= 0) return 0;
        return (int) (System.currentTimeMillis() % period * SHINY_ICON_FRAMES / period);
    }

    /** Marker colour of the {@code index}-th character of a status title in {@code tier}. */
    public static TextColor status(StatusRankColors.Tier tier, int index) {
        TextColor[] set = STATUS[tier.ordinal()];
        return set[Math.floorMod(index, set.length)];
    }

    /** White marker for the {@code index}-th character that only bobs (wave), e.g. an icon inside a #1 title. */
    public static TextColor waveOnly(int index) {
        return WAVE_ONLY[Math.floorMod(index, WAVE_ONLY.length)];
    }

    /** Hook: the colour (0xRRGGBB) to draw for {@code color}. {@code value} is what Minecraft would use. */
    public static int color(TextColor color, int value) {
        if (color == null) return value;
        Marker m = MARKERS.get(color);
        if (m == null) return value;
        if (m.tier != null) return StatusRankColors.cycle(m.tier).rgbNow(m.index);
        if (m.cycle == null || (m.chat && !animate)) return value;
        return m.cycle.rgbNow(m.index);
    }

    /** Hook: height offset (text pixels, + is down) for a glyph in {@code style}. 0 unless it's a wave marker. */
    public static float waveY(Style style) {
        TextColor color = style == null ? null : style.getColor();
        if (color == null) return 0;
        Marker m = MARKERS.get(color);
        if (m == null || !m.wave || !wave) return 0;
        int period = Durations.loop(Durations.STATUS_WAVE_LOOP);
        if (period <= 0) return 0;
        double t = (System.currentTimeMillis() % period) / (double) period * Math.PI * 2;
        return (float) (Math.sin(t - m.index * WAVE_STEP) * WAVE_PX);
    }
}
