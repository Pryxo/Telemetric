package dev.telemetric.mixin;

import dev.telemetric.game.ServerPackAdapter;
import net.minecraft.client.resources.server.DownloadedPackSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Consumer;

/** Server Pack Cache: preload on the first resource load, keep Telos packs on disconnect, drop them for local worlds. */
@Mixin(DownloadedPackSource.class)
public abstract class DownloadedPackSourceMixin {

    /** The repository source lambda: runs on every pack-repository reload, the first one is the startup load. */
    @Inject(method = "lambda$createRepositorySource$0", at = @At("HEAD"))
    private void telemetric$preload(Consumer<?> consumer, CallbackInfo ci) {
        ServerPackAdapter.preloadOnce((DownloadedPackSource) (Object) this);
    }

    @Inject(method = "cleanupAfterDisconnect", at = @At("HEAD"), cancellable = true)
    private void telemetric$keepOnDisconnect(CallbackInfo ci) {
        if (ServerPackAdapter.cleanupKeeping((DownloadedPackSource) (Object) this)) ci.cancel();
    }

    @Inject(method = "configureForLocalWorld", at = @At("HEAD"))
    private void telemetric$dropForLocalWorld(CallbackInfo ci) {
        ServerPackAdapter.dropKept();
    }
}
