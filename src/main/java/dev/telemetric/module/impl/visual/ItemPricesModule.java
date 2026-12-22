package dev.telemetric.module.impl.visual;

import dev.telemetric.api.MarketPrices;
import dev.telemetric.api.MarketPrices.Range;
import dev.telemetric.api.MarketPrices.Stats;
import dev.telemetric.data.TelosData;
import dev.telemetric.game.GameItem;
import dev.telemetric.game.PriceTooltipAdapter;
import dev.telemetric.game.PriceTooltipAdapter.Block;
import dev.telemetric.game.PriceTooltipAdapter.Run;
import dev.telemetric.game.PriceTooltipAdapter.Separator;
import dev.telemetric.game.ServerGate;
import dev.telemetric.game.TelosCharacter;
import dev.telemetric.input.InputUtil;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorSetting;
import dev.telemetric.setting.impl.GroupSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.MultiChoiceSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.setting.impl.TextSetting;
import dev.telemetric.ui.clickgui.window.SettingsPreview;
import dev.telemetric.ui.clickgui.window.TooltipPreview;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;

/**
 * Auction prices at the bottom of Telos item tooltips, from our server's bulk price list ({@link MarketPrices}: one
 * request, kept 1 h, asked again when the Settings window closes). The economy follows your character (seasonal or
 * normal) unless set by hand; "Both" shows the two. The Settings window previews the lines on a real item
 * (Cloak of the Warlord, see {@link PriceTooltipAdapter#preview}).
 */
public final class ItemPricesModule extends Module {

    private static final String AUTO = "Auto", NORMAL = "Normal", SEASONAL = "Seasonal", BOTH = "Both";
    private static final String MEDIAN = "Median", AVERAGE = "Average", LOWEST = "Lowest", HIGHEST = "Highest",
            LAST = "Last Sale", SALES = "Sales";
    private static final List<String> VALUES = List.of(MEDIAN, AVERAGE, LOWEST, HIGHEST, LAST, SALES);
    private static final String ALWAYS = "Always", HOLD_SHIFT = "Hold Shift", COMPACT = "Compact (Shift: All)";
    private static final String OWN = "Item's Own", NO_RARITY = "None";
    /** Telos auction tax on the normal economy: the buyer pays the listing price plus this. */
    private static final double TAX = 0.10;

    // ---------------------------------------------------------------- General
    private final ModeSetting economy = add(new ModeSetting("Economy",
            "Whose prices: Auto follows your character (seasonal or normal), Both shows the two",
            AUTO, AUTO, NORMAL, SEASONAL, BOTH));
    private final ModeSetting range = add(new ModeSetting("Time Range", "Which sales the numbers are made of",
            Range.D30.label, rangeLabels()));
    private final MultiChoiceSetting values = add(new MultiChoiceSetting("Values", "Which numbers to show",
            () -> VALUES, java.util.Set.of(MEDIAN, LOWEST, HIGHEST, SALES)));
    private final ModeSetting show = add(new ModeSetting("Show", "When the prices appear in tooltips",
            ALWAYS, ALWAYS, HOLD_SHIFT, COMPACT));
    private final BooleanSetting ironman = add(new BooleanSetting("Show on Ironman",
            "Show normal prices on hardcore and group characters too (they can't use the auction house)", true));

