package dev.telemetric.ui.clickgui;

import dev.telemetric.input.InputUtil;
import dev.telemetric.ui.animation.Animation;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.animation.Easing;
import dev.telemetric.ui.framework.GuiContext;
import dev.telemetric.ui.framework.MouseButton;
import dev.telemetric.ui.framework.UIComponent;
import dev.telemetric.ui.render.ColorUtil;
import dev.telemetric.ui.render.Icons;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.Theme;

import java.util.function.Consumer;

/**
 * The ClickGUI search field, centred at the bottom of the screen. It only takes input after you click it. Every change
 * calls the listener, which filters the panels (see {@link Panel#setSearch}).
 * Backspace deletes, Ctrl+Backspace or the × clears, Ctrl+V pastes, Enter keeps the filter and unfocuses, and Esc
 * clears and unfocuses. It isn't saved, so the ClickGUI always opens unfiltered.
 */
public class SearchBar extends UIComponent {

    private static final int WIDTH = 170, HEIGHT = 16, BOTTOM_MARGIN = 12, MAX_LENGTH = 48;
    private static final int CTRL_MASK = 0x0002;

    private final Consumer<String> onChange;
    private final Animation appear = new Animation(Durations.SCREEN, Easing.OUT_CUBIC, 0);
    private final Animation focus = new Animation(Durations.HOVER, Easing.OUT_CUBIC);
    private final Animation hover = new Animation(Durations.HOVER, Easing.OUT_CUBIC);
    private String query = "";
    private long caretTime;

    public SearchBar(GuiContext ctx, Consumer<String> onChange) {
        super(ctx);
        this.onChange = onChange;
    }

    /** Slides up along with the panels' open sequence. */
    public void playAppear(int delayMs) {
        appear.snapTo(0).animateTo(1, delayMs);
    }

    /** Places the bar at the bottom centre of a {@code screenW × screenH} ClickGUI area, then renders it. */
    public void render(Render2D r, int mouseX, int mouseY, float delta, int screenW, int screenH) {
        double a = appear.get();
        setBounds((screenW - WIDTH) / 2, screenH - HEIGHT - BOTTOM_MARGIN + (int) Math.round((1 - a) * 10), WIDTH, HEIGHT);
        r.pushAlpha(a);
        render(r, mouseX, mouseY, delta);
        r.popAlpha();
    }

    @Override
    public void render(Render2D r, int mouseX, int mouseY, float delta) {
        Theme p = ctx.palette();
        boolean focused = ctx.isFocused(this);
        focus.animateTo(focused ? 1 : 0);
        hover.animateTo(isHovered(mouseX, mouseY) ? 1 : 0);
        double f = focus.get(), h = hover.get();
        int radius = ctx.radius();

        if (ctx.themes().shadows()) r.shadow(x, y, width, height, radius, p.shadow(), Layout.SHADOW_SIZE);
        // rounded border: border-coloured shape with the fill inset by 1, so the outline follows the corners
        r.roundedRect(x, y, width, height, radius, ColorUtil.lerp(p.border(), p.accent(), Math.max(f, query.isEmpty() ? 0 : 0.5)));
        r.roundedRect(x + 1, y + 1, width - 2, height - 2, Math.max(0, radius - 1), ColorUtil.lerp(p.panel(), p.surfaceHover(), h * 0.5));
        // the accent underline grows from the centre while focused (kept clear of the rounded corners)
        int lineW = (int) Math.round((width - 2 * Math.max(2, radius)) * f);
        if (lineW > 0) r.gradientH(x + (width - lineW) / 2, y + height - 1, lineW, 1, p.accent(), p.accentAlt());

        int iconColor = ColorUtil.lerp(p.textMuted(), p.accent(), Math.max(f, query.isEmpty() ? 0 : 1));
        Icons.magnifier(r, x + 9, y + height / 2, iconColor, p.panel());

        int tx = x + 18, ty = y + Layout.textY(height);
        int innerW = width - 18 - 14;
        if (query.isEmpty()) {
            r.text(focused ? "" : "Search features…", tx, ty, p.textDisabled());
        } else {
            String shown = query;
            while (!shown.isEmpty() && r.textWidth(shown) > innerW) shown = shown.substring(1); // keep the tail visible
            r.text(shown, tx, ty, p.text());
            tx += r.textWidth(shown);
            // clear button
            boolean overClear = overClear(mouseX, mouseY);
            Icons.close(r, x + width - 8, y + height / 2, overClear ? p.text() : p.textMuted());
            if (overClear) ctx.requestTooltip(this, "Clear search");
        }
        boolean caretOn = focused && ((System.currentTimeMillis() - caretTime) / Durations.CARET_BLINK) % 2 == 0;
        if (caretOn) r.rect(tx + (query.isEmpty() ? 0 : 1), ty - 1, 1, 9, p.accent());
    }


    private boolean overClear(double mouseX, double mouseY) {
        return !query.isEmpty() && mouseX >= x + width - 13 && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    /** Focuses the field (and starts the caret blink in its on phase). */
    public void focus() {
        ctx.focus(this);
        caretTime = System.currentTimeMillis();
    }

    private void setQuery(String q) {
        if (q.equals(query)) return;
        query = q;
        caretTime = System.currentTimeMillis();
        onChange.accept(query);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!isHovered(mouseX, mouseY)) return false;
        if (button == MouseButton.RIGHT) {
            setQuery("");
            return true;
        }
        if (button != MouseButton.LEFT) return true;
        if (overClear(mouseX, mouseY)) setQuery("");
        focus();
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scancode, int modifiers) {
        if (!ctx.isFocused(this)) return false;
        caretTime = System.currentTimeMillis();
        boolean ctrl = (modifiers & CTRL_MASK) != 0;
        if (key == InputUtil.KEY_BACKSPACE) {
            if (ctrl) setQuery("");
            else if (!query.isEmpty()) setQuery(query.substring(0, query.offsetByCodePoints(query.length(), -1)));
            return true;
        }
        if (key == InputUtil.KEY_ESCAPE) {
            setQuery("");
            ctx.clearFocus();
            return true;
        }
        if (key == InputUtil.KEY_ENTER) {
            ctx.clearFocus();
            return true;
        }
        String clip = InputUtil.clipboardEdit(key, modifiers, query);
        if (clip != null) {
            setQuery(limit(clip));
            return true;
        }
        return true; // swallow every other key so typing never triggers GUI shortcuts
    }

    @Override
    public boolean charTyped(int codepoint, int modifiers) {
        if (!ctx.isFocused(this)) return false;
        if (!Character.isISOControl(codepoint)) append(new String(Character.toChars(codepoint)));
        return true;
    }

    private void append(String text) {
        setQuery(limit(query + text));
    }

    private static String limit(String s) {
        return s.codePointCount(0, s.length()) > MAX_LENGTH ? s.substring(0, s.offsetByCodePoints(0, MAX_LENGTH)) : s;
    }

    @Override
    public void onClose() {
        ctx.releaseFocus(this);
    }
}
