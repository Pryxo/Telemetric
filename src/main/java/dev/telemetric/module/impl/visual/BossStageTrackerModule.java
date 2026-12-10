package dev.telemetric.module.impl.visual;

import com.google.gson.JsonObject;
import dev.telemetric.Telemetric;
import dev.telemetric.data.CalloutTable;
import dev.telemetric.data.Names;
import dev.telemetric.data.TelosData;
import dev.telemetric.module.impl.combat.BossPhases;
import dev.telemetric.game.BossBarAdapter;
import dev.telemetric.game.BossStageAdapter;
import dev.telemetric.game.BossStageAdapter.Kind;
import dev.telemetric.game.BossStageAdapter.Stage;
import dev.telemetric.game.EntityPreviewAdapter;
import dev.telemetric.game.WorldLabelAdapter;
import dev.telemetric.hud.Numbers;
import dev.telemetric.input.InputUtil;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.module.impl.hud.DamageColors;
import dev.telemetric.module.impl.hud.DpsMeterHud;
import dev.telemetric.setting.Setting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorRamp;
import dev.telemetric.setting.impl.ColorSetting;
import dev.telemetric.setting.impl.GroupSetting;
import dev.telemetric.setting.impl.GroupToggleSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.setting.impl.TextSetting;
import dev.telemetric.ui.clickgui.window.PlayerPreview;
import dev.telemetric.ui.clickgui.window.SettingsPreview;
import dev.telemetric.ui.framework.GuiContext;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.render.BadgeText;
import dev.telemetric.ui.render.ColorUtil;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.Theme;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Floating badge under each boss showing its stage (Immune / Shielded / Vulnerable), plus optional Health and DPS lines.
 * The stage comes from {@link BossStageAdapter}, the label is drawn by {@link WorldLabelAdapter}. DPS only shows on the
 * nearest boss.
 */
public final class BossStageTrackerModule extends Module {

    static final String REST_HP = "Rest HP", PERCENT_HP = "% HP", CURRENT_MAX = "Current / Max";
    private static final String[] STYLES = {"Pill", "Ribbon", "Text"};
    private static final String LINK_NONE = "None", LINK_ABOVE = "Above", LINK_BELOW = "Below",
            LINK_BESIDE = "Beside";

    /** The look settings one label line has: a section of its own in the Settings window. */
    private final class LineStyle {
        final Setting<?> head; // the line's movable setting
        final ModeSetting link; // None / Above / Below: use that neighbour's look + share its background
        final TextSetting text; // "<value>" template, null for the stage line
        final ModeSetting style;
        final BooleanSetting compact; // stage line only, else null
        final BooleanSetting bold, underline, shadow, outline;
        final NumberSetting size, opacity;
        // Text style only: the HUD elements' background panel behind the line
        final BooleanSetting background, accentBar, bgThemeColors;
        final NumberSetting bgOpacity, bgPadding;
        final ColorSetting bgColor, accentColor;

        LineStyle(Setting<?> head, GroupSetting g, String what, String prefix, String styleKey, String compactKey,
                  String boldKey, String underlineKey, String shadowKey, String outlineKey, String sizeKey,
                  double defaultSize, String defaultText) {
            this.head = head;
            link = add(g.child(new ModeSetting(prefix + " Link",
                    "Above / Below: use that line's look settings and share one background with it (no gap). "
                            + "Beside: sit to the right of the line above, in the same row (keeps its own look)",
                    LINK_NONE, LINK_NONE, LINK_ABOVE, LINK_BELOW, LINK_BESIDE).withLabel("Link")));
            text = defaultText == null ? null : add(g.child(new TextSetting(prefix + " Text",
                    "What the line shows: <value> is the number, anywhere in the text (e.g. \"Max <value>\"). Empty = default",
                    defaultText, 48).withLabel("Text")));
            style = add(g.child(new ModeSetting(styleKey, what + ": Pill / Ribbon = badge font, Text = plain Minecraft text",
                    "Pill", STYLES).withLabel("Style").visibleWhen(this::unlinked)));
            compact = compactKey == null ? null : add(g.child(new BooleanSetting(compactKey,
                    "Badge styles: a small blank badge in the stage colour instead of the word", false)
                    .visibleWhen(() -> linked() || !style.is("Text"))));
            bold = add(g.child(new BooleanSetting(boldKey, what + " (Text style): bold", false)
                    .visibleWhen(() -> unlinked() && style.is("Text")).withLabel("Bold")));
            underline = add(g.child(new BooleanSetting(underlineKey, what + " (Text style): underlined", false)
                    .visibleWhen(() -> unlinked() && style.is("Text")).withLabel("Underline")));
            shadow = add(g.child(new BooleanSetting(shadowKey, what + ": drop shadow under the text", true)
                    .visibleWhen(() -> unlinked() && !outline().get()).withLabel("Shadow")));
            outline = add(g.child(new BooleanSetting(outlineKey, what + ": black outline around the text (instead of the shadow)",
                    false).withLabel("Outline").visibleWhen(this::unlinked)));
            size = add(g.child(new NumberSetting(sizeKey, what + ": height in blocks (or scroll over the line in the preview)",
                    defaultSize, 0.04, 1.0, 0.01).withLabel("Size").visibleWhen(this::unlinked)));
            opacity = add(g.child(new NumberSetting(prefix + " Opacity", what + ": opacity of the text", 100, 10, 100, 1)
                    .withSuffix("%").withLabel("Opacity").visibleWhen(this::unlinked)));
            background = add(g.child(new BooleanSetting(prefix + " Background",
                    what + " (Text style): a panel behind the text, like the HUD elements' background", false)
                    .visibleWhen(() -> unlinked() && plain()).withLabel("Background")));
            bgOpacity = add(g.child(new NumberSetting(prefix + " Bg Opacity", what + ": opacity of the background",
                    70, 0, 100, 1).withSuffix("%").visibleWhen(this::ownBg).withLabel("Bg Opacity")));
            bgPadding = add(g.child(new NumberSetting(prefix + " Bg Padding", what + ": room around the text, in text pixels",
                    3, 0, 8, 1).withSuffix("px").visibleWhen(this::ownBg).withLabel("Bg Padding")));
            accentBar = add(g.child(new BooleanSetting(prefix + " Accent Bar", what + ": thin accent edge on the left of the background",
                    false).visibleWhen(this::ownBg).withLabel("Accent Bar")));
            bgThemeColors = add(g.child(new BooleanSetting(prefix + " Bg Theme Colors",
                    "On: background and accent follow the Theme (like the HUD); off: your own colours", true)
                    .visibleWhen(this::ownBg).withLabel("Theme Colors")));
            bgColor = add(g.child(new ColorSetting(prefix + " Bg Color", what + ": background colour", 0xFF101014, false)
                    .visibleWhen(() -> ownBg() && !bgThemeColors.get()).withLabel("Bg Color")));
            accentColor = add(g.child(new ColorSetting(prefix + " Accent Color", what + ": accent bar colour", 0xFFFFFFFF, false)
                    .visibleWhen(() -> ownBg() && accentBar.get() && !bgThemeColors.get()).withLabel("Accent Color")));
        }

