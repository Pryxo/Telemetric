package dev.telemetric.module.impl.social;

import dev.telemetric.api.PartyClient;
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
    private static final String CLASS_TEX = "telos:textures/glyph/tooltip/symbol/";

    private final PartyModule module;

    private final BooleanSetting showSelf = add(new BooleanSetting("Show Yourself", "Also list your own row", false));
    private final BooleanSetting showHeads = add(new BooleanSetting("Show Heads", "Player head in front of each row", true));
    private final BooleanSetting showClass = add(new BooleanSetting("Show Class Icon", "The member's class symbol", true));
    private final BooleanSetting showMode = add(new BooleanSetting("Show Mode Icon",
            "Normal / seasonal / ironman / group icon, as their Tab list shows it (glow included)", true));
    private final BooleanSetting showNames = add(new BooleanSetting("Show Names", "The member's name", true));
    private final NumberSetting maxName = add(new NumberSetting("Max Name Length",
            "Longer names are cut (…)", 16, 3, 16, 1).visibleWhen(showNames::get));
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
            dungeonColor, bossColor, distanceColor, separatorColor;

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

    private record Row(List<Part> parts) {}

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
        List<Part> parts = new ArrayList<>(8);
        if (showHeads.get()) parts.add(new Part(null, null, off, PlayerHeadAdapter.skin(m.uuid()), null, null));
        if (s != null && showClass.get() && s.classIndex() > 0) {
            String tex = CLASS_TEX + TelosCharacter.CLASSES.get(s.classIndex() - 1) + "0.png";
            if (ResourceAdapter.exists(tex)) parts.add(new Part(null, null, off, null, tex, null));
        }
        if (s != null && showMode.get() && s.modeGlyph() != 0 && s.modeFont().startsWith("telos:")) {
            parts.add(new Part(null, null, off, null, null,
                    new HudIcon.Glyph(Character.toString(s.modeGlyph()), s.modeFont())));
        }
        if (leader && showLeader.get()) parts.add(Part.text(showNames.get() ? "★ " : "★", leaderColor, off));
        if (showNames.get()) parts.add(Part.text(cut(m.name(), maxName.getInt()), nameColor, off));

        List<Part> info = new ArrayList<>(3);
        if (off) {
            info.add(Part.text("offline", offlineColor, true));
        } else if (s != null) {
            if (!hpFormat.is("Off") && s.maxHp() > 0) {
                double frac = (double) s.hp() / s.maxHp();
                String hp = switch (hpFormat.get()) {
                    case HP_PERCENT -> Math.round(frac * 100) + "%";
                    case HP_CURRENT -> s.hp() + " HP";
                    default -> s.hp() + "/" + s.maxHp();
                };
                info.add(Part.text(hp, frac * 100 < lowHp.get() ? lowHpColor : hpColor, false));
            }
            if (!self) {
                boolean sameRealm = here != null && !s.realm().isEmpty() && here.realm().equalsIgnoreCase(s.realm());
                if (sameRealm && showDistance.get() && s.hasPos() && pos != null) {
                    double dx = s.x() + 0.5 - pos.x(), dy = s.y() - pos.y(), dz = s.z() + 0.5 - pos.z();
                    info.add(Part.text(Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz)) + "m", distanceColor, false));
                }
                if (showLocation.get() && s.inDungeon() && !s.area().isEmpty()) {
                    info.add(Part.text(cut(s.area(), maxLocation.getInt()), dungeonColor, false));
                } else if (showLocation.get() && s.atBoss() && !s.area().isEmpty()) {
                    info.add(Part.text(cut(s.area(), maxLocation.getInt()), bossColor, false));
                    if (!sameRealm && !s.realm().isEmpty()) {
                        info.add(Part.text(cut(s.realm(), maxLocation.getInt()), realmColor, false));
                    }
                } else if (showLocation.get() && !sameRealm && !s.realm().isEmpty()) {
                    info.add(Part.text(cut(s.realm(), maxLocation.getInt()), realmColor, false));
                }
            }
        }
        boolean hasText = parts.stream().anyMatch(pt -> pt.text() != null);
        for (int i = 0; i < info.size(); i++) {
            if (i > 0 || hasText) parts.add(Part.text(i == 0 && hasText ? "  " : " · ", separatorColor, off));
            parts.add(info.get(i));
        }
        return new Row(parts);
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, Math.max(1, max - 1)) + "…";
    }

    private List<Row> placeholder() {
        List<Row> out = new ArrayList<>(2);
        out.add(new Row(List.of(new Part(null, null, false, null, null, null), Part.text("★ ", leaderColor, false),
                Part.text(cut("Leader", maxName.getInt()), nameColor, false), Part.text("  ", separatorColor, false),
                Part.text("1840/2100", hpColor, false), Part.text(" · ", separatorColor, false),
                Part.text("24m", distanceColor, false), Part.text(" · ", separatorColor, false),
                Part.text(cut("Reaper", maxLocation.getInt()), bossColor, false))));
        out.add(new Row(List.of(new Part(null, null, false, null, null, null),
                Part.text(cut("Member", maxName.getInt()), nameColor, false), Part.text("  ", separatorColor, false),
                Part.text("310/1500", lowHpColor, false), Part.text(" · ", separatorColor, false),
                Part.text(cut("Ancient Ruins", maxLocation.getInt()), dungeonColor, false))));
        return out;
    }

    // ---- layout ----

    private int partWidth(Render2D r, Part p) {
        if (p.text() != null) return r.textWidth(p.text());
        if (p.glyph() != null) return r.runsWidth(List.of(new TextRun(p.glyph().text(), 0, p.glyph().font()))) + 2;
        return ICON + 2;
    }

    private int rowWidth(Render2D r, Row row) {
        int w = 0;
        for (Part p : row.parts()) w += partWidth(r, p);
        return w;
    }

    private int rowHeight(Render2D r) {
        return Math.max(r.fontHeight(), ICON);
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
        return h + rows.size() * (rowHeight(r) + ROW_GAP) - (rows.isEmpty() ? 0 : ROW_GAP);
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
        int rh = rowHeight(r);
        for (Row row : rows) {
            int x = alignRight ? width - rowWidth(r, row) : 0;
            for (Part p : row.parts()) {
                drawPart(r, p, x, y, rh);
                x += partWidth(r, p);
            }
            y += rh + ROW_GAP;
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
