package dev.telemetric.ui.party;

import dev.telemetric.Telemetric;
import dev.telemetric.api.PartyClient;
import dev.telemetric.api.PartyClient.Member;
import dev.telemetric.api.PartyClient.Party;
import dev.telemetric.api.TelemetricServer;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.game.PlayerHeadAdapter;
import dev.telemetric.game.ScreenOpener;
import dev.telemetric.ui.animation.Animation;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.animation.Easing;
import dev.telemetric.ui.clickgui.ToastRenderer;
import dev.telemetric.ui.framework.Hit;
import dev.telemetric.ui.framework.MouseButton;
import dev.telemetric.ui.notification.Toasts;
import dev.telemetric.ui.render.ColorUtil;
import dev.telemetric.ui.render.Icons;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.Theme;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Party GUI ({@code /tm party hud}, {@code /tmph}): one row per member (head, name), the leader can toggle each
 * member's Invite / Kick / Summon permission, the leader and members with the kick permission get a Kick button
 * (click twice: the first click turns it into "Confirm" for {@link #CONFIRM_MS}). Everything goes through
 * {@link PartyClient}; the roster redraws from {@code PartyClient.party()} every frame, so changes by others show at once.
 */
public class PartyScreen extends Screen {

    private static final int PAD = 6, GAP = 4, HEADER = 18, ROW = 20, HEAD = 16, CHIP_H = 12, HINT = 12,
            SCROLL_STEP = 20, MAX_W = 300;
    private static final long CONFIRM_MS = 3000;
    private static final String KICK = "Kick", CONFIRM = "Confirm", LEADER = "Leader";
    private static final String[] PERM_LABELS = {"Invite", "Kick", "Summon"};
    private static final int[] PERM_BITS = {PartyClient.PERM_INVITE, PartyClient.PERM_KICK, PartyClient.PERM_SUMMON};

    private final Render2D r = new Render2D();
    private final ToastRenderer toasts = new ToastRenderer(() -> Telemetric.get().theme().palette());
    private final Animation open = new Animation(Durations.SCREEN, Easing.OUT_CUBIC, 0);
    private final Animation scroll = new Animation(Durations.STANDARD, Easing.OUT_CUBIC, 0);
    private final Map<String, Animation> hover = new HashMap<>();
    /** Members (uuid) with a request in flight: their controls are dimmed and ignore clicks until it answers. */
    private final Set<String> busy = ConcurrentHashMap.newKeySet();
    private double scrollTarget;
    /** Member (uuid) whose Kick button currently asks for confirmation, and until when. */
    private String confirmKick;
    private long confirmUntil;

    // layout, set every frame
    private int px, py, pw, ph, listY, listH;

    public PartyScreen() {
        super(Component.literal("Party"));
        open.animateTo(1);
    }

    /** Opens the screen on the next client tick (after chat closes). */
    public static void open() {
        ScreenOpener.party();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ---- state helpers ----

    private static boolean amLeader(Party p) {
        return p.leader().name().equalsIgnoreCase(PlayerAdapter.name());
    }

    private static boolean isMe(Member m) {
        return m.name().equalsIgnoreCase(PlayerAdapter.name());
    }

    private static boolean canKick(Party p, Member m) {
        return m != p.leader() && !isMe(m) && p.allowed(PlayerAdapter.name(), PartyClient.PERM_KICK);
    }

    private static boolean canEditPerms(Party p, Member m) {
        return m != p.leader() && !isMe(m) && amLeader(p);
    }

    /** Shows a request's result as a toast; the roster updates by itself from the party frame. */
    private void run(String uuid, CompletableFuture<Integer> request, String ok) {
        busy.add(uuid);
        request.whenComplete((code, err) -> {
            busy.remove(uuid);
            if (err != null) Toasts.error("Request failed");
            else if (code != PartyClient.OK) Toasts.error(stripCodes(PartyClient.message(code)));
            else if (ok != null) Toasts.success(ok);
        });
    }

    private static String stripCodes(String s) {
        return s == null ? "" : s.replaceAll("§.", "");
    }

    // ---- layout ----

    private int chipW(String label) {
        return r.textWidth(label) + 8;
    }

    private int kickW() {
        return Math.max(r.textWidth(KICK), r.textWidth(CONFIRM)) + 8;
    }

    private void layout(Party party) {
        int rows = party == null ? 1 : party.members().size();
        boolean hint = party != null && !amLeader(party);
        pw = Math.min(width - 24, MAX_W);
        int want = HEADER + rows * ROW + (hint ? HINT : 0) + PAD;
        ph = Math.min(height - 24, want);
        px = (width - pw) / 2;
        py = (height - ph) / 2;
        listY = py + HEADER;
        listH = py + ph - PAD - (hint ? HINT : 0) - listY;
    }

    /** X of the Kick button of a row (right-aligned). */
    private int kickX() {
        return px + pw - PAD - kickW();
    }

    /** X of permission chip {@code i}, right to left before the Kick button. */
    private int chipX(int i) {
        int x = kickX() - GAP;
        for (int j = PERM_LABELS.length - 1; j >= i; j--) x -= chipW(PERM_LABELS[j]) + (j == i ? 0 : GAP);
        return x;
    }

    // ---- render ----

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        Theme p = Telemetric.get().theme().palette();
        graphics.fill(0, 0, width, height, ColorUtil.fade(p.backdrop(), 0.6 * open.get()));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        Telemetric mod = Telemetric.get();
        mod.theme().update();
        Theme p = mod.theme().palette();
        Party party = PartyClient.party();
        if (confirmKick != null && System.currentTimeMillis() > confirmUntil) confirmKick = null;
        layout(party);
        r.begin(graphics, mod.theme().textShadow());
        try {
            r.pushAlpha(open.get());
            r.shadow(px, py, pw, ph, 4, p.shadow(), 6);
            r.roundedRect(px, py, pw, ph, 4, p.panel());
            r.outline(px, py, pw, ph, p.border());

            int ty = py + (HEADER - r.fontHeight()) / 2 + 1;
            String title = party == null ? "Party" : "Party (" + party.members().size() + "/" + party.maxSize() + ")";
            r.text(title, px + PAD, ty, p.text());
            int cx = px + pw - PAD - 6, cy = py + HEADER / 2;
            double h = hov("close", Hit.inside(mouseX, mouseY, cx - 6, cy - 6, 12, 12));
            r.icon("x", cx + 0.5, cy + 0.5, Icons.SIZE, ColorUtil.lerp(p.textMuted(), p.text(), (float) h));

            if (party == null) {
                String msg = !PartyClient.available() || !TelemetricServer.connected() ? "Party server offline" : "Not in a party";
                r.text(msg, px + PAD, listY + (ROW - 8) / 2, p.textMuted());
            } else {
                drawRows(party, mouseX, mouseY, p);
                if (!amLeader(party)) {
                    r.text(r.trim("Only the leader sets permissions", pw - 2 * PAD), px + PAD,
                            py + ph - PAD - HINT + (HINT - 8) / 2 + 1, p.textDisabled());
                }
            }
            r.popAlpha();
            toasts.render(r, width, height);
        } finally {
            r.end();
        }
    }

    private void drawRows(Party party, int mx, int my, Theme p) {
        List<Member> members = party.members();
        double max = Math.max(0, members.size() * ROW - listH);
        scrollTarget = Math.max(0, Math.min(max, scrollTarget));
        scroll.animateTo(scrollTarget);
        int off = (int) Math.round(scroll.get());
        boolean inList = Hit.inside(mx, my, px, listY, pw, listH);
        r.pushClip(px, listY, pw, listH);
        for (int i = 0; i < members.size(); i++) {
            int y = listY + i * ROW - off;
            if (y + ROW < listY || y > listY + listH) continue;
            Member m = members.get(i);
            int ty = y + (ROW - 8) / 2;
            if (i % 2 == 1) r.rect(px + 1, y, pw - 2, ROW, ColorUtil.fade(p.surface(), 0.5));

            // head (faded when offline)
            int hx = px + PAD, hy = y + (ROW - HEAD) / 2;
            int tint = m.online() ? 0xFFFFFFFF : 0x80FFFFFF;
            String skin = PlayerHeadAdapter.skin(m.uuid());
            if (skin != null) {
                r.texture(skin, hx, hy, HEAD, HEAD, 8, 8, 8, 8, 64, 64, tint);
                r.texture(skin, hx, hy, HEAD, HEAD, 40, 8, 8, 8, 64, 64, tint);
            } else {
                r.roundedRect(hx, hy, HEAD, HEAD, 2, p.control());
            }

            // right side: Leader label, or permission chips + Kick
            boolean leader = m == party.leader();
            boolean showPerms = !leader && !isMe(m);
            boolean kick = canKick(party, m);
            boolean edit = canEditPerms(party, m);
            boolean isBusy = busy.contains(m.uuid());
            int rightEdge;
            if (leader) {
                r.textRight(LEADER, px + pw - PAD, ty, p.accent());
                rightEdge = px + pw - PAD - r.textWidth(LEADER) - GAP;
            } else if (showPerms) {
                r.pushAlpha(isBusy ? 0.5 : 1);
                for (int c = 0; c < PERM_LABELS.length; c++) {
                    int bx = chipX(c), bw = chipW(PERM_LABELS[c]), by = y + (ROW - CHIP_H) / 2;
                    boolean on = m.can(PERM_BITS[c]);
                    double hv = edit && !isBusy && inList ? hov("p:" + m.uuid() + c, Hit.inside(mx, my, bx, by, bw, CHIP_H)) : 0;
                    int fill = on ? p.surfaceActive() : ColorUtil.lerp(p.control(), p.surfaceHover(), (float) hv);
                    int text = on ? (edit ? p.text() : p.textMuted()) : (edit ? p.textMuted() : p.textDisabled());
                    r.roundedRect(bx, by, bw, CHIP_H, 2, fill);
                    if (on) r.outline(bx, by, bw, CHIP_H, ColorUtil.fade(p.accent(), edit ? 0.8 : 0.4));
                    r.textCentered(PERM_LABELS[c], bx + bw / 2, by + (CHIP_H - 8) / 2 + 1, text);
                }
                if (kick) {
                    int bx = kickX(), bw = kickW(), by = y + (ROW - CHIP_H) / 2;
                    boolean confirming = m.uuid().equals(confirmKick);
                    double hv = !isBusy && inList ? hov("k:" + m.uuid(), Hit.inside(mx, my, bx, by, bw, CHIP_H)) : 0;
                    int fill = confirming ? ColorUtil.fade(p.accent(), 0.45)
                            : ColorUtil.lerp(p.control(), p.surfaceHover(), (float) hv);
                    r.roundedRect(bx, by, bw, CHIP_H, 2, fill);
                    r.textCentered(confirming ? CONFIRM : KICK, bx + bw / 2, by + (CHIP_H - 8) / 2 + 1,
                            confirming ? p.text() : ColorUtil.lerp(p.textMuted(), p.text(), (float) hv));
                }
                r.popAlpha();
                rightEdge = chipX(0) - GAP;
            } else {
                rightEdge = px + pw - PAD;
            }

            // name (+ "You"), muted when offline
            int nx = hx + HEAD + GAP;
            String suffix = isMe(m) ? " (You)" : !m.online() ? " (offline)" : "";
            int nameMax = Math.max(0, rightEdge - nx - r.textWidth(suffix));
            String name = r.trim(m.name(), nameMax);
            r.text(name, nx, ty, m.online() ? p.text() : p.textDisabled());
            if (!suffix.isEmpty()) r.text(suffix, nx + r.textWidth(name), ty, p.textDisabled());
        }
        r.popClip();
    }

    private double hov(String key, boolean over) {
        Animation a = hover.computeIfAbsent(key, k -> new Animation(Durations.HOVER, Easing.OUT_CUBIC, 0));
        a.animateTo(over ? 1 : 0);
        return a.get();
    }

    // ---- input ----

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() != MouseButton.LEFT) return super.mouseClicked(event, doubleClick);
        double mx = event.x(), my = event.y();
        int cx = px + pw - PAD - 6, cy = py + HEADER / 2;
        if (Hit.inside(mx, my, cx - 6, cy - 6, 12, 12)) {
            onClose();
            return true;
        }
        Party party = PartyClient.party();
        if (party == null || !Hit.inside(mx, my, px, listY, pw, listH)) {
            confirmKick = null;
            return super.mouseClicked(event, doubleClick);
        }
        int i = (int) ((my - listY + scroll.get()) / ROW);
        if (i < 0 || i >= party.members().size()) return true;
        Member m = party.members().get(i);
        if (busy.contains(m.uuid())) return true;
        int y = listY + i * ROW - (int) Math.round(scroll.get());
        int by = y + (ROW - CHIP_H) / 2;

        if (canKick(party, m) && Hit.inside(mx, my, kickX(), by, kickW(), CHIP_H)) {
            if (m.uuid().equals(confirmKick) && System.currentTimeMillis() <= confirmUntil) {
                confirmKick = null;
                run(m.uuid(), PartyClient.kick(m.uuid()), "Kicked " + m.name());
            } else {
                confirmKick = m.uuid();
                confirmUntil = System.currentTimeMillis() + CONFIRM_MS;
            }
            return true;
        }
        confirmKick = null;
        if (canEditPerms(party, m)) {
            for (int c = 0; c < PERM_LABELS.length; c++) {
                if (Hit.inside(mx, my, chipX(c), by, chipW(PERM_LABELS[c]), CHIP_H)) {
                    int next = m.perms() ^ PERM_BITS[c];
                    run(m.uuid(), PartyClient.setPerms(m.uuid(), next), null);
                    return true;
                }
            }
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (Hit.inside(mouseX, mouseY, px, listY, pw, listH)) {
            scrollTarget -= scrollY * SCROLL_STEP;
            return true;
        }
        return false;
    }
}
