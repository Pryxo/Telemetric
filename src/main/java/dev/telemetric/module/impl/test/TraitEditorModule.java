package dev.telemetric.module.impl.test;

import dev.telemetric.Telemetric;
import dev.telemetric.ui.test.RealmToolsScreen.Tab;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.GroupSetting;
import dev.telemetric.setting.impl.KeybindSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.testtools.TraitApplier;
import dev.telemetric.ui.test.RealmToolsScreen;

/**
 * Test → Trait Editor (needs permission for {@code /realm item trait set}): pick a UT item from your inventory and set each of its 3 trait slots to
 * any trait of {@code /realm item trait list}. Clicking the row opens it. The settings loosen the editor's own checks
 * (the server may still refuse) and tune how traits are listed and applied. See {@code docs/test.md}.
 */
public final class TraitEditorModule extends Module {

    private final KeybindSetting openKey = add(new KeybindSetting("Open Editor", "Key that opens the Trait Editor",
            KeybindSetting.NONE).onPress(TraitEditorModule::open));

    // ---- what may be edited
    private final GroupSetting rules = add(new GroupSetting("Rules", "Loosen the editor's checks (the server may still refuse)"));
    public final BooleanSetting incompatible = add(rules.child(new BooleanSetting("Allow Incompatible Traits",
            "List traits of every item kind (weapon, armour, ability) for any item, not only the ones that fit it", false)));
    public final BooleanSetting anySlot = add(rules.child(new BooleanSetting("Allow Any Slot",
            "List traits of every slot in each slot (a slot 3 trait in slot 1, …)", false)));
    public final BooleanSetting nonUt = add(rules.child(new BooleanSetting("Allow Non-UT Items",
            "Edit any Telos item, not only UT items", false)));
    public final BooleanSetting anyOrder = add(rules.child(new BooleanSetting("Ignore Slot Order",
            "Let a slot be set while the slots before it are empty", false)));
    public final BooleanSetting keepLater = add(rules.child(new BooleanSetting("Keep Later Slots",
            "Removing a slot keeps the slots after it (needs Ignore Slot Order)", false).visibleWhen(anyOrder::get)));

    // ---- trait list
    private final GroupSetting list = add(new GroupSetting("Trait List", "How the trait list on the right looks"));
    public final ModeSetting sort = add(list.child(new ModeSetting("Sort", "Order of the trait list",
            "Server", "Server", "Name", "Kind")));
    public final BooleanSetting hideNegative = add(list.child(new BooleanSetting("Hide Negative Traits",
            "Hide the negative_… traits", false)));
    public final BooleanSetting showKind = add(list.child(new BooleanSetting("Show Kind",
            "Show the trait's kind and slot next to its name (weapon · 1)", false)));
    public final BooleanSetting showIds = add(list.child(new BooleanSetting("Show Trait IDs",
            "Show trait ids instead of names", false)));

    // ---- inventory
    private final GroupSetting inv = add(new GroupSetting("Inventory", "The item grid on the left"));
    public final BooleanSetting hideLocked = add(inv.child(new BooleanSetting("Hide Non-Editable Items",
            "Hide items that can't be edited instead of dimming them", false)));

    // ---- applying
    private final GroupSetting applying = add(new GroupSetting("Applying", "How changes are sent to the server"));
    public final BooleanSetting autoApply = add(applying.child(new BooleanSetting("Auto Apply",
            "Apply as soon as you pick a trait (no Apply click)", false)));
    public final BooleanSetting confirmClear = add(applying.child(new BooleanSetting("Confirm Clear All",
            "Clear All needs a second click", true)));
    public final NumberSetting delay = add(applying.child(new NumberSetting("Command Delay",
            "Extra ticks to wait between two trait commands", 0, 0, 20, 1).withSuffix(" t")));
    public final NumberSetting timeout = add(applying.child(new NumberSetting("Answer Timeout",
            "Ticks to wait for the server's answer before giving up", 60, 20, 200, 10).withSuffix(" t")));
    public final BooleanSetting showAnswers = add(applying.child(new BooleanSetting("Show Server Answers",
            "Keep the server's \"Set trait …\" answers in chat", false)));
    public final BooleanSetting toast = add(applying.child(new BooleanSetting("Done Toast",
            "Show a toast when the traits are updated", true)));
    public final BooleanSetting closeAfter = add(applying.child(new BooleanSetting("Close After Apply",
            "Close the editor once the traits are updated", false)));

    public TraitEditorModule() {
        super("Trait Editor", "Change the traits of your UT items", Category.TEST, false);
        add(new ActionSetting("Open Trait Editor", "Set every trait slot of an item", TraitEditorModule::open));
    }

    /** The module (its settings drive the editor and {@link TraitApplier}). */
    public static TraitEditorModule get() {
        return Telemetric.get().modules().get(TraitEditorModule.class);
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