    // ---------------------------------------------------------------- Format
    private final GroupSetting format = add(new GroupSetting("Format", "How the numbers and lines look"));
    private final ModeSetting numbers = add(format.child(new ModeSetting("Numbers", "1.2M or 1,200,000",
            "Short", "Short", "Full")));
    private final NumberSetting decimals = add(format.child(new NumberSetting("Decimals",
            "Digits after the point in short numbers", 1, 0, 3, 1).visibleWhen(() -> numbers.is("Short"))));
    private final TextSetting suffix = add(format.child(new TextSetting("Suffix",
            "Text after every price (e.g. \" coins\")", "", 16)));
    private final BooleanSetting header = add(format.child(new BooleanSetting("Header",
            "A title line above the prices (economy and time range)", true)));
    private final ModeSetting bothLayout = add(format.child(new ModeSetting("Both Layout",
            "With Economy = Both: one block per economy, or both prices on one line",
            "Side by Side", "Side by Side", "Blocks").visibleWhen(() -> economy.is(BOTH))));
    private final BooleanSetting saleAge = add(format.child(new BooleanSetting("Last Sale Age",
            "How long ago the last sale was (\"3d ago\")", true)));
    private final BooleanSetting tax = add(format.child(new BooleanSetting("Include Tax",
            "Add the 10% auction tax to normal prices (what a buyer pays). Seasonal has no tax", false)));
    private final BooleanSetting stack = add(format.child(new BooleanSetting("Multiply by Stack",
            "Prices for the whole stack instead of one item", false)));
    private final BooleanSetting noSales = add(format.child(new BooleanSetting("Show No Sales",
            "A line saying so when the item had no sales, instead of nothing", true)));

    // ---------------------------------------------------------------- Colors
    private final GroupSetting colors = add(new GroupSetting("Colors", "Text colours of the price lines"));
    private final ColorSetting headerColor = add(colors.child(new ColorSetting("Header Color", "Title line",
            0xFFFFAA00, false).solidOnly()));
    private final ColorSetting labelColor = add(colors.child(new ColorSetting("Label Color", "\"Median:\", \"Lowest:\", …",
            0xFFAAAAAA, false).solidOnly()));
    private final ColorSetting valueColor = add(colors.child(new ColorSetting("Value Color", "Normal prices",
            0xFFFFFF55, false).solidOnly()));
    private final ColorSetting seasonalColor = add(colors.child(new ColorSetting("Seasonal Color", "Seasonal prices",
            0xFF55FFFF, false).solidOnly()));
    private final ColorSetting mutedColor = add(colors.child(new ColorSetting("Detail Color",
            "Sale counts, ages, dividers between values and \"no sales\"", 0xFF777777, false).solidOnly()));

    // ---------------------------------------------------------------- Separator
    private final GroupSetting separatorGroup = add(new GroupSetting("Separator", "The divider above the prices"));
    private final ModeSetting separator = add(separatorGroup.child(new ModeSetting("Separator Mode",
            "Auto: a divider unless the item already ends with one (a blank line there becomes the divider)",
            "Auto", "Auto", "Always", "Never")));
    private final ModeSetting separatorStyle = add(separatorGroup.child(new ModeSetting("Separator Style",
            "A drawn line like Telos's own dividers, or an empty line", "Line", "Line", "Blank")
            .visibleWhen(() -> !separator.is("Never"))));
    private final BooleanSetting matchItem = add(separatorGroup.child(new BooleanSetting("Match Item",
            "Same colour as the item's own dividers", true)
            .visibleWhen(() -> !separator.is("Never") && separatorStyle.is("Line"))));
    private final ColorSetting separatorColor = add(separatorGroup.child(new ColorSetting("Separator Color", "Divider colour",
            0xFF555555, false).solidOnly()
            .visibleWhen(() -> !separator.is("Never") && separatorStyle.is("Line") && !matchItem.get())));

    // ---------------------------------------------------------------- Preview
    private final GroupSetting previewGroup = add(new GroupSetting("Preview", "The tooltip on the right"));
    private final ModeSetting previewRarity = add(previewGroup.child(new ModeSetting("Rarity",
            "Rarity of the preview item (Item's Own: as it is in game)", OWN, ItemPricesModule::rarityOptions)));
    private final BooleanSetting previewLore = add(previewGroup.child(new BooleanSetting("Item Text",
            "The item's stats and text on the preview (off: only its name above the prices)", true)));

    /** Economy of your character when it was last seen in the Tab list ({@link #NORMAL} until then). */
    private volatile String detected = NORMAL;
    private volatile boolean onIronman;
    private int tick;

