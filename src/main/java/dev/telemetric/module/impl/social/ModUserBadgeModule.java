package dev.telemetric.module.impl.social;

import dev.telemetric.game.ModUserBadgeAdapter;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.BooleanSetting;

/**
 * The Telemetric wheel next to players online with the mod ({@code api/ModUsers}). On by default; the settings pick
 * where it is shown. Turning the module off hides it everywhere.
 */
public final class ModUserBadgeModule extends Module {

    private final BooleanSetting chat = add(new BooleanSetting("In Chat",
            "Show the badge before the sender's name in chat", true));
    private final BooleanSetting tab = add(new BooleanSetting("In Tab List",
            "Show the badge at the right edge of the player's Tab list entry", true));

    public ModUserBadgeModule() {
        super("Mod User Badge", "Marks players who use Telemetric in chat and the Tab list", Category.SOCIAL);
        syncOn(this::sync, chat, tab);
        sync();
    }

    @Override
    protected boolean isEnabledByDefault() {
        return true;
    }

    private void sync() {
        ModUserBadgeAdapter.setEnabled(isEnabled() && chat.get(), isEnabled() && tab.get());
    }
}
