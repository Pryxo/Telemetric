package dev.telemetric.module.impl.test;

import dev.telemetric.ui.test.RealmToolsScreen.Tab;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.KeybindSetting;
import dev.telemetric.testtools.TraitApplier;
import dev.telemetric.ui.test.RealmToolsScreen;

/**
 * Test → Trait Editor (needs permission for {@code /realm item trait set}): pick a UT item from your inventory and set each of its 3 trait slots to
 * any trait of {@code /realm item trait list}. Clicking the row opens it. See {@code docs/test.md}.
 */
public final class TraitEditorModule extends Module {

    private final KeybindSetting openKey = add(new KeybindSetting("Open Editor", "Key that opens the Trait Editor",
            KeybindSetting.NONE).onPress(TraitEditorModule::open));

    public TraitEditorModule() {
        super("Trait Editor", "Change the traits of your UT items", Category.TEST, false);
        add(new ActionSetting("Open Trait Editor", "Set every trait slot of an item", TraitEditorModule::open));
    }

    private static void open() {
        RealmToolsScreen.open(RealmToolsScreen.Tab.TRAITS);
    }

    @Override
    public Runnable clickAction() {
        return TraitEditorModule::open;
    }

    @Override
    public boolean isVisibleInGui() {
        return Tab.TRAITS.allowed();
    }

    @Override
    public void onTick() {
        TraitApplier.tick();
    }
}