    public ItemPricesModule() {
        super("Item Prices", "Auction prices at the bottom of item tooltips", Category.INVENTORY);
        syncOn(() -> PriceTooltipAdapter.setSource(isEnabled() ? this::block : null));
    }

    @Override
    public void onTick() {
        if (++tick % 20 == 0 && ServerGate.onTelos()) {
            TelosCharacter ch = TelosCharacter.current().orElse(null);
            if (ch != null && !ch.mode().isEmpty()) {
                onIronman = ch.mode().equals("hardcore") || ch.mode().equals("group");
                detected = ch.mode().equals("seasonal") ? SEASONAL : NORMAL;
            }
        }
        MarketPrices.refreshIfDue(currentRange());
    }

    @Override
    public void onSettingsClosed() {
        if (isEnabled()) MarketPrices.refresh(currentRange());
    }

    @Override
    public SettingsPreview createPreview() {
        if (isEnabled()) MarketPrices.refreshIfDue(currentRange());
        return new TooltipPreview(this::previewItem, this::previewHint, null);
    }

    // ---------------------------------------------------------------- lines

    private Range currentRange() {
        for (Range r : Range.values()) if (range.is(r.label)) return r;
        return Range.D30;
    }

    /** The economies to show right now: normal, seasonal or both (in that order). */
    private List<String> economies() {
        if (economy.is(BOTH)) return List.of(NORMAL, SEASONAL);
        if (economy.is(NORMAL) || economy.is(SEASONAL)) return List.of(economy.get());
        if (onIronman && !ironman.get()) return List.of();
        return List.of(detected);
    }

    private Block block(String itemType, int count) {
        if (show.is(HOLD_SHIFT) && !InputUtil.isShiftDown()) return null;
        return lines(MarketPrices.get(itemType), count, false);
    }

    /** The price block of one item; {@code sample} marks the preview's made-up numbers (always shown in full). */
    private Block lines(MarketPrices.Entry entry, int count, boolean sample) {
        List<String> ecos = economies();
        if (ecos.isEmpty() || entry == null && !noSales.get()) return null;
        boolean compact = !sample && show.is(COMPACT) && !InputUtil.isShiftDown();
        List<String> shown = new ArrayList<>();
        for (String v : VALUES) if (values.contains(v)) shown.add(v);
        if (shown.isEmpty()) return null;
        if (compact) shown = List.of(shown.getFirst());
        int mult = stack.get() && count > 1 ? count : 1;
        String rangeLabel = currentRange().label;

        List<List<Run>> out = new ArrayList<>();
        boolean sideBySide = ecos.size() == 2 && bothLayout.is("Side by Side");
        if (sideBySide) {
            Stats n = entry == null ? null : entry.normal(), s = entry == null ? null : entry.seasonal();
            if (!hasSales(n) && !hasSales(s)) return noSalesBlock(rangeLabel);
            if (header.get() && !compact) {
                out.add(List.of(new Run("Market Price", rgb(headerColor)), new Run(" · " + rangeLabel + " (", rgb(mutedColor)),
                        new Run(NORMAL, rgb(valueColor)), new Run(" / ", rgb(mutedColor)),
                        new Run(SEASONAL, rgb(seasonalColor)), new Run(")", rgb(mutedColor))));
            }
            for (String v : shown) {
                List<Run> line = new ArrayList<>();
                line.add(new Run(v + ": ", rgb(labelColor)));
                value(line, v, n, false, mult, rgb(valueColor));
                line.add(new Run(" / ", rgb(mutedColor)));
                value(line, v, s, true, mult, rgb(seasonalColor));
                out.add(line);
            }
        } else {
            for (String eco : ecos) {
                boolean seasonal = eco.equals(SEASONAL);
                Stats st = entry == null ? null : seasonal ? entry.seasonal() : entry.normal();
                String title = (ecos.size() == 2 || economy.is(AUTO) && seasonal ? eco + " " : "") + "Market Price";
                if (!hasSales(st)) {
                    if (!noSales.get()) continue;
                    out.add(List.of(new Run(ecos.size() == 2 ? eco + ": " : "", rgb(headerColor)),
                            new Run("No sales in " + rangeLabel.toLowerCase(Locale.ROOT), rgb(mutedColor))));
                    continue;
                }
                if (header.get() && !compact) {
                    out.add(List.of(new Run(title, rgb(headerColor)), new Run(" · " + rangeLabel, rgb(mutedColor))));
                }
                int color = seasonal ? rgb(seasonalColor) : rgb(valueColor);
                for (String v : shown) {
                    List<Run> line = new ArrayList<>();
                    line.add(new Run(v + ": ", rgb(labelColor)));
                    value(line, v, st, seasonal, mult, color);
                    out.add(line);
                }
            }
        }
        if (out.isEmpty()) return null;
        if (compact) {
            List<Run> last = new ArrayList<>(out.getLast());
            last.add(new Run(" (Shift)", rgb(mutedColor)));
            out.set(out.size() - 1, last);
        }
        return block(out);
    }

