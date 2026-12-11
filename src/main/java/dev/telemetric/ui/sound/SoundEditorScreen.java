package dev.telemetric.ui.sound;

import dev.telemetric.Telemetric;
import dev.telemetric.game.FileDialogs;
import dev.telemetric.game.SoundEditorAdapter;
import dev.telemetric.input.InputUtil;
import dev.telemetric.module.impl.visual.SoundEditorModule;
import dev.telemetric.sound.SoundCatalog;
import dev.telemetric.sound.SoundCatalog.Folder;
import dev.telemetric.sound.SoundCatalog.SoundInfo;
import dev.telemetric.sound.SoundCatalog.Variant;
import dev.telemetric.sound.SoundEdit;
import dev.telemetric.sound.SoundEdits;
import dev.telemetric.sound.SoundRecorder;
import dev.telemetric.module.impl.visual.SoundFinderModule;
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

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Sound Editor: a file-explorer for every sound event (vanilla + server resource pack). Sidebar (All Sounds,
 * Edited, Server Pack, one entry per namespace), breadcrumb, search, a grid of folder / sound tiles, and a details bar
 * for the selected sound: its id, the resource-pack file it plays (and which pack that is), play / play original /
 * stop, replace with a file or another sound, mute, reset, volume and pitch.
 * <p>
 * Click selects, double- or right-click plays, typing searches, Backspace goes up a folder, Esc clears the search /
 * cancels picking / closes. Opened from the ClickGUI, Esc goes back there.
 */
public class SoundEditorScreen extends Screen {

    private static final int PAD = 6, GAP = 4, ROW = 16, SIDE_W = 92, SIDE_ROW = 16, TILE_W = 96, TILE_H = 30,
            DETAILS_H = 44, BTN = 16, SEARCH_W = 132, RADIUS = 4, CELL_RADIUS = 3, MAX_W = 620, MAX_H = 400;
    private static final int CTRL_MASK = 0x0002, MAX_QUERY = 64;

    private enum View { FOLDER, EDITED, SERVER, RECORDED }

    /** A clickable area from the last frame (render and input use the same rectangles). */
    private record Region(int x, int y, int w, int h, Runnable left, Runnable right, Runnable dbl, String tip, String key) {
        boolean contains(double mx, double my) {
            return Hit.inside(mx, my, x, y, w, h);
        }
    }

    /** What the grid shows: folders first, then sounds. */
    private record Entry(Folder folder, SoundInfo sound) {}

    private static String lastPath = "";
    private static View lastView = View.FOLDER;
    /** Sound Finder sort: most played first instead of newest first. */
    private static boolean sortByCount;
    private int recorderVersion = -1;

    private final boolean returnToGui;
    private final Render2D r = new Render2D();
    private final Animation open = new Animation(Durations.SCREEN, Easing.OUT_CUBIC, 0);
    private final Animation scroll = new Animation(Durations.STANDARD, Easing.OUT_CUBIC, 0);
    private final ScrollbarDrag bar = new ScrollbarDrag();
    private final Map<String, Animation> hover = new HashMap<>();
    private final ToastRenderer toasts = new ToastRenderer(() -> Telemetric.get().theme().palette());
    private final List<Region> regions = new ArrayList<>();

    private SoundCatalog catalog;
    private Folder cwd;
    private View view = View.FOLDER;
    private String query = "";
    private boolean searchFocused = true;
    private long caretTime = System.currentTimeMillis();
    private final List<Entry> entries = new ArrayList<>();
    private int entriesVersion = -1;
    private SoundInfo selected;
    /** "Replace with another sound": the sound being replaced while you pick the one to play instead. */
    private SoundInfo pickFor;
    private int variantShown;
    private double maxScroll;
    private int clipY, clipBottom, sideBottom;
    private String tipKey;
    private long tipSince;
    private String tip;

    public SoundEditorScreen(boolean returnToGui) {
        super(Component.literal("Sound Editor"));
        this.returnToGui = returnToGui;
        open.animateTo(1);
    }

