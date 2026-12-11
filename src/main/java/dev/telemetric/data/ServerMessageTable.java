package dev.telemetric.data;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * {@code tables/serverMessages.json}: the server lines that Social → Server Messages can hide. {@code bosses} and
 * {@code misc} both map an option name to its lines (ticking the option hides all of them). An older {@code misc}
 * array of plain regexes still works: each regex is then its own option, labelled from the regex. Every entry is a
 * regex over the whole plain text.
 *
 * @param bosses boss name to its line regexes, in file order
 * @param misc   option name to its line regexes, in file order
 */
public record ServerMessageTable(Map<String, List<Pattern>> bosses, Map<String, List<Pattern>> misc) {

    static final ServerMessageTable EMPTY = new ServerMessageTable(Map.of(), Map.of());

    static ServerMessageTable parse(JsonObject root) {
        Map<String, List<Pattern>> bosses = groups(JsonFields.obj(root, "bosses"));
        Map<String, List<Pattern>> misc = groups(JsonFields.obj(root, "misc"));
        if (misc.isEmpty()) {
            for (String s : JsonFields.strings(root, "misc")) {
                Pattern p = compile(s);
                if (p != null) misc.putIfAbsent(label(s), List.of(p));
            }
        }
        return new ServerMessageTable(java.util.Collections.unmodifiableMap(bosses),
                java.util.Collections.unmodifiableMap(misc));
    }

    /** {@code {"name": ["regex", …]}} to name → compiled lines; bad regexes are logged and skipped. */
    private static Map<String, List<Pattern>> groups(JsonObject obj) {
        Map<String, List<Pattern>> out = new LinkedHashMap<>();
        if (obj == null) return out;
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            if (!e.getValue().isJsonArray() || e.getKey().isBlank()) continue;
            List<Pattern> lines = new ArrayList<>();
            for (String s : JsonFields.strings(obj, e.getKey())) {
                Pattern p = compile(s);
                if (p != null) lines.add(p);
            }
            out.put(e.getKey().strip(), List.copyOf(lines));
        }
        return out;
    }

    public List<String> bossNames() {
        return List.copyOf(bosses.keySet());
    }

    public List<String> miscNames() {
        return List.copyOf(misc.keySet());
    }

    /**
     * The {@code misc} option an entry saved by an older table format stands for, or null. Older tables listed each
     * regex as its own option, labelled by {@link #label}; such an entry maps to the group holding a regex with the
     * same label, else to the group whose name it contains ("Bonus chest has spawned…" → "Bonus chest").
     */
    public String miscGroupFor(String legacy) {
        if (legacy == null || legacy.isBlank()) return null;
        for (Map.Entry<String, List<Pattern>> e : misc.entrySet()) {
            if (e.getKey().equalsIgnoreCase(legacy)) return e.getKey();
            for (Pattern p : e.getValue()) if (label(p.pattern()).equalsIgnoreCase(legacy)) return e.getKey();
        }
        String words = words(legacy);
        String best = null;
        for (String name : misc.keySet()) {
            String n = words(name);
            if (!n.isEmpty() && (" " + words + " ").contains(" " + n + " ")
                    && (best == null || n.length() > words(best).length())) best = name;
        }
        return best;
    }

    /** Lower-case letters and digits only, words separated by single spaces. */
    private static String words(String s) {
        return s.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    /** Makes a regex readable for the dropdown: wildcards become "…", and escapes and groups are dropped. */
    static String label(String regex) {
        String s = regex
                .replace("[^\\n]*", "…").replace(".*", "…").replace(".+", "…").replace(".?", "")
                .replace("\\d+", "#").replace("\\n", " ");
        s = s.replaceAll("\\(\\?:[^()]*\\)\\?", "")          // optional groups
                .replaceAll("\\[[^\\]]*\\](?:\\{[^}]*\\}|[*+?])?", "") // character classes
                .replaceAll("\\(\\?:([^()|]*)\\|[^()]*\\)", "$1")       // (?:a|b) becomes a
                .replaceAll("\\(\\?<\\w+>|\\(\\?:|[()]", "")
                .replaceAll("\\\\(.)", "$1");
        s = s.replaceAll("…+", "…").replaceAll("\\s{2,}", " ").strip();
        return s.isEmpty() ? regex : s;
    }

    private static Pattern compile(String regex) {
        if (regex == null || regex.isBlank()) return null;
        try {
            return Pattern.compile(regex, Pattern.DOTALL);
        } catch (PatternSyntaxException ex) {
            dev.telemetric.Telemetric.LOGGER.warn("serverMessages.json: bad regex '{}': {}", regex, ex.getDescription());
            return null;
        }
    }
}
