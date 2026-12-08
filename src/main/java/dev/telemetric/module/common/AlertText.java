package dev.telemetric.module.common;

import dev.telemetric.setting.impl.ColorRamp;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.animation.Easing;
import dev.telemetric.ui.render.ColorUtil;
import dev.telemetric.ui.render.Render2D;

/**
 * A title-style alert for HUD elements (Phase Announcer, Ambush/Deathmark): a big title with an optional subtitle
 * under it, centred in the element. It pops in ({@code Durations.STANDARD}, slight overshoot), holds, and fades out
 * ({@code Durations.SCREEN}). Time-based; a new {@link #show} restarts it.
 */
public final class AlertText {

    private static final int SUB_GAP = 4;

    private String title = "", subtitle = "";
    private ColorRamp color;
    private long shownAt = -1, holdMs;

    /** Starts showing this alert for {@code holdMs} (plus the fade-out). */
    public void show(String title, String subtitle, ColorRamp color, long holdMs) {
        this.title = title == null ? "" : title;
        this.subtitle = subtitle == null ? "" : subtitle;
        this.color = color;
        this.holdMs = holdMs;
        this.shownAt = System.currentTimeMillis();
    }

    public void clear() {
        shownAt = -1;
    }

    /** True while the alert is on screen (including its fade-out). */
    public boolean active() {
        return shownAt >= 0 && System.currentTimeMillis() - shownAt < holdMs + Durations.scaled(Durations.SCREEN);
    }

    /**
     * Width for the element: the sample's, or the showing alert's when that is wider (so the element doesn't jump
     * around in the HUD editor).
     */
    public int width(Render2D r, float titleScale, boolean withSubtitle, String sampleTitle, String sampleSub) {
        int w = width(r, titleScale, sampleTitle, withSubtitle ? sampleSub : "");
        return active() ? Math.max(w, width(r, titleScale, title, withSubtitle ? subtitle : "")) : w;
    }

    private static int width(Render2D r, float titleScale, String title, String subtitle) {
        int t = (int) Math.ceil(r.textWidth(title) * titleScale);
        return Math.max(1, Math.max(t, subtitle.isEmpty() ? 0 : r.textWidth(subtitle)));
    }

    public int height(Render2D r, float titleScale, boolean withSubtitle) {
        int t = Math.round(r.fontHeight() * titleScale);
        return withSubtitle ? t + SUB_GAP + r.fontHeight() : t;
    }

    /**
     * Draws the current alert (or the given sample when {@code preview} and nothing is showing) centred in a box of
     * width {@code w}. {@code flash} blinks the title ({@link #flashing}).
     */
    public void draw(Render2D r, int w, float titleScale, int subtitleColor, boolean preview,
                     String sampleTitle, String sampleSub, ColorRamp sampleColor, boolean flash, boolean withSubtitle) {
        boolean live = active();
        if (!live && !preview) return;
        String t = live ? title : sampleTitle, s = !withSubtitle ? "" : live ? subtitle : sampleSub;
        ColorRamp c = live ? color : sampleColor;
        if (flash) c = flashing(c);
        double alpha = 1, pop = 1;
        if (live) {
            long age = System.currentTimeMillis() - shownAt;
            int in = Durations.scaled(Durations.STANDARD), out = Durations.scaled(Durations.SCREEN);
            if (in > 0 && age < in) {
                double k = (double) age / in;
                alpha = Easing.OUT_CUBIC.apply(k);
                pop = 0.85 + 0.15 * Easing.OUT_BACK.apply(k);
            } else if (out > 0 && age > holdMs) {
                alpha = 1 - Easing.IN_CUBIC.apply(Math.min(1, (double) (age - holdMs) / out));
            }
        }
        if (alpha <= 0.02) return;
        r.pushAlpha(alpha);
        try {
            float ts = (float) (titleScale * pop);
            int tw = r.textWidth(t);
            int titleH = Math.round(r.fontHeight() * titleScale);
            // scale around the title's centre so the pop grows from the middle
            float cx = w / 2f, cy = titleH / 2f;
            r.pushTransform(cx - tw * ts / 2f, cy - r.fontHeight() * ts / 2f, ts);
            try {
                r.text(t, 0, 0, c, Render2D.TextLook.SHADOW, 0, tw);
            } finally {
                r.popTransform();
            }
            if (!s.isEmpty()) {
                int sw = r.textWidth(s);
                r.text(s, Math.round((w - sw) / 2f), titleH + SUB_GAP, subtitleColor, Render2D.TextLook.SHADOW);
            }
        } finally {
            r.popAlpha();
        }
    }

    /** The colour {@code c} blinked darker every {@code Durations.ALERT_FLASH} (for flashing alerts). */
    public static ColorRamp flashing(ColorRamp c) {
        int half = Durations.loop(Durations.ALERT_FLASH);
        if (half > 0 && (System.currentTimeMillis() / half) % 2 == 0) return c.map(v -> ColorUtil.shade(v, 0.35));
        return c;
    }
}
