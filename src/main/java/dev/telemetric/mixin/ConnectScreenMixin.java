package dev.telemetric.mixin;

import dev.telemetric.game.ServerPackAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.TransferState;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Server Pack Cache: learns which server we're joining (before {@code getCurrentServer()} is set). */
@Mixin(ConnectScreen.class)
public abstract class ConnectScreenMixin {

    @Inject(method = "startConnecting", at = @At("HEAD"))
    private static void telemetric$connecting(Screen parent, Minecraft minecraft, ServerAddress address, ServerData server,
                                              boolean quickPlay, TransferState transfer, CallbackInfo ci) {
        ServerPackAdapter.onConnecting(server);
    }
}
