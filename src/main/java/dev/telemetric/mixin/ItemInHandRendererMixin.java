package dev.telemetric.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.telemetric.game.ViewModelAdapter;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * View Model: moves, rotates and scales the first-person hands/items, and toggles parts of the vanilla animations.
 * All decisions live in {@link ViewModelAdapter}. The transforms are applied right before the item / bare arm is
 * submitted, inside the push/pop pair vanilla already wraps around each hand, so nothing leaks to the other hand.
 */
@Mixin(ItemInHandRenderer.class)
public abstract class ItemInHandRendererMixin {

    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void telemetric$hideHand(AbstractClientPlayer player, float partialTick, float xRot, InteractionHand hand,
                                     float attack, ItemStack stack, float inverseArmHeight, PoseStack pose,
                                     SubmitNodeCollector collector, int light, CallbackInfo ci) {
        if (ViewModelAdapter.hideHand(hand)) ci.cancel();
    }

    /** Float args of renderArmWithItem: partialTick (0), xRot (1), attack (2), inverseArmHeight (3). */
    @ModifyVariable(method = "renderArmWithItem", at = @At("HEAD"), ordinal = 2, argsOnly = true)
    private float telemetric$swing(float attack) {
        return ViewModelAdapter.swingProgress(attack);
    }

    @Inject(method = "renderArmWithItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;renderItem(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemDisplayContext;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V"))
    private void telemetric$transformItem(AbstractClientPlayer player, float partialTick, float xRot,
                                          InteractionHand hand, float attack, ItemStack stack, float inverseArmHeight,
                                          PoseStack pose, SubmitNodeCollector collector, int light, CallbackInfo ci) {
        ViewModelAdapter.transformItem(pose, hand, arm(player, hand), stack);
    }

    @Inject(method = "renderArmWithItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;renderPlayerArm(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IFFLnet/minecraft/world/entity/HumanoidArm;)V"))
    private void telemetric$transformArm(AbstractClientPlayer player, float partialTick, float xRot,
                                         InteractionHand hand, float attack, ItemStack stack, float inverseArmHeight,
                                         PoseStack pose, SubmitNodeCollector collector, int light, CallbackInfo ci) {
        ViewModelAdapter.transformArm(pose, hand, arm(player, hand), stack);
    }

    @WrapWithCondition(method = "renderArmWithItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;renderPlayerArm(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IFFLnet/minecraft/world/entity/HumanoidArm;)V"))
    private boolean telemetric$bareArm(ItemInHandRenderer self, PoseStack pose, SubmitNodeCollector collector,
                                       int light, float inverseArmHeight, float attack, HumanoidArm arm) {
        return ViewModelAdapter.drawBareArm();
    }

    @ModifyReturnValue(method = "shouldInstantlyReplaceVisibleItem", at = @At("RETURN"))
    private boolean telemetric$noEquip(boolean vanilla) {
        return ViewModelAdapter.instantSwap(vanilla);
    }

    @ModifyExpressionValue(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/LocalPlayer;getItemSwapScale(F)F"))
    private float telemetric$noAttackDip(float vanilla) {
        return ViewModelAdapter.swapScale(vanilla);
    }

    private static HumanoidArm arm(AbstractClientPlayer player, InteractionHand hand) {
        return hand == InteractionHand.MAIN_HAND ? player.getMainArm() : player.getMainArm().getOpposite();
    }
}
