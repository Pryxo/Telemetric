package dev.telemetric.module.impl.social;

import dev.telemetric.api.HeadStatusApi;
import dev.telemetric.api.HeadStatusCache;
import dev.telemetric.hud.ColorCycle;
import dev.telemetric.hud.StatusRankColors;
import dev.telemetric.api.PartyClient;
import dev.telemetric.data.TelosData;
import dev.telemetric.api.PartyClient.Member;
import dev.telemetric.api.PartyClient.Party;
import dev.telemetric.api.PartyClient.Status;
import dev.telemetric.dungeon.Point;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.game.PlayerHeadAdapter;
import dev.telemetric.game.ResourceAdapter;
import dev.telemetric.game.TelosCharacter;
import dev.telemetric.game.TelosServer;
import dev.telemetric.hud.HudColor;
import dev.telemetric.hud.HudIcon;
import dev.telemetric.hud.HudModule;
import dev.telemetric.hud.TextRun;
import dev.telemetric.module.Category;
import dev.telemetric.data.BossTable;
import dev.telemetric.module.impl.hud.DamageColors;
import dev.telemetric.module.impl.visual.BossTrackerModule;
import dev.telemetric.data.Names;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorRamp;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.Theme;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Your party, one row per member: head, class and mode icon (the mode glyph the member's own Tab list shows, glow
 * included), name (★ leader), HP and where they are: the distance in your realm, else their realm, or the dungeon's
 * name while they're in one. Every part can be turned off, names and locations can be cut to a length, and every
 * colour is in Colors. Drawn only while the Party module is on and you're in a party (placeholder rows in the editor).
 */
public final class PartyHud extends HudModule {

    private static final int ICON = 12, GAP = 3, ROW_GAP = 2;
    private static final String HP_FULL = "Current/Max", HP_PERCENT = "Percent", HP_CURRENT = "Current";
    private static final String LAYOUT_CLASSIC = "Classic", LAYOUT_COMPACT = "Compact";
    private static final String ICON_HEAD = "Player Head", ICON_CLASS = "Class Icon", ICON_BOTH = "Both",
            ICON_NONE = "None";
    private static final String LEADER_STAR = "Star", LEADER_BORDER = "Golden Border", LEADER_BOTH = "Both",
            LEADER_OFF = "Off";
    private static final int BADGE = 11, BAR_MIN_W = 60;

    private final PartyModule module;

    private final ModeSetting layout = add(new ModeSetting("Layout",
            "Classic: one line per member. Compact: big head, level | name with the location on the right, HP bar below",
            LAYOUT_COMPACT, LAYOUT_CLASSIC, LAYOUT_COMPACT));
    private final BooleanSetting showSelf = add(new BooleanSetting("Show Yourself", "Also list your own row", false));
    private final ModeSetting icon = add(new ModeSetting("Icon",
            "The icon on the left: the member's head, their class weapon (one tier per 30 levels: T1 = Lv 1–30, "
                    + "T2 = 31–60, …), or both (Compact: class badge on the head's corner)",
            ICON_BOTH, ICON_HEAD, ICON_CLASS, ICON_BOTH, ICON_NONE));
    private final BooleanSetting showMode = add(new BooleanSetting("Show Mode Icon",
            "Normal / seasonal / ironman / group icon, as their Tab list shows it (glow included)", true));
    private final BooleanSetting showNames = add(new BooleanSetting("Show Names", "The member's name", true));
    private final NumberSetting maxName = add(new NumberSetting("Max Name Length",
            "Longer names are cut (…)", 16, 3, 16, 1).visibleWhen(showNames::get));
    private final BooleanSetting showLevel = add(new BooleanSetting("Show Level", "The member's level, coloured per level range (50+, 100+, … — see Colors)", true));
    private final BooleanSetting showStatusTitle = add(new BooleanSetting("Show Status Title",
            "The member's equipped head status (same as the Nametag Status Title), in front of the location", true));
    private final ModeSetting leaderStyle = add(new ModeSetting("Leader Style",
            "How the leader is marked: ★ next to their name, a golden border around their icon, or both",
            LEADER_STAR, LEADER_STAR, LEADER_BORDER, LEADER_BOTH, LEADER_OFF));
    private final BooleanSetting summonBorder = add(new BooleanSetting("Summon Border",
            "A purple border around the icon of members with the summon permission", true));
    private final ModeSetting hpFormat = add(new ModeSetting("HP", "How HP is shown",
            HP_FULL, HP_FULL, HP_PERCENT, HP_CURRENT, "Off"));
    private final NumberSetting lowHp = add(new NumberSetting("Low HP", "Below this, HP uses the Low HP colour",
            30, 0, 100, 5).withSuffix("%").visibleWhen(() -> !hpFormat.is("Off")));
    private final BooleanSetting showLocation = add(new BooleanSetting("Show Location",
            "Their realm when it isn't yours, the dungeon they're in or the boss they're at", true));
    private final BooleanSetting showDistance = add(new BooleanSetting("Show Distance",
            "Blocks away when they're in your realm (needs their Share Coordinates)", true));
    private final NumberSetting maxLocation = add(new NumberSetting("Max Location Length",
            "Longer realm / dungeon / boss names are cut (…)", 20, 4, 32, 1).visibleWhen(showLocation::get));
    private final BooleanSetting locationIcons = add(new BooleanSetting("Boss Icons",
            "Show the boss icon instead of the realm boss / dungeon name (the dungeon's final boss); names without an icon stay text",
            true).visibleWhen(showLocation::get));