    /** Opens the editor. When it's called from the ClickGUI, Esc goes back there. */
    public static void open() {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> mc.setScreen(new SoundEditorScreen(mc.screen instanceof ClickGuiScreen)));
    }

    /** Opens the editor on the Sound Finder view (the sounds recorded by the Sound Finder module). */
    public static void openFinder() {
        lastView = View.RECORDED;
        open();
    }

    @Override
    protected void init() {
        if (catalog == null) {
            catalog = SoundEditorAdapter.catalog();
            view = lastView;
            cwd = catalog.folder(lastPath.isEmpty() ? List.of() : List.of(lastPath.split("/")));
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void removed() {
        SoundEditorAdapter.stop();
        super.removed();
    }

    @Override
    public void onClose() {
        SoundEditorAdapter.stop();
        lastPath = String.join("/", cwd.path());
        lastView = view;
        Minecraft.getInstance().setScreen(returnToGui ? new ClickGuiScreen() : null);
    }

    // ---------------------------------------------------------------- data

    private void markDirty() {
        entriesVersion = -1;
    }

    private void rebuild() {
        entries.clear();
        List<SoundInfo> pool;
        switch (view) {
            case EDITED -> pool = edited();
            case SERVER -> pool = server();
            case RECORDED -> pool = recorded();
            default -> pool = null;
        }
        if (!query.isBlank()) {
            if (pool == null) pool = cwd.parent == null ? catalog.all() : collect(cwd, new ArrayList<>());
            for (SoundInfo s : catalog.search(query, pool)) entries.add(new Entry(null, s));
        } else if (pool != null) {
            for (SoundInfo s : pool) entries.add(new Entry(null, s));
        } else {
            for (Folder f : cwd.folders.values()) entries.add(new Entry(f, null));
            for (SoundInfo s : cwd.sounds) entries.add(new Entry(null, s));
        }
        entriesVersion = SoundEdits.version();
        recorderVersion = SoundRecorder.version();
    }

    private List<SoundInfo> recorded() {
        List<SoundInfo> out = new ArrayList<>();
        for (SoundRecorder.Heard h : sortByCount ? SoundRecorder.mostPlayed() : SoundRecorder.newestFirst()) {
            SoundInfo s = catalog.find(h.id());
            out.add(s != null ? s : new SoundInfo(h.id(), "", List.of()));
        }
        return out;
    }

    private void toggleRecording() {
        SoundFinderModule m = Telemetric.get().modules().get(SoundFinderModule.class);
        if (m != null) m.toggleByUser();
    }

    private static List<SoundInfo> collect(Folder f, List<SoundInfo> out) {
        out.addAll(f.sounds);
        for (Folder c : f.folders.values()) collect(c, out);
        return out;
    }

    private List<SoundInfo> edited() {
        List<SoundInfo> out = new ArrayList<>();
        for (String id : SoundEdits.all().keySet()) {
            SoundInfo s = catalog.find(id);
            out.add(s != null ? s : new SoundInfo(id, "", List.of())); // edits for sounds not loaded right now
        }
        return out;
    }

    private List<SoundInfo> server() {
        List<SoundInfo> out = new ArrayList<>();
        for (SoundInfo s : catalog.all()) if (s.fromServer()) out.add(s);
        return out;
    }

    private void navigate(Folder f) {
        view = View.FOLDER;
        cwd = f;
        setQuery("");
        scroll.snapTo(0);
        markDirty();
    }

    private void showView(View v) {
        view = v;
        cwd = catalog.root();
        setQuery("");
        scroll.snapTo(0);
        markDirty();
    }

    private void setQuery(String q) {
        if (q.equals(query)) return;
        query = q;
        caretTime = System.currentTimeMillis();
        scroll.snapTo(0);
        markDirty();
    }

    private void select(SoundInfo s) {
        if (selected != s) variantShown = 0;
        selected = s;
    }

    // ---------------------------------------------------------------- actions

    private void play(SoundInfo s, boolean original) {
        if (!SoundEditorAdapter.play(s.id(), original)) Toasts.error("Sound isn't loaded right now");
    }

    private void onTileClick(SoundInfo s) {
        if (pickFor != null) {
            if (s.id().equals(pickFor.id())) {
                Toasts.error("Pick a different sound");
                return;
            }
            SoundEdit old = SoundEdits.get(pickFor.id());
            SoundEdit edit = SoundEdit.sound(pickFor.id(), s.id());
            if (old != null && old.kind() != SoundEdit.Kind.MUTE) edit = edit.withVolume(old.volume()).withPitch(old.pitch());
            SoundEdits.put(edit);
            Toasts.success(pickFor.name() + " now plays " + s.name());
            select(pickFor);
            pickFor = null;
            return;
        }
        select(s);
    }

    private void replaceWithFile(SoundInfo s) {
        Minecraft mc = Minecraft.getInstance();
        FileDialogs.open("Replacement for " + s.id(), new String[]{"*.ogg", "*.wav", "*.mp3"}, "Audio (OGG, WAV, MP3)", path -> {
            byte[] data;
            try {
                if (Files.size(path) > SoundEdits.MAX_FILE_BYTES) {
                    mc.execute(() -> Toasts.error("File is larger than 15 MB"));
                    return;
                }
                data = Files.readAllBytes(path);
            } catch (IOException e) {
                mc.execute(() -> Toasts.error("Could not read that file"));
                return;
            }
            String label = path.getFileName().toString();
            String shown = label.length() > 64 ? label.substring(0, 64) : label;
            mc.execute(() -> {
                try {
                    String stored = SoundEdits.storeAudio(data);
                    SoundEdits.put(SoundEdit.file(s.id(), stored, shown));
                    Toasts.success(s.name() + " replaced");
                } catch (IOException e) {
                    Toasts.error(e.getMessage());
                }
            });
        });
    }

    /** One 5 % step of volume or pitch; an unedited sound gets an Adjust edit (the original, only louder/quieter/higher/lower). */
    private void nudge(String id, SoundEdit e, boolean volume, int dir) {
        if (e == null) e = SoundEdit.adjust(id, 1f, 1f);
        if (volume) SoundEdits.put(e.withVolume(Math.round(e.volume() * 20 + dir) / 20f));
        else SoundEdits.put(e.withPitch(Math.round(e.pitch() * 20 + dir) / 20f));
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
        if (entriesVersion != SoundEdits.version()
                || (view == View.RECORDED && recorderVersion != SoundRecorder.version())) rebuild();
        regions.clear();
        tip = null;
        if (!bar.dragging()) bar.hide();
        r.begin(graphics, mod.theme().textShadow());
        try {
            r.pushAlpha(open.get());
            int w = Math.min(width - 16, MAX_W), h = Math.min(height - 16, MAX_H);
            int x = (width - w) / 2, y = (height - h) / 2 + (int) Math.round((1 - open.get()) * 4);
            if (mod.theme().shadows()) r.shadow(x, y, w, h, RADIUS, p.shadow(), Layout.SHADOW_SIZE);
            r.roundedRect(x, y, w, h, RADIUS, p.panel());
            r.outline(x, y, w, h, p.border());

            int bodyY = y + PAD + ROW + PAD;
            int detailsY = y + h - PAD - DETAILS_H;
            header(p, x + PAD, y + PAD, w - PAD * 2, mouseX, mouseY);
            sidebar(p, x + PAD, bodyY, detailsY - GAP - bodyY, mouseX, mouseY);
            int gx = x + PAD + SIDE_W + PAD;
            grid(p, gx, bodyY, x + w - PAD - gx, detailsY - GAP - bodyY, mouseX, mouseY);
            details(p, x + PAD, detailsY, w - PAD * 2, mouseX, mouseY);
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

    // ---- header: back, breadcrumb, toolbar, search

    private void header(Theme p, int x, int y, int w, int mx, int my) {
        boolean canGoUp = view != View.FOLDER || cwd.parent != null || !query.isEmpty();
        iconButton(p, "back", "chevron-left", x, y, canGoUp, false, "Back (Backspace)", this::goUp, mx, my);

        int searchX = x + w - SEARCH_W;
        breadcrumb(p, x + BTN + GAP + 2, y, searchX - GAP - (x + BTN + GAP + 2), mx, my);
        search(p, searchX, y, SEARCH_W, mx, my);
    }

    private void goUp() {
        if (!query.isEmpty()) setQuery("");
        else if (view != View.FOLDER) showView(View.FOLDER);
        else if (cwd.parent != null) navigate(cwd.parent);
    }

    private void breadcrumb(Theme p, int x, int y, int w, int mx, int my) {
        int ty = y + (ROW - 8) / 2;
        if (!query.isEmpty()) {
            r.text(r.trim("Results for \"" + query + "\" (" + entries.size() + ")", w), x, ty, p.text());
            return;
        }
        if (view == View.RECORDED) {
            finderBar(p, x, y, w, mx, my);
            return;
        }
        if (view != View.FOLDER) {
            r.text((view == View.EDITED ? "Edited" : "Server Pack") + "  " + entries.size(), x, ty, p.text());
            return;
        }
        List<Folder> chain = new ArrayList<>();
        for (Folder f = cwd; f != null; f = f.parent) chain.addFirst(f);
        // drop leading parts until it fits
        int start = 0;
        while (start < chain.size() - 1 && crumbWidth(chain, start) > w) start++;
        int cx = x;
        if (start > 0) {
            r.text("…", cx, ty, p.textMuted());
            cx += r.textWidth("…") + 2;
        }
        for (int i = start; i < chain.size(); i++) {
            Folder f = chain.get(i);
            String label = f.parent == null ? "All Sounds" : f.name;
            boolean last = i == chain.size() - 1;
            int tw = r.textWidth(label);
            if (last) {
                r.text(r.trim(label, x + w - cx), cx, ty, p.text());
            } else {
                boolean over = Hit.inside(mx, my, cx - 1, y, tw + 2, ROW);
                r.text(label, cx, ty, ColorUtil.lerp(p.textMuted(), p.text(), hov("crumb:" + i, over)));
                addRegion(cx - 1, y, tw + 2, ROW, () -> navigate(f), null, () -> {}, null, "crumb", mx, my);
                cx += tw + 2;
                r.icon("chevron-right", cx + 4, y + ROW / 2.0, Icons.SIZE, p.textDisabled());
                cx += 10;
            }
        }
    }

    /** Sound Finder header: record on/off, sort, clear, then the count and state. */
    private void finderBar(Theme p, int x, int y, int w, int mx, int my) {
        boolean rec = SoundRecorder.recording();
        boolean over = Hit.inside(mx, my, x, y, BTN, BTN);
        double h = hov("btn:rec", over);
        int bg = rec ? p.surfaceActive() : ColorUtil.fade(p.surfaceHover(), h);
        if (ColorUtil.alpha(bg) > 0) r.roundedRect(x, y, BTN, BTN, CELL_RADIUS, bg);
        r.circle(x + BTN / 2.0, y + BTN / 2.0, rec ? 3.5 : 3, rec ? p.accent() : ColorUtil.lerp(p.textMuted(), p.text(), h));
        addRegion(x, y, BTN, BTN, this::toggleRecording, null, null,
                rec ? "Stop recording" : "Start recording (turns on the Sound Finder module)", "btn:rec", mx, my);
        int cx = x + BTN + GAP;

        String sort = sortByCount ? "Most played" : "Newest";
        int sw = r.textWidth(sort) + 10;
        boolean overSort = Hit.inside(mx, my, cx, y, sw, BTN);
        double hs = hov("chip:sort", overSort);
        r.roundedRect(cx, y, sw, BTN, CELL_RADIUS, ColorUtil.lerp(p.control(), p.surfaceHover(), hs));
        r.text(sort, cx + 5, y + (BTN - 8) / 2, ColorUtil.lerp(p.textMuted(), p.text(), hs));
        Runnable flip = () -> {
            sortByCount = !sortByCount;
            scroll.snapTo(0);
            markDirty();
        };
        addRegion(cx, y, sw, BTN, flip, flip, null, "Sort: newest first / most played first", "chip:sort", mx, my);
        cx += sw + GAP;

        iconButton(p, "finder-clear", "x", cx, y, SoundRecorder.size() > 0, false, "Clear the list", () -> {
            SoundRecorder.clear();
            if (selected != null && view == View.RECORDED) selected = null;
        }, mx, my);
        cx += BTN + GAP + 2;

        int n = entries.size();
        String label = n + (n == 1 ? " sound" : " sounds") + "  ·  " + (rec ? "Recording" : "Stopped");
        r.text(r.trim(label, x + w - cx), cx, y + (ROW - 8) / 2, rec ? p.accent() : p.textMuted());
    }

    private int crumbWidth(List<Folder> chain, int start) {
        int total = start > 0 ? r.textWidth("…") + 2 : 0;
        for (int i = start; i < chain.size(); i++) {
            Folder f = chain.get(i);
            total += r.textWidth(f.parent == null ? "All Sounds" : f.name) + 12;
        }
        return total;
    }

    private void search(Theme p, int x, int y, int w, int mx, int my) {
        addRegion(x, y, w, ROW, () -> {
            searchFocused = true;
            caretTime = System.currentTimeMillis();
        }, () -> setQuery(""), null, null, "search", mx, my);
        boolean over = Hit.inside(mx, my, x, y, w, ROW);
        double h = hov("search", over);
        r.roundedRect(x, y, w, ROW, CELL_RADIUS, ColorUtil.lerp(p.control(), p.surfaceHover(), h * 0.5));
        r.outline(x, y, w, ROW, searchFocused ? p.accent() : p.border());
        Icons.magnifier(r, x + 9, y + ROW / 2, searchFocused || !query.isEmpty() ? p.accent() : p.textMuted(), p.control());
        int tx = x + 18, ty = y + (ROW - 8) / 2, inner = w - 18 - 14;
        if (query.isEmpty()) {
            if (!searchFocused) r.text("Search sounds", tx, ty, p.textDisabled());
        } else {
            String shown = query;
            while (!shown.isEmpty() && r.textWidth(shown) > inner) shown = shown.substring(1);
            r.text(shown, tx, ty, p.text());
            tx += r.textWidth(shown);
            boolean overClear = Hit.inside(mx, my, x + w - 14, y, 14, ROW);
            r.icon("x", x + w - 8, y + ROW / 2.0, Icons.SIZE, overClear ? p.text() : p.textMuted());
            addRegion(x + w - 14, y, 14, ROW, () -> setQuery(""), null, null, "Clear search", "search-clear", mx, my);
        }
        boolean caretOn = searchFocused && ((System.currentTimeMillis() - caretTime) / Durations.CARET_BLINK) % 2 == 0;
        if (caretOn) r.rect(tx + (query.isEmpty() ? 0 : 1), ty - 1, 1, 9, p.accent());
    }

    private void iconButton(Theme p, String key, String icon, int x, int y, boolean enabled, boolean active, String tipText,
                            Runnable action, int mx, int my) {
        boolean over = enabled && Hit.inside(mx, my, x, y, BTN, BTN);
        double h = hov("btn:" + key, over);
        int bg = active ? p.surfaceActive() : ColorUtil.fade(p.surfaceHover(), h);
        if (ColorUtil.alpha(bg) > 0) r.roundedRect(x, y, BTN, BTN, CELL_RADIUS, bg);
        int color = !enabled ? p.textDisabled() : active ? p.accent() : ColorUtil.lerp(p.textMuted(), p.text(), h);
        r.icon(icon, x + BTN / 2.0, y + BTN / 2.0, Icons.SIZE, color);
        addRegion(x, y, BTN, BTN, enabled ? action : null, null, null, tipText, "btn:" + key, mx, my);
    }

    // ---- sidebar

    private void sidebar(Theme p, int x, int y, int h, int mx, int my) {
        r.pushClip(x, y, SIDE_W, h);
        sideBottom = y + h;
        int cy = y;
        cy = sideRow(p, "side:all", "folder", "All Sounds", catalog.all().size(),
                view == View.FOLDER && cwd.parent == null && query.isEmpty(), x, cy, () -> navigate(catalog.root()), mx, my);
        cy = sideRow(p, "side:edited", "file-music", "Edited", SoundEdits.all().size(), view == View.EDITED, x, cy,
                () -> showView(View.EDITED), mx, my);
        cy = sideRow(p, "side:server", "server", "Server Pack", -1, view == View.SERVER, x, cy,
                () -> showView(View.SERVER), mx, my);
        cy = sideRow(p, "side:finder", "volume-2", "Sound Finder", SoundRecorder.size(), view == View.RECORDED, x, cy,
                () -> showView(View.RECORDED), mx, my);
        cy += GAP;
        r.text("Namespaces", x + 4, cy + 2, p.textDisabled());
        cy += 12;
        for (Folder ns : catalog.root().folders.values()) {
            boolean current = view == View.FOLDER && cwd != catalog.root() && cwd.path().getFirst().equals(ns.name);
            cy = sideRow(p, "ns:" + ns.name, "folder", ns.name, ns.total(), current, x, cy, () -> navigate(ns), mx, my);
            if (cy > y + h) break;
        }
        r.popClip();
    }

    private int sideRow(Theme p, String key, String icon, String label, int count, boolean current, int x, int y,
                        Runnable action, int mx, int my) {
        boolean over = Hit.inside(mx, my, x, y, SIDE_W, SIDE_ROW);
        double h = hov(key, over && !current);
        int bg = current ? p.surfaceActive() : ColorUtil.fade(p.surfaceHover(), h);
        if (ColorUtil.alpha(bg) > 0) r.roundedRect(x, y, SIDE_W, SIDE_ROW, CELL_RADIUS, bg);
        if (current) r.rect(x, y + 3, 2, SIDE_ROW - 6, p.accent());
        r.icon(icon, x + 10, y + SIDE_ROW / 2.0, Icons.SIZE, current ? p.accent() : p.textMuted());
        String c = count >= 0 ? String.valueOf(count) : "";
        int cw = c.isEmpty() ? 0 : r.textWidth(c) + 4;
        r.text(r.trim(label, SIDE_W - 22 - cw), x + 18, y + (SIDE_ROW - 8) / 2, current || h > 0.5 ? p.text() : p.textMuted());
        if (!c.isEmpty()) r.textRight(c, x + SIDE_W - 4, y + (SIDE_ROW - 8) / 2, p.textDisabled());
        if (y + SIDE_ROW <= sideBottom) addRegion(x, y, SIDE_W, SIDE_ROW, action, null, null, null, key, mx, my);
        return y + SIDE_ROW + 2;
    }

    // ---- grid

    private void grid(Theme p, int x, int y, int w, int h, int mx, int my) {
        int usable = w - 6; // room for the scrollbar
        int cols = Math.max(1, (usable + GAP) / (TILE_W + GAP));
        int tw = (usable - (cols - 1) * GAP) / cols;
        int rows = (entries.size() + cols - 1) / cols;
        int contentH = rows * (TILE_H + GAP) - GAP;
        maxScroll = Math.max(0, contentH - h);
        if (scroll.getTarget() > maxScroll) scroll.snapTo(maxScroll);
        int off = (int) Math.round(scroll.get());

        if (entries.isEmpty()) {
            String msg = !query.isEmpty() ? "No matches"
                    : view == View.RECORDED ? (SoundRecorder.recording() ? "Recording… sounds that play show up here"
                            : "Press the record button to catch every sound that plays")
                    : view == View.EDITED ? "No edits yet"
                    : view == View.SERVER ? "No server pack sounds" : "Empty folder";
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
                if (i >= entries.size()) break;
                int tx = x + col * (tw + GAP), ty = y + row * (TILE_H + GAP) - off;
                Entry e = entries.get(i);
                if (e.folder() != null) folderTile(p, e.folder(), tx, ty, tw, inGrid, mx, my);
                else soundTile(p, e.sound(), tx, ty, tw, inGrid, mx, my);
            }
        }
        r.popClip();
        if (maxScroll > 0) {
            int barH = Math.max(12, (int) ((double) h * h / (contentH)));
            bar.layout(x + w - 5, 6, y, h, barH, maxScroll);
            boolean hot = bar.dragging() || bar.over(mx, my);
            r.roundedRect(hot ? x + w - 3 : x + w - 2, bar.thumbY(off), hot ? 3 : 2, barH, 1, hot ? p.textMuted() : p.border());
        }
    }

    private void folderTile(Theme p, Folder f, int x, int y, int w, boolean inGrid, int mx, int my) {
        boolean over = inGrid && Hit.inside(mx, my, x, y, w, TILE_H);
        double h = hov("f:" + f.path(), over);
        r.roundedRect(x, y, w, TILE_H, CELL_RADIUS, ColorUtil.lerp(p.surface(), p.surfaceHover(), h));
        r.icon("folder", x + 11, y + TILE_H / 2.0, Icons.SIZE + 2, ColorUtil.lerp(p.textMuted(), p.accent(), h));
        r.text(r.trim(f.name, w - 26), x + 22, y + 6, p.text());
        r.text(r.trim(f.total() + (f.total() == 1 ? " sound" : " sounds"), w - 26), x + 22, y + 17, p.textDisabled());
        if (inGrid) tileRegion(x, y, w, () -> navigate(f), null, () -> {}, null, "f", mx, my);
    }

    private void soundTile(Theme p, SoundInfo s, int x, int y, int w, boolean inGrid, int mx, int my) {
        boolean over = inGrid && Hit.inside(mx, my, x, y, w, TILE_H);
        boolean sel = s == selected || (selected != null && s.id().equals(selected.id()));
        boolean picking = pickFor != null;
        double h = hov("s:" + s.id(), over && !sel);
        int bg = sel ? p.surfaceActive() : ColorUtil.lerp(p.surface(), p.surfaceHover(), h);
        r.roundedRect(x, y, w, TILE_H, CELL_RADIUS, bg);
        if (sel) r.rect(x, y + 4, 2, TILE_H - 8, p.accent());
        else if (picking && over) r.outline(x, y, w, TILE_H, p.accent());
        SoundEdit edit = SoundEdits.get(s.id());
        String icon = edit == null ? "music" : edit.kind() == SoundEdit.Kind.MUTE ? "volume-x"
                : edit.kind() == SoundEdit.Kind.ADJUST ? "volume-2" : "file-music";
        r.icon(icon, x + 11, y + TILE_H / 2.0, Icons.SIZE + 2, edit != null ? p.accent() : ColorUtil.lerp(p.textMuted(), p.text(), h));
        int textW = w - 26 - (s.fromServer() ? 10 : 0);
        String name = !query.isEmpty() || view != View.FOLDER ? SoundEdit.shortId(s.id()) : s.name();
        SoundRecorder.Heard heard = view == View.RECORDED ? SoundRecorder.get(s.id()) : null;
        int nameW = textW;
        if (heard != null) { // play count, right-aligned
            String cnt = "×" + heard.count();
            nameW -= r.textWidth(cnt) + 4;
            r.textRight(cnt, x + w - 4 - (s.fromServer() ? 10 : 0), y + 6, p.accent());
        }
        r.text(r.trim(name, nameW), x + 22, y + 6, p.text());
        String second = heard != null ? (edit != null ? edit.describe() : SoundRecorder.ago(heard.lastMs()))
                : edit != null ? edit.describe()
                : !s.subtitle().isEmpty() ? s.subtitle()
                : s.variants().isEmpty() ? "Not loaded" : s.variants().size() + (s.variants().size() == 1 ? " file" : " files");
        r.text(r.trim(second, textW), x + 22, y + 17, edit != null ? p.accent() : p.textDisabled());
        if (s.fromServer()) r.icon("server", x + w - 8, y + TILE_H / 2.0, Icons.SIZE - 2, p.textDisabled());
        if (inGrid) {
            String tipText = s.fromServer() ? s.id() + "\nFrom the server resource pack" : s.id();
            if (heard != null) tipText += "\nPlayed " + heard.count() + "× · last " + SoundRecorder.ago(heard.lastMs())
                    + " · first " + SoundRecorder.ago(heard.firstMs());
            tileRegion(x, y, w, () -> onTileClick(s), () -> play(s, false), () -> play(s, false), tipText,
                    "s:" + s.id(), mx, my);
        }
    }

    /** A tile's click area, cut to the visible part of the grid. */
    private void tileRegion(int x, int y, int w, Runnable left, Runnable right, Runnable dbl, String tipText, String key,
                            int mx, int my) {
        int top = Math.max(y, clipY), bottom = Math.min(y + TILE_H, clipBottom);
        if (bottom > top) addRegion(x, top, w, bottom - top, left, right, dbl, tipText, key, mx, my);
    }

    // ---- details bar

    private void details(Theme p, int x, int y, int w, int mx, int my) {
        r.roundedRect(x, y, w, DETAILS_H, CELL_RADIUS, p.surface());
        if (pickFor != null) {
            r.icon("arrow-left-right", x + 11, y + 12, Icons.SIZE, p.accent());
            r.text(r.trim("Pick the sound that plays instead of " + pickFor.name(), w - 30), x + 22, y + 8, p.accent());
            r.text("Click a sound  ·  Esc cancels", x + 22, y + 26, p.textMuted());
            return;
        }
        if (selected == null) {
            r.textCentered("Click a sound to edit it  ·  double-click plays", x + w / 2, y + (DETAILS_H - 8) / 2, p.textMuted());
            return;
        }
        SoundInfo s = selected;
        SoundEdit edit = SoundEdits.get(s.id());
        boolean loaded = !s.variants().isEmpty() || catalog.find(s.id()) != null;

        // buttons, right to left
        int bx = x + w - 4 - BTN, by = y + (DETAILS_H - BTN) / 2;
        iconButton(p, "d:copy", "copy", bx, by, true, false, "Copy sound id", () -> {
            InputUtil.setClipboard(s.id());
            Toasts.info("Copied " + s.id());
        }, mx, my);
        bx -= BTN + 2;
        iconButton(p, "d:reset", "rotate-ccw", bx, by, edit != null, false, "Reset to the original sound", () -> {
            SoundEdits.remove(s.id());
            Toasts.info(s.name() + " reset");
        }, mx, my);
        bx -= BTN + 2;
        boolean muted = edit != null && edit.kind() == SoundEdit.Kind.MUTE;
        iconButton(p, "d:mute", "volume-x", bx, by, true, muted, muted ? "Unmute" : "Mute this sound", () -> {
            if (muted) SoundEdits.remove(s.id());
            else SoundEdits.put(SoundEdit.mute(s.id()));
        }, mx, my);
        bx -= BTN + 2;
        iconButton(p, "d:swap", "arrow-left-right", bx, by, loaded, edit != null && edit.kind() == SoundEdit.Kind.SOUND,
                "Replace with another sound of the game", () -> pickFor = s, mx, my);
        bx -= BTN + 2;
        iconButton(p, "d:file", "file-music", bx, by, true, edit != null && edit.kind() == SoundEdit.Kind.FILE,
                "Replace with your own file (OGG / WAV / MP3)", () -> replaceWithFile(s), mx, my);
        bx -= BTN + 6;
        boolean playing = SoundEditorAdapter.isPlaying();
        iconButton(p, "d:stop", "square", bx, by, playing, false, "Stop", SoundEditorAdapter::stop, mx, my);
        bx -= BTN + 2;
        if (edit != null) {
            iconButton(p, "d:orig", "volume-2", bx, by, loaded, false, "Play the original", () -> play(s, true), mx, my);
            bx -= BTN + 2;
        }
        iconButton(p, "d:play", "play", bx, by, loaded, false, edit != null ? "Play (with your edit)" : "Play",
                () -> play(s, false), mx, my);
        bx -= GAP;
        if (loaded && (edit == null || edit.kind() != SoundEdit.Kind.MUTE)) {
            float pitch = edit == null ? 1f : edit.pitch(), volume = edit == null ? 1f : edit.volume();
            bx = valueChip(p, "chip:pitch", String.format(Locale.ROOT, "Pitch %.2fx", pitch), bx, by,
                    () -> nudge(s.id(), edit, false, 1), () -> nudge(s.id(), edit, false, -1), mx, my);
            bx = valueChip(p, "chip:vol", "Vol " + Math.round(volume * 100) + "%", bx, by,
                    () -> nudge(s.id(), edit, true, 1), () -> nudge(s.id(), edit, true, -1), mx, my);
        }

        // text, left
        int textW = bx - (x + 22) - GAP;
        r.icon(edit == null ? "music" : edit.kind() == SoundEdit.Kind.ADJUST ? "volume-2" : "file-music", x + 11, y + 12, Icons.SIZE, edit != null ? p.accent() : p.textMuted());
        String state = edit == null ? "" : "  " + edit.describe();
        String idText = r.trim(s.id(), Math.max(20, textW - r.textWidth(r.trim(state, textW / 2))));
        r.text(idText, x + 22, y + 8, p.text());
        if (!state.isEmpty()) r.text(r.trim(state, textW - r.textWidth(idText)), x + 22 + r.textWidth(idText), y + 8, p.accent());
        variantLine(p, s, x + 22, y + 22, textW, mx, my);
    }

    /** Second line: the file this sound plays and the pack it comes from; click plays it, then shows the next. */
    private void variantLine(Theme p, SoundInfo s, int x, int y, int w, int mx, int my) {
        List<Variant> vs = s.variants();
        if (vs.isEmpty()) {
            r.text(r.trim("Not loaded on this server", w), x, y + 2, p.textDisabled());
            return;
        }
        int i = Math.floorMod(variantShown, vs.size());
        Variant v = vs.get(i);
        String count = vs.size() > 1 ? (i + 1) + "/" + vs.size() + "  " : "";
        String line = v.event() ? "Plays " + SoundEdit.shortId(v.file()) : v.pack() + "  ›  " + v.file();
        boolean over = Hit.inside(mx, my, x - 2, y, w + 2, 12);
        double h = hov("variant", over);
        if (v.server()) r.icon("server", x + 3, y + 6, Icons.SIZE - 2, p.accent());
        int lx = x + (v.server() ? 10 : 0);
        String text = r.trim(count + line, w - (lx - x));
        r.text(text, lx, y + 2, ColorUtil.lerp(p.textMuted(), p.text(), h));
        StringBuilder tipText = new StringBuilder("Click to play this file");
        for (int k = 0; k < Math.min(vs.size(), 8); k++) {
            Variant o = vs.get(k);
            tipText.append('\n').append(k == i ? "› " : "  ").append(o.event() ? "→ " + o.file() : o.file() + " (" + o.pack() + ")");
        }
        if (vs.size() > 8) tipText.append("\n  +").append(vs.size() - 8).append(" more");
        addRegion(x - 2, y, w + 2, 12, () -> {
            SoundEditorAdapter.playVariant(s.id(), i);
            if (vs.size() > 1) variantShown = i + 1;
        }, null, null, tipText.toString(), "variant:" + s.id() + i, mx, my);
    }

    /** A small "Vol 80%" chip: click = up, right-click = down, scroll changes it too. Returns the new right edge. */
    private int valueChip(Theme p, String key, String label, int right, int y, Runnable up, Runnable down, int mx, int my) {
        int w = r.textWidth(label) + 10, x = right - w;
        boolean over = Hit.inside(mx, my, x, y, w, BTN);
        double h = hov(key, over);
        r.roundedRect(x, y, w, BTN, CELL_RADIUS, ColorUtil.lerp(p.control(), p.surfaceHover(), h));
        r.text(label, x + 5, y + (BTN - 8) / 2, ColorUtil.lerp(p.textMuted(), p.text(), h));
        addRegion(x, y, w, BTN, up, down, null, "Click / scroll up = more, right-click / scroll down = less", key, mx, my);
        return x - GAP;
    }

    private void tooltip(Theme p, int mx, int my) {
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
            double target = bar.press(mx, my, scroll.get());
            if (!Double.isNaN(target)) {
                scroll.snapTo(target);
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
        if (bar.dragging()) {
            scroll.snapTo(bar.drag(event.y()));
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (event.button() == MouseButton.LEFT && bar.release()) return true;
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY == 0) return false;
        for (int i = regions.size() - 1; i >= 0; i--) {
            Region reg = regions.get(i);
            if (reg.contains(mouseX, mouseY) && reg.key().startsWith("chip:")) {
                Runnable a = scrollY > 0 ? reg.left() : reg.right();
                if (a != null) a.run();
                return true;
            }
        }
        double target = Math.clamp(scroll.getTarget() - scrollY * (TILE_H + GAP) * 1.5, 0, maxScroll);
        scroll.animateTo(target);
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        boolean ctrl = (event.modifiers() & CTRL_MASK) != 0;
        if (key == InputUtil.KEY_ESCAPE) {
            if (pickFor != null) {
                pickFor = null;
                return true;
            }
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
                else goUp();
            } else if (key == InputUtil.KEY_ENTER) {
                searchFocused = false;
                if (selected == null) {
                    for (Entry e : entries) {
                        if (e.sound() != null) {
                            select(e.sound());
                            break;
                        }
                    }
                }
            } else {
                String clip = InputUtil.clipboardEdit(key, event.modifiers(), query);
                if (clip != null) {
                    if (clip.isEmpty()) setQuery("");
                    else append(clip.substring(query.length()));
                }
            }
            return true; // typing never triggers shortcuts
        }
        if (key == InputUtil.KEY_BACKSPACE) {
            goUp();
            return true;
        }
        if (key == InputUtil.KEY_ENTER && selected != null) {
            play(selected, false);
            return true;
        }
        SoundEditorModule module = Telemetric.get().modules().get(SoundEditorModule.class);
        if (module != null && key == module.openKey() && key != InputUtil.KEY_ESCAPE) {
            onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        int cp = event.codepoint();
        if (Character.isISOControl(cp)) return false;
        if (!searchFocused) {
            if (Character.isWhitespace(cp)) {
                if (selected != null) play(selected, false); // Space plays
                return true;
            }
            searchFocused = true; // type-to-search, like a file explorer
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
