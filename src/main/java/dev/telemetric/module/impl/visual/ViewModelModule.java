package dev.telemetric.module.impl.visual;

import dev.telemetric.game.ViewModelAdapter;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.Setting;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.EnumSetting;
import dev.telemetric.setting.impl.GroupSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.setting.impl.TextSetting;
import dev.telemetric.ui.notification.Toasts;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Moves, rotates and scales your first-person hands and held items, and switches parts of the vanilla hand animations
 * off (swing, equip, attack-cooldown dip). Also scales the items players hold in third person. Idea based on I-No-oNe's View-Model mod; own implementation.
 */
public final class ViewModelModule extends Module {

    public enum ApplyTo implements EnumSetting.Nameable {
        BOTH("Arm + Item"), ITEM("Item Only"), ARM("Arm Only");

        private final String label;

        ApplyTo(String label) {
            this.label = label;
        }

        @Override
        public String displayName() {
            return label;
        }
    }

    private final List<NumberSetting> transforms = new ArrayList<>();

    private final EnumSetting<ApplyTo> applyTo = add(new EnumSetting<>("Apply To",
            "What the position/rotation/scale moves: the held item, the bare arm, or both", ApplyTo.BOTH));

    private final GroupSetting mainGroup = add(new GroupSetting("Main Hand", "Position, rotation and size of your main hand"));
    private final Hand main = new Hand(mainGroup, "Main");

    private final BooleanSetting mirror = add(new BooleanSetting("Mirror Off Hand",
            "The off hand copies the main hand's values, mirrored to the other side", true));

    private final GroupSetting offGroup = add(new GroupSetting("Off Hand", "Position, rotation and size of your off hand")
            .visibleWhen(() -> !mirror.get()));
    private final Hand off = new Hand(offGroup, "Off");

    private final ActionSetting reset = add(new ActionSetting("Reset Hands",
            "Puts both hands back to the vanilla position, rotation and size",
            () -> transforms.forEach(Setting::reset)));

    private final GroupSetting animations = add(new GroupSetting("Animations", "Swing and equip animations"));
    private final NumberSetting swingSpeed = add(animations.child(new NumberSetting("Swing Speed",
            "How fast your arm swings (visual only, doesn't change attack speed)", 100, 25, 300, 5).withSuffix("%")));
    private final BooleanSetting noSwing = add(animations.child(new BooleanSetting("No Swing",
            "Your hand stays still when you attack or use items", false)));
    private final BooleanSetting noEquip = add(animations.child(new BooleanSetting("No Equip Animation",
            "A new item appears instantly instead of lowering and raising the hand", false)));
    private final BooleanSetting noAttackDip = add(animations.child(new BooleanSetting("No Cooldown Dip",
            "The hand doesn't sink after an attack while the attack cooldown recharges", false)));

    private final GroupSetting thirdPerson = add(new GroupSetting("Third Person",
            "Size of held items on player models (F5 view and other players)"));
    private final NumberSetting myMain = add(thirdPerson.child(itemScale("My Item Scale", "My Main Hand",
            "Size of the item in your main hand, seen in third person")));
    private final NumberSetting myOff = add(thirdPerson.child(itemScale("My Off Hand Item Scale", "My Off Hand",
            "Size of the item in your off hand, seen in third person")));
    private final NumberSetting otherMain = add(thirdPerson.child(itemScale("Others Item Scale",
            "Others' Main Hand", "Size of the item in other players' main hand")));
    private final NumberSetting otherOff = add(thirdPerson.child(itemScale("Others Off Hand Item Scale",
            "Others' Off Hand", "Size of the item in other players' off hand")));

    private static NumberSetting itemScale(String name, String label, String description) {
        return new NumberSetting(name, description, 1, 0.1, 10, 0.05).withSuffix("x").withLabel(label);
    }

    // ---- item whitelist (same pattern as Ready Alerts' "Add Item": scan picker + fixed slots of item names) ----

    private static final int WHITELIST_SLOTS = 12;
    private static final long SCAN_MS = 500;
    private static final String PICK = "Choose…", NONE = "No items found";

    private final GroupSetting whitelistGroup = add(new GroupSetting("Item Whitelist",
            "Only move/rotate/scale the hand for certain items"));
    private final BooleanSetting whitelistOn = add(whitelistGroup.child(new BooleanSetting("Only Listed Items",
            "Position, rotation and size only apply while the hand holds a listed item (matched by name); "
                    + "other items and the bare arm stay vanilla", false)));
    private final ModeSetting addItem = add(whitelistGroup.child(new ModeSetting("Whitelist Add Item",
            "Scans your hands and inventory. Pick an item to add it to the whitelist", PICK, this::scanOptions)
            .withLabel("Add Item").searchable().notPersistent()));
    /** Item names, blank = free slot. Each has a Remove button labelled with the name. */
    private final List<TextSetting> whitelist = new ArrayList<>(WHITELIST_SLOTS);

    private List<String> scanned = List.of(PICK);
    private long scannedAt;

    {
        for (int i = 1; i <= WHITELIST_SLOTS; i++) {
            TextSetting item = add(whitelistGroup.child(new TextSetting("Whitelist Item " + i,
                    "Name of a whitelisted item", "", 64).visibleWhen(() -> false)));
            ActionSetting remove = new ActionSetting("Whitelist Remove " + i, "Remove this item from the whitelist",
                    item::reset) {
                @Override
                public String getLabel() {
                    return "Remove " + item.get();
                }
            };
            add(whitelistGroup.child(remove.visibleWhen(() -> !item.get().isBlank())));
            whitelist.add(item);
        }
        addItem.onChange(v -> {
            if (PICK.equals(v)) return;
            if (!NONE.equals(v)) addWhitelisted(v);
            addItem.set(PICK);
        });
    }

