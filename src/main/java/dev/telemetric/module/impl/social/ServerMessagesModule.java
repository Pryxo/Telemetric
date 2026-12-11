package dev.telemetric.module.impl.social;

import dev.telemetric.chat.ChatBus;
import dev.telemetric.chat.ChatPattern;
import dev.telemetric.data.ServerMessageTable;
import dev.telemetric.data.TelosData;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.MultiChoiceSetting;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Hides chosen server lines from the chat. The lines come from
 * {@code tables/serverMessages.json}. A boss or misc option hides every line listed under it. Hidden lines still get dispatched on {@link ChatBus}, so trackers keep reading them (and All Chat
 * shows them).
 */
public class ServerMessagesModule extends Module {

    private final MultiChoiceSetting bosses = add(new MultiChoiceSetting("Boss",
            "Bosses whose messages are hidden (all lines listed for them)",
            () -> TelosData.SERVER_MESSAGES.get().bossNames()).searchable());
    private final MultiChoiceSetting misc = add(new MultiChoiceSetting("Misc",
            "Other server messages to hide",
            () -> TelosData.SERVER_MESSAGES.get().miscNames()).searchable());

    private final List<ChatBus.Subscription> hides = new ArrayList<>();

    public ServerMessagesModule() {
        super("Server Messages", "Hide picked boss / misc server messages from the chat (still tracked)", Category.SOCIAL);
        misc.onChange(v -> migrateMisc());
        TelosData.SERVER_MESSAGES.onChange(table -> {
            rebuild();
            migrateMisc();
        });
        rebuild();
    }

    /**
     * Older tables made every misc regex its own option, labelled from the regex ("+… Fame gained!…"). Saved picks
     * like that match no option now, so they are swapped for the group that holds the line ("Fame gained").
     */
    private void migrateMisc() {
        ServerMessageTable table = TelosData.SERVER_MESSAGES.get();
        if (table.misc().isEmpty()) return; // table not loaded yet: keep the picks until it is
        java.util.Set<String> next = new java.util.LinkedHashSet<>();
        boolean changed = false;
        for (String picked : misc.get()) {
            String group = table.misc().containsKey(picked) ? picked : table.miscGroupFor(picked);
            if (group == null) group = picked; // unknown: keep, the dropdown still lists it
            changed |= !group.equals(picked);
            next.add(group);
        }
        if (changed) misc.set(next);
    }

    private synchronized void rebuild() {
        hides.forEach(ChatBus.Subscription::cancel);
        hides.clear();
        ServerMessageTable table = TelosData.SERVER_MESSAGES.get();
        for (Map.Entry<String, List<Pattern>> e : table.bosses().entrySet()) {
            String boss = e.getKey();
            int i = 0;
            for (Pattern p : e.getValue()) {
                hides.add(ChatBus.hide(pattern(boss + " line " + (i++), p), m -> isEnabled() && bosses.contains(boss)));
            }
        }
        for (Map.Entry<String, List<Pattern>> e : table.misc().entrySet()) {
            String name = e.getKey();
            int i = 0;
            for (Pattern p : e.getValue()) {
                hides.add(ChatBus.hide(pattern(name + " line " + (i++), p), m -> isEnabled() && misc.contains(name)));
            }
        }
    }

    /**
     * Hide-only patterns allow hover/click runs: loot and death lines carry item / player hovers. The whole-text
     * match still keeps relayed player chat (channel / rank prefix) out.
     */
    private static ChatPattern pattern(String name, Pattern p) {
        return ChatPattern.builder(name, p.pattern()).anyRuns().allowInteractive().build();
    }
}
