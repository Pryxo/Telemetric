package dev.telemetric.game;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.telemetric.Telemetric;
import dev.telemetric.mixin.BossHealthOverlayAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.LerpingBossEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;

import java.io.Reader;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads how many HP pots Telos says you have. The server HUD is a boss bar; the pots field is one glyph in the font
 * {@code mythichud:layout/rotmc2-layout/fonts/rotmc2-hud/hppot}, and the picture behind it names the count
 * ({@code mythichud:font/default/hud_hp5.png} = 5; U+1606A = 5 pots, read live 2026-12-08 in the hub). The
 * glyph-to-count map is built from that font's JSON in the server pack, so new code points need no update here.
 */
public final class HpPotsAdapter {

    /** The pots field's font is the one whose path contains this. */
    private static final String FONT_MARK = "hppot";
    private static final Pattern COUNT_FILE = Pattern.compile(".*?(\\d{1,3})\\.png$");
    private static final Pattern PAIR = Pattern.compile("(\\d{1,3})\\s*/\\s*(\\d{1,3})");
    private static final Pattern SINGLE = Pattern.compile("\\d{1,3}");
    /** Used while the pack's font file can't be read: {@code hud_hp0} … {@code hud_hp10} are U+16065 … U+1606F. */
    private static final int FALLBACK_FIRST = 0x16065, FALLBACK_LAST = 0x1606F;

    private static final Map<Identifier, Map<Integer, Integer>> fonts = new HashMap<>();
    private static Object fontsWorld;

    private HpPotsAdapter() {}

    /** Pots reading: {@code count}, and {@code max} when the server sent one (else -1). */
    public record Pots(int count, int max) {}

    /** The pots shown in the server HUD now, or null when it isn't there (not on Telos, loading screen …). */
    public static Pots read() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui == null || !ServerGate.onTelos()) return null;
        Object world = PlayerAdapter.worldToken();
        if (world != fontsWorld) { // the server pack may change with the world
            fontsWorld = world;
            fonts.clear();
        }
        for (LerpingBossEvent e : ((BossHealthOverlayAccessor) mc.gui.getBossOverlay()).telemetric$getEvents().values()) {
            Component name = e.getName();
            if (name == null) continue;
            for (Component part : name.toFlatList()) {
                if (!(part.getStyle().getFont() instanceof FontDescription.Resource r)) continue;
                if (!r.id().getPath().contains(FONT_MARK)) continue;
                Pots p = parse(r.id(), part.getString());
                if (p != null) return p;
            }
        }
        return null;
    }

    private static Pots parse(Identifier font, String text) {
        Map<Integer, Integer> glyphs = fonts.computeIfAbsent(font, HpPotsAdapter::loadFont);
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            Integer n = glyphs.get(cp);
            if (n == null && glyphs.isEmpty() && cp >= FALLBACK_FIRST && cp <= FALLBACK_LAST) n = cp - FALLBACK_FIRST;
            if (n != null) return new Pots(n, -1);
            i += Character.charCount(cp);
        }
        Matcher pair = PAIR.matcher(text);
        if (pair.find()) return new Pots(Integer.parseInt(pair.group(1)), Integer.parseInt(pair.group(2)));
        Matcher single = SINGLE.matcher(text);
        return single.find() ? new Pots(Integer.parseInt(single.group()), -1) : null;
    }

    /** Code point → count for every bitmap in the font whose picture ends in a number ({@code hud_hp4.png}). */
    private static Map<Integer, Integer> loadFont(Identifier font) {
        Map<Integer, Integer> map = new HashMap<>();
        readFont(font, map, 0);
        if (!map.isEmpty()) Telemetric.debug("HP Pots: mapped {} glyphs from {}", map.size(), font);
        return map;
    }

    private static void readFont(Identifier font, Map<Integer, Integer> map, int depth) {
        if (depth > 3) return;
        Identifier file = Identifier.fromNamespaceAndPath(font.getNamespace(), "font/" + font.getPath() + ".json");
        try {
            for (Resource res : Minecraft.getInstance().getResourceManager().getResourceStack(file)) {
                try (Reader reader = res.openAsReader()) {
                    JsonElement root = JsonParser.parseReader(reader);
                    if (!root.isJsonObject() || !root.getAsJsonObject().has("providers")) continue;
                    for (JsonElement el : root.getAsJsonObject().getAsJsonArray("providers")) {
                        if (el.isJsonObject()) readProvider(el.getAsJsonObject(), map, depth);
                    }
                }
            }
        } catch (Exception e) {
            Telemetric.LOGGER.warn("HP Pots: could not read {}: {}", file, e.toString());
        }
    }

    private static void readProvider(JsonObject p, Map<Integer, Integer> map, int depth) {
        if (p.has("type") && "reference".equals(p.get("type").getAsString()) && p.has("id")) {
            Identifier ref = Identifier.tryParse(p.get("id").getAsString());
            if (ref != null) readFont(ref, map, depth + 1);
            return;
        }
        if (!p.has("file") || !p.has("chars")) return;
        Matcher m = COUNT_FILE.matcher(p.get("file").getAsString());
        if (!m.matches()) return;
        int count = Integer.parseInt(m.group(1));
        StringBuilder all = new StringBuilder();
        for (JsonElement row : p.getAsJsonArray("chars")) all.append(row.getAsString());
        // one picture per count: every code point of the provider draws that count
        all.codePoints().forEach(cp -> map.putIfAbsent(cp, count));
    }
}
