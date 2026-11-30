package dev.telemetric.ui.clickgui;

import dev.telemetric.config.GuiLayout;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.ui.animation.Animation;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.animation.Easing;
import dev.telemetric.ui.animation.OpenStyle;
import dev.telemetric.ui.framework.ScrollbarDrag;
import dev.telemetric.ui.framework.GuiContext;
import dev.telemetric.ui.framework.Hit;
import dev.telemetric.ui.framework.MouseButton;
import dev.telemetric.ui.framework.UIComponent;
import dev.telemetric.ui.render.ColorUtil;
import dev.telemetric.ui.render.Fx;
import dev.telemetric.ui.render.Icons;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.HeaderStyle;
import dev.telemetric.ui.theme.Theme;

import java.util.ArrayList;
import java.util.List;

/**
 * A draggable, collapsible, scrollable panel for one {@link Category}.
 * On the header, left-drag moves it and right-click collapses or expands it (accordion). The wheel scrolls tall panels.
 * The position and collapsed state live in {@link GuiLayout.PanelState}, so they persist.
 */
public class Panel extends UIComponent {

    private final Category category;
    private final GuiLayout.PanelState state;
    private final List<ModuleComponent> modules = new ArrayList<>();
    /** The modules listed right now (all of them, unless the ClickGUI search is filtering). */
    private final List<ModuleComponent> shown = new ArrayList<>();
    /** Fades the whole panel out while a search has no match in it. */
    private final Animation searchFade = new Animation(Durations.STANDARD, Easing.OUT_CUBIC, 1);
    private boolean searching;
    private double scrollBeforeSearch;

    private final Animation expand;
    private final Animation appear = new Animation(Durations.SCREEN, Easing.OUT_CUBIC, 0);
    private final Animation headerHover = new Animation(Durations.HOVER, Easing.OUT_CUBIC);
    private final Animation scroll = new Animation(Durations.STANDARD, Easing.OUT_CUBIC);
    private final Animation scrollbar = new Animation(Durations.HOVER, Easing.OUT_CUBIC);
    private final Animation dragGlow = new Animation(Durations.HOVER, Easing.OUT_CUBIC);
    /** Header dot while a module in this panel still has its NEW badge. */
    private final Animation newDot = new Animation(Durations.COMPLEX, Easing.OUT_CUBIC);
    private static final int NEW_DOT = 4;

    /** Open Style -> Zoom starts at this scale. */
    private static final double ZOOM_FROM = 0.86;
    /** Room the category icon takes in front of the title. */
    private static final int ICON_W = 10;
    /** Alpha of the light wash over an Accent Fill header while hovered. */
    private static final int HEADER_HOVER_LIGHT = 0x30;

    private double scrollTarget;
    private int maxScroll;
    private int bodyY, bodyH;

    private boolean dragging;
    private final ScrollbarDrag bar = new ScrollbarDrag();
    private double dragOffX, dragOffY;

    public Panel(GuiContext ctx, Category category, List<Module> categoryModules, GuiLayout.PanelState state) {
        super(ctx);
        this.category = category;
        this.state = state;
        this.expand = new Animation(Durations.ACCORDION, Easing.IN_OUT_CUBIC, state.collapsed ? 0 : 1);
        for (Module module : categoryModules) {
            if (!module.isVisibleInGui()) continue;
            String name = module.getName();
            modules.add(new ModuleComponent(ctx, module, state.isModuleOpen(name), state.openSettingsOf(name)));
        }
        shown.addAll(modules);
        // restore the scroll; it gets clamped against the real content height on the first frame
        this.scrollTarget = state.scroll;
        this.scroll.snapTo(state.scroll);
    }

    /**
     * Applies the ClickGUI search. Only matching modules stay (see {@link ModuleComponent#applySearch}), and a panel with
     * no match fades out. The scroll offset from before the search comes back once it's cleared.
     */
    public void setSearch(String query) {
        boolean was = searching;
        searching = !query.isBlank();
        if (searching && !was) scrollBeforeSearch = scrollTarget;
        shown.clear();
        for (ModuleComponent m : modules) if (m.applySearch(query)) shown.add(m);
        if (searching) scrollTarget = 0;
        else if (was) scrollTarget = scrollBeforeSearch;
        searchFade.animateTo(hiddenBySearch() ? 0 : 1);
    }

    private boolean hiddenBySearch() {
        return searching && shown.isEmpty();
    }

    /** Writes the open accordions and dropdowns and the scroll offset back into the persistent {@link GuiLayout.PanelState}. */
    public void saveState() {
        state.scroll = (int) Math.round(searching ? scrollBeforeSearch : scrollTarget);
        for (ModuleComponent m : modules) {
            state.setModuleState(m.getModule().getName(), m.isExpanded(), m.openSettingNames());
        }
    }

