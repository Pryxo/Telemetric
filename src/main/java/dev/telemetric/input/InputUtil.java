package dev.telemetric.input;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

/**
 * Raw key state and key names. Key codes are {@link InputConstants} key codes.
 */
public final class InputUtil {

    public static final int KEY_ESCAPE = InputConstants.KEY_ESCAPE;
    public static final int KEY_BACKSPACE = InputConstants.KEY_BACKSPACE;
    public static final int KEY_DELETE = InputConstants.KEY_DELETE;
    public static final int KEY_ENTER = InputConstants.KEY_RETURN;
    public static final int KEY_LEFT = InputConstants.KEY_LEFT;
    public static final int KEY_RIGHT = InputConstants.KEY_RIGHT;
    public static final int KEY_HOME = InputConstants.KEY_HOME;
    public static final int KEY_END = InputConstants.KEY_END;
    public static final int KEY_UP = InputConstants.KEY_UP;
    public static final int KEY_M = InputConstants.KEY_M;
    public static final int KEY_N = InputConstants.KEY_N;
    public static final int KEY_DOWN = InputConstants.KEY_DOWN;
    public static final int KEY_LSHIFT = InputConstants.KEY_LSHIFT;
    public static final int KEY_RSHIFT = InputConstants.KEY_RSHIFT;
    public static final int KEY_LCONTROL = InputConstants.KEY_LCONTROL;
    public static final int KEY_RCONTROL = InputConstants.KEY_RCONTROL;
    public static final int KEY_LALT = InputConstants.KEY_LALT;
    public static final int KEY_RALT = InputConstants.KEY_RALT;
    public static final int KEY_A = InputConstants.KEY_A;
    public static final int KEY_C = InputConstants.KEY_C;
    public static final int KEY_F = InputConstants.KEY_F;
    public static final int KEY_V = InputConstants.KEY_V;
    public static final int KEY_X = InputConstants.KEY_X;
    public static final int KEY_F6 = InputConstants.KEY_F6;
    public static final int KEY_TAB = InputConstants.KEY_TAB;
    public static final int KEY_R = InputConstants.KEY_R;
    /** {@code KEY_1}..{@code KEY_9} are consecutive (GLFW key codes). */
    public static final int KEY_1 = InputConstants.KEY_1;
    public static final int KEY_2 = InputConstants.KEY_2;

    /** System clipboard text ("" if it's empty or unavailable). */
    public static String getClipboard() {
        String s = Minecraft.getInstance().keyboardHandler.getClipboard();
        return s == null ? "" : s;
    }

    public static void setClipboard(String text) {
        Minecraft.getInstance().keyboardHandler.setClipboard(text);
    }

    /** True if a key event's GLFW modifier bits include Ctrl. */
    public static boolean isCtrl(int modifiers) {
        return (modifiers & GLFW.GLFW_MOD_CONTROL) != 0;
    }

    /** Ctrl+Z by the key's label, so it's also right on layouts that move Z (QWERTZ). */
    public static boolean isUndo(int key, int modifiers) {
        if (!isCtrl(modifiers)) return false;
        String label = GLFW.glfwGetKeyName(key, 0);
        return label == null ? key == InputConstants.KEY_Z : label.equalsIgnoreCase("z");
    }

    /**
     * Ctrl+C / Ctrl+X / Ctrl+V for a single-line field whose caret sits at the end: C copies the whole value, X copies
     * it and clears, V appends the clipboard (line breaks and tabs become spaces). Returns the new text, or null if
     * the key isn't one of them. Callers still apply their own character filter and max length.
     */
    public static String clipboardEdit(int key, int modifiers, String value) {
        if (!isCtrl(modifiers)) return null;
        if (key == KEY_C || key == KEY_X) {
            if (!value.isEmpty()) setClipboard(value);
            return key == KEY_X ? "" : value;
        }
        if (key == KEY_V) return value + getClipboard().replaceAll("[\\r\\n\\t]", " ");
        return null;
    }