    private final HudColor titleColor, leaderColor, nameColor, offlineColor, hpColor, lowHpColor, realmColor,
            dungeonColor, bossColor, distanceColor, separatorColor, levelColor, hpBackColor, hpBorderColor,
            hpTextColor, statusTitleColor, leaderBorderColor, summonBorderColor;
    /** One colour per level tier (index tier - 1): 50+, 100+, … 1k+. */
    private final HudColor[] levelTierColors = new HudColor[DamageColors.TIERS];

    PartyHud(PartyModule module) {
        super("Party HUD", "Your party members with head, class, HP and location", Category.SOCIAL, 0.0, 0.35, true);
        this.module = module;
        addTitleSetting();
        addFrameSettings(true);
        titleColor = paletteColor("Title", "The \"Party (n/max)\" row", Theme::accent);
        leaderColor = hudColor("Leader Star", "The ★ in front of the leader", () -> 0xFFFFD54F);
        leaderBorderColor = hudColor("Leader Border", "The border around the leader's icon", () -> 0xFFFFC21A);
        summonBorderColor = hudColor("Summon Border", "The border around icons of members who can summon",
                () -> 0xFFB04CFF);
        nameColor = paletteColor("Name", "Member names", Theme::text);
        offlineColor = paletteColor("Offline", "Names and text of offline members", Theme::textDisabled);
        hpColor = hudColor("HP", "HP above the Low HP mark", () -> 0xFF55FF55);
        lowHpColor = hudColor("Low HP", "HP below the Low HP mark", () -> 0xFFFF5555);
        realmColor = paletteColor("Realm", "Another member's realm", Theme::textMuted);
        dungeonColor = hudColor("Dungeon", "The dungeon a member is in", () -> 0xFFFFAA00);
        bossColor = hudColor("Boss", "The realm boss a member is at", () -> 0xFF55BBFF);
        distanceColor = paletteColor("Distance", "Blocks away", Theme::textMuted);
        separatorColor = paletteColor("Separator", "The · between parts", Theme::textDisabled);
        levelColor = paletteColor("Level", "Levels below 50", Theme::textMuted);
        for (int t = 1; t <= DamageColors.TIERS; t++) {
            ColorRamp def = DamageColors.defaultRamp(t);
            String range = DamageColors.label(t);
            levelTierColors[t - 1] = hudColor("Level " + range, "Levels " + range + " (default: the damage scale)",
                    () -> def.at(0), () -> def);
        }
        statusTitleColor = hudColor("Status Title", "A member's equipped head status without a leaderboard position (ranked ones use the Nametag Status Theme)", () -> 0xFFD67CFF);
        hpBackColor = hudColor("HP Bar Background", "The empty part of the Compact HP bar", () -> 0x60000000);
        hpBorderColor = hudColor("HP Bar Border", "The frame around the Compact HP bar and head", () -> 0xA0000000);
        hpTextColor = paletteColor("HP Bar Text", "The HP text inside the Compact HP bar", Theme::text);
    }

