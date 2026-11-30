package dev.telemetric.game;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Telos items in your inventory for the Trait Editor: item type, traits and tier points from
 * {@code custom_data.PublicBukkitValues} ({@code realm:item_type}, {@code realm:data_features} → {@code traits},
 * {@code realm:data_uuid}) and the lore. Also moves an item into your hand, since {@code /realm item trait} edits the
 * held item.
 */
public final class RealmItemAdapter {

    /** Inventory slots 0-8 are the hotbar, 9-35 the main inventory. */
    public static final int HOTBAR = 9, INVENTORY = 36;
    private static final Pattern TIER_POINTS = Pattern.compile("(\\d+) Tier Points");

    /**
     * One item.
     *
     * @param slot       inventory slot (0-35)
     * @param type       {@code telos:weapon/staff/ut-chariot}
     * @param traits     trait ids without {@code telos:}, slot 1 first ({@code weapon/slot1/attack5})
     * @param tierPoints from the lore, -1 if none
     * @param uuid       {@code realm:data_uuid} as text ("" if none)
     */
    public record RealmItem(int slot, GameItem item, String name, String type, List<String> traits, int tierPoints,
                            String uuid) {
        /** Only untiered items (type {@code …/ut-…}, or over 10 tier points) can take traits. */
        public boolean editable() {
            String last = type.substring(type.lastIndexOf('/') + 1);
            return last.startsWith("ut-") || tierPoints > 10;
        }

        /** {@code weapon} / {@code armour} / {@code ability} / … */
        public String kind() {
            String path = type.substring(type.indexOf(':') + 1);
            int slash = path.indexOf('/');
            return slash < 0 ? path : path.substring(0, slash);
        }
    }

    private RealmItemAdapter() {}

    /** Every Telos item in the hotbar and main inventory, hotbar first. */
    public static List<RealmItem> inventory() {
        LocalPlayer p = Minecraft.getInstance().player;
        List<RealmItem> out = new ArrayList<>();
        if (p == null) return out;
        for (int i = 0; i < INVENTORY; i++) {
            RealmItem item = read(i, p.getInventory().getItem(i));
            if (item != null) out.add(item);
        }
        return out;
    }

    /** The item in inventory slot {@code slot} (0-35), or null if it's not a Telos item. */
    public static RealmItem at(int slot) {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p == null || slot < 0 || slot >= INVENTORY) return null;
        return read(slot, p.getInventory().getItem(slot));
    }

    public static int selectedSlot() {
        LocalPlayer p = Minecraft.getInstance().player;
        return p == null ? -1 : p.getInventory().getSelectedSlot();
    }

    /**
     * Puts the item of inventory slot {@code slot} in your hand: selects it if it's in the hotbar, else swaps it with
     * the selected hotbar slot. The game sends the new held slot on its next tick. Returns false if that can't be done.
     */
    public static boolean hold(int slot) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.gameMode == null || slot < 0 || slot >= INVENTORY) return false;
        if (slot < HOTBAR) {
            p.getInventory().setSelectedSlot(slot);
            return true;
        }
        if (p.containerMenu != p.inventoryMenu) return false;
        // inventory menu: main inventory slots 9-35 keep their numbers; SWAP with a hotbar button moves it there
        mc.gameMode.handleContainerInput(p.inventoryMenu.containerId, slot, p.getInventory().getSelectedSlot(),
                ContainerInput.SWAP, p);
        return true;
    }

    private static RealmItem read(int slot, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null || data.isEmpty()) return null;
        CompoundTag bukkit = data.copyTag().getCompoundOrEmpty("PublicBukkitValues");
        String type = bukkit.getStringOr("realm:item_type", "");
        if (type.isEmpty()) return null;
        List<String> traits = new ArrayList<>();
        ListTag features = bukkit.getListOrEmpty("realm:data_features");
        for (int i = 0; i < features.size(); i++) {
            String json = features.getStringOr(i, "");
            try {
                JsonElement e = JsonParser.parseString(json);
                if (!e.isJsonObject() || !"traits".equals(str(e, "type"))) continue;
                var arr = e.getAsJsonObject().getAsJsonArray("traits");
                if (arr != null) for (JsonElement t : arr) if (t.isJsonPrimitive()) traits.add(t.getAsString());
            } catch (RuntimeException ignored) {
                // not JSON: not a feature we read
            }
        }
        net.minecraft.nbt.Tag uuidTag = bukkit.get("realm:data_uuid");
        String uuid = uuidTag == null ? "" : uuidTag.toString();
        return new RealmItem(slot, new GameItem(stack.copy()), plain(stack.getHoverName()).strip(), type,
                List.copyOf(traits), tierPoints(stack), uuid);
    }

    private static String str(JsonElement e, String key) {
        JsonElement v = e.getAsJsonObject().get(key);
        return v != null && v.isJsonPrimitive() ? v.getAsString() : "";
    }

    private static int tierPoints(ItemStack stack) {
        ItemLore lore = stack.get(DataComponents.LORE);
        if (lore == null) return -1;
        for (Component line : lore.lines()) {
            Matcher m = TIER_POINTS.matcher(line.getString());
            if (m.find()) return Integer.parseInt(m.group(1));
        }
        return -1;
    }

    /** The name without the pack's spacing glyphs ({@code U+F801}) and brackets: {@code [requiem]} → {@code requiem}. */
    private static String plain(Component name) {
        StringBuilder sb = new StringBuilder();
        name.getString().codePoints().filter(cp -> cp < 0xE000 || cp > 0xF8FF).forEach(sb::appendCodePoint);
        String s = sb.toString().strip();
        if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length() - 1);
        return s;
    }
}
