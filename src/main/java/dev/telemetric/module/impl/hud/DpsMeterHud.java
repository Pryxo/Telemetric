package dev.telemetric.module.impl.hud;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.telemetric.Telemetric;
import dev.telemetric.game.BossBarAdapter;
import dev.telemetric.module.impl.visual.BossStageTrackerModule;
import dev.telemetric.game.DamageNumberAdapter;
import dev.telemetric.game.DamageNumberAdapter.DamageNumber;
import dev.telemetric.game.DungeonAdapter;
import dev.telemetric.hud.LinesHudModule;
import dev.telemetric.hud.TextRun;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.GroupToggleSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.NumberSetting;

import java.util.ArrayList;
import java.util.List;

/**
 * DPS meter: reads every floating damage number the server shows (see {@link DamageNumberAdapter}, shared through
 * {@link DamageFeed}). <i>Visibility</i> can be always, only while a known boss bar is up (one fight per boss), or from
 * the first hit until {@code Hide After} seconds without one. Max and Last Hit use the {@link DamageTiers} colours.
 */
public final class DpsMeterHud extends LinesHudModule {

    static final String NEVER_HIDE = "Never Hide", ON_BOSSES = "Only on Bosses", HIDE_AFTER = "Hide After Xs";
    static final String PEAK_FIGHT = "Each Fight", PEAK_MINUTES = "After Minutes", PEAK_WORLD = "World Change",
            PEAK_RESTART = "Game Restart";
    static final String CALC_FIGHT = "Whole Fight", CALC_WINDOW = "Last X Seconds", CALC_SMOOTH = "Smoothed";

    /** The pause that ends a fight when the meter never hides. There's no slider for it since the meter stays up anyway. */
    private static final long FIGHT_GAP_MS = 5000;

    private final ModeSetting visibility = add(new ModeSetting("Visibility",
            "Never Hide: always shown (last fight stays). Only on Bosses: while a boss bar is up, one fight per boss. "
                    + "Hide After Xs: from the first hit until X seconds without one",
            HIDE_AFTER, NEVER_HIDE, ON_BOSSES, HIDE_AFTER));
    private final NumberSetting hideAfter = add(new NumberSetting("Hide After",
            "Seconds without a damage number until the fight ends and the meter hides", 5, 1, 60, 1).withSuffix("s")
            .visibleWhen(() -> visibility.is(HIDE_AFTER)));

    private final BooleanSetting showDps = add(new BooleanSetting("Show DPS", "Damage per second of the current fight", true));
    private final ModeSetting dpsCalc = add(new ModeSetting("DPS Calculation",
            "Whole Fight: total damage ÷ fight length. Last X Seconds: damage of the last X seconds ÷ X. "
                    + "Smoothed: recent hits count more and fade out gradually, so the number moves without jumps",
            CALC_FIGHT, CALC_FIGHT, CALC_WINDOW, CALC_SMOOTH).visibleWhen(() -> showDps.get() || peakShown()));
    private final NumberSetting dpsTime = add(new NumberSetting("DPS Time",
            "Seconds of damage the DPS looks at. Lower reacts faster, higher is steadier", 5, 1, 60, 1)
            .withSuffix("s").visibleWhen(() -> (showDps.get() || peakShown()) && !dpsCalc.is(CALC_FIGHT)));
    private final BooleanSetting showPeak = add(new BooleanSetting("Show Peak DPS",
            "Highest DPS you reached (the DPS row's top value, same DPS Calculation)", false));
    private final ModeSetting peakReset = add(new ModeSetting("Reset Peak",
            "Each Fight: kept until the next fight starts. After Minutes: forgotten X minutes after it was set "
                    + "without a higher one. World Change: kept until you switch world/dimension (realm, dungeon, hub). "
                    + "Game Restart: kept for the whole game session",
            PEAK_FIGHT, PEAK_FIGHT, PEAK_MINUTES, PEAK_WORLD, PEAK_RESTART).visibleWhen(showPeak::get));
    private final NumberSetting peakMinutes = add(new NumberSetting("Reset Peak After",
            "Minutes without a higher DPS until the peak resets", 5, 1, 30, 1).withSuffix("min")
            .visibleWhen(() -> showPeak.get() && peakReset.is(PEAK_MINUTES)));
    private final BooleanSetting showMax = add(new BooleanSetting("Show Max Hit", "Highest single hit of the fight", true));
    private final BooleanSetting resetMax = add(new BooleanSetting("Reset Max Hit",
            "Forget the max hit after some seconds without a bigger one", false).visibleWhen(showMax::get));
    private final NumberSetting resetMaxAfter = add(new NumberSetting("Reset Max After",
            "Seconds until the max hit resets", 10, 1, 30, 1).withSuffix("s")
            .visibleWhen(() -> showMax.get() && resetMax.get()));
    private final BooleanSetting showLast = add(new BooleanSetting("Show Last Hit", "Most recent hit", true));
    private final BooleanSetting showTotal = add(new BooleanSetting("Show Total", "Total damage of the fight", true));
    private final BooleanSetting showHits = add(new BooleanSetting("Show Hits", "Number of hits in the fight", false));
    private final BooleanSetting compact = add(new BooleanSetting("Compact Numbers", "12.3k instead of 12,345", true));
    private final GroupToggleSetting tierColors = add(new GroupToggleSetting("Damage Colors",
            "Colour Peak / Max / Last Hit by size (50, 100, 150, 200, 300, 400, 500, 700, shiny at 1k) like the DPS Log."
                    + " Right-click for your own colours per tier", true));
    private final DamageColors damageColors = new DamageColors(tierColors);
    { damageColors.children().forEach(this::add); }
    private final BooleanSetting hideNumbers = add(new BooleanSetting("Hide Damage Numbers",
            "Remove the floating damage numbers from the world once they're counted (only on your screen)", false));
    private final BooleanSetting useServerColor = addUseServerColor();
    { addUpdateFlash(); }
    private final ActionSetting resetAction = add(new ActionSetting("Reset", "End the current fight", this::resetStats));