    /** Starts the open animation after {@code delayMs} (staggered per panel). */
    public void playAppear(int delayMs) {
        appear.retime(Durations.SCREEN, ctx.ui().openStyle.get().easing());
        appear.snapTo(0).animateTo(1, delayMs);
    }

    public boolean isEmpty() {
        return modules.isEmpty();
    }

    public GuiLayout.PanelState getState() {
        return state;
    }

    public String getId() {
        return category.getName();
    }

    public void render(Render2D r, int mouseX, int mouseY, float delta, int screenW, int screenH) {
        double fade = searchFade.get();
        if (fade <= 0.001) return;
        Theme own = ctx.themes().paletteFor(category);
        Theme previous = ctx.overridePalette(own); // null means follow the theme
        r.pushAlpha(fade);
        try {
            renderPanel(r, mouseX, mouseY, delta, screenW, screenH);
        } finally {
            r.popAlpha();
            ctx.overridePalette(previous);
        }
    }

    private void renderPanel(Render2D r, int mouseX, int mouseY, float delta, int screenW, int screenH) {
        Theme p = ctx.palette();
        int radius = ctx.radius();
        width = ctx.ui().panelWidth.getInt();

        if (dragging) {
            state.x = (int) Math.round(mouseX - dragOffX);
            state.y = (int) Math.round(mouseY - dragOffY);
        }
        state.x = Math.clamp(state.x, -width + 24, Math.max(0, screenW - 24));
        state.y = Math.clamp(state.y, 0, Math.max(0, screenH - Layout.HEADER_HEIGHT));

        // open animation (Interface -> Open Style); Drop In's easing overshoots, so a goes a little past 1
        double a = appear.get();
        OpenStyle style = ctx.ui().openStyle.get();
        int offX = 0, offY = 0;
        switch (style) {
            case SLIDE_UP -> offY = (int) Math.round((1 - a) * 12);
            case DROP_IN -> offY = (int) Math.round(-(1 - a) * 28);
            case SLIDE_RIGHT -> offX = (int) Math.round(-(1 - a) * 24);
            default -> { }
        }
        double alpha = Math.clamp(a, 0, 1);
        x = state.x + offX;
        y = state.y + offY;

        expand.animateTo(state.collapsed ? 0 : 1);
        double ex = expand.get();
        int content = 0;
        for (ModuleComponent m : shown) content += m.getHeight();
        int maxBody = Math.max(Layout.MODULE_HEIGHT * 2,
                (int) (screenH * ctx.ui().maxPanelHeight.get() / 100.0) - Layout.HEADER_HEIGHT - Layout.PANEL_FOOTER - state.y);
        int visibleBody = Math.min(content, maxBody);
        maxScroll = Math.max(0, content - visibleBody);
        if (bar.dragging()) scrollTarget = bar.drag(mouseY);
        scrollTarget = Math.clamp(scrollTarget, 0, maxScroll);
        scroll.animateTo(scrollTarget);

        bodyY = y + Layout.HEADER_HEIGHT;
        bodyH = (int) Math.round(visibleBody * ex);
        int footer = (int) Math.round(Layout.PANEL_FOOTER * ex);
        height = Layout.HEADER_HEIGHT + bodyH + footer;

        r.pushAlpha(alpha);
        boolean zoom = style == OpenStyle.ZOOM && a < 0.999;
        if (zoom) {
            float s = (float) (ZOOM_FROM + (1 - ZOOM_FROM) * a);
            float cx = x + width / 2f, cy = y + height / 2f;
            r.pushTransform(cx * (1 - s), cy * (1 - s), s);
        }

        // a dragged panel lifts off with an accent glow
        dragGlow.animateTo(dragging ? 1 : 0);
        if (ctx.themes().shadows()) r.shadow(x, y, width, height, radius, p.shadow(), Layout.SHADOW_SIZE);
        Fx.glow(r, ctx.themes(), x, y, width, height, radius, p.accent(), dragGlow.get());
        drawFrame(r, radius, p.panel());

        boolean overHeader = isOverHeader(mouseX, mouseY);
        headerHover.animateTo(overHeader || dragging ? 1 : 0);
        int headerCorners = ex < 0.02 ? Render2D.CORNERS_ALL : Render2D.CORNERS_TOP;
        boolean filled = ctx.themes().headerStyle() == HeaderStyle.FILLED;
        int titleColor = p.text(), countColor = p.textDisabled(), chevronColor = p.textMuted();
        // dark text on a bright accent fill reads better without the (black) text shadow
        Render2D.TextLook look = ctx.themes().textShadow() ? Render2D.TextLook.SHADOW : Render2D.TextLook.NONE;
        if (filled) {
            // the accent gradient fills the header, a touch brighter on hover
            Fx.accentFill(r, ctx.themes(), p, x, y, width, Layout.HEADER_HEIGHT, radius, headerCorners, 1);
            if (headerHover.get() > 0.01) {
                r.roundedRect(x, y, width, Layout.HEADER_HEIGHT, radius,
                        ColorUtil.fade(ColorUtil.withAlpha(p.text(), HEADER_HOVER_LIGHT), headerHover.get()), headerCorners);
            }
            int mid = Fx.flow(ctx.themes(), p, x + width / 2, y);
            titleColor = Fx.onFill(p, mid);
            countColor = ColorUtil.fade(titleColor, 0.6);
            chevronColor = ColorUtil.fade(titleColor, 0.8);
            if (ColorUtil.luminance(titleColor) < 0.5) look = Render2D.TextLook.NONE;
        } else {
            int headerColor = ColorUtil.lerp(p.header(), ColorUtil.shade(p.header(), 0.06), headerHover.get());
            r.roundedRect(x, y, width, Layout.HEADER_HEIGHT, radius, headerColor, headerCorners);
            // accent line under the header, which grows with the expand animation
            if (ctx.themes().headerGradient() && ex > 0.01) {
                int lineW = (int) Math.round(width * ex);
                Fx.accentFill(r, ctx.themes(), p, x + (width - lineW) / 2, y + Layout.HEADER_HEIGHT - 1, lineW, 1,
                        0, 0, 0.85);
            }
        }

        // icon, title, count and chevron
        int ty = y + Layout.textY(Layout.HEADER_HEIGHT);
        String icon = ctx.themes().categoryIcons() ? Icons.categoryIcon(category.getName()) : null;
        int titleX = x + Layout.PAD + (icon != null ? ICON_W : 0);
        if (icon != null) {
            int iconColor = filled ? titleColor : Fx.flow(ctx.themes(), p, x + Layout.PAD, y);
            r.icon(icon, x + Layout.PAD + 3.5, y + Layout.HEADER_HEIGHT / 2.0, Icons.SIZE, iconColor);
        }
        String count = String.valueOf(shown.size());
        String title = category.getName();
        // a dot before the count while a module in here is still NEW (so collapsed panels point at it too)
        boolean anyNew = false;
        for (ModuleComponent m : modules) if (m.isNew()) { anyNew = true; break; }
        newDot.animateTo(anyNew ? 1 : 0);
        int dotRoom = newDot.get() > 0.01 ? NEW_DOT + 3 : 0;
        if (dotRoom > 0) {
            int dx = x + width - Layout.PAD - 10 - r.textWidth(count) - 3 - NEW_DOT;
            int dotColor = filled ? titleColor : Fx.flow(ctx.themes(), p, dx, y);
            r.pill(dx, y + (Layout.HEADER_HEIGHT - NEW_DOT) / 2, NEW_DOT, NEW_DOT, ColorUtil.fade(dotColor, newDot.get()));
        }
        int titleRoom = x + width - Layout.PAD - 10 - r.textWidth(count) - 4 - dotRoom - titleX;
        int titleW = r.textWidth(title);
        if (titleW > titleRoom && titleRoom > 0) {
            // long names ("Inventory") shrink to fit narrow panels instead of running into the count
            float s = Math.max(0.6f, (float) titleRoom / titleW);
            int fontH = 8;
            r.pushTransform(titleX, ty + fontH * (1 - s) / 2f, s);
            r.text(title, 0, 0, titleColor, look);
            r.popTransform();
        } else {
            r.text(title, titleX, ty, titleColor, look);
        }
        r.text(count, x + width - Layout.PAD - 10 - r.textWidth(count), ty, countColor, look);
        Icons.chevron(r, x + width - Layout.PAD - 3, y + Layout.HEADER_HEIGHT / 2, ex, chevronColor);

        if (bodyH > 0) {
            r.pushClip(x, bodyY, width, bodyH);
            boolean mouseInBody = ctx.hasCapture() || Hit.inside(mouseX, mouseY, x, bodyY, width, bodyH);
            int childMouseY = mouseInBody ? mouseY : Integer.MIN_VALUE / 2;
            int cy = bodyY - (int) Math.round(scroll.get());
            for (ModuleComponent m : shown) {
                int mh = m.getHeight();
                m.setBounds(x, cy, width, mh);
                if (cy + mh > bodyY && cy < bodyY + bodyH) m.render(r, mouseX, childMouseY, delta);
                cy += mh;
            }
            r.popClip();

            // scrollbar
            if (maxScroll > 0) {
                int trackH = bodyH - 4;
                int thumbH = Math.max(10, (int) (trackH * (visibleBody / (double) content)));
                bar.layout(x + width - 4, 4, bodyY + 2, trackH, thumbH, maxScroll);
                boolean held = bar.dragging() || (!ctx.hasCapture() && bar.over(mouseX, mouseY));
                boolean hot = held || (mouseInBody && isHovered(mouseX, mouseY));
                scrollbar.animateTo(hot ? 1 : 0.35);
                int thumbY = bar.thumbY(scroll.get());
                int bw = held ? 3 : 2;
                r.pill(x + width - 1 - bw, thumbY, bw, thumbH,
                        ColorUtil.fade(Fx.flow(ctx.themes(), p, x + width, thumbY), scrollbar.get()));
            } else {
                bar.hide();
            }
        }

        if (zoom) r.popTransform();
        r.popAlpha();
    }

