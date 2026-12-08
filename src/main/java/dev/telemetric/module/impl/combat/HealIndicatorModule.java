package dev.telemetric.module.impl.combat;

import dev.telemetric.api.PartyClient;
import dev.telemetric.game.AllyHealthAdapter;
import dev.telemetric.game.AllyHealthAdapter.Ally;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.game.WorldLabelAdapter;
import dev.telemetric.game.WorldRenderAdapter;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorSetting;
import dev.telemetric.setting.impl.EnumSetting;
import dev.telemetric.setting.impl.GroupSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.render.BadgeText;
import dev.telemetric.ui.render.ColorUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Heal Indicator: a symbol (red cross by default) under every hurt player around you, so a healer sees at a glance who
 * needs help. The symbol fills up with the player's health, flashes and leaves a fading "lost health" ghost when they
 * take damage, pops when they get healed, and pulses with a ripple once they drop below the critical threshold.
 * <p>
 * Health comes from {@link AllyHealthAdapter} (Telos syncs other players' real HP). Shapes are drawn through
 * {@link WorldRenderAdapter}, the HP text through {@link WorldLabelAdapter}. All animation is time based.
 */
public final class HealIndicatorModule extends Module {

    public enum Symbol implements EnumSetting.Nameable {
        CROSS("Cross"), PLUS("Plus"), HEART("Heart"), DIAMOND("Diamond"), CIRCLE("Circle"), RING("Ring");

        private final String label;

        Symbol(String label) {
            this.label = label;
        }

        @Override
        public String displayName() {
            return label;
        }
    }

    public enum Placement implements EnumSetting.Nameable {
        FLOOR("Floor"), ABOVE_HEAD("Above Head");

        private final String label;

        Placement(String label) {
            this.label = label;
        }

        @Override
        public String displayName() {
            return label;
        }
    }

    public enum Fill implements EnumSetting.Nameable {
        HEALTH("Health Level"), SOLID("Solid"), NONE("Outline Only");

        private final String label;

        Fill(String label) {
            this.label = label;
        }

        @Override
        public String displayName() {
            return label;
        }
    }

    public enum HpText implements EnumSetting.Nameable {
        NONE("None"), PERCENT("Percent"), NUMBER("Number");

        private final String label;

        HpText(String label) {
            this.label = label;
        }

        @Override
        public String displayName() {
            return label;
        }
    }

    // --- who ---
    private final NumberSetting range = add(new NumberSetting("Range",
            "Only players this close get an indicator", 32, 4, 64, 1).withSuffix(" blocks"));
    private final NumberSetting showBelow = add(new NumberSetting("Show Below",
            "Show the indicator once a player's health is below this (100 % = always, also at full health)",
            90, 5, 100, 1).withSuffix("%"));
    private final NumberSetting maxPlayers = add(new NumberSetting("Max Players",
            "At most this many indicators, nearest players first", 12, 1, 40, 1));
    private final BooleanSetting partyOnly = add(new BooleanSetting("Party Only",
            "Only players in your Telemetric party (/tm party); nobody while you're not in one", false));
    private final BooleanSetting includeSelf = add(new BooleanSetting("Include Self",
            "Also mark yourself (handy to try out the look)", false));
    private final BooleanSetting throughWalls = add(new BooleanSetting("Through Walls",
            "Show indicators even behind walls and floors", true));

    // --- look ---
    private final EnumSetting<Symbol> symbol = add(new EnumSetting<>("Symbol",
            "Shape of the indicator", Symbol.CROSS));
    private final EnumSetting<Placement> placement = add(new EnumSetting<>("Placement",
            "Floor: flat on the ground under the player · Above Head: upright and facing you, over the name",
            Placement.FLOOR));
    private final BooleanSetting followCamera = add(new BooleanSetting("Follow Camera",
            "Turn the symbol with your camera · off: fixed world orientation", true));
    private final NumberSetting size = add(new NumberSetting("Size",
            "Width of the symbol", 0.9, 0.3, 2.5, 0.05).withSuffix(" blocks"));
    private final NumberSetting headOffset = add(new NumberSetting("Head Offset",
            "Height of the symbol above the player's head", 0.8, 0, 3, 0.05).withSuffix(" blocks")
            .visibleWhen(() -> placement.get() == Placement.ABOVE_HEAD));
    private final EnumSetting<Fill> fill = add(new EnumSetting<>("Fill",
            "Health Level: the symbol fills up with the player's health · Solid: always full · Outline Only",
            Fill.HEALTH));
    private final NumberSetting opacity = add(new NumberSetting("Opacity",
            "Opacity of the whole indicator", 85, 10, 100, 1).withSuffix("%"));

    private final GroupSetting colors = add(new GroupSetting("Colors", "Symbol and outline colours"));
    private final ColorSetting color = add(colors.child(new ColorSetting("Color",
            "Symbol colour", 0xFFEF4444)));
    private final BooleanSetting colorByHealth = add(colors.child(new BooleanSetting("Color by Health",
            "Blend between the three colours below by health instead of using one colour", false)));
    private final ColorSetting highColor = add(colors.child(new ColorSetting("High Color",
            "Colour at full health", 0xFF4ADE80)).visibleWhen(colorByHealth::get));
    private final ColorSetting midColor = add(colors.child(new ColorSetting("Mid Color",
            "Colour at half health", 0xFFFACC15)).visibleWhen(colorByHealth::get));
    private final ColorSetting lowColor = add(colors.child(new ColorSetting("Low Color",
            "Colour at no health", 0xFFEF4444)).visibleWhen(colorByHealth::get));
    private final BooleanSetting outline = add(colors.child(new BooleanSetting("Outline",
            "A crisp line around the symbol", true)));
    private final ColorSetting outlineColor = add(colors.child(new ColorSetting("Outline Color",
            "Colour of the outline", 0xFFFFFFFF)).visibleWhen(outline::get));
    private final NumberSetting lineWidth = add(colors.child(new NumberSetting("Line Width",
            "Thickness of the outline", 2, 1, 6, 0.5).withSuffix("px")).visibleWhen(outline::get));

    // --- animation ---
    private final GroupSetting anim = add(new GroupSetting("Animation",
            "Motion of the indicator (all follow Interface → Anim Speed)"));
    private final BooleanSetting pulse = add(anim.child(new BooleanSetting("Pulse",
            "The symbol breathes softly", true)));
    private final BooleanSetting spin = add(anim.child(new BooleanSetting("Spin",
            "The symbol turns slowly (off: it always faces you)", false)));
    private final NumberSetting spinSpeed = add(anim.child(new NumberSetting("Spin Speed",
            "Speed of the spin", 1, 0.25, 3, 0.05).withSuffix("x")).visibleWhen(spin::get));
    private final BooleanSetting damageFlash = add(anim.child(new BooleanSetting("Damage Flash",
            "Flash and leave a fading ghost of the lost health when the player takes damage", true)));
    private final ColorSetting flashColor = add(anim.child(new ColorSetting("Flash Color",
            "Colour of the damage flash and the lost-health ghost", 0xFFFFFFFF)).visibleWhen(damageFlash::get));
    private final BooleanSetting healPop = add(anim.child(new BooleanSetting("Heal Pop",
            "Pop and send out a ring when the player gets healed", true)));
    private final ColorSetting healColor = add(anim.child(new ColorSetting("Heal Color",
            "Colour of the heal ring", 0xFF4ADE80)).visibleWhen(healPop::get));

    private final GroupSetting critical = add(new GroupSetting("Critical",
            "Extra urgency once a player is very low"));
    private final NumberSetting criticalBelow = add(critical.child(new NumberSetting("Critical Below",
            "Health below which a player counts as critical (0 = off)", 35, 0, 100, 1).withSuffix("%")));
    private final BooleanSetting criticalRipple = add(critical.child(new BooleanSetting("Ripple",
            "Rings spreading out from critical players", true)));
    private final BooleanSetting criticalFastPulse = add(critical.child(new BooleanSetting("Fast Pulse",
            "Critical players pulse faster and stronger the lower they are", true)));

    private final GroupSetting text = add(new GroupSetting("HP Text", "Health text next to the symbol"));
    private final EnumSetting<HpText> hpText = add(text.child(new EnumSetting<>("Show",
            "Health shown next to the symbol", HpText.NONE)));
    private final NumberSetting textSize = add(text.child(new NumberSetting("Text Size",
            "Height of the health text", 0.22, 0.08, 0.6, 0.01).withSuffix(" blocks"))
            .visibleWhen(() -> hpText.get() != HpText.NONE));

    /** Per-player animation state, keyed by entity id. Render thread only. */
    private static final class Track {
        float vis;          // 0..1 fade/scale in
        float shown = -1;   // smoothed health fraction
        float ghost = -1;   // trailing "lost health" fraction
        float last = -1;    // last raw fraction, to detect damage / heals
        long hurtAt, healAt, ghostHoldUntil;
        boolean present;
        Ally ally;          // last seen state (kept while fading out)
    }

    private final Map<Integer, Track> tracks = new HashMap<>();
    private long lastFrameNs;
    /** Positions this frame for the label source (render thread). */
    private final List<WorldLabelAdapter.Label> frameLabels = new ArrayList<>();

    public HealIndicatorModule() {
        super("Heal Indicator", "Marks hurt players around you with a health symbol (red cross by default)",
                Category.SOCIAL);
        WorldRenderAdapter.addDrawer(this::draw);
        WorldLabelAdapter.addSource(pt -> isEnabled() ? List.copyOf(frameLabels) : List.of());
    }

    @Override
    protected void onDisable() {
        tracks.clear();
        frameLabels.clear();
    }

    // ------------------------------------------------------------------------------------------------ state update

    private float dtMs() {
        long now = System.nanoTime();
        float dt = lastFrameNs == 0 ? 16f : Math.min(250f, (now - lastFrameNs) / 1_000_000f);
        lastFrameNs = now;
        return dt;
    }

    /** Fraction of the way to move this frame for an ease towards a target over {@code durationMs} (0 = jump). */
    private static float approach(float dt, int durationMs) {
        return durationMs <= 0 ? 1f : (float) (1 - Math.exp(-dt * 3.0 / durationMs));
    }

    private boolean wanted(Ally a) {
        double below = showBelow.get();
        return below >= 100 || a.fraction() * 100 < below;
    }

    private Set<String> partyNames() {
        PartyClient.Party p = PartyClient.party();
        if (p == null || p.members() == null) return Set.of();
        Set<String> out = new HashSet<>();
        for (PartyClient.Member m : p.members()) if (m.name() != null) out.add(m.name().toLowerCase(Locale.ROOT));
        return out;
    }

    private void update(float dt, long now) {
        List<Ally> allies = AllyHealthAdapter.scan(range.get(), includeSelf.get(), PlayerAdapter.partialTick());
        Set<String> party = partyOnly.get() ? partyNames() : null;
        for (Track t : tracks.values()) t.present = false;
        int count = 0, limit = maxPlayers.getInt();
        for (Ally a : allies) {
            if (party != null && !a.self() && !party.contains(a.name().toLowerCase(Locale.ROOT))) continue;
            boolean want = count < limit && wanted(a);
            Track t = tracks.get(a.id());
            if (t == null) {
                if (!want) continue;
                t = new Track();
                tracks.put(a.id(), t);
            }
            if (want) count++;
            t.present = want;
            t.ally = a; // keeps following the player while it fades out
            float f = a.fraction();
            if (t.last < 0) {
                t.shown = t.ghost = t.last = f;
            } else if (f < t.last - 0.004f) {
                t.hurtAt = now;
                t.ghost = Math.max(t.ghost, t.shown);
                t.ghostHoldUntil = now + Durations.scaled(Durations.MAX);
            } else if (f > t.last + 0.004f) {
                t.healAt = now;
            }
            t.last = f;
        }
        int fadeIn = Durations.scaled(Durations.STANDARD), fadeOut = Durations.scaled(Durations.STANDARD);
        int smooth = Durations.scaled(Durations.DRAWER), ghostDecay = Durations.scaled(Durations.COMPLEX);
        Iterator<Track> it = tracks.values().iterator();
        while (it.hasNext()) {
            Track t = it.next();
            float target = t.present ? 1f : 0f;
            t.vis += (target - t.vis) * approach(dt, t.present ? fadeIn : fadeOut);
            if (!t.present && t.vis < 0.02f) {
                it.remove();
                continue;
            }
            t.shown += (t.last - t.shown) * approach(dt, smooth);
            if (t.ghost < t.shown || !damageFlash.get()) t.ghost = t.shown;
            else if (now >= t.ghostHoldUntil) t.ghost += (t.shown - t.ghost) * approach(dt, ghostDecay);
        }
    }

    // ------------------------------------------------------------------------------------------------ drawing

    private void draw(WorldRenderAdapter.LineSink sink) {
        if (!isEnabled()) {
            if (!tracks.isEmpty()) tracks.clear();
            frameLabels.clear();
            return;
        }
        long now = System.currentTimeMillis();
        update(dtMs(), now);
        frameLabels.clear();
        float yaw = WorldRenderAdapter.cameraYaw(), pitch = WorldRenderAdapter.cameraPitch();
        boolean tw = throughWalls.get();
        for (Track t : tracks.values()) {
            if (t.ally != null) drawOne(sink, t, now, yaw, pitch, tw);
        }
    }

    private int baseColor(float f) {
        if (!colorByHealth.get()) return color.at(f);
        int mid = midColor.at(f);
        return f >= 0.5f ? ColorUtil.lerp(mid, highColor.at(f), (f - 0.5f) * 2) : ColorUtil.lerp(lowColor.at(f), mid, f * 2);
    }

    private void drawOne(WorldRenderAdapter.LineSink sink, Track t, long now, float yawDeg, float pitchDeg, boolean tw) {
        Ally a = t.ally;
        float f = Math.clamp(t.shown, 0f, 1f);
        double critLine = criticalBelow.get() / 100.0;
        boolean crit = critLine > 0 && t.last * 1.0 < critLine && t.present;

        // ---- timing
        int pulseMs = Durations.loop(Durations.AMBIENT_LOOP);
        if (crit && criticalFastPulse.get() && pulseMs > 0) pulseMs = (int) Math.max(350, pulseMs * (0.35 + 0.65 * (t.last / critLine)));
        double pulseV = pulse.get() || crit ? 0.5 + 0.5 * Math.sin(phase(now, pulseMs) * Math.PI * 2) : 0.5;
        double pulseAmp = crit && criticalFastPulse.get() ? 0.10 : 0.04;
        float vis = t.vis;
        double appear = easeOutBack(Math.clamp(vis, 0f, 1f));
        double pop = 0;
        int popMs = Durations.scaled(Durations.COMPLEX);
        if (healPop.get() && popMs > 0 && now - t.healAt < popMs) {
            double p = (now - t.healAt) / (double) popMs;
            pop = 0.28 * Math.sin(p * Math.PI) * (1 - p);
        }
        double scale = (0.55 + 0.45 * appear) * (1 + pulseAmp * (pulseV - 0.5) * 2 + pop);
        double half = size.get() / 2 * scale;

        // ---- colours
        double alpha = opacity.get() / 100.0 * Math.clamp(vis, 0f, 1f);
        int base = baseColor((float) t.last);
        int flashMs = Durations.scaled(Durations.ALERT_FLASH) * 2;
        double flash = damageFlash.get() && flashMs > 0 && now - t.hurtAt < flashMs ? 1 - (now - t.hurtAt) / (double) flashMs : 0;
        if (flash > 0) base = ColorUtil.lerp(base, ColorUtil.withAlpha(flashColor.at(f), ColorUtil.alpha(base)), flash * 0.75);
        int solidFill = ColorUtil.fade(base, alpha * (0.62 + 0.18 * pulseV));
        int emptyFill = ColorUtil.fade(base, alpha * 0.16);
        int ghostFill = ColorUtil.fade(flashColor.at(f), alpha * 0.55);
        int lineCol = ColorUtil.fade(outlineColor.at(f), alpha * (0.75 + 0.25 * pulseV));
        float w = (float) (double) lineWidth.get();

        // ---- frame: centre + two axes (u = symbol right, v = symbol up)
        double cx = a.x(), cz = a.z(), cy;
        double[] u, v;
        boolean floor = placement.get() == Placement.FLOOR;
        double spinA = spin.get() ? phase(now, (int) Math.round(Durations.loop(Durations.TREASURE_SPIN_LOOP) / spinSpeed.get())) * Math.PI * 2 : Double.NaN;
        boolean follow = followCamera.get();
        double yaw = follow ? Math.toRadians(yawDeg) : 0, pitch = follow ? Math.toRadians(pitchDeg) : 0;
        if (floor) {
            cy = a.groundY() + 0.03;
            double ang = Double.isNaN(spinA) ? yaw : spinA;
            u = new double[]{-Math.cos(ang), 0, -Math.sin(ang)};
            v = new double[]{-Math.sin(ang), 0, Math.cos(ang)};
        } else {
            double bob = pulse.get() ? 0.06 * Math.sin(phase(now, pulseMs * 2) * Math.PI * 2) : 0;
            cy = a.y() + a.height() + headOffset.get() + half + bob;
            if (Double.isNaN(spinA)) {
                u = new double[]{-Math.cos(yaw), 0, -Math.sin(yaw)};
                double[] fwd = {-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch)};
                v = cross(u, fwd);
            } else {
                u = new double[]{Math.cos(spinA), 0, Math.sin(spinA)};
                v = new double[]{0, 1, 0};
            }
        }
        Frame fr = new Frame(cx, cy, cz, u, v, half);

        // ---- fill
        Shape shape = shape(symbol.get());
        switch (fill.get()) {
            case SOLID -> fillPolys(sink, fr, shape, -2, 2, solidFill, tw);
            case HEALTH -> {
                double level = -1 + 2 * f, ghostLevel = -1 + 2 * Math.clamp(t.ghost, 0f, 1f);
                fillPolys(sink, fr, shape, -2, level, solidFill, tw);
                if (ghostLevel > level + 0.01) fillPolys(sink, fr, shape, level, ghostLevel, ghostFill, tw);
                fillPolys(sink, fr, shape, Math.max(level, ghostLevel), 2, emptyFill, tw);
            }
            case NONE -> {}
        }
        // ---- outline
        if (outline.get() || fill.get() == Fill.NONE) {
            int oc = outline.get() ? lineCol : ColorUtil.fade(base, alpha);
            for (double[][] loop : shape.loops) {
                for (int i = 0; i < loop.length; i++) {
                    double[] p = fr.at(loop[i]), q = fr.at(loop[(i + 1) % loop.length]);
                    sink.line(p[0], p[1], p[2], q[0], q[1], q[2], oc, w, tw);
                }
            }
        }

        // ---- rings (floor plane for Floor, the symbol's plane for Above Head)
        if (crit && criticalRipple.get() && pulseMs > 0) {
            for (int k = 0; k < 2; k++) {
                double p = (phase(now, pulseMs * 2) + k * 0.5) % 1.0;
                double e = 1 - Math.pow(1 - p, 3);
                int ra = (int) (190 * (1 - p) * alpha);
                if (ra > 4) ring(sink, fr, 1.05 + e * 1.1, ColorUtil.fade(base, ra / 255.0), w, tw);
            }
        }
        if (healPop.get() && popMs > 0 && now - t.healAt < popMs * 2L) {
            double p = (now - t.healAt) / (popMs * 2.0);
            double e = 1 - Math.pow(1 - p, 3);
            int ra = (int) (220 * (1 - p) * alpha);
            if (ra > 4) ring(sink, fr, 0.9 + e * 1.4, ColorUtil.fade(healColor.at(1), ra / 255.0), w, tw);
        }

        // ---- HP text
        HpText mode = hpText.get();
        if (mode != HpText.NONE) {
            String s = mode == HpText.PERCENT ? Math.round(t.last * 100) + "%" : formatHp(a.health()) + "/" + formatHp(a.max());
            double ty = floor ? cy + 0.05 : cy - textSize.get() / 2;
            int tc = ColorUtil.fade(ColorUtil.withAlpha(base, 255), Math.clamp(vis, 0f, 1f));
            frameLabels.add(new WorldLabelAdapter.Label(cx, ty, cz, s, BadgeText.Style.PLAIN, textSize.get(), tc, tw)
                    .aligned(half + 0.12, 0f));
        }
    }

    private static String formatHp(float hp) {
        return hp == Math.rint(hp) ? Integer.toString((int) hp) : String.format(Locale.ROOT, "%.1f", hp);
    }

    // ------------------------------------------------------------------------------------------------ geometry

    /** Maps symbol coordinates (-1..1 on both axes) into the world. */
    private record Frame(double cx, double cy, double cz, double[] u, double[] v, double half) {
        double[] at(double[] p) {
            return at(p[0], p[1]);
        }

        double[] at(double pu, double pv) {
            return new double[]{cx + (u[0] * pu + v[0] * pv) * half, cy + (u[1] * pu + v[1] * pv) * half,
                    cz + (u[2] * pu + v[2] * pv) * half};
        }
    }

    /** Convex fill pieces (no overlaps) and outline loops, in -1..1 symbol space. */
    private record Shape(List<double[][]> polys, List<double[][]> loops) {}

    private static final Map<Symbol, Shape> SHAPES = new java.util.EnumMap<>(Symbol.class);

    private static Shape shape(Symbol s) {
        return SHAPES.computeIfAbsent(s, HealIndicatorModule::buildShape);
    }

    private static Shape buildShape(Symbol s) {
        return switch (s) {
            case CROSS -> crossShape(0.34);
            case PLUS -> crossShape(0.15);
            case DIAMOND -> {
                double[][] d = {{0, 1}, {0.78, 0}, {0, -1}, {-0.78, 0}};
                yield new Shape(List.<double[][]>of(d), List.<double[][]>of(d));
            }
            case HEART -> {
                int n = 48;
                double[][] pts = new double[n][];
                for (int i = 0; i < n; i++) {
                    double tt = i * Math.PI * 2 / n;
                    double x = 16 * Math.pow(Math.sin(tt), 3);
                    double y = 13 * Math.cos(tt) - 5 * Math.cos(2 * tt) - 2 * Math.cos(3 * tt) - Math.cos(4 * tt);
                    pts[i] = new double[]{x / 16.5, (y + 2.5) / 15.0};
                }
                yield new Shape(fan(pts, new double[]{0, 0}), List.<double[][]>of(pts));
            }
            case CIRCLE -> {
                double[][] pts = circle(1, 40);
                yield new Shape(fan(pts, new double[]{0, 0}), List.<double[][]>of(pts));
            }
            case RING -> {
                int n = 40;
                double[][] out = circle(1, n), in = circle(0.62, n);
                List<double[][]> polys = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    int j = (i + 1) % n;
                    polys.add(new double[][]{out[i], out[j], in[j], in[i]});
                }
                yield new Shape(polys, List.of(out, in));
            }
        };
    }

    private static Shape crossShape(double a) {
        List<double[][]> polys = List.of(
                rect(-a, -1, a, 1),
                rect(-1, -a, -a, a),
                rect(a, -a, 1, a));
        double[][] loop = {{-a, 1}, {a, 1}, {a, a}, {1, a}, {1, -a}, {a, -a}, {a, -1}, {-a, -1}, {-a, -a}, {-1, -a},
                {-1, a}, {-a, a}};
        return new Shape(polys, List.<double[][]>of(loop));
    }

    private static double[][] rect(double u0, double v0, double u1, double v1) {
        return new double[][]{{u0, v0}, {u1, v0}, {u1, v1}, {u0, v1}};
    }

    private static double[][] circle(double r, int n) {
        double[][] pts = new double[n][];
        for (int i = 0; i < n; i++) {
            double t = i * Math.PI * 2 / n;
            pts[i] = new double[]{Math.cos(t) * r, Math.sin(t) * r};
        }
        return pts;
    }

    private static List<double[][]> fan(double[][] loop, double[] c) {
        List<double[][]> out = new ArrayList<>(loop.length);
        for (int i = 0; i < loop.length; i++) out.add(new double[][]{c, loop[i], loop[(i + 1) % loop.length]});
        return out;
    }

    /** Fills the parts of the shape whose symbol-space v lies in [v0, v1]. */
    private static void fillPolys(WorldRenderAdapter.LineSink sink, Frame fr, Shape shape, double v0, double v1,
                                  int color, boolean tw) {
        if (v1 <= v0 || ColorUtil.alpha(color) < 3) return;
        for (double[][] poly : shape.polys) {
            List<double[]> clipped = clip(clip(java.util.Arrays.asList(poly), v0, true), v1, false);
            if (clipped.size() < 3) continue;
            double[] p0 = fr.at(clipped.get(0));
            for (int i = 1; i + 1 < clipped.size(); i++) {
                double[] p1 = fr.at(clipped.get(i)), p2 = fr.at(clipped.get(i + 1));
                sink.quad(p0[0], p0[1], p0[2], p1[0], p1[1], p1[2], p2[0], p2[1], p2[2], p2[0], p2[1], p2[2], color, tw);
            }
        }
    }

    /** Sutherland-Hodgman against v >= limit ({@code keepAbove}) or v <= limit. */
    private static List<double[]> clip(List<double[]> poly, double limit, boolean keepAbove) {
        List<double[]> out = new ArrayList<>(poly.size() + 2);
        int n = poly.size();
        for (int i = 0; i < n; i++) {
            double[] a = poly.get(i), b = poly.get((i + 1) % n);
            boolean ia = keepAbove ? a[1] >= limit : a[1] <= limit;
            boolean ib = keepAbove ? b[1] >= limit : b[1] <= limit;
            if (ia) out.add(a);
            if (ia != ib) {
                double t = (limit - a[1]) / (b[1] - a[1]);
                out.add(new double[]{a[0] + (b[0] - a[0]) * t, limit});
            }
        }
        return out;
    }

    private static void ring(WorldRenderAdapter.LineSink sink, Frame fr, double r, int color, float w, boolean tw) {
        int n = 40;
        double[] prev = fr.at(r, 0);
        for (int i = 1; i <= n; i++) {
            double t = i * Math.PI * 2 / n;
            double[] p = fr.at(Math.cos(t) * r, Math.sin(t) * r);
            sink.line(prev[0], prev[1], prev[2], p[0], p[1], p[2], color, w, tw);
            prev = p;
        }
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    /** 0..1 position in a loop of {@code periodMs}; 0 when the loop is off. */
    private static double phase(long now, int periodMs) {
        return periodMs <= 0 ? 0 : (now % periodMs) / (double) periodMs;
    }

    private static double easeOutBack(double x) {
        double c1 = 1.70158, c3 = c1 + 1;
        return 1 + c3 * Math.pow(x - 1, 3) + c1 * Math.pow(x - 1, 2);
    }
}
