package dev.telemetric.input;

import dev.telemetric.module.Module;
import dev.telemetric.module.ModuleManager;
import dev.telemetric.module.impl.misc.InterfaceModule;
import dev.telemetric.setting.Setting;
import dev.telemetric.setting.impl.KeybindSetting;
import dev.telemetric.ui.notification.Toasts;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Fires keys on their rising edge. It's polled once per client tick, and only while no screen is open, so typing in
 * chat never triggers anything.
 * <ul>
 *   <li>A module's {@code Bind} toggles the module.</li>
 *   <li>An <b>action key</b> ({@link KeybindSetting#onPress}) runs its action while its module is enabled (always for non-toggleable modules)
 *       (e.g. Hide Armor → Toggle Hiding).</li>
 * </ul>
 * <b>Combos</b> ({@link KeybindSetting#getModifiers()}, e.g. Mouse 5 + 1) fire when the main key goes down while all
 * modifiers are held. While a combo is held its main key is hidden from vanilla ({@link #blocksVanilla}), so 1 doesn't
 * switch the hotbar slot; pressed alone, 1 works as usual. A plain bind on a key doesn't fire while a combo on that
 * key is held (the more specific bind wins).
 */
public final class ModuleKeyHandler {

    private static ModuleKeyHandler instance;

    private final ModuleManager modules;
    private final Set<Integer> heldLastTick = new HashSet<>();
    private boolean screenWasOpen;

    public ModuleKeyHandler(ModuleManager modules) {
        this.modules = modules;
        instance = this;
    }

    /** Every bind that can currently fire (module binds of toggleable modules + action keys of active modules). */
    private List<KeybindSetting> activeBinds() {
        List<KeybindSetting> out = new ArrayList<>();
        for (Module module : modules.getModules()) {
            if (module.isToggleable() && module.getBind().isBound()) out.add(module.getBind());
            if (module.isToggleable() && !module.isEnabled()) continue; // non-toggleable: always (like onTick)
            for (Setting<?> s : module.getSettings()) {
                if (s instanceof KeybindSetting key && key.getPressAction() != null && key.isBound()) out.add(key);
            }
        }
        return out;
    }

    private static boolean comboHeld(List<KeybindSetting> binds, int key) {
        for (KeybindSetting b : binds) {
            if (b.isCombo() && b.get() == key && b.modifiersHeld()) return true;
        }
        return false;
    }

    /**
     * True if vanilla should ignore a press of {@code key} (InputUtil code): a combo with that main key has all its
     * modifiers held and no screen is open. Called from the KeyMapping mixin.
     */
    public static boolean blocksVanilla(int key) {
        ModuleKeyHandler h = instance;
        if (h == null || key < 0 || InputUtil.isScreenOpen()) return false;
        return comboHeld(h.activeBinds(), key);
    }

    public void tick() {
        if (InputUtil.isScreenOpen()) {
            heldLastTick.clear();
            screenWasOpen = true;
            return;
        }
        // First tick after a screen closed: a key still held from closing it (e.g. M closing the map) is not a press.
        boolean fire = !screenWasOpen;
        screenWasOpen = false;
        Set<Integer> heldNow = new HashSet<>();
        List<KeybindSetting> binds = activeBinds();
        List<Runnable> toRun = new ArrayList<>();
        for (Module module : modules.getModules()) {
            if (module.isToggleable() && module.getBind().isBound()) {
                if (triggered(module.getBind(), binds, heldNow) && fire) toRun.add(() -> toggleWithToast(module));
            }
            if (module.isToggleable() && !module.isEnabled()) continue;
            for (Setting<?> s : module.getSettings()) {
                if (s instanceof KeybindSetting key && key.getPressAction() != null && key.isBound()
                        && triggered(key, binds, heldNow) && fire) {
                    toRun.add(key.getPressAction());
                }
            }
        }
        toRun.forEach(Runnable::run);
        heldLastTick.clear();
        heldLastTick.addAll(heldNow);
    }

    /** Toggles {@code module} from its bind and, if Interface → Keybind Toasts is on, says so in a toast. */
    private void toggleWithToast(Module module) {
        boolean before = module.isEnabled();
        module.toggleByUser();
        boolean after = module.isEnabled();
        if (before == after) return; // e.g. held back by a first-use warning
        InterfaceModule ui = modules.get(InterfaceModule.class);
        if (ui != null && !ui.keybindToasts.get()) return;
        if (after) Toasts.success(module.getName() + " enabled");
        else Toasts.error(module.getName() + " disabled");
    }

    private boolean triggered(KeybindSetting bind, List<KeybindSetting> binds, Set<Integer> heldNow) {
        if (!pressed(bind.get(), heldNow)) return false;
        if (bind.isCombo()) return bind.modifiersHeld();
        return !comboHeld(binds, bind.get());
    }

    /** True on the tick {@code key} goes down. A key shared by several binds fires all of them. */
    private boolean pressed(int key, Set<Integer> heldNow) {
        boolean down = heldNow.contains(key) || InputUtil.isKeyDown(key);
        if (!down) return false;
        heldNow.add(key);
        return !heldLastTick.contains(key);
    }
}
