package dev.telemetric.module.impl.hud;

import dev.telemetric.hud.ShinyColors;
import dev.telemetric.hud.TextRun;
import dev.telemetric.setting.Setting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorRamp;
import dev.telemetric.setting.impl.ColorSetting;
import dev.telemetric.setting.impl.Gradient;
import dev.telemetric.setting.impl.GroupToggleSetting;

import java.util.ArrayList;
import java.util.List;

/**
 * The "Damage Colors" dropdown of one module: the toggle itself, a "Use Default" switch and one colour (solid or
 * gradient) per damage tier. With Use Default on, the hits keep the fixed {@link DamageTiers} scale (shiny at 1k);
 * with it off, each tier uses its own colour setting. Tier 0 (below 50) is never coloured here. Used by the DPS Meter,
 * the DPS Log and the Boss Stage Tracker (each has its own set).
 */
public final class DamageColors {

    private final GroupToggleSetting toggle;
    private final BooleanSetting useDefault;
    /** Index tier - 1. */
    private final ColorSetting[] colors = new ColorSetting[DamageTiers.TOP];
    private final List<Setting<?>> children = new ArrayList<>();

    public DamageColors(GroupToggleSetting toggle) {
        this.toggle = toggle;
        useDefault = toggle.child(new BooleanSetting("Use Default Colors",
                "Keep the built-in damage scale (shiny at 1k). Turn off to pick your own colour or gradient per tier",
                true).withLabel("Use Default"));
        children.add(useDefault);
        for (int t = 1; t <= DamageTiers.TOP; t++) {
            String range = label(t);
            int def = t == DamageTiers.TOP ? ShinyColors.START | 0xFF000000 : DamageTiers.color(t);
            ColorSetting c = toggle.child(new ColorSetting("Damage Color " + range, "Colour of hits " + range, def, false)
                    .noAutoRamp().withLabel(range));
            c.visibleWhen(() -> !useDefault.get());
            if (t == DamageTiers.TOP) c.setGradient(shinyGradient());
            colors[t - 1] = c;
            children.add(c);
        }
    }

    /** The settings to register right after the toggle, in order. */
    public List<Setting<?>> children() {
        return children;
    }

    public boolean enabled() {
        return toggle.get();
    }

    /** Number of coloured tiers (50+ … 1k+); tier 0 (below 50) has none. */
    public static final int TIERS = DamageTiers.TOP;

    /** The fixed default colour of a tier (1..{@link #TIERS}) as a ramp: solid, or the moving shiny cycle at 1k+. */
    public static ColorRamp defaultRamp(int tier) {
        return tier >= DamageTiers.TOP ? ShinyColors.RAMP : ColorRamp.solid(DamageTiers.color(tier));
    }

    /** "50+", "100+" … "1k+". */
    public static String label(int tier) {
        int min = DamageTiers.min(tier);
        return (min >= 1000 ? (min / 1000) + "k" : Integer.toString(min)) + "+";
    }

    /** A flowing gradient through the shiny cycle, the starting point of the custom 1k+ colour. */
    private static Gradient shinyGradient() {
        int[] rgb = ShinyColors.gradient(5);
        int[] argb = new int[rgb.length];
        for (int i = 0; i < rgb.length; i++) argb[i] = 0xFF000000 | rgb[i];
        return Gradient.of(argb).withFlow(2);
    }

    /** The raw damage tier of an amount (0 below 50, {@code DamageTiers.TOP} at 1k+). */
    public static int tierOf(double amount) {
        return DamageTiers.tier(amount);
    }

    /** The tier the colours apply to: the hit's tier while the toggle is on, else 0. */
    public int tier(int tier) {
        return enabled() ? tier : 0;
    }

    /** One solid ARGB for the tier (stripe, glow), or 0 for "no damage colour". */
    int color(int tier) {
        if (tier <= 0) return 0;
        if (useDefault.get()) return DamageTiers.color(tier);
        return colors[Math.min(tier, DamageTiers.TOP) - 1].get();
    }

    /** The tier's colour as a ramp (gradients kept, default 1k+ = moving shiny), or null for "no damage colour". */
    public ColorRamp ramp(int tier) {
        if (tier <= 0) return null;
        if (useDefault.get()) return tier >= DamageTiers.TOP ? ShinyColors.RAMP : ColorRamp.solid(DamageTiers.color(tier));
        return colors[Math.min(tier, DamageTiers.TOP) - 1];
    }

    /** The hit's styled text: the default scale, or the tier's own colour spread across the characters. */
    List<TextRun> runs(String text, int tier, int fallbackColor) {
        if (tier <= 0 || useDefault.get()) return DamageTiers.runs(text, tier, fallbackColor);
        ColorSetting c = colors[Math.min(tier, DamageTiers.TOP) - 1];
        if (c.isUniform()) return List.of(new TextRun(text, c.get(), null));
        int n = text.codePointCount(0, text.length());
        List<TextRun> out = new ArrayList<>(n);
        int i = 0;
        for (int at = 0; at < text.length(); ) {
            int len = Character.charCount(text.codePointAt(at));
            out.add(new TextRun(text.substring(at, at + len), c.at(n <= 1 ? 0 : i / (float) (n - 1)), null));
            at += len;
            i++;
        }
        return out;
    }
}
