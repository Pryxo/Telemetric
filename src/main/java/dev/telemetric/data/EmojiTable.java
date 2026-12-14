package dev.telemetric.data;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * {@code tables/emojis.json}: the Telos chat emojis (from the /wiki Emoji page), in their wiki categories. {@code code}
 * is what you type in chat (the server turns it into the emoji), {@code glyph} is the resource-pack character it
 * shows as. Used by the chat Emoji Picker.
 *
 * <p>{@code tables/modEmojis.json} uses the same format for client-side mod emojis: the server leaves their
 * codes as text and the client turns them into the glyph ({@code ChatHudAdapter#modEmojis}). A category may name an
 * {@code icon} texture (path in {@code assets/telemetric/}) for the picker rail.
 *
 * <p>Instead of a {@code glyph} an entry may name an {@code image} (PNG path in
 * {@code assets/telemetric/textures/emoji/}, e.g. {@code "custom/pog.png"}): the build ({@code generateEmojiFont})
 * gives it a free character and a font provider and writes the image &rarr; glyph map read here.
 */
public record EmojiTable(List<Category> categories) {

    static final EmojiTable EMPTY = new EmojiTable(List.of());

    /**
     * {@code code}: the main code (shown and inserted by the picker). {@code aliases}: optional extra codes
     * ({@code "aliases": [":smile2:"]}) that still turn into the same glyph, e.g. an emoji's old code after a rename.
     */
    public record Emoji(String code, String glyph, List<String> aliases) {
        public Emoji(String code, String glyph) { this(code, glyph, List.of()); }

        /** The main code followed by the aliases. */
        public List<String> allCodes() {
            if (aliases.isEmpty()) return List.of(code);
            List<String> all = new ArrayList<>(aliases.size() + 1);
            all.add(code);
            all.addAll(aliases);
            return all;
        }
    }

    /** {@code icon}: texture path for the picker rail, or empty (then the first emoji is the icon). */
    public record Category(String name, String icon, List<Emoji> emojis) {}

    /** Image &rarr; glyph map written by the build ({@code generateEmojiFont}); empty if missing. */
    private static volatile Map<String, String> imageGlyphs;

    private static Map<String, String> imageGlyphs() {
        Map<String, String> m = imageGlyphs;
        if (m != null) return m;
        Map<String, String> out = new java.util.HashMap<>();
        try (InputStream in = EmojiTable.class.getResourceAsStream("/assets/telemetric/emoji_images.json")) {
            if (in != null) {
                JsonObject o = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                for (String k : o.keySet()) out.put(k, JsonFields.str(o, k));
            }
        } catch (Exception ignored) {
            // no image emojis then
        }
        return imageGlyphs = Map.copyOf(out);
    }

    static EmojiTable parse(JsonObject root) {
        List<Category> categories = new ArrayList<>();
        for (JsonObject c : JsonFields.objects(root, "categories")) {
            List<Emoji> emojis = new ArrayList<>();
            for (JsonObject e : JsonFields.objects(c, "emojis")) {
                String code = JsonFields.str(e, "code");
                String glyph = JsonFields.str(e, "glyph");
                // image emoji: glyph assigned at build time; an image this jar doesn't ship is skipped
                if (glyph.isEmpty() && !JsonFields.str(e, "image").isEmpty())
                    glyph = imageGlyphs().getOrDefault(JsonFields.str(e, "image").replace('\\', '/'), "");
                if (!code.isEmpty() && !glyph.isEmpty()) emojis.add(new Emoji(code, glyph, List.copyOf(JsonFields.strings(e, "aliases"))));
            }
            if (!emojis.isEmpty()) categories.add(new Category(JsonFields.str(c, "name"), JsonFields.str(c, "icon"), List.copyOf(emojis)));
        }
        return new EmojiTable(List.copyOf(categories));
    }

    /** The emoji typed as {@code code} (main code first, then aliases), or null. */
    public Emoji byCode(String code) {
        for (Category c : categories) for (Emoji e : c.emojis()) if (e.code().equals(code)) return e;
        for (Category c : categories) for (Emoji e : c.emojis()) if (e.aliases().contains(code)) return e;
        return null;
    }

    /**
     * {@code text} with every code of this table replaced by its glyph, longest code first at each position (so
     * {@code :D} inside a longer code stays part of it). For text the Telos server never sees (party chat relayed by
     * our server), where it can't do the conversion itself.
     */
    public String replaceCodes(String text) {
        List<String[]> byLength = new ArrayList<>(); // {code, glyph}, aliases included
        for (Category c : categories) for (Emoji e : c.emojis()) for (String code : e.allCodes()) byLength.add(new String[]{code, e.glyph()});
        if (byLength.isEmpty() || text.isEmpty()) return text;
        byLength.sort((a, b) -> b[0].length() - a[0].length());
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        outer:
        while (i < text.length()) {
            for (String[] e : byLength) {
                if (text.startsWith(e[0], i)) {
                    out.append(e[1]);
                    i += e[0].length();
                    continue outer;
                }
            }
            out.append(text.charAt(i++));
        }
        return out.toString();
    }

    /** This table's categories followed by {@code other}'s. */
    public EmojiTable plus(EmojiTable other) {
        if (other.categories.isEmpty()) return this;
        if (categories.isEmpty()) return other;
        List<Category> all = new ArrayList<>(categories);
        all.addAll(other.categories);
        return new EmojiTable(List.copyOf(all));
    }
}
