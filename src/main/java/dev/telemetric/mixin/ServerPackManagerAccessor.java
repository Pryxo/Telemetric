package dev.telemetric.mixin;

import net.minecraft.client.resources.server.PackLoadFeedback;
import net.minecraft.client.resources.server.ServerPackManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.List;

/** Server Pack Cache: the vanilla server-pack state machine. Entries are {@code ServerPackData} (package-private, see {@code ServerPackAdapter}). */
@Mixin(ServerPackManager.class)
public interface ServerPackManagerAccessor {

    @Accessor("packs")
    List<Object> telemetric$packs();

    @Accessor("packLoadFeedback")
    PackLoadFeedback telemetric$feedback();

    @Accessor("packPromptStatus")
    ServerPackManager.PackPromptStatus telemetric$promptStatus();

    @Invoker("registerForUpdate")
    void telemetric$registerForUpdate();
}
