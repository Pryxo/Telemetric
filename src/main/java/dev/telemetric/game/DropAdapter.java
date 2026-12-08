package dev.telemetric.game;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Loot bag events for the drop and pity trackers, as plain strings.
 * <p>
 * A dropped bag shows as a totem pop of {@code telos:<totem>}, read in {@code GameRendererMixin} before Custom Bags
 * swaps the model. The bag-open sound ({@code noise:player.bags.open*}) starts a scan over the next {@link #SCAN_TICKS}
 * ticks that reports each glowing dropped item within {@link #SCAN_RADIUS} blocks once (Telos makes your own loot
 * glow), with its unique id ({@code realm:data_uuid}), so a tracker can tell two copies apart. Picking an item up
 * doesn't matter: the server reset the pity when it dropped. *
 */
public final class DropAdapter {

    /** Receives bag events on the client thread. */
    public interface Listener {
        /** A loot bag dropped. {@code totem} is the item model path without the namespace ({@code mob/pouch/royal_totem}). */
        default void bagPopped(String totem) {}

        /**
         * A dropped item is glowing near you after a bag opened. {@code model} is its full item model id; {@code shiny}
         * = the stack is marked shiny ({@link #isShiny}); {@code itemId} = its unique id ({@link #itemId}).
         */
        default void itemGlowing(String model, boolean shiny, String itemId) {}
    }

    private static final String OPEN_SOUND = "noise:player.bags.open";
    private static final int SCAN_TICKS = 60;
    /** Only your own loot glows, so this can be wide (a shiny landed 12 blocks away and a 10-block scan missed it). */
    private static final double SCAN_RADIUS = 24;

    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final Set<Integer> SEEN = new HashSet<>();
    private static int scanTicks;
    private static boolean registered;

    private DropAdapter() {}

    public static void register() {
        if (registered) return;
        registered = true;
        ClientTickEvents.END_CLIENT_TICK.register(client -> scan());
    }

    public static void addListener(Listener listener) {
        LISTENERS.add(listener);
    }

    /** {@code GameRendererMixin}: a totem pop is about to show {@code stack}. */
    public static void onTotemPop(ItemStack stack) {
        if (!ServerGate.onTelos() || CustomBagAdapter.isPreviewing() || LISTENERS.isEmpty()) return;
        Identifier model = stack.get(DataComponents.ITEM_MODEL);
        if (model == null || !"telos".equals(model.getNamespace())) return;
        for (Listener l : LISTENERS) l.bagPopped(model.getPath());
    }

    /** {@code SoundEngineMixin}: a sound starts. */
    public static void onSound(Identifier sound) {
        if (sound == null || !ServerGate.onTelos() || !sound.toString().startsWith(OPEN_SOUND)) return;
        Minecraft.getInstance().execute(() -> {
            scanTicks = SCAN_TICKS;
            SEEN.clear();
        });
    }

    private static void scan() {
        if (scanTicks <= 0) return;
        scanTicks--;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer self = mc.player;
        if (level == null || self == null || LISTENERS.isEmpty()) return;
        for (ItemEntity e : level.getEntitiesOfClass(ItemEntity.class, self.getBoundingBox().inflate(SCAN_RADIUS),
                it -> it.isAlive() && it.isCurrentlyGlowing())) {
            if (!SEEN.add(e.getId())) continue;
            ItemStack stack = e.getItem();
            Identifier model = stack.get(DataComponents.ITEM_MODEL);
            if (model == null) continue;
            String id = itemId(stack);
            if (id == null) id = "entity:" + e.getId();
            boolean shiny = isShiny(stack);
            for (Listener l : LISTENERS) l.itemGlowing(model.toString(), shiny, id);
        }
    }

    /** A Telos item's unique id ({@code realm:data_uuid}, the same on the ground and in the inventory), or null. */
    private static String itemId(ItemStack stack) {
        Tag uuid = publicValues(stack).get("realm:data_uuid");
        return uuid == null ? null : "uuid:" + uuid;
    }

    private static CompoundTag publicValues(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data == null || data.isEmpty() ? new CompoundTag() : data.copyTag().getCompoundOrEmpty("PublicBukkitValues");
    }

    /**
     * Whether a Telos item stack is a shiny: the {@code telos:shiny} tooltip style, a {@code realm:item_type} ending in
     * {@code -shiny}, or a {@code shiny} entry in its {@code realm:data_features}. Verified live on dropped and held
     * shinies (Leafal Force, Krakatoa): style {@code telos:shiny}, item type and model ending in {@code -shiny}.
     */
    static boolean isShiny(ItemStack stack) {
        Identifier style = stack.get(DataComponents.TOOLTIP_STYLE);
        if (style != null && "shiny".equals(style.getPath())) return true;
        CompoundTag values = publicValues(stack);
        Tag type = values.get("realm:item_type");
        if (type != null && type.toString().replace("\"", "").endsWith("-shiny")) return true;
        Tag features = values.get("realm:data_features");
        return features != null && features.toString().replace("\\\"", "\"").contains("\"shiny\"");
    }
}
