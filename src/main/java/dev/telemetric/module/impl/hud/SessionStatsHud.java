package dev.telemetric.module.impl.hud;

import dev.telemetric.game.DungeonAdapter;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.game.ServerInfoAdapter;
import dev.telemetric.data.TelosData.Bag;
import dev.telemetric.hud.LinesHudModule;
import dev.telemetric.hud.Numbers;
import dev.telemetric.hud.ShinyColors;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.MultiChoiceSetting;
import dev.telemetric.tracking.LootTracker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Session Stats: time played this session (in total, in the Nexus, in dungeons and in the realm) and the fame gained
 * (Tab list "Fame", only increases count), plus optional "<bag> Dropped" rows (loot bags per type, off by default). It always counts while you're on Telos (even with this element off), and resets on game
 * start or with Reset Session.
 */
public final class SessionStatsHud extends LinesHudModule {

    private static final String PLAYTIME = "Playtime", NEXUS = "Nexus", DUNGEONS = "Dungeons", REALM = "Realm",
            FAME = "Fame Gained";
    private static final List<String> ROWS = List.of(PLAYTIME, NEXUS, DUNGEONS, REALM, FAME);
    /** A longer gap between ticks (lag, an alt-tab freeze) adds at most this much. */
    private static final long MAX_STEP_MS = 1000;

    private final ModeSetting format = add(new ModeSetting("Time Format", "How times are written",
            "1h 2m 3s", "1h 2m 3s", "01:02:03"));
    private final MultiChoiceSetting hidden = add(new MultiChoiceSetting("Hidden Rows",
            "Rows this element does not show", () -> ROWS));
    private final MultiChoiceSetting dropRows = add(new MultiChoiceSetting("Drop Rows",
            "Loot bags this element counts as \"<bag> Dropped\" rows (none by default)", SessionStatsHud::dropLabels));
    private final BooleanSetting shortFame = add(new BooleanSetting("Short Fame",
            "Fame Gained from 10,000 up as 12.3k / 1.25M", true));
    private final ActionSetting reset = add(new ActionSetting("Reset Session", "Start counting from zero again",
            this::resetSession));

    private long playtime, nexus, dungeons, realm, lastTick;
    private int fameGained, lastFame = -1;
    private Object world;
    /** Bags dropped this session, per bag group. */
    private final Map<String, Integer> bags = new HashMap<>();

    public SessionStatsHud() {
        super("Session Stats", "Playtime this session (total, Nexus, dungeons, realm) and fame gained", 1.0, 0.45, false);
        addUseServerColor();
        LootTracker.get().addListener(new LootTracker.Listener() {
            @Override
            public void onBag(Bag bag) {
                bags.merge(bag.group(), 1, Integer::sum);
            }
        });
    }

    /** The bag rows of Lifetime Stats (Runs left out). */
    private static List<LifetimeStatsHud.Row> dropRowDefs() {
        List<LifetimeStatsHud.Row> out = new ArrayList<>();
        for (LifetimeStatsHud.Row r : LifetimeStatsHud.rows()) if (r.group() != null) out.add(r);
        return out;
    }

    private static String dropLabel(LifetimeStatsHud.Row r) {
        return r.label() + " Dropped";
    }

    private static List<String> dropLabels() {
        List<String> out = new ArrayList<>();
        for (LifetimeStatsHud.Row r : dropRowDefs()) out.add(dropLabel(r));
        return out;
    }

    @Override
    protected String title() {
        return "Session";
    }

    private void resetSession() {
        playtime = nexus = dungeons = realm = 0;
        fameGained = 0;
        lastFame = -1;
        bags.clear();
    }

    /** Counts the whole session, whether or not the element is shown. */
    @Override
    public boolean ticksWhileDisabled() {
        return true;
    }

    @Override
    public void onTick() {
        long now = System.currentTimeMillis();
        long step = lastTick == 0 ? 0 : Math.min(MAX_STEP_MS, now - lastTick);
        lastTick = now;
        if (!PlayerAdapter.isInWorld()) return;
        playtime += step;
        String dim = DungeonAdapter.dimensionId();
        if (DungeonAdapter.isInDungeon()) dungeons += step;
        else if (dim != null && dim.startsWith("telos:hub")) nexus += step;
        else if (dim != null && dim.startsWith("telos:realm")) realm += step;
        trackFame();
    }

    /** Fame from the Tab list. A new world or character starts a new baseline, so no jump gets counted. */
    private void trackFame() {
        Object w = PlayerAdapter.worldToken();
        if (w != world) {
            world = w;
            lastFame = -1;
        }
        int fame = ServerInfoAdapter.tabStat("Fame").map(s -> {
            String digits = s.value().replaceAll("[^0-9]", "");
            return digits.isEmpty() || digits.length() > 9 ? -1 : Integer.parseInt(digits);
        }).orElse(-1);
        if (fame < 0) return;
        if (lastFame >= 0 && fame > lastFame) fameGained += fame - lastFame;
        lastFame = fame;
    }

    @Override
    protected List<Line> lines(boolean preview) {
        boolean demo = preview && playtime == 0;
        List<Line> lines = new ArrayList<>(ROWS.size());
        add(lines, PLAYTIME, time(demo ? 3_665_000 : playtime));
        add(lines, NEXUS, time(demo ? 600_000 : nexus));
        add(lines, DUNGEONS, time(demo ? 1_500_000 : dungeons));
        add(lines, REALM, time(demo ? 1_565_000 : realm));
        add(lines, FAME, fame(demo ? 15420 : fameGained));
        int example = 1;
        for (LifetimeStatsHud.Row r : dropRowDefs()) {
            String label = dropLabel(r);
            if (!dropRows.contains(label)) continue;
            int n = bags.getOrDefault(r.group(), 0);
            Line line = new Line(label, Integer.toString(demo ? example++ * 2 : n), r.rgb(), 0, List.of(), r.icon());
            if (r.shiny()) line = line.styledRuns(ShinyColors.runs(label, 0), List.of());
            lines.add(line);
        }
        return playtime > 0 || preview ? lines : List.of();
    }

    private String fame(int v) {
        return shortFame.get() && v >= 10_000 ? Numbers.suffixed(v, false) : String.format("%,d", v);
    }

    private void add(List<Line> lines, String label, String value) {
        if (!hidden.contains(label)) lines.add(new Line(label, value));
    }

    private String time(long ms) {
        long s = ms / 1000, h = s / 3600, m = s / 60 % 60, sec = s % 60;
        if (format.is("01:02:03")) return h > 0 ? String.format("%02d:%02d:%02d", h, m, sec) : String.format("%02d:%02d", m, sec);
        return h > 0 ? h + "h " + m + "m " + sec + "s" : m > 0 ? m + "m " + sec + "s" : sec + "s";
    }
}
