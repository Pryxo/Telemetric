package dev.telemetric.setting.impl;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import dev.telemetric.input.InputUtil;
import dev.telemetric.setting.Setting;

import java.util.Arrays;

/**
 * A key or key combo. The value is the <b>main key</b> (InputConstants key code, mouse buttons via
 * {@link InputUtil#mouseCode}); {@link #getModifiers()} are extra keys/buttons that must be held when the main key goes
 * down (e.g. Mouse 5 + 1). {@link #NONE} means unbound.
 * <p>JSON: a plain number without modifiers (old format), else an array {@code [mod..., main]}.
 */
public class KeybindSetting extends Setting<Integer> {

    public static final int NONE = -1;
    private static final int[] NO_MODS = new int[0];

    private int[] modifiers = NO_MODS;

    public KeybindSetting(String name, String description, int defaultKey) {
        super(name, description, defaultKey);
    }

    private Runnable pressAction;

    /**
     * Turns this into an <b>action key</b>: {@code action} runs on the key's rising edge while the owning module is
     * enabled and no screen is open ({@code ModuleKeyHandler} polls it, the same as module binds).
     */
    public KeybindSetting onPress(Runnable action) {
        this.pressAction = action;
        return this;
    }

    /** The action of an action key, or null for a plain key value (e.g. a module's toggle bind). */
    public Runnable getPressAction() {
        return pressAction;
    }

    /** Binds {@code key} with the given held modifiers (may be empty). */
    public void bind(int key, int... mods) {
        int[] next = mods == null || mods.length == 0 || key == NONE ? NO_MODS : mods.clone();
        boolean modsChanged = !Arrays.equals(next, modifiers);
        modifiers = next;
        if (get() == key) {
            if (modsChanged) notifyChanged();
        } else {
            set(key);
        }
    }

    @Override
    public void set(Integer newValue) {
        if (newValue == null || newValue == NONE) modifiers = NO_MODS;
        super.set(newValue);
    }

    @Override
    public void reset() {
        modifiers = NO_MODS;
        super.reset();
    }

    public int[] getModifiers() {
        return modifiers;
    }

    public boolean isCombo() {
        return isBound() && modifiers.length > 0;
    }

    /** True when every modifier is physically held (always true without modifiers). */
    public boolean modifiersHeld() {
        for (int m : modifiers) if (!InputUtil.isKeyDown(m)) return false;
        return true;
    }

    public boolean isBound() {
        return get() != NONE;
    }

    public void unbind() {
        set(NONE);
    }

    public String keyName() {
        if (!isBound()) return "None";
        StringBuilder sb = new StringBuilder();
        for (int m : modifiers) sb.append(InputUtil.keyName(m)).append(" + ");
        return sb.append(InputUtil.keyName(get())).toString();
    }

    @Override
    public JsonElement toJson() {
        if (!isCombo()) return new JsonPrimitive(get());
        JsonArray a = new JsonArray();
        for (int m : modifiers) a.add(m);
        a.add(get());
        return a;
    }

    @Override
    public void fromJson(JsonElement element) {
        if (element == null) return;
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
            bind(element.getAsInt());
        } else if (element.isJsonArray() && !element.getAsJsonArray().isEmpty()) {
            JsonArray a = element.getAsJsonArray();
            int[] codes = new int[a.size()];
            try {
                for (int i = 0; i < codes.length; i++) codes[i] = a.get(i).getAsInt();
            } catch (RuntimeException e) {
                return;
            }
            bind(codes[codes.length - 1], Arrays.copyOf(codes, codes.length - 1));
        }
    }
}
