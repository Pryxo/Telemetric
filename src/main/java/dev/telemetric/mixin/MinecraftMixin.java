package dev.telemetric.mixin;

import dev.telemetric.game.ShinyOnlyAdapter;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Shiny Only item lock, left click: no swing, attack or block breaking with non-shiny armour, weapons or abilities
 * ({@link ShinyOnlyAdapter#blocksMainHand}). Right clicks are stopped per hand in {@code MultiPlayerGameModeMixin}.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {

    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void telemetric$shinyOnlyAttack(CallbackInfoReturnable<Boolean> cir) {
        if (ShinyOnlyAdapter.blocksMainHand()) cir.setReturnValue(false);
    }

    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void telemetric$shinyOnlyHold(boolean down, CallbackInfo ci) {
        if (down && ShinyOnlyAdapter.blocksMainHand()) ci.cancel();
    }
}
