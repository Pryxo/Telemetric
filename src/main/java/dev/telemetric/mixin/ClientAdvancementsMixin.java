package dev.telemetric.mixin;

import dev.telemetric.game.QuestAdapter;
import net.minecraft.client.multiplayer.ClientAdvancements;
import net.minecraft.network.protocol.game.ClientboundUpdateAdvancementsPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tells {@link QuestAdapter} that the server changed the advancements (quests added, progress, completion, reset). */
@Mixin(ClientAdvancements.class)
public class ClientAdvancementsMixin {

    @Inject(method = "update", at = @At("TAIL"))
    private void telemetric$onUpdate(ClientboundUpdateAdvancementsPacket packet, CallbackInfo ci) {
        QuestAdapter.markChanged();
    }
}
