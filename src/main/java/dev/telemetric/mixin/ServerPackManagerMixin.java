package dev.telemetric.mixin;

import com.google.common.hash.HashCode;
import dev.telemetric.game.ServerPackAdapter;
import net.minecraft.client.resources.server.ServerPackManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.net.URL;
import java.util.UUID;

/**
 * Server Pack Cache: a push of a pack that is already active (same id + hash) is answered without a reload, and pops
 * from Telos are held back for a moment so a pop + re-push of the same pack (server switch) doesn't reload either.
 */
@Mixin(ServerPackManager.class)
public abstract class ServerPackManagerMixin {

    @Inject(method = "pushPack", at = @At("HEAD"), cancellable = true)
    private void telemetric$reuseActivePack(UUID id, URL url, HashCode hash, CallbackInfo ci) {
        if (ServerPackAdapter.reuseOnPush((ServerPackManager) (Object) this, id, hash)) ci.cancel();
    }

    @Inject(method = "popPack", at = @At("HEAD"), cancellable = true)
    private void telemetric$deferPop(UUID id, CallbackInfo ci) {
        if (ServerPackAdapter.deferPop((ServerPackManager) (Object) this, id)) ci.cancel();
    }

    @Inject(method = "popAll", at = @At("HEAD"), cancellable = true)
    private void telemetric$deferPopAll(CallbackInfo ci) {
        if (ServerPackAdapter.deferPop((ServerPackManager) (Object) this, null)) ci.cancel();
    }
}
