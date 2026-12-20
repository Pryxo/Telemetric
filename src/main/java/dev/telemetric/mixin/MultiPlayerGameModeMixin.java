package dev.telemetric.mixin;

import dev.telemetric.game.ShinyOnlyAdapter;
import dev.telemetric.game.StashAdapter;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.inventory.ContainerInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Sees every container click the client sends (the player's and ours), so the stash overlay can
 * follow the page arrows ({@link StashAdapter#onSlotClick}). Also the Shiny Only item lock for right clicks: a hand
 * holding non-shiny armour, a weapon or an ability is not used ({@link ShinyOnlyAdapter#blocks}), and such items can't
 * be clicked into an armour slot or the off hand ({@link ShinyOnlyAdapter#blocksContainerInput}).
 */
@Mixin(MultiPlayerGameMode.class)
public abstract class MultiPlayerGameModeMixin {

    @Inject(method = "handleContainerInput", at = @At("HEAD"), cancellable = true)
    private void telemetric$onContainerInput(int containerId, int slot, int button, ContainerInput input,
                                             Player player, CallbackInfo ci) {
        if (ShinyOnlyAdapter.blocksContainerInput(containerId, slot, button, input, player)) {
            ci.cancel();
            return;
        }
        StashAdapter.onSlotClick(containerId, slot);
    }

    @Inject(method = "useItem", at = @At("HEAD"), cancellable = true)
    private void telemetric$shinyOnlyUse(Player player, InteractionHand hand, CallbackInfoReturnable<InteractionResult> cir) {
        if (ShinyOnlyAdapter.blocks(player, hand)) cir.setReturnValue(InteractionResult.FAIL);
    }

    @Inject(method = "useItemOn", at = @At("HEAD"), cancellable = true)
    private void telemetric$shinyOnlyUseOn(LocalPlayer player, InteractionHand hand, BlockHitResult hit,
                                           CallbackInfoReturnable<InteractionResult> cir) {
        if (ShinyOnlyAdapter.blocks(player, hand)) cir.setReturnValue(InteractionResult.FAIL);
    }

    @Inject(method = "interact", at = @At("HEAD"), cancellable = true)
    private void telemetric$shinyOnlyInteract(Player player, Entity entity, EntityHitResult hit, InteractionHand hand,
                                              CallbackInfoReturnable<InteractionResult> cir) {
        if (ShinyOnlyAdapter.blocks(player, hand)) cir.setReturnValue(InteractionResult.FAIL);
    }
}