    /**
     * Shorter forms of a header line, longest first, for tooltips narrower than it (the tooltip then keeps the item's
     * own width): "Market" for "Market Price", then without the range.
     */
    private static List<List<Run>> shorterHeaders(List<Run> l) {
        List<Run> noPrice = new ArrayList<>(l.size());
        for (Run r : l) noPrice.add(r.text().endsWith(HEADER) ? new Run(r.text().replace(HEADER, HEADER_SHORT), r.rgb()) : r);
        return List.of(noPrice, List.of(noPrice.getFirst()));
    }

    private static final String HEADER = "Market Price", HEADER_SHORT = "Market";

    private static boolean isHeader(List<Run> l) {
        return !l.isEmpty() && l.getFirst().text().endsWith(HEADER);
    }

    private Block noSalesBlock(String rangeLabel) {
        if (!noSales.get()) return null;
        List<List<Run>> out = new ArrayList<>();
        out.add(List.of(new Run("No sales in " + rangeLabel.toLowerCase(Locale.ROOT), rgb(mutedColor))));
        return block(out);
    }

    private Block block(List<List<Run>> lines) {
        List<List<Run>> frozen = new ArrayList<>(lines.size());
        Map<Integer, List<List<Run>>> shorter = new HashMap<>();
        for (List<Run> l : lines) {
            if (isHeader(l)) shorter.put(frozen.size(), shorterHeaders(l));
            frozen.add(List.copyOf(l));
        }
        Separator sep = separator.is("Always") ? Separator.ALWAYS : separator.is("Never") ? Separator.NEVER : Separator.AUTO;
        return new Block(frozen, sep, separatorStyle.is("Blank"), matchItem.get() ? -1 : rgb(separatorColor), shorter);
    }

    private static boolean hasSales(Stats s) {
        return s != null && (s.sales() > 0 || s.lastPrice() >= 0);
    }

    /** Adds the runs of one value ({@code —} when missing). */
    private void value(List<Run> line, String which, Stats st, boolean seasonal, int mult, int color) {
        int muted = rgb(mutedColor);
        if (st == null) {
            line.add(new Run("—", muted));
            return;
        }
        if (which.equals(SALES)) {
            line.add(new Run(String.format(Locale.ROOT, "%,d", st.sales()), color));
            return;
        }
        long v = switch (which) {
            case MEDIAN -> st.median();
            case AVERAGE -> st.avg();
            case LOWEST -> st.lowest();
            case HIGHEST -> st.highest();
            case LAST -> st.lastPrice();
            default -> -1;
        };
        if (v < 0) {
            line.add(new Run("—", muted));
            return;
        }
        double price = v * (double) mult * (tax.get() && !seasonal ? 1 + TAX : 1);
        line.add(new Run(format(price) + suffix.get(), color));
        if (which.equals(LAST) && saleAge.get() && st.lastAt() > 0) {
            line.add(new Run(" (" + ago(System.currentTimeMillis() - st.lastAt()) + ")", muted));
        }
    }

