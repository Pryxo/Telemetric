package dev.telemetric.module.impl.combat;

import dev.telemetric.data.CalloutTable;
import dev.telemetric.hud.LinesHudModule;
import dev.telemetric.module.Category;
import dev.telemetric.setting.impl.BooleanSetting;

import java.util.ArrayList;
import java.util.List;

/**
 * Boss Phase Tracker: the boss you're fighting, its HP, the phase it's in and the next one with the HP it starts at
 * (phase table: {@code callouts.json → phases}, see {@link BossPhases}). Optionally the whole phase list with the
 * current one highlighted.
 */
public final class BossPhaseTrackerHud extends LinesHudModule {

    private final BooleanSetting showHp = add(new BooleanSetting("Show HP", "The boss's HP", true));
    private final BooleanSetting decimal = add(new BooleanSetting("Decimal HP", "HP with one decimal (72.4%)", false)
            .visibleWhen(showHp::get));
    private final BooleanSetting showPhase = add(new BooleanSetting("Show Phase", "The phase the boss is in", true));
    private final BooleanSetting showNext = add(new BooleanSetting("Show Next", "The next phase and the HP it starts at",
            true));
    private final BooleanSetting showList = add(new BooleanSetting("Phase List",
            "Every phase of the fight, the current one highlighted", false));
    private final BooleanSetting onlyPhased = add(new BooleanSetting("Only Phased Bosses",
            "Hide the element for bosses without a phase table", true));

    public BossPhaseTrackerHud() {
        super("Boss Phase Tracker", "The boss's current phase and when the next one starts", Category.COMBAT,
                0.01, 0.30, false);
    }

    private BossPhases.Fight fight(boolean preview) {
        BossPhases.Fight f = BossPhases.primary();
        if (f != null && onlyPhased.get() && f.stages().isEmpty()) f = null;
        return f == null && preview ? BossPhases.sample() : f;
    }

    @Override
    protected String title() {
        BossPhases.Fight f = fight(true);
        return f == null ? "Boss Phases" : f.boss();
    }

    @Override
    protected List<Line> lines(boolean preview) {
        BossPhases.Fight f = fight(preview);
        if (f == null) return List.of();
        List<Line> out = new ArrayList<>();
        if (showHp.get()) out.add(new Line("HP", BossPhases.percent(f.percent(), decimal.get())));
        CalloutTable.Stage cur = f.current(), next = f.next();
        if (showPhase.get() && cur != null) out.add(new Line("Phase", cur.name()));
        if (showNext.get() && cur != null) {
            out.add(new Line("Next", next == null ? "Last phase" : next.name() + " at " + f.nextAt() + "%"));
        }
        if (showList.get() && !f.stages().isEmpty()) {
            if (!out.isEmpty()) out.add(Line.DIVIDER);
            int muted = palette().textDisabled(), now = palette().accent();
            for (int i = 0; i < f.stages().size(); i++) {
                CalloutTable.Stage s = f.stages().get(i);
                String from = i == 0 ? "100%" : (f.stages().get(i - 1).from() - 1) + "%";
                int c = i < f.stage() ? muted : i == f.stage() ? now : 0;
                out.add(new Line(s.name(), from, c, c));
            }
        }
        if (out.isEmpty()) out.add(new Line("HP", BossPhases.percent(f.percent(), false)));
        return out;
    }
}
