package dev.telemetric.command;

import dev.telemetric.chat.ChatStyle;
import dev.telemetric.chat.ChatText;
import dev.telemetric.data.LootTable;
import dev.telemetric.data.LootTable.BossLoot;
import dev.telemetric.data.LootTable.Drop;
import dev.telemetric.data.Names;
import dev.telemetric.data.TelosData;
import dev.telemetric.game.ChatAdapter;
import dev.telemetric.game.ClientCommandAdapter;
import dev.telemetric.hud.ShinyColors;
import dev.telemetric.module.impl.hud.PityCounterHud;
import dev.telemetric.tracking.LootTracker;
import dev.telemetric.tracking.PityScopes;
import dev.telemetric.tracking.TrackingStore;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * {@code /telemetric pity <boss|dungeon>} ({@code /tm pity …}): every pity drop of that boss (or of all bosses of
 * that dungeon) with its rarity icon, item picture, drop chance and your pity on the character you're playing, plus,
 * where shinies drop, the shiny's picture, chance and pity in the shiny colours. Same drop list as the Pity Counter HUD.
 */
final class PityCommand {

    private PityCommand() {}

    static void register(String root) {
        ClientCommandAdapter.own(root, "pity", r -> r.accept(
                "Usage: §6/tm pity <boss or dungeon>§7 (Tab lists them)."));
        ClientCommandAdapter.ownArg(root, "pity", "boss", PityCommand::names, PityCommand::show);
    }

    /** Every boss name and dungeon name with loot, sorted, for Tab completion. */
    private static Collection<String> names() {
        TreeSet<String> out = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (List<BossLoot> list : TelosData.LOOT.get().dungeons().values()) {
            for (BossLoot b : list) {
                if (!LootTable.UNKNOWN.equals(b.boss())) out.add(b.boss());
                if (!b.isRealm()) out.add(b.dungeon());
            }
        }
        return out;
    }

    private record Target(String title, List<BossLoot> bosses) {}

    /** A dungeon (all its bosses) or a boss by exact name, else the one name starting with it. Null if none/ambiguous. */
    private static Target resolve(String arg) {
        LootTable loot = TelosData.LOOT.get();
        String key = Names.key(arg);
        if (key.isEmpty()) return null;
        for (List<BossLoot> list : loot.dungeons().values()) {
            for (BossLoot b : list) {
                if (!b.isRealm() && Names.key(b.dungeon()).equals(key)) return new Target(b.dungeon(), loot.dungeon(b.dungeon()));
            }
        }
        List<BossLoot> bosses = loot.bossesByKey().get(key);
        if (bosses != null && !bosses.isEmpty()) {
            BossLoot first = bosses.getFirst();
            String where = first.isRealm() ? "" : " §8(" + first.dungeon() + ")";
            return new Target(first.boss() + where, bosses);
        }
        String match = null;
        for (String n : names()) {
            if (!Names.key(n).startsWith(key)) continue;
            if (match != null) return null;
            match = n;
        }
        return match == null ? null : resolve(match);
    }

    private static void show(String arg, Consumer<String> reply) {
        Target t = resolve(arg);
        if (t == null) {
            reply.accept("§f" + arg + " §7is not a boss or dungeon with loot (or matches several). Use Tab to see the list.");
            return;
        }
        List<Drop> drops = PityCounterHud.merged(t.bosses());
        if (drops.isEmpty()) {
            reply.accept("§f" + t.title() + " §7has no drops with pity.");
            return;
        }
        LootTable table = TelosData.LOOT.get();
        TrackingStore store = LootTracker.get().store();
        boolean shinies = LootTracker.shiniesDrop();
        ChatText head = ChatStyle.prefix().add("Pity §8- §f" + t.title() + " §8(§7"
                + PityScopes.label(store.pityScope(), store) + "§8)§7:", ChatStyle.TEXT).tag(ChatStyle.TAG);
        List<List<ChatText>> rows = new ArrayList<>(drops.size());
        for (Drop d : drops) {
            Drop shiny = shinies ? table.shinyOf(d) : null;
            rows.add(row(d, shiny == d ? null : shiny, store));
        }
        ChatText tail = ChatText.of().add("Chance per kill » pity" + (shinies ? " · " : ""), ChatText.DARK_GRAY);
        if (shinies) shiny(tail, "shiny", 0);
        tail.add(" · ** named mob · ^ puzzle", ChatText.DARK_GRAY);
        ChatAdapter.postTable(head, rows, tail, 3);
    }

    /**
     * The columns of one drop, lined up by {@link ChatAdapter#postTable}: {@code [rarity icon] [item] Name},
     * {@code 1%}, {@code » 52}, {@code [shiny item] 0.03% » 1994}. The name is in its rarity colour (hover = rarity),
     * the pity in yellow and the shiny part in the shiny colours (no shiny column without a shiny variant).
     */
    private static List<ChatText> row(Drop d, Drop shiny, TrackingStore store) {
        int rgb = PityCounterHud.rarityColor(d) & 0xFFFFFF;
        if (rgb == 0) rgb = ChatText.WHITE;
        ChatText name = ChatText.of();
        String glyph = PityCounterHud.rarityGlyph(d);
        if (!glyph.isEmpty()) name.glyph(glyph, null).add(" ", ChatText.WHITE);
        if (!d.model().isEmpty()) name.sprite(d.model(), "").add(" ", ChatText.WHITE);
        String mark = d.isMobDrop() ? PityCounterHud.MOB_MARK : d.isPuzzleDrop() ? PityCounterHud.PUZZLE_MARK : "";
        name.add(d.name(), rgb).hover(ChatText.of().add(PityCounterHud.groupLabel(d), rgb));
        if (!mark.isEmpty()) name.add(mark, ChatText.DARK_GRAY);
        ChatText chance = ChatText.of();
        if (d.chance() > 0) chance.add(percent(d.chance()), ChatText.GRAY);
        ChatText pity = ChatText.of().add("» ", ChatText.DARK_GRAY)
                .add(Integer.toString(store.pity(d.key())), ChatText.YELLOW);
        List<ChatText> out = new ArrayList<>(List.of(name, chance, pity));
        if (shiny == null) return out;
        ChatText s = ChatText.of();
        if (!shiny.model().isEmpty()) s.sprite(shiny.model(), "").add(" ", ChatText.WHITE);
        if (shiny.chance() > 0) shiny(s, percent(shiny.chance()) + " ", 0);
        s.add("» ", ChatText.DARK_GRAY);
        shiny(s, Integer.toString(store.pity(shiny.key())), ChatText.BOLD);
        out.add(s);
        return out;
    }

    /** Appends {@code text} in the shiny colours (animated while UI Tweaks → Chat Colors is on), like the drop line. */
    private static void shiny(ChatText out, String text, int styles) {
        out.add(text, ShinyColors.START, styles | ChatText.SHINY);
    }

    /** {@code 1%} / {@code 0.033%}, 2–3 significant digits like the Pity Counter. */
    private static String percent(double p) {
        if (p <= 0) return "0%";
        if (p >= 99.95) return p >= 100 ? "100%" : ">99.9%";
        BigDecimal v = BigDecimal.valueOf(p).round(new MathContext(p >= 1 ? 3 : 2, RoundingMode.HALF_UP));
        return v.stripTrailingZeros().toPlainString() + "%";
    }
}
