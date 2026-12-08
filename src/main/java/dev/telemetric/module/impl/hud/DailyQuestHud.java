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
 * Today's daily quests ({@link QuestTracker}): one row per quest with its objective and (Show Progress) {@code n/m}
 * (obtained / all criteria, updated with every advancements packet), the whole row in Completed Color once done.
 */
public final class DailyQuestHud extends LinesHudModule {

    private final BooleanSetting showProgress = add(new BooleanSetting("Show Progress", "The quest's progress (n/m) at the end of each row", true));
    private final BooleanSetting showIcons = add(new BooleanSetting("Show Icons", "The quest's icon in front of each row", true));
    private final BooleanSetting hideCompleted = add(new BooleanSetting("Hide Completed", "Only list the quests still to do", false));
    private final ColorSetting completedColor = add(new ColorSetting("Completed Color", "Colour of a finished quest",
            0xFF55FF55, false));

    public DailyQuestHud() {
        super("Daily Quests", "Today's daily quests (from the L screen) with their progress, green when completed",
                1.0, 0.60, false);
        addUpdateFlash();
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
                new Quest("3", "Daily Quest 3", "Complete x5 Lowland Dungeons", 2, 5, false, null));
        List<Line> lines = new ArrayList<>(quests.size());
        for (Quest q : quests) {
            if (q.complete() && hideCompleted.get()) continue;
            String text = q.objective().isEmpty() ? q.title() : q.objective();
            HudIcon icon = showIcons.get() && q.icon() != null ? new HudIcon.Item(q.icon()) : null;
            int c = q.complete() ? completedColor.get() : 0;
            if (showProgress.get()) {
                String value = q.done() + "/" + q.total();
                Line line = new Line(text, value, 0, 0, List.of(), icon);
                if (q.complete()) line = line.styledRuns(List.of(new TextRun(text, c, null)), List.of(new TextRun(value, c, null)));
                lines.add(line);
            } else {
                lines.add(new Line("", text, 0, 0, List.of(), icon)
                        .styledRuns(List.of(), List.of(new TextRun(text, c, null))));
            }
        }
        return lines;
    }
}
