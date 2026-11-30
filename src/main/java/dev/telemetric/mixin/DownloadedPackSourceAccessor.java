package dev.telemetric.mixin;

import net.minecraft.client.resources.server.DownloadedPackSource;
import net.minecraft.client.resources.server.PackLoadFeedback;
import net.minecraft.client.resources.server.PackReloadConfig;
import net.minecraft.client.resources.server.ServerPackManager;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.RepositorySource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.List;

/** Server Pack Cache: lets {@code ServerPackAdapter} put a cached server pack into the startup resource load. */
@Mixin(DownloadedPackSource.class)
public interface DownloadedPackSourceAccessor {

    @Accessor("manager")
    ServerPackManager telemetric$manager();

    @Accessor("packSource")
    void telemetric$setPackSource(RepositorySource source);

    @Accessor("packFeedback")
    void telemetric$setPackFeedback(PackLoadFeedback feedback);

    @Accessor("LOG_ONLY_FEEDBACK")
    static PackLoadFeedback telemetric$logOnlyFeedback() {
        throw new AssertionError();
    }

    /** Returns {@code null} if a pack failed to open. */
    @Invoker("loadRequestedPacks")
    List<Pack> telemetric$loadRequestedPacks(List<PackReloadConfig.IdAndPath> packs);

    @Invoker("configureSource")
    static RepositorySource telemetric$configureSource(List<Pack> packs) {
        throw new AssertionError();
    }
}
