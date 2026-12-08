package dev.telemetric.module.impl.visual;

import dev.telemetric.chat.ChatText;
import dev.telemetric.config.ModPaths;
import dev.telemetric.dungeon.Point;
import dev.telemetric.dungeon.waypoint.DungeonWaypoint;
import dev.telemetric.dungeon.waypoint.DungeonWaypointStore;
import dev.telemetric.game.ChatAdapter;
import dev.telemetric.game.DungeonAdapter;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.game.TelosLocations;
import dev.telemetric.game.WorldLabelAdapter;
import dev.telemetric.game.WorldRenderAdapter;
import dev.telemetric.input.InputUtil;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorRamp;
import dev.telemetric.setting.impl.ColorSetting;
import dev.telemetric.setting.impl.GroupSetting;
import dev.telemetric.setting.impl.KeybindSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.setting.impl.TextSetting;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.render.BadgeText;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * World → Dungeon Waypoints: your own markers inside dungeons. Each waypoint is a block area (one block or a box up to
 * 64³) with a glowing fill, an outline, an optional beam and text above it, all set per waypoint. Waypoints belong to
 * a dungeon by its <b>name</b> (the Telos HUD box), not its dimension, so they show in every instance and dimension
 * Telos puts that dungeon in. A waypoint remembers where the dungeon's return portal stood when it was placed; with
 * Follow Portal on, a run whose portal stands elsewhere moves the waypoint by the same amount.
 * <p>
 * Made with the Add / Corner keys, the editor actions, or {@code /tm wp …}; saved in
 * {@code custom/dungeon-waypoints.json} ({@link DungeonWaypointStore}).
 */
public final class DungeonWaypointsModule extends Module {

    private static final int NAME_WAIT_TICKS = 40, SAVE_EVERY_TICKS = 40, PORTAL_RETRY_TICKS = 20, PORTAL_GIVE_UP = 30;
    private static final double LOOK_RANGE = 96, MAX_DRAW = 192, TEXT_FADE = 4, EPS = 0.002;
    private static final String NONE = "None";

    private final DungeonWaypointStore store = new DungeonWaypointStore(ModPaths.DUNGEON_WAYPOINTS);

    // ---- general ---------------------------------------------------------------------------------------------------
    private final NumberSetting maxDistance = add(new NumberSetting("Max Distance",
            "Waypoints farther away than this aren't drawn (0 = no limit)", 0, 0, 512, 8).withSuffix("m"));
    private final NumberSetting hideTextWithin = add(new NumberSetting("Hide Text Within",
            "Waypoint text closer than this is hidden (the box stays)", 0, 0, 32, 1).withSuffix("m"));
    private final BooleanSetting followPortal = add(new BooleanSetting("Follow Portal",
            "If this run's return portal isn't where it was when a waypoint was placed, move the waypoint with it", true));
    private final KeybindSetting addKey = add(new KeybindSetting("Add Waypoint",
            "Adds a waypoint on the block you look at (else the one you stand on) in this dungeon", KeybindSetting.NONE)
            .onPress(() -> addWaypoint(null, true)));
    private final KeybindSetting cornerKey = add(new KeybindSetting("Set Corner 2",
            "Stretches the selected waypoint's box to the block you look at (bigger areas)", KeybindSetting.NONE)
            .onPress(this::cornerToLooked));

