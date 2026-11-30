package dev.telemetric.module.impl.hud;

import dev.telemetric.data.BossTable;
import dev.telemetric.data.TelosData;
import dev.telemetric.game.BossStageAdapter;
import dev.telemetric.game.BossStageAdapter.Kind;
import dev.telemetric.game.BossStageAdapter.Stage;
import dev.telemetric.game.DungeonAdapter;
import dev.telemetric.hud.LinesHudModule;
import dev.telemetric.hud.Numbers;
import dev.telemetric.module.Category;
import dev.telemetric.setting.Setting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorSetting;
import dev.telemetric.setting.impl.GroupSetting;
import dev.telemetric.setting.impl.GroupToggleSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.setting.impl.TextSetting;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * HUD element version of the Boss Stage Tracker: the stage (Immune / Shielded / Vulnerable), name, health and distance
 * of the bosses near you. Works on its own (scans with {@link BossStageAdapter} itself), so the world labels of
 * {@code BossStageTrackerModule} can stay off.
 * <p>
 * Every line is a movable group toggle (drag to reorder) with its own label, value template and colours. Templates
 * take placeholders: {@code {boss} {stage} {hp} {max} {percent} {distance}}.
 */
public final class BossStageHud extends LinesHudModule {

    private static final String NEAREST = "Nearest", ALL = "All in Range";
    private static final String PLACEHOLDERS = "Placeholders: {boss} {stage} {hp} {max} {percent} {distance}";

    private final NumberSetting range = add(new NumberSetting("Range",
            "How far away (blocks) a boss is still shown", 48, 8, 128, 1));
    private final ModeSetting bosses = add(new ModeSetting("Bosses",
            "Nearest: only the closest boss. All in Range: every boss, split by a divider", NEAREST, NEAREST, ALL));
    private final TextSetting titleText = add(new TextSetting("Title Text",
            "Title row text (empty = no title)", "Boss Stage", 32));
    private final BooleanSetting showVulnerable = add(new BooleanSetting("Show When Vulnerable",
            "Keep showing a boss while it can be damaged (off = only while immune or shielded)", true));

    private final HudLine nameLine = new HudLine("Boss Name", "Name of the boss", true, "Boss", "{boss}");
    private final HudLine stageLine = new HudLine("Stage", "Immune / Shielded / Vulnerable", true, "Stage", "{stage}");
    private final HudLine healthLine = new HudLine("Health", "Boss health (needs its HP plate for numbers)", true,
            "Health", "{hp}/{max} ({percent}%)");
    private final HudLine distanceLine = new HudLine("Distance", "Distance to the boss", false, "Distance", "{distance}m");
    private final List<HudLine> hudLines = List.of(nameLine, stageLine, healthLine, distanceLine);

    private final GroupSetting stageGroup = add(new GroupSetting("Stage Names & Colors",
            "Text and colour used for each stage in {stage}"));
    private final TextSetting immuneText = add(stageGroup.child(new TextSetting("Immune Text", "Text for {stage} while immune", "Immune", 24)));
    private final ColorSetting immuneColor = add(stageGroup.child(new ColorSetting("Immune Color", "Stage colour while immune", 0xFF1757A7, false)));
    private final TextSetting shieldedText = add(stageGroup.child(new TextSetting("Shielded Text", "Text for {stage} while shielded", "Shielded", 24)));
    private final ColorSetting shieldedColor = add(stageGroup.child(new ColorSetting("Shielded Color", "Stage colour while shielded", 0xFFA167E2, false)));
    private final TextSetting vulnerableText = add(stageGroup.child(new TextSetting("Vulnerable Text", "Text for {stage} while vulnerable", "Vulnerable", 24)));
    private final ColorSetting vulnerableColor = add(stageGroup.child(new ColorSetting("Vulnerable Color", "Stage colour while vulnerable", 0xFF5AD123, false)));

    private volatile List<Stage> stages = List.of();

    public BossStageHud() {
        super("Boss Stage HUD", "Stage, name, health and distance of nearby bosses as a HUD element",
                Category.COMBAT, 0.0, 0.55, false);
    }

    /** One customizable row: toggle (movable) with label, value template and colours as children. */
    private final class HudLine {
        final GroupToggleSetting on;
        final TextSetting label;
        final TextSetting value;
        final BooleanSetting stageColor;
        final BooleanSetting customColors;
        final ColorSetting labelColor;
        final ColorSetting valueColor;

