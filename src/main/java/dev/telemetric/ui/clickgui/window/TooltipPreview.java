package dev.telemetric.ui.clickgui.window;

import dev.telemetric.game.GameItem;
import dev.telemetric.game.PriceTooltipAdapter;
import dev.telemetric.game.TooltipAdapter;
import dev.telemetric.ui.framework.GuiContext;
import dev.telemetric.ui.framework.MouseButton;
import dev.telemetric.ui.render.ColorUtil;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.Theme;

import java.util.function.Supplier;

/**
 * A 2D preview for the Settings window: one item tooltip, drawn the way the game draws it (server tooltip sprites
 * included), centred in the box. The item is asked for every frame, so setting changes show at once. A left click
 * runs {@code onClick} (e.g. pick another item). Not a 3D view, so it shows even with Interface → 3D View off.
 */
public final class TooltipPreview implements SettingsPreview {

    private static final int HINT_H = 11;

    private final Supplier<GameItem> item;
    private final Supplier<String> hint;
    private final Runnable onClick;

    /**
     * @param hint    text for the bottom line, or null for none
     * @param onClick left click in the box, or null
     */
    public TooltipPreview(Supplier<GameItem> item, Supplier<String> hint, Runnable onClick) {
        this.item = item;
        this.hint = hint;
        this.onClick = onClick;
    }

    @Override
    public boolean is3d() {
        return false;
    }

    @Override
    public void render(Render2D r, GuiContext ctx, int x, int y, int w, int h, int mouseX, int mouseY, float delta) {
        Theme p = ctx.palette();
        r.roundedRect(x, y, w, h, ctx.radius(), ColorUtil.lerp(p.settingsBg(), p.backdrop(), 0.35));
        String line = hint == null ? null : hint.get();
        int boxH = line == null ? h : h - HINT_H;
        if (line != null) r.textCentered(r.trim(line, w - 6), x + w / 2, y + h - HINT_H + 1, ColorUtil.fade(p.textDisabled(), 0.9));

        GameItem it = item.get();
        if (it == null) {
            r.textCentered("No preview", x + w / 2, y + boxH / 2 - 4, p.textDisabled());
            return;
        }
        float s = TooltipAdapter.tooltipScale();
        int[] size = PriceTooltipAdapter.tooltipSize(it);
        int tw = Math.round(size[0] * s), th = Math.round(size[1] * s);
        // top left of the text; the frame reaches ~4 px past it. Keep it inside the box if it fits, else from the top.
        int tx = x + Math.max(6, (w - tw) / 2);
        int ty = y + Math.max(6, (boxH - th) / 2);
        // the vanilla positioner puts the tooltip at (mouse + 12, mouse - 12), scaled by Tooltip Scaling
        r.itemTooltip(it, Math.round(tx - 12 * s), Math.round(ty + 12 * s));
        r.flushTooltip();
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != MouseButton.LEFT || onClick == null) return false;
        onClick.run();
        return true;
    }
}
