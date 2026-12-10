package dev.telemetric.testtools;

import dev.telemetric.chat.ChatBus;
import dev.telemetric.chat.ChatPattern;
import dev.telemetric.game.PlayerAdapter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Every item and trait the server knows, read from {@code /realm item list} and {@code /realm item trait list}
 * (sent in the background, their answers kept out of the chat). Nothing else feeds the Item Explorer / Trait Editor.
 * <p>
 * Answers look like {@code Items (1055): telos:weapon/sword/t8, telos:pet/paws, …} and
 * {@code Traits (445): telos:armour/slot1/health1 (lvl 0, slot 0), …} (one system message each).
 */
public final class RealmCatalog {

    /** One trait: {@code id} like {@code telos:weapon/slot3/starfall3}, {@code level} 0-4, {@code slot} 0-2. */
    public record Trait(String id, String group, String base, int level, int slot) {
        /** Display name: {@code soul_leach} → {@code Soul Leach}, {@code negative_health} → {@code −Health}. */
        public String name() {
            return RealmCatalog.pretty(base);
        }

        /** The item kind this trait is for ({@code weapon}, {@code armour}, {@code ability}, or {@code global} = all). */
        public String kind() {
            int colon = group.indexOf(':'), slash = group.indexOf('/');
            return group.substring(colon + 1, slash < 0 ? group.length() : slash);
        }
    }

    /** How long after we sent a list command we count it as loading (and don't ask again). */
    private static final long HIDE_MS = 15_000;
    private static final Pattern TRAIT = Pattern.compile("(telos:[a-z0-9_/.-]+?)(\\d+) \\(lvl (\\d+), slot (\\d+)\\)");

    private static final ChatPattern ITEMS = ChatPattern.builder("realm item list",
            "Items \\((?<n>\\d+)\\): (?<list>[a-z0-9_:/., -]*+)").anyRuns().build();
    private static final ChatPattern TRAITS = ChatPattern.builder("realm trait list",
            "Traits \\((?<n>\\d+)\\): (?<list>[a-z0-9_:/.,() -]*+)").anyRuns().build();

    private static volatile List<String> items = List.of();
    private static volatile List<Trait> traits = List.of();
    private static volatile int version;
    private static long itemsAskedAt, traitsAskedAt;
    private static boolean registered;

    private RealmCatalog() {}

    /** Subscribes to the two answers (once). */
    public static synchronized void register() {
        if (registered) return;
        registered = true;
        ChatBus.on(ITEMS, m -> {
            List<String> out = new ArrayList<>();
            for (String s : m.group("list").split(",")) {
                String id = s.strip();
                if (!id.isEmpty()) out.add(id);
            }
            Collections.sort(out);
            items = List.copyOf(out);
            itemsAskedAt = 0;
            version++;
            ItemViewed.onList();
        });
        ChatBus.on(TRAITS, m -> {
            List<Trait> out = new ArrayList<>();
            Matcher t = TRAIT.matcher(m.group("list"));
            while (t.find()) {
                String full = t.group(1);
                int cut = full.lastIndexOf('/');
                out.add(new Trait(full + t.group(2), full.substring(0, cut), full.substring(cut + 1),
                        Integer.parseInt(t.group(3)), Integer.parseInt(t.group(4))));
            }
            traits = List.copyOf(out);
            traitsAskedAt = 0;
            version++;
        });
        // the lists are thousands of characters: never shown in chat, not even All Chat (replace = dropped
        // everywhere, no line of ours instead); the listeners above still get them
        ChatBus.replace(ITEMS, m -> true);
        ChatBus.replace(TRAITS, m -> true);
        TraitApplier.register();
    }

    /** Asks the server for both lists (answers hidden). */
    public static void refresh() {
        long now = System.currentTimeMillis();
        itemsAskedAt = now;
        traitsAskedAt = now;
        PlayerAdapter.sendCommand("realm item list");
        PlayerAdapter.sendCommand("realm item trait list");
    }

    /** Asks for whatever hasn't been loaded yet and isn't on its way. */
    public static void ensureLoaded() {
        long now = System.currentTimeMillis();
        if (items.isEmpty() && now - itemsAskedAt > HIDE_MS) {
            itemsAskedAt = now;
            PlayerAdapter.sendCommand("realm item list");
        }
        if (traits.isEmpty() && now - traitsAskedAt > HIDE_MS) {
            traitsAskedAt = now;
            PlayerAdapter.sendCommand("realm item trait list");
        }
    }