        HudLine(String name, String desc, boolean def, String defLabel, String defValue) {
            on = add(new GroupToggleSetting(name, desc + " (drag to reorder; right-click to customize)", def).movable());
            label = add(on.child(new TextSetting(name + " Label", "Left text (empty = value only)", defLabel, 32)));
            value = add(on.child(new TextSetting(name + " Text", PLACEHOLDERS, defValue, 64)));
            stageColor = add(on.child(new BooleanSetting(name + " Stage Color",
                    "Colour the value with the current stage colour", name.equals("Stage"))));
            customColors = add(on.child(new BooleanSetting(name + " Custom Colors",
                    "Use the colours below instead of the HUD colours", false)));
            labelColor = add(on.child(new ColorSetting(name + " Label Color", "Label colour", 0xFFAAAAAA, false)
                    .visibleWhen(customColors::get)));
            valueColor = add(on.child(new ColorSetting(name + " Value Color", "Value colour", 0xFFFFFFFF, false)
                    .visibleWhen(customColors::get)));
        }
    }

    @Override
    public void onTick() {
        List<Stage> found = BossStageAdapter.scan(range.get());
        if (!showVulnerable.get()) found = found.stream().filter(s -> s.kind() != Kind.DAMAGEABLE).toList();
        stages = found;
    }

    @Override
    protected void onDisable() {
        stages = List.of();
    }

    @Override
    protected String title() {
        String t = titleText.get();
        return t == null || t.isBlank() ? null : t;
    }

    @Override
    protected List<Line> lines(boolean preview) {
        List<Stage> list = stages;
        if (list.isEmpty()) {
            if (!preview) return List.of();
            list = List.of(new Stage(-1, Kind.SHIELDED, 0, 0, 1_250_000, 4_000_000, 31.25, 144, null));
        } else {
            list = new ArrayList<>(list);
            list.sort((a, b) -> Double.compare(a.distanceSq(), b.distanceSq()));
            if (bosses.is(NEAREST)) list = list.subList(0, 1);
        }

        List<Line> rows = new ArrayList<>();
        for (Stage s : list) {
            if (!rows.isEmpty()) rows.add(Line.DIVIDER);
            int before = rows.size();
            for (Setting<?> setting : getSettingOrder()) {
                for (HudLine l : hudLines) {
                    if (l.on != setting || !l.on.get()) continue;
                    Line row = row(l, s, preview);
                    if (row != null) rows.add(row);
                }
            }
            if (rows.size() == before && !rows.isEmpty()) rows.removeLast(); // nothing for this boss: drop its divider
        }
        if (rows.isEmpty() && preview) rows.add(new Line("Stage", stageName(Kind.SHIELDED)));
        return rows;
    }

    private Line row(HudLine l, Stage s, boolean preview) {
        if (l == healthLine && s.percent() < 0 && !s.hasHp()) return null;
        if (l == nameLine && bossName(s, preview) == null) return null;
        String value = fill(l.value.get(), s, preview);
        String label = l.label.get() == null ? "" : l.label.get();
        int labelColor = l.customColors.get() ? l.labelColor.get() : 0;
        int valueColor = l.stageColor.get() ? stageColor(s.kind()) : l.customColors.get() ? l.valueColor.get() : 0;
        return new Line(label, value, labelColor, valueColor);
    }

    private String fill(String template, Stage s, boolean preview) {
        if (template == null) return "";
        String boss = bossName(s, preview);
        String hp = s.hasHp() ? compact(s.hp()) : "?";
        String max = s.hasHp() ? compact(s.maxHp()) : "?";
        String pct = s.percent() < 0 ? "?" : String.format(Locale.ROOT, "%.0f", s.percent());
        String dist = String.format(Locale.ROOT, "%.0f", Math.sqrt(Math.max(0, s.distanceSq())));
        return template
                .replace("{boss}", boss == null ? "Boss" : boss)
                .replace("{stage}", stageName(s.kind()))
                .replace("{hp}", hp)
                .replace("{max}", max)
                .replace("{percent}", pct)
                .replace("{distance}", dist);
    }

    /** Display name from Boss.json for the adapter's name key, or null when unknown. */
    private static String bossName(Stage s, boolean preview) {
        if (s.boss() == null) return preview ? "Voided Omnipotent" : null;
        for (BossTable.Boss b : TelosData.BOSSES.get().all()) {
            if (DungeonAdapter.normalizeName(b.name()).equals(s.boss())) return b.name();
        }
        return null;
    }

    private String stageName(Kind kind) {
        return switch (kind) {
            case IMMUNE -> immuneText.get();
            case SHIELDED -> shieldedText.get();
            case DAMAGEABLE -> vulnerableText.get();
        };
    }

    private int stageColor(Kind kind) {
        return switch (kind) {
            case IMMUNE -> immuneColor.get();
            case SHIELDED -> shieldedColor.get();
            case DAMAGEABLE -> vulnerableColor.get();
        };
    }

    private static String compact(double v) {
        return v >= 1e4 ? Numbers.suffixed(v, true) : String.format(Locale.ROOT, "%.0f", v);
    }
}