    private String format(double v) {
        if (numbers.is("Full")) return String.format(Locale.ROOT, "%,d", Math.round(v));
        String[] units = {"", "k", "M", "B", "T"};
        int u = 0;
        double x = v;
        while (Math.abs(x) >= 1000 && u < units.length - 1) {
            x /= 1000;
            u++;
        }
        if (u == 0) return Long.toString(Math.round(v));
        int d = decimals.get().intValue();
        String s = String.format(Locale.ROOT, "%." + d + "f", x);
        if (d > 0 && s.contains(".")) s = s.replaceAll("0+$", "").replaceAll("\\.$", "");
        return s + units[u];
    }

    private static String ago(long ms) {
        long m = Math.max(0, ms) / 60_000;
        if (m < 60) return m + "m ago";
        long h = m / 60;
        if (h < 48) return h + "h ago";
        return (h / 24) + "d ago";
    }

    private static int rgb(ColorSetting c) {
        return c.solid() & 0xFFFFFF;
    }

    private static String[] rangeLabels() {
        Range[] r = Range.values();
        String[] out = new String[r.length];
        for (int i = 0; i < r.length; i++) out[i] = r[i].label;
        return out;
    }

    // ---------------------------------------------------------------- preview

    private static List<String> rarityOptions() {
        List<String> out = new ArrayList<>();
        out.add(OWN);
        out.addAll(TelosData.RARITIES.get().labels());
        out.add(NO_RARITY);
        return out;
    }

    /** The prices of the preview item if it sold in the shown economies, else null (then sample numbers are shown). */
    private MarketPrices.Entry previewEntry() {
        String type = PriceTooltipAdapter.previewType();
        MarketPrices.Entry e = type == null ? null : MarketPrices.get(type);
        if (e == null) return null;
        List<String> ecos = economies();
        boolean any = ecos.contains(NORMAL) && hasSales(e.normal()) || ecos.contains(SEASONAL) && hasSales(e.seasonal());
        return any ? e : null;
    }

    private GameItem previewItem() {
        MarketPrices.Entry entry = previewEntry();
        boolean sample = entry == null;
        if (sample) {
            long now = System.currentTimeMillis();
            entry = new MarketPrices.Entry(new Stats(124_500, now - 3 * 3_600_000L, 18, 168_000, 92_000, 121_300, 118_750),
                    new Stats(41_200, now - 26 * 3_600_000L, 7, 55_000, 30_500, 42_800, 40_000));
        }
        String style;
        int rarityRgb;
        if (previewRarity.is(OWN)) {
            style = PriceTooltipAdapter.previewTooltipStyle();
            rarityRgb = -1;
        } else {
            TelosData.Rarity rarity = previewRarity();
            rarityRgb = rarity != null ? rarity.rgb() : 0xFFFFFF;
            style = rarity == null ? null : rarity.key().equals("shiny") ? "telos:shiny" : "telos:untiered/" + rarity.key();
        }
        if (!ServerGate.onTelos()) style = null; // the sprites come from the Telos pack
        Block prices = isEnabled() ? lines(entry, 1, sample) : null;
        if (prices == null && isEnabled()) prices = new Block(List.of(List.of(new Run("(nothing to show with these settings)", rgb(mutedColor)))),
                Separator.AUTO, false, -1);
        return PriceTooltipAdapter.preview(style, rarityRgb, previewLore.get(), prices);
    }

    private String previewHint() {
        if (!isEnabled()) return "Item Prices is off";
        if (MarketPrices.snapshot() == null && MarketPrices.isLoading()) return "Loading prices…";
        return previewEntry() != null ? "Real prices of this item" : "Sample prices";
    }

    private TelosData.Rarity previewRarity() {
        for (TelosData.Rarity r : TelosData.RARITIES.get().byKey().values()) if (previewRarity.is(r.label())) return r;
        return null;
    }
}
