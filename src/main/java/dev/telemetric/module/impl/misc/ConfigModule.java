package dev.telemetric.module.impl.misc;

import dev.telemetric.Telemetric;
import dev.telemetric.config.ConfigManager;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.TextSetting;
import dev.telemetric.ui.confirm.Confirm;
import dev.telemetric.ui.confirm.ConfirmRequest;
import dev.telemetric.ui.notification.Toasts;

import java.util.ArrayList;
import java.util.List;

/**
 * UI-only: profile management (save, load, create, delete). All of its settings are session state and are
 * not written into the profiles themselves.
 */
public final class ConfigModule extends Module {

    /** Cached so the dropdown never hits the disk every frame. Refreshed when the GUI opens and after file operations. */
    private List<String> profileCache = new ArrayList<>(List.of(ConfigManager.DEFAULT_PROFILE));

    public final ModeSetting profile = add(new ModeSetting(
            "Profile", "Profile to save to / load from", ConfigManager.DEFAULT_PROFILE, () -> profileCache)
            .notPersistent());

    public final ActionSetting save = add(new ActionSetting(
            "Save", "Save current settings into the selected profile", this::saveSelected));

    public final ActionSetting load = add(new ActionSetting(
            "Load", "Load the selected profile", this::loadSelected));

    public final TextSetting newName = add(new TextSetting(
            "New Name", "Name for a new profile (A-Z, 0-9, _ and -)", "", 32)
            .filter(ConfigManager::isProfileChar)
            .notPersistent());

    public final ActionSetting create = add(new ActionSetting(
            "Create", "Save current settings as a new profile", this::createNew));

    public final ActionSetting delete = add(new ActionSetting(
            "Delete", "Delete the selected profile (not the active one)", this::deleteSelected));

    public final BooleanSetting autoSave = add(new BooleanSetting(
            "Auto Save", "Save the active profile when closing the GUI or the game", true)
            .notPersistent());

    public final ActionSetting resetAll = add(new ActionSetting(
            "Reset Defaults", "Reset every module to its default settings (asks first)", () ->
                Confirm.show(new ConfirmRequest("Reset Defaults",
                        "Reset every module to its default settings? With Auto Save on, this is saved to the active "
                                + "profile when the GUI closes.",
                        "Reset", "Cancel", () -> {
                            Telemetric.get().modules().getModules().forEach(Module::resetToDefaults);
                            Toasts.info("All settings reset to defaults");
                        }, null))));

    public ConfigModule() {
        super("Config", "Save, load and manage profiles", Category.MISC, false);
        addMember(new ShareSettingsModule(), false, false);
    }

    @Override
    public void onPostInit() {
        ConfigManager config = Telemetric.get().config();
        autoSave.set(config.isAutoSave());
        autoSave.onChange(config::setAutoSave);
        refreshProfiles();
    }

    /** Re-reads the profile list from disk and selects the active profile. */
    public void refreshProfiles() {
        ConfigManager config = Telemetric.get().config();
        profileCache = new ArrayList<>(config.listProfiles());
        profile.set(config.getActiveProfile());
    }


    /** Saves into the selected profile. Asks first if that isn't the active one, since it overwrites its settings. */
    private void saveSelected() {
        String name = profile.get();
        if (name.equals(Telemetric.get().config().getActiveProfile())) {
            save(name);
            return;
        }
        Confirm.show(new ConfirmRequest("Overwrite Profile",
                "Replace the settings saved in '" + name + "' with your current ones?",
                "Overwrite", "Cancel", () -> save(name), null));
    }

    private void save(String name) {
        if (Telemetric.get().config().saveProfile(name)) Toasts.success("Saved profile '" + name + "'");
        else Toasts.error("Could not save '" + name + "'");
        refreshProfiles();
    }

    private void loadSelected() {
        ConfigManager config = Telemetric.get().config();
        String name = profile.get();
        // auto-save normally runs when the GUI closes: keep what was changed since then before switching away
        if (!name.equals(config.getActiveProfile())) config.autoSaveProfile();
        if (config.loadProfile(name)) Toasts.success("Loaded profile '" + name + "'");
        else Toasts.error("Could not load '" + name + "'");
        refreshProfiles();
    }

    private void createNew() {
        ConfigManager config = Telemetric.get().config();
        String name = ConfigManager.sanitizeName(newName.get());
        if (name == null) {
            Toasts.error("Enter a valid name first");
            return;
        }
        if (config.profileExists(name)) {
            Toasts.error("Profile '" + name + "' already exists");
            return;
        }
        if (config.saveProfile(name)) {
            newName.set("");
            Toasts.success("Created profile '" + name + "'");
        } else {
            Toasts.error("Could not create '" + name + "'");
        }
        refreshProfiles();
    }

    private void deleteSelected() {
        ConfigManager config = Telemetric.get().config();
        String name = profile.get();
        if (name.equals(config.getActiveProfile())) {
            Toasts.error("Can't delete the active profile");
            return;
        }
        Confirm.show(new ConfirmRequest("Delete Profile", "Delete the profile '" + name + "'?",
                "Delete", "Cancel", () -> {
                    if (config.deleteProfile(name)) Toasts.success("Deleted profile '" + name + "'");
                    else Toasts.error("Could not delete '" + name + "'");
                    refreshProfiles();
                }, null));
    }
}