    public static boolean loading() {
        long now = System.currentTimeMillis();
        return now - itemsAskedAt < HIDE_MS || now - traitsAskedAt < HIDE_MS;
    }

    /** Item ids ({@code telos:weapon/sword/t8}), sorted. */
    public static List<String> items() {
        return items;
    }

    public static List<Trait> traits() {
        return traits;
    }

    /** Bumped whenever a list arrives. */
    public static int version() {
        return version;
    }

    /** Items grouped by their first path part ({@code weapon}, {@code pet}, …), groups by size. */
    public static Map<String, List<String>> groups() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String id : items) out.computeIfAbsent(group(id), k -> new ArrayList<>()).add(id);
        List<Map.Entry<String, List<String>>> sorted = new ArrayList<>(out.entrySet());
        sorted.sort((a, b) -> b.getValue().size() - a.getValue().size());
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (var e : sorted) result.put(e.getKey(), e.getValue());
        return result;
    }

    /**
     * The items of {@code group} by their second path part ({@code weapon} → {@code bow}, {@code sword}, …;
     * {@code armour} → {@code heavy}, {@code light}, …), largest first. Empty when the group has no deeper ids
     * ({@code pet/paws}); ids with only two parts stay in the group alone.
     */
    public static Map<String, List<String>> subgroups(String group) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String id : items) {
            String[] parts = path(id).split("/");
            if (parts.length < 3 || !parts[0].equals(group)) continue;
            out.computeIfAbsent(parts[0] + "/" + parts[1], k -> new ArrayList<>()).add(id);
        }
        List<Map.Entry<String, List<String>>> sorted = new ArrayList<>(out.entrySet());
        sorted.sort((a, b) -> b.getValue().size() != a.getValue().size() ? b.getValue().size() - a.getValue().size()
                : a.getKey().compareTo(b.getKey()));
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (var e : sorted) result.put(e.getKey(), e.getValue());
        return result;
    }

    /** {@code telos:weapon/sword/t8} → {@code weapon}. */
    public static String group(String id) {
        String path = path(id);
        int slash = path.indexOf('/');
        return slash < 0 ? path : path.substring(0, slash);
    }

    /** {@code telos:weapon/sword/t8} → {@code weapon/sword/t8}. */
    public static String path(String id) {
        int colon = id.indexOf(':');
        return colon < 0 ? id : id.substring(colon + 1);
    }

    /** The traits that fit {@code slot} (0-2) of an item of {@code kind} ({@code weapon} / {@code armour} / {@code ability}). */
    public static List<Trait> traitsFor(String kind, int slot) {
        return traitsFor(kind, slot, false, false);
    }

    /** Like {@link #traitsFor(String, int)}; {@code anyKind} / {@code anySlot} drop that check (Trait Editor rules). */
    public static List<Trait> traitsFor(String kind, int slot, boolean anyKind, boolean anySlot) {
        List<Trait> out = new ArrayList<>();
        for (Trait t : traits) {
            if (!anySlot && t.slot() != slot) continue;
            String k = t.kind();
            if (anyKind || k.equals(kind) || k.equals("global")) out.add(t);
        }
        return out;
    }

    /** The trait with this id ({@code telos:} optional), or null. */
    public static Trait trait(String id) {
        if (id == null) return null;
        String full = id.startsWith("telos:") ? id : "telos:" + id;
        for (Trait t : traits) if (t.id().equals(full)) return t;
        return null;
    }

    /** {@code soul_leach} → {@code Soul Leach}; {@code negative_} becomes a leading minus. */
    public static String pretty(String base) {
        boolean negative = base.startsWith("negative_");
        String s = negative ? base.substring("negative_".length()) : base;
        StringBuilder sb = new StringBuilder(s.length() + 1);
        if (negative) sb.append('−');
        boolean up = true;
        for (char c : s.toCharArray()) {
            if (c == '_' || c == '-') {
                sb.append(' ');
                up = true;
            } else {
                sb.append(up ? Character.toUpperCase(c) : c);
                up = false;
            }
        }
        return sb.toString();
    }

    /** A short readable name of an item id when there's no definition: {@code weapon/sword/ut-onyx-shiny} → {@code Onyx (Shiny)}. */
    public static String fallbackName(String id) {
        String last = path(id).substring(path(id).lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        boolean shiny = last.endsWith("-shiny");
        if (shiny) last = last.substring(0, last.length() - "-shiny".length());
        if (last.startsWith("ut-")) last = last.substring(3);
        return pretty(last.replace('-', '_')) + (shiny ? " (Shiny)" : "");
    }
}