        private BooleanSetting outline() {
            return outline;
        }

        /** Linked to a neighbour that is shown: the look comes from that line. */
        boolean linked() {
            return link.is(LINK_ABOVE) ? hasLineNext(head, false) : link.is(LINK_BELOW) && hasLineNext(head, true);
        }

        boolean unlinked() {
            return !linked();
        }

        private boolean ownBg() {
            return unlinked() && hasBg();
        }

        /** {@code value} put into this line's Text ({@code <value>} = the number), or {@code fallback} when empty. */
        String fill(String fallback, String value) {
            String t = text == null ? "" : text.get();
            return t.isBlank() ? fallback : t.replace("<value>", value);
        }

        boolean plain() {
            return style.is("Text");
        }

        boolean hasBg() {
            return plain() && background.get();
        }

        /** {@code argb} with this line's text opacity applied. */
        int faded(int argb) {
            double a = ((argb >>> 24) == 0 ? 1 : (argb >>> 24) / 255.0) * opacity.get() / 100.0;
            return ColorUtil.fade(argb | 0xFF000000, Math.max(0.1, a));
        }

        /** The background ARGB (0 = none), the same colours and opacity rule as the HUD elements' panel. */
        int bgArgb() {
            if (!hasBg() || bgOpacity.get() <= 0) return 0;
            int c = bgThemeColors.get() ? Telemetric.get().theme().palette().panel() : bgColor.get();
            return ColorUtil.fade(c | 0xFF000000, bgOpacity.get() / 100.0 * opacity.get() / 100.0);
        }

        /** The panel's gradient (null = plain {@link #bgArgb}), with the same opacity rule. */
        ColorRamp bgRamp() {
            if (bgThemeColors.get() || !bgColor.isGradient()) return null;
            double a = bgOpacity.get() / 100.0 * opacity.get() / 100.0;
            return bgColor.map(c -> ColorUtil.fade(c | 0xFF000000, a));
        }

        ColorRamp accentRamp() {
            if (bgThemeColors.get() || !accentColor.isGradient()) return null;
            double a = opacity.get() / 100.0;
            return accentColor.map(c -> ColorUtil.fade(c | 0xFF000000, a));
        }

        int accentArgb() {
            if (!hasBg() || !accentBar.get()) return 0;
            int c = bgThemeColors.get() ? Telemetric.get().theme().palette().accent() : accentColor.get();
            return ColorUtil.fade(c | 0xFF000000, opacity.get() / 100.0);
        }

        /** Background padding in text pixels (0 without a background). */
        int pad() {
            return hasBg() ? bgPadding.get().intValue() : 0;
        }

        /** Copies every look setting from {@code o}. */
        void copyFrom(LineStyle o) {
            style.set(o.style.get());
            bold.set(o.bold.get());
            underline.set(o.underline.get());
            shadow.set(o.shadow.get());
            outline.set(o.outline.get());
            size.set(o.size.get());
        }

        BadgeText.Style font() {
            return switch (style.get()) {
                case "Ribbon" -> BadgeText.Style.RIBBON;
                case "Text" -> BadgeText.Style.PLAIN;
                default -> BadgeText.Style.PILL;
            };
        }
    }

    private final BooleanSetting stageLine = add(new BooleanSetting("Stage Label",
            "The Immune / Shielded / Vulnerable badge (drag to reorder the label lines)", true).movable());
    private final GroupToggleSetting healthLine = add(new GroupToggleSetting("Health",
            "Boss health on the label (drag to reorder; right-click for the format)", false).movable());
    private final ModeSetting healthFormat = add(healthLine.child(new ModeSetting("Health Format",
            "Rest HP: health left. % HP: health in percent. Current / Max: both numbers",
            REST_HP, REST_HP, PERCENT_HP, CURRENT_MAX).withLabel("Format").attachedTo(healthLine)));
    /** One movable label line per DPS stat; names are {@link DpsMeterHud}'s stat names. */
    private final BooleanSetting dpsLine = add(dpsStat(DpsMeterHud.DPS, "Damage per second"));
    private final BooleanSetting peakLine = add(dpsStat(DpsMeterHud.PEAK, "Highest DPS reached (resets as the DPS Meter's Peak Reset says)"));
    private final BooleanSetting maxHitLine = add(dpsStat(DpsMeterHud.MAX_HIT, "Highest single hit of the fight"));
    private final BooleanSetting lastHitLine = add(dpsStat(DpsMeterHud.LAST_HIT, "Most recent hit"));
    private final BooleanSetting totalLine = add(dpsStat(DpsMeterHud.TOTAL, "Total damage of the fight"));
    private final BooleanSetting hitsLine = add(dpsStat(DpsMeterHud.HITS, "Number of hits in the fight"));
    private final List<BooleanSetting> dpsLines = List.of(dpsLine, peakLine, maxHitLine, lastHitLine, totalLine, hitsLine);
    private final BooleanSetting hideDpsHud = add(new BooleanSetting("Hide DPS HUD",
            "Hide the DPS Meter HUD element while a boss is tracked here (the stats are on the label instead)", true)
            .visibleWhen(this::anyDpsLine));
    private final GroupToggleSetting tierColors = add(new GroupToggleSetting("Damage Colors",
            "Colour the Peak DPS / Max Hit / Last Hit lines by size (50, 100, 150, 200, 300, 400, 500, 700, shiny at 1k)."
                    + " Right-click for your own colours per tier", true).visibleWhen(this::anyDpsHitLine));
    private final DamageColors damageColors = new DamageColors(tierColors);
    { damageColors.children().forEach(this::add); }

