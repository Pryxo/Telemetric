package dev.telemetric.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Image emojis from {@code modEmojis.json} ({@code "image": "custom/pog.png"} or {@code ".gif"}). The build task
 * {@code generateEmojiFont} gives each image a character in U+F700–U+F7FF (a GIF's other frames: a row of characters from U+F0000 on) and writes
 * {@code assets/telemetric/emoji_images.json}: {@code {"<image>": {"glyph": "<U+F700>", "frames": <code point of frame 1>, "delays": [ms, …]}}}
 * ({@code frames} and {@code delays} only for GIFs). Text holds a GIF's first character; {@link #frame} swaps it for the current frame
 * while the font draws ({@code mixin/FontEmojiFrameMixin}). No Minecraft code here.
 */
public final class EmojiImages {

    private static final int FIRST = 0xF700, LAST = 0xF7FF;

    /** A GIF: frame 0 is its text character, frame {@code i} is {@code rest + i - 1}, shown until {@code ends[i]} ms into the loop. */
    private record Anim(int rest, int[] ends) {}

    private static final Map<String, String> GLYPHS;
    /** Indexed by first character − {@link #FIRST}; null = not animated. */
    private static final Anim[] ANIMS = new Anim[LAST - FIRST + 1];

    static {
        Map<String, String> glyphs = new HashMap<>();
        try (InputStream in = EmojiImages.class.getResourceAsStream("/assets/telemetric/emoji_images.json")) {
            if (in != null) {
                JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                for (Map.Entry<String, JsonElement> en : root.entrySet()) {
                    if (!en.getValue().isJsonObject()) continue;
                    JsonObject o = en.getValue().getAsJsonObject();
                    String glyph = JsonFields.str(o, "glyph");
                    if (glyph.length() != 1) continue;
                    glyphs.put(en.getKey(), glyph);
                    JsonElement delays = o.get("delays"), rest = o.get("frames");
                    int cp = glyph.charAt(0);
                    if (rest != null && delays != null && delays.isJsonArray() && delays.getAsJsonArray().size() > 1 && cp >= FIRST && cp <= LAST) {
                        JsonArray d = delays.getAsJsonArray();
                        int[] ends = new int[d.size()];
                        int t = 0;
                        for (int i = 0; i < ends.length; i++) ends[i] = t += Math.max(1, d.get(i).getAsInt());
                        ANIMS[cp - FIRST] = new Anim(rest.getAsInt(), ends);
                    }
                }
            }
        } catch (Exception ignored) {
            // no image emojis then
        }
        GLYPHS = Map.copyOf(glyphs);
    }

    private EmojiImages() {}

    /** The glyph the build gave {@code image}, or "" if this jar doesn't ship it. */
    static String glyph(String image) {
        return GLYPHS.getOrDefault(image.replace('\\', '/'), "");
    }

    /** {@code codepoint}, or the frame to show right now when it is an animated emoji's first character. */
    public static int frame(int codepoint) {
        if (codepoint < FIRST || codepoint > LAST) return codepoint;
        Anim a = ANIMS[codepoint - FIRST];
        if (a == null) return codepoint;
        int t = (int) ((System.nanoTime() / 1_000_000L) % a.ends[a.ends.length - 1]);
        int i = 0;
        while (t >= a.ends[i]) i++;
        return i == 0 ? codepoint : a.rest + i - 1;
    }
}
