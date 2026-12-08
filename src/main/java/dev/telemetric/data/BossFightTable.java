package dev.telemetric.data;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * {@code tables/bossFights.json}: boss-fight extras for Boss Reminders and Phase Announcer. Phase names by HP live in
 * {@code callouts.json} ({@link CalloutTable#stages}).
 *
 * @param reminderBosses {@link Names#key} of the bosses Boss Reminders fire for (the long endgame fights)
 * @param shouts         chat lines a boss shouts that Phase Announcer turns into a title
 */
public record BossFightTable(Set<String> reminderBosses, List<Shout> shouts) {

    static final BossFightTable EMPTY = new BossFightTable(Set.of(), List.of());

    /**
     * A boss shout: {@code regex} matches the whole plain chat line. {@code {group}} in {@code title} / {@code subtitle}
     * is replaced by that named group of the match, upper-cased in the title.
     */
    public record Shout(String name, Pattern regex, String title, String subtitle) {}

    static BossFightTable parse(JsonObject root) {
        Set<String> reminder = new HashSet<>();
        for (String b : JsonFields.strings(root, "reminderBosses")) reminder.add(Names.key(b));
        List<Shout> shouts = new ArrayList<>();
        for (JsonObject s : JsonFields.objects(root, "shouts")) {
            String name = JsonFields.str(s, "name"), regex = JsonFields.str(s, "regex");
            if (name.isEmpty() || regex.isEmpty()) continue;
            try {
                shouts.add(new Shout(name, Pattern.compile(regex), JsonFields.str(s, "title"), JsonFields.str(s, "subtitle")));
            } catch (PatternSyntaxException e) {
                dev.telemetric.Telemetric.LOGGER.warn("bossFights.json: bad regex for {}: {}", name, e.getDescription());
            }
        }
        return new BossFightTable(Set.copyOf(reminder), List.copyOf(shouts));
    }

    /** True for a boss Boss Reminders fires for. */
    public boolean remindersFor(String boss) {
        return boss != null && reminderBosses.contains(Names.key(boss));
    }
}
