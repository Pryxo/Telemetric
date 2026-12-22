package dev.telemetric.ui.render.font;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix3x2f;
import org.joml.Matrix4f;

import java.util.Arrays;

/**
 * Collects textured glyph quads and adds them to the GUI as ONE element. Vanilla searches the elements already on
 * screen for every element it gets (GuiRenderState.hasIntersection), so one element per letter gets slow fast, and
 * every separate clip box is its own draw call.
 * <p>
 * MC adapter (with {@link UiFont}). Render thread only.
 */
public final class GlyphBatch {

    /** The colour at a local x (GUI units of the caller's transform), already faded. */
    @FunctionalInterface
    public interface XColor {
        int at(float x);
    }

    private static final int FULL_BRIGHT = 0xF000F0;
    private static final Matrix4f IDENTITY = new Matrix4f();

    /** x, y, u, v per vertex; four vertices per quad (top-left, bottom-left, bottom-right, top-right). */
    private float[] xyuv = new float[64 * 16];
    private int[] colors = new int[64 * 4];
    private int vertices;

    boolean isEmpty() {
        return vertices == 0;
    }

    void vertex(float x, float y, float u, float v, int color) {
        if (vertices == colors.length) {
            colors = Arrays.copyOf(colors, colors.length * 2);
            xyuv = Arrays.copyOf(xyuv, xyuv.length * 2);
        }
        int i = vertices * 4;
        xyuv[i] = x;
        xyuv[i + 1] = y;
        xyuv[i + 2] = u;
        xyuv[i + 3] = v;
        colors[vertices++] = color;
    }

    /** An upright quad, coloured from {@code left} to {@code right}. */
    void quad(float x0, float y0, float x1, float y1, float u0, float v0, float u1, float v1, int left, int right) {
        vertex(x0, y0, u0, v0, left);
        vertex(x0, y1, u0, v1, left);
        vertex(x1, y1, u1, v1, right);
        vertex(x1, y0, u1, v0, right);
    }