    // ---- editor ----------------------------------------------------------------------------------------------------
    private final GroupSetting editor = add(new GroupSetting("Editor",
            "Pick a dungeon and one of its waypoints, then change it in the sections below"));
    private final ModeSetting dungeonPick = add(editor.child(new ModeSetting("Dungeon",
            "Whose waypoints to edit (jumps to the dungeon you enter)", "", this::dungeonOptions)));
    private final ModeSetting wpPick = add(editor.child(new ModeSetting("Waypoint",
            "The waypoint the sections below edit", NONE, this::waypointOptions)));
    private final ActionSetting addLookedAction = add(editor.child(new ActionSetting("Add At Looked Block",
            "New waypoint on the block you look at (in the dungeon you're in)", () -> addWaypoint(null, true))));
    private final ActionSetting addFeetAction = add(editor.child(new ActionSetting("Add Under Me",
            "New waypoint on the block you stand on (in the dungeon you're in)", () -> addWaypoint(null, false))));
    private final ActionSetting cornerAction = add(editor.child(new ActionSetting("Set Corner 2 Action",
            "Stretches the box from its corner to the block you look at", this::cornerToLooked)
            .withLabel("Set Corner 2")));
    private final ActionSetting moveAction = add(editor.child(new ActionSetting("Move Here",
            "Moves the box (same size) onto the block you stand on", this::moveHere)));
    private final ActionSetting duplicateAction = add(editor.child(new ActionSetting("Duplicate",
            "Copy of the selected waypoint (same spot and look)", this::duplicate)));
    private final ActionSetting deleteAction = add(editor.child(new ActionSetting("Delete",
            "Deletes the selected waypoint", this::deleteSelected)));
    private final TextSetting name = add(editor.child(new TextSetting("Name",
            "Name in the lists (and the text, unless Custom Text is set)", "Waypoint", 40)));
    private final BooleanSetting shown = add(editor.child(new BooleanSetting("Shown",
            "Draw this waypoint", true)));

    // ---- position --------------------------------------------------------------------------------------------------
    private final GroupSetting posGroup = add(new GroupSetting("Position",
            "Corner block and size of the selected waypoint's box (click a value to type it)"));
    private final NumberSetting px = add(posGroup.child(coord("X")));
    private final NumberSetting py = add(posGroup.child(coord("Y")));
    private final NumberSetting pz = add(posGroup.child(coord("Z")));
    private final NumberSetting sx = add(posGroup.child(size("Width", "east-west (X)")));
    private final NumberSetting sy = add(posGroup.child(size("Height", "up (Y)")));
    private final NumberSetting sz = add(posGroup.child(size("Depth", "south (Z)")));

    // ---- look ------------------------------------------------------------------------------------------------------
    private final GroupSetting lookGroup = add(new GroupSetting("Look", "How the selected waypoint is drawn"));
    private final ColorSetting color = add(lookGroup.child(new ColorSetting("Color",
            "Box, outline, beam and text colour (gradients flow along the outline and text)", 0xFF55FFFF, false)));
    private final BooleanSetting fill = add(lookGroup.child(new BooleanSetting("Glow Fill",
            "Fills the box with see-through colour", true)));
    private final NumberSetting fillOpacity = add(lookGroup.child(new NumberSetting("Fill Opacity",
            "How strong the fill is", 35, 5, 100, 5).withSuffix("%")));
    private final BooleanSetting outline = add(lookGroup.child(new BooleanSetting("Outline",
            "Lines along the box edges", true)));
    private final NumberSetting outlineWidth = add(lookGroup.child(new NumberSetting("Outline Width",
            "Edge line width", 3, 1, 10, 0.5)));
    private final BooleanSetting pulse = add(lookGroup.child(new BooleanSetting("Pulse",
            "Fill and outline slowly glow brighter and dimmer", true)));
    private final BooleanSetting throughWalls = add(lookGroup.child(new BooleanSetting("Through Walls",
            "Box, beam and text show through blocks", true)));
    private final BooleanSetting beam = add(lookGroup.child(new BooleanSetting("Beam",
            "Light beam up from the box", false)));
    private final NumberSetting beamHeight = add(lookGroup.child(new NumberSetting("Beam Height",
            "Beam length above the box", 40, 2, 256, 2).withSuffix("m")));

