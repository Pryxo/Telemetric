package dev.telemetric.game;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.telemetric.Telemetric;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;

/**
 * The custom bag picture in the totem pop, drawn by us next to the item (which only carries the banner, or nothing):
 * one texture at the picture's own size (no atlas, no mip levels, linear filtering), updated in place per frame, on
 * a slab in the old picture model's place (16×16×2 model units, centred). Opaque pictures get four edge-stretched
 * sides; pictures with see-through parts get a wall per pixel column and row (cut out by alpha), so the picture's
 * own outline is extruded. Render thread only.
 */
final class PopPicture {

    private static final Identifier ID = Identifier.fromNamespaceAndPath(Telemetric.MOD_ID, "bags/picture");
    /** Half the picture's depth in item space (model z 7..9 of 16). */
    private static final float HALF_DEPTH = 1f / 16f;
    /** Most walls per direction for see-through pictures. */
    private static final int MAX_WALLS = 256;
    private static final int LIGHT = 0xF000F0;

    private static final class Texture extends DynamicTexture {
        Texture(int w, int h) {
            super(() -> "Telemetric bag picture", w, h, false);
            sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        }
    }

    private static Texture texture;
    private static boolean active, extruded;

    private PopPicture() {}

    /** The next pop shows the picture ({@code extruded}: it has see-through parts). Then {@link #show} its frames. */
    static void begin(boolean extrude) {
        active = true;
        extruded = extrude;
    }

    /** The next pop is an ordinary one. */
    static void end() {
        active = false;
    }

    /** Puts {@code image} on the texture (copied, so the caller keeps it). */
    static void show(NativeImage image) {
        int w = image.getWidth(), h = image.getHeight();
        if (texture == null || texture.getPixels() == null || texture.getPixels().getWidth() != w
                || texture.getPixels().getHeight() != h) {
            texture = new Texture(w, h);
            Minecraft.getInstance().getTextureManager().register(ID, texture); // closes the old one
        }
        texture.getPixels().copyFrom(image);
        texture.upload();
    }

    /** {@code ScreenEffectRendererMixin}, right before the pop's item is submitted with this pose. */
    static void submit(PoseStack pose, SubmitNodeCollector collector) {
        if (!active || texture == null || texture.getPixels() == null) return;
        int w = texture.getPixels().getWidth(), h = texture.getPixels().getHeight();
        float d = HALF_DEPTH;
        collector.submitCustomGeometry(pose, RenderTypes.entityTranslucent(ID), (p, vc) -> {
            // u runs from +x to -x: the front (-z) reads right where the pop shows it, like the old model
            face(vc, p, -d, -1);
            face(vc, p, d, 1);
        });
        collector.submitCustomGeometry(pose, RenderTypes.entityCutout(ID), (p, vc) -> {
            if (!extruded) {
                wallX(vc, p, 0.5f, 0.5f / w, d);
                wallX(vc, p, -0.5f, 1f - 0.5f / w, d);
                wallY(vc, p, 0.5f, 0.5f / h, d);
                wallY(vc, p, -0.5f, 1f - 0.5f / h, d);
                return;
            }
            int cols = Math.min(w, MAX_WALLS), rows = Math.min(h, MAX_WALLS);
            for (int c = 0; c < cols; c++) { // both edges of every pixel column, textured with that column
                float u = (c + 0.5f) / cols;
                wallX(vc, p, 0.5f - c / (float) cols, u, d);
                wallX(vc, p, 0.5f - (c + 1) / (float) cols, u, d);
            }
            for (int r = 0; r < rows; r++) {
                float v = (r + 0.5f) / rows;
                wallY(vc, p, 0.5f - r / (float) rows, v, d);
                wallY(vc, p, 0.5f - (r + 1) / (float) rows, v, d);
            }
        });
    }

    /** Front or back face at depth {@code z}. */
    private static void face(VertexConsumer vc, PoseStack.Pose p, float z, float nz) {
        vertex(vc, p, 0.5f, 0.5f, z, 0, 0, 0, 0, nz);
        vertex(vc, p, -0.5f, 0.5f, z, 1, 0, 0, 0, nz);
        vertex(vc, p, -0.5f, -0.5f, z, 1, 1, 0, 0, nz);
        vertex(vc, p, 0.5f, -0.5f, z, 0, 1, 0, 0, nz);
    }

    /** Side wall at {@code x}: pixel column {@code u} stretched through the depth. */
    private static void wallX(VertexConsumer vc, PoseStack.Pose p, float x, float u, float d) {
        float nx = Math.signum(x) == 0 ? 1 : Math.signum(x);
        vertex(vc, p, x, 0.5f, -d, u, 0, nx, 0, 0);
        vertex(vc, p, x, 0.5f, d, u, 0, nx, 0, 0);
        vertex(vc, p, x, -0.5f, d, u, 1, nx, 0, 0);
        vertex(vc, p, x, -0.5f, -d, u, 1, nx, 0, 0);
    }

    /** Top / bottom wall at {@code y}: pixel row {@code v} stretched through the depth. */
    private static void wallY(VertexConsumer vc, PoseStack.Pose p, float y, float v, float d) {
        float ny = Math.signum(y) == 0 ? 1 : Math.signum(y);
        vertex(vc, p, 0.5f, y, -d, 0, v, 0, ny, 0);
        vertex(vc, p, -0.5f, y, -d, 1, v, 0, ny, 0);
        vertex(vc, p, -0.5f, y, d, 1, v, 0, ny, 0);
        vertex(vc, p, 0.5f, y, d, 0, v, 0, ny, 0);
    }

    private static void vertex(VertexConsumer vc, PoseStack.Pose p, float x, float y, float z, float u, float v,
                               float nx, float ny, float nz) {
        vc.addVertex(p, x, y, z).setColor(-1).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY).setLight(LIGHT)
                .setNormal(p, nx, ny, nz);
    }
}
