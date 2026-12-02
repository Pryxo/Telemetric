package dev.telemetric.module.impl.dungeon;

import dev.telemetric.Telemetric;
import dev.telemetric.dungeon.BossArena;
import dev.telemetric.dungeon.Cell;
import dev.telemetric.dungeon.DungeonAnalysis;
import dev.telemetric.dungeon.DungeonMap;
import dev.telemetric.dungeon.Hole;
import dev.telemetric.dungeon.PathFinder;
import dev.telemetric.dungeon.PathGeometry;
import dev.telemetric.dungeon.Point;
import dev.telemetric.game.DungeonAdapter;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.game.WorldRenderAdapter;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorSetting;
import dev.telemetric.setting.impl.EnumSetting;
import dev.telemetric.setting.impl.GroupSetting;
import dev.telemetric.setting.impl.MultiChoiceSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.notification.Toasts;
import dev.telemetric.ui.render.ColorUtil;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Future;

/**
 * Draws the shortest walkable route on the floor from you to the nearest treasure room (yellow glowing treasure) or
 * to the boss drop (the deep hole down to the arena). Only inside {@code telos:dungeon/<n>}.
 * <p>
 * Routes come from {@link PathFinder} on the dungeon worker thread. This module only decides when to re-plan (targets
 * changed, the map grew, you left the route, every few seconds) and draws the result.
 */
public final class WayfinderModule extends Module {

    public enum Target implements EnumSetting.Nameable {
        AUTO("Auto"), TREASURE("Treasure"), CLEAR_MOBS("Clear Mobs"), BOSS_DROP("Boss Drop");

        private final String label;

        Target(String label) {
            this.label = label;
        }

        @Override
        public String displayName() {
            return label;
        }
    }

    public enum Style implements EnumSetting.Nameable {
        CLEAN("Clean"), SHARP("Sharp");

        private final String label;

        Style(String label) {
            this.label = label;
        }

        @Override
        public String displayName() {
            return label;
        }
    }


    private static final int MAX_NODES = 400_000;
    private static final long REPLAN_MIN_MS = 400;
    private static final long REPLAN_MAP_MS = 1200;
    private static final long REPLAN_PERIODIC_MS = 3000;
    private static final double OFF_ROUTE_SQ = 4.0 * 4.0;
    private static final int PAD_DEBUG_COLOR = 0xFF55FF55;
    private static final int PAD_BAD_DEBUG_COLOR = 0xFFFF5555;
    private static final int PAD_DEBUG_RANGE = 128;
    /** Feet within this many blocks of the boss drop's rim count as "at the drop's level". */
    private static final int ROOM_LEVEL_MARGIN = 4;
    /** How far around the drop (blocks) counts as "at the drop", if no wall is in between. */
    private static final int DROP_AREA = 10;
    /** How far a hole has to drop to count as the boss drop. */
    private static final int DROP_DEPTH = 10;
    /** Consecutive ticks at the boss level before the arena latch sets (ignores one-tick glitches while loading). */
    private static final int ARENA_TICKS = 5;
    /** A move longer than this in one tick is a teleport (a fall tops out at about 4 blocks per tick). */
    private static final double TELEPORT_DIST = 12;
    /** "Next to the boss": this far sideways and in Y from the boss anchor. */
    private static final double NEAR_BOSS_XZ = 24, NEAR_BOSS_Y = 8;
    /** A teleport counts as "to the boss" if it lands this far under the dungeon level. */
    private static final int TELEPORT_BELOW = BossArena.MAIN_BAND + 1;

    private final EnumSetting<Target> target = add(new EnumSetting<>("Target",
            "Auto: nearest treasure room, then the nearest clear mob, then the boss drop once neither is left",
            Target.AUTO));
    private final EnumSetting<Style> style = add(new EnumSetting<>("Style",
            "Clean: rounded corners · Sharp: straight legs with hard corners", Style.CLEAN));
    private final BooleanSetting showLine = add(new BooleanSetting("Show Line",
            "Draw the guiding route line (the target marker always shows)", true));
    private final NumberSetting lineWidth = add(new NumberSetting("Line Width",
            "Thickness of the route line", 3, 1, 8, 0.5).withSuffix("px"));
    private final NumberSetting lineEndGap = add(new NumberSetting("Line End Gap",
            "The route line stops this far before the target, so it doesn't run into the marker", 2, 0, 8, 0.5)
            .withSuffix(" blocks"));
    private final BooleanSetting throughWalls = add(new BooleanSetting("Through Walls",
            "Show the route even behind walls and floors", true));
    private final ColorSetting treasureColor = add(new ColorSetting("Treasure Color",
            "Route colour towards a treasure room", 0xFFFFC83D));
    private final ColorSetting bossColor = add(new ColorSetting("Boss Color",
            "Route colour towards the boss drop", 0xFFFF5A4E));
    private final ColorSetting mobColor = add(new ColorSetting("Clear Mob Color",
            "Route and scan ring colour for the dungeon's clear mobs", 0xFF4FE3FF));
    private final GroupSetting marker = add(new GroupSetting("Treasure Marker", "Look of the marker on a treasure chest"));
    private final BooleanSetting markerBeam = add(marker.child(new BooleanSetting("Beam",
            "A soft light beam rising from the chest", true)));
    private final NumberSetting beamHeight = add(marker.child(new NumberSetting("Beam Height",
            "How tall the light beam is", 7, 2, 16, 0.5).withSuffix(" blocks")));
    private final BooleanSetting markerGem = add(marker.child(new BooleanSetting("Gem",
            "A spinning gem above the chest (boss drop: arrows sliding down)", true)));
    private final BooleanSetting markerHalo = add(marker.child(new BooleanSetting("Halo",
            "A glowing disc and a turning dashed ring on the floor", true)));
    private final BooleanSetting markerRipple = add(marker.child(new BooleanSetting("Ripple",
            "A ring spreading out from the chest and fading", true)));
    private final NumberSetting spinSpeed = add(marker.child(new NumberSetting("Spin Speed",
            "Speed of the gem and ring spin (pulse and ripple follow Interface → Anim Speed)", 1, 0.25, 3, 0.05)
            .withSuffix("x")));
    private final GroupSetting mobMarker = add(new GroupSetting("Clear Mob Marker",
            "Look of the marker on the dungeon's clear mobs"));
    private final BooleanSetting scanRings = add(mobMarker.child(new BooleanSetting("Scan Rings",
            "Two halo rings sweeping up and down the mob, like a scan (off: a floor halo)", true)));
    private final BooleanSetting scanPlane = add(mobMarker.child(new BooleanSetting("Scan Plane",
            "A faint disc inside each scan ring", true)));
    private final BooleanSetting markAllMobs = add(mobMarker.child(new BooleanSetting("Mark All",
            "Scan every clear mob in sight at once, in any target mode (not just the one the route leads to)", false)));
    private final BooleanSetting routeAllMobs = add(mobMarker.child(new BooleanSetting("Route All",
            "Draw a route to every clear mob at once, not just the nearest", false)));
    private static final int MAX_EXTRA_MOB_ROUTES = 5;
    private final NumberSetting scanSpeed = add(mobMarker.child(new NumberSetting("Scan Speed",
            "Speed of the ring sweep (also follows Interface → Anim Speed)", 1, 0.25, 3, 0.05).withSuffix("x")));
    private final GroupSetting orbs = add(new GroupSetting("Key Orbs",
            "Mark the coloured key orbs through walls (found from their particles, also from far away)"));
    private final BooleanSetting showOrbs = add(orbs.child(new BooleanSetting("Show Orbs",
            "Draw a spinning ring sphere on every key orb, visible through blocks", true)));
    private final BooleanSetting orbBeam = add(orbs.child(new BooleanSetting("Orb Beam",
            "A light beam rising from each orb, so it reads from across the dungeon", true)));
    private final ColorSetting orbGreen = add(orbs.child(new ColorSetting("Green Orb",
            "Marker colour of the green orb", 0xFF5CFF6B)));
    private final ColorSetting orbRed = add(orbs.child(new ColorSetting("Red Orb",
            "Marker colour of the red orb", 0xFFFF4E4E)));
    private final ColorSetting orbYellow = add(orbs.child(new ColorSetting("Yellow Orb",
            "Marker colour of the yellow orb", 0xFFFFE04A)));
    private final BooleanSetting routeOrbs = add(orbs.child(new BooleanSetting("Route To Orbs",
            "Show and route to one orb at a time: the first in unlock order (green, red, yellow) you can walk to", false)));
    private final MultiChoiceSetting blacklist = add(new MultiChoiceSetting("Blacklist",
            "Dungeons where the Wayfinder stays off", this::blacklistOptions));
    private final ActionSetting blacklistCurrent = add(new ActionSetting("Blacklist Current",
            "Add or remove the dungeon you are in", this::toggleCurrentDungeon));
    private final GroupSetting debug = add(new GroupSetting("Debug", "Debug view of the jump pad detection"));
    private final BooleanSetting showPads = add(debug.child(new BooleanSetting("Show Jump Pads",
            "Debug: mark every detected jump pad (green box = used for routing, red = no floor found under it)",
            false)));

