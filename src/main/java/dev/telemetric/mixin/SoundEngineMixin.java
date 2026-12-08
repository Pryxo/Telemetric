package dev.telemetric.mixin;

import dev.telemetric.game.CustomBagAdapter;
import dev.telemetric.game.DropAdapter;
import dev.telemetric.game.SoundEditorAdapter;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Loot bag sounds: opening a bag starts the drop scan, and a bag's drop sound gets replaced by the player's own file
 * (and the totem pop sound Telos plays with it is muted). */
@Mixin(SoundEngine.class)
public abstract class SoundEngineMixin {

    @Inject(method = "play", at = @At("HEAD"), cancellable = true)
    private void telemetric$bagSounds(SoundInstance sound, CallbackInfoReturnable<SoundEngine.PlayResult> cir) {
        SoundEditorAdapter.onPlay(sound); // Sound Finder
        DropAdapter.onSound(sound.getIdentifier());
        if (CustomBagAdapter.replaceDropSound(sound.getIdentifier()) || CustomBagAdapter.muteTotemSound(sound)) {
            cir.setReturnValue(SoundEngine.PlayResult.NOT_STARTED);
        }
    }

    /** Sound Editor: lets an edit above 100 % actually play louder (vanilla clamps every sound's volume to 1). */
    @Inject(method = "calculateVolume(Lnet/minecraft/client/resources/sounds/SoundInstance;)F", at = @At("RETURN"), cancellable = true)
    private void telemetric$editVolume(SoundInstance sound, CallbackInfoReturnable<Float> cir) {
        float boost = SoundEditorAdapter.volumeBoost(sound, sound.getVolume());
        if (boost > 1f) cir.setReturnValue(cir.getReturnValueF() * boost);
    }

    /** Sound Editor: a sound replaced by your own file plays at the edit's pitch, not the game's / server's. */
    @Inject(method = "calculatePitch", at = @At("HEAD"), cancellable = true)
    private void telemetric$editPitch(SoundInstance sound, CallbackInfoReturnable<Float> cir) {
        float pitch = SoundEditorAdapter.fixedPitch(sound);
        if (!Float.isNaN(pitch)) cir.setReturnValue(pitch);
    }
}
