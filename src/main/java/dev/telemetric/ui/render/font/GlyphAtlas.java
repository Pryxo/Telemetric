package dev.telemetric.ui.render.font;

import com.mojang.blaze3d.platform.NativeImage;
import dev.telemetric.Telemetric;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * MC adapter: GPU texture pages holding rasterized glyphs ({@link FontFace#rasterize}). Glyphs are added on first use,
 * packed in rows (shelves), and each dirty page is uploaded once before it's drawn. Textures are ours alone
 * ({@code telemetric:uifont/page_N}), so nothing is shared with vanilla's or other mods' font atlases.
 * <p>
 * When {@link #MAX_PAGES} pages are full (many different sizes, e.g. after dragging UI Scale around), everything is
 * dropped and rebuilt from the sizes still in use. Render thread only.
 */
final class GlyphAtlas {

    static final int PAGE = 1024;
    private static final int MAX_PAGES = 4;

    /** A glyph in the atlas. {@code page < 0}: nothing to draw (space / empty). */
    record Glyph(int page, int u, int v, int width, int height, int offX, int offY) {
        static final Glyph EMPTY = new Glyph(-1, 0, 0, 0, 0, 0, 0);
    }

    private static final class Page {
        final Identifier id;
        final DynamicTexture texture;
        int shelfX, shelfY, shelfH;
        boolean dirty;

        Page(int index) {
            id = Identifier.fromNamespaceAndPath(Telemetric.MOD_ID, "uifont/page_" + index);
            texture = new DynamicTexture(id::toString, PAGE, PAGE, true);
            Minecraft.getInstance().getTextureManager().register(id, texture);
        }

        /** Free spot for a w × h box (moves to a new shelf when the row is full), or null. */
        int[] place(int w, int h) {
            if (shelfX + w > PAGE) {
                shelfY += shelfH;
                shelfX = 0;
                shelfH = 0;
            }
            if (shelfY + h > PAGE || w > PAGE) return null;
            int[] at = {shelfX, shelfY};
            shelfX += w;
            shelfH = Math.max(shelfH, h);
            return at;
        }

        void clear() {
            NativeImage px = texture.getPixels();
            if (px != null) px.fillRect(0, 0, PAGE, PAGE, 0);
            shelfX = shelfY = shelfH = 0;
            dirty = true;
        }
    }

    private final List<Page> pages = new ArrayList<>();
    private final Map<Long, Glyph> glyphs = new HashMap<>();
    private final List<FontFace> faces = new ArrayList<>();
    private final java.util.Set<Long> warmed = new java.util.HashSet<>();
    private int current;

    /**
     * The glyph for {@code cp} of {@code face} at {@code sizeQ} quarter-pixels per em, sub-pixel phase
     * {@code phase} (0 .. {@link UiFont#phases}-1) and italic flag; rasterized and packed on first use.
     */
    Glyph get(FontFace face, int cp, int sizeQ, int phase, boolean italic) {
        int faceIdx = faces.indexOf(face);
        if (faceIdx < 0) {
            faces.add(face);
            faceIdx = faces.size() - 1;
        }
        long variant = ((long) sizeQ << 8) | ((long) faceIdx << 1) | (italic ? 1 : 0);
        long key = ((long) cp << 32) | variant | ((long) phase << 4);
        Glyph g = glyphs.get(key);
        if (g != null) return g;
        if (warmed.add(variant)) {
            // first use of this size / face: pack all of printable ASCII at once, so the page is uploaded once
            // instead of once per newly seen letter
            for (int c = 0x21; c < 0x7F; c++)
                for (int ph = 0; ph < UiFont.phases(sizeQ); ph++) {
                    long kk = ((long) c << 32) | variant | ((long) ph << 4);
                    if (!glyphs.containsKey(kk)) glyphs.put(kk, rasterize(face, c, sizeQ, ph, italic));
                }
            g = glyphs.get(key);
            if (g != null) return g;
        }
        g = rasterize(face, cp, sizeQ, phase, italic);
        glyphs.put(key, g);
        return g;
    }

    private Glyph rasterize(FontFace face, int cp, int sizeQ, int phase, boolean italic) {
        return add(face.rasterize(cp, sizeQ / 4f, phase / (float) UiFont.phases(sizeQ), italic));
    }

    private Glyph add(FontFace.Bitmap bmp) {
        if (bmp.width() == 0) return Glyph.EMPTY;
        int[] at = current < pages.size() ? pages.get(current).place(bmp.width(), bmp.height()) : null;
        if (at == null) { // the current page is full (or there is none yet): next cleared page, a new one, or start over
            if (current + 1 < pages.size()) current++;
            else if (pages.size() < MAX_PAGES) {
                if (!pages.isEmpty()) current++;
                pages.add(new Page(pages.size()));
            } else reset();
            at = pages.get(current).place(bmp.width(), bmp.height());
            if (at == null) return Glyph.EMPTY; // larger than a whole page
        }
        int pageIdx = current;
        Page page = pages.get(pageIdx);
        NativeImage px = page.texture.getPixels();
        if (px == null) return Glyph.EMPTY;
        byte[] a = bmp.alpha();
        for (int y = 0; y < bmp.height(); y++) {
            int row = y * bmp.width();
            for (int x = 0; x < bmp.width(); x++) {
                int alpha = a[row + x] & 0xFF;
                if (alpha != 0) px.setPixel(at[0] + x, at[1] + y, alpha << 24 | 0xFFFFFF);
            }
        }
        page.dirty = true;
        return new Glyph(pageIdx, at[0], at[1], bmp.width(), bmp.height(), bmp.offX(), bmp.offY());
    }

    /** Texture of a page, uploaded first if glyphs were added since the last upload. */
    DynamicTexture texture(int page) {
        Page p = pages.get(page);
        if (p.dirty) {
            p.texture.upload();
            p.dirty = false;
        }
        return p.texture;
    }

    /** Drops every glyph (pages are kept and cleared, the first one is reused). */
    void reset() {
        glyphs.clear();
        warmed.clear();
        for (Page p : pages) p.clear();
        current = 0;
        for (FontFace f : faces) f.clearSized();
    }
}