    /**
     * A planned route. When complete, the points include the final leg onto the target. When not complete, the target
     * is in a part you can't reach yet, even through the air (sealed off or unexplored), so the points end at the
     * closest reachable spot. Nothing is ever drawn through blocks.
     */
    private record Route(List<Point> sharp, List<Point> clean, Point target, boolean boss, Hole hole, boolean complete,
                         boolean mob, DungeonAdapter.OrbColour orb) {}

    private volatile Route route;
    /** With Route All Mobs on and a clear mob route: one more route to each other clear mob. */
    private volatile List<Route> extraRoutes = List.of();
    private Future<?> job;
    private boolean acquired;
    private long lastPlanMs;
    private long plannedMapVersion = -1;
    private String plannedKey = "";
    private long lastStart = Long.MIN_VALUE;
    /** The dungeon run ({@link DungeonTracker#generation()}) that the boss latch below belongs to. */
    private int bossGeneration = Integer.MIN_VALUE;
    /** You've been in the boss drop segment this run, so the boss route stays hidden. */
    private boolean bossReached;
    /** The boss drop that {@link #bossReached} was latched for. */
    private Hole bossReachedHole;
    /** The last boss drop seen this run (shown while the analysis has none). */
    private Hole lastHole;
    /** {@link #lastHole} came from an analysis with a boss anchor (a confirmed drop, not a guess). */
    private boolean lastHoleAnchored;
    /**
     * You've been at the boss level this run (in the boss air under the rim, next to the boss, or teleported down to
     * it). Unlike {@link #bossReached} it doesn't belong to a drop, so a re-analysis that picks another drop (the boss
     * anchor moved, the arena got flooded further) can't bring the line back.
     */
    private boolean arenaReached;
    private int arenaTicks;
    /** Teleported to a spot well under the dungeon level and still down there. */
    private boolean teleportedLow;
    private Point prevPlayer;

    public WayfinderModule() {
        super("Wayfinder", "Shows the shortest way to treasure rooms, clear mobs and the boss drop", Category.COMBAT);
        WorldRenderAdapter.addDrawer(this::draw);
    }

    @Override
    protected void onEnable() {
        if (!acquired) {
            acquired = true;
            DungeonTracker.get().acquire();
        }
    }

    @Override
    protected void onDisable() {
        if (acquired) {
            acquired = false;
            DungeonTracker.get().release();
        }
        clearRoute();
    }


    @Override
    public void onTick() {
        DungeonTracker tracker = DungeonTracker.get();
        tracker.setMinDropDepth(DROP_DEPTH);
        if (!tracker.isInDungeon() || !tracker.isMapped() || isBlacklisted(tracker.dungeonName())) {
            clearRoute();
            prevPlayer = null; // no teleport check across leaving and coming back
            return;
        }
        Point player = DungeonAdapter.playerPos();
        if (player == null) return;
        DungeonMap map = tracker.map();
        long start = PathFinder.startCell(map, player);
        if (start == Long.MIN_VALUE) start = lastStart; // mid-air, so keep planning from the last floor cell
        if (start == Long.MIN_VALUE) return;
        lastStart = start;

        List<Point> treasures = tracker.treasures();
        int generation0 = tracker.generation();
        if (generation0 != bossGeneration) { // new dungeon run: forget the last drop and the "reached" latch
            bossGeneration = generation0;
            bossReached = false;
            bossReachedHole = null;
            lastHole = null;
            lastHoleAnchored = false;
            arenaReached = false;
            arenaTicks = 0;
            teleportedLow = false;
            prevPlayer = null;
        }
        DungeonAnalysis analysis = tracker.analysis();
        Hole hole = analysis.bossDrop();
        if (hole != null) {
            lastHole = hole;
            lastHoleAnchored = analysis.anchored();
        } else if (lastHole != null && !lastHoleAnchored && analysis.anchored() && !analysis.bossAir().isEmpty()) {
            // The drop picked before the boss was seen was a guess, and now that the boss level is known nothing
            // falls into it (a dungeon that teleports you to the boss, or the guess was a room fall). Drop it.
            Telemetric.debug("Wayfinder: guessed boss drop at {} {} {} doesn't lead to the boss, dropped",
                    lastHole.centerX(), lastHole.y(), lastHole.centerZ());
            lastHole = null;
        } else {
            hole = lastHole; // a re-analysis lost the drop for a moment, so keep showing the last one
        }
        updateArenaLatch(tracker, analysis, player);
        if (arenaReached) hole = null;
        // The route stays until you've really been in the boss drop segment (fell into its shaft, or stand on the boss
        // level). Only then is it hidden for the rest of the run. Being low somewhere else (a sunken room, a ledge)
        // doesn't hide it anymore. Two latches: the arena latch above (boss level reached, for the whole run) and
        // the drop latch here (at the drop's rim or in its shaft).
        // The drop latch belongs to the drop that set it. A re-analysis that moves the drop (an early wrong one detected
        // right where you loaded in) clears it again.
        if (hole != null && bossReached && !sameDrop(hole, bossReachedHole)) bossReached = false;
        if (hole != null && !bossReached && inBossSegment(tracker, hole, player)) {
            bossReached = true;
            bossReachedHole = hole;
        }
        if (bossReached) hole = null;
        Target mode = target.get();
        boolean wantTreasure = mode == Target.AUTO || mode == Target.TREASURE;
        boolean wantMobs = mode == Target.AUTO || mode == Target.CLEAR_MOBS;
        boolean wantBoss = mode == Target.AUTO || mode == Target.BOSS_DROP;
        List<Point> mobs = wantMobs ? tracker.goals() : List.of();
        List<DungeonAdapter.KeyOrb> orbList = routeOrbs.get() ? DungeonAdapter.openOrbs() : List.of();
        StringBuilder orbKey = new StringBuilder();
        for (DungeonAdapter.KeyOrb o : orbList)
            orbKey.append(o.colour()).append('@').append(Math.round(o.x())).append(',').append(Math.round(o.z())).append(';');
        String key = orbKey + "|" + mode + "|" + routeAllMobs.get() + "|" + targetsKey(treasures) + "|" + mobsKey(mobs) + "|"
                + (hole == null ? "-" : hole.minX() + "," + hole.minZ() + "," + hole.y());
        if (orbList.isEmpty() && !(wantTreasure && !treasures.isEmpty()) && mobs.isEmpty() && !(wantBoss && hole != null)) {
            clearRoute();
            plannedKey = key;
            return;
        }

        long now = System.currentTimeMillis();
        long since = now - lastPlanMs;
        Route current = route;
        boolean replan = !key.equals(plannedKey)
                || (current == null && since > REPLAN_MAP_MS) // the last plan found no route, so don't hammer A*
                || (map.version() != plannedMapVersion && since > REPLAN_MAP_MS)
                || (current != null && offRoute(current, player) && since > REPLAN_MIN_MS)
                || since > REPLAN_PERIODIC_MS;
        if (!replan || (job != null && !job.isDone())) return;

        lastPlanMs = now;
        plannedKey = key;
        plannedMapVersion = map.version();
        int generation = tracker.generation();
        long from = start;
        Hole goalHole = hole;
        List<Point> goals = treasures;
        List<Point> mobGoals = mobs;
        boolean all = routeAllMobs.get();
        job = tracker.worker().submit(() -> {
            try {
                java.util.function.BooleanSupplier cancelled = () -> tracker.generation() != generation;
                Route r = orbRoute(map, from, orbList, cancelled);
                if (r == null && !cancelled.getAsBoolean()) r = plan(map, from, mode, goals, mobGoals, goalHole, cancelled);
                List<Route> extra = new ArrayList<>();
                if (all && r != null && r.mob()) {
                    for (Point m : mobGoals) {
                        if (extra.size() >= MAX_EXTRA_MOB_ROUTES || cancelled.getAsBoolean()) break;
                        double dx = m.x() - r.target().x(), dz = m.z() - r.target().z();
                        if (dx * dx + dz * dz < 1) continue; // the main route's mob
                        Route e = pointRoute(map, from, List.of(m), true, cancelled);
                        if (e != null) extra.add(e);
                    }
                }
                if (tracker.generation() == generation) {
                    route = r;
                    extraRoutes = List.copyOf(extra);
                }
            } catch (RuntimeException e) {
                Telemetric.LOGGER.error("Wayfinder planning failed", e);
            }
        });
    }

