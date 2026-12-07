package dev.telemetric.tracking;

import dev.telemetric.data.LootTable.Drop;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Decides which drop sightings count, so one dropped item resets one pity.
 * <p>
 * A drop is seen twice: the glow scan (the dropped item entity) and the server's drop line. They can disagree on a
 * shiny: the dropped entity of a shiny can carry the normal item model, while the chat line says {@code …-shiny}.
 * So the chat line wins: a glow sighting waits {@link #GLOW_WAIT_MS}, and a chat line for the same item (normal or
 * shiny) in that time replaces it. A glow sighting of an item already counted (either variant) is dropped.
 * Pure logic, no game calls, times passed in.
 */
final class DropDedup {

    /** A glow sighting waits this long for the item's chat line before it counts on its own. */
    static final long GLOW_WAIT_MS = 5_000;
    /** The same item seen again within this long is the same drop. */
    static final long SAME_DROP_MS = 60_000;

    private record Pending(Drop drop, long at) {}

    /** Glow sightings waiting for their chat line, by {@link #itemKey}. */
    private final Map<String, Pending> pending = new HashMap<>();
    /** Counted drops by {@link #itemKey}: the drop key that counted and when. */
    private final Map<String, Long> countedAt = new HashMap<>();
    private final Map<String, String> countedKey = new HashMap<>();

    /** The normal drop's key for either variant, so a shiny and its normal item share it. */
    static String itemKey(Drop d) {
        String k = d.key();
        return d.shiny() && k.endsWith("-shiny") ? k.substring(0, k.length() - "-shiny".length()) : k;
    }

    /** A glowing dropped item: queued, unless that item (either variant) was counted recently or is already queued. */
    void glow(Drop d, long now) {
        expire(now);
        String item = itemKey(d);
        if (countedAt.containsKey(item)) return;
        pending.putIfAbsent(item, new Pending(d, now));
    }

    /**
     * A drop line: the drop to count, or null if this exact drop was already counted. A queued glow sighting of the same
     * item is dropped (the chat line knows whether it's shiny).
     */
    Drop chat(Drop d, long now) {
        expire(now);
        String item = itemKey(d);
        pending.remove(item);
        if (d.key().equals(countedKey.get(item))) return null;
        count(item, d, now);
        return d;
    }

    /** Glow sightings whose wait is over, to count now (oldest first). */
    List<Drop> due(long now) {
        List<Drop> out = new ArrayList<>();
        for (Iterator<Map.Entry<String, Pending>> it = pending.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Pending> e = it.next();
            if (now - e.getValue().at() < GLOW_WAIT_MS) continue;
            it.remove();
            count(e.getKey(), e.getValue().drop(), now);
            out.add(e.getValue().drop());
        }
        return out;
    }

    private void count(String item, Drop d, long now) {
        countedAt.put(item, now);
        countedKey.put(item, d.key());
    }

    private void expire(long now) {
        countedAt.entrySet().removeIf(e -> {
            boolean old = now - e.getValue() > SAME_DROP_MS;
            if (old) countedKey.remove(e.getKey());
            return old;
        });
    }
}
