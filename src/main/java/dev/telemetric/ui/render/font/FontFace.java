package dev.telemetric.ui.render.font;

import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.font.TextAttribute;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.InputStream;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

/**
 * One TrueType face (e.g. Inter Regular), loaded from the mod jar through Java2D. Pure Java, no Minecraft: it answers
 * metrics in em units (size independent, so layout never depends on the current scale) and rasterizes single glyphs
 * to anti-aliased alpha bitmaps at an exact pixel size and sub-pixel phase. {@link GlyphAtlas} uploads those.
 * <p>
 * Works with {@code java.awt.headless=true} (Minecraft's default): only fonts and off-screen images are used, never
 * the AWT toolkit. Not thread-safe: use from the render thread (loading may happen on another thread first).
 */
public final class FontFace {

    /** Size the metrics are measured at; everything is stored divided by it (em units). */
    private static final float REF = 256f;
    /** Shear of the synthetic italic (top leans right). */
    private static final double ITALIC_SHEAR = -0.2;
    /** Coverage → alpha curve (&lt; 1 thickens thin AA edges a little, so small light-on-dark text stays solid). */
    private static final byte[] GAMMA = new byte[256];

    static {
        for (int i = 0; i < 256; i++) GAMMA[i] = (byte) Math.round(255 * Math.pow(i / 255.0, 0.8));
    }

    /** An anti-aliased glyph: {@code alpha} is {@code width × height}, placed at (offX, offY) from the pen on the baseline. */
    public record Bitmap(int width, int height, int offX, int offY, byte[] alpha) {
        static final Bitmap EMPTY = new Bitmap(0, 0, 0, 0, new byte[0]);
    }

    private final String name;
    private final Font base;
    private final Font kerned;
    private final FontRenderContext frc = new FontRenderContext(null, true, true);
    private final Map<Integer, Float> advances = new HashMap<>();
    private final Map<Long, Float> kerning = new HashMap<>();
    /** Unboxed fast paths for ASCII (NaN = not measured yet). */
    private final float[] asciiAdvance = new float[128], asciiKern = new float[128 * 128];

    {
        java.util.Arrays.fill(asciiAdvance, Float.NaN);
        java.util.Arrays.fill(asciiKern, Float.NaN);
    }
    private final BitSet known = new BitSet(), displayable = new BitSet();
    private final float ascent, descent;

    /** Derived fonts per (pixel size, italic), reused for every glyph of that size. */
    private final Map<Integer, Font> sized = new HashMap<>();

    private FontFace(String name, Font font) {
        this.name = name;
        this.base = font.deriveFont(REF);
        this.kerned = base.deriveFont(Map.of(TextAttribute.KERNING, TextAttribute.KERNING_ON));
        var lm = base.getLineMetrics("Hg", frc);
        this.ascent = lm.getAscent() / REF;
        this.descent = lm.getDescent() / REF;
    }

    /** Loads a TTF/OTF from the classpath (e.g. {@code /assets/telemetric/uifont/inter-regular.ttf}). */
    public static FontFace load(String name, String classpathResource) throws Exception {
        try (InputStream in = FontFace.class.getResourceAsStream(classpathResource)) {
            if (in == null) throw new IllegalStateException("missing font " + classpathResource);
            return new FontFace(name, Font.createFont(Font.TRUETYPE_FONT, in));
        }
    }

    public String name() {
        return name;
    }

    /** Ascent / descent in em. */
    public float ascent() {
        return ascent;
    }

    public float descent() {
        return descent;
    }

    /** True if this face has a real glyph for {@code cp} (cached; control characters count as false). */
    public boolean canDisplay(int cp) {
        if (cp < 0x20 || cp == 0x7F) return false;
        if (cp > 0xFFFF) return base.canDisplay(cp);
        if (!known.get(cp)) {
            known.set(cp);
            if (base.canDisplay(cp)) displayable.set(cp);
        }
        return displayable.get(cp);
    }

    /** Horizontal advance of {@code cp} in em. */
    public float advance(int cp) {
        if (cp < 128) {
            float fa = asciiAdvance[cp];
            if (!Float.isNaN(fa)) return fa;
        }
        Float a = advances.get(cp);
        if (a == null) {
            GlyphVector gv = base.createGlyphVector(frc, Character.toString(cp));
            a = (float) gv.getGlyphMetrics(0).getAdvanceX() / REF;
            advances.put(cp, a);
            if (cp < 128) asciiAdvance[cp] = a;
        }
        return a;
    }

    /** Kerning between {@code left} and {@code right} in em (usually ≤ 0; 0 when the font has none for the pair). */
    public float kern(int left, int right) {
        if (left < 0 || left == ' ' || right == ' ') return 0f;
        boolean ascii = left < 128 && right < 128;
        if (ascii) {
            float fk = asciiKern[left << 7 | right];
            if (!Float.isNaN(fk)) return fk;
        }
        long key = ((long) left << 32) | (right & 0xFFFFFFFFL);
        Float k = kerning.get(key);
        if (k == null) {
            char[] pair = (Character.toString(left) + Character.toString(right)).toCharArray();
            GlyphVector gv = kerned.layoutGlyphVector(frc, pair, 0, pair.length, Font.LAYOUT_LEFT_TO_RIGHT);
            int second = gv.getNumGlyphs() - 1;
            k = second < 1 ? 0f : (float) (gv.getGlyphPosition(second).getX() / REF - advance(left));
            if (Math.abs(k) < 1e-4f) k = 0f;
            if (ascii) asciiKern[left << 7 | right] = k;
            else kerning.put(key, k);
        }
        return k;
    }

    /**
     * Rasterizes {@code cp} at {@code sizePx} pixels per em with the pen {@code phase} (0..1) pixels right of a whole
     * pixel, optionally as synthetic italic. One empty pixel of padding on each side.
     */
    public Bitmap rasterize(int cp, float sizePx, float phase, boolean italic) {
        Font f = sized(sizePx, italic);
        GlyphVector gv = f.createGlyphVector(frc, Character.toString(cp));
        Rectangle pb = gv.getGlyphPixelBounds(0, frc, phase, 0);
        if (pb.width <= 0 || pb.height <= 0) return Bitmap.EMPTY;
        int w = pb.width + 2, h = pb.height + 2;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setColor(java.awt.Color.WHITE);
            g.drawGlyphVector(gv, phase - pb.x + 1, -pb.y + 1);
        } finally {
            g.dispose();
        }
        byte[] raw = ((DataBufferByte) img.getRaster().getDataBuffer()).getData();
        byte[] alpha = new byte[w * h];
        for (int i = 0; i < alpha.length; i++) alpha[i] = GAMMA[raw[i] & 0xFF];
        return new Bitmap(w, h, pb.x - 1, pb.y - 1, alpha);
    }

    private Font sized(float sizePx, boolean italic) {
        int key = Float.floatToIntBits(sizePx) ^ (italic ? 0x80000000 : 0);
        return sized.computeIfAbsent(key, k -> {
            Font f = base.deriveFont(sizePx);
            return italic ? f.deriveFont(AffineTransform.getShearInstance(ITALIC_SHEAR, 0)) : f;
        });
    }

    /** Forgets the per-size fonts (they're cheap to derive again). */
    void clearSized() {
        sized.clear();
    }
}