    public static boolean isShiftDown() {
        return isKeyDown(KEY_LSHIFT) || isKeyDown(KEY_RSHIFT);
    }

    /** The other side's Shift / Ctrl / Alt for a left or right modifier key, else -1. */
    public static int pairedModifier(int key) {
        if (key == KEY_LSHIFT) return KEY_RSHIFT;
        if (key == KEY_RSHIFT) return KEY_LSHIFT;
        if (key == KEY_LCONTROL) return KEY_RCONTROL;
        if (key == KEY_RCONTROL) return KEY_LCONTROL;
        if (key == KEY_LALT) return KEY_RALT;
        if (key == KEY_RALT) return KEY_LALT;
        return -1;
    }

    private InputUtil() {}

    /**
     * Bind codes at or above this are mouse buttons ({@code MOUSE_OFFSET + button}), and anything below is a keyboard
     * key code. Keyboard codes never get this high (the highest GLFW key is 348).
     */
    public static final int MOUSE_OFFSET = 1000;

    /** Bind code for a mouse button (0 = left, 1 = right, 2 = middle, 3/4 = side buttons, …). */
    public static int mouseCode(int button) {
        return MOUSE_OFFSET + button;
    }

    public static boolean isMouseCode(int key) {
        return key >= MOUSE_OFFSET;
    }

    /** Mouse buttons held according to press/release events ({@code MouseHandlerMixin}), bit per button. */
    private static long heldMouse;

    /** Fed by every mouse button event, in game and in screens. */
    public static void onMouseButton(int button, boolean down) {
        if (button < 0 || button >= 64) return;
        if (down) {
            heldMouse |= 1L << button;
            countPress(mouseCode(button));
        } else heldMouse &= ~(1L << button);
    }

    /** Press counter per bind code (keys and mouse buttons), so a tap shorter than a tick isn't lost by tick polling. */
    private static final java.util.Map<Integer, Integer> PRESSES = new java.util.concurrent.ConcurrentHashMap<>();

    /** Fed by every keyboard event ({@code KeyboardHandlerMixin}), in game and in screens. Repeats are not presses. */
    public static void onKey(int key, boolean press) {
        if (press && key >= 0) countPress(key);
    }

    private static void countPress(int code) {
        PRESSES.merge(code, 1, Integer::sum);
    }

    /**
     * How often the key / mouse button behind {@code code} went down so far. Compare with the value from last tick:
     * a change means it was pressed in between, even if it is already released again.
     */
    public static int pressCount(int code) {
        return PRESSES.getOrDefault(code, 0);
    }

    /**
     * True while the key or mouse button behind a bind code is held. Mouse buttons use the press/release events:
     * polling GLFW misses side buttons on some mice/drivers.
     */
    public static boolean isKeyDown(int key) {
        if (key < 0) return false;
        Minecraft mc = Minecraft.getInstance();
        if (isMouseCode(key)) {
            int b = key - MOUSE_OFFSET;
            if (b < 64 && (heldMouse & (1L << b)) != 0) return true;
            return GLFW.glfwGetMouseButton(mc.getWindow().handle(), b) == GLFW.GLFW_PRESS;
        }
        return InputConstants.isKeyDown(mc.getWindow(), key);
    }

    public static String keyName(int key) {
        if (key < 0) return "None";
        try {
            if (isMouseCode(key)) return InputConstants.Type.MOUSE.getOrCreate(key - MOUSE_OFFSET).getDisplayName().getString();
            return InputConstants.Type.KEYSYM.getOrCreate(key).getDisplayName().getString();
        } catch (RuntimeException e) {
            return "Key " + key;
        }
    }

    /** True if Minecraft is showing any screen right now (chat, inventory, our GUI, …). */
    public static boolean isScreenOpen() {
        return Minecraft.getInstance().screen != null;
    }
}
