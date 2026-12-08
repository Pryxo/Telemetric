package dev.telemetric.module.impl.hud;

import dev.telemetric.game.QuestAdapter.Quest;
import dev.telemetric.hud.HudIcon;
import dev.telemetric.hud.LinesHudModule;
import dev.telemetric.hud.TextRun;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.tracking.QuestTracker;

import java.util.ArrayList;
import java.util.List;

/**
 * Ragnar's weekly quests ({@link QuestTracker}): name (or objective) and progress {@code n/m}, the whole row in
 * Completed Color once done.
 */
public final class WeeklyQuestHud extends LinesHudModule {

    private static final String NAME = "Quest Name", OBJECTIVE = "Objective";

    private final ModeSetting label = add(new ModeSetting("Label", "What each row is called", NAME, NAME, OBJECTIVE));
    private final BooleanSetting showIcons = add(new BooleanSetting("Show Icons", "The quest's icon in front of each row", true));
    private final BooleanSetting hideCompleted = add(new BooleanSetting("Hide Completed", "Only list the quests still to do", false));
    private final ColorSetting completedColor = add(new ColorSetting("Completed Color", "Colour of a finished quest",
            0xFF55FF55, false));

    public WeeklyQuestHud() {
        super("Weekly Quests", "Ragnar's weekly quests (from the L screen) with their progress, green when completed",
                1.0, 0.72, false);
        addUpdateFlash();
    }

    @Override
    protected String title() {
        return "Weekly Quests";
    }

    @Override
    protected List<Line> lines(boolean preview) {
        List<Quest> quests = QuestTracker.get().weekly();
        if (quests.isEmpty() && preview) quests = List.of(
                new Quest("1", "Lowland Scavenge", "Complete x3 Lowland Dungeons", 3, 3, true, null),
                new Quest("2", "Gilded Hunt", "Complete x10 Centre Biome Dungeons", 1, 10, false, null),
                new Quest("3", "Realm Conqueror", "Defeat 50 Realm Bosses", 2, 50, false, null),
                new Quest("4", "Blasphemer", "Defeat 5 Blasphemers", 0, 5, false, null));
        List<Line> lines = new ArrayList<>(quests.size());
        for (Quest q : quests) {
            if (q.complete() && hideCompleted.get()) continue;
            String name = label.is(OBJECTIVE) && !q.objective().isEmpty() ? q.objective() : q.title();
            String value = q.done() + "/" + q.total();
            HudIcon icon = showIcons.get() && q.icon() != null ? new HudIcon.Item(q.icon()) : null;
            Line line = new Line(name, value, 0, 0, List.of(), icon);
            if (q.complete()) {
                int c = completedColor.get();
                line = line.styledRuns(List.of(new TextRun(name, c, null)), List.of(new TextRun(value, c, null)));
            }
            lines.add(line);
        }
        return lines;
    }
}
