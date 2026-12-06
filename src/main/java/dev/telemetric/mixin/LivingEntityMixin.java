package dev.telemetric.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.telemetric.game.ViewModelAdapter;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** View Model → Swing Speed: changes how long your own arm swing takes (purely visual on the client). */
@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {

    @ModifyReturnValue(method = "getCurrentSwingDuration", at = @At("RETURN"))
    private int telemetric$swingDuration(int vanilla) {
        return ViewModelAdapter.swingDuration((LivingEntity) (Object) this, vanilla);
    }
}
