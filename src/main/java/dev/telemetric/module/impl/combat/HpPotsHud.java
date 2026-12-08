package dev.telemetric.module.impl.combat;

import dev.telemetric.game.HpPotsAdapter;
import dev.telemetric.hud.HudColor;
import dev.telemetric.hud.HudModule;
import dev.telemetric.module.Category;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.setting.impl.TextSetting;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.animation.Easing;
import dev.telemetric.ui.render.ColorUtil;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.Theme;

/**
 * HP Pots: how many healing pots you have left, read from the Telos server HUD ({@link HpPotsAdapter}), as a row of
 * pot pips and/or a {@code 3/5} count. Turns the Low colour at or below Low At and flashes a pip out when one is used.
 */
public final class HpPotsHud extends HudModule {

    private static final String PIPS_COUNT = "Pips + Count", PIPS = "Pips", COUNT = "Count";
    /** A reading is kept this long after the HUD field goes away (it blinks out on some screens). */
    private static final long GRACE_MS = 3000;
    private static final int PIP_W = 4, PIP_H = 8, PIP_GAP = 2, GAP = 4, RADIUS = 2;

    private final ModeSetting style = add(new ModeSetting("Style", "Pot pips, the count, or both",
            PIPS_COUNT, PIPS_COUNT, PIPS, COUNT));
    private final BooleanSetting showLabel = add(new BooleanSetting("Show Label", "Text in front of the pots", true));
    private final TextSetting label = add(new TextSetting("Label", "Text in front of the pots", "Pots", 16)
            .visibleWhen(showLabel::get));
    private final NumberSetting maxPots = add(new NumberSetting("Max Pots",
            "How many pots a full stack is (Telos only sends the count)", 5, 1, 10, 1));
    private final NumberSetting lowAt = add(new NumberSetting("Low At", "Use the Low colour at or below this many pots",
            1, 0, 9, 1));
    private final BooleanSetting hideWhenFull = add(new BooleanSetting("Hide When Full",
            "Only show the element once a pot has been used", false));

    private final HudColor labelColor, countColor, emptyColor;
    private final ColorSetting potColor, lowColor;

    private int count = -1, serverMax = -1, lastCount = -1;
    private long seenAt, usedAt = -1;

    public HpPotsHud() {
        super("HP Pots", "Your healing pots left, read from the Telos HUD", Category.COMBAT, 0.5, 0.86, false);
        addFrameSettings(false);
        labelColor = paletteColor("Label", "The label text", Theme::textMuted);
        countColor = paletteColor("Count", "The 3/5 count", Theme::text);
        emptyColor = paletteColor("Empty Pip", "Used-up pots", Theme::control);
        potColor = addHudColor(new ColorSetting("HP Pots Pot Color", "Pots you still have", 0xFFE5484D).withLabel("Pot"));
        lowColor = addHudColor(new ColorSetting("HP Pots Low Color", "Pots and count at or below Low At", 0xFFFFA62B)
                .withLabel("Low"));
    }

    @Override
    public void onTick() {
        HpPotsAdapter.Pots p = HpPotsAdapter.read();
        long now = System.currentTimeMillis();
        if (p != null) {
            if (lastCount >= 0 && p.count() < lastCount) usedAt = now;
            lastCount = p.count();
            count = p.count();
            serverMax = p.max();
            seenAt = now;
        } else if (count >= 0 && now - seenAt > GRACE_MS) {
            count = lastCount = -1;
        }
    }

    @Override
    protected void onDisable() {
        count = lastCount = -1;
    }

    private int max() {
        return serverMax > 0 ? serverMax : maxPots.getInt();
    }

    @Override
    public boolean hasData() {
        return count >= 0 && !(hideWhenFull.get() && count >= max());
    }

    private int shownCount(boolean preview) {
        return count >= 0 ? count : preview ? Math.max(0, max() - 2) : 0;
    }

    private String countText(boolean preview) {
        return shownCount(preview) + "/" + max();
    }

    private boolean pips() {
        return !style.is(COUNT);
    }

    private boolean countShown() {
        return !style.is(PIPS);
    }

    private int pipsWidth() {
        int n = Math.min(max(), 10);
        return n * PIP_W + (n - 1) * PIP_GAP;
    }

    @Override
    public int contentWidth(Render2D r, boolean preview) {
        int w = 0;
        if (showLabel.get() && !label.get().isEmpty()) w += r.textWidth(label.get()) + GAP;
        if (pips()) w += pipsWidth();
        if (countShown()) w += (pips() ? GAP : 0) + r.textWidth(countText(preview));
        return Math.max(1, w);
    }

    @Override
    public int contentHeight(Render2D r, boolean preview) {
        return Math.max(r.fontHeight(), PIP_H);
    }

    @Override
    public void draw(Render2D r, boolean preview, boolean alignRight) {
        int n = shownCount(preview), max = max();
        boolean low = n <= lowAt.getInt();
        int h = contentHeight(r, preview), textY = (h - r.fontHeight()) / 2 + 1;
        int x = 0;
        if (showLabel.get() && !label.get().isEmpty()) {
            r.text(label.get(), x, textY, labelColor.get());
            x += r.textWidth(label.get()) + GAP;
        }
        if (pips()) {
            int pipY = (h - PIP_H) / 2;
            int fill = (low ? lowColor : potColor).get();
            double used = usedProgress();
            for (int i = 0; i < Math.min(max, 10); i++) {
                int px = x + i * (PIP_W + PIP_GAP);
                r.roundedRect(px, pipY, PIP_W, PIP_H, RADIUS, i < n ? fill : emptyColor.get());
                // the pot just used fades out from full colour to empty
                if (i == n && used < 1) r.roundedRect(px, pipY, PIP_W, PIP_H, RADIUS, ColorUtil.fade(fill, 1 - used));
            }
            x += pipsWidth() + GAP;
        }
        if (countShown()) r.text(countText(preview), x, textY, low ? lowColor.get() : countColor.get());
    }

    /** 0 right after a pot was used, eased to 1 over {@code Durations.COMPLEX}; 1 when nothing is animating. */
    private double usedProgress() {
        int d = Durations.scaled(Durations.COMPLEX);
        if (usedAt < 0 || d <= 0) return 1;
        double t = (System.currentTimeMillis() - usedAt) / (double) d;
        return t >= 1 ? 1 : Easing.IN_OUT_CUBIC.apply(t);
    }
}
