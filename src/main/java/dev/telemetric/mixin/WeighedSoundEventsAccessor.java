package dev.telemetric.mixin;

import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.sounds.Weighted;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/** The variants of a sound event and its subtitle. Only used through {@link dev.telemetric.game.SoundEditorAdapter}. */
@Mixin(WeighedSoundEvents.class)
public interface WeighedSoundEventsAccessor {

    @Accessor("list")
    List<Weighted<Sound>> telemetric$getList();

    @Mutable
    @Accessor("subtitle")
    void telemetric$setSubtitle(Component subtitle);
}