    private final BooleanSetting showDamageable = add(new BooleanSetting("Show Vulnerable",
            "Also show the stage badge while the boss can be damaged", true));
    private final BooleanSetting colorBossBar = add(new BooleanSetting("Color Boss Bar",
            "Colour the boss's bar at the top of the screen in its current stage colour (Immune / Shielded / Vulnerable)",
            false));
    private final BooleanSetting cleanBossBar = add(new BooleanSetting("Clean Boss Bar",
            "Draw the coloured boss bar as a flat, solid bar instead of Minecraft's textured one", false)
            .visibleWhen(colorBossBar::get));
    private final BooleanSetting cleanPhaseMarkers = add(new BooleanSetting("Clean Bar Phase Markers",
            "Ticks on the clean boss bar where the boss's phases start (passed ones dimmer), like Custom Boss Bar",
            true).withLabel("Phase Markers").visibleWhen(() -> colorBossBar.get() && cleanBossBar.get()));
    private final BooleanSetting throughWalls = add(new BooleanSetting("Through Walls",
            "Label stays visible behind blocks", true));
    private final NumberSetting range = add(new NumberSetting("Range", "Track bosses up to this far away",
            48, 8, 128, 4).withSuffix(" blocks"));

    // each section shows only while its line is on
    private final GroupSetting stageGroup = add(new GroupSetting("Stage Label Style", "Look of the stage badge")
            .visibleWhen(stageLine::get));
    private final LineStyle stageStyle = new LineStyle(stageLine, stageGroup, "Stage badge", "Stage", "Label Style", "Compact",
            "Bold", "Underline", "Stage Shadow", "Stage Outline", "Label Size", 0.2, null);
    private final ColorSetting immuneColor = add(stageGroup.child(new ColorSetting("Immune Color",
            "Badge colour while immune", 0xFF1757A7, false)));
    private final ColorSetting shieldedColor = add(stageGroup.child(new ColorSetting("Shielded Color",
            "Badge colour while shielded", 0xFFA167E2, false)));
    private final ColorSetting damageableColor = add(stageGroup.child(new ColorSetting("Vulnerable Color",
            "Badge colour while the boss can be damaged", 0xFF5AD123, false)));

    private final GroupSetting healthGroup = add(new GroupSetting("Health Line Style", "Look of the Health line")
            .visibleWhen(healthLine::get));
    private final LineStyle healthStyle = new LineStyle(healthLine, healthGroup, "Health line", "Health", "Health Style", null,
            "Health Bold", "Health Underline", "Health Shadow", "Health Outline", "Health Size", 0.16, "<value>");
    private final ColorSetting healthColor = add(healthGroup.child(new ColorSetting("Health Color",
            "Colour of the Health line", 0xFFE5484D, false).withLabel("Color")));

    /** One DPS stat line's own section: look, colour and whether it uses its damage colour. */
    private record DpsLook(LineStyle style, ColorSetting color, BooleanSetting damageColors) {}

    /** DPS stat line → its own style section ("DPS Line Style", "Peak DPS Line Style", …). */
    /** The DPS stats whose value has a damage tier (the others are never damage-coloured). */
    private static final List<String> HIT_STATS = List.of(DpsMeterHud.PEAK, DpsMeterHud.MAX_HIT, DpsMeterHud.LAST_HIT);

    private final Map<BooleanSetting, DpsLook> dpsLooks = new HashMap<>();
    {
        for (BooleanSetting line : dpsLines) {
            String s = line.getName();
            GroupSetting g = add(new GroupSetting(s + " Line Style", "Look of the " + s + " line").visibleWhen(line::get));
            LineStyle look = new LineStyle(line, g, s + " line", s, s + " Style", null, s + " Bold", s + " Underline",
                    s + " Shadow", s + " Outline", s + " Size", 0.16, s + " <value>");
            ColorSetting color = add(g.child(new ColorSetting(s + " Color", "Colour of the " + s + " line", 0xFFF5A524,
                    false).withLabel("Color")));
            BooleanSetting damage = add(g.child(new BooleanSetting(s + " Damage Colors",
                    "Colour this line by hit size (the module's Damage Colors) instead of the colour above",
                    true).withLabel("Damage Colors").visibleWhen(() -> HIT_STATS.contains(s) && tierColors.get())));
            dpsLooks.put(line, new DpsLook(look, color, damage));
        }
    }

    private final GroupSetting positionGroup = add(new GroupSetting("Position", "Spacing and height of the label"));
    private final NumberSetting spacing = add(positionGroup.child(new NumberSetting("Line Spacing",
            "Gap between the lines, in line heights", 0.35, 0, 2, 0.05)));
    private final NumberSetting linkedSpacing = add(positionGroup.child(new NumberSetting("Linked Spacing",
            "Gap between linked lines (Link), in line heights", 0.15, 0, 2, 0.05)));
    private final NumberSetting offset = add(positionGroup.child(new NumberSetting("Height Offset",
            "Blocks above the ground under the boss (negative = into the floor)", 0.05, -1.0, 3.0, 0.05)));

    private final GroupSetting flashGroup = add(new GroupSetting("Update Flash",
            "Lines flash briefly when their text changes (like hearts when you take damage)"));
    private final ColorSetting flashColor = add(flashGroup.child(new ColorSetting("Flash Color",
            "Colour of the update flash", 0xFFFFFFFF, false)));
    private final NumberSetting flashTime = add(flashGroup.child(new NumberSetting("Flash Time",
            "How long the flash takes to fade", Durations.MICRO, 50, 600, 10).withSuffix("ms")));
    /** Line setting → its "Flash …" toggle (shown only while that line is on). */
    private final Map<Setting<?>, BooleanSetting> flashToggles = new HashMap<>();
    {
        flashToggle(stageLine, "Stage Label", false);
        flashToggle(healthLine, "Health", true);
        for (BooleanSetting l : dpsLines) flashToggle(l, l.getName(), true);
    }
    private final Map<String, String> flashLast = new HashMap<>();
    private final Map<String, Long> flashAt = new HashMap<>();

