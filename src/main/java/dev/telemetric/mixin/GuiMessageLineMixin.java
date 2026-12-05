package dev.telemetric.mixin;

import dev.telemetric.game.ChatHudAdapter;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The closed chat fades each line by {@code GuiMessage.Line#addedTime} ({@code ChatComponent.AlphaCalculator#timeBased}).
 * After {@link ChatHudAdapter#peek()} older lines report the peek tick, so they show again and fade like new messages.
 */
@Mixin(GuiMessage.Line.class)
public abstract class GuiMessageLineMixin {

    @Inject(method = "addedTime", at = @At("RETURN"), cancellable = true)
    private void telemetric$peek(CallbackInfoReturnable<Integer> cir) {
        int shown = ChatHudAdapter.shownAddedTime(cir.getReturnValueI());
        if (shown != cir.getReturnValueI()) cir.setReturnValue(shown);
    }
}
