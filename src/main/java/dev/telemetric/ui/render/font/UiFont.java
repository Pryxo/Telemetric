package dev.telemetric.ui.render.font;

import dev.telemetric.Telemetric;
import dev.telemetric.ui.render.Render2D;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix3x2fStack;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * The mod's own UI fonts ({@link FontChoice}: Inter, Console Sans, …). {@link Render2D} decides per text which one
 * to use (Misc → Interface → Font for menus, Misc → HUD → Font / each element's Text Style → Font for HUD elements)
 * and routes plain text and default-font server runs through here.
 * <p>
 * How it stays sharp: glyphs are rasterized at the exact on-screen pixel size (pose scale × GUI scale) and drawn 1:1
 * on whole screen pixels, with sub-pixel positions for small text, so text is crisp at any UI Scale. Layout is size
 * independent: {@link #width} is in GUI units from em metrics.
 * <p>
 * Characters the font doesn't have (symbols like ✦ ❤, private-use icons) are drawn with vanilla's font in place, inside
 * the same string: one string never switches font as a whole just because it contains a symbol.
 * <p>
 * Compatibility: no mixins and no vanilla font resources: own textures ({@code telemetric:uifont/*}), drawn as plain
 * {@code GUI_TEXTURED} quads, so font / text-rendering mods are not touched. A string is one GUI element
 * ({@link GlyphBatch}), drawn in submission order with fills (vanilla text is always drawn after the fills of its stratum).
 * <p>
 * MC adapter (with {@link GlyphAtlas}). Render thread only, except {@link #preload}.
 */
public final class UiFont {

    /** Em size in GUI units (vanilla's line height is 9; Inter's x-height then matches vanilla's lowercase). */
    public static final float EM = 9f;
    /** Baseline below the text's top y, in GUI units (vanilla's glyphs sit on y + 7 too). */
    public static final float BASELINE = 7f;
    /** Horizontal sub-pixel positions per pixel (small text only, see {@link #phases}). */
    static final int SUBPIXEL = 3;
    /** Raster sizes (px per em) outside this range are clamped and the result scaled. */
    private static final float MIN_PX = 4f, MAX_PX = 160f;
    private static final float TEXEL = 1f / GlyphAtlas.PAGE;

    /** Same bits as {@link Render2D#textStyleBits()}. */
    public static final int BOLD = 1, ITALIC = 2, UNDERLINE = 4, STRIKE = 8;

    /** What to draw under the text. */
    public enum Effect { NONE, SHADOW, OUTLINE }

    /** A loaded font: its Regular and Bold faces (Bold = Regular if the bold file is missing). */
    private record Family(FontFace regular, FontFace bold) {}

    private static final FontChoice[] CHOICES = FontChoice.values();
    /** Loaded families by {@link FontChoice#ordinal()} (null until loaded, or if loading failed). */
    private static final AtomicReferenceArray<Family> FAMILIES = new AtomicReferenceArray<>(CHOICES.length);
    private static CompletableFuture<Void> loading;
    private static final GlyphAtlas ATLAS = new GlyphAtlas();
    /** Width caches by ordinal × 2 + bold. */
    @SuppressWarnings("unchecked")
    private static final Map<String, Float>[] WIDTHS = new Map[CHOICES.length * 2];

    static {
        for (int i = 0; i < WIDTHS.length; i++) WIDTHS[i] = new HashMap<>();
    }

    private UiFont() {}

    /** Sub-pixel positions used at {@code sizeQ} quarter-pixels per em: above 24 px whole pixels are even enough. */
    static int phases(int sizeQ) {
        return sizeQ >= 96 ? 1 : SUBPIXEL;
    }

    /** Loads every font's faces off-thread (client init), so the first GUI frame doesn't wait for Java2D. */
    public static synchronized void preload() {
        if (loading != null) return;
        loading = CompletableFuture.runAsync(() -> {
            for (FontChoice c : CHOICES) {
                if (c.vanilla()) continue;
                try {
                    FontFace r = FontFace.load(c.displayName(), "/assets/telemetric/uifont/" + c.regularFile);
                    FontFace b;
                    try {
                        b = FontFace.load(c.displayName() + " Bold", "/assets/telemetric/uifont/" + c.boldFile);
                    } catch (Exception e) {
                        b = r;
                    }
                    // warm up Java2D's rasterizer and the common metrics while nothing waits on them
                    for (int cp = 0x20; cp < 0x7F; cp++) {
                        r.canDisplay(cp);
                        b.canDisplay(cp);
                        r.advance(cp);
                        b.advance(cp);
                    }
                    // a cold rasterizer takes ~60 ms for the first alphabet, which was a hitch when the first GUI opened
                    for (float px = 12; px <= 30; px += 6)
                        for (int cp = 0x21; cp < 0x7F; cp++) {
                            r.rasterize(cp, px, 0, false);
                            b.rasterize(cp, px, 0, false);
                        }
                    r.clearSized();
                    b.clearSized();
                    FAMILIES.set(c.ordinal(), new Family(r, b));
                } catch (Throwable t) {
                    Telemetric.LOGGER.warn("UI font {} unavailable, using Minecraft's font", c.displayName(), t);
                }
            }
        });
    }

    private static Family family(FontChoice font) {
        return font == null || font.vanilla() ? null : FAMILIES.get(font.ordinal());
    }

    /** True once {@code font} is loaded (until then, for Minecraft and if loading failed, callers use vanilla's font). */
    public static boolean ready(FontChoice font) {
        return family(font) != null;
    }

    /** True if {@code s} can go through {@code font}: it's loaded and {@code s} has no legacy § formatting codes. */
    public static boolean canDraw(FontChoice font, String s) {
        return family(font) != null && s != null && s.indexOf('§') < 0;
    }

    private static FontFace face(FontChoice font, int style) {
        Family fam = family(font);
        return fam == null ? null : (style & BOLD) != 0 ? fam.bold() : fam.regular();
    }

    private static Font vanilla() {
        return Minecraft.getInstance().font;
    }

    /** Advance of {@code cp} in em: the font's, or vanilla's width for a character the font doesn't have. */
    private static float advanceEm(FontFace f, int cp) {
        return f.canDisplay(cp) ? f.advance(cp) : vanilla().width(Character.toString(cp)) / EM;
    }

    /** Kerning in em, only between two glyphs of the font. */
    private static float kernEm(FontFace f, int prev, int cp) {
        return prev >= 0 && f.canDisplay(prev) && f.canDisplay(cp) ? f.kern(prev, cp) : 0f;
    }

    /** Width of {@code s} in GUI units (cached per string). */
    public static float width(FontChoice font, String s, int style) {
        if (s == null || s.isEmpty()) return 0f;
        FontFace f = face(font, style);
        if (f == null) return vanilla().width(s);
        Map<String, Float> cache = WIDTHS[font.ordinal() * 2 + ((style & BOLD) != 0 ? 1 : 0)];
        Float w = cache.get(s);
        if (w != null) return w;
        float em = 0;
        int prev = -1;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            em += kernEm(f, prev, cp) + advanceEm(f, cp);
            prev = cp;
        }
        w = em * EM;
        if (cache.size() > 4096) cache.clear();
        cache.put(s, w);
        return w;
    }

    /**
     * X of each code point of {@code s} in GUI units (kerning included), plus the total width as the last entry
     * (length = code points + 1). For drawing glyph by glyph, e.g. gradients.
     */
    public static float[] offsets(FontChoice font, String s, int style) {
        FontFace f = face(font, style);
        float[] out = new float[s.codePointCount(0, s.length()) + 1];
        float em = 0;
        int prev = -1, n = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            em += kernEm(f, prev, cp);
            out[n++] = em * EM;
            em += advanceEm(f, cp);
            prev = cp;
        }
        out[n] = em * EM;
        return out;
    }

    /**
     * Draws {@code s} with its top-left at (x, y) in GUI units of the current transform (translate / scale only).
     * {@code effect} draws a drop shadow or a 1-pixel outline in {@code effectColor} first; a main colour with alpha 0
     * draws only the effect.
     */
    public static void draw(GuiGraphicsExtractor g, FontChoice font, String s, float x, float y, int argb, int style,
                            Effect effect, int effectColor) {
        draw(g, font, s, x, y, argb, null, style, effect, effectColor);
    }

    /** {@code s} with every glyph coloured by {@code color} at its x (same units as {@code x}), smooth through the letters. */
    public static void drawGradient(GuiGraphicsExtractor g, FontChoice font, String s, float x, float y,
                                    GlyphBatch.XColor color, int style) {
        draw(g, font, s, x, y, 0xFFFFFFFF, color, style, Effect.NONE, 0);
    }

    private static void draw(GuiGraphicsExtractor g, FontChoice font, String s, float x, float y, int argb,
                             GlyphBatch.XColor ramp, int style, Effect effect, int effectColor) {
        if (s == null || s.isEmpty()) return;
        FontFace f = face(font, style);
        if (f == null) return;
        Matrix3x2fStack pose = g.pose();
        int gs = Render2D.guiScale();
        float unitPx = (float) Math.hypot(pose.m00(), pose.m01()) * gs; // screen pixels per GUI unit
        if (unitPx <= 1e-3f) return;
        float sizePx = EM * unitPx;
        float raster = Math.clamp(sizePx, MIN_PX, MAX_PX);
        int sizeQ = Math.round(raster * 4);
        float k = raster == sizePx ? 1f : sizePx / raster; // only when clamped: the raster is scaled

        pose.pushMatrix();
        pose.translate(x, y + BASELINE);
        // put the baseline origin on a whole screen pixel, then work in screen pixels
        float devX = pose.m20() * gs, devY = pose.m21() * gs;
        float snapX = (Math.round(devX) - devX) / unitPx;
        pose.translate(snapX, (Math.round(devY) - devY) / unitPx);
        pose.scale(k / unitPx);
        float pxPerEm = sizePx / k;
        if (effect == Effect.SHADOW) {
            int o = Math.max(1, Math.round(0.6f * unitPx / k));
            pass(g, f, s, o, o, pxPerEm, sizeQ, effectColor, style);
        } else if (effect == Effect.OUTLINE) {
            int o = Math.max(1, Math.round(0.5f * unitPx / k));
            for (int dx = -1; dx <= 1; dx++)
                for (int dy = -1; dy <= 1; dy++)
                    if (dx != 0 || dy != 0) pass(g, f, s, dx * o, dy * o, pxPerEm, sizeQ, effectColor, style);
        }
        if (ramp != null) {
            float x0 = x + snapX, unit = k / unitPx;
            pass(g, f, s, 0, 0, pxPerEm, sizeQ, argb, px -> ramp.at(x0 + px * unit), Math.max(1, Math.round(gs / k)), style);
        } else if ((argb >>> 24) != 0) pass(g, f, s, 0, 0, pxPerEm, sizeQ, argb, style);
        flush(g);
        pose.popMatrix();
    }

    /** Glyphs of the string being drawn, all on atlas page {@link #batchPage}. */
    private static final GlyphBatch BATCH = new GlyphBatch();
    private static int batchPage;

    /** Adds the collected glyphs to the GUI as one element. Call before anything that has to be drawn on top of them. */
    private static void flush(GuiGraphicsExtractor g) {
        if (BATCH.isEmpty()) return;
        DynamicTexture page = ATLAS.texture(batchPage);
        BATCH.flush(g, RenderPipelines.GUI_TEXTURED,
                TextureSetup.singleTexture(page.getTextureView(), page.getSampler()), false);
    }

    private static void pass(GuiGraphicsExtractor g, FontFace f, String s, int ox, int oy, float pxPerEm, int sizeQ,
                             int color, int style) {
        pass(g, f, s, ox, oy, pxPerEm, sizeQ, color, null, 0, style);
    }

    /**
     * One copy of the string, offset by (ox, oy) screen pixels, in a pose of screen pixels with the baseline at 0.
     * With {@code ramp} (colour by x in screen pixels) each glyph is cut into strips of {@code strip} pixels whose
     * colours blend into each other.
     */
    private static void pass(GuiGraphicsExtractor g, FontFace f, String s, int ox, int oy, float pxPerEm, int sizeQ,
                             int color, GlyphBatch.XColor ramp, int strip, int style) {
        boolean italic = (style & ITALIC) != 0;
        float pxPerUnit = pxPerEm / EM;
        float pen = 0;
        int prev = -1;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            pen += kernEm(f, prev, cp) * pxPerEm;
            prev = cp;
            if (cp == ' ') {
                pen += f.advance(cp) * pxPerEm;
                continue;
            }
            if (!f.canDisplay(cp)) {
                pen += fallback(g, cp, ox + pen, oy, pxPerUnit, color, ramp);
                continue;
            }
            int ix = (int) Math.floor(pen);
            int phases = phases(sizeQ);
            int phase = Math.round((pen - ix) * phases);
            if (phase == phases) {
                ix++;
                phase = 0;
            }
            GlyphAtlas.Glyph gl = ATLAS.get(f, cp, sizeQ, phase, italic);
            if (gl.page() >= 0) {
                if (gl.page() != batchPage) {
                    flush(g);
                    batchPage = gl.page();
                }
                int gx = ox + ix + gl.offX(), gy = oy + gl.offY(), step = ramp == null ? gl.width() : strip;
                for (int from = 0; from < gl.width(); from += step) {
                    int to = Math.min(gl.width(), from + step);
                    BATCH.quad(gx + from, gy, gx + to, gy + gl.height(), (gl.u() + from) * TEXEL, gl.v() * TEXEL,
                            (gl.u() + to) * TEXEL, (gl.v() + gl.height()) * TEXEL,
                            ramp == null ? color : ramp.at(gx + from), ramp == null ? color : ramp.at(gx + to));
                }
            }
            pen += f.advance(cp) * pxPerEm;
        }
        if ((style & (UNDERLINE | STRIKE)) != 0) {
            flush(g);
            int end = ox + Math.round(pen);
            int t = Math.max(1, Math.round(pxPerEm * 0.07f));
            if ((style & UNDERLINE) != 0) {
                int uy = oy + Math.round(pxPerEm * 0.12f);
                line(g, ox, uy, end, uy + t, color, ramp, strip);
            }
            if ((style & STRIKE) != 0) {
                int sy = oy - Math.round(pxPerEm * 0.3f);
                line(g, ox, sy, end, sy + t, color, ramp, strip);
            }
        }
    }

    /** An underline / strikethrough bar. */
    private static void line(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int color, GlyphBatch.XColor ramp, int strip) {
        if (ramp == null) {
            g.fill(x0, y0, x1, y1, color);
            return;
        }
        for (int x = x0; x < x1; x += strip) g.fill(x, y0, Math.min(x1, x + strip), y1, ramp.at(x + strip / 2f));
    }

    /** A character the font lacks, drawn with vanilla's font at pen x (screen px). Returns its advance in screen px. */
    private static float fallback(GuiGraphicsExtractor g, int cp, float penPx, int oy, float pxPerUnit, int color,
                                  GlyphBatch.XColor ramp) {
        flush(g); // vanilla text is its own element: keep the drawing order
        String str = Character.toString(cp);
        Font font = vanilla();
        Matrix3x2fStack pose = g.pose();
        pose.pushMatrix();
        pose.translate(penPx, oy);
        pose.scale(pxPerUnit); // back to GUI units for vanilla's text
        if (ramp == null) g.text(font, str, 0, -Math.round(BASELINE), color, false);
        else GlyphBatch.vanillaGradient(g, font, FormattedCharSequence.forward(str, Style.EMPTY), 0, -Math.round(BASELINE),
                lx -> ramp.at(penPx + lx * pxPerUnit));
        pose.popMatrix();
        return font.width(str) * pxPerUnit;
    }
}
