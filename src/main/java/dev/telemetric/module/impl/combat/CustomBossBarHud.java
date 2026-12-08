package dev.telemetric.module.impl.combat;

import dev.telemetric.data.CalloutTable;
import dev.telemetric.game.BossBarAdapter;
import dev.telemetric.hud.HudColor;
import dev.telemetric.hud.HudModule;
import dev.telemetric.module.Category;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorRamp;
import dev.telemetric.setting.impl.ColorSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.render.ColorUtil;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.Theme;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Custom Boss Bar: our own bar for known bosses, movable in the HUD editor, replacing the vanilla one (Hide Vanilla
 * Bar). Per bar: name and HP, a rounded bar that eases to the new HP with a damage trail behind it, ticks where the
 * boss's phases start (passed ones dimmed), and the next phase under it. HP is the boss's own (Apostle's and
 * Hierophant's half bars are rescaled, {@link CalloutTable#bossFraction}).
 */
public final class CustomBossBarHud extends HudModule {

    private static final String FILL_HEALTH = "Health", FILL_THEME = "Theme", FILL_CUSTOM = "Custom";
    private static final String TEXT_ABOVE = "Above", TEXT_INSIDE = "Inside", TEXT_NONE = "None";
    private static final int ROW_GAP = 2, BAR_GAP = 6, MARKER_W = 1;
    /** The trail waits this long after the last hit before it catches up. */
    private static final int TRAIL_DELAY = Durations.TOOLTIP_DELAY;

    private final BooleanSetting hideVanilla = add(new BooleanSetting("Hide Vanilla Bar",
            "Hide Minecraft's bar (and its title) for the bosses this one shows", true));
    private final NumberSetting width = add(new NumberSetting("Width", "Bar width", 200, 100, 360, 2));
    private final NumberSetting height = add(new NumberSetting("Height", "Bar height", 6, 2, 16, 1));
    private final BooleanSetting rounded = add(new BooleanSetting("Rounded", "Round bar ends", true));
    private final NumberSetting maxBars = add(new NumberSetting("Max Bars", "Most bars shown at once", 2, 1, 4, 1));
    private final ModeSetting textPos = add(new ModeSetting("Text", "Name and HP above the bar, inside it, or none",
            TEXT_ABOVE, TEXT_ABOVE, TEXT_INSIDE, TEXT_NONE));
    private final BooleanSetting showName = add(new BooleanSetting("Show Name", "The boss's name", true)
            .visibleWhen(() -> !textPos.is(TEXT_NONE)));
    private final BooleanSetting showHp = add(new BooleanSetting("Show HP", "The boss's HP", true)
            .visibleWhen(() -> !textPos.is(TEXT_NONE)));
    private final BooleanSetting decimal = add(new BooleanSetting("Decimal HP", "HP with one decimal (72.4%)", true)
            .visibleWhen(() -> !textPos.is(TEXT_NONE) && showHp.get()));
    private final BooleanSetting showNext = add(new BooleanSetting("Show Next Phase",
            "The next phase and the HP it starts at, under the bar", true));
    private final BooleanSetting markers = add(new BooleanSetting("Phase Markers", "Ticks where the boss's phases start",
            true));
    private final BooleanSetting smooth = add(new BooleanSetting("Smooth", "The bar eases to the new HP", true));
    private final BooleanSetting trail = add(new BooleanSetting("Damage Trail",
            "A light trail shows the HP just lost, then catches up", true));
    private final ModeSetting fill = add(new ModeSetting("Fill",
            "Health: colour by HP (high → low). Theme: the theme's accent gradient. Custom: your colour or gradient",
            FILL_HEALTH, FILL_HEALTH, FILL_THEME, FILL_CUSTOM));
    private final BooleanSetting stageColors = add(new BooleanSetting("Stage Colors",
            "Use the Boss Stage Tracker colour (Immune / Shielded / Vulnerable) while it has one", true));

    private final HudColor nameColor, hpColor, nextColor, trackColor;
    private final ColorSetting highColor, midColor, lowColor, customColor, trailColor;

    /** Per bar id: the drawn fill and trail (both 0..1). */
    private final Map<UUID, Anim> anims = new HashMap<>();

    private static final class Anim {
        float shown, trail, target;
        long lastDrop, lastFrame;
    }

    public CustomBossBarHud() {
        super("Custom Boss Bar", "A cleaner boss bar with phase markers and a damage trail", Category.COMBAT,
                0.5, 0.02, false);
        addFrameSettings(false);
        nameColor = paletteColor("Name", "The boss name", Theme::text);
        hpColor = paletteColor("HP", "The HP text", Theme::text);
        nextColor = paletteColor("Next Phase", "The next-phase line", Theme::textMuted);
        trackColor = paletteColor("Track", "The empty part of the bar", t -> ColorUtil.withAlpha(t.control(), 200));
        highColor = addHudColor(new ColorSetting("Boss Bar High Color", "Health fill at high HP", 0xFF4ADE80)
                .withLabel("High HP"));
        midColor = addHudColor(new ColorSetting("Boss Bar Mid Color", "Health fill at half HP", 0xFFFACC15)
                .withLabel("Mid HP"));
        lowColor = addHudColor(new ColorSetting("Boss Bar Low Color", "Health fill at low HP", 0xFFEF4444)
                .withLabel("Low HP"));
        customColor = addHudColor(new ColorSetting("Boss Bar Custom Color", "Fill in Custom mode (may be a gradient)",
                0xFFE5484D).withLabel("Custom Fill"));
        trailColor = addHudColor(new ColorSetting("Boss Bar Trail Color", "The damage trail", 0xB0FFFFFF)
                .withLabel("Trail"));
        syncOn(() -> BossBarAdapter.setHideKnownBars(isEnabled() && hideVanilla.get()), hideVanilla);
    }

    @Override
    protected void onDisable() {
        anims.clear();
    }

    private List<BossPhases.Fight> fights(boolean preview) {
        List<BossPhases.Fight> all = BossPhases.all();
        if (all.isEmpty()) return preview ? List.of(BossPhases.sample()) : List.of();
        int n = maxBars.getInt();
        return all.size() > n ? all.subList(0, n) : all;
    }

    @Override
    public boolean hasData() {
        return !BossBarAdapter.liveBossBars().isEmpty();
    }

    // ---- layout ----

    private boolean inside() {
        return textPos.is(TEXT_INSIDE);
    }

    private boolean textAbove() {
        return textPos.is(TEXT_ABOVE) && (showName.get() || showHp.get());
    }

    private int barH(Render2D r) {
        return inside() ? Math.max(height.getInt(), r.fontHeight() + 3) : height.getInt();
    }

    private int blockH(Render2D r, BossPhases.Fight f) {
        int h = barH(r);
        if (textAbove()) h += r.fontHeight() + ROW_GAP;
        if (showNext.get() && f.next() != null) h += ROW_GAP + r.fontHeight();
        return h;
    }

    @Override
    public int contentWidth(Render2D r, boolean preview) {
        return width.getInt();
    }

    @Override
    public int contentHeight(Render2D r, boolean preview) {
        List<BossPhases.Fight> fs = fights(preview);
        int h = 0;
        for (BossPhases.Fight f : fs) h += blockH(r, f);
        return Math.max(1, h + BAR_GAP * Math.max(0, fs.size() - 1));
    }

    // ---- drawing ----

    @Override
    public void draw(Render2D r, boolean preview, boolean alignRight) {
        List<BossPhases.Fight> fs = fights(preview);
        Set<UUID> live = new HashSet<>();
        int y = 0;
        for (BossPhases.Fight f : fs) {
            live.add(f.bar().id());
            drawBlock(r, f, y);
            y += blockH(r, f) + BAR_GAP;
        }
        if (!preview || !fs.isEmpty()) anims.keySet().retainAll(live);
    }

    private void drawBlock(Render2D r, BossPhases.Fight f, int y) {
        int w = width.getInt(), h = barH(r);
        String name = showName.get() ? f.boss() : "", hp = showHp.get() ? BossPhases.percent(f.percent(), decimal.get()) : "";
        if (textAbove()) {
            if (!name.isEmpty()) r.text(r.trim(name, w - r.textWidth(hp) - 6), 0, y, nameColor.get());
            if (!hp.isEmpty()) r.textRight(hp, w, y, hpColor.get());
            y += r.fontHeight() + ROW_GAP;
        }

        Anim a = animate(f);
        int radius = rounded.get() ? Math.min(h / 2, 4) : 0;
        r.roundedRect(0, y, w, h, radius, trackColor.get());

        int trailW = Math.round(w * a.trail), shownW = Math.round(w * a.shown);
        if (trail.get() && trailW > shownW) r.roundedRect(0, y, trailW, h, radius, trailColor.get());
        if (shownW > 0) {
            int tint = stageColors.get() ? f.bar().tint() : 0;
            ColorRamp ramp = tint != 0 ? ColorRamp.solid(tint | 0xFF000000) : fillRamp(f.hp());
            float span = w;
            r.fillH(0, y, shownW, h, radius, Render2D.CORNERS_ALL,
                    px -> ramp.at(Math.clamp(px / span, 0f, 1f)), 2);
            // a soft highlight on the top half gives the fill some depth
            int hi = Math.max(1, h / 3);
            r.gradientV(radius, y, Math.max(0, shownW - radius * 2), hi,
                    ColorUtil.withAlpha(palette().text(), 70), ColorUtil.withAlpha(palette().text(), 0));
        }
        if (markers.get()) drawMarkers(r, f, y, w, h);

        if (inside()) {
            int ty = y + (h - r.fontHeight()) / 2 + 1;
            if (!name.isEmpty()) r.text(r.trim(name, w - r.textWidth(hp) - 10), 4, ty, nameColor.get(), Render2D.TextLook.SHADOW);
            if (!hp.isEmpty()) r.text(hp, w - 4 - r.textWidth(hp), ty, hpColor.get(), Render2D.TextLook.SHADOW);
        }
        y += h;

        CalloutTable.Stage next = f.next();
        if (showNext.get() && next != null) {
            String line = "Next: " + next.name() + " at " + f.nextAt() + "%";
            r.text(r.trim(line, w), 0, y + ROW_GAP, nextColor.get());
        }
    }

    /** Ticks at the HP where each later phase starts; the ones already passed are dimmer. */
    private void drawMarkers(Render2D r, BossPhases.Fight f, int y, int w, int h) {
        List<CalloutTable.Stage> stages = f.stages();
        int base = palette().panel();
        for (int i = 1; i < stages.size(); i++) {
            int from = stages.get(i - 1).from();
            if (from <= 0 || from >= 100) continue;
            int x = Math.round(w * from / 100f);
            boolean passed = f.percent() < from;
            r.rect(x, y, MARKER_W, h, ColorUtil.withAlpha(base, passed ? 90 : 220));
        }
    }

    /** Health: high → mid → low by HP. Theme: accent → accent alt. Custom: the user's colour/gradient. */
    private ColorRamp fillRamp(float hp) {
        if (fill.is(FILL_THEME)) {
            int a = palette().accent(), b = palette().accentAlt();
            return t -> ColorUtil.lerp(a, b, t);
        }
        if (fill.is(FILL_CUSTOM)) return customColor;
        int c = hp >= 0.5f ? ColorUtil.lerp(midColor.get(), highColor.get(), (hp - 0.5f) * 2)
                : ColorUtil.lerp(lowColor.get(), midColor.get(), hp * 2);
        int dark = ColorUtil.shade(c, 0.25);
        return t -> ColorUtil.lerp(dark, c, t); // a slight left-to-right lift
    }

    /** Eases the drawn fill to the bar's HP and lets the trail catch up after a short wait. Time-based. */
    private Anim animate(BossPhases.Fight f) {
        long now = System.currentTimeMillis();
        float target = f.hp();
        Anim a = anims.get(f.bar().id());
        if (a == null) {
            a = new Anim();
            a.shown = a.trail = a.target = target;
            a.lastFrame = now;
            anims.put(f.bar().id(), a);
            return a;
        }
        float dt = Math.min(250, now - a.lastFrame);
        a.lastFrame = now;
        if (target < a.target) a.lastDrop = now;
        if (target > a.target) a.trail = Math.max(a.trail, target); // healing: no trail
        a.target = target;

        int ease = Durations.scaled(Durations.STANDARD);
        a.shown = !smooth.get() || ease <= 0 ? target : approach(a.shown, target, dt, ease / 3f);
        int catchUp = Durations.scaled(Durations.COMPLEX);
        if (!trail.get() || catchUp <= 0) a.trail = a.shown;
        else if (now - a.lastDrop > TRAIL_DELAY) a.trail = approach(a.trail, a.shown, dt, catchUp / 3f);
        if (a.trail < a.shown) a.trail = a.shown;
        return a;
    }

    /** Moves {@code v} towards {@code target} with time constant {@code tau} ms (snaps when within 0.1 %). */
    private static float approach(float v, float target, float dt, float tau) {
        float out = v + (target - v) * (float) (1 - Math.exp(-dt / Math.max(1f, tau)));
        return Math.abs(out - target) < 0.001f ? target : out;
    }
}
