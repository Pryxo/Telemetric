package dev.telemetric.module.impl.social;

import dev.telemetric.api.HeadStatusApi;
import dev.telemetric.api.HeadStatusCache;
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
import dev.telemetric.setting.impl.BooleanSetting;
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

    private static final int ICON = 8, GAP = 3, ROW_GAP = 2;
    private static final String HP_FULL = "Current/Max", HP_PERCENT = "Percent", HP_CURRENT = "Current";
    private static final String LAYOUT_CLASSIC = "Classic", LAYOUT_COMPACT = "Compact";
    private static final int AVATAR = 16, BADGE = 11, BAR_H = 2, BAR_MIN_W = 30;
    private static final String CLASS_TEX = "telos:textures/glyph/tooltip/symbol/";

    private final PartyModule module;

    private final ModeSetting layout = add(new ModeSetting("Layout",
            "Classic: one line per member. Compact: big head, name + level, location below, thin HP bar",
            LAYOUT_CLASSIC, LAYOUT_CLASSIC, LAYOUT_COMPACT));
    private final BooleanSetting showSelf = add(new BooleanSetting("Show Yourself", "Also list your own row", false));
    private final BooleanSetting showHeads = add(new BooleanSetting("Show Heads", "Player head in front of each row", true));
    private final BooleanSetting showClass = add(new BooleanSetting("Show Class Icon", "The member's class symbol", true));
    private final BooleanSetting showMode = add(new BooleanSetting("Show Mode Icon",
            "Normal / seasonal / ironman / group icon, as their Tab list shows it (glow included)", true));
    private final BooleanSetting showNames = add(new BooleanSetting("Show Names", "The member's name", true));
    private final NumberSetting maxName = add(new NumberSetting("Max Name Length",
            "Longer names are cut (…)", 16, 3, 16, 1).visibleWhen(showNames::get));
    private final BooleanSetting showLevel = add(new BooleanSetting("Show Level", "The member's level after the name", true));
    private final BooleanSetting showStatusTitle = add(new BooleanSetting("Show Status Title",
            "The member's equipped head status (same as the Nametag Status Title), in front of the location", true));
    private final BooleanSetting showLeader = add(new BooleanSetting("Show Leader Star", "★ in front of the leader", true));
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

    private final HudColor titleColor, leaderColor, nameColor, offlineColor, hpColor, lowHpColor, realmColor,
            dungeonColor, bossColor, distanceColor, separatorColor, levelColor, hpBackColor,
            statusTitleColor;

    PartyHud(PartyModule module) {
        super("Party HUD", "Your party members with head, class, HP and location", Category.SOCIAL, 0.0, 0.35, true);
        this.module = module;
        addTitleSetting();
        addFrameSettings(true);
        titleColor = paletteColor("Title", "The \"Party (n/max)\" row", Theme::accent);
        leaderColor = hudColor("Leader Star", "The ★ in front of the leader", () -> 0xFFFFD54F);
        nameColor = paletteColor("Name", "Member names", Theme::text);
        offlineColor = paletteColor("Offline", "Names and text of offline members", Theme::textDisabled);
        hpColor = hudColor("HP", "HP above the Low HP mark", () -> 0xFF55FF55);
        lowHpColor = hudColor("Low HP", "HP below the Low HP mark", () -> 0xFFFF5555);
        realmColor = paletteColor("Realm", "Another member's realm", Theme::textMuted);
        dungeonColor = hudColor("Dungeon", "The dungeon a member is in", () -> 0xFFFFAA00);
        bossColor = hudColor("Boss", "The realm boss a member is at", () -> 0xFF55BBFF);
        distanceColor = paletteColor("Distance", "Blocks away", Theme::textMuted);
        separatorColor = paletteColor("Separator", "The · between parts", Theme::textDisabled);
        levelColor = paletteColor("Level", "The level after a member's name", Theme::textMuted);
        statusTitleColor = hudColor("Status Title", "A member's equipped head status", () -> 0xFFD67CFF);
        hpBackColor = hudColor("HP Bar Background", "The empty part of the Compact HP bar", () -> 0x60000000);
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
    private record Part(String text, HudColor color, boolean offline, String headSkin, String classTex,
                        HudIcon.Glyph glyph) {
        static Part text(String text, HudColor color, boolean offline) {
            return new Part(text, color, offline, null, null, null);
        }
    }

    /**
     * One member. Classic uses only {@code parts} (one line). Compact uses {@code head}/{@code cls} as the avatar,
     * {@code parts} as the top line, {@code sub} as the dim second line and {@code hp} (0-1, or -1 = no bar).
     */
    private record Row(List<Part> parts, List<Part> sub, double hp, boolean lowHp, Part head, Part cls) {
        Row(List<Part> parts) {
            this(parts, List.of(), -1, false, null, null);
        }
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
        Part head = showHeads.get() ? new Part(null, null, off, PlayerHeadAdapter.skin(m.uuid()), null, null) : null;
        Part cls = null, mode = null;
        if (s != null && showClass.get() && s.classIndex() > 0) {
            String tex = CLASS_TEX + TelosCharacter.CLASSES.get(s.classIndex() - 1) + "0.png";
            if (ResourceAdapter.exists(tex)) cls = new Part(null, null, off, null, tex, null);
        }
        if (s != null && showMode.get() && s.modeGlyph() != 0 && s.modeFont().startsWith("telos:")) {
            mode = new Part(null, null, off, null, null,
                    new HudIcon.Glyph(Character.toString(s.modeGlyph()), s.modeFont()));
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
                    loc.add(Part.text(cut(s.area(), maxLocation.getInt()), dungeonColor, false));
                } else if (showLocation.get() && s.atBoss() && !s.area().isEmpty()) {
                    loc.add(Part.text(cut(s.area(), maxLocation.getInt()), bossColor, false));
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
        return assemble(off, leader, m.name(), head, cls, mode, level, frac, hpText, loc);
    }

    /** "#3 Luna Kills" (rank only when the member has one). */
    private Part statusTitle(HeadStatusApi.HeadStatus st) {
        String name = TelosData.STATUS_ICONS.get().name(st.id());
        if (name == null) name = HeadStatusApi.statusName(st.id());
        String text = (st.position() > 0 ? "#" + st.position() + " " : "") + name;
        return Part.text(cut(text, maxLocation.getInt()), statusTitleColor, false);
    }

    /** Builds a row in the current layout from its pieces (shared by real rows and the editor placeholder). */
    private Row assemble(boolean off, boolean leader, String name, Part head, Part cls, Part mode, int level,
                         double frac, String hpText, List<Part> loc) {
        boolean low = frac >= 0 && frac * 100 < lowHp.get();
        List<Part> top = new ArrayList<>(8);
        if (!compact()) {
            if (head != null) top.add(head);
            if (cls != null) top.add(cls);
        }
        if (mode != null) top.add(mode);
        if (leader && showLeader.get()) top.add(Part.text(showNames.get() ? "★ " : "★", leaderColor, off));
        if (showNames.get()) top.add(Part.text(cut(name, maxName.getInt()), nameColor, off));
        if (showLevel.get() && level > 0) top.add(Part.text((top.isEmpty() ? "" : " ") + level, levelColor, off));

        if (compact()) {
            if (off) top.add(Part.text(top.isEmpty() ? "offline" : "  offline", offlineColor, true));
            return new Row(top, joined(loc, false, off), off ? -1 : frac, low, head, cls);
        }
        List<Part> info = new ArrayList<>(4);
        if (off) info.add(Part.text("offline", offlineColor, true));
        else {
            if (hpText != null) info.add(Part.text(hpText, low ? lowHpColor : hpColor, false));
            info.addAll(loc);
        }
        boolean hasText = top.stream().anyMatch(pt -> pt.text() != null);
        top.addAll(joined(info, hasText, off));
        return new Row(top);
    }

    /** {@code parts} with " · " between them (and a wider gap in front when {@code lead}). */
    private List<Part> joined(List<Part> parts, boolean lead, boolean off) {
        List<Part> out = new ArrayList<>(parts.size() * 2);
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0 || lead) out.add(Part.text(i == 0 ? "  " : " · ", separatorColor, off));
            out.add(parts.get(i));
        }
        return out;
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, Math.max(1, max - 1)) + "…";
    }

    private List<Row> placeholder() {
        Part head = showHeads.get() ? new Part(null, null, false, null, null, null) : null;
        return List.of(
                assemble(false, true, "Leader", head, null, null, 42, 1840 / 2100.0, "1840/2100",
                        List.of(Part.text("#3 Luna Kills", statusTitleColor, false),
                                Part.text("24m", distanceColor, false),
                                Part.text(cut("Reaper", maxLocation.getInt()), bossColor, false))),
                assemble(false, false, "Member", head, null, null, 37, 310 / 1500.0, "310/1500",
                        List.of(Part.text(cut("Ancient Ruins", maxLocation.getInt()), dungeonColor, false))));
    }

    // ---- layout ----

    private int partWidth(Render2D r, Part p) {
        if (p.text() != null) return r.textWidth(p.text());
        if (p.glyph() != null) return r.runsWidth(List.of(new TextRun(p.glyph().text(), 0, p.glyph().font()))) + 2;
        return ICON + 2;
    }

    private int lineWidth(Render2D r, List<Part> parts) {
        int w = 0;
        for (Part p : parts) w += partWidth(r, p);
        return w;
    }

    private int rowWidth(Render2D r, Row row) {
        if (!compact()) return lineWidth(r, row.parts());
        return avatarWidth(row) + textBlockWidth(r, row);
    }

    private int rowHeight(Render2D r, Row row) {
        if (!compact()) return Math.max(r.fontHeight(), ICON);
        int text = r.fontHeight();
        if (!row.sub().isEmpty()) text += r.fontHeight() + 1;
        if (row.hp() >= 0) text += 1 + BAR_H;
        int avatar = row.head() != null ? AVATAR : row.cls() != null ? ICON : 0;
        return Math.max(text, avatar);
    }

    /** Compact: width of the head (or lone class icon) plus its gap. */
    private int avatarWidth(Row row) {
        if (row.head() != null) return AVATAR + GAP;
        return row.cls() != null ? ICON + GAP : 0;
    }

    /** Compact: width of the name / location / HP bar column. */
    private int textBlockWidth(Render2D r, Row row) {
        int w = Math.max(lineWidth(r, row.parts()), lineWidth(r, row.sub()));
        return row.hp() >= 0 ? Math.max(w, BAR_MIN_W) : w;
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
            int x = alignRight ? width - rowWidth(r, row) : 0;
            if (compact()) drawCompact(r, row, x, y, rh);
            else drawLine(r, row.parts(), x, y, rh);
            y += rh + gap;
        }
    }

    private void drawLine(Render2D r, List<Part> parts, int x, int y, int rh) {
        for (Part p : parts) {
            drawPart(r, p, x, y, rh);
            x += partWidth(r, p);
        }
    }

    /** Head (class badge on its corner) | name + level / location / HP bar. */
    private void drawCompact(Render2D r, Row row, int x, int y, int rh) {
        int fh = r.fontHeight();
        int textH = fh + (row.sub().isEmpty() ? 0 : fh + 1) + (row.hp() >= 0 ? 1 + BAR_H : 0);
        if (row.head() != null) {
            Part h = row.head();
            int ay = y + (rh - AVATAR) / 2;
            int tint = h.offline() ? 0x80FFFFFF : 0xFFFFFFFF;
            if (h.headSkin() != null) {
                r.texture(h.headSkin(), x, ay, AVATAR, AVATAR, 8, 8, 8, 8, 64, 64, tint);
                r.texture(h.headSkin(), x, ay, AVATAR, AVATAR, 40, 8, 8, 8, 64, 64, tint);
            } else {
                r.rect(x, ay, AVATAR, AVATAR, offlineColor.get());
            }
            if (row.cls() != null) {
                int bx = x + AVATAR - BADGE + 1, by = ay + AVATAR - BADGE + 1;
                r.texture(row.cls().classTex(), bx, by, BADGE, BADGE, 0, 16, 36, 36, 64, 64, tint);
            }
        } else if (row.cls() != null) {
            drawPart(r, row.cls(), x, y, ICON);
        }
        int tx = x + avatarWidth(row);
        int ty = y + (rh - textH) / 2;
        drawLine(r, row.parts(), tx, ty, fh);
        ty += fh;
        if (!row.sub().isEmpty()) {
            drawLine(r, row.sub(), tx, ty + 1, fh);
            ty += fh + 1;
        }
        if (row.hp() >= 0) {
            int bw = textBlockWidth(r, row);
            int fill = (int) Math.round(bw * row.hp());
            r.rect(tx, ty + 1, bw, BAR_H, hpBackColor.get());
            if (fill > 0) r.rect(tx, ty + 1, fill, BAR_H, (row.lowHp() ? lowHpColor : hpColor).get());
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
            // the class symbols only fill x 0-35, y 16-51 of their 64 px canvas (as in /profile)
            r.texture(p.classTex(), x, iy, ICON, ICON, 0, 16, 36, 36, 64, 64, tint);
        } else if (p.glyph() != null) {
            r.glyph(p.glyph(), x, y + (rh - r.fontHeight()) / 2 + 1, tint);
        } else {
            // placeholder head in the editor
            r.rect(x, iy, ICON, ICON, offlineColor.get());
        }
    }
}