    private volatile List<Stage> stages = List.of();

    public BossStageTrackerModule() {
        super("Boss Stage Tracker", "Shows under each boss whether it is immune, shielded or vulnerable",
                Category.COMBAT);
        WorldLabelAdapter.addSource(this::labels);
    }

    @Override
    public void onTick() {
        stages = BossStageAdapter.scan(range.get());
        BossBarAdapter.setStageTints(colorBossBar.get() ? barTints(stages) : java.util.Map.of());
        boolean clean = colorBossBar.get() && cleanBossBar.get();
        BossBarAdapter.setCleanBar(clean);
        BossBarAdapter.setPhaseMarks(clean && cleanPhaseMarkers.get() ? phaseMarks() : java.util.Map.of(),
                Telemetric.get().theme().palette().panel());
        // flash state is keyed per boss entity, so forget it once no boss is tracked (it would grow all session)
        if (stages.isEmpty() && flashLast.size() > 32) {
            flashLast.clear();
            flashAt.clear();
        }
    }

    @Override
    protected void onDisable() {
        flashLast.clear();
        flashAt.clear();
        stages = List.of();
        BossBarAdapter.setStageTints(java.util.Map.of());
        BossBarAdapter.setCleanBar(false);
        BossBarAdapter.setPhaseMarks(java.util.Map.of(), 0);
    }

    /** Per showing boss bar (boss key): bar fractions where its later phases start (same ticks as Custom Boss Bar). */
    private static Map<String, float[]> phaseMarks() {
        List<BossPhases.Fight> fights = BossPhases.all();
        if (fights.isEmpty()) return Map.of();
        CalloutTable table = TelosData.CALLOUTS.get();
        Map<String, float[]> out = new HashMap<>();
        for (BossPhases.Fight f : fights) {
            List<CalloutTable.Stage> st = f.stages();
            float[] marks = new float[st.size()];
            int n = 0;
            for (int i = 1; i < st.size(); i++) {
                int from = st.get(i - 1).from();
                if (from > 0 && from < 100) marks[n++] = table.barFraction(f.boss(), from);
            }
            if (n > 0) out.put(Names.key(f.boss()), java.util.Arrays.copyOf(marks, n));
        }
        return out;
    }

    /**
     * Stage colour per boss bar: each stage colours only its own boss's bar (nearest stage wins for one boss). A stage
     * whose nameplate names no Boss.json boss falls back to the only showing boss bar no named stage has claimed.
     */
    private java.util.Map<String, Integer> barTints(List<Stage> list) {
        if (list.isEmpty()) return java.util.Map.of();
        java.util.Map<String, Integer> out = new java.util.HashMap<>();
        Stage unnamed = null;
        for (Stage s : list) { // sorted nearest first
            if (s.boss() != null) out.putIfAbsent(s.boss(), color(s.kind()).get() | 0xFF000000);
            else if (unnamed == null) unnamed = s;
        }
        if (unnamed != null) {
            List<String> free = new java.util.ArrayList<>(BossBarAdapter.knownBarBossKeys());
            free.removeAll(out.keySet());
            if (free.size() == 1) out.put(free.getFirst(), color(unnamed.kind()).get() | 0xFF000000);
        }
        return out;
    }

    private static BooleanSetting dpsStat(String stat, String what) {
        return new BooleanSetting(stat, what + " on the nearest boss's label (needs the DPS Meter on; drag to reorder)",
                false).movable();
    }

    private void flashToggle(BooleanSetting line, String name, boolean def) {
        flashToggles.put(line, add(flashGroup.child(new BooleanSetting("Flash " + name,
                name + " flashes when it changes", def).visibleWhen(line::get))));
    }

    /** {@code row}'s colour, blended toward the flash colour while that line of boss {@code key} is flashing. */
    private Row flashed(String key, Row row) {
        BooleanSetting on = flashToggles.get(row.head());
        if (on == null || !on.get()) return row;
        String k = key + "|" + row.head().getName();
        long now = System.nanoTime() / 1_000_000L;
        // colour too (a compact stage badge has no text); a gradient counts by its setting, not its moving colour
        String shown = row.text() + "#" + (row.color().isUniform() ? row.color().at(0) : System.identityHashCode(row.color()));
        String old = flashLast.put(k, shown);
        if (old != null && !old.equals(shown)) flashAt.put(k, now);
        Long at = flashAt.get(k);
        int dur = Durations.scaled(flashTime.get().intValue());
        if (at == null || dur <= 0 || now - at >= dur) return row;
        double f = 1 - (now - at) / (double) dur;
        int flash = flashColor.get();
        return new Row(row.text(), row.look(), row.color().map(c -> ColorUtil.lerp(c, flash, f)), row.head(), row.group());
    }

    /** A label line (stage, health or DPS stat) that is switched on. */
    private boolean lineOn(Setting<?> s) {
        if (s == stageLine) return stageLine.get();
        if (s == healthLine) return healthLine.get();
        return s instanceof BooleanSetting b && dpsLines.contains(b) && b.get();
    }

    /** True when a switched-on label line comes before ({@code below} false) or after {@code head} in the user's order. */
    private boolean hasLineNext(Setting<?> head, boolean below) {
        boolean past = false;
        for (Setting<?> s : getSettingOrder()) {
            if (s == head) {
                if (!below) return false;
                past = true;
            } else if (lineOn(s) && (past || !below)) {
                return true;
            }
        }
        return false;
    }

    private boolean anyDpsLine() {
        for (BooleanSetting l : dpsLines) if (l.get()) return true;
        return false;
    }

    /** True while a line that can take a damage colour (Peak DPS / Max Hit / Last Hit) is on. */
    private boolean anyDpsHitLine() {
        return peakLine.get() || maxHitLine.get() || lastHitLine.get();
    }

    /** True while the DPS Meter HUD element should hide: a boss is tracked and its label carries DPS stats. */
    public boolean hidesDpsHud() {
        return isEnabled() && anyDpsLine() && hideDpsHud.get() && !stages.isEmpty();
    }

    /**
     * One label line before it's stacked: text, the look it uses (the line above's when linked), its colour, the movable
     * setting it belongs to, and its link group (linked lines share one; they stack tight and share one background).
     */
    /** One label line; {@code color} is its setting (a gradient runs across the line) or a fixed colour. */
    private record Row(String text, LineStyle look, ColorRamp color, Setting<?> head, int group) {}

