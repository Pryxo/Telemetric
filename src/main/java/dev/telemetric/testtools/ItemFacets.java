package dev.telemetric.testtools;

import dev.telemetric.profile.ProfileItems;

import java.util.List;
import java.util.Locale;

/**
 * Item Explorer filters for one {@code /realm item list} id: armour slot, class, tier and shiny. Class and tier come
 * from the Telos item definitions ({@link ProfileItems}); without them the tier is guessed from the id
 * ({@code ut-…} = untiered, {@code t1…t8} = tiered) and the class is unknown.
 */
public final class ItemFacets {

    /** Telos classes in the order of the class filter. */
    public static final List<String> CLASSES = List.of("KNIGHT", "SAMURAI", "ASSASSIN", "HUNTRESS", "NECROMANCER", "ARCANIST");
    /** Tier filter values: any untiered item, tiered items, then each untiered kind. */
    public static final List<String> TIERS = List.of("UNTIERED", "TIERED", "ROYAL", "BLOODSHOT", "GILDED", "IRRADIATED",
            "VOIDBOUND", "UNHOLY");
    /** Armour slots ({@code armour/<weight>/<slot>/…}). */
    public static final List<String> SLOTS = List.of("helmet", "chestplate", "leggings", "boots");

    private ItemFacets() {}

    /** The definition key: the id's path, without a {@code -shiny} suffix when only the normal item is defined. */
    private static String key(String id) {
        String path = RealmCatalog.path(id);
        if (!ProfileItems.known(path) && path.endsWith("-shiny")) return path.substring(0, path.length() - 6);
        return path;
    }

    /** {@code helmet} / {@code chestplate} / {@code leggings} / {@code boots} for armour, else "". */
    public static String armourSlot(String id) {
        String[] parts = RealmCatalog.path(id).split("/");
        return parts.length >= 4 && parts[0].equals("armour") ? parts[2] : "";
    }

    /** Classes allowed to use it (upper case), empty if none / unknown. */
    public static List<String> classes(String id) {
        return ProfileItems.classes(key(id));
    }

    /** {@code TIERED}, the untiered kind ({@code ROYAL}, …), {@code UNTIERED} (kind unknown) or "" (no tier). */
    public static String tier(String id) {
        String kind = ProfileItems.tierKind(key(id)).toUpperCase(Locale.ROOT);
        if (!kind.isEmpty()) return kind;
        String path = RealmCatalog.path(id);
        String last = path.substring(path.lastIndexOf('/') + 1);
        if (last.startsWith("ut-")) return "UNTIERED";
        if (last.matches("t\\d+")) return "TIERED";
        return "";
    }

    public static boolean shiny(String id) {
        return RealmCatalog.path(id).endsWith("-shiny");
    }

    /** True if {@code id} passes the tier filter {@code want} (one of {@link #TIERS}). */
    public static boolean tierMatches(String id, String want) {
        String t = tier(id);
        if (want.equals("UNTIERED")) return !t.isEmpty() && !t.equals("TIERED");
        return t.equals(want);
    }
}