    /**
     * The panel background, skipping open module settings areas (they draw their own translucent background).
     * It's drawn as horizontal bands of the full rounded rect so the corners stay round.
     */
    private void drawFrame(Render2D r, int radius, int color) {
        int top = y;
        int bodyEnd = bodyY + bodyH;
        int cy = bodyY - (int) Math.round(scroll.get());
        for (ModuleComponent m : shown) {
            int holeY = Math.max(cy + Layout.MODULE_HEIGHT, bodyY);
            int holeEnd = Math.min(cy + m.getHeight(), bodyEnd);
            cy += m.getHeight();
            if (holeEnd <= holeY) continue;
            band(r, top, holeY, radius, color);
            top = holeEnd;
        }
        band(r, top, y + height, radius, color);
    }

    private void band(Render2D r, int from, int to, int radius, int color) {
        if (to <= from) return;
        r.pushClip(x, from, width, to - from);
        r.roundedRect(x, y, width, height, radius, color);
        r.popClip();
    }

    @Override
    public void render(Render2D r, int mouseX, int mouseY, float delta) {
        throw new UnsupportedOperationException("Use render(r, mx, my, delta, screenW, screenH)");
    }

    @Override
    public boolean isHovered(double mouseX, double mouseY) {
        return !hiddenBySearch() && super.isHovered(mouseX, mouseY);
    }

