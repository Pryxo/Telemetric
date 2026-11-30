package dev.telemetric.ui.clickgui.setting;

import dev.telemetric.input.InputUtil;
import dev.telemetric.setting.impl.KeybindSetting;
import dev.telemetric.ui.animation.Animation;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.animation.Easing;
import dev.telemetric.ui.clickgui.Layout;
import dev.telemetric.ui.framework.GuiContext;
import dev.telemetric.ui.framework.MouseButton;
import dev.telemetric.ui.render.ColorUtil;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.Theme;

import java.util.ArrayList;
import java.util.List;

/**
 * A key binder. Left-click starts listening (and takes keyboard focus). Hold any keys / mouse buttons (middle, side
 * buttons, …) and the bind is set when the first of them is released: every key held then becomes the combo, the last
 * one pressed is the main key (e.g. hold Mouse 5, press 1, release → "Mouse 5 + 1"). Left-clicking the chip again or
 * pressing Esc cancels, Backspace/Delete (as the first key) unbinds, and right-click unbinds directly.
 */
public class KeybindComponent extends SettingComponent<KeybindSetting> {

    private final Animation listen = new Animation(Durations.HOVER, Easing.OUT_CUBIC);
    private final Animation chipWidth;

    public KeybindComponent(GuiContext ctx, KeybindSetting setting) {
        super(ctx, setting);
        this.chipWidth = new Animation(Durations.MICRO, Easing.OUT_CUBIC, 24);
    }

    /** Keys/buttons pressed while listening, in press order. */
    private final List<Integer> recorded = new ArrayList<>();

    private boolean listening() {
        return ctx.isFocused(this);
    }

    private void record(int code) {
        recorded.remove((Integer) code);
        recorded.add(code);
    }

    /** Polled each frame: once any recorded key is released, bind everything recorded so far. */
    private void pollRelease() {
        if (!listening()) {
            recorded.clear();
            return;
        }
        if (recorded.isEmpty()) return;
        for (int code : recorded) {
            if (!InputUtil.isKeyDown(code)) {
                commit();
                return;
            }
        }
    }

    private void commit() {
        int main = recorded.get(recorded.size() - 1);
        int[] mods = new int[recorded.size() - 1];
        for (int i = 0; i < mods.length; i++) mods[i] = recorded.get(i);
        setting.bind(main, mods);
        recorded.clear();
        ctx.clearFocus();
    }

    private String liveLabel() {
        if (recorded.isEmpty()) return "...";
        StringBuilder sb = new StringBuilder();
        for (int code : recorded) sb.append(sb.isEmpty() ? "" : " + ").append(InputUtil.keyName(code));
        return sb.append(" ...").toString();
    }

    @Override
    protected int contentHeight() {
        return Layout.SETTING_HEIGHT;
    }

    @Override
    protected void renderContent(Render2D r, int mouseX, int mouseY, float delta, Theme p) {
        pollRelease();
        boolean listening = listening();
        listen.animateTo(listening ? 1 : 0);

        String label = listening ? liveLabel() : setting.keyName();
        chipWidth.animateTo(r.textWidth(label) + 8);
        int cw = (int) Math.round(chipWidth.get());
        int cx = right() - cw, cy = y + 2, ch = Layout.SETTING_HEIGHT - 4;

        r.text(r.trim(setting.getLabel(), width - cw - Layout.PAD * 3), left(), labelY(), textColor(p));

        double pulse = listening ? 0.55 + 0.45 * Math.sin(System.currentTimeMillis() / 160.0) : 0;
        int bg = ColorUtil.lerp(p.control(), ColorUtil.shade(p.accent(), -0.55), listen.get());
        r.roundedRect(cx, cy, cw, ch, 4, bg);
        if (listen.get() > 0.01) r.outline(cx, cy, cw, ch, ColorUtil.fade(p.accent(), listen.get() * (0.5 + pulse * 0.5)));
        int textColor = ColorUtil.lerp(setting.isBound() ? p.text() : p.textMuted(), p.accent(), listen.get());
        r.textCentered(label, cx + cw / 2, labelY(), textColor);
    }

    /** While listening, any mouse button except left and right is recorded, wherever the mouse is. */
    @Override
    public boolean focusedMouseButton(int button) {
        if (!listening() || button == MouseButton.LEFT || button == MouseButton.RIGHT) return false;
        record(InputUtil.mouseCode(button));
        return true;
    }

    @Override
    protected boolean onClick(double mouseX, double mouseY, int button) {
        if (button == MouseButton.LEFT) {
            recorded.clear();
            if (listening()) ctx.clearFocus();
            else ctx.focus(this);
            return true;
        }
        if (button == MouseButton.RIGHT) {
            setting.unbind();
            ctx.releaseFocus(this);
            return true;
        }
        return false;
    }

    @Override
    public boolean keyPressed(int key, int scancode, int modifiers) {
        if (!listening()) return false;
        if (key == InputUtil.KEY_ESCAPE || (recorded.isEmpty() && (key == InputUtil.KEY_BACKSPACE || key == InputUtil.KEY_DELETE))) {
            if (key != InputUtil.KEY_ESCAPE) setting.unbind();
            recorded.clear();
            ctx.clearFocus();
            return true;
        }
        record(key);
        return true;
    }
}
