package dev.telemetric.mixin;

import net.minecraft.client.gui.components.LerpingBossEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Exposes {@code LerpingBossEvent#targetPercent}: the bar's real fill. {@code getProgress()} slides towards it over
 * 100 ms for the look, which would make phase calls late. Only used through {@link dev.telemetric.game.BossBarAdapter}.
 */
@Mixin(LerpingBossEvent.class)
public interface LerpingBossEventAccessor {

    @Accessor("targetPercent")
    float telemetric$getTargetPercent();
}
