package dev.telemetric.game;

import dev.telemetric.Telemetric;
import dev.telemetric.chat.ChatBus;
import dev.telemetric.chat.ChatMessage;
import dev.telemetric.chat.ChatSegment;
import dev.telemetric.chat.ChatText;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.client.multiplayer.chat.GuiMessageTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.objects.AtlasSprite;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Turns server system messages into {@link ChatMessage}s for {@link ChatBus}, hides the ones a feature asked to hide
 * ({@link ChatBus#hide}) and shows client-side lines ({@link #post}).
 * <p>
 * Only {@code ClientReceiveMessageEvents.GAME} is used, plus {@code GAME_CANCELED} so a chat-hiding mod can't blind us.
 * Fabric fires GAME only for {@code ClientboundSystemChatPacket}; player chat is never listened to. Off Telos nothing
 * is dispatched.
 */
public final class ChatAdapter {

    private ChatAdapter() {}

    public static void register() {
        ClientReceiveMessageEvents.ALLOW_GAME.register(ChatAdapter::allow);
        ClientReceiveMessageEvents.GAME.register(ChatAdapter::onSystemMessage);
        ClientReceiveMessageEvents.GAME_CANCELED.register(ChatAdapter::onSystemMessage);
    }

    private static boolean allow(Component component, boolean overlay) {
        if (!ServerGate.onTelos() || !ChatBus.hasHideRules()) return true;
        ChatMessage message = convert(component, overlay);
        if (message.segments().isEmpty()) return true;
        ChatBus.Visibility visibility = ChatBus.visibility(message);
        // Hidden lines are gone from every tab, All Chat included (listeners still get them via GAME_CANCELED).
        return visibility == ChatBus.Visibility.SHOW;
    }

    private static void onSystemMessage(Component component, boolean overlay) {
        if (!ServerGate.onTelos()) return;
        ChatMessage message = convert(component, overlay);
        if (message.segments().isEmpty()) return;
        if (!overlay && Telemetric.debugLog) Telemetric.debug("Chat: {}", message.describe());
        ChatBus.dispatch(message);
    }

    static ChatMessage convert(Component component, boolean overlay) {
        List<ChatSegment> runs = new ArrayList<>();
        component.visit((style, text) -> {
            // an item sprite (ObjectContents) visits as a placeholder char in a sprite font: use its id like
            // getString() does, so "got Leafal Force[telos:material/…-shiny]" keeps its model tag
            if (style.getFont() instanceof FontDescription.AtlasSprite sprite) text = "[" + sprite.spriteId() + "]";
            runs.add(new ChatSegment(text, style.isBold(), style.isItalic(), style.isUnderlined(),
                    style.isStrikethrough(), style.isObfuscated(),
                    style.getClickEvent() != null || style.getHoverEvent() != null, fontId(style)));
            return Optional.empty();
        }, Style.EMPTY);
        return ChatMessage.of(runs, overlay);
    }

    /** Resource id of the font, null for the default font, "?" for fonts that aren't resources (sprites). */
    private static String fontId(Style style) {
        FontDescription font = style.getFont();
        if (font == null || FontDescription.DEFAULT.equals(font)) return null;
        if (font instanceof FontDescription.Resource res) return res.id().toString();
        return "?";
    }

    /** Shows a client-side line in chat. Never sent to the server; safe from any thread. */
    public static void post(ChatText text) {
        if (text == null || text.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.gui == null) return;
            ChatText.Tag tag = text.tag();
            Component line = text.dividerStops() != null ? divider(mc, text.dividerStops()) : toComponent(text);
            if (text.centered() && text.dividerStops() == null) line = centered(mc, line);
            if (tag == null) mc.gui.getChat().addClientSystemMessage(line);
            else mc.gui.getChat().addPlayerMessage(line, null,
                    new GuiMessageTag(tag.rgb(), null, tag.text() == null ? null : toComponent(tag.text()), tag.logTag()));
        });
    }

    /** Smallest gap between table columns (px). From 12 px on, normal + bold spaces can make any width exactly. */
    private static final int TABLE_GAP = 12;

    /**
     * One message: {@code head}, then one line per row with its cells in columns (each column starts after the widest
     * cell before it + a gap, padded with spaces measured in the chat font), then {@code tail} (may be null). Column
     * {@code wrapColumn} (and the ones after it; -1 = none) goes on its own line below each row, starting under the
     * second column, when the row would not fit in the chat width.
     * Safe from any thread.
     */
    public static void postTable(ChatText head, List<List<ChatText>> rows, ChatText tail, int wrapColumn) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.gui == null) return;
            int cols = 0;
            for (List<ChatText> r : rows) cols = Math.max(cols, r.size());
            List<List<Component>> cells = new ArrayList<>();
            int[] max = new int[cols];
            for (List<ChatText> r : rows) {
                List<Component> line = new ArrayList<>();
                for (int c = 0; c < cols; c++) {
                    Component comp = c < r.size() && r.get(c) != null ? toComponent(r.get(c)) : Component.empty();
                    line.add(comp);
                    max[c] = Math.max(max[c], mc.font.width(comp));
                }
                cells.add(line);
            }
            int[] start = new int[cols];
            for (int c = 1; c < cols; c++) start[c] = start[c - 1] + max[c - 1] + (max[c - 1] > 0 ? TABLE_GAP : 0);
            boolean wrap = wrapColumn >= 1 && wrapColumn < cols && start[cols - 1] + max[cols - 1] > chatWidth(mc);
            MutableComponent out = Component.empty().append(toComponent(head));
            for (List<Component> line : cells) {
                out.append("\n");
                int x = 0;
                boolean wrapped = false;
                for (int c = 0; c < cols; c++) {
                    Component comp = line.get(c);
                    int w = mc.font.width(comp);
                    if (w == 0) continue;
                    if (wrap && c >= wrapColumn && !wrapped) {
                        out.append("\n");
                        x = 0;
                        wrapped = true;
                    }
                    int target = wrapped ? start[1] + start[c] - start[wrapColumn] : start[c];
                    out.append(pad(mc, target - x));
                    out.append(comp);
                    x = target + w;
                }
            }
            if (tail != null && !tail.isEmpty()) out.append("\n").append(toComponent(tail));
            ChatText.Tag tag = head.tag();
            if (tag == null) mc.gui.getChat().addClientSystemMessage(out);
            else mc.gui.getChat().addPlayerMessage(out, null,
                    new GuiMessageTag(tag.rgb(), null, tag.text() == null ? null : toComponent(tag.text()), tag.logTag()));
        });
    }

    /** Spaces as close to {@code px} wide as possible without going over: normal ones plus bold ones (1 px wider). */
    private static Component pad(Minecraft mc, int px) {
        if (px <= 0) return Component.empty();
        int s = Math.max(1, mc.font.width(" "));
        int b = Math.max(1, mc.font.width(Component.literal(" ").withStyle(Style.EMPTY.withBold(true))));
        int bestN = px / s, bestB = 0, bestW = bestN * s;
        if (b != s) {
            for (int nb = 1; nb <= s && nb * b <= px; nb++) {
                int nn = (px - nb * b) / s, w = nn * s + nb * b;
                if (w > bestW) {
                    bestW = w;
                    bestN = nn;
                    bestB = nb;
                }
            }
        }
        MutableComponent out = Component.literal(" ".repeat(bestN));
        if (bestB > 0) out.append(Component.literal(" ".repeat(bestB)).withStyle(Style.EMPTY.withBold(true)));
        return out;
    }

    /** Wrap width in unscaled chat pixels, at the current chat scale and width. */
    private static int chatWidth(Minecraft mc) {
        double scale = Math.max(0.01, mc.options.chatScale().get());
        return (int) Math.floor(net.minecraft.client.gui.components.ChatComponent.getWidth(
                mc.options.chatWidth().get()) / scale);
    }

    /** Line of strikethrough spaces filling the chat width, with a bright middle and dark ends. */
    private static Component divider(Minecraft mc, int[] stops) {
        Style strike = Style.EMPTY.withStrikethrough(true);
        int space = Math.max(1, mc.font.width(Component.literal(" ").withStyle(strike)));
        Component mid = Component.literal(" ✦ ").withStyle(Style.EMPTY.withBold(true).withColor(TextColor.fromRgb(stops[0])));
        int free = chatWidth(mc) - mc.font.width(mid) - space; // one space of slack so it never wraps
        int side = Math.max(3, free / 2 / space);
        MutableComponent out = Component.empty();
        for (int i = 0; i < side; i++) {
            double t = side <= 1 ? 1 : (double) i / (side - 1);
            out.append(Component.literal(" ").withStyle(strike.withColor(TextColor.fromRgb(
                    dev.telemetric.chat.ChatStyle.colorAt(stops, 1 - t)))));
        }
        out.append(mid);
        for (int i = 0; i < side; i++) {
            double t = side <= 1 ? 1 : (double) i / (side - 1);
            out.append(Component.literal(" ").withStyle(strike.withColor(TextColor.fromRgb(
                    dev.telemetric.chat.ChatStyle.colorAt(stops, t)))));
        }
        return out;
    }

    /** Pads {@code line} with leading spaces to centre it, using the width chat wraps at. */
    private static Component centered(Minecraft mc, Component line) {
        int free = chatWidth(mc) - mc.font.width(line);
        int space = Math.max(1, mc.font.width(" "));
        if (free <= space * 2) return line;
        return Component.empty().append(Component.literal(" ".repeat(free / 2 / space))).append(line);
    }

    static Component toComponent(ChatText text) {
        MutableComponent out = Component.empty();
        int shinyChars = 0; // shiny chars so far: the colour cycle carries on along the line
        for (ChatText.Span s : text.spans()) {
            Style style = Style.EMPTY;
            boolean shiny = (s.styles() & ChatText.SHINY) != 0 && s.sprite() == null;
            if (!shiny && s.rgb() >= 0) style = style.withColor(TextColor.fromRgb(s.rgb()));
            if ((s.styles() & ChatText.BOLD) != 0) style = style.withBold(true);
            if ((s.styles() & ChatText.UNDERLINED) != 0) style = style.withUnderlined(true);
            if (s.font() != null) {
                style = style.withFont(new FontDescription.Resource(Identifier.parse(s.font())));
            }
            if (s.hover() != null) style = style.withHoverEvent(new HoverEvent.ShowText(toComponent(s.hover())));
            if (s.url() != null && s.url().startsWith("https://")) {
                style = style.withClickEvent(new ClickEvent.OpenUrl(java.net.URI.create(s.url())));
            } else if (s.url() != null && s.url().startsWith("run:/")) {
                style = style.withClickEvent(new ClickEvent.RunCommand(s.url().substring(5)));
            } else if (s.suggest() != null) {
                style = style.withClickEvent(new ClickEvent.SuggestCommand(s.suggest()));
            }
            Identifier sprite = s.sprite() == null ? null : Identifier.tryParse(s.sprite());
            if (sprite != null) {
                out.append(Component.object(new AtlasSprite(AtlasSprite.DEFAULT_ATLAS, sprite), Component.literal(s.text()))
                        .withStyle(style));
            } else if (shiny) {
                // one component per character, each with its marker colour (see AnimatedTextAdapter)
                MutableComponent run = Component.empty().withStyle(style);
                String t = s.text();
                for (int c = 0; c < t.length(); ) {
                    int n = Character.charCount(t.codePointAt(c));
                    run.append(Component.literal(t.substring(c, c + n))
                            .withStyle(Style.EMPTY.withColor(AnimatedTextAdapter.shiny(shinyChars++))));
                    c += n;
                }
                out.append(run);
            } else {
                out.append(Component.literal(s.text()).withStyle(style));
            }
        }
        return out;
    }
}
