package dev.telemetric.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.telemetric.module.CombinedModule;
import dev.telemetric.module.Module;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Upgrades saved modules from before the 1.0.6 merges (Weapon / Ability / Armor Cooldown → Cooldowns, ...). The members
 * still save under their old names, so only the entry of the new {@link CombinedModule} is missing: it's added so that
 * exactly the features that were on stay on.
 */
public final class ModuleMerges {

    private ModuleMerges() {}

    /**
     * @param saved   module name → JSON (a profile's "modules" object or a decoded share code), changed in place
     * @param partial true for a share code: it only covers some modules, and the current state of the rest must stay
     */
    public static void upgrade(JsonObject saved, List<Module> modules, boolean partial) {
        for (Module module : modules) {
            if (module instanceof CombinedModule host) addHost(saved, host, partial);
        }
        if (!partial) renameShared(saved, modules);
    }

    private static void addHost(JsonObject saved, CombinedModule host, boolean partial) {
        // a host that is on by default (UI Tweaks) needs no entry: its members keep their own on/off state
        if (saved.has(host.getName()) || host.isOnByDefault()) return;
        List<JsonObject> known = new ArrayList<>();
        List<Module> missing = new ArrayList<>();
        boolean anyOn = false;
        JsonElement bind = null;
        for (Module member : host.getMembers()) {
            JsonElement e = saved.get(member.getName());
            if (e == null || !e.isJsonObject()) {
                missing.add(member);
                continue;
            }
            JsonObject json = e.getAsJsonObject();
            known.add(json);
            anyOn |= isTrue(json.get("enabled"));
            // a member without its own Toggle Key hands its old bind to the combined module
            if (bind == null && !member.hasOwnKey() && json.has("bind") && !ConfigManager.isNoBind(json.get("bind"))) {
                bind = json.get("bind");
            }
        }
        if (known.isEmpty()) return;
        if (!anyOn && partial) return; // only switches members off; the others may be on
        JsonObject entry = new JsonObject();
        entry.addProperty("enabled", anyOn);
        if (bind != null) entry.add("bind", bind.deepCopy());
        if (anyOn) {
            // members the file doesn't know were off
            for (Module member : missing) {
                if (partial && member.isEnabled()) continue;
                JsonObject off = new JsonObject();
                off.addProperty("enabled", false);
                saved.add(member.getName(), off);
            }
        } else {
            // everything was off: the combined module is off, and turning it on shows all of it
            for (JsonObject json : known) json.addProperty("enabled", true);
        }
        saved.add(host.getName(), entry);
    }

    /** Share Settings → Modules: a ticked member becomes its host, the only one still listed. */
    private static void renameShared(JsonObject saved, List<Module> modules) {
        if (!(saved.get("Share Settings") instanceof JsonObject share)
                || !(share.get("settings") instanceof JsonObject settings)
                || !(settings.get("Modules") instanceof JsonArray names)) return;
        Set<String> out = new LinkedHashSet<>();
        for (JsonElement e : names) {
            if (!e.isJsonPrimitive()) continue;
            String name = e.getAsString();
            for (Module m : modules) {
                if (m.getHost() != null && m.getName().equalsIgnoreCase(name)) name = m.getHost().getName();
            }
            out.add(name);
        }
        JsonArray next = new JsonArray();
        out.forEach(next::add);
        settings.add("Modules", next);
    }

    private static boolean isTrue(JsonElement e) {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() && e.getAsBoolean();
    }
}