    // ---- text ------------------------------------------------------------------------------------------------------
    private final GroupSetting textGroup = add(new GroupSetting("Text", "Text floating above the selected waypoint"));
    private final BooleanSetting showText = add(textGroup.child(new BooleanSetting("Show Text",
            "Text above the box", true)));
    private final TextSetting label = add(textGroup.child(new TextSetting("Custom Text",
            "Text above the box instead of the name (empty = the name)", "", 60)));
    private final NumberSetting textSize = add(textGroup.child(new NumberSetting("Text Size",
            "Text size (stays the same on screen at any distance)", 1.0, 0.3, 4, 0.1).withSuffix("x")));
    private final NumberSetting textOffset = add(textGroup.child(new NumberSetting("Text Height",
            "Blocks between the top of the box and the text", 0.6, 0, 10, 0.1).withSuffix("m")));
    private final BooleanSetting showDistance = add(textGroup.child(new BooleanSetting("Show Distance",
            "Distance after the text", true)));
    private final BooleanSetting showCoords = add(textGroup.child(new BooleanSetting("Show Coords",
            "Block coordinates after the text", false)));

    // ---- share -----------------------------------------------------------------------------------------------------
    private final GroupSetting shareGroup = add(new GroupSetting("Share", "Copy waypoints to friends and back"));
    private final ActionSetting copyAction = add(shareGroup.child(new ActionSetting("Copy Dungeon",
            "Copies every waypoint of the picked dungeon to the clipboard", this::copyDungeon)));
    private final ActionSetting pasteAction = add(shareGroup.child(new ActionSetting("Paste",
            "Adds the waypoints from the clipboard (to the dungeon they were copied from)", this::paste)));

    // ---- state -----------------------------------------------------------------------------------------------------
    /** The dungeon you're in (by name), or null. */
    private String currentDungeon;
    private Object levelToken;
    private String lastHud;
    private int nameWait, ticks, portalTries;
    /** This run's return portal block, or null (not found yet / given up). */
    private int[] portal;

    private DungeonWaypoint selected;
    /** True while the editor fields are filled from {@link #selected}, so their listeners don't write back. */
    private boolean loading;

    public DungeonWaypointsModule() {
        super("Dungeon Waypoints", "Your own waypoints per dungeon: glowing boxes or areas with text, any dimension",
                Category.WORLD);
        dungeonPick.searchable();
        dungeonPick.notPersistent();
        wpPick.notPersistent();
        for (var s : List.of(name, shown, px, py, pz, sx, sy, sz, color, fill, fillOpacity, outline, outlineWidth,
                pulse, throughWalls, beam, beamHeight, showText, label, textSize, textOffset, showDistance, showCoords)) {
            s.notPersistent();
        }
        for (var s : List.of(cornerAction, moveAction, duplicateAction, deleteAction, name, shown)) {
            s.visibleWhen(() -> selected != null);
        }
        posGroup.visibleWhen(() -> selected != null);
        lookGroup.visibleWhen(() -> selected != null);
        textGroup.visibleWhen(() -> selected != null);
        fillOpacity.visibleWhen(fill::get);
        outlineWidth.visibleWhen(outline::get);
        beamHeight.visibleWhen(beam::get);

        dungeonPick.onChange(this::selectDungeon);
        wpPick.onChange(v -> {
            if (!loading) select(byLabel(v));
        });
        name.onChange(v -> {
            if (write(w -> w.name = v.isBlank() ? "Waypoint" : v)) refreshPickLabel();
        });
        bindBool(shown, (w, v) -> w.enabled = v);
        bindInt(px, (w, v) -> w.x = v);
        bindInt(py, (w, v) -> w.y = v);
        bindInt(pz, (w, v) -> w.z = v);
        bindInt(sx, (w, v) -> w.sizeX = DungeonWaypoint.clampSize(v));
        bindInt(sy, (w, v) -> w.sizeY = DungeonWaypoint.clampSize(v));
        bindInt(sz, (w, v) -> w.sizeZ = DungeonWaypoint.clampSize(v));
        color.onChange(v -> write(w -> w.color.copyFrom(color)));
        bindBool(fill, (w, v) -> w.fill = v);
        bindNum(fillOpacity, (w, v) -> w.fillOpacity = v);
        bindBool(outline, (w, v) -> w.outline = v);
        bindNum(outlineWidth, (w, v) -> w.outlineWidth = v);
        bindBool(pulse, (w, v) -> w.pulse = v);
        bindBool(throughWalls, (w, v) -> w.throughWalls = v);
        bindBool(beam, (w, v) -> w.beam = v);
        bindNum(beamHeight, (w, v) -> w.beamHeight = v);
        bindBool(showText, (w, v) -> w.showText = v);
        label.onChange(v -> write(w -> w.label = v));
        bindNum(textSize, (w, v) -> w.textSize = v);
        bindNum(textOffset, (w, v) -> w.textOffset = v);
        bindBool(showDistance, (w, v) -> w.showDistance = v);
        bindBool(showCoords, (w, v) -> w.showCoords = v);

        WorldRenderAdapter.addDrawer(this::draw);
        WorldLabelAdapter.addSource(this::labels);
    }

