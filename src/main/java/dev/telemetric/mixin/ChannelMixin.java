package dev.telemetric.mixin;

import com.mojang.blaze3d.audio.Channel;
import org.lwjgl.openal.AL10;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sound Editor: OpenAL caps a source's gain at {@code AL_MAX_GAIN} (default 1.0), so a gain above 1 from a
 * louder-than-100 % edit (see {@code SoundEngineMixin}) would still be cut to 1. Raise the cap to match.
 */
@Mixin(Channel.class)
public abstract class ChannelMixin {

    @Shadow @Final private int source;

    @Inject(method = "setVolume", at = @At("TAIL"))
    private void telemetric$allowGainAboveOne(float volume, CallbackInfo ci) {
        AL10.alSourcef(source, AL10.AL_MAX_GAIN, Math.max(1f, volume));
    }
}
