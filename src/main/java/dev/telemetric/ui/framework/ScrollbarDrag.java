package dev.telemetric.ui.framework;

/**
 * Left-drag support for a vertical scrollbar. The owner calls {@link #layout} every frame with where it drew the
 * track and thumb, then forwards the mouse: {@link #press} on left-click (grabs the thumb, or jumps it under the mouse
 * on a track click), {@link #drag} while the button is held, {@link #release} on left-release. Offsets are in content
 * pixels (or rows), {@code 0..max}.
 */
public final class ScrollbarDrag {

    /** Hit strip width around the (thin) drawn bar, so it's easy to grab. */
    public static final int GRAB_W = 6;

    private int hitX, hitW, trackY, trackH, thumbH;
    private double max;
    private boolean dragging;
    private double grabY, startOffset;

    /**
     * Geometry of this frame. {@code hitX}/{@code hitW} is the grabbable strip, {@code trackY}/{@code trackH} the range
     * the thumb moves in, {@code thumbH} its height and {@code max} the largest offset ({@code <= 0}: nothing to scroll).
     */
    public void layout(int hitX, int hitW, int trackY, int trackH, int thumbH, double max) {
        this.hitX = hitX;
        this.hitW = hitW;
        this.trackY = trackY;
        this.trackH = trackH;
        this.thumbH = thumbH;
        this.max = max;
    }

    /** No scrollbar this frame (content fits). */
    public void hide() {
        max = 0;
    }

    public boolean visible() {
        return max > 0 && trackH > thumbH;
    }

    public boolean over(double mx, double my) {
        return visible() && Hit.inside(mx, my, hitX, trackY, hitW, trackH);
    }

    public boolean dragging() {
        return dragging;
    }

    /** The thumb's top for an offset (same mapping the owner draws with). */
    public int thumbY(double offset) {
        return trackY + (int) Math.round((trackH - thumbH) * (max <= 0 ? 0 : offset / max));
    }

    /**
     * Left-click at {@code (mx, my)} with the current offset. Returns the new offset if the click hit the bar
     * (and starts a drag), else {@code NaN}.
     */
    public double press(double mx, double my, double offset) {
        if (!over(mx, my)) return Double.NaN;
        int ty = thumbY(offset);
        if (my < ty || my >= ty + thumbH) offset = offsetAt(my - thumbH / 2.0); // track click: thumb centers on the mouse
        dragging = true;
        grabY = my;
        startOffset = offset;
        return offset;
    }

    /** The offset for the mouse at {@code my} while dragging ({@code NaN} if not dragging). */
    public double drag(double my) {
        if (!dragging) return Double.NaN;
        int range = trackH - thumbH;
        if (range <= 0 || max <= 0) return 0;
        return Math.clamp(startOffset + (my - grabY) * max / range, 0, max);
    }

    /** Ends a drag; true if one was running. */
    public boolean release() {
        boolean was = dragging;
        dragging = false;
        return was;
    }

    private double offsetAt(double thumbTop) {
        int range = trackH - thumbH;
        if (range <= 0) return 0;
        return Math.clamp((thumbTop - trackY) / range * max, 0, max);
    }
}
