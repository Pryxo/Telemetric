package dev.telemetric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import dev.telemetric.game.CursorAdapter;
import dev.telemetric.input.InputUtil;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.MouseHandler;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Also tracks held mouse buttons for key combos ({@link InputUtil#onMouseButton}).
 * <p>Keep Cursor: vanilla moves the cursor to the window centre whenever the mouse is grabbed (screen closed) or released
 * (screen opened). With Keep Cursor on, neither happens: the cursor is hidden and shown again in place, so going from
 * one container to the next (server close + reopen) leaves it where it was. Camera turning is unaffected — vanilla
 * sets {@code ignoreFirstMove} on grab. See {@link CursorAdapter}.
 */
@Mixin(MouseHandler.class)
public abstract class MouseHandlerMixin {

    @Shadow private double xpos;
    @Shadow private double ypos;
    @Shadow private boolean mouseGrabbed;

    /** Last position of the <em>visible</em> cursor (window coordinates). Never the virtual position while grabbed. */
    @Unique private double telemetric$x, telemetric$y;
    @Unique private boolean telemetric$hasPos;
    @Unique private boolean telemetric$keep;

    @Inject(method = {"grabMouse", "releaseMouse"}, at = @At("HEAD"))
    private void telemetric$remember(CallbackInfo ci) {
        telemetric$keep = CursorAdapter.isEnabled();
        // Only a free cursor has a real position. While grabbed, GLFW reports an unbounded virtual position that
        // drifts with every camera turn — restoring that put the cursor far outside the window (on another monitor).
        if (!mouseGrabbed) {
            telemetric$x = xpos;
            telemetric$y = ypos;
            telemetric$hasPos = true;
        }
    }

    /** Hide / show the cursor without moving it. Mode first, position after: GLFW on Windows otherwise jumps back. */
    @WrapOperation(method = {"grabMouse", "releaseMouse"}, at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/platform/InputConstants;grabOrReleaseMouse(Lcom/mojang/blaze3d/platform/Window;IDD)V"))
    private void telemetric$noCenter(Window window, int mode, double x, double y, Operation<Void> original) {
        if (!telemetric$keep || !telemetric$hasPos) {
            original.call(window, mode, x, y);
            return;
        }
        // Clamp into the window: it may have been resized/moved since the position was saved.
        xpos = Math.clamp(telemetric$x, 0.0, Math.max(0, window.getScreenWidth() - 1));
        ypos = Math.clamp(telemetric$y, 0.0, Math.max(0, window.getScreenHeight() - 1));
        GLFW.glfwSetInputMode(window.handle(), GLFW.GLFW_CURSOR, mode);
        if (mode == InputConstants.CURSOR_NORMAL) GLFW.glfwSetCursorPos(window.handle(), xpos, ypos);
    }

    /** Key combos: remember which mouse buttons are held (GLFW polling misses side buttons on some mice). */
    @Inject(method = "onButton", at = @At("HEAD"))
    private void telemetric$trackButton(long window, MouseButtonInfo info, int action, CallbackInfo ci) {
        InputUtil.onMouseButton(info.button(), action != GLFW.GLFW_RELEASE);
    }
}
