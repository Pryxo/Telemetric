package dev.telemetric.ui.headstatus;

import dev.telemetric.Telemetric;
import dev.telemetric.api.HeadStatusApi;
import dev.telemetric.api.HeadStatusApi.LeaderboardEntry;
import dev.telemetric.config.LeaderboardPins;
import dev.telemetric.game.MojangSessionAdapter;
import dev.telemetric.game.ScreenOpener;
import dev.telemetric.hud.ColorCycle;
import dev.telemetric.hud.StatusRankColors;
import dev.telemetric.input.InputUtil;
import dev.telemetric.ui.animation.Animation;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.animation.Easing;
import dev.telemetric.ui.framework.Hit;
import dev.telemetric.ui.framework.MouseButton;
import dev.telemetric.ui.render.ColorUtil;
import dev.telemetric.ui.render.Icons;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.Theme;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * HeadStatus leaderboards ({@code /tm leaderboard}). Left: every status from {@code /status-list}, filtered by typing.
 * Right: the selected status's top 25 ({@code /leaderboard/{id}}), names in the Status Theme colour of their slot
 * ({@link StatusRankColors}), with a Lookup button per row that opens the {@code /profile} viewer.
 * <p>
 * The star on a status row pins it ({@link LeaderboardPins}): pinned statuses stay at the top of the list. Statuses
 * you are in the top 25 of, and your own row on a board, glow (pulsing accent glow + a sweep of light).
 */
public class LeaderboardScreen extends Screen {

    private static final int PAD = 6, GAP = 4, ROW = 12, HEADER = 18, LIST_W = 128, FIELD_H = 12, SCROLL_STEP = 24;
    private static final String LOOKUP = "Lookup";
    /** Width of the pin-star hit zone at the right end of a status row. */
    private static final int STAR_W = 14;

    /** Last selected status, so reopening shows the same board. */
    private static String lastSelected;
    /** The refresh button works once per {@link #REFRESH_COOLDOWN_MS} (all boards share it). */
    private static final long REFRESH_COOLDOWN_MS = 5 * 60_000L;
    private static long lastRefresh;

    private static long refreshLeftMs() {
        return Math.max(0, lastRefresh + REFRESH_COOLDOWN_MS - System.currentTimeMillis());
    }

    private final Render2D r = new Render2D();
    private final Animation open = new Animation(Durations.SCREEN, Easing.OUT_CUBIC, 0);
    private final Map<String, Animation> hover = new HashMap<>();
    /** Glow strength per row key, so a glow fades in (and out) instead of popping. */
    private final Map<String, Animation> glow = new HashMap<>();

    /** Test hook (debug module): extra boards you are "on" and your fake position on them. */
    public interface GlowTest {
        /** True if the list row of {@code statusId} should glow. */
        boolean onBoard(String statusId);

        /** Your fake position on {@code statusId}'s board (that row glows), or 0 for none. */
        int position(String statusId);
    }

    private static GlowTest glowTest;

    /** Sets (or clears, with {@code null}) the debug glow override. It adds to the real data, it doesn't replace it. */
    public static void setGlowTest(GlowTest test) {
        glowTest = test;
    }

    private String selected;
    private String filter = "";

    private final Animation listScroll = new Animation(Durations.STANDARD, Easing.OUT_CUBIC, 0);
    private final Animation boardScroll = new Animation(Durations.STANDARD, Easing.OUT_CUBIC, 0);
    private double listTarget, boardTarget;

    // layout, set every frame
    private int px, py, pw, ph, listX, listY, listH, boardX, boardY, boardW, boardH;

    public LeaderboardScreen() {
        super(Component.literal("Status Leaderboards"));
        selected = lastSelected;
        open.animateTo(1);
    }