    /**
     * Sets {@link #arenaReached} once you've been at the boss level for {@link #ARENA_TICKS} ticks in a row. That's any
     * of: feet in the boss air under the rim ({@link DungeonAnalysis#inBossLevel}: fell down the hole, or standing in
     * the arena), next to the boss anchor while it's under the dungeon level, or teleported down to well under the
     * dungeon level (a dungeon whose hole or lever teleports you to the boss). It isn't a bare "low Y" test: the
     * boss air and the anchor are both tied to the real boss, and a teleport is a jump no fall can make.
     */
    private void updateArenaLatch(DungeonTracker tracker, DungeonAnalysis analysis, Point player) {
        Point prev = prevPlayer;
        prevPlayer = player;
        if (arenaReached) return;
        int level = analysis.level();
        double y = player.y();
        if (level != Integer.MIN_VALUE) {
            boolean low = y < level - TELEPORT_BELOW;
            boolean jumped = prev != null && player.distanceSq(prev.x(), prev.y(), prev.z()) > TELEPORT_DIST * TELEPORT_DIST;
            if (jumped) teleportedLow = low;
            else if (!low) teleportedLow = false;
        } else {
            teleportedLow = false;
        }
        boolean atBoss = analysis.inBossLevel(player.x(), y, player.z()) || teleportedLow
                || nearBoss(tracker.bossAnchor(), level, player);
        arenaTicks = atBoss ? arenaTicks + 1 : 0;
        if (arenaTicks >= ARENA_TICKS) {
            arenaReached = true;
            Telemetric.debug("Wayfinder: boss level reached at {} (boss air {}, teleported {}, near boss {})", player,
                    analysis.inBossLevel(player.x(), y, player.z()), teleportedLow,
                    nearBoss(tracker.bossAnchor(), level, player));
        }
    }

    /** True if you're next to the boss anchor and both of you are under the dungeon level (the boss is in its arena). */
    private static boolean nearBoss(Point anchor, int level, Point player) {
        if (anchor == null || level == Integer.MIN_VALUE) return false;
        int under = level - 3;
        if (anchor.y() > under || player.y() > under) return false;
        double dx = player.x() - anchor.x(), dz = player.z() - anchor.z();
        return dx * dx + dz * dz <= NEAR_BOSS_XZ * NEAR_BOSS_XZ && Math.abs(player.y() - anchor.y()) <= NEAR_BOSS_Y;
    }

    /**
     * True once you've reached the boss drop: within {@link #DROP_AREA} blocks of it at about its rim level (feet within
     * {@link #ROOM_LEVEL_MARGIN}) with no wall between you and the drop, or inside the drop's shaft under the rim.
     * There's deliberately no "below the main level" test: a low Y anywhere (falling while chunks load, a sunken room)
     * would trigger it.
     */
    private static boolean inBossSegment(DungeonTracker tracker, Hole hole, Point player) {
        double x = player.x(), y = player.y(), z = player.z();
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        boolean inShaft = bx >= hole.minX() - 1 && bx <= hole.maxX() + 1 && bz >= hole.minZ() - 1
                && bz <= hole.maxZ() + 1 && y < hole.y() - 1 && y > hole.y() - hole.depth() - 4;
        if (inShaft) return true;
        boolean near = bx >= hole.minX() - DROP_AREA && bx <= hole.maxX() + DROP_AREA
                && bz >= hole.minZ() - DROP_AREA && bz <= hole.maxZ() + DROP_AREA;
        if (!near || Math.abs(y - hole.y()) > ROOM_LEVEL_MARGIN) return false;
        return openLine(tracker.map(), x, Math.floor(y + 0.01) + 1, z, hole.centerX(), hole.centerZ());
    }

    /**
     * True if nothing blocks a straight walk at head height ({@code headY}) from (x, z) to the drop centre: the line is
     * sampled every half block and every sampled cell must be open (unknown counts as open). Walls between rooms block it.
     */
    private static boolean openLine(DungeonMap map, double x, double headY, double z, double tx, double tz) {
        double dx = tx - x, dz = tz - z;
        int steps = Math.max(1, (int) Math.ceil(Math.hypot(dx, dz) * 2));
        int hy = (int) headY;
        for (int i = 1; i < steps; i++) {
            double t = (double) i / steps;
            int cx = (int) Math.floor(x + dx * t), cz = (int) Math.floor(z + dz * t);
            if (map.isKnown(cx, cz) && !map.isOpen(cx, hy, cz)) return false;
        }
        return true;
    }

    /** True if it's the same boss drop, allowing a few blocks of drift between re-analyses. */
    private static boolean sameDrop(Hole a, Hole b) {
        return b != null && Math.abs(a.centerX() - b.centerX()) <= 4 && Math.abs(a.centerZ() - b.centerZ()) <= 4
                && Math.abs(a.y() - b.y()) <= 3;
    }

