package dev.telemetric.mixin;

import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** The loaded sound events, read without the Sound Editor's swap ({@link SoundManagerMixin}). */
@Mixin(SoundManager.class)
public interface SoundManagerAccessor {

    @Accessor("registry")
    Map<Identifier, WeighedSoundEvents> telemetric$getRegistry();
}
