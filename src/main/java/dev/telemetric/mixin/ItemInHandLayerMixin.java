package dev.telemetric.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.telemetric.game.ViewModelAdapter;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * View Model → Third Person: scales the item a player model holds (you in F5, other players), around the grip point.
 * Applied right before the item is submitted, inside the layer's own push/pop. Only players ({@link AvatarRenderState}).
 */
@Mixin(ItemInHandLayer.class)
public abstract class ItemInHandLayerMixin {

    @Inject(method = "submitArmWithItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/item/ItemStackRenderState;submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"))
    private void telemetric$heldItemScale(ArmedEntityRenderState state, ItemStackRenderState item, ItemStack stack,
                                          HumanoidArm arm, PoseStack pose, SubmitNodeCollector collector, int light,
                                          CallbackInfo ci) {
        if (!(state instanceof AvatarRenderState avatar)) return;
        float s = ViewModelAdapter.heldItemScale(avatar.id, arm == avatar.mainArm);
        if (s != 1f) pose.scale(s, s, s);
    }
}