    private static NumberSetting coord(String axis) {
        return new NumberSetting(axis, "Corner block " + axis + " (the box grows toward +X, +Y, +Z)", 0, -100000, 100000, 1);
    }

    private static NumberSetting size(String label, String dir) {
        return new NumberSetting(label, "Box size in blocks, " + dir, 1, 1, DungeonWaypoint.MAX_SIZE, 1);
    }

    // ---- editor binding --------------------------------------------------------------------------------------------

    /** Applies an editor change to the selected waypoint. False if nothing was written. */
    private boolean write(Consumer<DungeonWaypoint> change) {
        if (loading || selected == null) return false;
        change.accept(selected);
        store.markDirty();
        return true;
    }

    private void bindBool(BooleanSetting s, BiConsumer<DungeonWaypoint, Boolean> f) {
        s.onChange(v -> write(w -> f.accept(w, v)));
    }

    private void bindNum(NumberSetting s, BiConsumer<DungeonWaypoint, Double> f) {
        s.onChange(v -> write(w -> f.accept(w, v)));
    }

    private void bindInt(NumberSetting s, BiConsumer<DungeonWaypoint, Integer> f) {
        s.onChange(v -> write(w -> f.accept(w, (int) Math.round(v))));
    }

    private List<String> dungeonOptions() {
        TreeSet<String> out = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        try {
            out.addAll(TelosLocations.dungeons());
        } catch (RuntimeException ignored) {
            // locations table not ready yet
        }
        out.addAll(store.dungeonNames());
        if (currentDungeon != null) out.add(currentDungeon);
        return new ArrayList<>(out);
    }

    private List<DungeonWaypoint> editedList() {
        String d = dungeonPick.get();
        return d == null || d.isEmpty() ? List.of() : store.of(d);
    }

