package dev.telemetric.module.impl.test;

import dev.telemetric.ui.test.RealmToolsScreen.Tab;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.KeybindSetting;
import dev.telemetric.testtools.RealmCatalog;
import dev.telemetric.ui.test.RealmToolsScreen;

/**
 * Test → Item Explorer (needs permission for {@code /realm item get}): every item of {@code /realm item list} with search, get any of them.
 * Clicking the row opens it. See {@code docs/test.md}.
 */
public final class ItemExplorerModule extends Module {

    private final KeybindSetting openKey = add(new KeybindSetting("Open Explorer", "Key that opens the Item Explorer",
            KeybindSetting.NONE).onPress(ItemExplorerModule::open));

    public ItemExplorerModule() {
        super("Item Explorer", "Every /realm item: browse, search and get them", Category.TEST, false);
        add(new ActionSetting("Open Item Explorer", "Browse every item of /realm item list", ItemExplorerModule::open));
        add(new ActionSetting("Reload Lists", "Ask the server for /realm item list and trait list again",
                RealmCatalog::refresh));
    }

    private static void open() {
        RealmToolsScreen.open(RealmToolsScreen.Tab.ITEMS);
    }

    @Override
    public Runnable clickAction() {
        return ItemExplorerModule::open;
    }

    @Override
    public boolean isVisibleInGui() {
        return Tab.ITEMS.allowed();
    }

    @Override
    public void onPostInit() {
        RealmCatalog.register();
    }
}