    /** Adds the collected quads as one element in the current transform and clip, and empties the batch. */
    void flush(GuiGraphicsExtractor g, RenderPipeline pipeline, TextureSetup texture, boolean light) {
        int n = vertices;
        vertices = 0;
        if (n == 0) return;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int i = 0; i < n * 4; i += 4) {
            minX = Math.min(minX, xyuv[i]);
            maxX = Math.max(maxX, xyuv[i]);
            minY = Math.min(minY, xyuv[i + 1]);
            maxY = Math.max(maxY, xyuv[i + 1]);
        }
        int x = (int) Math.floor(minX), y = (int) Math.floor(minY);
        Matrix3x2f pose = new Matrix3x2f(g.pose());
        ScreenRectangle bounds = new ScreenRectangle(x, y, (int) Math.ceil(maxX) - x, (int) Math.ceil(maxY) - y)
                .transformMaxBounds(pose);
        ScreenRectangle scissor = g.scissorStack.peek();
        if (scissor != null) {
            bounds = scissor.intersection(bounds);
            if (bounds == null) return; // fully clipped
        }
        g.guiRenderState.addGuiElement(new Quads(pipeline, texture, pose, Arrays.copyOf(xyuv, n * 4),
                Arrays.copyOf(colors, n), light, scissor, bounds));
    }

    private record Quads(RenderPipeline pipeline, TextureSetup textureSetup, Matrix3x2f pose, float[] xyuv, int[] colors,
                         boolean light, ScreenRectangle scissorArea, ScreenRectangle bounds) implements GuiElementRenderState {
        @Override
        public void buildVertices(VertexConsumer vc) {
            for (int v = 0, i = 0; v < colors.length; v++, i += 4) {
                VertexConsumer c = vc.addVertexWith2DPose(pose, xyuv[i], xyuv[i + 1]).setUv(xyuv[i + 2], xyuv[i + 3]).setColor(colors[v]);
                if (light) c.setLight(FULL_BRIGHT);
            }
        }
    }

    // ---- vanilla font glyphs in a gradient --------------------------------------------------------------------------

    private static final GlyphBatch VANILLA = new GlyphBatch();
    private static final Slicer SLICER = new Slicer();

    /**
     * {@code text} in vanilla's font (no shadow) with its top-left at (x, y), coloured by {@code color} at each x. The
     * glyph quads are cut into strips at most one GUI pixel wide whose colours blend into each other, so the gradient
     * runs smoothly through the letters.
     */
    public static void vanillaGradient(GuiGraphicsExtractor g, Font font, FormattedCharSequence text, float x, float y, XColor color) {
        float unit = (float) Math.hypot(g.pose().m00(), g.pose().m01()); // GUI pixels on screen per local unit
        font.prepareText(text, x, y, 0xFFFFFFFF, false, false, 0).visit(new Font.GlyphVisitor() {
            @Override
            public void acceptGlyph(TextRenderable.Styled glyph) {
                add(glyph);
            }

            @Override
            public void acceptEffect(TextRenderable effect) {
                add(effect);
            }

            private void add(TextRenderable r) {
                SLICER.start(color, unit);
                r.render(IDENTITY, SLICER, FULL_BRIGHT, true);
                SLICER.finish();
                VANILLA.flush(g, r.guiPipeline(), TextureSetup.singleTextureWithLightmap(r.textureView(),
                        RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)), true);
            }
        });
    }

    /** Takes a glyph's quads and passes them on as thin strips coloured by x. */
    private static final class Slicer implements VertexConsumer {
        private final float[] quad = new float[16];
        private final int[] tint = new int[4];
        private XColor color;
        private float unit;
        private int n; // vertices started

        void start(XColor color, float unit) {
            this.color = color;
            this.unit = unit;
            n = 0;
        }

        void finish() {
            if (n == 4) emit();
            n = 0;
            color = null;
        }

        private void emit() {
            float w = Math.max(Math.abs(quad[12] - quad[0]), Math.abs(quad[8] - quad[4])) * unit;
            int strips = Math.clamp((int) Math.ceil(w), 1, 128);
            for (int i = 0; i < strips; i++) {
                float a = i / (float) strips, b = (i + 1) / (float) strips;
                corner(0, 3, a); // top-left
                corner(1, 2, a); // bottom-left
                corner(1, 2, b); // bottom-right
                corner(0, 3, b); // top-right
            }
        }

        /** The point {@code t} of the way from the glyph's left vertex {@code l} to its right vertex {@code r}. */
        private void corner(int l, int r, float t) {
            int i = l * 4, j = r * 4;
            float x = lerp(quad[i], quad[j], t);
            VANILLA.vertex(x, lerp(quad[i + 1], quad[j + 1], t), lerp(quad[i + 2], quad[j + 2], t),
                    lerp(quad[i + 3], quad[j + 3], t), multiply(color.at(x), tint[l]));
        }

        private static float lerp(float a, float b, float t) {
            return t <= 0 ? a : t >= 1 ? b : a + (b - a) * t;
        }

        private static int multiply(int a, int b) {
            if (b == 0xFFFFFFFF) return a;
            int out = 0;
            for (int s = 0; s < 32; s += 8) out |= ((a >>> s & 0xFF) * (b >>> s & 0xFF) / 255) << s;
            return out;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            if (n == 4) {
                emit();
                n = 0;
            }
            quad[n * 4] = x;
            quad[n * 4 + 1] = y;
            tint[n] = 0xFFFFFFFF;
            n++;
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            quad[n * 4 - 2] = u;
            quad[n * 4 - 1] = v;
            return this;
        }

        @Override
        public VertexConsumer setColor(int argb) {
            tint[n - 1] = argb;
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            return setColor(a << 24 | r << 16 | g << 8 | b);
        }

        @Override
        public VertexConsumer setUv1(int u, int v) { return this; }

        @Override
        public VertexConsumer setUv2(int u, int v) { return this; }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) { return this; }

        @Override
        public VertexConsumer setLineWidth(float width) { return this; }
    }
}
