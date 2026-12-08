package dev.telemetric.tracking;

import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.game.QuestAdapter;
import dev.telemetric.game.QuestAdapter.Quest;
import dev.telemetric.game.ServerGate;

import java.util.List;

/**
 * Daily and weekly quests (advancement tabs, see {@link QuestAdapter}) for the quest HUDs. The server syncs them as
 * advancements, so they are simply re-read whenever an advancements packet arrived (quests sent on join, progress,
 * completion, daily/weekly reset) and on world change. No chat lines, no menu.
 */
public final class QuestTracker {

    private static final QuestTracker INSTANCE = new QuestTracker();

    private volatile List<Quest> daily = List.of(), weekly = List.of();
    private Object world;
    private int seenVersion = -1;

    private QuestTracker() {}

    public static QuestTracker get() {
        return INSTANCE;
    }

    /** Today's daily quests (empty until known). */
    public List<Quest> daily() {
        return daily;
    }

    /** This week's weekly quests (empty until known). */
    public List<Quest> weekly() {
        return weekly;
    }

    public void tick() {
        Object w = PlayerAdapter.worldToken();
        int v = QuestAdapter.version();
        if (w == world && v == seenVersion) return;
        world = w;
        seenVersion = v;
        if (w == null || !ServerGate.onTelos()) {
            daily = weekly = List.of();
            return;
        }
        List<Quest> d = QuestAdapter.line("daily");
        List<Quest> wk = QuestAdapter.line("weekly");
        daily = d == null ? List.of() : List.copyOf(d);
        weekly = wk == null ? List.of() : List.copyOf(wk);
    }
}
