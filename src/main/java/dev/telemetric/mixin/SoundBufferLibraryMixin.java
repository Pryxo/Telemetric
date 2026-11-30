package dev.telemetric.mixin;

import com.mojang.blaze3d.audio.SoundBuffer;
import dev.telemetric.Telemetric;
import dev.telemetric.game.SoundEditorAdapter;
import dev.telemetric.game.SoundFiles;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.CompletableFuture;

/**
 * {@link SoundFiles} and the Sound Editor ({@link SoundEditorAdapter}): Telemetric opens the streams and buffers for
 * sound files on disk instead of the resource manager.
 */
@Mixin(SoundBufferLibrary.class)
public abstract class SoundBufferLibraryMixin {

    @Inject(method = "getStream", at = @At("HEAD"), cancellable = true)
    private void telemetric$fileStream(Identifier id, boolean looping, CallbackInfoReturnable<CompletableFuture<AudioStream>> cir) {
        boolean file = SoundFiles.isFileStream(id), edit = SoundEditorAdapter.isEditPath(id);
        if (!file && !edit) return;
        cir.setReturnValue(CompletableFuture.supplyAsync(() -> {
            try {
                return file ? SoundFiles.open(id) : SoundEditorAdapter.openStream(id);
            } catch (IOException e) {
                Telemetric.LOGGER.warn("Sound file not played: {}", e.toString());
                throw new UncheckedIOException(e);
            }
        }, Util.ioPool()));
    }

    @Inject(method = "getCompleteBuffer", at = @At("HEAD"), cancellable = true)
    private void telemetric$editBuffer(Identifier id, CallbackInfoReturnable<CompletableFuture<SoundBuffer>> cir) {
        if (SoundEditorAdapter.isEditPath(id)) cir.setReturnValue(SoundEditorAdapter.completeBuffer(id));
    }

    @Inject(method = "clear", at = @At("HEAD"))
    private void telemetric$clearEditBuffers(CallbackInfo ci) {
        SoundEditorAdapter.clearBuffers();
    }
}
