package dev.telemetric.module.impl.visual;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.telemetric.data.TelosData;
import dev.telemetric.data.TelosData.Bag;
import dev.telemetric.game.CustomBagAdapter;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.Setting;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.GroupSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.ui.notification.Toasts;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Own picture (PNG / JPG / GIF) and drop sound (OGG / WAV / MP3) per loot bag, chosen with a file picker and copied to
 * {@code config/telemetric/custom/bags/}. Bag types come from {@code data/tables/rarities.json}; each bag is its own
 * Settings window tab ({@link BagTab}) with its own picture, sound and look.
 */
public final class CustomBagsModule extends Module {

    /** Default look for a bag that has no tab (added by a data update after start). */
    private static final CustomBagAdapter.Style FALLBACK = new CustomBagAdapter.Style(1f, true, 1f, 0.25f, 1f, 0f, 6f, false);
    private static final String SHINY_KEY = "shiny";
    /** Settings-window tab order; bags not listed follow in data order. */
    private static final java.util.List<String> TAB_ORDER = java.util.List.of(
            "irradiated", "gilded", "royal", "bloodshot", "voidbound", "unholy", "companion", "shiny");

    private static int tabRank(Bag b) {
        int i = TAB_ORDER.indexOf(b.label().toLowerCase(java.util.Locale.ROOT));
        return i < 0 ? TAB_ORDER.size() : i;
    }

    private final BooleanSetting stopOnWorldChange = add(new BooleanSetting("Stop On World Change",
            "Stop the custom sound when you change world or dimension. Off = it keeps playing", true));
    private final ModeSetting quality = add(new ModeSetting("Picture Quality",
            "Resolution your pictures and GIFs load at. Lower = less memory and less work per frame. Original = the file's own"
                    + " size (up to 2048 px)",
            "High", "Low", "Medium", "High", "Original"));
    private final Map<String, BagTab> tabs = new LinkedHashMap<>();

    /** Longest side the pictures decode at for the chosen quality. */
    private int qualityPx() {
        return switch (quality.get()) {
            case "Low" -> 256;
            case "Medium" -> 512;
            case "Original" -> 2048;
            default -> 1024;
        };
    }

    public CustomBagsModule() {
        super("Custom Bags", "Your own picture and drop sound for loot bags", Category.INVENTORY);
        java.util.List<Bag> bags = new java.util.ArrayList<>(TelosData.BAGS.get().list());
        bags.sort(java.util.Comparator.comparingInt(CustomBagsModule::tabRank)); // stable: others keep data order
        for (Bag b : bags) tabs.put(b.key(), new BagTab(b));
        syncOn(() -> CustomBagAdapter.setSettings(isEnabled()
                ? new CustomBagAdapter.Settings(stopOnWorldChange.get(), qualityPx(), this::style) : null),
                stopOnWorldChange, quality);
    }

    @Override
    public String getWarning() {
        return "Custom bag pictures and sounds change how loot bags look and sound on your screen.\n\n"
                        + "Using custom bag textures is a valid reason for a reimbursement to be denied.\n\n"
                        + "Enable Custom Bags anyway?";
    }

    private CustomBagAdapter.Style style(String bagKey) {
        BagTab t = tabs.get(bagKey);
        return t == null ? FALLBACK : t.style();
    }

    /** Old configs had one set of values for every bag: give them to each bag that has no own value yet. */
    @Override
    public void fromJson(JsonObject json) {
        super.fromJson(json);
        if (!json.has("settings") || !json.get("settings").isJsonObject()) return;
        JsonObject values = json.getAsJsonObject("settings");
        JsonElement oldShiny = values.get("Shiny Effect");
        for (BagTab t : tabs.values()) {
            t.migrate(values, "Sound Volume", t.volume);
            t.migrate(values, "Show Banner", t.showBanner);
            t.migrate(values, "Picture Size", t.size);
            t.migrate(values, "Picture Thickness", t.thickness);
            t.migrate(values, "Animation Speed", t.animSpeed);
            t.migrate(values, "Shiny Strength", t.shinyStrength);
            t.migrate(values, "Max Sound Length", t.maxLength);
            if (oldShiny != null && oldShiny.isJsonPrimitive() && !values.has(t.shiny.getName())) {
                String mode = oldShiny.getAsString();
                t.shiny.set(mode.equals("All Bags") || mode.equals("Shiny Bag") && t.bag.key().equals(SHINY_KEY));
            }
        }
    }

    private static void report(String error, String success) {
        if (error == null) Toasts.success(success);
        else Toasts.error(error);
    }

    /** One bag's tab: a top-level group (= a sidebar entry in the Settings window) with that bag's own settings. */
    private final class BagTab {
        final Bag bag;
        final NumberSetting volume, size, thickness, animSpeed, shinyStrength, maxLength;
        final BooleanSetting showBanner, shiny, fullClip;

