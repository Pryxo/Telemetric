package dev.telemetric.testtools;

import dev.telemetric.chat.ChatBus;
import dev.telemetric.chat.ChatPattern;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.game.RealmItemAdapter;
import dev.telemetric.game.RealmItemAdapter.RealmItem;
import dev.telemetric.module.impl.test.TraitEditorModule;
import dev.telemetric.ui.notification.Toasts;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Applies Trait Editor changes with {@code /realm item trait set <trait>} / {@code clear}, which edit the held item.
 * The server only takes a slot once the slots before it have a trait, so traits are set slot 1 → 3, one command at a
 * time: each waits for "Set trait … on held item." (hidden) before the next is sent. Driven by {@link #tick()}.
 */
public final class TraitApplier {

    /** Ticks to wait after switching the held item before the first command (the game sends the slot on its tick). */
    private static final int HOLD_TICKS = 3;

    private static final ChatPattern SET = ChatPattern.builder("realm trait set",
            "Set trait (?<id>telos:[a-z0-9_/]+) on held item\\.").anyRuns().build();
    private static final ChatPattern CLEARED = ChatPattern.builder("realm trait clear",
            "Cleared all traits from held item\\.").anyRuns().build();
    private static final ChatPattern ERROR = ChatPattern.builder("command internal error",
            "An internal error occurred while attempting to perform this command\\.").anyRuns().build();

    private static final Deque<String> commands = new ArrayDeque<>();
    private static int targetSlot = -1;
    private static String targetUuid = "";
    private static int wait;
    private static boolean awaiting;
    private static String status = "";
    private static boolean busy;
    private static int finished;

    private TraitApplier() {}

    static void register() {
        ChatBus.on(SET, m -> answered(true));
        ChatBus.on(CLEARED, m -> answered(true));
        ChatBus.on(ERROR, m -> {
            if (awaiting) answered(false);
        });
        // gone from All Chat too: the editor shows the progress (unless Show Server Answers is on)
        ChatBus.replace(SET, m -> busy && !opts().showAnswers.get());
        ChatBus.replace(CLEARED, m -> busy && !opts().showAnswers.get());
        ChatBus.replace(ERROR, m -> busy);
    }

    private static TraitEditorModule opts() {
        return TraitEditorModule.get();
    }

    public static boolean busy() {
        return busy;
    }

    /** Counts finished applies (the editor watches it for Close After Apply). */
    public static int finished() {
        return finished;
    }

    /** What the applier is doing ("" when idle). */
    public static String status() {
        return status;
    }

    /**
     * Plans the commands that turn {@code item}'s traits into {@code wanted} (trait ids with {@code telos:}, null = no
     * trait; index = slot). Returns an error text, or null if it started (or there was nothing to change).
     */
    public static String apply(RealmItem item, String[] wanted) {
        if (busy) return "Still applying the last change";
        TraitEditorModule o = opts();
        if (!item.editable() && !o.nonUt.get()) return "Only UT items take traits";
        int last = -1;
        boolean gaps = false;
        for (int i = 0; i < wanted.length; i++) {
            if (wanted[i] == null) continue;
            if (last != i - 1) {
                if (!o.anyOrder.get()) return "Slot " + i + " needs a trait first (slots fill in order)";
                gaps = true;
            }
            last = i;
        }
        List<String> current = new ArrayList<>();
        for (String t : item.traits()) current.add(t.startsWith("telos:") ? t : "telos:" + t);
        boolean removes = false;
        for (int i = 0; i < current.size() && i < wanted.length; i++) if (wanted[i] == null) removes = true;
        commands.clear();
        if (removes || gaps) {
            commands.add("realm item trait clear");
            for (int i = 0; i <= last; i++) if (wanted[i] != null) commands.add("realm item trait set " + wanted[i]);
        } else {
            for (int i = 0; i <= last; i++) {
                String now = i < current.size() ? current.get(i) : null;
                if (!wanted[i].equals(now)) commands.add("realm item trait set " + wanted[i]);
            }
        }
        if (commands.isEmpty()) return null;
        start(item);
        return null;
    }

    /** {@code /realm item trait clear} on {@code item}. */
    public static String clear(RealmItem item) {
        if (busy) return "Still applying the last change";
        commands.clear();
        commands.add("realm item trait clear");
        start(item);
        return null;
    }

    private static void start(RealmItem item) {
        busy = true;
        awaiting = false;
        targetSlot = item.slot();
        targetUuid = item.uuid();
        boolean inHand = item.slot() == RealmItemAdapter.selectedSlot();
        if (!inHand && !RealmItemAdapter.hold(item.slot())) {
            stop("Can't move that item to your hand right now");
            return;
        }
        if (item.slot() >= RealmItemAdapter.HOTBAR) targetSlot = RealmItemAdapter.selectedSlot(); // swapped into the hotbar
        wait = inHand ? 0 : HOLD_TICKS;
        status = "Applying…";
    }

    /** Called every client tick (Trait Editor module). */
    public static void tick() {
        if (!busy) return;
        if (wait > 0) {
            wait--;
            if (wait == 0 && awaiting) {
                awaiting = false;
                stop("No answer from the server");
            }
            return;
        }
        if (awaiting) return;
        if (commands.isEmpty()) {
            busy = false;
            status = "";
            finished++;
            if (opts().toast.get()) Toasts.success("Traits updated");
            return;
        }
        RealmItem held = RealmItemAdapter.at(RealmItemAdapter.selectedSlot());
        if (RealmItemAdapter.selectedSlot() != targetSlot || held == null || !held.uuid().equals(targetUuid)) {
            stop("The item isn't in your hand anymore");
            return;
        }
        String cmd = commands.poll();
        status = cmd.endsWith("clear") ? "Clearing traits…" : "Setting " + cmd.substring(cmd.lastIndexOf('/') + 1) + "…";
        PlayerAdapter.sendCommand(cmd);
        awaiting = true;
        wait = opts().timeout.getInt();
    }

    private static void answered(boolean ok) {
        if (!busy || !awaiting) return;
        awaiting = false;
        wait = opts().delay.getInt(); // Command Delay before the next one
        if (!ok) stop("The server refused that trait");
    }

    private static void stop(String error) {
        commands.clear();
        busy = false;
        awaiting = false;
        status = "";
        Toasts.error(error);
    }
}