    private boolean compact() {
        return layout.is(LAYOUT_COMPACT);
    }

    @Override
    public boolean isShown() {
        return isEnabled() && module.isEnabled();
    }

    @Override
    protected boolean drawsOwnFrame() {
        return false;
    }

    /** One part of a row: text in a colour, or an icon. */
    private record Part(String text, ColorRamp color, boolean offline, String headSkin, String classTex,
                        HudIcon glyph) {
        static Part text(String text, ColorRamp color, boolean offline) {
            return new Part(text, color, offline, null, null, null);
        }

        static Part icon(HudIcon icon) {
            return new Part(null, null, false, null, null, icon);
        }
    }

    /**
     * One member. Classic uses only {@code parts} (one line). Compact uses {@code head}/{@code cls} as the avatar,
     * {@code parts} as the left of the top line, {@code right} as its right end (location, leader star), {@code hp}
     * (0-1, or -1 = no bar) with {@code hpText} inside the bar, and {@code offline} in the bar's place.
     */
    private record Row(List<Part> parts, List<Part> right, double hp, boolean lowHp, String hpText, boolean offline,
                       Part head, Part cls, HudColor border) {
        Row(List<Part> parts, HudColor border) {
            this(parts, List.of(), -1, false, null, false, null, null, border);
        }
    }

    private boolean leaderStar() {
        return leaderStyle.is(LEADER_STAR) || leaderStyle.is(LEADER_BOTH);
    }

    /** Icon border: golden for the leader (Leader Style), purple for members with the summon permission, else null. */
    private HudColor border(boolean leader, boolean canSummon) {
        if (leader && (leaderStyle.is(LEADER_BORDER) || leaderStyle.is(LEADER_BOTH))) return leaderBorderColor;
        if (!leader && canSummon && summonBorder.get()) return summonBorderColor;
        return null;
    }

    private boolean showHead() {
        return icon.is(ICON_HEAD) || icon.is(ICON_BOTH);
    }

    private boolean showClassIcon() {
        return icon.is(ICON_CLASS) || icon.is(ICON_BOTH);
    }

    private String title() {
        Party p = PartyClient.party();
        return p == null ? "Party" : "Party (" + p.members().size() + "/" + p.maxSize() + ")";
    }

    private List<Row> rows(boolean preview) {
        Party p = PartyClient.party();
        if (p == null) return preview ? placeholder() : List.of();
        String me = PlayerAdapter.name();
        TelosServer here = TelosServer.current();
        Point pos = PlayerAdapter.feet(1f);
        Map<String, Status> statuses = PartyClient.statuses();
        List<Row> rows = new ArrayList<>(p.members().size());
        for (Member m : p.members()) {
            boolean self = m.name().equalsIgnoreCase(me);
            if (self && !showSelf.get()) continue;
            rows.add(row(m, m == p.leader(), statuses.get(m.uuid()), here, pos, self));
        }
        return rows;
    }

