package dev.telemetric.module.impl.misc;

import dev.telemetric.game.ServerPackAdapter;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.ui.notification.Toasts;

/**
 * Remembers the Telos server resource pack and keeps it loaded as a real server pack (vanilla cache, hash-checked,
 * not in the Resource Packs list), so joining Telos skips the resource reload. Logic in {@link ServerPackAdapter}.
 */
public final class ServerPackCacheModule extends Module {

    public final BooleanSetting preload = add(new BooleanSetting("Preload on Start",
            "Load the cached Telos pack while the game starts, so the first join skips the resource reload", true));

    public final BooleanSetting keep = add(new BooleanSetting("Keep After Disconnect",
            "Keep the Telos pack loaded after leaving, so rejoining is instant. Dropped when you join another server or a world", true));

    public final ActionSetting forget = add(new ActionSetting("Forget Cached Pack",
            "Forget the saved Telos pack (the next join downloads/reloads as usual)", () -> {
                ServerPackAdapter.forget();
                Toasts.success("Server pack cache cleared");
            }));

    public ServerPackCacheModule() {
        super("Server Pack Cache", "Keeps the Telos server resource pack loaded so joining skips the resource reload",
                Category.MISC);
        syncOn(this::sync, preload, keep);
    }

    @Override
    public void onPostInit() {
        sync();
    }

    private void sync() {
        ServerPackAdapter.configure(isEnabled(), preload.get(), keep.get());
    }
}
