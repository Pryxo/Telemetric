package dev.telemetric.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.telemetric.data.SharedData.SharedFile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Every typed Telos table read from the shared data repo ({@code data/tables/*.json}, all written by hand; see
 * {@link SharedData}). This is the one place to look up which file feeds which feature, and
 * new tables go here too. Values are immutable snapshots. Read them again with {@code TABLE.get()}, because a value
 * may be swapped once the start-up update check finds a newer file.
 */
public final class TelosData {

    static final String DIR = "tables/";

    private TelosData() {}

    /** Loads every table now (from cache or the bundled copy) and starts the one update check per game start. */
    public static void init() {
        // touching the class runs the static declarations below, so there's nothing else to do
    }


    /**
     * {@code shinyChance.json}: the shiny chance divisor per rarity (shiny chance = normal chance / divisor). This has
     * to stay above {@link #BOSSES}, because Boss.json's shiny drops read it while the class initialises.
     */
    public static final SharedFile<ShinyChance> SHINY_CHANCE = SharedData.file(DIR + "shinyChance.json", ShinyChance::parse, ShinyChance.EMPTY);

    /**
     * {@code Boss.json}: every boss (dungeon or zone, icon, spawn spots, drops, Boss Tracker data, boss bar hash).
     * The Boss Tracker, Pity Counter and spawn lookups ({@link BossTable}), the drops ({@link #LOOT}) and the boss bars
     * ({@link #BOSS_BARS}) all read this one file.
     */
    public static final SharedFile<BossTable> BOSSES = SharedData.file(DIR + "Boss.json", BossTable::parse, BossTable.EMPTY);

    /** {@code map.json}: Telos Map regions and their image tiles (World → Telos Map, Minimap). */
    public static final SharedFile<MapTable> MAP = SharedData.file(DIR + "map.json", MapTable::parse, MapTable.EMPTY);

    /** {@code mapMarkers.json}: what the Telos Map and minimap mark (categories = legend rows, icons, fixed points). */
    public static final SharedFile<MapMarkerTable> MAP_MARKERS =
            SharedData.file(DIR + "mapMarkers.json", MapMarkerTable::parse, MapMarkerTable.EMPTY);

    /** Dungeon to boss to drops, from {@code Boss.json} (Pity Counter, drop messages). */
    public static final Supplier<LootTable> LOOT = () -> BOSSES.get().loot();

    /** Boss bar name hashes from {@code Boss.json}, mapping each name hash to a boss name. */
    public static final Supplier<BossBars> BOSS_BARS = () -> BOSSES.get().bars();

    /** @param byHash {@code Component#hashCode()} of the bar name (Telos names are glyphs), mapped to the boss name */
    public record BossBars(Map<Integer, String> byHash, Set<String> names) {
        static final BossBars EMPTY = new BossBars(Map.of(), Set.of());

        /** Built from the {@code bosses} array of Boss.json ({@code bossBarHash} is one hash or a list). */
        static BossBars parse(JsonArray bosses) {
            Map<Integer, String> byHash = new HashMap<>();
            Set<String> names = new HashSet<>();
            for (JsonElement e : bosses) {
                JsonObject o = e.getAsJsonObject();
                String name = JsonFields.str(o, "name");
                if (name.isEmpty() || LootTable.UNKNOWN.equals(name)) continue;
                names.add(Names.key(name));
                JsonElement h = o.get("bossBarHash");
                if (h == null) continue;
                if (h.isJsonArray()) for (JsonElement x : h.getAsJsonArray()) byHash.putIfAbsent(x.getAsInt(), name);
                else byHash.putIfAbsent(h.getAsInt(), name);
            }
            return new BossBars(Map.copyOf(byHash), Set.copyOf(names));
        }

        /** True if a boss bar with this name hash or these plain letters belongs to a known boss. */
        public boolean isBossBar(int nameHash, String plainName) {
            return byHash.containsKey(nameHash) || (plainName != null && names.contains(Names.key(plainName)));
        }

        /** Boss name for a bar name hash, or null. */
        public String nameFor(int nameHash) {
            return byHash.get(nameHash);
        }
    }


    /** {@code rarities.json}: rarity colours and glyphs plus the loot bags, keyed by the last part of the tooltip style. */
    public static final SharedFile<Rarities> RARITIES =
            SharedData.file(DIR + "rarities.json", Rarities::parse, Rarities.EMPTY);

    /**
     * @param rgb   0xRRGGBB
     * @param glyph chat icon in the server pack's default font ("" for none)
     */
    public record Rarity(String key, String label, int rgb, String glyph) {}

    /**
     * @param events {@code eventBags} that have a {@code color}, so they can be a Boss.json drop {@code rarity} (pity colour)
     * @param bags   loot bags: every rarity with a {@code bag}, plus the {@code eventBags}
     */
    public record Rarities(Map<String, Rarity> byKey, Map<String, Rarity> events, Bags bags) {
        static final Rarities EMPTY = new Rarities(Map.of(), Map.of(), Bags.EMPTY);

        static Rarities parse(JsonObject root) {
            return new Rarities(rarityMap(root.getAsJsonObject("rarities"), false),
                    rarityMap(root.getAsJsonObject("eventBags"), true), Bags.parse(root));
        }

        private static Map<String, Rarity> rarityMap(JsonObject o, boolean colouredOnly) {
            Map<String, Rarity> map = new LinkedHashMap<>();
            if (o == null) return Map.of();
            for (Map.Entry<String, JsonElement> e : o.entrySet()) {
                if (!e.getValue().isJsonObject()) continue;
                JsonObject r = e.getValue().getAsJsonObject();
                if (colouredOnly && JsonFields.str(r, "color").isEmpty()) continue;
                String key = e.getKey().toLowerCase(Locale.ROOT);
                map.put(key, new Rarity(key, JsonFields.str(r, "label"), JsonFields.rgb(JsonFields.str(r, "color")),
                        JsonFields.str(r, "glyph")));
            }
            return Collections.unmodifiableMap(map);
        }

        /** Rarity for a tooltip-style path ({@code untiered/bloodshot}, {@code tiered/8}), or null. */
        public Rarity forStyle(String stylePath) {
            if (stylePath == null || stylePath.isEmpty()) return null;
            return byKey.get(stylePath.substring(stylePath.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT));
        }

        /** The rarity for a rarity or loot group key ({@code bloodshot}, {@code companion}, {@code shiny}), or null. */
        public Rarity any(String key) {
            if (key == null) return null;
            String k = key.toLowerCase(Locale.ROOT);
            Rarity r = byKey.get(k);
            return r != null ? r : events.get(k);
        }

        public List<String> labels() {
            List<String> out = new ArrayList<>(byKey.size());
            for (Rarity r : byKey.values()) out.add(r.label());
            return out;
        }
    }


    /** Loot bag types (drop totem model, drop sound) for Custom Bags and Lifetime Stats. They're part of {@code rarities.json}. */
    public static final Supplier<Bags> BAGS = () -> RARITIES.get().bags();

    /**
     * @param key   file name of the custom image / sound
     * @param totem item model path of the drop animation ({@code telos:<totem>})
     * @param sound suffix of the drop sound ({@code noise:player.bags.create_<sound>})
     * @param model custom model with the image screen ({@code telemetric:bags/<model>})
     * @param group the Lifetime Stats row this bag counts in (the key, unless several bags share one, e.g. {@code event})
     * @param rgb   bag colour 0xRRGGBB, or -1
     * @param icon  pouch glyph in the server pack's default font ("" for none). It's the large picture of the bag
     * @param glyph the rarity's small, text-sized glyph, the one chat and the /wiki use ("" for none)
     */
    public record Bag(String key, String label, String totem, String sound, String model, String group, int rgb,
                      String icon, String glyph) {}

    public record Bags(List<Bag> list, Map<String, Bag> byTotem, Map<String, Bag> bySound, List<String> groups) {
        static final Bags EMPTY = new Bags(List.of(), Map.of(), Map.of(), List.of());

        /**
         * Rarity bags first ({@code rarities.<key>.bag}, with the rarity's label, colour and icon, group = key), then
         * the {@code eventBags} (group {@code event} unless set). {@code bag} is the totem name, giving item model
         * {@code mob/pouch/<bag>} and custom model {@code <bag>}. {@code sound} defaults to the key.
         */
        static Bags parse(JsonObject root) {
            List<Bag> list = new ArrayList<>();
            addBags(list, root.getAsJsonObject("rarities"), false);
            addBags(list, root.getAsJsonObject("eventBags"), true);
            Map<String, Bag> byTotem = new HashMap<>(), bySound = new HashMap<>();
            Set<String> groups = new LinkedHashSet<>();
            for (Bag b : list) {
                byTotem.put(b.totem(), b);
                bySound.put(b.sound(), b);
                groups.add(b.group());
            }
            return new Bags(List.copyOf(list), Map.copyOf(byTotem), Map.copyOf(bySound), List.copyOf(groups));
        }

        private static void addBags(List<Bag> list, JsonObject table, boolean event) {
            if (table == null) return;
            for (Map.Entry<String, JsonElement> e : table.entrySet()) {
                if (!e.getValue().isJsonObject()) continue;
                JsonObject o = e.getValue().getAsJsonObject();
                String key = e.getKey().toLowerCase(Locale.ROOT);
                String bag = JsonFields.str(o, "bag");
                if (bag.isEmpty() || !key.matches("[a-z0-9_]+")) continue; // the key ends up as a file name
                String sound = JsonFields.str(o, "sound"), group = JsonFields.str(o, "group").toLowerCase(Locale.ROOT);
                String color = JsonFields.str(o, "color");
                list.add(new Bag(key, JsonFields.str(o, "label"), "mob/pouch/" + bag, sound.isEmpty() ? key : sound, bag,
                        group.isEmpty() ? (event ? "event" : key) : group, color.isEmpty() ? -1 : JsonFields.rgb(color),
                        JsonFields.str(o, "icon"), JsonFields.str(o, "glyph")));
            }
        }

        public Bag byLabel(String label) {
            for (Bag b : list) if (b.label().equalsIgnoreCase(label)) return b;
            return null;
        }

        public List<String> labels() {
            List<String> out = new ArrayList<>(list.size());
            for (Bag b : list) out.add(b.label());
            return out;
        }
    }


    /**
     * {@code translations.json}: Telos lore translate keys ({@code telos:item.modifier.damage.icon}) to their text. In
     * game the server resolves them; the {@code /profile} API sends them raw, so the profile tooltips look them up here.
     * JSON: {@code {"keys": {"<key>": "<text>"}}}.
     */
    public static final SharedFile<Translations> TRANSLATIONS =
            SharedData.file(DIR + "translations.json", Translations::parse, Translations.EMPTY);

    public record Translations(Map<String, String> byKey) {
        static final Translations EMPTY = new Translations(Map.of());

        static Translations parse(JsonObject root) {
            JsonObject keys = JsonFields.obj(root, "keys");
            if (keys == null) return EMPTY;
            Map<String, String> out = new HashMap<>();
            for (Map.Entry<String, JsonElement> e : keys.entrySet()) {
                if (e.getValue().isJsonPrimitive()) out.put(e.getKey(), e.getValue().getAsString());
            }
            return new Translations(Collections.unmodifiableMap(out));
        }
    }

    /**
     * {@code companions.json}: companion tiers for {@code /profile}, lowest first, keyed by the definition's name colour.
     * JSON: {@code {"tiers": [{"label": "Usual", "color": "#AAA7AA"}, …]}}.
     */
    public static final SharedFile<CompanionTiers> COMPANION_TIERS =
            SharedData.file(DIR + "companions.json", CompanionTiers::parse, CompanionTiers.EMPTY);

    /** @param rgb 0xRRGGBB */
    public record CompanionTier(int index, String label, int rgb) {}

    public record CompanionTiers(List<CompanionTier> tiers) {
        static final CompanionTiers EMPTY = new CompanionTiers(List.of());

        static CompanionTiers parse(JsonObject root) {
            List<CompanionTier> out = new ArrayList<>();
            for (JsonObject t : JsonFields.objects(root, "tiers")) {
                String c = JsonFields.str(t, "color");
                if (c == null || !c.startsWith("#") || c.length() != 7) continue;
                try {
                    out.add(new CompanionTier(out.size(), JsonFields.str(t, "label"), Integer.parseInt(c.substring(1), 16)));
                } catch (NumberFormatException ignored) {
                    // bad colour: skip the tier
                }
            }
            return new CompanionTiers(List.copyOf(out));
        }

        /** The tier with this name colour (0xRRGGBB), or null. */
        public CompanionTier byColor(int rgb) {
            for (CompanionTier t : tiers) if (t.rgb() == rgb) return t;
            return null;
        }
    }

    /** {@code traits.json}: unique trait descriptions per tier (Trait Details). */
    public static final SharedFile<TraitTable> TRAITS = SharedData.file(DIR + "traits.json", TraitTable::parse, TraitTable.EMPTY);


    /** {@code callouts.json}: boss and portal call-out data (Callouts). */
    public static final SharedFile<CalloutTable> CALLOUTS = SharedData.file(DIR + "callouts.json", CalloutTable::parse, CalloutTable.EMPTY);

    /** {@code bossFights.json}: Phase Announcer boss shouts. */
    public static final SharedFile<BossFightTable> BOSS_FIGHTS =
            SharedData.file(DIR + "bossFights.json", BossFightTable::parse, BossFightTable.EMPTY);

    /** {@code emojis.json}: Telos chat emojis by wiki category (chat Emoji Picker). */
    public static final SharedFile<EmojiTable> EMOJIS = SharedData.file(DIR + "emojis.json", EmojiTable::parse, EmojiTable.EMPTY);

    /**
     * {@code modEmojis.json}: client-side mod emojis (Melinoe), same format as {@link #EMOJIS} plus a category
     * {@code icon}. Their codes stay text on the server; {@code ChatHudAdapter#modEmojis} draws them in chat.
     * Read them through {@link #modEmojis()}, which adds the bags.
     */
    public static final SharedFile<EmojiTable> MOD_EMOJIS = SharedData.file(DIR + "modEmojis.json", EmojiTable::parse, EmojiTable.EMPTY);

    private record ModEmojis(EmojiTable source, Bags bags, EmojiTable table) {}

    private static volatile ModEmojis modEmojis = new ModEmojis(null, null, EmojiTable.EMPTY);

    /**
     * Every client-side emoji: {@link #MOD_EMOJIS} followed by a "Bags" category made from {@link #BAGS}
     * ({@code :<key>_bag:}, drawn with the bag's glyph in the server pack). A bag without a small {@code glyph} is left
     * out, because the large {@code icon} would overlap the chat lines around it. The same instance until a table changes.
     */
    public static EmojiTable modEmojis() {
        EmojiTable source = MOD_EMOJIS.get();
        Bags bags = BAGS.get();
        ModEmojis c = modEmojis;
        if (c.source != source || c.bags != bags) {
            List<EmojiTable.Emoji> emojis = new ArrayList<>();
            for (Bag b : bags.list()) if (!b.glyph().isEmpty()) emojis.add(new EmojiTable.Emoji(":" + b.key() + "_bag:", b.glyph()));
            EmojiTable table = emojis.isEmpty() ? source
                    : source.plus(new EmojiTable(List.of(new EmojiTable.Category("Bags", "", List.copyOf(emojis)))));
            modEmojis = c = new ModEmojis(source, bags, table);
        }
        return c.table;
    }

    private static volatile EmojiTable[] allEmojis = {null, null, EmojiTable.EMPTY};

    /** Telos emojis followed by the mod emojis (Emoji Picker). */
    public static EmojiTable allEmojis() {
        EmojiTable server = EMOJIS.get(), mod = modEmojis();
        EmojiTable[] c = allEmojis;
        if (c[0] != server || c[1] != mod) allEmojis = c = new EmojiTable[]{server, mod, server.plus(mod)};
        return c[2];
    }

    /** {@code chat.json}: chat tab categories (Chat). */
    public static final SharedFile<ChatRules> CHAT = SharedData.file(DIR + "chat.json", ChatRules::parse, ChatRules.EMPTY);

    /** {@code serverMessages.json}: boss and misc server lines that can be hidden (Server Messages). */
    public static final SharedFile<ServerMessageTable> SERVER_MESSAGES =
            SharedData.file(DIR + "serverMessages.json", ServerMessageTable::parse, ServerMessageTable.EMPTY);

    /**
     * @param categories message categories, first match wins ({@code builtin} means a code check such as {@code callout})
     * @param tabs       chat tabs in bar order (after "All")
     */
    public record ChatRules(List<Category> categories, List<Tab> tabs) {
        static final ChatRules EMPTY = new ChatRules(List.of(), List.of());

        public record Category(String key, List<Pattern> patterns, String builtin) {}

        /** @param channel the server chat mode this tab switches to ({@code default} / {@code guild} / …), or "" */
        public record Tab(String name, String category, Set<String> also, String channel, boolean shown) {
            public boolean shows(String messageCategory) {
                return category.equals(messageCategory) || also.contains(messageCategory);
            }
        }

        static ChatRules parse(JsonObject root) {
            List<Category> categories = new ArrayList<>();
            for (JsonObject c : JsonFields.objects(root, "categories")) {
                List<Pattern> patterns = new ArrayList<>();
                for (String p : JsonFields.strings(c, "patterns")) patterns.add(Pattern.compile(p));
                categories.add(new Category(JsonFields.str(c, "key"), List.copyOf(patterns), JsonFields.str(c, "builtin")));
            }
            List<Tab> tabs = new ArrayList<>();
            for (JsonObject t : JsonFields.objects(root, "tabs")) {
                String name = JsonFields.str(t, "name");
                if (name.isEmpty()) continue;
                tabs.add(new Tab(name, JsonFields.str(t, "category"), Set.copyOf(JsonFields.strings(t, "also")),
                        JsonFields.str(t, "channel"), JsonFields.bool(t, "shown", true)));
            }
            return new ChatRules(List.copyOf(categories), List.copyOf(tabs));
        }

        public Tab tab(String name) {
            for (Tab t : tabs) if (t.name().equalsIgnoreCase(name)) return t;
            return null;
        }

        public List<String> tabNames() {
            List<String> out = new ArrayList<>(tabs.size());
            for (Tab t : tabs) out.add(t.name());
            return out;
        }

        public Set<String> defaultShown() {
            Set<String> out = new LinkedHashSet<>();
            for (Tab t : tabs) if (t.shown()) out.add(t.name());
            return out;
        }
    }

    // shinyChance.json itself is declared near the top, because BOSSES reads it while parsing.

    /** @param divisors rarity to divisor; {@code default} covers every other rarity */
    public record ShinyChance(Map<String, Double> divisors) {
        static final ShinyChance EMPTY = new ShinyChance(Map.of("irradiated", 50.0, "gilded", 40.0, "default", 30.0));

        static ShinyChance parse(JsonObject root) {
            Map<String, Double> out = new HashMap<>(EMPTY.divisors);
            for (Map.Entry<String, JsonElement> e : root.entrySet()) {
                if (e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isNumber()
                        && e.getValue().getAsDouble() > 0) out.put(e.getKey(), e.getValue().getAsDouble());
            }
            return new ShinyChance(Map.copyOf(out));
        }

        /** Shiny chance (percent) of a drop with this normal chance and rarity. */
        public double of(double chance, String rarity) {
            Double d = divisors.get(rarity == null ? "" : rarity);
            if (d == null) d = divisors.getOrDefault("default", 30.0);
            return chance / d;
        }
    }

    /** {@code locations.json}: biome id to location name and all dungeon names (game/TelosLocations). */
    public static final SharedFile<Locations> LOCATIONS = SharedData.file(DIR + "locations.json", Locations::parse, Locations.EMPTY);

    public record Locations(Map<String, String> biomes, List<String> dungeons) {
        static final Locations EMPTY = new Locations(Map.of(), List.of());

        static Locations parse(JsonObject root) {
            return new Locations(Map.copyOf(JsonFields.stringMap(root, "biomes")), List.copyOf(JsonFields.strings(root, "dungeons")));
        }
    }

    /**
     * {@code dungeons.json}: dungeon lists for DungeonRulebook ({@code unmapped} gets no Wayfinder) and
     * {@code treasureModels}, lowercase parts of a ModelEngine model name that mark a treasure chest.
     */
    public static final SharedFile<DungeonTable> DUNGEON_TABLE = SharedData.file(DIR + "dungeons.json", DungeonTable::parse, DungeonTable.EMPTY);

    public record DungeonTable(List<String> unmapped, List<String> treasureModels) {
        private static final List<String> DEFAULT_TREASURE_MODELS = List.of("troom");
        static final DungeonTable EMPTY = new DungeonTable(List.of(), DEFAULT_TREASURE_MODELS);

        static DungeonTable parse(JsonObject root) {
            List<String> treasure = JsonFields.strings(root, "treasureModels");
            return new DungeonTable(List.copyOf(JsonFields.strings(root, "unmapped")),
                    treasure.isEmpty() ? DEFAULT_TREASURE_MODELS : List.copyOf(treasure));
        }
    }

    /** {@code realms.json}: realm and hub names per region (Keybinds → Realm Selector). */
    public static final SharedFile<Realms> REALMS = SharedData.file(DIR + "realms.json", Realms::parse, Realms.EMPTY);

    public record Realms(List<Region> regions) {
        static final Realms EMPTY = new Realms(List.of());

        /** @param prefix start of the region part of the Tab "Server" line that picks this region ("" matches any) */
        public record Region(String name, String prefix, List<String> realms, List<String> hubs) {}

        static Realms parse(JsonObject root) {
            List<Region> regions = new ArrayList<>();
            for (JsonObject r : JsonFields.objects(root, "regions")) {
                regions.add(new Region(JsonFields.str(r, "name"), JsonFields.str(r, "prefix").toLowerCase(Locale.ROOT),
                        JsonFields.strings(r, "realms"), JsonFields.strings(r, "hubs")));
            }
            return new Realms(List.copyOf(regions));
        }

        /** True if {@code name} is a realm or hub of any region (case-insensitive). */
        public boolean isKnown(String name) {
            for (Region g : regions) {
                for (String r : g.realms()) if (r.equalsIgnoreCase(name)) return true;
                for (String h : g.hubs()) if (h.equalsIgnoreCase(name)) return true;
            }
            return false;
        }

        /** The region for the region part of the Tab "Server" line. Null or unknown gives null. */
        public Region forServerRegion(String region) {
            if (region == null || region.isBlank()) return null;
            String r = region.trim().toLowerCase(Locale.ROOT);
            for (Region g : regions) if (r.startsWith(g.prefix())) return g;
            return null;
        }
    }

    /** {@code discord.json}: the Discord Rich Presence application, art keys and texts (Discord RPC). */
    public static final SharedFile<DiscordInfo> DISCORD = SharedData.file(DIR + "discord.json", DiscordInfo::parse, DiscordInfo.EMPTY);

    /**
     * @param modeImages / modeNames character mode ({@code normal} / {@code seasonal} / {@code hardcore}) to art key / name
     * @param texts      named texts ({@code connecting}, {@code fighting}, … with {@code {placeholders}})
     * @param areaTexts  area name to the second line shown while idle there
     */
    public record DiscordInfo(String applicationId, String largeImage, String smallImage,
                              Map<String, String> modeImages, Map<String, String> modeNames,
                              Map<String, String> texts, List<Button> buttons, Map<String, String> areaTexts) {
        static final DiscordInfo EMPTY = new DiscordInfo("", "", "", Map.of(), Map.of(), Map.of(), List.of(), Map.of());

        public record Button(String label, String url) {}

        static DiscordInfo parse(JsonObject root) {
            List<Button> buttons = new ArrayList<>();
            for (JsonObject b : JsonFields.objects(root, "buttons")) {
                String label = JsonFields.str(b, "label"), url = JsonFields.str(b, "url");
                if (!label.isEmpty() && url.startsWith("https://") && buttons.size() < 2) buttons.add(new Button(label, url));
            }
            return new DiscordInfo(JsonFields.str(root, "applicationId"), JsonFields.str(root, "largeImage"),
                    JsonFields.str(root, "smallImage"), JsonFields.stringMap(root, "modeImages"),
                    JsonFields.stringMap(root, "modeNames"), JsonFields.stringMap(root, "texts"), List.copyOf(buttons),
                    JsonFields.stringMap(root, "areaTexts"));
        }

        /** Text {@code key} with its {@code {name}} placeholders filled from {@code vars} (name, value, …). "" if it's missing. */
        public String text(String key, String... vars) {
            String t = texts.getOrDefault(key, "");
            for (int i = 0; i + 1 < vars.length; i += 2) t = t.replace("{" + vars[i] + "}", vars[i + 1]);
            return t;
        }
    }


    /**
     * {@code statusColor.json}: presets for Status Title → Status Theme. Maps a theme name to leaderboard slots
     * ({@code "#1"}, {@code "#2"}, {@code "#3"}, {@code "#4-10"}, {@code "#11-20"}, {@code "#21-25"}) and each slot to
     * its colours. A slot value is one {@code "#RRGGBB"} (solid, no gradient), a list of them (moving gradient), or
     * {@code "shiny"} for the shiny cycle.
     */
    public static final SharedFile<StatusColors> STATUS_COLORS =
            SharedData.file(DIR + "statusColor.json", StatusColors::parse, StatusColors.EMPTY);

    /** One slot's colours: {@code shiny} for the shiny cycle, otherwise {@code rgb} frames (one frame is a solid colour). */
    public record StatusSlot(boolean shiny, int[] rgb) {}

    /** Theme name to slot key to colours, in file order. */
    public record StatusColors(Map<String, Map<String, StatusSlot>> themes) {
        public static final StatusColors EMPTY = new StatusColors(Map.of());

        static StatusColors parse(JsonObject root) {
            Map<String, Map<String, StatusSlot>> out = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> t : root.entrySet()) {
                if (!t.getValue().isJsonObject()) continue;
                Map<String, StatusSlot> slots = new HashMap<>();
                for (Map.Entry<String, JsonElement> s : t.getValue().getAsJsonObject().entrySet()) {
                    StatusSlot slot = slot(s.getValue());
                    if (slot != null) slots.put(s.getKey().replace(" ", ""), slot);
                }
                if (!slots.isEmpty()) out.put(t.getKey().trim(), Collections.unmodifiableMap(slots));
            }
            return new StatusColors(Collections.unmodifiableMap(out));
        }

        private static StatusSlot slot(JsonElement v) {
            if (v.isJsonPrimitive()) {
                String s = v.getAsString().trim();
                if (s.equalsIgnoreCase("shiny")) return new StatusSlot(true, new int[0]);
                return s.isEmpty() ? null : new StatusSlot(false, new int[]{JsonFields.rgb(s)});
            }
            if (!v.isJsonArray()) return null;
            JsonArray a = v.getAsJsonArray();
            List<Integer> rgb = new ArrayList<>();
            for (JsonElement e : a) if (e.isJsonPrimitive()) rgb.add(JsonFields.rgb(e.getAsString().trim()));
            if (rgb.isEmpty()) return null;
            return new StatusSlot(false, rgb.stream().mapToInt(Integer::intValue).toArray());
        }
    }


    /** {@code statusIcons.json}: one icon per HeadStatus leaderboard ID, drawn in the Status Title line. */
    public static final SharedFile<StatusIcons> STATUS_ICONS =
            SharedData.file(DIR + "statusIcons.json", StatusIcons::parse, StatusIcons.EMPTY);

    /**
     * One status title icon: either a block-atlas picture ({@code sprite}, an item model id like
     * {@code telos:material/boss/anubis}) or {@code glyph} text in {@code font} (null for the default font).
     */
    public record StatusIcon(String glyph, String font, String sprite) {}

    /** A status category's unit words ({@code "kill"} / {@code "kills"}). */
    public record StatusCategory(String name, String singular, String plural) {
        /** Unit word for {@code count}. */
        public String unit(long count) {
            return count == 1 ? singular : plural;
        }
    }

    /**
     * @param byId       leaderboard ID ({@code STATUS-MIRAJ}) to its icon (missing means no icon).
     * @param categoryOf leaderboard ID to its category ({@code "Kills"}).
     * @param nameOf     leaderboard ID to its hand-written {@code "Name"} ({@code "Miraj"}), used instead of the API name.
     * JSON: {@code "categories": {"Kills": {"singular": "kill", "plural": "kills"}}} and
     * {@code "icons": {"STATUS-MIRAJ": {"Name": "Miraj", "icon": "telos:material/bosses/miraj", "category": "Kills"}}}.
     * {@code icon} is either a string (with a ":" it's a sprite id, otherwise a glyph in the default font) or
     * {@code {"glyph", "font"}} / {@code {"sprite"}}. Empty means no icon.
     */
    public record StatusIcons(Map<String, StatusIcon> byId, Map<String, StatusCategory> categoryOf,
                              Map<String, String> nameOf) {
        static final StatusIcons EMPTY = new StatusIcons(Map.of(), Map.of(), Map.of());

        static StatusIcons parse(JsonObject root) {
            JsonObject icons = JsonFields.obj(root, "icons");
            if (icons == null) return EMPTY;
            Map<String, StatusCategory> cats = new HashMap<>();
            JsonObject catsJson = JsonFields.obj(root, "categories");
            if (catsJson != null) for (Map.Entry<String, JsonElement> e : catsJson.entrySet()) {
                if (!e.getValue().isJsonObject()) continue;
                JsonObject c = e.getValue().getAsJsonObject();
                String plural = JsonFields.str(c, "plural").trim(), singular = JsonFields.str(c, "singular").trim();
                if (plural.isEmpty()) plural = singular;
                if (singular.isEmpty()) singular = plural;
                cats.put(e.getKey(), new StatusCategory(e.getKey(), singular, plural));
            }
            Map<String, StatusIcon> out = new HashMap<>();
            Map<String, StatusCategory> catOf = new HashMap<>();
            Map<String, String> names = new HashMap<>();
            for (Map.Entry<String, JsonElement> e : icons.entrySet()) {
                JsonElement v = e.getValue();
                if (v.isJsonObject()) {
                    JsonObject o = v.getAsJsonObject();
                    String name = JsonFields.str(o, o.has("Name") ? "Name" : "name").trim();
                    if (!name.isEmpty()) names.put(e.getKey(), name);
                    StatusCategory c = cats.get(JsonFields.str(o, "category").trim());
                    if (c != null) catOf.put(e.getKey(), c);
                    if (o.has("icon")) v = o.get("icon");
                }
                StatusIcon icon = icon(v);
                if (icon != null) out.put(e.getKey(), icon);
            }
            return new StatusIcons(Map.copyOf(out), Map.copyOf(catOf), Map.copyOf(names));
        }

        /** Hand-written display name of a leaderboard ID ({@code "Name"}), or null. */
        public String name(String id) {
            return id == null ? null : nameOf.get(id);
        }

        /** Category of a leaderboard ID, or null. */
        public StatusCategory category(String id) {
            return id == null ? null : categoryOf.get(id);
        }

        private static StatusIcon icon(JsonElement v) {
            if (v.isJsonPrimitive()) {
                String s = v.getAsString().trim();
                if (s.isEmpty()) return null;
                return s.indexOf(':') > 0 ? new StatusIcon(null, null, s) : new StatusIcon(s, null, null);
            }
            if (!v.isJsonObject()) return null;
            JsonObject o = v.getAsJsonObject();
            String sprite = JsonFields.str(o, "sprite").trim(), glyph = JsonFields.str(o, "glyph");
            if (!sprite.isEmpty()) return new StatusIcon(null, null, sprite);
            if (glyph.isEmpty()) return null;
            String font = JsonFields.str(o, "font").trim();
            return new StatusIcon(glyph, font.isEmpty() ? null : font, null);
        }

        /** Icon of a leaderboard ID, or null. */
        public StatusIcon of(String id) {
            return id == null ? null : byId.get(id);
        }
    }
}