    /**
     * Key orbs in unlock order (green, red, yellow): the first one you can walk to wins, so a later orb only shows once
     * the earlier ones are gone or their way is open. If none is walkable, the partial route to the first one.
     */
    private static Route orbRoute(DungeonMap map, long start, List<DungeonAdapter.KeyOrb> orbs,
                                  java.util.function.BooleanSupplier cancelled) {
        Route first = null;
        for (DungeonAdapter.KeyOrb o : orbs) {
            Route r = pointRoute(map, start, List.of(new Point(o.x(), o.y(), o.z())), false, cancelled);
            if (cancelled.getAsBoolean()) return null;
            if (r == null) continue;
            r = new Route(r.sharp(), r.clean(), r.target(), false, null, r.complete(), false, o.colour());
            if (r.complete()) return r;
            if (first == null) first = r;
        }
        return first;
    }

    private static Route plan(DungeonMap map, long start, Target mode, List<Point> treasures, List<Point> mobs,
                              Hole hole, java.util.function.BooleanSupplier cancelled) {
        // Treasure first, then clear mobs, then the boss drop (Auto). The first fully walkable one wins. If none is, the
        // partial route of the first one found is kept (a target you can't walk to yet still gets a partial route).
        Route partial = null;
        if ((mode == Target.AUTO || mode == Target.TREASURE) && !treasures.isEmpty()) {
            Route r = pointRoute(map, start, treasures, false, cancelled);
            if (r == null && cancelled.getAsBoolean()) return null;
            if (r != null && r.complete()) return r;
            partial = r;
        }
        if ((mode == Target.AUTO || mode == Target.CLEAR_MOBS) && !mobs.isEmpty()) {
            Route r = pointRoute(map, start, mobs, true, cancelled);
            if (r == null && cancelled.getAsBoolean()) return null;
            if (r != null && r.complete()) return r;
            if (partial == null) partial = r;
        }
        if ((mode == Target.AUTO || mode == Target.BOSS_DROP) && hole != null) {
            LongOpenHashSet goals = new LongOpenHashSet(hole.approach());
            double radius = Math.max(hole.maxX() - hole.minX(), hole.maxZ() - hole.minZ()) / 2.0 + 1;
            List<PathFinder.Anchor> anchors = List.of(new PathFinder.Anchor(hole.centerX(), hole.centerZ(), radius));
            PathFinder.Result r = search(map, start, goals, anchors, cancelled);
            if (r == null && cancelled.getAsBoolean()) return null;
            if (r != null && (r.complete() || partial == null)) {
                long end = r.cells()[r.cells().length - 1];
                long rim = r.complete() ? end : nearestCell(hole.approach(), end);
                return route(map, r.cells(), dropPoint(map, rim, hole), true, hole, r.complete(), false);
            }
        }
        return partial;
    }

    /** A route to the nearest of {@code points} (treasures or clear mobs), complete or partial; null if none. */
    private static Route pointRoute(DungeonMap map, long start, List<Point> points, boolean mob,
                                    java.util.function.BooleanSupplier cancelled) {
        LongOpenHashSet goals = new LongOpenHashSet();
        List<PathFinder.Anchor> anchors = new ArrayList<>();
        for (Point t : points) {
            addGoalsAround(map, t, goals);
            anchors.add(new PathFinder.Anchor(t.x(), t.z(), 3));
        }
        PathFinder.Result path = search(map, start, goals, anchors, cancelled);
        if (path == null) return null;
        long end = path.cells()[path.cells().length - 1];
        double ex = Cell.x(end) + 0.5, ey = Cell.y(end), ez = Cell.z(end) + 0.5;
        Point best = points.getFirst();
        for (Point t : points) if (t.distanceSq(ex, ey, ez) < best.distanceSq(ex, ey, ez)) best = t;
        // a mob's point is its nameplate, so aim the final step at its feet
        Point target = mob ? new Point(best.x(), ey, best.z()) : best;
        return route(map, path.cells(), target, false, null, path.complete(), mob);
    }

    /**
     * A route using player moves only (walking, 1-up jumps, gap jumps 1-3 wide, drops, ladders, jump pads). If no goal
     * is reachable, the route ends at the reachable cell closest to it.
     */
    private static PathFinder.Result search(DungeonMap map, long start, LongOpenHashSet goals,
                                            List<PathFinder.Anchor> anchors, java.util.function.BooleanSupplier cancelled) {
        PathFinder.Result walk = PathFinder.find(map, start, goals, anchors, MAX_NODES, cancelled);
        if (walk == null || walk.complete() || !walk.capped()) return walk;
        // it ran out of nodes, not out of floor, so try once more with a bigger budget (still player moves only)
        return PathFinder.find(map, start, goals, anchors, MAX_NODES * 3, cancelled);
    }

    private static long nearestCell(long[] cells, long to) {
        long best = cells[0];
        double bestD = Double.MAX_VALUE;
        for (long c : cells) {
            double dx = Cell.x(c) - Cell.x(to), dy = Cell.y(c) - Cell.y(to), dz = Cell.z(c) - Cell.z(to);
            double d = dx * dx + dy * dy + dz * dz;
            if (d < bestD) {
                bestD = d;
                best = c;
            }
        }
        return best;
    }