    private List<WorldLabelAdapter.Label> labels(float partialTick) {
        List<Stage> current = stages;
        if (!isEnabled() || current.isEmpty()) return List.of();
        Map<String, DpsMeterHud.Row> dps = anyDpsLine()
                ? Telemetric.get().modules().get(DpsMeterHud.class).allStatRows() : Map.of();

        List<WorldLabelAdapter.Label> out = new ArrayList<>();
        for (int i = 0; i < current.size(); i++) {
            Stage s = current.get(i);
            double[] xz = BossStageAdapter.position(s.entityId(), partialTick);
            if (xz == null) continue;
            // DPS is global, so it only goes on the nearest boss
            List<Row> rows = rows(s.kind(), healthLine.get() ? healthText(s) : null, i == 0 ? dps : Map.of(), "boss" + s.entityId());
            out.addAll(stack(rows, xz[0], s.groundY() + offset.get(), xz[1], throughWalls.get(), (i + 1) * 1000));
        }
        return out;
    }

    /** The label lines in the user's order. {@code hp} null = no Health line. */
    private List<Row> rows(Kind kind, String hp, Map<String, DpsMeterHud.Row> dps, String key) {
        List<Row> rows = new ArrayList<>();
        for (Setting<?> line : getSettingOrder()) {
            if (line == stageLine && stageLine.get()) {
                if (kind == Kind.DAMAGEABLE && !showDamageable.get()) continue;
                rows.add(new Row(name(kind), stageStyle, color(kind), stageLine, 0));
            } else if (line == healthLine && healthLine.get()) {
                if (hp != null) rows.add(new Row(healthStyle.fill(hp, hp), healthStyle, healthColor, healthLine, 0));
            } else if (line instanceof BooleanSetting b && b.get() && dpsLines.contains(b)) {
                DpsMeterHud.Row r = dps.get(b.getName());
                if (r == null) continue;
                DpsLook look = dpsLooks.get(b);
                ColorRamp tier = look.damageColors().get() ? damageColors.ramp(damageColors.tier(r.tier())) : null;
                ColorRamp color = tier != null ? tier : look.color();
                rows.add(new Row(look.style().fill(r.label() + " " + r.value(), r.value()), look.style(), color, b, 0));
            }
        }
        link(rows);
        rows.replaceAll(row -> flashed(key, row));
        return rows;
    }

    /**
     * Groups the rows (each still carrying its own look): row i and i+1 are linked when the upper one says Below or the
     * lower one says Above. Every row of a group then uses the look of its first unlinked (None) row, else the top one's.
     * A compact stage badge loses its word once its look is known.
     */
    private void link(List<Row> rows) {
        int group = 0;
        for (int i = 0; i < rows.size(); i++) {
            boolean joined = i > 0 && !rows.get(i).look().link.is(LINK_BESIDE)
                    && (rows.get(i - 1).look().link.is(LINK_BELOW) || rows.get(i).look().link.is(LINK_ABOVE));
            if (!joined) group++;
            Row r = rows.get(i);
            rows.set(i, new Row(r.text(), r.look(), r.color(), r.head(), group));
        }
        for (int i = 0; i < rows.size(); ) {
            int end = i;
            while (end + 1 < rows.size() && rows.get(end + 1).group() == rows.get(i).group()) end++;
            LineStyle look = rows.get(i).look();
            for (int j = i; j <= end; j++) {
                if (rows.get(j).look().link.is(LINK_NONE)) {
                    look = rows.get(j).look();
                    break;
                }
            }
            for (int j = i; j <= end; j++) {
                Row r = rows.get(j);
                boolean blank = r.head() == stageLine && stageStyle.compact.get() && look.font() != BadgeText.Style.PLAIN;
                rows.set(j, new Row(blank ? "" : r.text(), look, r.color(), r.head(), r.group()));
            }
            i = end + 1;
        }
    }

    /**
     * Stacks the rows bottom-up from {@code y}. A row's background padding takes extra room so panels don't overlap;
     * linked rows sit {@link #linkedSpacing} apart and share one background (group {@code groupBase} + row group).
     */
    private List<WorldLabelAdapter.Label> stack(List<Row> rows, double x, double y, double z, boolean walls, int groupBase) {
        // visual lines top-down: a row whose own Link is Beside joins the line of the row above it
        List<int[]> lines = new ArrayList<>();
        for (int r = 0; r < rows.size(); r++) {
            LineStyle own = ownLook(rows.get(r).head());
            if (r > 0 && own != null && own.link.is(LINK_BESIDE)) {
                int[] prev = lines.getLast();
                prev[1] = r;
            } else {
                lines.add(new int[] {r, r});
            }
        }
        List<WorldLabelAdapter.Label> out = new ArrayList<>(rows.size());
        for (int li = lines.size() - 1; li >= 0; li--) {
            int first = lines.get(li)[0], last = lines.get(li)[1];
            boolean single = first == last;
            Row head = rows.get(first);
            // vertical background sharing only between single-row lines
            boolean linkBelow = single && li + 1 < lines.size() && lines.get(li + 1)[0] == lines.get(li + 1)[1]
                    && rows.get(first + 1).group() == head.group();
            boolean linkAbove = single && li > 0 && lines.get(li - 1)[0] == lines.get(li - 1)[1]
                    && rows.get(first - 1).group() == head.group();
            double size = 0, padBlocks = 0;
            for (int r = first; r <= last; r++) {
                LineStyle l = rows.get(r).look();
                size = Math.max(size, l.size.get());
                padBlocks = Math.max(padBlocks, l.pad() * l.size.get() / 8.0);
            }
            if (!linkBelow) y += padBlocks;
            List<WorldLabelAdapter.Label> line = new ArrayList<>();
            for (int r = first; r <= last; r++) line.add(label(rows.get(r), x, y, z, walls));
            if (!single) {
                double gap = 2 * padBlocks + size * 0.3, total = gap * (line.size() - 1);
                double[] w = new double[line.size()];
                for (int j = 0; j < w.length; j++) total += w[j] = WorldLabelAdapter.widthBlocks(line.get(j));
                double at = -total / 2;
                for (int j = 0; j < w.length; j++) {
                    line.set(j, line.get(j).aligned(at + w[j] / 2, 0.5f));
                    at += w[j] + gap;
                }
            }
            for (int j = line.size() - 1; j >= 0; j--) {
                WorldLabelAdapter.Label label = line.get(j);
                out.add(linkBelow || linkAbove ? label.inBgGroup(groupBase + head.group()) : label);
            }
            y += linkAbove ? size * (1 + linkedSpacing.get()) : size * (1 + spacing.get()) + padBlocks;
        }
        return out;
    }

