package dev.telemetric.module.impl.combat;

import dev.telemetric.data.CalloutTable;
import dev.telemetric.data.TelosData;
import dev.telemetric.game.BossBarAdapter;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The boss fights on screen, read from the known boss bars and the phase table ({@code callouts.json → phases}).
 * Shared by Boss Phase Tracker, Phase Announcer, Ambush/Deathmark and Custom Boss Bar.
 *
 * <p>A stage {@code {from: 61, name: "Walls"}} lasts while HP ≥ 61 %; the next one starts below its {@code from},
 * which is shown as "at 60 %" ({@link Fight#nextAt()}).
 */
public final class BossPhases {

    private BossPhases() {}

    /**
     * One boss bar and where its fight stands.
     *
     * @param hp     the boss's own HP 0..1 (partial bars such as Apostle's are rescaled)
     * @param stages the boss's phases, highest first (empty: no phase table)
     * @param stage  index of the current phase in {@code stages}, or -1
     */
    public record Fight(BossBarAdapter.LiveBar bar, float hp, List<CalloutTable.Stage> stages, int stage) {

        public String boss() {
            return bar.boss();
        }

        public float percent() {
            return hp * 100f;
        }

        public CalloutTable.Stage current() {
            return stage < 0 ? null : stages.get(stage);
        }

        /** The phase that comes next, or null in the last one / without a table. */
        public CalloutTable.Stage next() {
            return stage < 0 || stage + 1 >= stages.size() ? null : stages.get(stage + 1);
        }

        /** HP % at which {@link #next()} starts (one below the current phase's {@code from}), or -1. */
        public int nextAt() {
            return next() == null ? -1 : stages.get(stage).from() - 1;
        }
    }

    /** Every known boss bar on screen, in bar order. */
    public static List<Fight> all() {
        List<BossBarAdapter.LiveBar> bars = BossBarAdapter.liveBossBars();
        if (bars.isEmpty()) return List.of();
        CalloutTable table = TelosData.CALLOUTS.get();
        List<Fight> out = new ArrayList<>(bars.size());
        for (BossBarAdapter.LiveBar b : bars) out.add(fight(b, table));
        return out;
    }

    /** The fight to follow: the first bar with a phase table, else the first bar; null when no boss bar is up. */
    public static Fight primary() {
        Fight first = null;
        for (Fight f : all()) {
            if (!f.stages().isEmpty()) return f;
            if (first == null) first = f;
        }
        return first;
    }

    static Fight fight(BossBarAdapter.LiveBar b, CalloutTable table) {
        float hp = table.bossFraction(b.boss(), b.progress());
        List<CalloutTable.Stage> stages = table.stages(b.boss());
        return new Fight(b, hp, stages, stageAt(stages, hp * 100f));
    }

    /** Index of the phase at {@code pct} % HP, or -1. */
    public static int stageAt(List<CalloutTable.Stage> stages, float pct) {
        for (int i = 0; i < stages.size(); i++) if (pct >= stages.get(i).from()) return i;
        return stages.isEmpty() ? -1 : stages.size() - 1;
    }

    /** "72%" or "72.4%". */
    public static String percent(float pct, boolean decimal) {
        return decimal ? String.format(Locale.ROOT, "%.1f%%", pct) : Math.round(pct) + "%";
    }

    /** A sample fight for HUD editor previews (Cherubim, 72 %). */
    public static Fight sample() {
        List<CalloutTable.Stage> stages = List.of(new CalloutTable.Stage(61, "First Phase"),
                new CalloutTable.Stage(21, "Black Hole"), new CalloutTable.Stage(0, "Desperation"));
        BossBarAdapter.LiveBar bar = new BossBarAdapter.LiveBar(new java.util.UUID(0, 0), "Cherubim", 0.72f, 0);
        return new Fight(bar, 0.72f, stages, 0);
    }
}
