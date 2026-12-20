package dev.telemetric.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.game.ShinyOnlyAdapter;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * For Auto Sprint. {@code LocalPlayer#aiStep} reads the sprint key through {@code Input#sprint()}
 * (the only call, checked with javap on 26.1.2). Answering "held" lets vanilla start sprinting under its usual rules
 * (moving forward, not hungry or blind, not using an item). It uses MixinExtras (bundled with Fabric Loader) so other
 * mods can wrap the same call.
 * <p>
 * Also the Shiny Only item lock for swings: {@code swing(InteractionHand)} sends the swing packet Telos fires weapons
 * on, so it's stopped for a hand holding a blocked item ({@link ShinyOnlyAdapter#blocksSwing}), whoever swings.
 */
@Mixin(LocalPlayer.class)
public abstract class LocalPlayerMixin {

    @ModifyExpressionValue(method = "aiStep",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/player/Input;sprint()Z"))
    private boolean telemetric$autoSprint(boolean held) {
        return held || PlayerAdapter.autoSprint();
    }

    @Inject(method = "swing(Lnet/minecraft/world/InteractionHand;)V", at = @At("HEAD"), cancellable = true)
    private void telemetric$shinyOnlySwing(InteractionHand hand, CallbackInfo ci) {
        if (ShinyOnlyAdapter.blocksSwing(hand)) ci.cancel();
    }
}
