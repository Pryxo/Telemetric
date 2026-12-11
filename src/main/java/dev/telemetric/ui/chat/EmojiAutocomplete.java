package dev.telemetric.ui.chat;

import dev.telemetric.Telemetric;
import dev.telemetric.data.EmojiTable.Emoji;
import dev.telemetric.data.TelosData;
import dev.telemetric.game.ChatHudAdapter;
import dev.telemetric.input.InputUtil;
import dev.telemetric.module.impl.social.ChatModule;
import dev.telemetric.ui.animation.Animation;
import dev.telemetric.ui.animation.Durations;
import dev.telemetric.ui.animation.Easing;
import dev.telemetric.ui.framework.MouseButton;
import dev.telemetric.ui.render.ColorUtil;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.Theme;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.ArrayList;
import java.util.List;

/**
 * Social → Chat → Emoji Autocomplete: when the word at the chat cursor starts with {@code :} (and holds no second
 * colon yet), a list of matching Telos emojis (glyph + code, same search as the {@link EmojiPicker}) pops up above the
 * chat box at that word. ↑/↓ or the wheel select, Tab / Enter / click replace the word with the code, Esc hides the
 * list until the word changes. Enter only inserts once you typed after the colon or moved the selection, and never
 * when the word already is the selected code, so a plain Enter still sends. Off in commands ({@code /…}) and while
 * the picker is open. Fades in over {@link Durations#DROPDOWN}.
 */
final class EmojiAutocomplete {

    private static final int ROW_H = 12, PAD = 3, MAX_ROWS = 8, MIN_W = 80, MAX_W = 180, GAP = 2;
    private static final int RADIUS = 4, INNER_RADIUS = 3, SHADOW = 6, GLYPH_W = 12;
    /** Emoji glyphs are full-colour pack textures: draw them untinted (like the picker). */
    private static final int GLYPH_TINT = 0xFFFFFFFF;

    private static final Render2D R = new Render2D();
    private static final Animation OPEN = new Animation(Durations.DROPDOWN, Easing.OUT_CUBIC, 0);

    /** The colon word at the cursor: chars {@code [start, end)}, {@code query} = text between the colon and the cursor. */
    private record Word(int start, int end, String query, String text) {}

    private static Word word;
    private static List<Emoji> matches = List.of();
    private static String lastKey;
    private static String dismissedKey;
    private static int selected, scroll;
    private static boolean navigated;
    /** Last drawn box, for clicks and the wheel. */
    private static int boxX, boxY, boxW, boxH;

    private EmojiAutocomplete() {}

    /** Re-reads the chat input and recomputes the word and its matches. */
    private static void update(ChatModule chat) {
        word = null;
        matches = List.of();
        if (chat == null || !chat.emojiAutocomplete() || EmojiPicker.isOpen()) return;
        ChatHudAdapter.ChatInput in = ChatHudAdapter.chatInput();
        if (in == null || in.value().startsWith("/")) return;
        String v = in.value();
        int c = in.cursor();
        int s = c;
        while (s > 0 && !Character.isWhitespace(v.charAt(s - 1))) s--;
        if (s >= c || v.charAt(s) != ':') return;
        String q = v.substring(s + 1, c);
        if (q.indexOf(':') >= 0 || q.length() > 32) return; // already a whole code like :smile:
        int e = c;
        while (e < v.length() && !Character.isWhitespace(v.charAt(e))) e++;
        Word w = new Word(s, e, q, v.substring(s, e));
        String key = s + "|" + q;
        if (key.equals(dismissedKey)) return;
        dismissedKey = null;
        List<Emoji> found = EmojiPicker.search(TelosData.allEmojis(), q);
        if (found.isEmpty()) return;
        // The exact code (":D") goes first so Enter on a finished code leaves it alone.
        String typed = v.substring(s, c);
        for (int i = 0; i < found.size(); i++) {
            if (found.get(i).code().equalsIgnoreCase(typed)) {
                if (i > 0) {
                    found = new ArrayList<>(found);
                    found.addFirst(found.remove(i));
                }
                break;
            }
        }
        word = w;
        matches = found;
        if (!key.equals(lastKey)) {
            lastKey = key;
            selected = 0;
            scroll = 0;
            navigated = false;
        }
        selected = Math.clamp(selected, 0, matches.size() - 1);
    }

    private static boolean visible() {
        return word != null && !matches.isEmpty();
    }

