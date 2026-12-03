package dev.telemetric.module.impl.social;

import dev.telemetric.game.ModUserBadgeAdapter;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorSetting;
import dev.telemetric.setting.impl.TextSetting;

/**
 * The Telemetric wheel next to players online with the mod ({@code api/ModUsers}). On by default; the settings pick
 * where it is shown and, optionally, a custom icon (any characters/emoji or a mod emoji code like {@code :smile:}) in
 * place of the wheel. Turning the module off hides it everywhere.
 */
public final class ModUserBadgeModule extends Module {

    private final BooleanSetting chat = add(new BooleanSetting("In Chat",
            "Show the badge before the sender's name in chat", true));
    private final BooleanSetting tab = add(new BooleanSetting("In Tab List",
            "Show the badge at the right edge of the player's Tab list entry", true));
    private final TextSetting icon = add(new TextSetting("Icon",
            "Custom badge: any characters or emoji, or a mod emoji code like :smile:. Empty = Telemetric wheel",
            "", 32));
    private final ColorSetting iconColor = add(new ColorSetting("Icon Color",
            "Color of a custom text icon (mod emojis keep their own colors)", 0xFFFFFFFF, false)
            .visibleWhen(() -> !icon.get().isBlank()));

    public ModUserBadgeModule() {
        super("Mod User Badge", "Marks players who use Telemetric in chat and the Tab list", Category.SOCIAL);
        syncOn(this::sync, chat, tab, icon, iconColor);
        sync();
    }

    @Override
    protected boolean isEnabledByDefault() {
        return true;
    }

    private void sync() {
        ModUserBadgeAdapter.setEnabled(isEnabled() && chat.get(), isEnabled() && tab.get());
        ModUserBadgeAdapter.setIcon(icon.get(), iconColor.get());
    }
}