    private final GroupSetting hide = add(new GroupSetting("Hide", "Hide hands in some situations"));
    private final BooleanSetting hideEmpty = add(hide.child(new BooleanSetting("Hide Empty Hand",
            "Don't draw your bare arm when you hold nothing", false)));
    private final BooleanSetting hideOff = add(hide.child(new BooleanSetting("Hide Off Hand",
            "Never draw the off hand or what it holds", false)));
    private final BooleanSetting hideTitles = add(hide.child(new BooleanSetting("Hide During Telos Titles",
            "Hide both hands while Telos covers the screen (black fade, white flash, TV static)", true)));

    public ViewModelModule() {
        super("View Model", "Move, rotate and scale your hands and held items; tweak hand animations", Category.PLAYER);
        List<Setting<?>> watched = new ArrayList<>(transforms);
        watched.addAll(List.of(applyTo, mirror, swingSpeed, noSwing, noEquip, noAttackDip,
                hideEmpty, hideOff, hideTitles, myMain, myOff, otherMain, otherOff, whitelistOn));
        watched.addAll(whitelist);
        syncOn(this::sync, watched.toArray(Setting[]::new));
    }

    private void addWhitelisted(String name) {
        for (TextSetting t : whitelist) {
            if (t.get().equalsIgnoreCase(name)) return;
        }
        for (TextSetting t : whitelist) {
            if (!t.get().isBlank()) continue;
            t.set(name);
            scannedAt = 0;
            Toasts.success("Added " + name + " to the View Model whitelist");
            return;
        }
        Toasts.error("All " + WHITELIST_SLOTS + " whitelist slots are in use (remove one first)");
    }

    /** "Choose…", then every item name on the player that isn't listed yet (re-scanned at most every half second). */
    private List<String> scanOptions() {
        long now = System.currentTimeMillis();
        if (now - scannedAt < SCAN_MS) return scanned;
        scannedAt = now;
        List<String> list = new ArrayList<>();
        list.add(PICK);
        for (String name : ViewModelAdapter.carriedItemNames()) {
            boolean listed = false;
            for (TextSetting t : whitelist) listed |= t.get().equalsIgnoreCase(name);
            if (!listed) list.add(name);
        }
        if (list.size() == 1) list.add(NONE);
        scanned = list;
        return list;
    }

    /** Lower-case names, or empty when the whitelist is off (= every item). */
    private Set<String> whitelistKeys() {
        if (!whitelistOn.get()) return Set.of();
        Set<String> keys = new HashSet<>();
        for (TextSetting t : whitelist) {
            if (!t.get().isBlank()) keys.add(t.get().trim().toLowerCase(Locale.ROOT));
        }
        return keys;
    }

    private void sync() {
        if (!isEnabled()) {
            ViewModelAdapter.setRules(null);
            return;
        }
        ViewModelAdapter.Transform m = main.transform();
        ViewModelAdapter.setRules(new ViewModelAdapter.Rules(m, mirror.get() ? m : off.transform(),
                switch (applyTo.get()) {
                    case BOTH -> ViewModelAdapter.Target.BOTH;
                    case ITEM -> ViewModelAdapter.Target.ITEM;
                    case ARM -> ViewModelAdapter.Target.ARM;
                },
                swingSpeed.getFloat() / 100f, noSwing.get(), noEquip.get(), noAttackDip.get(),
                hideEmpty.get(), hideOff.get(), hideTitles.get(), myMain.getFloat(), myOff.getFloat(),
                otherMain.getFloat(), otherOff.getFloat(), whitelistOn.get(), whitelistKeys()));
    }

    /** The seven sliders of one hand, inside its group. */
    private final class Hand {
        final NumberSetting x, y, z, pitch, yaw, roll, scale;

        Hand(GroupSetting group, String prefix) {
            x = slider(group, prefix + " X", "Position X", "Left (−) / right (+); mirrored for the left arm",
                    0, -1.5, 1.5, 0.01, "");
            y = slider(group, prefix + " Y", "Position Y", "Down (−) / up (+)", 0, -1.5, 1.5, 0.01, "");
            z = slider(group, prefix + " Z", "Position Z", "Closer (+) / further away (−)", 0, -1.5, 1.5, 0.01, "");
            pitch = slider(group, prefix + " Pitch", "Rotation X", "Tilt forward/back", 0, -180, 180, 1, "°");
            yaw = slider(group, prefix + " Yaw", "Rotation Y", "Turn left/right", 0, -180, 180, 1, "°");
            roll = slider(group, prefix + " Roll", "Rotation Z", "Roll sideways", 0, -180, 180, 1, "°");
            scale = slider(group, prefix + " Scale", "Scale", "Size of the hand and item", 1, 0.1, 10, 0.05, "x");
        }

        private NumberSetting slider(GroupSetting group, String name, String label, String description,
                                     double def, double min, double max, double step, String suffix) {
            NumberSetting s = add(group.child(new NumberSetting(name, description, def, min, max, step)
                    .withSuffix(suffix).withLabel(label)));
            transforms.add(s);
            return s;
        }

        ViewModelAdapter.Transform transform() {
            return new ViewModelAdapter.Transform(x.getFloat(), y.getFloat(), z.getFloat(),
                    pitch.getFloat(), yaw.getFloat(), roll.getFloat(), scale.getFloat());
        }
    }
}
