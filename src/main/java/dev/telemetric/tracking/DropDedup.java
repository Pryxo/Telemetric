package dev.telemetric.tracking;

import dev.telemetric.data.LootTable.Drop;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Decides which drop sightings count, so each dropped item resets its pity once.
 * <p>
 * An item can be seen by the glow scan (the dropped item entity, again by each later bag's scan) and by the server's
 * {@code got} line. The glow scan carries the item's unique id ({@code realm:data_uuid}), so one item is never counted
 * twice by it, while two copies of the same drop in one bag (say a shiny and a normal Leafal Force, or
 * two normal ones) each count. A {@code got} line and an item sighting of the <i>same</i> drop (exact key: a shiny
 * and its normal item are different drops) within {@link #SAME_DROP_MS} are one drop, whichever came first.
 * Pure logic, no game calls, times passed in.
 */
final class DropDedup {

    /** A got line and an item sighting of the same drop this close together are the same drop. */
    static final long SAME_DROP_MS = 60_000;

    /** One counted drop: whether an item sighting and / or a got line stood for it. */
    private static final class Counted {
        final long at;
        boolean item, line;

        Counted(long at, boolean item, boolean line) {
            this.at = at;
            this.item = item;
            this.line = line;
        }
    }

    /** Counted drops by exact drop key, oldest first. */
    private final Map<String, List<Counted>> counted = new HashMap<>();
    /** Item ids already seen glowing, with when. */
    private final Map<String, Long> seenItems = new HashMap<>();

    /**
     * A glowing dropped item, {@code itemId} = its unique id. The drop to count, or null (this item was already seen,
     * or a got line already counted this drop).
     */
    Drop glow(Drop d, String itemId, long now) {
        expire(now);
        if (itemId != null && seenItems.putIfAbsent(itemId, now) != null) return null;
        List<Counted> list = counted.computeIfAbsent(d.key(), k -> new ArrayList<>());
        for (Counted c : list) {
            if (c.line && !c.item) {
                c.item = true;
                return null;
            }
        }
        list.add(new Counted(now, true, false));
        return d;
    }

    /** A got line: the drop to count, or null if an item sighting of the same drop already counted it. */
    Drop chat(Drop d, long now) {
        expire(now);
        List<Counted> list = counted.computeIfAbsent(d.key(), k -> new ArrayList<>());
        for (Counted c : list) {
            if (c.item && !c.line) {
                c.line = true;
                return null;
            }
        }
        list.add(new Counted(now, false, true));
        return d;
    }

    private void expire(long now) {
        for (Iterator<List<Counted>> it = counted.values().iterator(); it.hasNext(); ) {
            List<Counted> list = it.next();
            list.removeIf(c -> now - c.at > SAME_DROP_MS);
            if (list.isEmpty()) it.remove();
        }
        // item ids stay longer: an item still on the ground is scanned again by a later bag
        seenItems.values().removeIf(at -> now - at > 10 * SAME_DROP_MS);
    }
}
