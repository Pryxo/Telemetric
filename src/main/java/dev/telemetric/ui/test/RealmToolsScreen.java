package dev.telemetric.ui.test;

import dev.telemetric.Telemetric;
import dev.telemetric.api.TelosApi;
import dev.telemetric.data.TelosData;
import dev.telemetric.data.TraitTable;
import dev.telemetric.game.GameItem;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.game.RealmItemAdapter;
import dev.telemetric.game.RealmItemAdapter.RealmItem;
import dev.telemetric.game.CommandAccess;
import dev.telemetric.input.InputUtil;
import dev.telemetric.module.Category;
import dev.telemetric.module.impl.misc.ThemeModule;
import dev.telemetric.profile.ProfileItems;
import dev.telemetric.testtools.RealmCatalog;
import dev.telemetric.testtools.RealmCatalog.Trait;
import dev.telemetric.testtools.TraitApplier;
import dev.telemetric.ui.animation.Animation;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.animation.Easing;
import dev.telemetric.ui.clickgui.ClickGuiScreen;
import dev.telemetric.ui.clickgui.Layout;
import dev.telemetric.ui.clickgui.ToastRenderer;
import dev.telemetric.ui.framework.Hit;
import dev.telemetric.ui.framework.MouseButton;
import dev.telemetric.ui.framework.ScrollbarDrag;
import dev.telemetric.ui.notification.Toasts;
import dev.telemetric.ui.render.ColorUtil;
import dev.telemetric.ui.render.Icons;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.Theme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Test panel tools (shown when the player may use {@code /realm item}), as two tabs of one screen:
 * <ul>
 *   <li><b>Items</b>: every item of {@code /realm item list} by group, with search; click selects, double-click or
 *       Get gives it ({@code /realm item get <id> <amount>}).</li>
 *   <li><b>Trait Editor</b>: pick a UT item from your inventory, then choose a trait from {@code /realm item trait list}
 *       for each of its 3 slots and Apply ({@link TraitApplier} holds the item and sets the slots in order).</li>
 * </ul>
 * Esc clears the search, then goes back (to the ClickGUI when opened from it).
 */
public class RealmToolsScreen extends Screen {

    /** Each tab needs its {@code /realm} command in the server's command tree, i.e. the player has permission. */
    public enum Tab {
        ITEMS("realm item get"), TRAITS("realm item trait set");

        private final String command;

        Tab(String command) {
            this.command = command;
        }

        public boolean allowed() {
            return CommandAccess.canUse(command);
        }

        /** True if any tab is usable: the Test panel only shows then. */
        public static boolean anyAllowed() {
            return ITEMS.allowed() || TRAITS.allowed();
        }
    }

    private static final int PAD = 6, GAP = 4, ROW = 16, SIDE_W = 92, SIDE_ROW = 16, TILE_W = 112, TILE_H = 26,
            DETAILS_H = 30, BTN = 16, SEARCH_W = 132, RADIUS = 4, CELL_RADIUS = 3, MAX_W = 640, MAX_H = 400,
            SLOT = 18, SLOT_ROW = 40, TRAIT_ROW = 18;
    private static final int CTRL_MASK = 0x0002, MAX_QUERY = 64;
    private static final int[] AMOUNTS = {1, 2, 4, 8, 16, 32, 64};
    private static final String[] SLOT_LABELS = {"Slot 1 · Stat", "Slot 2 · Bonus", "Slot 3 · Unique"};

    private record Region(int x, int y, int w, int h, Runnable left, Runnable right, Runnable dbl, String tip, String key) {
        boolean contains(double mx, double my) {
            return Hit.inside(mx, my, x, y, w, h);
        }
    }

    private static String lastGroup = null;
    private static boolean definitionsAsked;

    private final boolean returnToGui;
    private final Render2D r = new Render2D();
    private final Animation open = new Animation(Durations.SCREEN, Easing.OUT_CUBIC, 0);
    private final Animation scroll = new Animation(Durations.STANDARD, Easing.OUT_CUBIC, 0);
    private final Animation pickerScroll = new Animation(Durations.STANDARD, Easing.OUT_CUBIC, 0);
    private final Animation sideScroll = new Animation(Durations.STANDARD, Easing.OUT_CUBIC, 0);
    private final ScrollbarDrag gridBar = new ScrollbarDrag(), pickerBar = new ScrollbarDrag(), sideBar = new ScrollbarDrag();
    private final Map<String, Animation> hover = new HashMap<>();
    private final ToastRenderer toasts = new ToastRenderer(() -> Telemetric.get().theme().palette());
    private final List<Region> regions = new ArrayList<>();

    private Tab tab;
    private String query = "";
    private boolean searchFocused = true;
    private long caretTime = System.currentTimeMillis();

    // items tab
    private String group;
    private final List<String> shown = new ArrayList<>();
    private int shownVersion = -1;
    private String shownKey = "";
    private String selectedItem;
    private int amountIndex;
    private double maxScroll, maxSideScroll;
    private int clipY, clipBottom, sideX, sideY, sideH;

    // trait tab
    private String editUuid = "";
    private int editSlot = -1;
    private List<String> baseline = List.of();
    private final String[] wanted = new String[3];
    private int activeSlot;
    private double maxPickerScroll;
    private int pickerClipY, pickerClipBottom;

    private int accent;
    private String tipKey;
    private long tipSince;
    private String tip;
    private GameItem tipItem;

    public RealmToolsScreen(Tab tab, boolean returnToGui) {
        super(Component.literal(tab == Tab.ITEMS ? "Item Explorer" : "Trait Editor"));
        this.tab = tab;
        this.returnToGui = returnToGui;
        this.group = lastGroup;
        open.animateTo(1);
    }

    /** Opens the screen on {@code tab} (needs permission for its command). From the ClickGUI, Esc goes back there. */
    public static void open(Tab tab) {
        Minecraft mc = Minecraft.getInstance();
        if (!tab.allowed()) {
            Toasts.error("No permission for /" + tab.command);
            return;
        }
        mc.execute(() -> mc.setScreen(new RealmToolsScreen(tab, mc.screen instanceof ClickGuiScreen)));
    }

