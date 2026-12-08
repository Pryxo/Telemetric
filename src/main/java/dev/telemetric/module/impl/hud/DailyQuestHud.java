package dev.telemetric.module.impl.hud;

import dev.telemetric.game.QuestAdapter.Quest;
import dev.telemetric.hud.HudIcon;
import dev.telemetric.hud.LinesHudModule;
import dev.telemetric.hud.TextRun;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorSetting;
import dev.telemetric.tracking.QuestTracker;

import java.util.ArrayList;
import java.util.List;

/**
 * Today's daily quests ({@link QuestTracker}): one row per quest with its objective, in Completed Color once done.
 * No progress numbers (the dailies' criteria don't map to a useful count).
 */
public final class DailyQuestHud extends LinesHudModule {

    private final BooleanSetting showIcons = add(new BooleanSetting("Show Icons", "The quest's icon in front of each row", true));
    private final BooleanSetting hideCompleted = add(new BooleanSetting("Hide Completed", "Only list the quests still to do", false));
    private final ColorSetting completedColor = add(new ColorSetting("Completed Color", "Colour of a finished quest",
            0xFF55FF55, false));

    public DailyQuestHud() {
        super("Daily Quests", "Today's daily quests (from the L screen): what to do, green when completed", 1.0, 0.60, false);
    }

    @Override
    protected String title() {
        return "Daily Quests";
    }

    @Override
    protected List<Line> lines(boolean preview) {
        List<Quest> quests = QuestTracker.get().daily();
        if (quests.isEmpty() && preview) quests = List.of(
                new Quest("1", "Daily Quest 1", "Teleport to a Player in the Realm", 1, 1, true, null),
                new Quest("2", "Daily Quest 2", "Use the Nexus Hotkey at under 70% HP", 0, 1, false, null),
                new Quest("3", "Daily Quest 3", "Complete x5 Lowland Dungeons", 0, 5, false, null));
        List<Line> lines = new ArrayList<>(quests.size());
        for (Quest q : quests) {
            if (q.complete() && hideCompleted.get()) continue;
            String text = q.objective().isEmpty() ? q.title() : q.objective();
            HudIcon icon = showIcons.get() && q.icon() != null ? new HudIcon.Item(q.icon()) : null;
            lines.add(new Line("", text, 0, 0, List.of(), icon)
                    .styledRuns(List.of(), List.of(new TextRun(text, q.complete() ? completedColor.get() : 0, null))));
        }
        return lines;
    }
}