    static void render(GuiGraphicsExtractor graphics, int mouseX, int mouseY, ChatModule chat, int screenW) {
        update(chat);
        boolean show = visible();
        OPEN.animateTo(show ? 1 : 0);
        if (!show) {
            if (word == null) lastKey = null;
            return;
        }
        double t = OPEN.get();
        if (t < 0.001) return;
        Theme p = Telemetric.get().theme().palette();
        R.begin(graphics, false);
        try {
            int rows = Math.min(MAX_ROWS, matches.size());
            int textW = 0;
            for (Emoji e : matches) textW = Math.max(textW, R.textWidth(e.code()));
            boxW = Math.clamp(PAD * 2 + GLYPH_W + 4 + textW + (matches.size() > MAX_ROWS ? 4 : 0), MIN_W, MAX_W);
            boxH = rows * ROW_H + PAD * 2;
            ChatHudAdapter.ChatInput in = ChatHudAdapter.chatInput();
            int inputY = in == null ? 0 : in.boxY();
            boxX = Math.clamp(ChatHudAdapter.inputScreenX(word.start()) - PAD, 2, Math.max(2, screenW - boxW - 2));
            boxY = inputY - GAP - boxH - 2;
            keepVisible();

            int slide = (int) Math.round((1 - t) * 4);
            R.nextLayer();
            R.pushAlpha(t);
            R.pushTransform(0, slide, 1);
            try {
                R.shadow(boxX, boxY, boxW, boxH, RADIUS, p.shadow(), SHADOW);
                R.roundedRect(boxX, boxY, boxW, boxH, RADIUS, p.border());
                R.roundedRect(boxX + 1, boxY + 1, boxW - 2, boxH - 2, RADIUS - 1, p.panel());
                int hover = t > 0.98 ? rowAt(mouseX, mouseY) : -1;
                for (int i = 0; i < rows; i++) {
                    int idx = scroll + i;
                    Emoji e = matches.get(idx);
                    int ry = boxY + PAD + i * ROW_H;
                    int rx = boxX + PAD, rw = boxW - PAD * 2 - (matches.size() > MAX_ROWS ? 4 : 0);
                    if (idx == selected) R.roundedRect(rx, ry, rw, ROW_H, INNER_RADIUS, p.surfaceActive());
                    else if (idx == hover) R.roundedRect(rx, ry, rw, ROW_H, INNER_RADIUS, p.surfaceHover());
                    glyph(e.glyph(), rx + 1 + GLYPH_W / 2f, ry + ROW_H / 2f);
                    int tx = rx + 2 + GLYPH_W + 3;
                    R.text(R.trim(e.code(), rx + rw - tx - 2), tx, ry + (ROW_H - 8) / 2,
                            idx == selected ? p.text() : p.textMuted());
                }
                if (matches.size() > MAX_ROWS) { // thin scroll indicator
                    int trackH = boxH - PAD * 2;
                    int thumbH = Math.max(6, trackH * MAX_ROWS / matches.size());
                    int thumbY = boxY + PAD + (trackH - thumbH) * scroll / (matches.size() - MAX_ROWS);
                    R.roundedRect(boxX + boxW - PAD - 2, thumbY, 2, thumbH, 1, ColorUtil.fade(p.textMuted(), 0.5));
                }
            } finally {
                R.popTransform();
                R.popAlpha();
            }
        } finally {
            R.end();
        }
    }

    /** An emoji centred on (cx, cy) at 1x. */
    private static void glyph(String g, float cx, float cy) {
        int w = R.textWidth(g);
        R.pushTransform(cx - w / 2f, cy - 4f, 1f);
        R.text(g, 0, 0, GLYPH_TINT, Render2D.TextLook.NONE);
        R.popTransform();
    }

    private static void keepVisible() {
        int max = Math.max(0, matches.size() - MAX_ROWS);
        if (selected < scroll) scroll = selected;
        if (selected >= scroll + MAX_ROWS) scroll = selected - MAX_ROWS + 1;
        scroll = Math.clamp(scroll, 0, max);
    }

    private static int rowAt(double mx, double my) {
        if (mx < boxX || mx >= boxX + boxW || my < boxY + PAD || my >= boxY + boxH - PAD) return -1;
        int idx = scroll + (int) ((my - boxY - PAD) / ROW_H);
        return idx < matches.size() ? idx : -1;
    }

    private static void accept(int idx) {
        Word w = word;
        if (w == null || idx < 0 || idx >= matches.size()) return;
        String code = matches.get(idx).code();
        ChatHudAdapter.ChatInput in = ChatHudAdapter.chatInput();
        boolean spaceAfter = in == null || w.end() >= in.value().length() || in.value().charAt(w.end()) != ' ';
        ChatHudAdapter.replaceInput(w.start(), w.end(), code + (spaceAfter ? " " : ""));
        word = null;
        matches = List.of();
        lastKey = null;
    }

    static boolean keyPressed(ChatModule chat, int key) {
        update(chat);
        if (!visible()) return false;
        if (key == InputUtil.KEY_UP || key == InputUtil.KEY_DOWN) {
            int n = matches.size();
            selected = (selected + (key == InputUtil.KEY_UP ? -1 : 1) + n) % n;
            navigated = true;
            keepVisible();
            return true;
        }
        if (key == InputUtil.KEY_TAB) {
            accept(selected);
            return true;
        }
        if (key == InputUtil.KEY_ENTER) {
            boolean intent = navigated || !word.query().isEmpty();
            if (!intent || matches.get(selected).code().equals(word.text())) return false; // let Enter send
            accept(selected);
            return true;
        }
        if (key == InputUtil.KEY_ESCAPE) {
            dismissedKey = lastKey;
            lastKey = null;
            return true;
        }
        return false;
    }

    static boolean mouseClicked(double mx, double my, int button) {
        if (!visible() || OPEN.get() < 0.98) return false;
        int idx = rowAt(mx, my);
        if (idx < 0) return false;
        if (button == MouseButton.LEFT) accept(idx);
        return true;
    }

    static boolean mouseScrolled(double mx, double my, double amount) {
        if (!visible() || mx < boxX || mx >= boxX + boxW || my < boxY || my >= boxY + boxH) return false;
        int max = Math.max(0, matches.size() - MAX_ROWS);
        scroll = Math.clamp(scroll - (int) Math.signum(amount), 0, max);
        selected = Math.clamp(selected, scroll, Math.min(matches.size() - 1, scroll + MAX_ROWS - 1));
        navigated = true;
        return true;
    }

    static void onChatClosed() {
        word = null;
        matches = List.of();
        lastKey = dismissedKey = null;
        OPEN.snapTo(0);
    }
}
