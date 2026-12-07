package dev.telemetric.mixin;

import dev.telemetric.game.CustomBagAdapter;
import dev.telemetric.game.DropAdapter;
import dev.telemetric.game.ServerInfoAdapter;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Telos shows a loot bag drop as a totem pop. The bag trackers read its model first (Lifetime Stats), then Custom
 * Bags may swap its picture before it starts.
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {

    /** One call per rendered frame: the Performance HUD's FPS counter, Custom Bags animation frames. */
    @Inject(method = "render", at = @At("HEAD"))
    private void telemetric$frame(DeltaTracker deltaTracker, boolean advanceGameTime, CallbackInfo ci) {
        ServerInfoAdapter.onFrame();
        CustomBagAdapter.onFrame();
    }

    @Inject(method = "displayItemActivation", at = @At("HEAD"))
    private void telemetric$bagPop(ItemStack stack, CallbackInfo ci) {
        DropAdapter.onTotemPop(stack);
        CustomBagAdapter.onDropAnimation(stack);
    }
}
