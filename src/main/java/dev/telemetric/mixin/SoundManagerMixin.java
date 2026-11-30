package dev.telemetric.mixin;

import dev.telemetric.game.SoundEditorAdapter;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Sound Editor: a sound event you changed resolves to your file, another sound, or silence. */
@Mixin(SoundManager.class)
public abstract class SoundManagerMixin {

    @Inject(method = "getSoundEvent", at = @At("RETURN"), cancellable = true)
    private void telemetric$soundEdits(Identifier id, CallbackInfoReturnable<WeighedSoundEvents> cir) {
        WeighedSoundEvents edited = SoundEditorAdapter.edited(id, cir.getReturnValue());
        if (edited != null) cir.setReturnValue(edited);
    }
}
