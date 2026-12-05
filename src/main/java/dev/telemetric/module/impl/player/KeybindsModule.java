package dev.telemetric.module.impl.player;

import dev.telemetric.data.TelosData;
import dev.telemetric.game.DungeonAdapter;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.game.TelosServer;
import dev.telemetric.input.InputUtil;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.GroupSetting;
import dev.telemetric.setting.impl.KeybindSetting;
import dev.telemetric.ui.notification.Toasts;
import dev.telemetric.ui.realm.RealmSelectorScreen;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Player → Keybinds: keys for Telos commands and menus, plus the Realm Selector ({@code ui/realm/RealmSelectorScreen}).
 * Leaving a dungeon through the selector takes three presses within {@link #CONFIRM_MS} ms. You can add a command key
 * with one {@link #command} line.
 */
public class KeybindsModule extends Module {

    private static final long CONFIRM_MS = 5000;
    private static final int DUNGEON_PRESSES = 3;

    /** Hub-row buttons of the selector that can be hidden: button name → its "Show …" toggle. */
    private final Map<String, BooleanSetting> showButtons = new LinkedHashMap<>();

    // A group, not loose settings: loose settings (incl. the module's Bind) form the Settings window's own "General"
    // tab, so no group may be named "General". Setting names (= config keys) stay the same.
    private final GroupSetting realms = add(new GroupSetting("Realms", "Realm Selector key and which buttons it shows"));
    private final KeybindSetting realmSelector = add(realms.child(new KeybindSetting("Realm Selector",
            "Opens the realm selector (3 presses inside a dungeon)", InputUtil.KEY_C).onPress(this::openRealmSelector)));
    private final BooleanSetting regionSwitch = add(realms.child(new BooleanSetting("Region Switch",
            "Realm Selector: your ping above your region, double-click a region to switch to it via /locations (no resource pack reload)", true)));

    {
        for (String b : new String[]{"Tutorial", "Hub-1", "Hub-2", "Hub-3", "Missions"}) {
            showButtons.put(b, add(realms.child(new BooleanSetting("Show " + b,
                    "Realm Selector: show the " + b + " button (if that server is online)", true))));
        }
    }

    // Settings render in registration order, so each group is added right before its own keys.
    {
        // Loose (no group): lands in the window's own General tab next to the module Bind.
        add(new KeybindSetting("Teleport to Spawn", "Runs /spawn", KeybindSetting.NONE)
                .onPress(() -> PlayerAdapter.sendCommand("spawn")));

        GroupSetting menus = add(new GroupSetting("Menus", "Open Telos menus"));
        command(menus, "Bosses Menu", "bosses", KeybindSetting.NONE);
        command(menus, "Mounts Menu", "mounts", KeybindSetting.NONE);
        command(menus, "Pets Menu", "pets", KeybindSetting.NONE);
        command(menus, "Backpack", "backpack", KeybindSetting.NONE);
        command(menus, "Spawn Mount", "spawnmount", InputUtil.KEY_V);
        command(menus, "Use Sticker", "showtheselectedsticker", KeybindSetting.NONE);

        GroupSetting toggles = add(new GroupSetting("Toggles", "Show / hide things for yourself"));
        command(toggles, "Toggle Mounts", "togglemounts", KeybindSetting.NONE);
        command(toggles, "Toggle Pets", "togglepets", KeybindSetting.NONE);
        command(toggles, "Toggle Players", "toggleplayers", KeybindSetting.NONE);
        command(toggles, "Toggle Stickers", "togglestickers", KeybindSetting.NONE);

        GroupSetting supporter = add(new GroupSetting("Supporter", "Commands for supporter ranks"));
        command(supporter, "Stash", "stash", KeybindSetting.NONE);
        command(supporter, "Teleport to Centre", "centre", KeybindSetting.NONE);
        command(supporter, "Auction House", "auction", KeybindSetting.NONE);
        command(supporter, "Guilds Menu", "guilds", KeybindSetting.NONE);
        command(supporter, "Reskin Menu", "reskin", KeybindSetting.NONE);
        command(supporter, "Reroll Traits", "reroll", KeybindSetting.NONE);
        command(supporter, "Fragments", "fragments", KeybindSetting.NONE);
    }

    private int presses;
    private long firstPress;
    private String currentRealm, previousRealm;

    public KeybindsModule() {
        super("Keybinds", "Keys for Telos commands, menus and the realm selector", Category.MISC);
    }

    /** One key that runs {@code /command} (no leading slash), shown in {@code group}. */
    private void command(GroupSetting group, String name, String command, int defaultKey) {
        add(group.child(new KeybindSetting(name, "Runs /" + command, defaultKey)
                .onPress(() -> PlayerAdapter.sendCommand(command))));
    }

    /** Remembers your region (for the selector right after a join) and the realm before this one for "Previous" (only real realms and hubs, not dungeon servers). */
    @Override
    public void onTick() {
        TelosServer s = TelosServer.current();
        RealmSelectorScreen.rememberRegion(s);
        if (s == null || !TelosData.REALMS.get().isKnown(s.realm()) || s.realm().equalsIgnoreCase(currentRealm)) return;
        if (currentRealm != null) previousRealm = currentRealm;
        currentRealm = s.realm();
    }

    private void openRealmSelector() {
        if (DungeonAdapter.isInDungeon()) {
            long now = System.currentTimeMillis();
            if (now - firstPress > CONFIRM_MS) {
                presses = 0;
                firstPress = now;
            }
            if (++presses < DUNGEON_PRESSES) {
                int left = DUNGEON_PRESSES - presses;
                Toasts.error("You are in a dungeon — press " + left + " more time" + (left == 1 ? "" : "s") + " to leave");
                return;
            }
            presses = 0;
        }
        Set<String> hidden = new HashSet<>();
        showButtons.forEach((name, show) -> {
            if (!show.get()) hidden.add(name.toLowerCase(Locale.ROOT));
        });
        RealmSelectorScreen.open(previousRealm, regionSwitch.get(), hidden);
    }
}