    /**
     * Where to jump: the centre of the open column next to the route's last rim cell that drops the deepest (y is the
     * landing floor). Falls back to the hole centre.
     */
    private static Point dropPoint(DungeonMap map, long rim, Hole hole) {
        int x = Cell.x(rim), y = Cell.y(rim), z = Cell.z(rim);
        int bestLand = Integer.MAX_VALUE, bx = 0, bz = 0;
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            int nx = x + d[0], nz = z + d[1];
            if (!map.isOpen(nx, y, nz) || !map.isOpen(nx, y + 1, nz)) continue;
            int land = map.landingY(nx, nz, y);
            if (land != Integer.MIN_VALUE && land < bestLand) {
                bestLand = land;
                bx = nx;
                bz = nz;
            }
        }
        if (bestLand == Integer.MAX_VALUE) return new Point(hole.centerX(), hole.y() - hole.depth(), hole.centerZ());
        return new Point(bx + 0.5, bestLand, bz + 0.5);
    }

    private static Route route(DungeonMap map, long[] cells, Point target, boolean boss, Hole hole, boolean complete,
                               boolean mob) {
        List<Point> sharp = PathGeometry.simplify(map, cells);
        if (complete) {
            // final step onto the target (for the boss, into the drop column at rim height)
            Point last = sharp.getLast();
            Point onFloor = new Point(target.x(), last.y(), target.z());
            if (onFloor.distanceSq(last.x(), last.y(), last.z()) > 0.25) sharp.add(onFloor);
        }
        List<Point> clean = PathGeometry.rounded(sharp);
        return new Route(List.copyOf(sharp), List.copyOf(clean), target, boss, hole, complete, mob, null);
    }

    /** Standable cells within 2 blocks of a treasure, since it usually sits on or in a block. */
    private static void addGoalsAround(DungeonMap map, Point t, LongOpenHashSet goals) {
        int tx = (int) Math.floor(t.x()), ty = (int) Math.floor(t.y()), tz = (int) Math.floor(t.z());
        for (int r = 2; r <= 4 && goals.isEmpty(); r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    for (short s : map.stand(tx + dx, tz + dz)) {
                        if (Math.abs(s - ty) <= r + 1) goals.add(Cell.pack(tx + dx, s, tz + dz));
                    }
                }
            }
        }
    }

    private static boolean offRoute(Route r, Point p) {
        List<Point> pts = r.sharp();
        if (pts.size() < 2) return false;
        return nearestOnRoute(pts, p).distSq > OFF_ROUTE_SQ;
    }

    private static String targetsKey(List<Point> treasures) {
        StringBuilder sb = new StringBuilder();
        for (Point t : treasures) {
            sb.append((int) Math.floor(t.x())).append(',').append((int) Math.floor(t.y())).append(',')
                    .append((int) Math.floor(t.z())).append(';');
        }
        return sb.toString();
    }

    /** Grid (blocks) clear mob positions are snapped to for the replan key, so a mob walking around doesn't replan every tick. */
    private static final int MOB_KEY_GRID = 6;

    private static String mobsKey(List<Point> mobs) {
        StringBuilder sb = new StringBuilder();
        for (Point m : mobs) {
            sb.append(Math.floorDiv((int) Math.floor(m.x()), MOB_KEY_GRID)).append(',')
                    .append(Math.floorDiv((int) Math.floor(m.z()), MOB_KEY_GRID)).append(';');
        }
        return sb.toString();
    }

    private void clearRoute() {
        route = null;
        extraRoutes = List.of();
        plannedKey = "";
        plannedMapVersion = -1;
        lastStart = Long.MIN_VALUE;
    }


    private List<String> blacklistOptions() {
        List<String> options = new ArrayList<>(dev.telemetric.game.TelosLocations.dungeons());
        Set<String> keys = new HashSet<>();
        for (String s : options) keys.add(DungeonTracker.normalize(s));
        for (String seen : DungeonTracker.get().seenDungeons()) {
            if (keys.add(DungeonTracker.normalize(seen))) options.add(seen);
        }
        return options;
    }

    private boolean isBlacklisted(String dungeon) {
        if (dungeon == null) return false;
        String key = DungeonTracker.normalize(dungeon);
        for (String entry : blacklist.get()) if (DungeonTracker.normalize(entry).equals(key)) return true;
        return false;
    }

    private void toggleCurrentDungeon() {
        DungeonTracker tracker = DungeonTracker.get();
        String name = tracker.isInDungeon() ? tracker.dungeonName() : null;
        if (name == null) {
            Toasts.error("Not in a dungeon (or Wayfinder is off)");
            return;
        }
        String key = DungeonTracker.normalize(name);
        String entry = name;
        for (String option : blacklistOptions()) {
            if (DungeonTracker.normalize(option).equals(key)) {
                entry = option;
                break;
            }
        }
        boolean wasListed = isBlacklisted(name);
        if (wasListed) {
            for (String e : blacklist.get()) if (DungeonTracker.normalize(e).equals(key)) blacklist.toggle(e);
            Toasts.info(name + " removed from the blacklist");
        } else {
            blacklist.toggle(entry);
            Toasts.info(name + " blacklisted");
        }
    }


    private record Nearest(int segment, Point point, double distSq) {}

    private static Nearest nearestOnRoute(List<Point> pts, Point p) {
        int bestSeg = 0;
        Point bestPoint = pts.getFirst();
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < pts.size() - 1; i++) {
            Point a = pts.get(i), b = pts.get(i + 1);
            double abx = b.x() - a.x(), aby = b.y() - a.y(), abz = b.z() - a.z();
            double len = abx * abx + aby * aby + abz * abz;
            double t = len < 1e-9 ? 0 : ((p.x() - a.x()) * abx + (p.y() - a.y()) * aby + (p.z() - a.z()) * abz) / len;
            t = Math.max(0, Math.min(1, t));
            Point q = a.lerp(b, t);
            double d = q.distanceSq(p.x(), p.y(), p.z());
            if (d < bestDist) {
                bestDist = d;
                bestSeg = i;
                bestPoint = q;
            }
        }
        return new Nearest(bestSeg, bestPoint, bestDist);
    }

    private void draw(WorldRenderAdapter.LineSink sink) {
        if (!isEnabled() || !DungeonAdapter.isInDungeon()) return;
        DungeonTracker tracker = DungeonTracker.get();
        if (showPads.get()) drawPads(sink, tracker);
        if (showOrbs.get()) drawOrbs(sink);
        Route r = route;
        Point player = DungeonAdapter.playerPos();
        boolean markAll = markAllMobs.get() && tracker.hasGoal() && tracker.isMapped()
                && !isBlacklisted(tracker.dungeonName());
        List<DungeonAdapter.MobBody> bodies = markAll || (r != null && r.mob())
                ? DungeonAdapter.mobBodies(tracker.goalMobName(), PlayerAdapter.partialTick()) : List.of();
        if (markAll) {
            int mc = mobColor.at(1);
            float mw = (float) (double) lineWidth.get();
            for (DungeonAdapter.MobBody b : bodies) drawScan(sink, b, mc, mw, throughWalls.get());
        }
        if (r == null || player == null) return;
        drawRoute(sink, r, player, bodies, markAll);
        if (r.mob()) for (Route extra : extraRoutes) drawRoute(sink, extra, player, bodies, markAll);
    }

    private void drawRoute(WorldRenderAdapter.LineSink sink, Route r, Point player,
                           List<DungeonAdapter.MobBody> bodies, boolean markAll) {
        List<Point> pts = switch (style.get()) {
            case CLEAN -> r.clean();
            case SHARP -> r.sharp();
        };
        if (pts.isEmpty()) return;
        // boss: the route ends at the edge you jump from (the fall itself isn't drawn), and the marker stands on the
        // walkway just before it, so it's always at the height you walk at
        Point bossMark = null;
        if (r.boss()) {
            List<Point> walk = untilDrop(pts, r.hole());
            bossMark = trimEnd(walk, BOSS_MARK_BACK).getLast();
            pts = walk;
        }
        pts = trimEnd(pts, lineEndGap.get());
        ColorSetting ramp = r.orb() != null ? orbSetting(r.orb()) : r.boss() ? bossColor : r.mob() ? mobColor : treasureColor;
        // a gradient runs along the route (you = start, target = end); the target marker uses the end colour
        int color = ramp.at(1);
        float w = (float) (double) lineWidth.get();
        boolean tw = throughWalls.get();

        // start from where the player is on the route, so the line never trails behind them
        if (showLine.get() && pts.size() >= 2 && !(r.mob() && nearMob(player, r.target(), bodies))) {
            Nearest n = nearestOnRoute(pts, new Point(player.x(), player.y() + PathGeometry.LIFT, player.z()));
            Point prev = n.point();
            double total = 0, done = 0;
            if (!ramp.isUniform()) {
                Point a = prev;
                for (int i = n.segment() + 1; i < pts.size(); i++) {
                    total += dist(a, pts.get(i));
                    a = pts.get(i);
                }
            }
            for (int i = n.segment() + 1; i < pts.size(); i++) {
                Point next = pts.get(i);
                if (total <= 0) {
                    sink.line(prev.x(), prev.y(), prev.z(), next.x(), next.y(), next.z(), color, w, tw);
                } else {
                    double len = dist(prev, next);
                    int steps = Math.max(1, (int) Math.ceil(len / 2)); // short pieces so multi-stop gradients show
                    for (int k = 0; k < steps; k++) {
                        double t0 = k / (double) steps, t1 = (k + 1) / (double) steps;
                        sink.line(prev.x() + (next.x() - prev.x()) * t0, prev.y() + (next.y() - prev.y()) * t0,
                                prev.z() + (next.z() - prev.z()) * t0, prev.x() + (next.x() - prev.x()) * t1,
                                prev.y() + (next.y() - prev.y()) * t1, prev.z() + (next.z() - prev.z()) * t1,
                                ramp.at((float) ((done + len * t0) / total)), ramp.at((float) ((done + len * t1) / total)), w, tw);
                    }
                    done += len;
                }
                prev = next;
            }
        }
        // If it's not complete (sealed off or unexplored), the route stops where the open way ends, never a line through
        // blocks. The target marker still shows where to go.
        if (r.orb() != null) {
            if (!showOrbs.get()) drawTreasure(sink, r.target(), color, w, tw); // else the orb marker is already there
        } else if (r.boss()) drawBossMark(sink, bossMark, color, w, tw);
        else if (r.mob()) drawMobTarget(sink, r.target(), bodies, markAll, color, w, tw);
        else drawTreasure(sink, r.target(), color, w, tw);
    }

    /** Within this many blocks of the route's clear mob the line hides (the scan rings stay). */
    private static final double MOB_LINE_HIDE = 12;

    /** True if you're within {@link #MOB_LINE_HIDE} of the route's clear mob (the live one, else the planned spot). */
    private static boolean nearMob(Point player, Point target, List<DungeonAdapter.MobBody> bodies) {
        double tx = target.x(), ty = target.y(), tz = target.z();
        double bestD = MOB_FOLLOW_RANGE * MOB_FOLLOW_RANGE;
        for (DungeonAdapter.MobBody b : bodies) {
            double dx = b.x() - target.x(), dz = b.z() - target.z(), d = dx * dx + dz * dz;
            if (d < bestD) {
                bestD = d;
                tx = b.x();
                ty = b.y();
                tz = b.z();
            }
        }
        return player.distanceSq(tx, ty, tz) <= MOB_LINE_HIDE * MOB_LINE_HIDE;
    }

    /** How far (blocks, sideways) a live clear mob may have walked from the planned target and still be "the" target. */
    private static final double MOB_FOLLOW_RANGE = 10;

    /**
     * The route's clear mob: scan rings on the live mob nearest the planned target (it walks, the plan lags a bit), or
     * on the planned spot if it isn't in sight. With Mark All on, the live mob already has its rings.
     */
    private void drawMobTarget(WorldRenderAdapter.LineSink sink, Point target, List<DungeonAdapter.MobBody> bodies,
                               boolean markAll, int color, float w, boolean tw) {
        DungeonAdapter.MobBody best = null;
        double bestD = MOB_FOLLOW_RANGE * MOB_FOLLOW_RANGE;
        for (DungeonAdapter.MobBody b : bodies) {
            double dx = b.x() - target.x(), dz = b.z() - target.z(), d = dx * dx + dz * dz;
            if (d < bestD) {
                bestD = d;
                best = b;
            }
        }
        if (best != null && markAll) return;
        drawScan(sink, best != null ? best : new DungeonAdapter.MobBody(target.x(), target.y(), target.z(), 1.8, 0.6),
                color, w, tw);
    }

    /**
     * Clear mob marker: two halo rings sweeping up and down the mob's body in opposite directions (eased, with a short
     * fading trail behind them and turning notches), crossing in the middle with a small swell, over a faint floor ring.
     * With Scan Rings off it's the treasure halo at the mob's feet. Timing: {@link Durations#MOB_SCAN_LOOP}.
     */
    private void drawScan(WorldRenderAdapter.LineSink sink, DungeonAdapter.MobBody b, int color, float w, boolean tw) {
        if (!scanRings.get()) {
            drawBeacon(sink, b.x(), b.y(), b.z(), false, false, color, w, tw);
            return;
        }
        long now = System.currentTimeMillis();
        double speed = scanSpeed.get();
        int scanMs = (int) Math.round(Durations.loop(Durations.MOB_SCAN_LOOP) / speed);
        int spinMs = (int) Math.round(Durations.loop(Durations.TREASURE_SPIN_LOOP) / speed);
        double p = phase(now, scanMs) * Math.PI * 2;
        double h = 0.5 - 0.5 * Math.cos(p); // 0 → 1 → 0, eased at both ends
        double vel = Math.sin(p);           // > 0 while the first ring rises
        double spin = phase(now, spinMs) * Math.PI * 2;
        double cross = 1 - Math.abs(2 * h - 1); // 1 where the rings meet
        double r = Math.max(0.55, b.width() * 0.5 + 0.3) * (1 + 0.12 * cross * cross);
        double bottom = b.y() + 0.06, span = b.height() + 0.12;

        // faint floor ring under the mob, so it reads from above too
        arc(sink, b.x(), b.y() + 0.04, b.z(), Math.max(0.55, b.width() * 0.5 + 0.3), 0, Math.PI * 2, 32,
                ColorUtil.fade(color, 1 / 255.0 * 70), w, tw);
        scanRing(sink, b.x(), bottom + h * span, b.z(), r, vel, spin, color, w, tw);
        scanRing(sink, b.x(), bottom + (1 - h) * span, b.z(), r, -vel, -spin, color, w, tw);
    }

    /** One scan ring at height {@code y}; {@code vel} = vertical motion (-1..1, sign = direction) for the trail. */
    private void scanRing(WorldRenderAdapter.LineSink sink, double x, double y, double z, double r, double vel,
                          double spin, int color, float w, boolean tw) {
        int n = 40;
        if (scanPlane.get()) {
            int fill = ColorUtil.fade(color, 1 / 255.0 * 36);
            for (int i = 0; i < n; i++) {
                double a0 = i * Math.PI * 2 / n, a1 = (i + 1) * Math.PI * 2 / n;
                sink.quad(x, y, z, x + Math.cos(a0) * r, y, z + Math.sin(a0) * r,
                        x + Math.cos(a1) * r, y, z + Math.sin(a1) * r, x, y, z, fill, tw);
            }
        }
        arc(sink, x, y, z, r, 0, Math.PI * 2, n, color, w, tw);
        // trail: ghost rings behind the motion, longer and brighter the faster the ring moves
        double s = Math.abs(vel);
        int trail = 3;
        for (int k = 1; k <= trail; k++) {
            int a = (int) (150 * s * (1 - k / (double) (trail + 1)));
            if (a < 6) continue;
            double ty = y - Math.signum(vel) * k * 0.07 * (0.4 + s);
            arc(sink, x, ty, z, r * (1 - 0.03 * k), 0, Math.PI * 2, n / 2, ColorUtil.fade(color, 1 / 255.0 * a), w, tw);
        }
        // four notches turning around the ring
        for (int i = 0; i < 4; i++) {
            double a = spin + i * Math.PI / 2;
            double c = Math.cos(a), sn = Math.sin(a);
            sink.line(x + c * r, y, z + sn * r, x + c * (r + 0.18), y, z + sn * (r + 0.18), color, w, tw);
            arc(sink, x, y, z, r + 0.1, a - 0.18, a + 0.18, 3, ColorUtil.fade(color, 1 / 255.0 * 160), w, tw);
        }
    }

    /** The route without its last {@code gap} blocks (a point list of at least one point). */
    private static List<Point> trimEnd(List<Point> pts, double gap) {
        if (gap <= 0 || pts.size() < 2) return pts;
        List<Point> out = new ArrayList<>(pts);
        while (out.size() >= 2 && gap > 0) {
            Point b = out.removeLast(), a = out.getLast();
            double len = dist(a, b);
            if (len > gap) {
                out.add(b.lerp(a, gap / len));
                return out;
            }
            gap -= len;
        }
        return out;
    }

    private static double dist(Point a, Point b) {
        double dx = a.x() - b.x(), dy = a.y() - b.y(), dz = a.z() - b.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * The treasure marker: a soft light beam, a spinning gem bobbing above the chest, a halo on the floor with a
     * dashed ring turning around it and a ripple spreading out. Looping times come from {@link Durations}; with
     * animations off it stands still.
     */
    private void drawTreasure(WorldRenderAdapter.LineSink sink, Point t, int color, float w, boolean tw) {
        drawBeacon(sink, t.x(), t.y(), t.z(), true, true, color, w, tw);
    }

    /** The animated marker parts at a floor point; {@code beam} / {@code gem} = draw those too (if their setting is on). */
    private void drawBeacon(WorldRenderAdapter.LineSink sink, double px, double py, double pz, boolean beamOn,
                            boolean gem, int color,
                            float w, boolean tw) {
        long now = System.currentTimeMillis();
        int pulseMs = Durations.loop(Durations.AMBIENT_LOOP), spinMs = (int) Math.round(Durations.loop(Durations.TREASURE_SPIN_LOOP) / spinSpeed.get());
        double pulse = 0.5 + 0.5 * Math.sin(phase(now, pulseMs) * Math.PI * 2);
        double spin = phase(now, spinMs) * Math.PI * 2;
        double bob = 0.12 * Math.sin(phase(now, pulseMs * 2) * Math.PI * 2);
        double x = px, y = py + 0.04, z = pz;
        int base = color;

        // light beam: two crossed planes, fading towards the top, so the spot reads from across the room
        double beam = beamHeight.get();
        if (beamOn && markerBeam.get()) {
            double bw = 0.16 + 0.04 * pulse;
            int segs = 8;
            for (int i = 0; i < segs; i++) {
                double y0 = y + 0.1 + i * beam / segs, y1 = y + 0.1 + (i + 1) * beam / segs;
                int a = (int) (110 * (1 - i / (double) segs) * (0.7 + 0.3 * pulse));
                int c = ColorUtil.fade(base, 1 / 255.0 * a);
                sink.quad(x - bw, y0, z, x + bw, y0, z, x + bw, y1, z, x - bw, y1, z, c, tw);
                sink.quad(x, y0, z - bw, x, y0, z + bw, x, y1, z + bw, x, y1, z - bw, c, tw);
            }
        }

        // floor halo: a faint filled disc and a crisp rim
        if (markerHalo.get()) {
            int n = 32;
            int fill = ColorUtil.fade(base, 1 / 255.0 * (int) (38 + 34 * pulse));
            for (int i = 0; i < n; i++) {
                double a0 = i * Math.PI * 2 / n, a1 = (i + 1) * Math.PI * 2 / n;
                double x0 = x + Math.cos(a0) * TREASURE_HALO, z0 = z + Math.sin(a0) * TREASURE_HALO;
                double x1 = x + Math.cos(a1) * TREASURE_HALO, z1 = z + Math.sin(a1) * TREASURE_HALO;
                sink.quad(x, y, z, x0, y, z0, x1, y, z1, x, y, z, fill, tw);
                sink.line(x0, y, z0, x1, y, z1, base, w, tw);
            }
            // dashed outer ring turning slowly
            double ringR = TREASURE_HALO + 0.32;
            int dashes = 8;
            int dashColor = ColorUtil.fade(base, 1 / 255.0 * (int) (150 + 80 * pulse));
            for (int i = 0; i < dashes; i++) {
                double a0 = spin + i * Math.PI * 2 / dashes, a1 = a0 + Math.PI * 2 / dashes * 0.55;
                arc(sink, x, y, z, ringR, a0, a1, 4, dashColor, w, tw);
            }
        }
        // ripple spreading out and fading
        if (markerRipple.get() && pulseMs > 0) {
            double p = phase(now, pulseMs);
            double e = 1 - Math.pow(1 - p, 3);
            int ra = (int) (200 * (1 - p));
            if (ra > 4) arc(sink, x, y, z, TREASURE_HALO * 0.6 + e * 1.4, 0, Math.PI * 2, 40, ColorUtil.fade(base, 1 / 255.0 * ra), w, tw);
        }

        if (!gem || !markerGem.get()) return;
        // gem: an octahedron spinning and bobbing above the chest, translucent faces and solid edges
        double gy = y + 2.3 + bob, gr = 0.3, gh = 0.46;
        double[][] eq = new double[4][];
        for (int i = 0; i < 4; i++) {
            double a = spin + i * Math.PI / 2;
            eq[i] = new double[]{x + Math.cos(a) * gr, gy, z + Math.sin(a) * gr};
        }
        int face = ColorUtil.fade(base, 1 / 255.0 * (int) (70 + 50 * pulse));
        for (int i = 0; i < 4; i++) {
            double[] a = eq[i], b = eq[(i + 1) % 4];
            sink.quad(a[0], a[1], a[2], b[0], b[1], b[2], x, gy + gh, z, x, gy + gh, z, face, tw);
            sink.quad(a[0], a[1], a[2], b[0], b[1], b[2], x, gy - gh, z, x, gy - gh, z, face, tw);
            sink.line(a[0], a[1], a[2], b[0], b[1], b[2], base, w, tw);
            sink.line(a[0], a[1], a[2], x, gy + gh, z, base, w, tw);
            sink.line(a[0], a[1], a[2], x, gy - gh, z, base, w, tw);
        }
        // a thin tether from the gem down to the chest
        sink.line(x, gy - gh, z, x, y + 1.05, z, ColorUtil.fade(base, 1 / 255.0 * 120), w, tw);
    }

    private static final double TREASURE_HALO = 0.85;
    private static final double ORB_RADIUS = 0.6;

    private ColorSetting orbSetting(DungeonAdapter.OrbColour c) {
        return switch (c) {
            case GREEN -> orbGreen;
            case RED -> orbRed;
            case YELLOW -> orbYellow;
        };
    }


    /** Key orbs: three spinning rings (a wire sphere) around each orb, plus an optional beam; always through walls. */
    private void drawOrbs(WorldRenderAdapter.LineSink sink) {
        // with Route To Orbs on, only the orb you can go to now is marked (green, then red, then yellow)
        Route cur = route;
        List<DungeonAdapter.KeyOrb> list = DungeonAdapter.keyOrbs();
        if (routeOrbs.get()) {
            if (cur == null || cur.orb() == null) return;
            list = list.stream().filter(o -> o.colour() == cur.orb()).toList();
        }
        if (list.isEmpty()) return;
        long now = System.currentTimeMillis();
        int pulseMs = Durations.loop(Durations.AMBIENT_LOOP);
        int spinMs = (int) Math.round(Durations.loop(Durations.TREASURE_SPIN_LOOP) / spinSpeed.get());
        double pulse = 0.5 + 0.5 * Math.sin(phase(now, pulseMs) * Math.PI * 2);
        double spin = phase(now, spinMs) * Math.PI * 2;
        float w = (float) (double) lineWidth.get();
        for (DungeonAdapter.KeyOrb o : list) {
            int base = orbSetting(o.colour()).at(1);
            double x = o.x(), y = o.y(), z = o.z(), r = ORB_RADIUS * (0.95 + 0.1 * pulse);
            int n = 28;
            for (int i = 0; i < n; i++) {
                double a0 = i * Math.PI * 2 / n, a1 = (i + 1) * Math.PI * 2 / n;
                double c0 = Math.cos(a0), s0 = Math.sin(a0), c1 = Math.cos(a1), s1 = Math.sin(a1);
                // equator
                sink.line(x + c0 * r, y, z + s0 * r, x + c1 * r, y, z + s1 * r, base, w, true);
                // two meridians, turning
                for (int m = 0; m < 2; m++) {
                    double yaw = spin + m * Math.PI / 2, cy = Math.cos(yaw), sy = Math.sin(yaw);
                    sink.line(x + c0 * r * cy, y + s0 * r, z + c0 * r * sy,
                            x + c1 * r * cy, y + s1 * r, z + c1 * r * sy, base, w, true);
                }
            }
            if (orbBeam.get()) {
                double beam = beamHeight.get(), bw = 0.12 + 0.04 * pulse;
                int segs = 8;
                for (int i = 0; i < segs; i++) {
                    double y0 = y + r + i * beam / segs, y1 = y + r + (i + 1) * beam / segs;
                    int c = ColorUtil.fade(base, 1 / 255.0 * (int) (110 * (1 - i / (double) segs) * (0.7 + 0.3 * pulse)));
                    sink.quad(x - bw, y0, z, x + bw, y0, z, x + bw, y1, z, x - bw, y1, z, c, true);
                    sink.quad(x, y0, z - bw, x, y0, z + bw, x, y1, z + bw, x, y1, z - bw, c, true);
                }
            }
        }
    }

    /** 0..1 position in a loop of {@code periodMs}; 0 when the loop is off. */
    private static double phase(long now, int periodMs) {
        return periodMs <= 0 ? 0 : (now % periodMs) / (double) periodMs;
    }

    private static void arc(WorldRenderAdapter.LineSink sink, double x, double y, double z, double r, double a0,
                            double a1, int steps, int color, float w, boolean tw) {
        for (int i = 0; i < steps; i++) {
            double b0 = a0 + (a1 - a0) * i / steps, b1 = a0 + (a1 - a0) * (i + 1) / steps;
            sink.line(x + Math.cos(b0) * r, y, z + Math.sin(b0) * r, x + Math.cos(b1) * r, y, z + Math.sin(b1) * r,
                    color, w, tw);
        }
    }

    /** A square around the column to jump into at rim height, a drop line down to the landing, and arrow heads. */
    /** How far before the edge of the drop the boss marker stands. */
    private static final double BOSS_MARK_BACK = 1.2;

    /**
     * The route up to the point where it falls into the boss drop: the first fall of more than 2 blocks that starts at
     * the drop's rim level and next to it (the whole route if there's none). Falls elsewhere on the way (a ledge, a
     * walkway after a jump pad) don't count, or the marker would stand halfway along the route.
     */
    private static List<Point> untilDrop(List<Point> pts, Hole hole) {
        for (int i = 0; i + 1 < pts.size(); i++) {
            Point a = pts.get(i);
            if (pts.get(i + 1).y() >= a.y() - 2) continue;
            if (hole == null) return pts.subList(0, i + 1);
            boolean atRim = Math.abs(a.y() - hole.y()) <= ROOM_LEVEL_MARGIN;
            boolean nearHole = a.x() >= hole.minX() - DROP_AREA && a.x() <= hole.maxX() + 1 + DROP_AREA
                    && a.z() >= hole.minZ() - DROP_AREA && a.z() <= hole.maxZ() + 1 + DROP_AREA;
            if (atRim && nearHole) return pts.subList(0, i + 1);
        }
        return pts;
    }

    /**
     * The boss marker, on the floor just before the drop: a halo with a turning dashed ring and ripple (Treasure
     * Marker settings), and a column of downward chevrons sliding down and fading - "jump down here".
     */
    private void drawBossMark(WorldRenderAdapter.LineSink sink, Point p, int color, float w, boolean tw) {
        if (p == null) return;
        double x = p.x(), y = p.y() - PathGeometry.LIFT, z = p.z();
        drawBeacon(sink, x, y, z, false, false, color, w, tw);
        if (!markerGem.get()) return;
        int ms = Durations.loop(Durations.AMBIENT_LOOP);
        double flow = phase(System.currentTimeMillis(), ms);
        double spin = phase(System.currentTimeMillis(), (int) Math.round(Durations.loop(Durations.TREASURE_SPIN_LOOP)
                / spinSpeed.get())) * Math.PI * 2;
        int count = 3;
        double top = y + 2.6, step = 0.55;
        for (int k = 0; k < count; k++) {
            double f = (k + flow) / count; // 0 = top, 1 = bottom
            double cy = top - f * step * count;
            // fade in at the top, out near the floor
            double a = Math.min(1, Math.min(f * 3, (1 - f) * 3));
            if (a <= 0.02) continue;
            int c = ColorUtil.fade(color, a);
            double r = 0.38 + 0.12 * (1 - f);
            chevron(sink, x, cy, z, r, spin, c, w, tw);
        }
    }

    /** A four-sided downward arrow head (an open pyramid tip) at {@code y}, turned by {@code angle}. */
    private static void chevron(WorldRenderAdapter.LineSink sink, double x, double y, double z, double r, double angle,
                                int color, float w, boolean tw) {
        for (int i = 0; i < 4; i++) {
            double a = angle + i * Math.PI / 2;
            sink.line(x + Math.cos(a) * r, y + r * 0.8, z + Math.sin(a) * r, x, y, z, color, w, tw);
        }
    }

    /**
     * Debug: every jump pad seen. Usable pads (a floor found 0..3 below the particle source) get a box on that floor,
     * unresolved ones a red box at the particle source. A vertical tick joins the floor and the source.
     */
    private void drawPads(WorldRenderAdapter.LineSink sink, DungeonTracker tracker) {
        Point p = DungeonAdapter.playerPos();
        if (p == null) return;
        DungeonMap map = tracker.map();
        for (long src : map.padSources()) {
            int x = Cell.x(src), y = Cell.y(src), z = Cell.z(src);
            if (Math.abs(x - p.x()) > PAD_DEBUG_RANGE || Math.abs(z - p.z()) > PAD_DEBUG_RANGE) continue;
            int stand = map.standNear(x, y, z, 0, 3);
            if (stand == Integer.MIN_VALUE) {
                rect(sink, x + 0.05, z + 0.05, x + 0.95, z + 0.95, y + 0.5, PAD_BAD_DEBUG_COLOR, 2f, true);
                continue;
            }
            double fy = map.floorHeight(x, stand, z) + 0.05;
            rect(sink, x + 0.05, z + 0.05, x + 0.95, z + 0.95, fy, PAD_DEBUG_COLOR, 2f, true);
            sink.line(x + 0.5, fy, z + 0.5, x + 0.5, y + 0.5, z + 0.5, PAD_DEBUG_COLOR, 2f, true);
        }
    }

    private static void rect(WorldRenderAdapter.LineSink sink, double x0, double z0, double x1, double z1, double y,
                             int color, float w, boolean tw) {
        sink.line(x0, y, z0, x1, y, z0, color, w, tw);
        sink.line(x1, y, z0, x1, y, z1, color, w, tw);
        sink.line(x1, y, z1, x0, y, z1, color, w, tw);
        sink.line(x0, y, z1, x0, y, z0, color, w, tw);
    }
}