    private WorldLabelAdapter.Label label(Row row, double x, double y, double z, boolean walls) {
        LineStyle l = row.look();
        boolean plain = l.font() == BadgeText.Style.PLAIN;
        return new WorldLabelAdapter.Label(x, y, z, row.text(), l.font(), l.size.get(),
                l.faded(row.color().at(0)), walls, l.shadow.get(), plain && l.bold.get(), plain && l.underline.get())
                .look(l.shadow.get(), l.outline.get())
                .withBackground(l.bgArgb(), l.accentArgb(), l.pad())
                .withRamps(new WorldLabelAdapter.Ramps(row.color().map(l::faded), l.bgRamp(), l.accentRamp()));
    }

    /** The line's own look settings (before linking), or null. */
    private LineStyle ownLook(Setting<?> head) {
        for (LineStyle s : allStyles()) if (s.head == head) return s;
        return null;
    }

    /** Copies the old shared "DPS …" look into the per-stat lines. */
    @Override
    public void fromJson(JsonObject json) {
        super.fromJson(json);
        if (!json.has("settings") || !json.get("settings").isJsonObject()) return;
        JsonObject values = json.getAsJsonObject("settings");
        // "<prefix> Link" was an on/off "Link Above" toggle
        for (LineStyle l : allStyles()) {
            String k = l.link.getName();
            if (values.has(k) && values.get(k).isJsonPrimitive() && values.get(k).getAsJsonPrimitive().isBoolean()) {
                l.link.set(values.get(k).getAsBoolean() ? LINK_ABOVE : LINK_NONE);
            }
        }
        DpsLook first = dpsLooks.get(dpsLine);
        if (!values.has(DpsMeterHud.DPS + " Style")) return;
        for (BooleanSetting line : dpsLines) {
            if (line == dpsLine || values.has(line.getName() + " Style")) continue;
            DpsLook d = dpsLooks.get(line);
            d.style().copyFrom(first.style());
            d.color().copyFrom(first.color());
            d.damageColors().set(first.damageColors().get());
        }
    }

    private List<LineStyle> allStyles() {
        List<LineStyle> out = new ArrayList<>(List.of(stageStyle, healthStyle));
        for (BooleanSetting l : dpsLines) out.add(dpsLooks.get(l).style());
        return out;
    }

    /** The Health line in the chosen format, or null when the boss's health isn't known. */
    private String healthText(Stage s) {
        boolean numbers = s.hasHp();
        if (healthFormat.is(PERCENT_HP) || !numbers) {
            return s.percent() < 0 ? null : String.format(Locale.ROOT, "%.0f%%", s.percent());
        }
        if (healthFormat.is(CURRENT_MAX)) return compact(s.hp()) + "/" + compact(s.maxHp());
        return compact(s.hp()) + " HP";
    }

    /** "950", "12.3k", "1.25M" (no thousands commas: the badge fonts don't have them). */
    static String compact(double v) {
        return v >= 1e4 ? Numbers.suffixed(v, true) : String.format(Locale.ROOT, "%.0f", v);
    }

    private static String name(Kind kind) {
        return switch (kind) {
            case IMMUNE -> "Immune";
            case SHIELDED -> "Shielded";
            case DAMAGEABLE -> "Vulnerable";
        };
    }

    private ColorSetting color(Kind kind) {
        return switch (kind) {
            case IMMUNE -> immuneColor;
            case SHIELDED -> shieldedColor;
            case DAMAGEABLE -> damageableColor;
        };
    }


    @Override
    public SettingsPreview createPreview() {
        // framed like the player previews (a player-tall subject), so the label keeps its real size next to the blocks
        return PlayerPreview.withoutModel(EntityPreviewAdapter.playerHeight(), new PreviewLabel());
    }

    /**
     * The label as it would stand under a boss, with sample values. Drag a line to reorder; Shift-drag a line, or drag
     * the stem / ground ring, to set the Height Offset (a lone line always does). Click the badge to cycle stages.
     */
    private final class PreviewLabel implements PlayerPreview.Layer {
        private static final double MAX_HP = 13_100_000, HP = 8_420_000;
        private Kind sample = Kind.IMMUNE;
        private final List<double[]> rects = new ArrayList<>(); // GUI {x0, y0, x1, y1} per drawn line
        private final List<Setting<?>> heads = new ArrayList<>(); // the label line (movable setting) per drawn line
        private final List<LineStyle> looks = new ArrayList<>(); // the look each drawn line uses (linked = the line above's)
        private double[] ground = {0, 0}, stemTop = {0, 0};
        private double groundR;
        private boolean held, reordering;
        private Setting<?> heldHead;
        private boolean heldStage;
        private double acc, movedPx, heldY;

        private String sampleHp() {
            if (!healthLine.get()) return null;
            if (healthFormat.is(PERCENT_HP)) return String.format(Locale.ROOT, "%.0f%%", HP / MAX_HP * 100);
            if (healthFormat.is(CURRENT_MAX)) return compact(HP) + "/" + compact(MAX_HP);
            return compact(HP) + " HP";
        }

        private Map<String, DpsMeterHud.Row> sampleDps() {
            if (!anyDpsLine()) return Map.of();
            Map<String, DpsMeterHud.Row> live = Telemetric.get().modules().get(DpsMeterHud.class).allStatRows();
            if (!live.isEmpty()) return live;
            // hit values spread over the damage tiers so the Damage Colors show in the preview
            return Map.of(
                    DpsMeterHud.DPS, new DpsMeterHud.Row(DpsMeterHud.DPS, "512"),
                    DpsMeterHud.PEAK, new DpsMeterHud.Row(DpsMeterHud.PEAK, "1,240", DamageColors.tierOf(1240)),
                    DpsMeterHud.MAX_HIT, new DpsMeterHud.Row(DpsMeterHud.MAX_HIT, "640", DamageColors.tierOf(640)),
                    DpsMeterHud.LAST_HIT, new DpsMeterHud.Row(DpsMeterHud.LAST_HIT, "230", DamageColors.tierOf(230)),
                    DpsMeterHud.TOTAL, new DpsMeterHud.Row(DpsMeterHud.TOTAL, "18,352"),
                    DpsMeterHud.HITS, new DpsMeterHud.Row(DpsMeterHud.HITS, "57"));
        }