    /** Opens the screen on the next client tick (after chat closes) and loads the status list if it isn't there yet. */
    public static void open() {
        ScreenOpener.leaderboard();
        if (!HeadStatusApi.statusesLoaded()) HeadStatusApi.refreshStatuses().exceptionally(e -> null);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void tick() {
        super.tick();
        HeadStatusApi.cachedTop25(); // asks again in the background when older than 60 s
        if (selected == null && !HeadStatusApi.statuses().isEmpty()) select(HeadStatusApi.statuses().keySet().iterator().next(), false);
        else if (selected != null && HeadStatusApi.cachedLeaderboard(selected) == null && !HeadStatusApi.leaderboardLoading(selected)
                && !failed.contains(selected)) {
            select(selected, false);
        }
    }

    private final java.util.Set<String> failed = new java.util.HashSet<>();

    private void select(String id, boolean force) {
        selected = id;
        lastSelected = id;
        boardTarget = 0;
        boardScroll.snapTo(0);
        failed.remove(id);
        HeadStatusApi.leaderboard(id, force).exceptionally(e -> {
            failed.add(id);
            return null;
        });
    }

    private List<Map.Entry<String, String>> visibleStatuses() {
        String f = filter.toLowerCase(Locale.ROOT);
        Map<String, String> all = HeadStatusApi.statuses();
        List<Map.Entry<String, String>> out = new ArrayList<>();
        for (String id : LeaderboardPins.all()) { // pinned first, in pin order
            String name = all.get(id);
            if (name != null && (f.isEmpty() || name.toLowerCase(Locale.ROOT).contains(f))) out.add(Map.entry(id, name));
        }
        for (Map.Entry<String, String> e : all.entrySet()) {
            if (LeaderboardPins.isPinned(e.getKey())) continue;
            if (f.isEmpty() || e.getValue().toLowerCase(Locale.ROOT).contains(f)) out.add(e);
        }
        return out;
    }

    /** True if you're in the top 25 of {@code id} (API list, your row on its cached board, or the debug hook). */
    private boolean onBoard(String id) {
        if (HeadStatusApi.cachedTop25().containsKey(id)) return true;
        if (glowTest != null && glowTest.onBoard(id)) return true;
        List<LeaderboardEntry> rows = HeadStatusApi.cachedLeaderboard(id);
        if (rows != null) for (LeaderboardEntry e : rows) if (isSelf(id, e)) return true;
        return false;
    }

    private boolean isSelf(String id, LeaderboardEntry e) {
        if (glowTest != null && glowTest.position(id) == e.pos()) return true;
        String me = myUuid();
        return me != null && !e.uuid().isEmpty() && e.uuid().replace("-", "").equalsIgnoreCase(me);
    }

    private static String myUuid;

    private static String myUuid() {
        if (myUuid == null) {
            try {
                myUuid = MojangSessionAdapter.playerUuid().replace("-", "");
            } catch (RuntimeException e) {
                return null;
            }
        }
        return myUuid;
    }

    private double glowAnim(String key, boolean on) {
        Animation a = glow.computeIfAbsent(key, k -> new Animation(Durations.COMPLEX, Easing.OUT_CUBIC, 0));
        a.animateTo(on ? 1 : 0);
        return a.get();
    }

    /** Your position on {@code id}'s board (debug hook first, then your UUID on the cached board), or 0 if unknown. */
    private int myPosition(String id) {
        if (glowTest != null && glowTest.position(id) > 0) return glowTest.position(id);
        List<LeaderboardEntry> rows = HeadStatusApi.cachedLeaderboard(id);
        if (rows != null) for (LeaderboardEntry e : rows) if (isSelf(id, e)) return e.pos();
        return 0;
    }

    private static final int[][] HALO = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}, {-1, -1}, {1, -1}, {-1, 1}, {1, 1}};

    /**
     * Glowing text in the Status Theme colours of placement {@code pos} (accent if unknown): a soft halo of the same
     * colours that breathes, plus a shine that sweeps over the letters and then rests. {@code strength} (0..1) blends
     * it in from the plain {@code base} colour.
     */
    private void glowText(String s, int x, int y, int pos, int base, double strength, Theme p) {
        long now = System.currentTimeMillis();
        StatusRankColors.Tier tier = pos > 0 ? StatusRankColors.forPosition(pos) : null;
        ColorCycle cyc = tier == null ? null : StatusRankColors.cycle(tier);
        int breathe = Durations.loop(Durations.AMBIENT_LOOP) * 2;
        double pulse = breathe > 0 ? 0.5 + 0.5 * Math.sin((now % breathe) / (double) breathe * Math.PI * 2) : 0.5;
        int sweep = Durations.loop(Durations.AMBIENT_LOOP);
        double st = sweep > 0 ? (now % (sweep * 2L)) / (double) sweep : 2; // 0..1 sweeping, 1..2 resting
        int w = r.textWidth(s), band = 10;
        double shineX = st < 1 ? x - band + Easing.IN_OUT_CUBIC.apply(st) * (w + band * 2) : Double.NaN;

        int[] cols = new int[s.length()];
        int cx = x;
        for (int i = 0; i < s.length(); i++) {
            String ch = String.valueOf(s.charAt(i));
            int rgb = cyc != null ? cyc.rgbNow(i) : p.accent() & 0xFFFFFF;
            cols[i] = rgb;
            int halo = (int) Math.round(255 * strength * (0.16 + 0.20 * pulse));
            for (int[] d : HALO) {
                int a = d[0] != 0 && d[1] != 0 ? halo / 2 : halo;
                r.text(ch, cx + d[0], y + d[1], ColorUtil.withAlpha(rgb, a), Render2D.TextLook.NONE);
            }
            cx += r.textWidth(ch);
        }
        cx = x;
        for (int i = 0; i < s.length(); i++) {
            String ch = String.valueOf(s.charAt(i));
            int cw = r.textWidth(ch);
            int col = ColorUtil.lerp(base, 0xFF000000 | cols[i], strength);
            if (!Double.isNaN(shineX)) {
                double d = (cx + cw / 2.0 - shineX) / band;
                col = ColorUtil.lerp(col, 0xFFFFFFFF, strength * 0.7 * Math.exp(-d * d));
            }
            r.text(ch, cx, y, col);
            cx += cw;
        }
    }

    private void layout() {
        pw = Math.min(width - 24, 380);
        ph = Math.min(height - 24, 300);
        px = (width - pw) / 2;
        py = (height - ph) / 2;
        listX = px + PAD;
        listY = py + HEADER + FIELD_H + GAP;
        listH = py + ph - PAD - listY;
        boardX = listX + LIST_W + PAD;
        boardY = py + HEADER + ROW;
        boardW = px + pw - PAD - boardX;
        boardH = py + ph - PAD - boardY;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        Theme p = Telemetric.get().theme().palette();
        graphics.fill(0, 0, width, height, ColorUtil.fade(p.backdrop(), 0.6 * open.get()));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        Telemetric mod = Telemetric.get();
        mod.theme().update();
        Theme p = mod.theme().palette();
        layout();
        r.begin(graphics, mod.theme().textShadow());
        try {
            r.pushAlpha(open.get());
            r.shadow(px, py, pw, ph, 4, p.shadow(), 6);
            r.roundedRect(px, py, pw, ph, 4, p.panel());
            r.outline(px, py, pw, ph, p.border());

            // header: title, refresh + close (right to left)
            int ty = py + (HEADER - r.fontHeight()) / 2 + 1;
            r.text("Status Leaderboards", px + PAD, ty, p.text());
            int cx = px + pw - PAD - 6, cy = py + HEADER / 2;
            iconButton("close", "x", cx, cy, mouseX, mouseY, p);
            long left = refreshLeftMs();
            if (left > 0) {
                long sec = (left + 999) / 1000;
                r.icon("rotate-ccw", cx - 14 + 0.5, cy + 0.5, Icons.SIZE, p.textDisabled());
                r.textRight(String.format(Locale.ROOT, "%d:%02d", sec / 60, sec % 60), cx - 22, ty, p.textDisabled());
            } else {
                iconButton("refresh", "rotate-ccw", cx - 14, cy, mouseX, mouseY, p);
            }

            drawList(mouseX, mouseY, p);
            drawBoard(mouseX, mouseY, p);
            r.popAlpha();
        } finally {
            r.end();
        }
    }

    private void iconButton(String key, String icon, int cx, int cy, int mx, int my, Theme p) {
        double h = hov(key, Hit.inside(mx, my, cx - 6, cy - 6, 12, 12));
        r.icon(icon, cx + 0.5, cy + 0.5, Icons.SIZE, ColorUtil.lerp(p.textMuted(), p.text(), (float) h));
    }

    private double hov(String key, boolean over) {
        Animation a = hover.computeIfAbsent(key, k -> new Animation(Durations.HOVER, Easing.OUT_CUBIC, 0));
        a.animateTo(over ? 1 : 0);
        return a.get();
    }

    private void drawList(int mx, int my, Theme p) {
        // filter field
        int fy = py + HEADER;
        r.roundedRect(listX, fy, LIST_W, FIELD_H, 2, p.control());
        if (filter.isEmpty()) r.text("Type to filter", listX + 4, fy + 2, p.textDisabled());
        else r.text(r.trim(filter, LIST_W - 8), listX + 4, fy + 2, p.text());

        List<Map.Entry<String, String>> list = visibleStatuses();
        if (list.isEmpty()) {
            String msg = !HeadStatusApi.statusesLoaded() ? "Loading statuses…" : "No match";
            r.text(msg, listX + 4, listY + 2, p.textMuted());
            return;
        }
        double max = Math.max(0, list.size() * ROW - listH);
        listTarget = Math.max(0, Math.min(max, listTarget));
        listScroll.animateTo(listTarget);
        int off = (int) Math.round(listScroll.get());
        int pinned = 0;
        while (pinned < list.size() && LeaderboardPins.isPinned(list.get(pinned).getKey())) pinned++;
        r.pushClip(listX, listY, LIST_W, listH);
        for (int i = 0; i < list.size(); i++) {
            int y = listY + i * ROW - off;
            if (y + ROW < listY || y > listY + listH) continue;
            Map.Entry<String, String> e = list.get(i);
            String id = e.getKey();
            boolean sel = id.equals(selected);
            boolean over = Hit.inside(mx, my, listX, y, LIST_W, ROW) && Hit.inside(mx, my, listX, listY, LIST_W, listH);
            double h = hov("s:" + id, over && !sel);
            int bg = sel ? p.surfaceActive() : ColorUtil.fade(p.surfaceHover(), h);
            if (sel || h > 0.01) r.roundedRect(listX, y, LIST_W, ROW, 2, bg);
            if (sel) r.rect(listX, y + 2, 1, ROW - 4, p.accent());

            // pin star: always shown when pinned, fades in on row hover otherwise
            boolean pin = LeaderboardPins.isPinned(id);
            int sx = listX + LIST_W - 7, sy = y + ROW / 2;
            boolean overStar = over && mx >= listX + LIST_W - STAR_W;
            double hs = hov("p:" + id, overStar);
            double show = pin ? 1 : Math.max(h, sel && over ? 1 : 0);
            if (show > 0.01) {
                int starCol = pin ? p.accent() : ColorUtil.lerp(p.textDisabled(), p.text(), (float) hs);
                Icons.star(r, sx, sy, pin || hs > 0.5, ColorUtil.fade(starCol, show));
            }
            int textW = LIST_W - 8 - (pin || over ? STAR_W - 2 : 0);
            String label = r.trim(e.getValue(), textW);
            int base = sel || over ? p.text() : p.textMuted();
            double g = glowAnim("s:" + id, onBoard(id));
            if (g > 0.01) glowText(label, listX + 4, y + (ROW - 8) / 2, myPosition(id), base, g, p);
            else r.text(label, listX + 4, y + (ROW - 8) / 2, base);
        }
        if (pinned > 0 && pinned < list.size()) { // divider under the pinned group
            int dy = listY + pinned * ROW - off;
            r.rect(listX + 4, dy, LIST_W - 8, 1, ColorUtil.fade(p.border(), 0.8));
        }
        r.popClip();
    }

    private void drawBoard(int mx, int my, Theme p) {
        r.rect(boardX - PAD / 2, py + HEADER, 1, ph - HEADER - PAD, p.border());
        if (selected == null) return;
        r.text(r.trim(HeadStatusApi.statusName(selected), boardW), boardX, py + HEADER + 2, p.text());
        List<LeaderboardEntry> rows = HeadStatusApi.cachedLeaderboard(selected);
        if (rows == null || rows.isEmpty()) {
            String msg = HeadStatusApi.leaderboardLoading(selected) ? "Loading…"
                    : failed.contains(selected) ? "Leaderboard unavailable" : rows == null ? "Loading…" : "Nobody on this board yet";
            r.text(msg, boardX, boardY + 4, p.textMuted());
            return;
        }
        double max = Math.max(0, rows.size() * ROW - boardH);
        boardTarget = Math.max(0, Math.min(max, boardTarget));
        boardScroll.animateTo(boardTarget);
        int off = (int) Math.round(boardScroll.get());
        int posW = r.textWidth("#25") + GAP;
        int btnW = r.textWidth(LOOKUP) + 8;
        r.pushClip(boardX, boardY, boardW, boardH);
        for (int i = 0; i < rows.size(); i++) {
            int y = boardY + i * ROW - off;
            if (y + ROW < boardY || y > boardY + boardH) continue;
            LeaderboardEntry e = rows.get(i);
            int ty = y + (ROW - 8) / 2;
            if (i % 2 == 1) r.rect(boardX, y, boardW, ROW, ColorUtil.fade(p.surface(), 0.5));
            r.text("#" + e.pos(), boardX + 2, ty, p.textMuted());
            int bx = boardX + boardW - btnW - 1;
            String value = HeadStatusApi.formatCount(selected, e.value());
            r.textRight(value, bx - GAP, ty, p.textMuted());
            int nameMax = bx - GAP - r.textWidth(value) - GAP - (boardX + 2 + posW);
            double g = glowAnim("b:" + selected + ":" + e.pos(), isSelf(selected, e));
            if (g > 0.01) glowText(r.trim(e.name(), nameMax), boardX + 2 + posW, ty, e.pos(), p.text(), g, p);
            else rankName(r.trim(e.name(), nameMax), boardX + 2 + posW, ty, e.pos(), p);

            boolean over = Hit.inside(mx, my, bx, y + 1, btnW, ROW - 2) && Hit.inside(mx, my, boardX, boardY, boardW, boardH);
            double h = hov("l:" + i, over);
            r.roundedRect(bx, y + 1, btnW, ROW - 2, 2, ColorUtil.lerp(p.control(), p.surfaceHover(), (float) h));
            r.textCentered(LOOKUP, bx + btnW / 2, ty, ColorUtil.lerp(p.textMuted(), p.text(), (float) h));
        }
        r.popClip();
    }

    /** The name in its slot's Status Theme colours (animated per character), or plain text below #25. */
    private void rankName(String name, int x, int y, int pos, Theme p) {
        StatusRankColors.Tier tier = StatusRankColors.forPosition(pos);
        if (tier == null) {
            r.text(name, x, y, p.text());
            return;
        }
        ColorCycle c = StatusRankColors.cycle(tier);
        for (int i = 0; i < name.length(); i++) {
            String ch = String.valueOf(name.charAt(i));
            r.text(ch, x, y, 0xFF000000 | c.rgbNow(i));
            x += r.textWidth(ch);
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() != MouseButton.LEFT) return super.mouseClicked(event, doubleClick);
        double mx = event.x(), my = event.y();
        int cx = px + pw - PAD - 6, cy = py + HEADER / 2;
        if (Hit.inside(mx, my, cx - 6, cy - 6, 12, 12)) {
            onClose();
            return true;
        }
        if (Hit.inside(mx, my, cx - 20, cy - 6, 12, 12)) {
            if (refreshLeftMs() > 0) return true;
            lastRefresh = System.currentTimeMillis();
            HeadStatusApi.refreshStatuses().exceptionally(e -> null);
            if (selected != null) select(selected, true);
            return true;
        }
        if (Hit.inside(mx, my, listX, listY, LIST_W, listH)) {
            int i = (int) ((my - listY + listScroll.get()) / ROW);
            List<Map.Entry<String, String>> list = visibleStatuses();
            if (i >= 0 && i < list.size()) {
                String id = list.get(i).getKey();
                if (mx >= listX + LIST_W - STAR_W) LeaderboardPins.toggle(id);
                else select(id, false);
            }
            return true;
        }
        List<LeaderboardEntry> rows = selected == null ? null : HeadStatusApi.cachedLeaderboard(selected);
        if (rows != null && Hit.inside(mx, my, boardX, boardY, boardW, boardH)) {
            int i = (int) ((my - boardY + boardScroll.get()) / ROW);
            int btnW = r.textWidth(LOOKUP) + 8;
            int bx = boardX + boardW - btnW - 1;
            if (i >= 0 && i < rows.size() && mx >= bx) {
                ScreenOpener.profile(rows.get(i).name());
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (Hit.inside(mouseX, mouseY, listX, listY, LIST_W, listH)) {
            listTarget -= scrollY * SCROLL_STEP;
            return true;
        }
        if (Hit.inside(mouseX, mouseY, boardX, boardY, boardW, boardH)) {
            boardTarget -= scrollY * SCROLL_STEP;
            return true;
        }
        return false;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == InputUtil.KEY_BACKSPACE && !filter.isEmpty()) {
            filter = filter.substring(0, filter.length() - 1);
            listTarget = 0;
            return true;
        }
        String clip = InputUtil.clipboardEdit(event.key(), event.modifiers(), filter);
        if (clip != null) {
            clip = clip.replaceAll("\\p{Cntrl}", "");
            String next = clip.length() > 32 ? clip.substring(0, 32) : clip;
            if (!next.equals(filter)) {
                filter = next;
                listTarget = 0;
            }
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (event.isAllowedChatCharacter() && filter.length() < 32) {
            filter += event.codepointAsString();
            listTarget = 0;
            return true;
        }
        return super.charTyped(event);
    }
}