    private boolean isOverHeader(double mouseX, double mouseY) {
        return Hit.inside(mouseX, mouseY, x, y, width, Layout.HEADER_HEIGHT);
    }

    private boolean isOverBody(double mouseX, double mouseY) {
        return Hit.inside(mouseX, mouseY, x, bodyY, width, bodyH);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (hiddenBySearch()) return false;
        if (isOverHeader(mouseX, mouseY)) {
            if (button == MouseButton.LEFT) {
                dragging = true;
                dragOffX = mouseX - state.x;
                dragOffY = mouseY - state.y;
                return true;
            }
            if (button == MouseButton.RIGHT) {
                state.collapsed = !state.collapsed;
                return true;
            }
            return true;
        }
        if (button == MouseButton.LEFT && expand.get() > 0.95 && isOverBody(mouseX, mouseY)) {
            double target = bar.press(mouseX, mouseY, scroll.get());
            if (!Double.isNaN(target)) {
                scrollTarget = target;
                return true;
            }
        }
        if (isOverBody(mouseX, mouseY)) {
            if (expand.get() > 0.95) {
                for (ModuleComponent m : shown) {
                    if (m.isHovered(mouseX, mouseY) && m.mouseClicked(mouseX, mouseY, button)) return true;
                }
            }
            return true; // swallow clicks on the panel body
        }
        return isHovered(mouseX, mouseY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        boolean handled = false;
        if (dragging && button == MouseButton.LEFT) {
            dragging = false;
            state.placed = true;
            handled = true;
        }
        if (button == MouseButton.LEFT) handled |= bar.release();
        for (ModuleComponent m : modules) handled |= m.mouseReleased(mouseX, mouseY, button);
        return handled;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double amount) {
        if (!isOverBody(mouseX, mouseY)) return false;
        for (ModuleComponent m : modules) if (m.mouseScrolled(mouseX, mouseY, amount)) return true; // e.g. a long dropdown
        if (maxScroll <= 0) return false;
        scrollTarget = Math.clamp(scrollTarget - amount * Layout.SCROLL_STEP, 0, maxScroll);
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scancode, int modifiers) {
        for (ModuleComponent m : modules) if (m.keyPressed(key, scancode, modifiers)) return true;
        return false;
    }

    @Override
    public boolean charTyped(int codepoint, int modifiers) {
        for (ModuleComponent m : modules) if (m.charTyped(codepoint, modifiers)) return true;
        return false;
    }

    @Override
    public void onClose() {
        if (dragging) state.placed = true;
        dragging = false;
        bar.release();
        saveState(); // before the children reset their transient state
        modules.forEach(ModuleComponent::onClose);
    }
}