        private int stageIndex = -1; // index of the stage badge in the last labels(), or -1

        /** The label lines bottom first (as stacked), filling {@link #heads} and {@link #stageIndex} to match. */
        private List<WorldLabelAdapter.Label> labels() {
            if (sample == Kind.DAMAGEABLE && !showDamageable.get()) sample = Kind.IMMUNE;
            List<Row> rows = rows(sample, sampleHp(), sampleDps(), "preview");
            stageIndex = -1;
            heads.clear();
            looks.clear();
            for (int i = rows.size() - 1; i >= 0; i--) {
                if (rows.get(i).head() == stageLine) stageIndex = rows.size() - 1 - i;
                heads.add(rows.get(i).head());
                looks.add(rows.get(i).look());
            }
            return stack(rows, 0, offset.get(), 0, true, 1000);
        }

        /** The label lines shown, top to bottom, each once. */
        private List<Setting<?>> shownHeads() {
            List<Setting<?>> out = new ArrayList<>();
            for (int i = heads.size() - 1; i >= 0; i--) if (!out.contains(heads.get(i))) out.add(heads.get(i));
            return out;
        }

        /** The GUI y centre of all drawn lines of {@code head} (last frame), or NaN. */
        private double centreOf(Setting<?> head) {
            double sum = 0;
            int n = 0;
            for (int i = 0; i < rects.size() && i < heads.size(); i++) {
                if (heads.get(i) != head) continue;
                sum += (rects.get(i)[1] + rects.get(i)[3]) / 2;
                n++;
            }
            return n == 0 ? Double.NaN : sum / n;
        }

        @Override
        public double topRoom() {
            double h = Math.max(0, offset.get());
            for (WorldLabelAdapter.Label l : labels()) h = Math.max(h, l.y() + l.height());
            return h + 0.1;
        }

        @Override
        public String hint() {
            String move = shownHeads().size() > 1 ? "Drag a line: reorder · Shift-drag: height" : "Drag: height";
            move += " · Scroll a line: size";
            return stageLine.get() ? move + " · Click badge: stage" : move;
        }

        @Override
        public void render(Render2D r, GuiContext ctx, PlayerPreview.View v, int mouseX, int mouseY) {
            Theme p = ctx.palette();
            // the boss's ground spot: a small ring on the floor, and a stem up to the label
            boolean stemHot = !held && overStem(mouseX, mouseY);
            int ring = ColorUtil.fade(p.accent(), stemHot || (held && !reordering) ? 0.9 : 0.55);
            double[] prev = null;
            for (int i = 0; i <= 32; i++) {
                double a = i / 32.0 * Math.PI * 2;
                double[] pt = v.project(Math.cos(a) * 0.5, 0, Math.sin(a) * 0.5);
                if (prev != null) PlayerPreview.line(r, prev[0], prev[1], pt[0], pt[1], ring);
                prev = pt;
            }
            ground = v.project(0, 0, 0);
            groundR = Math.max(5, v.scale() * 0.5);
            r.rect((int) Math.round(ground[0]) - 1, (int) Math.round(ground[1]) - 1, 3, 3, ring);
            stemTop = v.project(0, Math.max(0, offset.get()), 0);
            if (offset.get() > 0.05) PlayerPreview.line(r, ground[0], ground[1], stemTop[0], stemTop[1], ColorUtil.fade(p.textMuted(), 0.35));

            rects.clear();
            List<WorldLabelAdapter.Label> labels = labels();
            if (labels.isEmpty()) {
                r.textCentered("All label lines are off", (int) Math.round(ground[0]), (int) Math.round(ground[1]) - 20, p.textDisabled());
                return;
            }
            int hot = held ? -1 : lineAt(mouseX, mouseY);
            Setting<?> hotHead = hot >= 0 && hot < heads.size() ? heads.get(hot) : null;
            for (int i = 0; i < labels.size(); i++) {
                WorldLabelAdapter.Label l = labels.get(i);
                double k = v.scale() * l.height() / 8.0; // GUI px per label px
                double[] a = v.project(0, l.y(), 0);
                int lw = r.worldLabelWidth(l);
                double left = a[0] + l.sideOffset() * v.scale() - lw * k * l.align(), top = a[1] - 8 * k;
                int pad = l.hasBackground() && l.bgGroup() == 0 ? l.bgPad() : 0;
                rects.add(new double[] {left - pad * k, top - pad * k, left + (lw + pad) * k, a[1] + pad * k});
                Setting<?> head = i < heads.size() ? heads.get(i) : null;
                boolean lit = held ? (!reordering || head == heldHead) : head == hotHead;
                if (lit) {
                    r.rect((int) Math.floor(left - pad * k) - 1, (int) Math.floor(top - pad * k) - 1,
                            (int) Math.ceil((lw + 2 * pad) * k) + 2, (int) Math.ceil((8 + 2 * pad) * k) + 2,
                            ColorUtil.fade(p.accent(), held ? 0.25 : 0.14));
                }
                r.pushTransform((float) left, (float) top, (float) k);
                try {
                    boolean member = l.bgGroup() != 0 && i > 0 && labels.get(i - 1).bgGroup() == l.bgGroup();
                    if (l.hasBackground() && !member) {
                        // the same panel the world draws (stepped 2 px corners, accent bar on the left)
                        int[] b = panel(r, labels, i, lw);
                        if (l.bgRamp() != null) r.fillRamp(b[0], b[1], b[2], b[3], 2, Render2D.CORNERS_ALL, l.bgRamp(), 1);
                        else r.roundedRect(b[0], b[1], b[2], b[3], 2, l.bg());
                        if ((l.accent() >>> 24) != 0 && b[3] > 4) {
                            if (l.accentRamp() != null) r.fillRampV(b[0], b[1] + 2, 1, b[3] - 4, l.accentRamp());
                            else r.rect(b[0], b[1] + 2, 1, b[3] - 4, l.accent());
                        }
                    }
                    if (l.outline()) {
                        WorldLabelAdapter.Label black = new WorldLabelAdapter.Label(0, 0, 0, l.text(), l.style(),
                                l.height(), l.argb() & 0xFF000000, true, false, l.bold(), l.underline());
                        for (int dx = -1; dx <= 1; dx++) {
                            for (int dy = -1; dy <= 1; dy++) if (dx != 0 || dy != 0) r.worldLabel(black, dx, dy);
                        }
                    }
                    r.worldLabel(l, 0, 0);
                } finally {
                    r.popTransform();
                }
            }
            if (hot >= 0) {
                boolean reorder = shownHeads().size() > 1;
                String what = reorder ? "Drag up / down: reorder the lines. Shift-drag: Height Offset ("
                        + offset.format() + ")" : "Drag up / down: Height Offset (" + offset.format() + ")";
                LineStyle look = hot < looks.size() ? looks.get(hot) : null;
                String size = look == null ? "" : ". Scroll: size (" + look.size.format() + ", Shift = bigger steps)";
                ctx.requestTooltip(this, what + size + (hot == stageIndex ? ". Click: next stage" : ""));
            } else if (stemHot) {
                ctx.requestTooltip(this, "Drag up / down: Height Offset (" + offset.format() + ")");
            }
        }

