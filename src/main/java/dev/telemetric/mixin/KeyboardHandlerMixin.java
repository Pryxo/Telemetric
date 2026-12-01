package dev.telemetric.mixin;

import dev.telemetric.input.InputUtil;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Counts key presses for tick-polled binds ({@link InputUtil#pressCount}), so quick taps between ticks still fire. */
@Mixin(KeyboardHandler.class)
public abstract class KeyboardHandlerMixin {

    @Inject(method = "keyPress", at = @At("HEAD"))
    private void telemetric$countPress(long window, int action, KeyEvent event, CallbackInfo ci) {
        InputUtil.onKey(event.key(), action == GLFW.GLFW_PRESS);
    }
}