        BagTab(Bag bag) {
            this.bag = bag;
            String p = bag.label() + " ";
            GroupSetting tab = add(new GroupSetting(bag.label() + " Bag", "Picture, sound and look of the "
                    + bag.label() + " bag").withLabel(bag.label()));
            add(tab.child(new ActionSetting(p + "Set Picture", "Pick a JPG or MP4 (max 15 MB) or a PNG, animated PNG or GIF (max 50 MB) for this bag. "
                    + "MP4 must be H.264 Baseline profile without transparency (ffmpeg: -c:v libx264 -profile:v baseline -pix_fmt yuv420p). "
                    + "A message shows once the picture is loaded",
                    () -> CustomBagAdapter.pickImage(bag, err -> report(err, "Picture loaded for " + bag.label())))
                    .withLabel("Set Picture")));
            add(tab.child(new ActionSetting(p + "Clear Picture", "Back to the normal bag picture",
                    () -> Toasts.info(CustomBagAdapter.clear(bag, true) ? "Picture removed" : "No custom picture"))
                    .withLabel("Clear Picture")));
            add(tab.child(new ActionSetting(p + "Set Sound",
                    "Pick an OGG, WAV or MP3 file (max 15 MB, cut at Max Sound Length) for this bag",
                    () -> CustomBagAdapter.pickSound(bag, err -> report(err, "Sound set for " + bag.label())))
                    .withLabel("Set Sound")));
            add(tab.child(new ActionSetting(p + "Clear Sound", "Back to the normal drop sound",
                    () -> Toasts.info(CustomBagAdapter.clear(bag, false) ? "Sound removed" : "No custom sound"))
                    .withLabel("Clear Sound")));
            add(tab.child(new ActionSetting(p + "Preview", "Show this bag's drop with your picture and sound",
                    this::preview).withLabel("Preview")));
            volume = value(tab, new NumberSetting(p + "Sound Volume", "Loudness of this bag's custom drop sound",
                    100, 5, 100, 5).withSuffix("%").withLabel("Sound Volume"));
            maxLength = value(tab, new NumberSetting(p + "Max Sound Length",
                    "This bag's custom sound is cut off (with a short fade) after this long", 6, 1, 30, 1)
                    .withSuffix(" s").withLabel("Max Sound Length"));
            showBanner = value(tab, new BooleanSetting(p + "Show Banner",
                    "Show the bag's name banner above your picture", true).withLabel("Show Banner"));
            size = value(tab, new NumberSetting(p + "Picture Size",
                    "How big the drop pop is while it shows your picture", 100, 25, 300, 5)
                    .withSuffix("%").withLabel("Picture Size"));
            thickness = value(tab, new NumberSetting(p + "Picture Thickness",
                    "How deep (3D) your picture is. Lower = flatter", 25, 0, 100, 5)
                    .withSuffix("%").withLabel("Picture Thickness"));
            animSpeed = value(tab, new NumberSetting(p + "Animation Speed",
                    "How fast the drop pop plays while it shows your picture. Lower = it stays on screen longer "
                            + "(the GIF itself keeps its speed)", 100, 5, 100, 5).withSuffix("%").withLabel("Animation Speed"));
            fullClip = value(tab, new BooleanSetting(p + "Play Full Clip",
                    "Keep the drop on screen until your GIF / animated PNG has played once (up to its full length, "
                            + "e.g. a 30 s clip), instead of the usual few seconds", false).withLabel("Play Full Clip"));
            shiny = value(tab, new BooleanSetting(p + "Shiny Effect",
                    "Animated rainbow tint, outline and glint on your picture, like the Telos shiny pouch",
                    bag.key().equals(SHINY_KEY)).withLabel("Shiny Effect"));
            shinyStrength = value(tab, new NumberSetting(p + "Shiny Strength",
                    "How strongly the shiny effect colours your picture", 60, 10, 100, 5)
                    .withSuffix("%").withLabel("Shiny Strength").visibleWhen(shiny::get));
        }

        private <S extends Setting<?>> S value(GroupSetting tab, S setting) {
            return add(tab.child(setting));
        }

        CustomBagAdapter.Style style() {
            return new CustomBagAdapter.Style(volume.getFloat() / 100f, showBanner.get(), size.getFloat() / 100f,
                    thickness.getFloat() / 100f, animSpeed.getFloat() / 100f,
                    shiny.get() ? shinyStrength.getFloat() / 100f : 0f, maxLength.getFloat(), fullClip.get());
        }

        /** Reads an old shared value ({@code oldKey}) into {@code into} unless this bag has its own saved value. */
        void migrate(JsonObject saved, String oldKey, Setting<?> into) {
            JsonElement old = saved.get(oldKey);
            if (old == null || saved.has(into.getName())) return;
            try {
                into.fromJson(old);
            } catch (RuntimeException ignored) {
                // malformed old value, keep the default
            }
        }

        private void preview() {
            if (!isEnabled()) {
                Toasts.info("Turn Custom Bags on first");
                return;
            }
            if (CustomBagAdapter.isProcessing(bag.key())) Toasts.info("Still loading the picture…");
            else if (CustomBagAdapter.imageFailed(bag.key())) Toasts.error("This bag's picture could not be decoded - set it again");
            else if (!CustomBagAdapter.hasImage(bag.key()) && !CustomBagAdapter.hasSound(bag.key()))
                Toasts.info("No picture or sound set for " + bag.label());
            CustomBagAdapter.preview(bag);
        }
    }
}