    private Row row(Member m, boolean leader, Status s, TelosServer here, Point pos, boolean self) {
        boolean off = !m.online();
        Part head = showHead() ? new Part(null, null, off, PlayerHeadAdapter.skin(m.uuid()), null, null) : null;
        Part cls = null, mode = null;
        if (s != null && showClassIcon() && s.classIndex() > 0) {
            String tex = TelosCharacter.weaponTexture(TelosCharacter.CLASSES.get(s.classIndex() - 1), s.level());
            if (tex != null && ResourceAdapter.exists(tex)) cls = new Part(null, null, off, null, tex, null);
        }
        if (s != null && showMode.get() && s.modeGlyph() != 0 && s.modeFont().startsWith("telos:")) {
            mode = new Part(null, null, off, null, null,
                    new HudIcon.Glyph(Character.toString(s.modeGlyph()), s.modeFont(),
                            dev.telemetric.api.ShinyOnly.isPlayer(String.valueOf(m.uuid()))));
        }
        int level = s != null && !off ? s.level() : 0;

        double frac = -1;
        String hpText = null;
        List<Part> loc = new ArrayList<>(3);
        if (!off && s != null) {
            if (!hpFormat.is("Off") && s.maxHp() > 0) {
                frac = Math.clamp((double) s.hp() / s.maxHp(), 0, 1);
                hpText = switch (hpFormat.get()) {
                    case HP_PERCENT -> Math.round(frac * 100) + "%";
                    case HP_CURRENT -> s.hp() + " HP";
                    default -> s.hp() + "/" + s.maxHp();
                };
            }
            if (!self) {
                boolean sameRealm = here != null && !s.realm().isEmpty() && here.realm().equalsIgnoreCase(s.realm());
                if (sameRealm && showDistance.get() && s.hasPos() && pos != null) {
                    double dx = s.x() + 0.5 - pos.x(), dy = s.y() - pos.y(), dz = s.z() + 0.5 - pos.z();
                    loc.add(Part.text(Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz)) + "m", distanceColor, false));
                }
                if (showLocation.get() && s.inDungeon() && !s.area().isEmpty()) {
                    loc.add(area(s.area(), dungeonIcon(s.area()), dungeonColor));
                } else if (showLocation.get() && s.atBoss() && !s.area().isEmpty()) {
                    loc.add(area(s.area(), TelosData.BOSSES.get().realm(s.area()), bossColor));
                    if (!sameRealm && !s.realm().isEmpty()) {
                        loc.add(Part.text(cut(s.realm(), maxLocation.getInt()), realmColor, false));
                    }
                } else if (showLocation.get() && !sameRealm && !s.realm().isEmpty()) {
                    loc.add(Part.text(cut(s.realm(), maxLocation.getInt()), realmColor, false));
                }
            }
        }
        if (!off && showStatusTitle.get()) {
            // HeadStatusCache batches unknown members into one /status-bulk request
            HeadStatusCache.get(m.uuid()).ifPresent(st -> loc.add(0, statusTitle(st)));
        }
        return assemble(off, leader, border(leader, m.can(PartyClient.PERM_SUMMON)), m.name(), head, cls, mode,
                level, frac, hpText, loc);
    }

    /** The boss's icon when Boss Icons is on and it has one, else the cut name. */
    private Part area(String name, BossTable.Boss boss, HudColor color) {
        HudIcon i = locationIcons.get() && boss != null ? BossTrackerModule.icon(boss) : null;
        return i != null ? Part.icon(i) : Part.text(cut(name, maxLocation.getInt()), color, false);
    }

    /** The last boss Boss.json lists for this dungeon (its final boss) that has an icon, or null. */
    private static BossTable.Boss dungeonIcon(String dungeon) {
        String key = Names.key(dungeon);
        BossTable.Boss found = null;
        for (BossTable.Boss b : TelosData.BOSSES.get().all()) {
            if (b.isDungeonBoss() && !b.icon().isEmpty() && Names.key(b.dungeon()).equals(key)) found = b;
        }
        return found;
    }

    /** "#3 Luna Kills" (rank only when the member has one). */
    private Part statusTitle(HeadStatusApi.HeadStatus st) {
        String name = TelosData.STATUS_ICONS.get().name(st.id());
        if (name == null) name = HeadStatusApi.statusName(st.id());
        String text = (st.position() > 0 ? "#" + st.position() + " " : "") + name;
        String shown = cut(text, maxLocation.getInt());
        return rankText(shown, st.position());
    }

    /** {@code text} in the Status Theme colours of leaderboard {@code position} (like the Nametag Status Title). */
    private Part rankText(String text, int position) {
        StatusRankColors.Tier tier = StatusRankColors.forPosition(position);
        if (tier == null) return Part.text(text, statusTitleColor, false);
        ColorCycle cycle = StatusRankColors.cycle(tier);
        int len = Math.max(1, text.length());
        ColorRamp ramp = t -> 0xFF000000 | cycle.rgbNow(Math.min(len - 1, (int) (t * len)));
        return Part.text(text, ramp, false);
    }

    /** Builds a row in the current layout from its pieces (shared by real rows and the editor placeholder). */
    private Row assemble(boolean off, boolean leader, HudColor border, String name, Part head, Part cls, Part mode, int level,
                         double frac, String hpText, List<Part> loc) {
        boolean low = frac >= 0 && frac * 100 < lowHp.get();
        List<Part> top = new ArrayList<>(8);
        if (!compact()) {
            if (head != null) top.add(head);
            if (cls != null) top.add(cls);
        }
        if (mode != null) top.add(mode);
        if (compact()) {
            boolean lvl = showLevel.get() && level > 0;
            if (lvl) top.add(levelPart(level, off));
            if (showNames.get()) {
                if (lvl) top.add(Part.text(" | ", separatorColor, off));
                top.add(Part.text(cut(name, maxName.getInt()), nameColor, off));
            }
            List<Part> right = new ArrayList<>(joined(loc, false, off));
            if (leader && leaderStar()) right.add(Part.text(right.isEmpty() ? "★" : " ★", leaderColor, off));
            return new Row(top, right, off ? -1 : frac, low, hpText, off, head, cls, border);
        }
        if (leader && leaderStar()) top.add(Part.text(showNames.get() ? "★ " : "★", leaderColor, off));
        if (showNames.get()) top.add(Part.text(cut(name, maxName.getInt()), nameColor, off));
        if (showLevel.get() && level > 0) {
            top.add(Part.text(top.isEmpty() ? "" : " ", levelColor, off));
            top.add(levelPart(level, off));
        }

        List<Part> info = new ArrayList<>(4);
        if (off) info.add(Part.text("offline", offlineColor, true));
        else {
            if (hpText != null) info.add(Part.text(hpText, low ? lowHpColor : hpColor, false));
            info.addAll(loc);
        }
        boolean hasText = top.stream().anyMatch(pt -> pt.text() != null);
        top.addAll(joined(info, hasText, off));
        return new Row(top, head != null || cls != null ? border : null);
    }

    /** The level number in the damage scale colour (50+ green, …), or the Level colour below 50. */
    private Part levelPart(int level, boolean off) {
        int tier = DamageColors.tierOf(level);
        ColorRamp c = tier <= 0 ? levelColor : levelTierColors[Math.min(tier, DamageColors.TIERS) - 1];
        return Part.text(Integer.toString(level), c, off);
    }

    /** {@code parts} with " · " between them (and a wider gap in front when {@code lead}). */
    private List<Part> joined(List<Part> parts, boolean lead, boolean off) {
        List<Part> out = new ArrayList<>(parts.size() * 2);
        for (int i = 0; i < parts.size(); i++) {
            boolean icon = parts.get(i).glyph() != null || (i > 0 && parts.get(i - 1).glyph() != null);
            if (i > 0 || lead) out.add(Part.text(i == 0 ? "  " : icon ? " " : " · ", separatorColor, off));
            out.add(parts.get(i));
        }
        return out;
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, Math.max(1, max - 1)) + "…";
    }

    private List<Row> placeholder() {
        Part head = showHead() || icon.is(ICON_CLASS) ? new Part(null, null, false, null, null, null) : null;
        return List.of(
                assemble(false, true, border(true, true), "Leader", head, null, null, 64, 1840 / 2100.0, "1840/2100",
                        List.of(rankText("#3 Luna Kills", 3),
                                Part.text("24m", distanceColor, false),
                                area("Astaroth", TelosData.BOSSES.get().realm("Astaroth"), bossColor))),
                assemble(false, false, border(false, true), "Member", head, null, null, 37, 310 / 1500.0, "310/1500",
                        List.of(area("Goblin Lair", dungeonIcon("Goblin Lair"), dungeonColor))));
    }

    // ---- layout ----

    private int partWidth(Render2D r, Part p) {
        if (p.text() != null) return r.textWidth(p.text());
        if (p.glyph() != null) return switch (p.glyph()) {
            case HudIcon.Glyph g -> r.runsWidth(List.of(new TextRun(g.text(), 0, g.font()))) + 2;
            case HudIcon.Texture t -> iconSize(r) + 1;
            case HudIcon.Item i -> iconSize(r) + 1;
        };
        return ICON + 2;
    }

    /** Boss / dungeon icons: 1.5× the font height. */
    private static int iconSize(Render2D r) {
        return Math.round(r.fontHeight() * 1.5f);
    }

    private int lineWidth(Render2D r, List<Part> parts) {
        int w = 0;
        for (Part p : parts) w += partWidth(r, p);
        return w;
    }

    private int rowWidth(Render2D r, Row row) {
        if (!compact()) return lineWidth(r, row.parts());
        return avatarWidth(r, row) + textBlockWidth(r, row);
    }

    private int rowHeight(Render2D r, Row row) {
        if (!compact()) return Math.max(iconSize(r), ICON);
        // every compact row has the same height: top line + bar (or "offline") below
        return r.fontHeight() + 2 + barHeight(r);
    }

    /** Compact: the HP bar fits its text inside (1 px above and below). */
    private int barHeight(Render2D r) {
        return r.fontHeight() + 1;
    }

    /** Compact: width of the head (or lone class icon) plus its gap. */
    private int avatarWidth(Render2D r, Row row) {
        return row.head() != null || row.cls() != null ? rowHeight(r, row) + GAP : 0;
    }

    /** Compact: width of the top line (left + right with a gap) / HP bar column. */
    private int textBlockWidth(Render2D r, Row row) {
        int w = lineWidth(r, row.parts());
        if (!row.right().isEmpty()) w += GAP * 2 + lineWidth(r, row.right());
        if (row.offline()) w = Math.max(w, r.textWidth("offline"));
        if (row.hp() >= 0) w = Math.max(w, Math.max(BAR_MIN_W, row.hpText() == null ? 0 : r.textWidth(row.hpText()) + 8));
        return w;
    }

    private boolean titled() {
        return showTitle();
    }

    @Override
    public int contentWidth(Render2D r, boolean preview) {
        List<Row> rows = rows(preview);
        if (rows.isEmpty() && !preview) return 0;
        int w = titled() ? r.textWidth(title()) : 0;
        for (Row row : rows) w = Math.max(w, rowWidth(r, row));
        return w;
    }

    @Override
    public int contentHeight(Render2D r, boolean preview) {
        List<Row> rows = rows(preview);
        if (rows.isEmpty() && !preview) return 0;
        int h = titled() ? r.fontHeight() + GAP : 0;
        int gap = compact() ? ROW_GAP + 1 : ROW_GAP;
        for (Row row : rows) h += rowHeight(r, row) + gap;
        return h - (rows.isEmpty() ? 0 : gap);
    }

    @Override
    public boolean hasData() {
        return PartyClient.party() != null;
    }

    @Override
    public void draw(Render2D r, boolean preview, boolean alignRight) {
        List<Row> rows = rows(preview);
        if (rows.isEmpty() && !preview) return;
        int width = contentWidth(r, preview);
        int y = 0;
        if (titled()) {
            String t = title();
            r.text(t, alignRight ? width - r.textWidth(t) : 0, y, titleColor);
            y += r.fontHeight() + GAP;
        }
        int gap = compact() ? ROW_GAP + 1 : ROW_GAP;
        for (Row row : rows) {
            int rh = rowHeight(r, row);
            int x = alignRight && !compact() ? width - rowWidth(r, row) : 0;
            if (compact()) drawCompact(r, row, x, y, rh, width - avatarWidth(r, row));
            else {
                drawLine(r, row.parts(), x, y, rh);
                // classic: the head / class icon is the row's first part
                if (row.border() != null) r.outline(x - 1, y + (rh - ICON) / 2 - 1, ICON + 2, ICON + 2, row.border().get());
            }
            y += rh + gap;
        }
    }

    private void drawLine(Render2D r, List<Part> parts, int x, int y, int rh) {
        for (Part p : parts) {
            drawPart(r, p, x, y, rh);
            x += partWidth(r, p);
        }
    }

    /** Framed head (class badge on its corner) | level | name … location ★ / HP bar with the HP inside. */
    private void drawCompact(Render2D r, Row row, int x, int y, int rh, int bw) {
        int fh = r.fontHeight();
        int tint = row.offline() ? 0x80FFFFFF : 0xFFFFFFFF;
        if (row.head() != null || row.cls() != null) {
            r.rect(x, y, rh, rh, hpBackColor.get());
            r.outline(x, y, rh, rh, (row.border() != null ? row.border() : hpBorderColor).get());
            int in = rh - 2;
            Part h = row.head();
            if (h != null && h.headSkin() != null) {
                r.texture(h.headSkin(), x + 1, y + 1, in, in, 8, 8, 8, 8, 64, 64, tint);
                r.texture(h.headSkin(), x + 1, y + 1, in, in, 40, 8, 8, 8, 64, 64, tint);
            } else if (h != null) {
                r.rect(x + 1, y + 1, in, in, offlineColor.get());
            }
            if (row.cls() != null) {
                if (h != null) {
                    int bx = x + rh - BADGE + 1, by = y + rh - BADGE + 1;
                    r.texture(row.cls().classTex(), bx, by, BADGE, BADGE, 0, 0, 32, 32, 32, 32, tint);
                } else {
                    r.texture(row.cls().classTex(), x + 2, y + 2, rh - 4, rh - 4, 0, 0, 32, 32, 32, 32, tint);
                }
            }
        }
        int tx = x + avatarWidth(r, row);
        drawLine(r, row.parts(), tx, y, fh);
        if (!row.right().isEmpty()) drawLine(r, row.right(), tx + bw - lineWidth(r, row.right()), y, fh);
        int by = y + fh + 2, bh = barHeight(r);
        if (row.hp() >= 0) {
            int fill = (int) Math.round((bw - 2) * row.hp());
            r.rect(tx, by, bw, bh, hpBackColor.get());
            if (fill > 0) r.rect(tx + 1, by + 1, fill, bh - 2, (row.lowHp() ? lowHpColor : hpColor).get());
            r.outline(tx, by, bw, bh, hpBorderColor.get());
            if (row.hpText() != null) {
                r.text(row.hpText(), tx + (bw - r.textWidth(row.hpText())) / 2, by + 1, hpTextColor);
            }
        } else if (row.offline()) {
            r.text("offline", tx, by + 1, offlineColor);
        }
    }

    private void drawPart(Render2D r, Part p, int x, int y, int rh) {
        int tint = p.offline() ? 0x80FFFFFF : 0xFFFFFFFF;
        int iy = y + (rh - ICON) / 2;
        if (p.text() != null) {
            int ty = y + (rh - r.fontHeight()) / 2 + 1;
            if (p.offline()) r.text(p.text(), x, ty, offlineColor);
            else r.text(p.text(), x, ty, p.color());
        } else if (p.headSkin() != null) {
            r.texture(p.headSkin(), x, iy, ICON, ICON, 8, 8, 8, 8, 64, 64, tint);
            r.texture(p.headSkin(), x, iy, ICON, ICON, 40, 8, 8, 8, 64, 64, tint);
        } else if (p.classTex() != null) {
            // the class weapon (32 px item texture)
            r.texture(p.classTex(), x, iy, ICON, ICON, 0, 0, 32, 32, 32, 32, tint);
        } else if (p.glyph() != null) {
            int gy = y + (rh - r.fontHeight()) / 2;
            switch (p.glyph()) {
                case HudIcon.Glyph g -> r.glyph(g, x, gy + 1, tint);
                case HudIcon.Texture t -> {
                    // fit into the same square box as every other icon (aspect kept, centred)
                    int s = iconSize(r);
                    float k = (float) s / Math.max(t.regionW(), t.regionH());
                    int dw = Math.max(1, Math.round(t.regionW() * k)), dh = Math.max(1, Math.round(t.regionH() * k));
                    r.texture(t.path(), x + (s - dw) / 2, y + (rh - dh) / 2, dw, dh,
                            t.u(), t.v(), t.regionW(), t.regionH(), t.width(), t.height(), tint);
                }
                case HudIcon.Item i -> r.itemModel(i.model(), x, y + (rh - iconSize(r)) / 2, iconSize(r));
            }
        } else {
            // placeholder head in the editor
            r.rect(x, iy, ICON, ICON, offlineColor.get());
        }
    }
}
