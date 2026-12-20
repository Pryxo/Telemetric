package dev.telemetric.ui.animation;

/**
 * Motion timing tokens (milliseconds). Always use these instead of literal numbers.
 * <p>
 * Typical UI timings: median around 250 ms, most transitions within 150–300 ms, nothing above 500 ms without a reason.
 */
public final class Durations {

    /** Instant feedback: press flashes, caret, click acknowledgement (50–100). */
    public static final int INSTANT = 75;
    /** Micro-interactions: switch knobs, checkbox ticks, slider fill (80–150). */
    public static final int MICRO = 120;
    /** Hover / focus / colour changes (100–200). */
    public static final int HOVER = 150;
    /** Tooltips, dropdowns, popovers (150–250). */
    public static final int TOOLTIP = 200;
    public static final int DROPDOWN = 200;
    /** Standard component transition, the sensible default (150–300). */
    public static final int STANDARD = 250;
    /** Cards / accordions (200–300). */
    public static final int ACCORDION = 250;
    /** Modals / dialogs (200–300). */
    public static final int MODAL = 250;
    /** Drawers, sheets and toasts sliding in (250–350). */
    public static final int DRAWER = 300;
    /** Large or full-screen transitions, like opening the ClickGUI (300–400). */
    public static final int SCREEN = 350;
    /** Very large or complex sequences (400–500). */
    public static final int COMPLEX = 450;
    /** The hard ceiling. */
    public static final int MAX = 500;

    /** One pass of a looping ambient effect (the neon sweep on enabled modules). It's not a transition, so MAX doesn't cap it. */
    public static final int AMBIENT_LOOP = 1600;
    /** One pass of the shiny colour cycle (Telos' shiny tooltip: 9 frames × 4 ticks). Looping, so not capped. */
    public static final int SHINY_LOOP = 1800;
    /** One pass of a Shiny Only mode icon's animation (9 frames × 4 ticks, slower than Telos' textures). Looping, so not capped. */
    public static final int SHINY_ICON_LOOP = 1800;
    /** One pass of a status title gradient (Status Title → Show Status, #2–#25). Looping, so not capped. */
    public static final int STATUS_GRADIENT_LOOP = 2400;
    /** One up-and-down bob of the #1 status title's wave. Looping, so not capped. */
    public static final int STATUS_WAVE_LOOP = 1400;
    /** One full turn of a Settings window 3D preview with Auto Rotate on. Looping, so not capped. */
    public static final int PREVIEW_SPIN_LOOP = 24000;

    /** One pass of the flowing accent gradient (Theme → Flowing Gradient) across one {@code Fx.FLOW_SPAN}. Looping, so not capped. */
    public static final int FLOW_LOOP = 3200;
    /** One there-and-back pass of a colour setting's flowing gradient (Flow: Slow / Medium / Fast). Looping, so not capped. */
    public static final int GRADIENT_FLOW_SLOW = 8000, GRADIENT_FLOW_MEDIUM = 4000, GRADIENT_FLOW_FAST = 2000;
    /** Time a background particle (Interface → Particles) needs to drift one screen height. Looping, so not capped. */
    public static final int PARTICLE_DRIFT_LOOP = 26000;
    /** One full turn of the Wayfinder treasure marker's gem and dashed ring. Looping, so not capped. */
    public static final int TREASURE_SPIN_LOOP = 4800;
    /** One up-and-back sweep of the Wayfinder clear mob scan rings. Looping, so not capped. */
    public static final int MOB_SCAN_LOOP = 2200;
    /** One glow pulse (bright, dim, bright) of a Dungeon Waypoint's box. Looping, so not capped. */
    public static final int WAYPOINT_PULSE_LOOP = 2000;
    /** A click ripple spreading over a row and fading out. */
    public static final int RIPPLE = 450;
    /** A bouncy switch knob (Interface → Bouncy Toggles): longer than MICRO so the overshoot is visible. */
    public static final int BOUNCE = 260;
    /** The delay before a tooltip starts to appear. Not a transition but a dwell time. */
    public static final int TOOLTIP_DELAY = 400;
    /** Stagger between panels during the open sequence. */
    public static final int STAGGER = 35;
    /** How long a "Copied" / "Pasted" note stays on a button. Not a transition but a dwell time. */
    public static final int CLIPBOARD_NOTE = 1200;
    /** Half the period of a blinking text caret (on, then off for just as long). */
    public static final int CARET_BLINK = 530;
    /** Half the period of a flashing warning (Low Health Warning text: bright, then normal for just as long). */
    public static final int ALERT_FLASH = 250;

    private static double speed = 1.0;
    private static boolean enabled = true;

    private Durations() {}

    /**
     * Applies the user's animation preferences, where a {@code speed} &gt; 1 is faster.
     * The result is clamped to {@link #MAX}, unless animations are disabled (then it's 0).
     */
    public static int scaled(int baseMs) {
        if (!enabled || baseMs <= 0) return 0;
        return (int) Math.min(MAX, Math.round(baseMs / speed));
    }

    /** The period of a looping ambient effect, speed-scaled but not capped. 0 when animations are disabled. */
    public static int loop(int baseMs) {
        if (!enabled || baseMs <= 0) return 0;
        return (int) Math.round(baseMs / speed);
    }

    public static void setSpeed(double multiplier) {
        speed = Math.clamp(multiplier, 0.25, 4.0);
    }

    public static void setEnabled(boolean value) {
        enabled = value;
    }

    public static boolean isEnabled() {
        return enabled;
    }
}
