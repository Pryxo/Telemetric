package dev.telemetric.mixin;

import dev.telemetric.game.ShinyOnlyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Shiny Only item lock for the swap-offhand key (F in game): {@code Minecraft#handleKeybinds} sends the swap packet
 * straight away, so it's dropped here when it would put a blocked main-hand item into the off hand
 * ({@link ShinyOnlyAdapter#blocksSwapOffhand}).
 */
@Mixin(ClientCommonPacketListenerImpl.class)
public abstract class ClientCommonPacketListenerImplMixin {

    @Inject(method = "send", at = @At("HEAD"), cancellable = true)
    private void telemetric$shinyOnlySwap(Packet<?> packet, CallbackInfo ci) {
        if (packet instanceof ServerboundPlayerActionPacket action
                && action.getAction() == ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND
                && ShinyOnlyAdapter.blocksSwapOffhand(Minecraft.getInstance().player)) {
            ci.cancel();
        }
    }
}
