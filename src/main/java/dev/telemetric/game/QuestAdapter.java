package dev.telemetric.game;

import dev.telemetric.mixin.ClientAdvancementsAccessor;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementNode;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientAdvancements;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Telos quests from the vanilla advancements (the "L" screen). Telos sends each quest line as an advancement tab:
 * root {@code amulet:questline.realm-daily<n>} (Daily Quests), {@code amulet:questline.realm-weekly} (Ragnar's Weekly
 * Mission), {@code amulet:questline.realm-starter} (tutorial, unused). Every quest is a child; its description holds
 * {@code Objective:\n<text>\n\nReward…}, one criterion per progress step. All of it is synced by the server, so nothing
 * has to be opened.
 */
public final class QuestAdapter {

    /** Bumped on every advancements packet (network thread or client thread, so volatile). */
    private static volatile int version;

    private QuestAdapter() {}

    /** Called by {@code ClientAdvancementsMixin} after each advancements update from the server. */
    public static void markChanged() {
        version++;
    }

    /** Changes whenever the server sent an advancements update. */
    public static int version() {
        return version;
    }

    /** One quest. {@code done}/{@code total} = obtained/all criteria; {@code icon} = item model id or null. */
    public record Quest(String id, String title, String objective, int done, int total, boolean complete, String icon) {}

    /**
     * The quests of the line whose root id path contains {@code key} ("daily", "weekly"), ordered by id;
     * null when that line isn't known (not on Telos yet, or not sent).
     */
    public static List<Quest> line(String key) {
        ClientPacketListener conn = Minecraft.getInstance().getConnection();
        if (conn == null) return null;
        ClientAdvancements adv = conn.getAdvancements();
        Map<AdvancementHolder, AdvancementProgress> progress = ((ClientAdvancementsAccessor) adv).telemetric$getProgress();
        for (AdvancementNode root : adv.getTree().roots()) {
            if (!root.holder().id().getPath().contains(key)) continue;
            List<Quest> out = new ArrayList<>();
            for (AdvancementNode child : root.children()) {
                AdvancementHolder h = child.holder();
                DisplayInfo d = h.value().display().orElse(null);
                if (d == null) continue;
                AdvancementProgress p = progress.get(h);
                int total = Math.max(1, h.value().requirements().size());
                int done = 0;
                if (p != null) for (String ignored : p.getCompletedCriteria()) done++;
                boolean complete = p != null && p.isDone();
                Identifier model = d.getIcon().get(DataComponents.ITEM_MODEL);
                out.add(new Quest(h.id().toString(), d.getTitle().getString().trim(),
                        objective(d.getDescription().getString()), Math.min(done, total), total, complete,
                        model == null ? null : model.toString()));
            }
            out.sort(Comparator.comparing(Quest::id));
            return out;
        }
        return null;
    }

    /** The lines after "Objective:" up to the first blank or "Reward…" line, joined; else the first non-blank line. */
    static String objective(String description) {
        String[] lines = description.split("\n");
        StringBuilder sb = new StringBuilder();
        boolean in = false;
        for (String raw : lines) {
            String l = raw.trim();
            if (!in) {
                if (l.toLowerCase().startsWith("objective:")) {
                    in = true;
                    l = l.substring("objective:".length()).trim();
                    if (l.isEmpty()) continue;
                } else continue;
            }
            if (l.isEmpty()) {
                if (sb.length() > 0) break;
                continue;
            }
            // Some quests have no blank line before the rewards ("…lower biomes\nReward 1 \n1000 Fame").
            if (l.toLowerCase().startsWith("reward")) break;
            if (sb.length() > 0) sb.append(' ');
            sb.append(l);
        }
        if (sb.length() > 0) return sb.toString();
        for (String raw : lines) if (!raw.isBlank()) return raw.trim();
        return "";
    }
}