    @Override
    protected void init() {
        RealmCatalog.ensureLoaded();
        if (!definitionsAsked && !ProfileItems.hasDefinitions()) { // item names + tooltips, nice to have
            definitionsAsked = true;
            TelosApi.definitions("items").thenAcceptBoth(TelosApi.definitions("item-traits"), (items, traits) ->
                    Minecraft.getInstance().execute(() -> {
                        ProfileItems.setDefinitions(items, traits);
                        shownVersion = -1;
                    })).exceptionally(t -> {
                        definitionsAsked = false;
                        return null;
                    });
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void tick() {
        if (!tab.allowed()) Minecraft.getInstance().setScreen(null);
    }

    @Override
    public void onClose() {
        lastGroup = group;
        Minecraft.getInstance().setScreen(returnToGui ? new ClickGuiScreen() : null);
    }

    // ---------------------------------------------------------------- data

    private void rebuild() {
        shown.clear();
        List<String> pool = group == null ? RealmCatalog.items() : RealmCatalog.groups().getOrDefault(group, List.of());
        String q = query.toLowerCase(Locale.ROOT).strip();
        for (String id : pool) {
            if (q.isEmpty() || id.contains(q) || itemName(id).toLowerCase(Locale.ROOT).contains(q)) shown.add(id);
        }
        shownVersion = RealmCatalog.version();
        shownKey = group + "|" + query;
    }

    private static String itemName(String id) {
        String path = RealmCatalog.path(id);
        if (!ProfileItems.known(path)) return RealmCatalog.fallbackName(id);
        String name = ProfileItems.name(path); // definitions name shiny variants like the normal item
        return path.endsWith("-shiny") && !name.toLowerCase(Locale.ROOT).contains("shiny") ? name + " (Shiny)" : name;
    }

    private static String model(String id) {
        return "telos:material/" + RealmCatalog.path(id);
    }

    private void setQuery(String q) {
        if (q.equals(query)) return;
        query = q;
        caretTime = System.currentTimeMillis();
        scroll.snapTo(0);
        pickerScroll.snapTo(0);
    }

    private void showGroup(String g) {
        group = g;
        setQuery("");
        scroll.snapTo(0);
    }

    private void switchTab(Tab t) {
        if (tab == t || !t.allowed()) return;
        tab = t;
        setQuery("");
        searchFocused = t == Tab.ITEMS;
    }

    private void give(String id) {
        int amount = AMOUNTS[amountIndex];
        PlayerAdapter.sendCommand("realm item get " + id + (amount > 1 ? " " + amount : ""));
        Toasts.success("Gave " + (amount > 1 ? amount + "x " : "") + itemName(id));
    }

    /** The item being edited, found again by its uuid (it may have moved) or else its slot. */
    private RealmItem editItem(List<RealmItem> inv) {
        if (editSlot < 0) return null;
        for (RealmItem it : inv) if (!editUuid.isEmpty() && it.uuid().equals(editUuid)) return it;
        for (RealmItem it : inv) if (it.slot() == editSlot && editUuid.isEmpty()) return it;
        return null;
    }

    private void edit(RealmItem item) {
        if (!item.editable()) {
            Toasts.error("Only UT items take traits");
            return;
        }
        editSlot = item.slot();
        editUuid = item.uuid();
        resetWanted(item);
        activeSlot = Math.min(item.traits().size(), 2);
        pickerScroll.snapTo(0);
    }

    private void resetWanted(RealmItem item) {
        baseline = item.traits();
        for (int i = 0; i < 3; i++) wanted[i] = i < baseline.size() ? full(baseline.get(i)) : null;
    }

    private static String full(String trait) {
        return trait.startsWith("telos:") ? trait : "telos:" + trait;
    }

    private boolean changed() {
        for (int i = 0; i < 3; i++) {
            String now = i < baseline.size() ? full(baseline.get(i)) : null;
            if (wanted[i] == null ? now != null : !wanted[i].equals(now)) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- render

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
        accent = mod.modules().get(ThemeModule.class).categoryAccent(Category.TEST, p.accent());
        if (shownVersion != RealmCatalog.version() || !shownKey.equals(group + "|" + query)) rebuild();
        regions.clear();
        tip = null;
        tipItem = null;
        if (!gridBar.dragging()) gridBar.hide();
        if (!pickerBar.dragging()) pickerBar.hide();
        if (!sideBar.dragging()) sideBar.hide();
        sideH = 0;
        r.begin(graphics, mod.theme().textShadow());
        try {
            r.pushAlpha(open.get());
            int w = Math.min(width - 16, MAX_W), h = Math.min(height - 16, MAX_H);
            int x = (width - w) / 2, y = (height - h) / 2 + (int) Math.round((1 - open.get()) * 4);
            if (mod.theme().shadows()) r.shadow(x, y, w, h, RADIUS, p.shadow(), Layout.SHADOW_SIZE);
            r.roundedRect(x, y, w, h, RADIUS, p.panel());
            r.outline(x, y, w, h, p.border());
            r.rect(x + RADIUS, y, w - RADIUS * 2, 1, accent);

            header(p, x + PAD, y + PAD, w - PAD * 2, mouseX, mouseY);
            int bodyY = y + PAD + ROW + PAD, bodyH = y + h - PAD - bodyY;
            if (tab == Tab.ITEMS) itemsTab(p, x + PAD, bodyY, w - PAD * 2, bodyH, mouseX, mouseY);
            else traitsTab(p, x + PAD, bodyY, w - PAD * 2, bodyH, mouseX, mouseY);
            tooltip(p, mouseX, mouseY);
            r.popAlpha();
            toasts.render(r, width, height);
        } finally {
            r.end();
        }
    }

    private double hov(String key, boolean over) {
        Animation a = hover.computeIfAbsent(key, k -> new Animation(Durations.HOVER, Easing.OUT_CUBIC, 0));
        a.animateTo(over ? 1 : 0);
        return a.get();
    }

    private void addRegion(int x, int y, int w, int h, Runnable left, Runnable right, Runnable dbl, String tipText,
                           String key, int mx, int my) {
        Region reg = new Region(x, y, w, h, left, right, dbl, tipText, key);
        regions.add(reg);
        if (tipText != null && reg.contains(mx, my)) {
            if (!key.equals(tipKey)) {
                tipKey = key;
                tipSince = System.currentTimeMillis();
            }
            tip = tipText;
        }
    }

    // ---- header: tabs, refresh, search

    private void header(Theme p, int x, int y, int w, int mx, int my) {
        int cx = tabButton(p, Tab.ITEMS, "Items", x, y, mx, my);
        cx = tabButton(p, Tab.TRAITS, "Trait Editor", cx + GAP, y, mx, my);
        boolean loading = RealmCatalog.loading();
        iconButton(p, "refresh", "rotate-ccw", cx + GAP, y, !loading, false,
                "Reload /realm item list and trait list", () -> {
                    RealmCatalog.refresh();
                    Toasts.info("Reloading items and traits");
                }, mx, my);
        int info = cx + GAP + BTN + GAP + 2;
        String status = TraitApplier.busy() ? TraitApplier.status()
                : loading ? "Loading…" : RealmCatalog.items().size() + " items · " + RealmCatalog.traits().size() + " traits";
        r.text(r.trim(status, x + w - SEARCH_W - GAP - info), info, y + (ROW - 8) / 2,
                TraitApplier.busy() ? accent : p.textDisabled());
        search(p, x + w - SEARCH_W, y, SEARCH_W, mx, my);
    }

    private int tabButton(Theme p, Tab t, String label, int x, int y, int mx, int my) {
        int w = r.textWidth(label) + 14;
        boolean current = tab == t;
        boolean over = Hit.inside(mx, my, x, y, w, ROW);
        double h = hov("tab:" + t, over && !current);
        int bg = current ? p.surfaceActive() : ColorUtil.fade(p.surfaceHover(), h);
        if (ColorUtil.alpha(bg) > 0) r.roundedRect(x, y, w, ROW, CELL_RADIUS, bg);
        if (current) r.rect(x + 4, y + ROW - 2, w - 8, 1, accent);
        r.text(label, x + 7, y + (ROW - 8) / 2, current ? p.text() : ColorUtil.lerp(p.textMuted(), p.text(), h));
        addRegion(x, y, w, ROW, () -> switchTab(t), null, null, null, "tab:" + t, mx, my);
        return x + w;
    }

    private void search(Theme p, int x, int y, int w, int mx, int my) {
        addRegion(x, y, w, ROW, () -> {
            searchFocused = true;
            caretTime = System.currentTimeMillis();
        }, () -> setQuery(""), null, null, "search", mx, my);
        boolean over = Hit.inside(mx, my, x, y, w, ROW);
        double h = hov("search", over);
        r.roundedRect(x, y, w, ROW, CELL_RADIUS, ColorUtil.lerp(p.control(), p.surfaceHover(), h * 0.5));
        r.outline(x, y, w, ROW, searchFocused ? accent : p.border());
        Icons.magnifier(r, x + 9, y + ROW / 2, searchFocused || !query.isEmpty() ? accent : p.textMuted(), p.control());
        int tx = x + 18, ty = y + (ROW - 8) / 2, inner = w - 18 - 14;
        if (query.isEmpty()) {
            if (!searchFocused) r.text(tab == Tab.ITEMS ? "Search items" : "Search traits", tx, ty, p.textDisabled());
        } else {
            String s = query;
            while (!s.isEmpty() && r.textWidth(s) > inner) s = s.substring(1);
            r.text(s, tx, ty, p.text());
            tx += r.textWidth(s);
            boolean overClear = Hit.inside(mx, my, x + w - 14, y, 14, ROW);
            r.icon("x", x + w - 8, y + ROW / 2.0, Icons.SIZE, overClear ? p.text() : p.textMuted());
            addRegion(x + w - 14, y, 14, ROW, () -> setQuery(""), null, null, "Clear search", "search-clear", mx, my);
        }
        boolean caretOn = searchFocused && ((System.currentTimeMillis() - caretTime) / Durations.CARET_BLINK) % 2 == 0;
        if (caretOn) r.rect(tx + (query.isEmpty() ? 0 : 1), ty - 1, 1, 9, accent);
    }

    private void iconButton(Theme p, String key, String icon, int x, int y, boolean enabled, boolean active, String tipText,
                            Runnable action, int mx, int my) {
        boolean over = enabled && Hit.inside(mx, my, x, y, BTN, BTN);
        double h = hov("btn:" + key, over);
        int bg = active ? p.surfaceActive() : ColorUtil.fade(p.surfaceHover(), h);
        if (ColorUtil.alpha(bg) > 0) r.roundedRect(x, y, BTN, BTN, CELL_RADIUS, bg);
        int color = !enabled ? p.textDisabled() : active ? accent : ColorUtil.lerp(p.textMuted(), p.text(), h);
        r.icon(icon, x + BTN / 2.0, y + BTN / 2.0, Icons.SIZE, color);
        addRegion(x, y, BTN, BTN, enabled ? action : null, null, null, tipText, "btn:" + key, mx, my);
    }

    /** A text button; returns its left edge minus the gap (buttons are laid out right to left). */
    private int textButton(Theme p, String key, String label, int right, int y, boolean enabled, boolean primary,
                           String tipText, Runnable action, int mx, int my) {
        int w = r.textWidth(label) + 14, x = right - w;
        boolean over = enabled && Hit.inside(mx, my, x, y, w, BTN);
        double h = hov("tb:" + key, over);
        int bg = !enabled ? p.control()
                : primary ? ColorUtil.lerp(ColorUtil.fade(accent, 0.75), accent, h)
                : ColorUtil.lerp(p.control(), p.surfaceHover(), h);
        r.roundedRect(x, y, w, BTN, CELL_RADIUS, bg);
        int fg = !enabled ? p.textDisabled() : primary ? p.text() : ColorUtil.lerp(p.textMuted(), p.text(), h);
        r.text(label, x + 7, y + (BTN - 8) / 2, fg);
        addRegion(x, y, w, BTN, enabled ? action : null, null, null, tipText, "tb:" + key, mx, my);
        return x - GAP;
    }

    // ---------------------------------------------------------------- items tab

    private void itemsTab(Theme p, int x, int y, int w, int h, int mx, int my) {
        int detailsY = y + h - DETAILS_H;
        sidebar(p, x, y, detailsY - GAP - y, mx, my);
        int gx = x + SIDE_W + PAD;
        grid(p, gx, y, x + w - gx, detailsY - GAP - y, mx, my);
        itemDetails(p, x, detailsY, w, mx, my);
    }

    /** Group list; scrolls (wheel or its bar in the gap to the grid) when there are more groups than fit. */
    private void sidebar(Theme p, int x, int y, int h, int mx, int my) {
        sideX = x;
        sideY = y;
        sideH = h;
        int contentH = (SIDE_ROW + 2) * (1 + RealmCatalog.groups().size()) + GAP + 12 - 2;
        maxSideScroll = Math.max(0, contentH - h);
        if (sideScroll.getTarget() > maxSideScroll) sideScroll.snapTo(maxSideScroll);
        int off = (int) Math.round(sideScroll.get());
        r.pushClip(x, y, SIDE_W, h);
        int cy = sideRow(p, "side:all", "All Items", RealmCatalog.items().size(), group == null, x, y - off, y, y + h,
                () -> showGroup(null), mx, my);
        cy += GAP;
        r.text("Groups", x + 4, cy + 2, p.textDisabled());
        cy += 12;
        for (Map.Entry<String, List<String>> e : RealmCatalog.groups().entrySet()) {
            if (cy > y + h) break;
            String g = e.getKey();
            if (cy + SIDE_ROW <= y) {
                cy += SIDE_ROW + 2;
                continue;
            }
            cy = sideRow(p, "side:" + g, RealmCatalog.pretty(g), e.getValue().size(), g.equals(group), x, cy, y, y + h,
                    () -> showGroup(g), mx, my);
        }
        r.popClip();
        scrollbar(p, sideBar, x + SIDE_W + 3, y, h, contentH, off, maxSideScroll, mx, my);
    }

    private int sideRow(Theme p, String key, String label, int count, boolean current, int x, int y, int top, int bottom,
                        Runnable action, int mx, int my) {
        boolean over = Hit.inside(mx, my, x, y, SIDE_W, SIDE_ROW) && my >= top && my < bottom;
        double h = hov(key, over && !current);
        int bg = current ? p.surfaceActive() : ColorUtil.fade(p.surfaceHover(), h);
        if (ColorUtil.alpha(bg) > 0) r.roundedRect(x, y, SIDE_W, SIDE_ROW, CELL_RADIUS, bg);
        if (current) r.rect(x, y + 3, 2, SIDE_ROW - 6, accent);
        String c = String.valueOf(count);
        int cw = r.textWidth(c) + 4;
        r.text(r.trim(label, SIDE_W - 10 - cw), x + 7, y + (SIDE_ROW - 8) / 2, current || h > 0.5 ? p.text() : p.textMuted());
        r.textRight(c, x + SIDE_W - 4, y + (SIDE_ROW - 8) / 2, p.textDisabled());
        int ry = Math.max(y, top), rb = Math.min(y + SIDE_ROW, bottom); // clickable part inside the scroll clip
        if (rb > ry) addRegion(x, ry, SIDE_W, rb - ry, action, null, null, null, key, mx, my);
        return y + SIDE_ROW + 2;
    }

    private void grid(Theme p, int x, int y, int w, int h, int mx, int my) {
        int usable = w - 6;
        int cols = Math.max(1, (usable + GAP) / (TILE_W + GAP));
        int tw = (usable - (cols - 1) * GAP) / cols;
        int rows = (shown.size() + cols - 1) / cols;
        int contentH = rows * (TILE_H + GAP) - GAP;
        maxScroll = Math.max(0, contentH - h);
        if (scroll.getTarget() > maxScroll) scroll.snapTo(maxScroll);
        int off = (int) Math.round(scroll.get());

        if (shown.isEmpty()) {
            String msg = RealmCatalog.items().isEmpty()
                    ? (RealmCatalog.loading() ? "Loading /realm item list…" : "No item list yet: press reload")
                    : "No matches";
            r.textCentered(msg, x + w / 2, y + h / 2 - 4, p.textMuted());
            return;
        }
        r.pushClip(x, y, w, h);
        clipY = y;
        clipBottom = y + h;
        int first = Math.max(0, off / (TILE_H + GAP)), last = Math.min(rows - 1, (off + h) / (TILE_H + GAP));
        boolean inGrid = Hit.inside(mx, my, x, y, w, h);
        for (int row = first; row <= last; row++) {
            for (int col = 0; col < cols; col++) {
                int i = row * cols + col;
                if (i >= shown.size()) break;
                itemTile(p, shown.get(i), x + col * (tw + GAP), y + row * (TILE_H + GAP) - off, tw, inGrid, mx, my);
            }
        }
        r.popClip();
        scrollbar(p, gridBar, x + w - 2, y, h, contentH, off, maxScroll, mx, my);
    }

    /** A thin bar; {@code bar} keeps its geometry so it can be dragged (brighter while hovered or held). */
    private void scrollbar(Theme p, ScrollbarDrag bar, int x, int y, int h, int contentH, int off, double max, int mx, int my) {
        if (max <= 0) {
            bar.hide();
            return;
        }
        int barH = Math.max(12, (int) ((double) h * h / contentH));
        bar.layout(x - ScrollbarDrag.GRAB_W + 3, ScrollbarDrag.GRAB_W, y, h, barH, max);
        boolean hot = bar.dragging() || bar.over(mx, my);
        r.roundedRect(hot ? x - 1 : x, bar.thumbY(off), hot ? 3 : 2, barH, 1, hot ? p.textMuted() : p.border());
    }

    private void itemTile(Theme p, String id, int x, int y, int w, boolean inGrid, int mx, int my) {
        boolean over = inGrid && Hit.inside(mx, my, x, y, w, TILE_H);
        boolean sel = id.equals(selectedItem);
        double h = hov("i:" + id, over && !sel);
        r.roundedRect(x, y, w, TILE_H, CELL_RADIUS, sel ? p.surfaceActive() : ColorUtil.lerp(p.surface(), p.surfaceHover(), h));
        if (sel) r.rect(x, y + 4, 2, TILE_H - 8, accent);
        r.itemModel(model(id), x + 5, y + (TILE_H - 16) / 2, 16);
        String path = RealmCatalog.path(id);
        r.text(r.trim(itemName(id), w - 30), x + 25, y + 4, p.text());
        r.text(r.trim(path.substring(path.indexOf('/') + 1), w - 30), x + 25, y + 14, p.textDisabled());
        if (inGrid) {
            int top = Math.max(y, clipY), bottom = Math.min(y + TILE_H, clipBottom);
            if (bottom > top) {
                addRegion(x, top, w, bottom - top, () -> selectedItem = id, () -> give(id), () -> give(id), null,
                        "i:" + id, mx, my);
                if (Hit.inside(mx, my, x, top, w, bottom - top)) hoverItem(id);
            }
        }
    }

    /** Shows the definition tooltip of {@code id} (if the definitions know it), else the id. */
    private void hoverItem(String id) {
        String path = RealmCatalog.path(id);
        ProfileItems.View view = ProfileItems.known(path) ? ProfileItems.ofKey(path) : null;
        if (view != null && view.item() != null) tipItem = view.item();
        else {
            if (!("i:" + id).equals(tipKey)) {
                tipKey = "i:" + id;
                tipSince = System.currentTimeMillis();
            }
            tip = itemName(id) + "\n" + id + "\nDouble- or right-click: get it";
        }
    }

    private void itemDetails(Theme p, int x, int y, int w, int mx, int my) {
        r.roundedRect(x, y, w, DETAILS_H, CELL_RADIUS, p.surface());
        if (selectedItem == null) {
            r.textCentered("Click an item to select it  ·  double- or right-click gets it", x + w / 2,
                    y + (DETAILS_H - 8) / 2, p.textMuted());
            return;
        }
        String id = selectedItem;
        r.itemModel(model(id), x + 7, y + (DETAILS_H - 16) / 2, 16);
        int by = y + (DETAILS_H - BTN) / 2;
        int right = textButton(p, "get", "Get", x + w - 7, by, true, true, "/realm item get " + id, () -> give(id), mx, my);
        String amount = AMOUNTS[amountIndex] + "x";
        int aw = r.textWidth(amount) + 10, ax = right - aw;
        boolean overA = Hit.inside(mx, my, ax, by, aw, BTN);
        double ha = hov("chip:amount", overA);
        r.roundedRect(ax, by, aw, BTN, CELL_RADIUS, ColorUtil.lerp(p.control(), p.surfaceHover(), ha));
        r.text(amount, ax + 5, by + (BTN - 8) / 2, ColorUtil.lerp(p.textMuted(), p.text(), ha));
        addRegion(ax, by, aw, BTN, () -> amountIndex = Math.min(AMOUNTS.length - 1, amountIndex + 1),
                () -> amountIndex = Math.max(0, amountIndex - 1), null,
                "Amount: click / scroll up = more, right-click / scroll down = less", "chip:amount", mx, my);
        right = ax - GAP;
        right = textButton(p, "copy", "Copy ID", right, by, true, false, "Copy " + id, () -> {
            InputUtil.setClipboard(id);
            Toasts.success("Copied " + id);
        }, mx, my);
        int tx = x + 29, tw = right - tx - GAP;
        r.text(r.trim(itemName(id), tw), tx, y + 6, p.text());
        r.text(r.trim(id, tw), tx, y + 17, p.textDisabled());
    }

    // ---------------------------------------------------------------- trait tab

    private void traitsTab(Theme p, int x, int y, int w, int h, int mx, int my) {
        List<RealmItem> inv = RealmItemAdapter.inventory();
        RealmItem item = editItem(inv);
        if (item != null) {
            editSlot = item.slot();
            if (!TraitApplier.busy() && !item.traits().equals(baseline)) resetWanted(item); // applied, or edited elsewhere
        } else if (editSlot >= 0 && !TraitApplier.busy()) {
            editSlot = -1;
            editUuid = "";
        }
        int invW = SLOT * 9 + 8;
        inventory(p, inv, item, x, y, invW, mx, my);
        int ex = x + invW + PAD, ew = 190;
        editor(p, item, ex, y, ew, h, mx, my);
        int px = ex + ew + PAD;
        picker(p, item, px, y, x + w - px, h, mx, my);
    }

    private void inventory(Theme p, List<RealmItem> inv, RealmItem editing, int x, int y, int w, int mx, int my) {
        r.text("Your items", x, y + 2, p.textMuted());
        int gy = y + 14;
        Map<Integer, RealmItem> bySlot = new LinkedHashMap<>();
        for (RealmItem it : inv) bySlot.put(it.slot(), it);
        // main inventory (3 rows), then the hotbar, like the vanilla inventory
        for (int row = 0; row < 4; row++) {
            int sy = gy + row * SLOT + (row == 3 ? 4 : 0);
            for (int col = 0; col < 9; col++) {
                int slot = row < 3 ? 9 + row * 9 + col : col;
                invSlot(p, bySlot.get(slot), editing, slot, x + 4 + col * SLOT, sy, mx, my);
            }
        }
        int ty = gy + 4 * SLOT + 10;
        String[] help = {"Click a UT item to edit it.", "Applying puts it in your hand", "(hotbar: selects it, else swaps",
                "it into the selected slot)."};
        for (String line : help) {
            r.text(r.trim(line, w), x, ty, p.textDisabled());
            ty += 10;
        }
    }

    private void invSlot(Theme p, RealmItem it, RealmItem editing, int slot, int x, int y, int mx, int my) {
        boolean over = Hit.inside(mx, my, x, y, SLOT - 1, SLOT - 1);
        boolean sel = editing != null && editing.slot() == slot;
        boolean editable = it != null && it.editable();
        double h = hov("slot:" + slot, over && it != null);
        int bg = sel ? ColorUtil.fade(accent, 0.35) : ColorUtil.lerp(p.surface(), p.surfaceHover(), h);
        r.roundedRect(x, y, SLOT - 1, SLOT - 1, 2, bg);
        if (sel) r.outline(x, y, SLOT - 1, SLOT - 1, accent);
        if (slot == RealmItemAdapter.selectedSlot()) r.rect(x + 2, y + SLOT - 2, SLOT - 5, 1, p.textMuted());
        if (it == null) return;
        if (!editable) r.pushAlpha(0.35);
        r.itemIcon(it.item(), x, y);
        if (!editable) r.popAlpha();
        addRegion(x, y, SLOT - 1, SLOT - 1, () -> edit(it), null, null, null, "slot:" + slot, mx, my);
        if (over) tipItem = it.item();
    }

    private void editor(Theme p, RealmItem item, int x, int y, int w, int h, int mx, int my) {
        r.roundedRect(x, y, w, h, CELL_RADIUS, p.surface());
        if (item == null) {
            r.textCentered("Pick a UT item", x + w / 2, y + h / 2 - 10, p.textMuted());
            r.textCentered("from your inventory", x + w / 2, y + h / 2 + 2, p.textDisabled());
            return;
        }
        int cy = y + 7;
        r.roundedRect(x + 6, cy, SLOT + 2, SLOT + 2, 2, p.control());
        r.itemIcon(item.item(), x + 8, cy + 2);
        if (Hit.inside(mx, my, x + 6, cy, SLOT + 2, SLOT + 2)) tipItem = item.item();
        r.text(r.trim(RealmCatalog.pretty(item.name().replace(' ', '_')), w - 40), x + 32, cy + 1, p.text());
        String sub = RealmCatalog.path(item.type()) + (item.tierPoints() >= 0 ? " · " + item.tierPoints() + " TP" : "");
        r.text(r.trim(sub, w - 40), x + 32, cy + 12, p.textDisabled());
        cy += SLOT + 2 + 10;

        for (int i = 0; i < 3; i++) {
            slotRow(p, item, i, x + 6, cy, w - 12, mx, my);
            cy += SLOT_ROW + 4;
        }

        int by = y + h - BTN - 7;
        boolean busy = TraitApplier.busy();
        int right = textButton(p, "apply", "Apply", x + w - 6, by, changed() && !busy, true,
                "Set the changed slots with /realm item trait set", () -> {
                    String err = TraitApplier.apply(item, wanted.clone());
                    if (err != null) Toasts.error(err);
                }, mx, my);
        right = textButton(p, "reset", "Reset", right, by, changed() && !busy, false, "Undo your changes",
                () -> resetWanted(item), mx, my);
        textButton(p, "clear", "Clear All", right, by, !item.traits().isEmpty() && !busy, false,
                "/realm item trait clear", () -> {
                    String err = TraitApplier.clear(item);
                    if (err != null) Toasts.error(err);
                }, mx, my);
    }

    private void slotRow(Theme p, RealmItem item, int slot, int x, int y, int w, int mx, int my) {
        boolean active = slot == activeSlot;
        int h = SLOT_ROW;
        boolean over = Hit.inside(mx, my, x, y, w, h);
        double hv = hov("srow:" + slot, over && !active);
        int bg = active ? p.surfaceActive() : ColorUtil.lerp(p.control(), p.surfaceHover(), hv);
        r.roundedRect(x, y, w, h, CELL_RADIUS, bg);
        if (active) r.rect(x, y + 4, 2, h - 8, accent);
        r.text(SLOT_LABELS[slot], x + 7, y + 5, active ? accent : p.textMuted());

        String now = slot < item.traits().size() ? full(item.traits().get(slot)) : null;
        String want = wanted[slot];
        boolean diff = want == null ? now != null : !want.equals(now);
        Trait t = RealmCatalog.trait(want);
        String label = want == null ? "None" : traitLabel(t, want);
        r.text(r.trim(label, w - 30), x + 7, y + 17, want == null ? p.textDisabled() : diff ? accent : p.text());
        if (diff) {
            Trait before = RealmCatalog.trait(now);
            String was = "was " + (now == null ? "none" : traitLabel(before, now));
            r.text(r.trim(was, w - 14), x + 7, y + 29, p.textDisabled());
        }
        addRegion(x, y, w, h, () -> {
            activeSlot = slot;
            pickerScroll.snapTo(0);
        }, null, null, null, "srow:" + slot, mx, my);
        if (want != null) {
            int bx = x + w - 15, byy = y + 3;
            boolean overX = Hit.inside(mx, my, bx, byy, 12, 12);
            r.icon("x", bx + 6, byy + 6, Icons.SIZE - 2, overX ? p.text() : p.textDisabled());
            addRegion(bx, byy, 12, 12, () -> {
                for (int i = slot; i < 3; i++) wanted[i] = null; // later slots can't stay without this one
                activeSlot = slot;
            }, null, null, "Remove (and the slots after it)", "srm:" + slot, mx, my);
        }
    }

    private static String traitLabel(Trait t, String id) {
        if (t == null) return id.substring(id.lastIndexOf('/') + 1);
        TraitTable table = TelosData.TRAITS.get();
        String tier = table.tier(t.level());
        return t.name() + "  " + (t.level() + 1) + (tier != null ? " (" + tier + ")" : "");
    }

    private void picker(Theme p, RealmItem item, int x, int y, int w, int h, int mx, int my) {
        r.roundedRect(x, y, w, h, CELL_RADIUS, p.surface());
        if (item == null) return;
        List<Trait> options = RealmCatalog.traitsFor(item.kind(), activeSlot);
        if (options.isEmpty()) {
            String msg = RealmCatalog.traits().isEmpty()
                    ? (RealmCatalog.loading() ? "Loading trait list…" : "No trait list yet: press reload")
                    : "No traits for this slot";
            r.textCentered(msg, x + w / 2, y + h / 2 - 4, p.textMuted());
            return;
        }
        // one row per trait, its 5 levels as chips
        Map<String, List<Trait>> byBase = new LinkedHashMap<>();
        String q = query.toLowerCase(Locale.ROOT).strip();
        for (Trait t : options) {
            if (!q.isEmpty() && !t.name().toLowerCase(Locale.ROOT).contains(q) && !t.base().contains(q)) continue;
            byBase.computeIfAbsent(t.group() + "/" + t.base(), k -> new ArrayList<>()).add(t);
        }
        boolean blocked = activeSlot > 0 && wanted[activeSlot - 1] == null;
        int headY = y + 5;
        r.text(r.trim(SLOT_LABELS[activeSlot] + "  ·  " + byBase.size() + " traits", w - 12), x + 6, headY, p.textMuted());
        int ly = y + 18, lh = h - 18 - 4;
        if (blocked) {
            r.textCentered("Fill slot " + activeSlot + " first", x + w / 2, ly + lh / 2 - 4, p.textMuted());
            return;
        }
        int contentH = byBase.size() * (TRAIT_ROW + 2);
        maxPickerScroll = Math.max(0, contentH - lh);
        if (pickerScroll.getTarget() > maxPickerScroll) pickerScroll.snapTo(maxPickerScroll);
        int off = (int) Math.round(pickerScroll.get());
        r.pushClip(x, ly, w, lh);
        pickerClipY = ly;
        pickerClipBottom = ly + lh;
        int cy = ly - off;
        for (List<Trait> levels : byBase.values()) {
            if (cy + TRAIT_ROW >= ly && cy <= ly + lh) traitRow(p, levels, x + 4, cy, w - 12, mx, my);
            cy += TRAIT_ROW + 2;
        }
        r.popClip();
        scrollbar(p, pickerBar, x + w - 4, ly, lh, contentH, off, maxPickerScroll, mx, my);
    }

    private void traitRow(Theme p, List<Trait> levels, int x, int y, int w, int mx, int my) {
        Trait first = levels.getFirst();
        boolean rowHas = false;
        for (Trait t : levels) if (t.id().equals(wanted[activeSlot])) rowHas = true;
        boolean overRow = Hit.inside(mx, my, x, y, w, TRAIT_ROW) && my >= pickerClipY && my < pickerClipBottom;
        double hv = hov("trow:" + first.group() + first.base(), overRow);
        int bg = rowHas ? p.surfaceActive() : ColorUtil.fade(p.surfaceHover(), hv);
        if (ColorUtil.alpha(bg) > 0) r.roundedRect(x, y, w, TRAIT_ROW, CELL_RADIUS, bg);
        int chipW = 15, chipsW = levels.size() * (chipW + 2);
        r.text(r.trim(first.name(), w - chipsW - 10), x + 5, y + (TRAIT_ROW - 8) / 2,
                first.base().startsWith("negative_") ? p.textMuted() : p.text());
        int cx = x + w - chipsW;
        TraitTable table = TelosData.TRAITS.get();
        for (Trait t : levels) {
            boolean sel = t.id().equals(wanted[activeSlot]);
            int cy = y + 2, ch = TRAIT_ROW - 4;
            boolean over = Hit.inside(mx, my, cx, cy, chipW, ch) && my >= pickerClipY && my < pickerClipBottom;
            double h = hov("chip:" + t.id(), over && !sel);
            int cbg = sel ? accent : ColorUtil.lerp(p.control(), p.surfaceHover(), h);
            r.roundedRect(cx, cy, chipW, ch, 2, cbg);
            String tier = table.tier(t.level());
            String label = tier != null ? tier : String.valueOf(t.level() + 1);
            r.textCentered(label, cx + chipW / 2 + 1, cy + (ch - 8) / 2, sel ? p.text() : ColorUtil.lerp(p.textMuted(), p.text(), h));
            int top = Math.max(cy, pickerClipY), bottom = Math.min(cy + ch, pickerClipBottom);
            if (bottom > top) {
                addRegion(cx, top, chipW, bottom - top, () -> wanted[activeSlot] = t.id(), null, null,
                        traitTip(t, tier), "chip:" + t.id(), mx, my);
            }
            cx += chipW + 2;
        }
    }

    private static String traitTip(Trait t, String tier) {
        StringBuilder sb = new StringBuilder(t.name()).append("  ").append(t.level() + 1);
        if (tier != null) sb.append(" (").append(tier).append(')');
        TraitTable.Trait info = TelosData.TRAITS.get().get(t.name());
        if (info != null && tier != null) {
            String d = info.describe(tier);
            // wrap the description at ~40 characters
            StringBuilder line = new StringBuilder();
            for (String word : d.split(" ")) {
                if (line.length() + word.length() > 40) {
                    sb.append('\n').append(line.toString().strip());
                    line.setLength(0);
                }
                line.append(word).append(' ');
            }
            if (!line.isEmpty()) sb.append('\n').append(line.toString().strip());
        }
        sb.append('\n').append(t.id());
        return sb.toString();
    }

    // ---- tooltip

    private void tooltip(Theme p, int mx, int my) {
        if (tipItem != null) {
            r.itemTooltip(tipItem, mx, my);
            return;
        }
        if (tip == null) {
            tipKey = null;
            return;
        }
        if (System.currentTimeMillis() - tipSince < Durations.TOOLTIP_DELAY) return;
        String[] lines = tip.split("\n");
        int w = 0;
        for (String l : lines) w = Math.max(w, r.textWidth(l));
        w = Math.min(w, width - 16);
        int h = lines.length * 10 + 6, bw = w + 8;
        int x = Math.clamp(mx + 8, 2, Math.max(2, width - bw - 2)), y = my + 12;
        if (y + h > height - 2) y = my - h - 4;
        r.nextLayer();
        r.roundedRect(x, y, bw, h, CELL_RADIUS, p.panel());
        r.outline(x, y, bw, h, p.border());
        for (int i = 0; i < lines.length; i++) {
            r.text(r.trim(lines[i], w), x + 4, y + 4 + i * 10, i == 0 ? p.text() : p.textMuted());
        }
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mx = event.x(), my = event.y();
        int button = event.button();
        if (button == MouseButton.LEFT) {
            double grid = gridBar.press(mx, my, scroll.get());
            if (!Double.isNaN(grid)) {
                scroll.snapTo(grid);
                searchFocused = false;
                return true;
            }
            double picker = pickerBar.press(mx, my, pickerScroll.get());
            if (!Double.isNaN(picker)) {
                pickerScroll.snapTo(picker);
                searchFocused = false;
                return true;
            }
            double side = sideBar.press(mx, my, sideScroll.get());
            if (!Double.isNaN(side)) {
                sideScroll.snapTo(side);
                searchFocused = false;
                return true;
            }
        }
        for (int i = regions.size() - 1; i >= 0; i--) {
            Region reg = regions.get(i);
            if (!reg.contains(mx, my)) continue;
            boolean onSearch = reg.key().startsWith("search");
            if (button == MouseButton.LEFT) {
                if (doubleClick && reg.dbl() != null) reg.dbl().run();
                else if (reg.left() != null) reg.left().run();
            } else if (button == MouseButton.RIGHT && reg.right() != null) {
                reg.right().run();
            }
            if (!onSearch) searchFocused = false;
            return true;
        }
        searchFocused = false;
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (gridBar.dragging()) {
            scroll.snapTo(gridBar.drag(event.y()));
            return true;
        }
        if (pickerBar.dragging()) {
            pickerScroll.snapTo(pickerBar.drag(event.y()));
            return true;
        }
        if (sideBar.dragging()) {
            sideScroll.snapTo(sideBar.drag(event.y()));
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (event.button() == MouseButton.LEFT && (gridBar.release() | pickerBar.release() | sideBar.release())) return true;
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY == 0) return false;
        for (int i = regions.size() - 1; i >= 0; i--) {
            Region reg = regions.get(i);
            if (reg.contains(mouseX, mouseY) && reg.key().equals("chip:amount")) {
                Runnable a = scrollY > 0 ? reg.left() : reg.right();
                if (a != null) a.run();
                return true;
            }
        }
        if (tab == Tab.ITEMS && sideH > 0 && Hit.inside(mouseX, mouseY, sideX, sideY, SIDE_W + PAD, sideH)) {
            sideScroll.animateTo(Math.clamp(sideScroll.getTarget() - scrollY * (SIDE_ROW + 2) * 2, 0, maxSideScroll));
        } else if (tab == Tab.ITEMS) {
            scroll.animateTo(Math.clamp(scroll.getTarget() - scrollY * (TILE_H + GAP) * 1.5, 0, maxScroll));
        } else {
            pickerScroll.animateTo(Math.clamp(pickerScroll.getTarget() - scrollY * (TRAIT_ROW + 2) * 2, 0, maxPickerScroll));
        }
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        boolean ctrl = (event.modifiers() & CTRL_MASK) != 0;
        if (key == InputUtil.KEY_ESCAPE) {
            if (!query.isEmpty()) {
                setQuery("");
                return true;
            }
            if (searchFocused) {
                searchFocused = false;
                return true;
            }
            return super.keyPressed(event); // closes
        }
        if (key == InputUtil.KEY_TAB) {
            switchTab(tab == Tab.ITEMS ? Tab.TRAITS : Tab.ITEMS);
            return true;
        }
        if (ctrl && key == InputUtil.KEY_F) {
            searchFocused = true;
            caretTime = System.currentTimeMillis();
            return true;
        }
        if (searchFocused) {
            caretTime = System.currentTimeMillis();
            if (key == InputUtil.KEY_BACKSPACE) {
                if (ctrl) setQuery("");
                else if (!query.isEmpty()) setQuery(query.substring(0, query.offsetByCodePoints(query.length(), -1)));
            } else if (key == InputUtil.KEY_ENTER) {
                searchFocused = false;
                if (tab == Tab.ITEMS && selectedItem == null && !shown.isEmpty()) selectedItem = shown.getFirst();
            } else if (ctrl && key == InputUtil.KEY_V) {
                append(InputUtil.getClipboard().replaceAll("[\\r\\n\\t]", " "));
            }
            return true;
        }
        if (key == InputUtil.KEY_ENTER && tab == Tab.ITEMS && selectedItem != null) {
            give(selectedItem);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        int cp = event.codepoint();
        if (Character.isISOControl(cp)) return false;
        if (!searchFocused) {
            if (Character.isWhitespace(cp)) return true;
            searchFocused = true; // type-to-search
        }
        append(new String(Character.toChars(cp)));
        return true;
    }

    private void append(String text) {
        String next = (query + text).toLowerCase(Locale.ROOT);
        if (next.codePointCount(0, next.length()) > MAX_QUERY) next = next.substring(0, next.offsetByCodePoints(0, MAX_QUERY));
        setQuery(next);
    }
}