        /**
         * Label {@code i}'s background panel {x, y, w, h} in its own pixels (text at 0..lw, 0..8): just its padding, or
         * for a linked group the one panel over all its lines (widest text, lowest bottom to highest top).
         */
        private int[] panel(Render2D r, List<WorldLabelAdapter.Label> labels, int i, int lw) {
            WorldLabelAdapter.Label l = labels.get(i);
            int pad = l.bgPad();
            if (l.bgGroup() == 0) return new int[] {-pad, -pad, lw + 2 * pad, 8 + 2 * pad};
            double unit = l.height() / 8.0, bottom = l.y(), top = l.y() + l.height();
            int maxW = lw;
            for (int j = i; j < labels.size() && labels.get(j).bgGroup() == l.bgGroup(); j++) {
                WorldLabelAdapter.Label m = labels.get(j);
                maxW = Math.max(maxW, r.worldLabelWidth(m));
                bottom = Math.min(bottom, m.y());
                top = Math.max(top, m.y() + m.height());
            }
            int y0 = (int) Math.round(8 - (top - l.y()) / unit) - pad, y1 = (int) Math.round(8 + (l.y() - bottom) / unit) + pad;
            int x0 = (int) Math.round((lw - maxW) / 2.0) - pad;
            return new int[] {x0, y0, maxW + 2 * pad, y1 - y0};
        }

        private int lineAt(double mx, double my) {
            for (int i = 0; i < rects.size(); i++) {
                double[] b = rects.get(i);
                if (mx >= b[0] - 2 && mx < b[2] + 2 && my >= b[1] - 1 && my < b[3] + 1) return i;
            }
            return -1;
        }

        /** Over the ground ring or the stem up to the label. */
        private boolean overStem(double mx, double my) {
            double dx = mx - ground[0], dy = my - ground[1];
            if (Math.abs(dx) <= groundR && Math.abs(dy) <= Math.max(4, groundR * 0.4)) return true;
            double lo = Math.min(ground[1], stemTop[1]), hi = Math.max(ground[1], stemTop[1]);
            return Math.abs(mx - (ground[0] + stemTop[0]) / 2) <= 3 && my >= lo && my <= hi;
        }

        @Override
        public boolean grab(PlayerPreview.View v, double mouseX, double mouseY) {
            int i = lineAt(mouseX, mouseY);
            boolean stem = i < 0 && overStem(mouseX, mouseY);
            if (i < 0 && !stem) return false;
            held = true;
            heldStage = i >= 0 && i == stageIndex;
            heldHead = i >= 0 && i < heads.size() ? heads.get(i) : null;
            reordering = heldHead != null && !InputUtil.isShiftDown() && shownHeads().size() > 1;
            acc = offset.get();
            heldY = mouseY;
            movedPx = 0;
            return true;
        }

        @Override
        public void drag(PlayerPreview.View v, double dx, double dy) {
            movedPx += Math.abs(dx) + Math.abs(dy);
            if (!reordering) {
                acc = Math.clamp(acc - dy * v.blocksPerPixelUp(), offset.getMin(), offset.getMax());
                offset.set(acc);
                return;
            }
            heldY += dy;
            // swap with the neighbour line once the mouse passes its middle
            List<Setting<?>> shown = shownHeads();
            int j = shown.indexOf(heldHead);
            if (j < 0) return;
            List<Setting<?>> order = getSettingOrder();
            if (j > 0 && heldY < centreOf(shown.get(j - 1))) {
                moveSetting(heldHead, order.indexOf(shown.get(j - 1)));
            } else if (j < shown.size() - 1 && heldY > centreOf(shown.get(j + 1))) {
                moveSetting(heldHead, order.indexOf(shown.get(j + 1)));
            }
        }

        @Override
        public void release(PlayerPreview.View v) {
            if (held && heldStage && movedPx < 3) {
                sample = switch (sample) {
                    case IMMUNE -> Kind.SHIELDED;
                    case SHIELDED -> showDamageable.get() ? Kind.DAMAGEABLE : Kind.IMMUNE;
                    case DAMAGEABLE -> Kind.IMMUNE;
                };
            }
            held = false;
            reordering = false;
            heldHead = null;
        }

        /** Scroll over a line: resize that line (Shift: in bigger steps). Elsewhere the preview zooms. */
        @Override
        public boolean scroll(PlayerPreview.View v, double mouseX, double mouseY, double amount) {
            if (held) return false;
            int i = lineAt(mouseX, mouseY);
            LineStyle look = i >= 0 && i < looks.size() ? looks.get(i) : null;
            if (look == null || amount == 0) return false;
            double step = InputUtil.isShiftDown() ? 0.05 : 0.01;
            look.size.set(Math.clamp(look.size.get() + Math.signum(amount) * step, look.size.getMin(), look.size.getMax()));
            return true;
        }
    }
}