    private List<String> waypointOptions() {
        List<DungeonWaypoint> list = editedList();
        if (list.isEmpty()) return List.of(NONE);
        List<String> out = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) out.add(labelOf(i, list.get(i)));
        return out;
    }

    private static String labelOf(int index, DungeonWaypoint w) {
        return (index + 1) + ". " + w.name;
    }

    private DungeonWaypoint byLabel(String label) {
        List<DungeonWaypoint> list = editedList();
        for (int i = 0; i < list.size(); i++) if (labelOf(i, list.get(i)).equals(label)) return list.get(i);
        return null;
    }

    private void selectDungeon(String dungeon) {
        List<DungeonWaypoint> list = editedList();
        select(list.isEmpty() ? null : list.getFirst());
    }

    /** Shows {@code w} in the editor (null = none). */
    private void select(DungeonWaypoint w) {
        selected = w;
        loading = true;
        try {
            refreshPickLabel();
            if (w == null) return;
            name.set(w.name);
            shown.set(w.enabled);
            px.set((double) w.x);
            py.set((double) w.y);
            pz.set((double) w.z);
            sx.set((double) w.sizeX);
            sy.set((double) w.sizeY);
            sz.set((double) w.sizeZ);
            color.copyFrom(w.color);
            fill.set(w.fill);
            fillOpacity.set(w.fillOpacity);
            outline.set(w.outline);
            outlineWidth.set(w.outlineWidth);
            pulse.set(w.pulse);
            throughWalls.set(w.throughWalls);
            beam.set(w.beam);
            beamHeight.set(w.beamHeight);
            showText.set(w.showText);
            label.set(w.label);
            textSize.set(w.textSize);
            textOffset.set(w.textOffset);
            showDistance.set(w.showDistance);
            showCoords.set(w.showCoords);
        } finally {
            loading = false;
        }
    }

    private void refreshPickLabel() {
        boolean was = loading;
        loading = true;
        try {
            List<DungeonWaypoint> list = editedList();
            int i = selected == null ? -1 : list.indexOf(selected);
            wpPick.set(i < 0 ? NONE : labelOf(i, selected));
        } finally {
            loading = was;
        }
    }

    /** Points the editor at {@code dungeon} (keeps the selection if it's already there). */
    private void editDungeon(String dungeon) {
        if (dungeon == null) return;
        if (!dungeon.equalsIgnoreCase(dungeonPick.get())) dungeonPick.set(dungeon);
        if (!dungeon.equalsIgnoreCase(dungeonPick.get())) return; // not an option (shouldn't happen)
        if (selected == null || !editedList().contains(selected)) selectDungeon(dungeon);
    }

    // ---- lifecycle -------------------------------------------------------------------------------------------------

    @Override
    public void onPostInit() {
        if (dungeonPick.get().isEmpty()) dungeonPick.set(dungeonPick.get()); // sanitises to the first dungeon
    }

    @Override
    public void onTick() {
        detectDungeon();
        ticks++;
        if (currentDungeon != null && portal == null && portalTries < PORTAL_GIVE_UP && ticks % PORTAL_RETRY_TICKS == 0) {
            portalTries++;
            Point p = DungeonAdapter.returnPortalPos();
            if (p != null) portal = block(p);
        }
        if (ticks % SAVE_EVERY_TICKS == 0) store.saveIfDirty();
    }

    @Override
    protected void onDisable() {
        store.saveIfDirty();
        leave();
        levelToken = null;
    }

    @Override
    public void onSettingsClosed() {
        store.saveIfDirty();
    }

    /** Same entry logic as the dungeon tracker: right after a teleport the HUD box can still name the last place. */
    private void detectDungeon() {
        if (!DungeonAdapter.isInDungeon()) {
            if (currentDungeon != null) leave();
            lastHud = DungeonAdapter.hudLocation();
            nameWait = 0;
            return;
        }
        Object token = DungeonAdapter.levelToken();
        if (token != levelToken) {
            leave();
            levelToken = token;
            nameWait = 0;
        }
        if (currentDungeon != null) return;
        String hud = DungeonAdapter.hudLocation();
        if ((hud == null || hud.equals(lastHud)) && ++nameWait < NAME_WAIT_TICKS) return;
        String n = DungeonAdapter.dungeonName();
        if (n == null || n.isBlank()) return;
        currentDungeon = n;
        lastHud = n;
        portal = null;
        portalTries = 0;
        Point p = DungeonAdapter.returnPortalPos();
        if (p != null) portal = block(p);
        editDungeon(n);
    }

    private void leave() {
        currentDungeon = null;
        portal = null;
    }

    private static int[] block(Point p) {
        return new int[]{(int) Math.floor(p.x()), (int) Math.floor(p.y()), (int) Math.floor(p.z())};
    }

    /** How far this run moved {@code w} (portal now minus portal when placed); zero without both. */
    private int[] offset(DungeonWaypoint w) {
        if (!followPortal.get() || !w.hasAnchor || portal == null) return new int[3];
        return new int[]{portal[0] - w.anchorX, portal[1] - w.anchorY, portal[2] - w.anchorZ};
    }

    // ---- actions ---------------------------------------------------------------------------------------------------

    private static void say(String text, int color) {
        ChatAdapter.post(ChatText.of().add(text, color));
    }

    /** The block you look at (if {@code looked} and one is in range), else the block you stand on; null outside a world. */
    private int[] targetBlock(boolean looked) {
        if (looked) {
            int[] b = PlayerAdapter.lookedBlock(LOOK_RANGE);
            if (b != null) return b;
        }
        Point feet = PlayerAdapter.feet(1f);
        if (feet == null) return null;
        return new int[]{(int) Math.floor(feet.x()), (int) Math.floor(feet.y() - 0.01), (int) Math.floor(feet.z())};
    }

    private boolean requireDungeon() {
        if (currentDungeon != null) return true;
        say(DungeonAdapter.isInDungeon() ? "Waiting for the dungeon name, try again in a moment"
                : "Dungeon Waypoints are placed inside a dungeon", ChatText.RED);
        return false;
    }

    /** Adds a waypoint in the dungeon you're in. Returns it, or null. */
    public DungeonWaypoint addWaypoint(String wpName, boolean looked) {
        if (!requireDungeon()) return null;
        int[] b = targetBlock(looked);
        if (b == null) return null;
        List<DungeonWaypoint> list = store.edit(currentDungeon);
        String n = wpName == null || wpName.isBlank() ? "Waypoint " + (list.size() + 1) : wpName.trim();
        DungeonWaypoint w = new DungeonWaypoint(n, b[0], b[1], b[2]);
        if (selected != null) w.color.copyFrom(selected.color); // keep the colour you're working with
        if (portal != null) {
            w.hasAnchor = true;
            w.anchorX = portal[0];
            w.anchorY = portal[1];
            w.anchorZ = portal[2];
        }
        list.add(w);
        store.markDirty();
        editDungeon(currentDungeon);
        select(w);
        say("Added waypoint " + n + " at " + b[0] + " " + b[1] + " " + b[2] + " in " + currentDungeon, ChatText.GREEN);
        return w;
    }

    /** Raw world block → the selected waypoint's own frame (undoes this run's portal offset). */
    private int[] toFrame(DungeonWaypoint w, int[] b) {
        int[] o = offset(w);
        return new int[]{b[0] - o[0], b[1] - o[1], b[2] - o[2]};
    }

    public void cornerToLooked() {
        if (selected == null) {
            say("Select a waypoint first (Editor, or /tm wp select)", ChatText.RED);
            return;
        }
        int[] b = PlayerAdapter.lookedBlock(LOOK_RANGE);
        if (b == null) {
            say("Look at a block (up to " + (int) LOOK_RANGE + " blocks away)", ChatText.RED);
            return;
        }
        int[] f = toFrame(selected, b);
        selected.spanTo(f[0], f[1], f[2]);
        store.markDirty();
        select(selected);
        say(selected.name + " now spans " + selected.sizeX + "×" + selected.sizeY + "×" + selected.sizeZ, ChatText.GREEN);
    }

    private void moveHere() {
        if (selected == null) return;
        int[] b = targetBlock(false);
        if (b == null) return;
        int[] f = toFrame(selected, b);
        selected.x = f[0];
        selected.y = f[1];
        selected.z = f[2];
        store.markDirty();
        select(selected);
    }

    private void duplicate() {
        if (selected == null) return;
        List<DungeonWaypoint> list = store.edit(dungeonPick.get());
        DungeonWaypoint c = selected.copy();
        c.name = selected.name + " copy";
        list.add(list.indexOf(selected) + 1, c);
        store.markDirty();
        select(c);
    }

    private void deleteSelected() {
        if (selected == null) return;
        List<DungeonWaypoint> list = store.edit(dungeonPick.get());
        int i = list.indexOf(selected);
        list.remove(selected);
        store.markDirty();
        select(list.isEmpty() ? null : list.get(Math.clamp(i, 0, list.size() - 1)));
    }

    private void copyDungeon() {
        String d = dungeonPick.get();
        int n = store.of(d).size();
        if (n == 0) {
            say(d + " has no waypoints to copy", ChatText.RED);
            return;
        }
        InputUtil.setClipboard(store.export(d));
        say("Copied " + n + " waypoint" + (n == 1 ? "" : "s") + " of " + d, ChatText.GREEN);
    }

    private void paste() {
        DungeonWaypointStore.Dungeon added = store.importShare(InputUtil.getClipboard(), dungeonPick.get());
        if (added == null) {
            say("The clipboard holds no Dungeon Waypoints", ChatText.RED);
            return;
        }
        editDungeon(added.name());
        select(added.waypoints().getFirst());
        int n = added.waypoints().size();
        say("Added " + n + " waypoint" + (n == 1 ? "" : "s") + " to " + added.name(), ChatText.GREEN);
    }

    // ---- command API -----------------------------------------------------------------------------------------------

    /** Names of the waypoints in the dungeon you're in (else the editor's dungeon). */
    public Collection<String> names() {
        List<String> out = new ArrayList<>();
        for (DungeonWaypoint w : store.of(currentDungeon != null ? currentDungeon : dungeonPick.get())) out.add(w.name);
        return out;
    }

    private DungeonWaypoint find(String n) {
        String want = n.trim().toLowerCase(Locale.ROOT);
        List<DungeonWaypoint> list = store.of(currentDungeon != null ? currentDungeon : dungeonPick.get());
        for (DungeonWaypoint w : list) if (w.name.equalsIgnoreCase(want)) return w;
        DungeonWaypoint only = null;
        for (DungeonWaypoint w : list) {
            if (!w.name.toLowerCase(Locale.ROOT).startsWith(want)) continue;
            if (only != null) return null;
            only = w;
        }
        return only;
    }

    public void list(Consumer<String> reply) {
        String d = currentDungeon != null ? currentDungeon : dungeonPick.get();
        List<DungeonWaypoint> list = store.of(d);
        if (list.isEmpty()) {
            reply.accept("§7No waypoints in §f" + d + "§7.");
            return;
        }
        reply.accept("§6" + d + "§7 waypoints:");
        for (DungeonWaypoint w : list) {
            reply.accept("§8§l> " + (w.enabled ? "§f" : "§8") + w.name + " §7" + w.x + " " + w.y + " " + w.z
                    + (w.sizeX * w.sizeY * w.sizeZ > 1 ? " §8(" + w.sizeX + "×" + w.sizeY + "×" + w.sizeZ + ")" : "")
                    + (w == selected ? " §a[selected]" : ""));
        }
    }

    public void selectByName(String n, Consumer<String> reply) {
        DungeonWaypoint w = find(n);
        if (w == null) {
            reply.accept("§cNo single waypoint named §f" + n + "§c here.");
            return;
        }
        if (currentDungeon != null) editDungeon(currentDungeon);
        select(w);
        reply.accept("§7Selected §f" + w.name + "§7.");
    }

    public void removeByName(String n, Consumer<String> reply) {
        DungeonWaypoint w = find(n);
        if (w == null) {
            reply.accept("§cNo single waypoint named §f" + n + "§c here.");
            return;
        }
        String d = currentDungeon != null ? currentDungeon : dungeonPick.get();
        store.edit(d).remove(w);
        store.markDirty();
        if (w == selected) selectDungeon(d);
        reply.accept("§7Removed §f" + w.name + "§7.");
    }

    // ---- drawing ---------------------------------------------------------------------------------------------------

    private List<DungeonWaypoint> drawn() {
        return isEnabled() && currentDungeon != null ? store.of(currentDungeon) : List.of();
    }

    /** 1 without pulse, else 0.55..1 over {@link Durations#WAYPOINT_PULSE_LOOP}. */
    private static double pulse(DungeonWaypoint w, long now) {
        if (!w.pulse) return 1;
        double t = (now % Durations.WAYPOINT_PULSE_LOOP) / (double) Durations.WAYPOINT_PULSE_LOOP;
        return 0.775 + 0.225 * Math.cos(t * Math.PI * 2);
    }

    private static int withAlpha(int argb, double alpha) {
        return (argb & 0x00FFFFFF) | ((int) Math.round(Math.clamp(alpha, 0, 1) * 255) << 24);
    }

    private boolean tooFar(double dist) {
        double max = maxDistance.get();
        return max > 0 && dist > max;
    }

    private void draw(WorldRenderAdapter.LineSink sink) {
        List<DungeonWaypoint> list = drawn();
        Point cam = WorldRenderAdapter.cameraPos();
        if (list.isEmpty() || cam == null) return;
        long now = System.currentTimeMillis();
        for (DungeonWaypoint w : list) {
            if (!w.enabled) continue;
            int[] o = offset(w);
            double x1 = w.x + o[0], y1 = w.y + o[1], z1 = w.z + o[2];
            double x2 = x1 + w.sizeX, y2 = y1 + w.sizeY, z2 = z1 + w.sizeZ;
            double cx = (x1 + x2) / 2, cz = (z1 + z2) / 2;
            double dist = Math.sqrt(cam.distanceSq(cx, (y1 + y2) / 2, cz));
            if (tooFar(dist)) continue;
            double p = pulse(w, now);
            if (w.fill) {
                sink.boxFill(x1 - EPS, y1 - EPS, z1 - EPS, x2 + EPS, y2 + EPS, z2 + EPS,
                        withAlpha(w.color.get(), w.fillOpacity / 100 * p), w.throughWalls);
            }
            if (w.outline) {
                double a = p;
                ColorRamp ramp = w.color.map(c -> withAlpha(c, a));
                sink.boxOutline(x1 - EPS, y1 - EPS, z1 - EPS, x2 + EPS, y2 + EPS, z2 + EPS, ramp,
                        (float) w.outlineWidth, w.throughWalls);
            }
            if (w.beam) {
                sink.line(cx, y2, cz, cx, y2 + w.beamHeight, cz, withAlpha(w.color.get(), 0.6 * p),
                        withAlpha(w.color.at(1f), 0), 3f, w.throughWalls);
            }
        }
    }

    private List<WorldLabelAdapter.Label> labels(float partialTick) {
        List<DungeonWaypoint> list = drawn();
        Point cam = WorldRenderAdapter.cameraPos();
        if (list.isEmpty() || cam == null) return List.of();
        List<WorldLabelAdapter.Label> out = new ArrayList<>();
        double hide = hideTextWithin.get();
        for (DungeonWaypoint w : list) {
            if (!w.enabled || !w.showText) continue;
            int[] o = offset(w);
            double x = w.x + o[0] + w.sizeX / 2.0, y = w.y + o[1] + w.sizeY + w.textOffset, z = w.z + o[2] + w.sizeZ / 2.0;
            double dist = Math.sqrt(cam.distanceSq(x, y, z));
            if (tooFar(dist)) continue;
            double alpha = hide <= 0 ? 1 : Math.clamp((dist - hide) / TEXT_FADE, 0, 1);
            if (alpha <= 0.01) continue;
            double f = dist > MAX_DRAW ? MAX_DRAW / dist : 1;
            double lx = cam.x() + (x - cam.x()) * f, ly = cam.y() + (y - cam.y()) * f, lz = cam.z() + (z - cam.z()) * f;
            double height = Math.max(0.2, dist * f * 0.018 * w.textSize);
            StringBuilder text = new StringBuilder(w.text());
            if (w.showCoords) text.append(" [").append(w.x + o[0]).append(' ').append(w.y + o[1]).append(' ')
                    .append(w.z + o[2]).append(']');
            if (w.showDistance) text.append(" [").append(Math.round(dist)).append("m]");
            out.add(new WorldLabelAdapter.Label(lx, ly, lz, text.toString(), BadgeText.Style.PLAIN, height,
                    withAlpha(w.color.get(), alpha), w.throughWalls).look(false, true)
                    .withRamps(new WorldLabelAdapter.Ramps(w.color, null, null)));
        }
        return out;
    }
}