    private final DpsTracker tracker = new DpsTracker();
    private boolean bossUp;
    /** Peak DPS and when it was set (ms, {@link #now()}); lives in the module so it can outlast a fight. */
    private double peak;
    private long peakAt = -1;
    private String lastDim;

    public DpsMeterHud() {
        super("DPS Meter", "Damage per second from the server's floating damage numbers", 0.0, 0.62, false);
    }

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    private long timeoutMs() {
        if (visibility.is(ON_BOSSES)) return bossUp ? Long.MAX_VALUE / 4 : 0;
        if (visibility.is(NEVER_HIDE)) return FIGHT_GAP_MS;
        return Math.round(hideAfter.get() * 1000);
    }

    private void resetStats() {
        tracker.reset();
        resetPeak();
    }

    private void resetPeak() {
        peak = 0;
        peakAt = -1;
    }

    private boolean peakShown() {
        return showPeak.get();
    }

    /** Fade time of the Smoothed mode. Half of DPS Time, so its hits are on average as old as in Last X Seconds. */
    private double tauMs() {
        return dpsTime.get() * 500;
    }

    /** The running fight's DPS by the chosen <i>DPS Calculation</i>. */
    private double currentDps(long now) {
        if (dpsCalc.is(CALC_WINDOW)) return tracker.dps(now, Math.round(dpsTime.get() * 1000));
        if (dpsCalc.is(CALC_SMOOTH)) return tracker.smoothedDps(now, tauMs());
        return tracker.dps(now);
    }

    /** Configs and share codes from before <i>DPS Calculation</i> have a "DPS Window" instead (0 = whole fight). */
    @Override
    public void fromJson(JsonObject json) {
        if (json.get("settings") instanceof JsonObject values && !values.has(dpsCalc.getName())
                && values.get("DPS Window") instanceof JsonElement old
                && old.isJsonPrimitive() && old.getAsJsonPrimitive().isNumber()) {
            double window = old.getAsDouble();
            dpsCalc.set(window > 0 ? CALC_WINDOW : CALC_FIGHT);
            if (window > 0) dpsTime.set(window);
        }
        super.fromJson(json);
    }

    @Override
    protected void onEnable() {
        tracker.reset();
        bossUp = false;
        if (!peakReset.is(PEAK_RESTART)) resetPeak(); // Game Restart: the peak survives toggling the meter
    }

    @Override
    public void onTick() {
        long now = now();
        boolean boss = !BossBarAdapter.knownBosses().isEmpty();
        if (boss && !bossUp && visibility.is(ON_BOSSES)) { // a new boss means a new fight
            tracker.reset();
            if (peakReset.is(PEAK_FIGHT)) resetPeak();
        }
        bossUp = boss;

        String dim = DungeonAdapter.dimensionId();
        if (dim != null) {
            if (lastDim != null && !dim.equals(lastDim) && peakReset.is(PEAK_WORLD)) resetPeak();
            lastDim = dim;
        }

        for (DamageNumber n : DamageFeed.thisTick()) {
            if (!tracker.active(now, timeoutMs()) && peakReset.is(PEAK_FIGHT)) resetPeak(); // this hit starts a fight
            tracker.add(now, n.amount(), timeoutMs(), tauMs());
            if (hideNumbers.get()) DamageNumberAdapter.hide(n.entityId());
        }
        if (showMax.get() && resetMax.get()) tracker.expireMax(now, Math.round(resetMaxAfter.get() * 1000));

        if (peakReset.is(PEAK_MINUTES) && peakAt >= 0 && now - peakAt > Math.round(peakMinutes.get() * 60_000)) {
            resetPeak();
        }
        if (tracker.active(now, timeoutMs())) {
            double dps = currentDps(now);
            if (dps > peak) {
                peak = dps;
                peakAt = now;
            }
        }
    }

