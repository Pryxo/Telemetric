package dev.telemetric.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import dev.telemetric.input.InputUtil;
import dev.telemetric.input.ModuleKeyHandler;
import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Key combos: while a Telemetric combo's modifiers are held (e.g. Mouse 5), its main key (e.g. 1) is hidden from
 * vanilla key mappings, so it doesn't switch the hotbar slot. See {@link ModuleKeyHandler#blocksVanilla}.
 */
@Mixin(KeyMapping.class)
public abstract class KeyMappingMixin {

    @org.spongepowered.asm.mixin.Unique
    private static int telemetric$code(InputConstants.Key key) {
        return key.getType() == InputConstants.Type.MOUSE ? InputUtil.mouseCode(key.getValue())
                : key.getType() == InputConstants.Type.KEYSYM ? key.getValue() : -1;
    }

    @Inject(method = "click", at = @At("HEAD"), cancellable = true)
    private static void telemetric$blockClick(InputConstants.Key key, CallbackInfo ci) {
        if (ModuleKeyHandler.blocksVanilla(telemetric$code(key))) ci.cancel();
    }

    @Inject(method = "set", at = @At("HEAD"), cancellable = true)
    private static void telemetric$blockSet(InputConstants.Key key, boolean down, CallbackInfo ci) {
        if (down && ModuleKeyHandler.blocksVanilla(telemetric$code(key))) ci.cancel();
    }
}
