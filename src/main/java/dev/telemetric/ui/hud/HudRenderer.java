package dev.telemetric.ui.hud;

import dev.telemetric.Telemetric;
import dev.telemetric.hud.HudModule;
import dev.telemetric.module.Module;
import dev.telemetric.ui.render.Render2D;

import java.util.ArrayList;
import java.util.List;

/** Shared placement and drawing of HUD elements (used by the in-game overlay, the editor and the ClickGUI). */
public final class HudRenderer {

    private HudRenderer() {}

    /** The HUD elements being shown, in registration order. */
    public static List<HudModule> activeElements() {
        List<HudModule> list = new ArrayList<>();
        for (Module module : Telemetric.get().modules().getModules()) { // HUD elements can live in any panel
            if (module instanceof HudModule hud && hud.isShown()) list.add(hud);
        }
        return list;
    }

    /** The screen rectangle {x, y, w, h} of an element, in GUI units (docked elements follow their target). */
    public static int[] bounds(Render2D r, HudModule m, int sw, int sh, boolean preview) {
        int[] b = rawBounds(r, m, sw, sh, preview, 0);
        HudModule root = root(m);
        if (root == m && !hasDockedChildren(m)) return b;
        // keep the whole docked group on screen: shift every member by the same amount (a member that shrank/grew
        // would otherwise push its neighbours past the edge)
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        for (HudModule e : activeElements()) {
            if (root(e) != root) continue;
            int[] o = e == m ? b : rawBounds(r, e, sw, sh, preview, 0);
            minX = Math.min(minX, o[0]); minY = Math.min(minY, o[1]);
            maxX = Math.max(maxX, o[0] + o[2]); maxY = Math.max(maxY, o[1] + o[3]);
        }
        int dx = maxX > sw ? sw - maxX : 0, dy = maxY > sh ? sh - maxY : 0;
        if (minX + dx < 0) dx = -minX;
        if (minY + dy < 0) dy = -minY;
        return new int[]{b[0] + dx, b[1] + dy, b[2], b[3]};
    }

    /** The undocked element at the base of {@code m}'s link chain ({@code m} itself when not linked). */
    private static HudModule root(HudModule m) {
        HudModule cur = m;
        for (int i = 0; i < 16; i++) {
            HudModule t = linkTarget(cur);
            if (t == null) return cur;
            cur = t;
        }
        return cur;
    }

    private static boolean hasDockedChildren(HudModule m) {
        for (HudModule e : activeElements()) if (e != m && linkTarget(e) == m) return true;
        return false;
    }

    private static int[] rawBounds(Render2D r, HudModule m, int sw, int sh, boolean preview, int depth) {
        int w = m.scaledWidth(r, preview), h = m.scaledHeight(r, preview);
        HudModule target = depth < 16 ? linkTarget(m) : null;
        if (target != null) {
            int[] t = rawBounds(r, target, sw, sh, preview, depth + 1);
            int off = m.linkOffset();
            int x, y;
            switch (m.linkSide()) {
                case HudModule.LINK_ABOVE -> { x = t[0] + off; y = t[1] - h; }
                case HudModule.LINK_RIGHT -> { x = t[0] + t[2]; y = t[1] + off; }
                case HudModule.LINK_LEFT -> { x = t[0] - w; y = t[1] + off; }
                default -> { x = t[0] + off; y = t[1] + t[3]; }
            }
            return new int[]{x, y, w, h};
        }
        return new int[]{m.left(sw, w), m.top(sh, h), w, h};
    }

    /** The shown element {@code m} is docked to, or null (not linked, target gone/hidden, or a loop). */
    public static HudModule linkTarget(HudModule m) {
        String name = m.linkTarget();
        if (name == null) return null;
        for (HudModule e : activeElements()) {
            if (e != m && e.getName().equals(name)) return isLinkedTo(e, m, 0) ? null : e;
        }
        return null;
    }

    /** True when {@code from} is (transitively) docked to {@code to}. */
    public static boolean isLinkedTo(HudModule from, HudModule to, int depth) {
        if (depth > 16) return true; // treat absurd chains as loops
        String name = from.linkTarget();
        if (name == null) return false;
        if (name.equals(to.getName())) return true;
        for (HudModule e : activeElements()) {
            if (e != from && e.getName().equals(name)) return isLinkedTo(e, to, depth + 1);
        }
        return false;
    }

    /** Draws one element at its stored position and scale. */
    public static void render(Render2D r, HudModule m, int sw, int sh, boolean preview) {
        int[] b = bounds(r, m, sw, sh, preview);
        joinFrame(r, m, b, sw, sh, preview);
        r.pushTransform(b[0], b[1], m.effectiveScale());
        try {
            m.render(r, preview, m.isMirrored());
        } finally {
            r.popTransform();
            m.setFrameJoins(Render2D.CORNERS_ALL, false, false);
        }
    }

    /** Squares the corners where a docked neighbour's background continues this one, so they read as one panel. */
    private static void joinFrame(Render2D r, HudModule m, int[] b, int sw, int sh, boolean preview) {
        int corners = Render2D.CORNERS_ALL;
        boolean top = false, bottom = false;
        for (HudModule o : activeElements()) {
            if (o == m || (!preview && !o.hasData())) continue;
            if (linkTarget(o) != m && linkTarget(m) != o) continue;
            int[] n = bounds(r, o, sw, sh, preview);
            boolean xOverlap = n[0] < b[0] + b[2] && n[0] + n[2] > b[0];
            boolean yOverlap = n[1] < b[1] + b[3] && n[1] + n[3] > b[1];
            if (xOverlap && n[1] == b[1] + b[3]) { // below
                bottom = true;
                if (n[0] <= b[0]) corners &= ~Render2D.CORNER_BL;
                if (n[0] + n[2] >= b[0] + b[2]) corners &= ~Render2D.CORNER_BR;
            } else if (xOverlap && n[1] + n[3] == b[1]) { // above
                top = true;
                if (n[0] <= b[0]) corners &= ~Render2D.CORNER_TL;
                if (n[0] + n[2] >= b[0] + b[2]) corners &= ~Render2D.CORNER_TR;
            } else if (yOverlap && n[0] == b[0] + b[2]) { // right
                if (n[1] <= b[1]) corners &= ~Render2D.CORNER_TR;
                if (n[1] + n[3] >= b[1] + b[3]) corners &= ~Render2D.CORNER_BR;
            } else if (yOverlap && n[0] + n[2] == b[0]) { // left
                if (n[1] <= b[1]) corners &= ~Render2D.CORNER_TL;
                if (n[1] + n[3] >= b[1] + b[3]) corners &= ~Render2D.CORNER_BL;
            }
        }
        m.setFrameJoins(corners, top, bottom);
    }
}