    @Override
    protected String title() {
        return "DPS Meter";
    }

    private boolean visible(long now) {
        if (visibility.is(NEVER_HIDE)) return true;
        if (visibility.is(ON_BOSSES)) return bossUp;
        return tracker.active(now, timeoutMs());
    }

    /**
     * One DPS stat for the Boss Stage Tracker label: name, value and its raw damage tier (0 = never coloured, e.g.
     * DPS / Total / Hits). The tracker colours it with its own Damage Colors, not this meter's.
     */
    public record Row(String label, String value, int tier) {
        public Row(String label, String value) {
            this(label, value, 0);
        }
    }

    /** Stat names {@link #allStatRows} uses as keys, in HUD order. */
    public static final String DPS = "DPS", PEAK = "Peak DPS", MAX_HIT = "Max Hit", LAST_HIT = "Last Hit", TOTAL = "Total", HITS = "Hits";

    /**
     * Every stat of the current fight by name ({@link #DPS} to {@link #HITS}), whatever this meter's own Show toggles
     * say, for the Boss Stage Tracker's per-stat label lines. Empty while the meter is off or there's no fight yet.
     */
    public java.util.Map<String, Row> allStatRows() {
        if (!isEnabled() || !tracker.hasFight()) return java.util.Map.of();
        long now = now();
        boolean running = tracker.active(now, timeoutMs());
        java.util.Map<String, Row> out = new java.util.LinkedHashMap<>();
        out.put(DPS, new Row(DPS, fmt(running ? currentDps(now) : 0)));
        out.put(PEAK, hitRow(PEAK, peak));
        out.put(MAX_HIT, hitRow(MAX_HIT, tracker.max()));
        out.put(LAST_HIT, hitRow(LAST_HIT, tracker.last()));
        out.put(TOTAL, new Row(TOTAL, fmt(tracker.total())));
        out.put(HITS, new Row(HITS, Integer.toString(tracker.hits())));
        return out;
    }

    private Row hitRow(String label, double amount) {
        return new Row(label, fmt(amount), DamageTiers.tier(amount));
    }

    @Override
    protected List<Line> lines(boolean preview) {
        long now = now();
        // Boss Stage Tracker → DPS → Hide DPS HUD: the stats sit on the boss label instead
        if (!preview && Telemetric.get().modules().get(BossStageTrackerModule.class).hidesDpsHud()) return List.of();
        if (!visible(now) || (preview && !tracker.hasFight())) return preview ? placeholder() : List.of();

        // DPS drops to 0 once the fight ended (a frozen clock kept the last value forever); Max/Total stay.
        boolean running = tracker.active(now, timeoutMs());
        String dps = fmt(running ? currentDps(now) : 0);
        List<Line> rows = new ArrayList<>();
        if (showDps.get()) rows.add(new Line("DPS", dps));
        if (showPeak.get()) rows.add(hit("Peak DPS", peak));
        if (showMax.get()) rows.add(hit("Max Hit", tracker.max()));
        if (showLast.get()) rows.add(hit("Last Hit", tracker.last()));
        if (showTotal.get()) rows.add(new Line("Total", fmt(tracker.total())));
        if (showHits.get()) rows.add(new Line("Hits", Integer.toString(tracker.hits())));
        if (rows.isEmpty()) rows.add(new Line("DPS", dps));
        return rows;
    }

    /** A hit row, with the value in its damage-tier colour (shiny at 1k+) when Damage Colors is on. */
    private Line hit(String label, double amount) {
        Line plain = new Line(label, fmt(amount));
        int tier = damageColors.tier(DamageTiers.tier(amount));
        if (tier == 0) return plain;
        return plain.styledRuns(List.of(new TextRun(label, 0, null)), damageColors.runs(plain.value(), tier, 0));
    }

    private List<Line> placeholder() {
        List<Line> rows = new ArrayList<>();
        if (showDps.get()) rows.add(new Line("DPS", "331"));
        if (showPeak.get()) rows.add(hit("Peak DPS", 512));
        if (showMax.get()) rows.add(hit("Max Hit", 1240));
        if (showLast.get()) rows.add(hit("Last Hit", 215));
        if (showTotal.get()) rows.add(new Line("Total", "5,180"));
        if (showHits.get()) rows.add(new Line("Hits", "14"));
        if (rows.isEmpty()) rows.add(new Line("DPS", "331"));
        return rows;
    }

    private String fmt(double v) {
        return DamageTiers.format(v, compact.get());
    }
}
