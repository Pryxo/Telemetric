package dev.telemetric.game;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import dev.telemetric.Telemetric;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lines at the bottom of Telos item tooltips (Item Prices). The item is found by its Telos type
 * ({@code custom_data.PublicBukkitValues."realm:item_type"}, {@code telos:weapon/sword/t1}); the {@link Source} turns it
 * into a {@link Block} of coloured lines. Also builds the item of the Settings window preview (a real Telos item from
 * {@code assets/telemetric/preview/price_item.json}), laid out with the same code. On Telos only.
 */
public final class PriceTooltipAdapter {

    /** A piece of a line in one colour (0xRRGGBB). */
    public record Run(String text, int rgb) {}

    public enum Separator { AUTO, ALWAYS, NEVER }

    /**
     * What goes under the tooltip.
     *
     * @param separator    {@link Separator#AUTO}: a divider unless one is already right above; a blank line above becomes
     *                     the divider. {@link Separator#ALWAYS}: always one. {@link Separator#NEVER}: none
     * @param blank        the divider is an empty line instead of a drawn one
     * @param separatorRgb divider colour, -1 = the colour of the item's own dividers (gray if it has none)
     * @param shorter      line index → shorter forms of that line (longest first): used when the line would make the
     *                     tooltip wider than the item's own lines (the first that fits, else the shortest)
     */
    public record Block(List<List<Run>> lines, Separator separator, boolean blank, int separatorRgb,
                        Map<Integer, List<List<Run>>> shorter) {
        public Block(List<List<Run>> lines, Separator separator, boolean blank, int separatorRgb) {
            this(lines, separator, blank, separatorRgb, Map.of());
        }
    }

    /** Lines for an item type ({@code telos:…}) and stack size; null or an empty block for none. */
    public interface Source {
        Block block(String itemType, int count);
    }

    private static final String THIN_LINE = "─";
    private static final int FALLBACK_SEPARATOR = 0x555555;
    /** Telos's 1 px negative space, between bar glyphs and title letters. */
    private static final String SPACE = "";
    /** Telos's short divider (3 + 1 + 3 glyphs, U+F801 between them as on real items), for items without their own. */
    private static final String TELOS_BAR = String.join("", ProfileItemAdapter.BAR_FILL, ProfileItemAdapter.BAR_FILL,
            ProfileItemAdapter.BAR_FILL, ProfileItemAdapter.BAR_MID, ProfileItemAdapter.BAR_FILL,
            ProfileItemAdapter.BAR_FILL, ProfileItemAdapter.BAR_FILL);

    private static volatile Source source;
    private static boolean registered;

    private PriceTooltipAdapter() {}

    /** Null turns the lines off. */
    public static synchronized void setSource(Source s) {
        source = s;
        if (registered || s == null) return;
        registered = true;
        ItemTooltipCallback.EVENT.register((stack, context, flag, lines) -> {
            Source src = source;
            if (src == null || lines.isEmpty() || !ServerGate.onTelos()) return;
            String type = itemType(stack);
            if (type != null) appendCached(lines, src.block(type, stack.getCount()));
        });
    }

