package dev.telemetric.command;

import dev.telemetric.Telemetric;
import dev.telemetric.game.ClientCommandAdapter;
import dev.telemetric.module.impl.visual.DungeonWaypointsModule;

import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;

/**
 * {@code /tm wp …}: Dungeon Waypoints from chat. Works on the dungeon you're in (else the one picked in the editor).
 * <ul>
 *   <li>{@code /tm wp add [name]}: waypoint on the block you look at (else the one you stand on).</li>
 *   <li>{@code /tm wp corner}: stretches the selected waypoint's box to the block you look at.</li>
 *   <li>{@code /tm wp list | select <name> | remove <name>}.</li>
 * </ul>
 */
final class WaypointCommand {

    private WaypointCommand() {}

    static void register(String root) {
        ClientCommandAdapter.own(root, "wp", WaypointCommand::help);
        ClientCommandAdapter.own(root, "wp add", r -> withModule(r, m -> m.addWaypoint(null, true)));
        ClientCommandAdapter.ownArg(root, "wp add", "name", List::of,
                (arg, r) -> withModule(r, m -> m.addWaypoint(arg, true)));
        ClientCommandAdapter.own(root, "wp corner", r -> withModule(r, DungeonWaypointsModule::cornerToLooked));
        ClientCommandAdapter.own(root, "wp list", r -> withModule(r, m -> m.list(r)));
        ClientCommandAdapter.ownArg(root, "wp select", "name", WaypointCommand::names,
                (arg, r) -> withModule(r, m -> m.selectByName(arg, r)));
        ClientCommandAdapter.ownArg(root, "wp remove", "name", WaypointCommand::names,
                (arg, r) -> withModule(r, m -> m.removeByName(arg, r)));
    }

    private static void help(Consumer<String> r) {
        r.accept("Dungeon Waypoints §8(World → Dungeon Waypoints)§7:");
        r.accept(line("/tm wp add [name]", "Waypoint on the block you look at"));
        r.accept(line("/tm wp corner", "Stretch the selected waypoint to the block you look at"));
        r.accept(line("/tm wp list", "Waypoints of this dungeon"));
        r.accept(line("/tm wp select <name>", "Select one for the editor / corner"));
        r.accept(line("/tm wp remove <name>", "Delete one"));
    }

    private static String line(String command, String description) {
        return "§8§l> §r§6" + command + " §8- §7" + description;
    }

    private static DungeonWaypointsModule module() {
        return Telemetric.get().modules().get(DungeonWaypointsModule.class);
    }

    private static Collection<String> names() {
        DungeonWaypointsModule m = module();
        return m == null ? List.of() : m.names();
    }

    private static void withModule(Consumer<String> reply, Consumer<DungeonWaypointsModule> action) {
        DungeonWaypointsModule m = module();
        if (m == null) return;
        if (!m.isEnabled()) {
            reply.accept("§cTurn on World → Dungeon Waypoints first.");
            return;
        }
        action.accept(m);
    }
}