    /** {@code realm:item_type} of a Telos item, or null. */
    private static String itemType(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null || data.isEmpty()) return null;
        ItemType last = lastType;
        if (last != null && last.data() == data) return last.type();
        CompoundTag bukkit = data.copyTag().getCompoundOrEmpty("PublicBukkitValues"); // copies the item's whole data
        String type = bukkit.getStringOr("realm:item_type", "");
        lastType = new ItemType(data, type.isEmpty() ? null : type);
        return type.isEmpty() ? null : type;
    }

    /** The type of the item asked for last (its data object never changes): a tooltip asks every frame. */
    private record ItemType(CustomData data, String type) {}

    private static volatile ItemType lastType;

    /** The tooltip laid out last: the lines and block that went in, and the lines that came out. */
    private record Laid(List<Component> in, Block block, List<Component> out, long at) {}

    private static volatile Laid lastLaid;
    /** The layout is redone at least this often (a resource pack can change the glyph widths). */
    private static final long LAID_MS = 500;

    /** {@link #append}, reusing the last layout while the same tooltip stays open (measuring it is slow). */
    private static void appendCached(List<Component> lines, Block b) {
        if (b == null || b.lines().isEmpty()) return;
        long now = System.currentTimeMillis();
        Laid l = lastLaid;
        if (l == null || now - l.at() >= LAID_MS || !l.block().equals(b) || !l.in().equals(lines)) {
            List<Component> in = copies(lines);
            append(lines, b);
            lastLaid = new Laid(in, b, copies(lines), now);
            return;
        }
        lines.clear();
        lines.addAll(copies(l.out()));
    }

    /** Copies, so another mod that edits a tooltip line never edits the kept ones. */
    private static List<Component> copies(List<Component> lines) {
        List<Component> out = new ArrayList<>(lines.size());
        for (Component c : lines) out.add(c.copy());
        return out;
    }

    /** Adds {@code b} under {@code lines} (the whole tooltip, name first). */
    private static void append(List<Component> lines, Block b) {
        if (b == null || b.lines().isEmpty()) return;
        Font font = Minecraft.getInstance().font;
        b = fitted(b, lines, font);
        int itemWidth = 0;
        for (Component c : lines) itemWidth = Math.max(itemWidth, font.width(c));
        // only our own lines: the item's name and lines can be far wider in px than they look (title font, F3+H lines)
        int width = 0;
        for (List<Run> l : b.lines()) width = Math.max(width, font.width(line(l)));

        if (b.separator() != Separator.NEVER) {
            String last = lines.getLast().getString().strip();
            boolean lastBlank = last.isEmpty() && lines.size() > 1;
            boolean lastBar = isBar(last);
            if (lastBlank) lines.removeLast();
            if (b.separator() == Separator.ALWAYS || !lastBar) lines.add(separator(lines, b, font, width));
        }
        for (List<Run> l : b.lines()) lines.add(line(l));
        int ours = 0;
        for (List<Run> l : b.lines()) ours = Math.max(ours, font.width(line(l)));
        if (ours > itemWidth) stretchBars(lines, font, ours);
    }

    /**
     * Our lines made the tooltip wider than the item: every Telos bar (glyph run with U+F801 between) is rebuilt to
     * about {@code width} px, middle glyph centred, keeping its style, so the dividers still span the tooltip.
     * A lone {@code 𖉃} (a different divider sprite) stays as it is.
     */
    private static void stretchBars(List<Component> lines, Font font, int width) {
        for (int i = 0; i < lines.size(); i++) {
            Component c = lines.get(i);
            String plain = c.getString().strip();
            if (!isBar(plain) || !plain.contains(ProfileItemAdapter.BAR_FILL)) continue;
            Style style = c.getStyle();
            TextColor color = colorOf(c);
            if (style.getColor() == null && color != null) style = style.withColor(color);
            style = style.withItalic(false);
            // measured with the line's own style (font): the most glyphs (odd) that stay within the width
            int n = 3;
            while (n < 999 && font.width(Component.literal(bar(n + 2)).withStyle(style)) <= width) n += 2;
            if (font.width(Component.literal(bar(n)).withStyle(style)) <= font.width(c)) continue; // never shrink
            lines.set(i, Component.literal(bar(n)).withStyle(style));
        }
    }

    /** {@code n} (odd) Telos bar glyphs with U+F801 between, the middle one centred. */
    private static String bar(int n) {
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < n; k++) {
            if (k > 0) sb.append(SPACE);
            sb.append(k == n / 2 ? ProfileItemAdapter.BAR_MID : ProfileItemAdapter.BAR_FILL);
        }
        return sb.toString();
    }

    /** {@code b} with each line that has shorter forms swapped for the longest one within the item's own tooltip width. */
    private static Block fitted(Block b, List<Component> lines, Font font) {
        if (b.shorter().isEmpty()) return b;
        int itemWidth = 0;
        for (Component c : lines) itemWidth = Math.max(itemWidth, font.width(c));
        List<List<Run>> out = new ArrayList<>(b.lines());
        for (Map.Entry<Integer, List<List<Run>>> e : b.shorter().entrySet()) {
            int i = e.getKey();
            List<List<Run>> forms = e.getValue();
            if (i < 0 || i >= out.size() || forms.isEmpty() || font.width(line(out.get(i))) <= itemWidth) continue;
            List<Run> pick = forms.getLast();
            for (List<Run> f : forms) {
                if (font.width(line(f)) <= itemWidth) {
                    pick = f;
                    break;
                }
            }
            out.set(i, pick);
        }
        return new Block(out, b.separator(), b.blank(), b.separatorRgb());
    }

    /**
     * A divider line: only Telos bar glyphs ({@code 𖉄𖉄𖉄𖉃𖉄𖉄𖉄}, sometimes a lone {@code 𖉃}) or thin lines. Telos puts
     * invisible spacing glyphs between the bar glyphs (U+F801, 1 px back; the U+F800–F8FF pack space range): ignored.
     */
    private static boolean isBar(String plain) {
        String rest = plain.replace(ProfileItemAdapter.BAR_FILL, "").replace(ProfileItemAdapter.BAR_MID, "")
                .replace(THIN_LINE, "");
        if (rest.length() == plain.length()) return false; // no bar glyph at all
        return rest.codePoints().allMatch(c -> c >= 0xF800 && c <= 0xF8FF || Character.isWhitespace(c));
    }

    /**
     * The divider above our lines: a copy of the item's own divider (same glyphs, so the same length and look; its
     * colour unless {@link Block#separatorRgb()} says otherwise). Items without one get a bar about {@code width} wide.
     */
    private static Component separator(List<Component> lines, Block b, Font font, int width) {
        if (b.blank()) return Component.empty();
        Component own = null;
        for (Component c : lines) {
            if (isBar(c.getString().strip())) {
                own = c;
                break;
            }
        }
        TextColor color;
        if (b.separatorRgb() >= 0) color = TextColor.fromRgb(b.separatorRgb() & 0xFFFFFF);
        else {
            TextColor ownColor = own == null ? null : colorOf(own);
            color = ownColor != null ? ownColor : TextColor.fromRgb(FALLBACK_SEPARATOR);
        }
        String text;
        if (own != null) text = own.getString().strip();
        else if (ServerGate.onTelos()) text = TELOS_BAR;
        else text = THIN_LINE.repeat(Math.max(3, Math.round(width / (float) Math.max(1, font.width(THIN_LINE)))));
        return Component.literal(text).withStyle(Style.EMPTY.withItalic(false).withColor(color));
    }

    /** The first colour used in a line, or null. */
    private static TextColor colorOf(Component c) {
        TextColor[] found = {null};
        c.visit((style, part) -> {
            if (style.getColor() != null && !part.isBlank()) {
                found[0] = style.getColor();
                return java.util.Optional.of(Boolean.TRUE);
            }
            return java.util.Optional.empty();
        }, Style.EMPTY);
        return found[0];
    }

    private static Component line(List<Run> runs) {
        MutableComponent out = Component.empty().withStyle(Style.EMPTY.withItalic(false));
        for (Run r : runs) {
            out.append(Component.literal(r.text()).withStyle(Style.EMPTY.withColor(TextColor.fromRgb(r.rgb() & 0xFFFFFF))));
        }
        return out;
    }

    // ---------------------------------------------------------------- Settings window preview

    /** The real item the preview shows (name and lore copied from the game), loaded once. */
    private record PreviewItem(String type, String model, String tooltipStyle, int rarityRgb, Component name,
                               List<Component> lore) {}

    private static final String PREVIEW_FILE = "/assets/telemetric/preview/price_item.json";
    private static volatile PreviewItem previewItem;
    private static volatile boolean previewLoaded;

    private static PreviewItem previewItem() {
        if (previewLoaded) return previewItem;
        synchronized (PriceTooltipAdapter.class) {
            if (previewLoaded) return previewItem;
            previewLoaded = true;
            try (InputStream in = PriceTooltipAdapter.class.getResourceAsStream(PREVIEW_FILE)) {
                if (in == null) throw new IllegalStateException("missing " + PREVIEW_FILE);
                JsonObject o = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                List<Component> lore = new ArrayList<>();
                for (JsonElement e : o.getAsJsonArray("lore")) lore.add(component(e));
                int rarity = TextColor.parseColor(o.get("rarityColor").getAsString()).result()
                        .map(TextColor::getValue).orElse(-1);
                previewItem = new PreviewItem(o.get("type").getAsString(), o.get("model").getAsString(),
                        o.get("tooltipStyle").getAsString(), rarity, component(o.get("name")), lore);
            } catch (Exception e) {
                Telemetric.LOGGER.warn("Item Prices preview item could not be loaded", e);
            }
            return previewItem;
        }
    }

    private static Component component(JsonElement json) {
        return ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
    }

    /** Telos type of the preview item ({@code telos:ability/cloak/ut-warlord}), for its prices; null if it failed to load. */
    public static String previewType() {
        PreviewItem p = previewItem();
        return p == null ? null : p.type();
    }

    /** Tooltip sprite set of the preview item ({@code telos:untiered/royal}). */
    public static String previewTooltipStyle() {
        PreviewItem p = previewItem();
        return p == null ? null : p.tooltipStyle();
    }

    /**
     * The Settings window preview: a real Telos item (name, stats and text as in game) with {@code prices} added exactly
     * like on any item. Null if the item failed to load.
     *
     * @param tooltipStyle tooltip sprite set ({@code telos:untiered/royal}), or null for the vanilla look
     * @param rarityRgb    colour for everything in the item's own rarity colour (name, dividers, bonus), -1 = keep
     * @param withLore     false: only the name above the prices
     * @param prices       null: no prices (Item Prices is off)
     */
    public static GameItem preview(String tooltipStyle, int rarityRgb, boolean withLore, Block prices) {
        PreviewItem p = previewItem();
        if (p == null) return null;
        int from = p.rarityRgb(), to = rarityRgb < 0 ? from : rarityRgb & 0xFFFFFF;
        List<Component> lines = new ArrayList<>();
        lines.add(recolor(p.name(), from, to));
        if (withLore) for (Component c : p.lore()) lines.add(recolor(c, from, to));
        TooltipAdapter.editPreview(lines); // Trait Details
        append(lines, prices);
        ItemStack stack = new ItemStack(Items.PAPER);
        TooltipAdapter.setPreviewStack(stack);
        Identifier model = Identifier.tryParse(p.model());
        if (model != null) stack.set(DataComponents.ITEM_MODEL, model);
        stack.set(DataComponents.CUSTOM_NAME, lines.getFirst());
        if (lines.size() > 1) stack.set(DataComponents.LORE, new ItemLore(List.copyOf(lines.subList(1, lines.size()))));
        Identifier style = tooltipStyle == null ? null : Identifier.tryParse(tooltipStyle);
        if (style != null) stack.set(DataComponents.TOOLTIP_STYLE, style);
        return new GameItem(stack);
    }

    /** {@code c} with every run in colour {@code from} switched to {@code to}. */
    private static Component recolor(Component c, int from, int to) {
        if (from == to || from < 0) return c;
        MutableComponent out = c.plainCopy();
        Style s = c.getStyle();
        if (s.getColor() != null && (s.getColor().getValue() & 0xFFFFFF) == from) s = s.withColor(TextColor.fromRgb(to));
        out.setStyle(s);
        for (Component sib : c.getSiblings()) out.append(recolor(sib, from, to));
        return out;
    }

    /** Text size of a preview item's tooltip in GUI pixels (width, height), without the frame. */
    public static int[] tooltipSize(GameItem item) {
        Font font = Minecraft.getInstance().font;
        ItemStack stack = item.stack();
        int w = font.width(stack.getHoverName()), n = 1;
        ItemLore lore = stack.get(DataComponents.LORE);
        if (lore != null) {
            for (Component c : lore.lines()) w = Math.max(w, font.width(c));
            n += lore.lines().size();
        }
        return new int[]{w, n * 10 + 2};
    }
}
