package dev.telemetric.game;

import dev.telemetric.api.ShinyOnly;
import dev.telemetric.tracking.PityScopes;
import dev.telemetric.tracking.TrackingStore;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Game side of Shiny Only mode ({@link ShinyOnly}):
 * <ul>
 *   <li>The item lock: while you're on a Shiny Only character, left and right clicks and swings with armour, weapons
 *       or abilities that aren't shiny do nothing ({@code MinecraftMixin}, {@code MultiPlayerGameModeMixin},
 *       {@code LocalPlayerMixin}); they can't be put in an armour slot or the off hand, and worn ones are taken off
 *       again. Other items (menu, potions, food, keys, ...) still work.</li>
 *   <li>The shiny colours on the mode icon of everyone on a Shiny Only character: Tab list, chat, name tags (here),
 *       Party HUD and {@code /profile} (they ask {@link ShinyOnly} themselves).</li>
 *   <li>Telling the server when your character may have changed (Tab "Class" changed), so it asks Telos again.</li>
 * </ul>
 */
public final class ShinyOnlyAdapter {

    /** Item kinds the lock applies to: the first path part of a Telos item type or model. */
    private static final java.util.Set<String> LOCKED_KINDS = java.util.Set.of("armour", "armor", "weapon", "ability");
    /** Least time between two "only shiny items" hints in the action bar. */
    private static final long HINT_GAP_MS = 3_000;
    /** Sender of a chat line: the first "Name: " at the start or after a non-name char (the mod user badge sits right before the name). */
    private static final Pattern SENDER = Pattern.compile("(?:^|[^A-Za-z0-9_])([A-Za-z0-9_]{3,16}): ");

    /** Least time between two automatic take-offs (the server needs a moment to answer each click). */
    private static final long UNEQUIP_GAP_MS = 500;
    /** Player inventory indices: armour 36 (feet) .. 39 (head), off hand 40. */
    private static final int ARMOR_INV_FIRST = 36, OFFHAND_INV = 40;

    private static long lastHint, lastUnequip;
    /** The Shiny Only character id last reported to the server ("" = none, null = nothing reported yet). */
    private static String reported;

    private ShinyOnlyAdapter() {}

    // ---- item lock ----

    /** The lock is on and {@code hand}'s item is non-shiny armour, a weapon or an ability. Shows a hint if so. */
    public static boolean blocks(Player player, InteractionHand hand) {
        if (player == null || !lockOn()) return false;
        if (!forbidden(player.getItemInHand(hand))) return false;
        hint();
        return true;
    }

    /** The lock is on and the main hand holds a blocked item (left click). */
    public static boolean blocksMainHand() {
        return blocks(Minecraft.getInstance().player, InteractionHand.MAIN_HAND);
    }

    /**
     * Every swing ({@code LocalPlayer#swing}): Telos fires weapons on the swing packet, and not every swing goes through
     * {@code Minecraft#startAttack} (Auto Clicker swings directly), so the swing itself is stopped too.
     */
    public static boolean blocksSwing(InteractionHand hand) {
        return blocks(Minecraft.getInstance().player, hand);
    }

    /** The swap-offhand key would put a blocked item from the main hand into the off hand (the ability slot). */
    public static boolean blocksSwapOffhand(Player player) {
        return blocks(player, InteractionHand.MAIN_HAND);
    }

    /**
     * A click in your own inventory that would equip a blocked item: put it in an armour slot or the off hand
     * (click / drag with it on the cursor, number-key or F swap, or shift-click of an armour piece). Taking items out of
     * those slots is always allowed.
     */
    public static boolean blocksContainerInput(int containerId, int slot, int button, ContainerInput input,
                                               Player player) {
        if (player == null || !lockOn() || containerId != player.inventoryMenu.containerId) return false;
        AbstractContainerMenu menu = player.inventoryMenu;
        boolean equipSlot = isEquipSlot(slot);
        boolean blocked = switch (input) {
            case PICKUP, QUICK_CRAFT -> equipSlot && forbidden(menu.getCarried());
            case SWAP -> {
                if (equipSlot && button >= 0 && button < 9) yield forbidden(player.getInventory().getItem(button));
                yield button == OFFHAND_INV && !equipSlot && slot >= 0 && slot < menu.slots.size()
                        && forbidden(menu.getSlot(slot).getItem());
            }
            case QUICK_MOVE -> !equipSlot && slot >= 0 && slot < menu.slots.size()
                    && menu.getSlot(slot).getItem().has(DataComponents.EQUIPPABLE)
                    && forbidden(menu.getSlot(slot).getItem());
            default -> false;
        };
        if (blocked) hint();
        return blocked;
    }

    private static boolean isEquipSlot(int menuSlot) {
        return (menuSlot >= InventoryMenu.ARMOR_SLOT_START && menuSlot < InventoryMenu.ARMOR_SLOT_END)
                || menuSlot == InventoryMenu.SHIELD_SLOT;
    }

    private static boolean lockOn() {
        return selfActive() && ServerGate.onTelos();
    }

    /** Non-shiny armour, weapon or ability. */
    private static boolean forbidden(ItemStack stack) {
        return stack != null && !stack.isEmpty() && locked(stack) && !DropAdapter.isShiny(stack);
    }

    /**
     * Every client tick: takes a worn blocked item (armour slots, off hand) off again, one per {@link #UNEQUIP_GAP_MS},
     * by shift-clicking it into the inventory. Only with no screen or your own inventory open and an empty cursor.
     */
    private static void autoUnequip() {
        Minecraft mc = Minecraft.getInstance();
        Player p = mc.player;
        if (p == null || mc.gameMode == null || !lockOn()) return;
        if (mc.screen != null && !(mc.screen instanceof InventoryScreen)) return;
        if (p.containerMenu != p.inventoryMenu || !p.inventoryMenu.getCarried().isEmpty()) return;
        long now = System.currentTimeMillis();
        if (now - lastUnequip < UNEQUIP_GAP_MS) return;
        for (int inv = ARMOR_INV_FIRST; inv <= OFFHAND_INV; inv++) {
            if (!forbidden(p.getInventory().getItem(inv))) continue;
            lastUnequip = now;
            if (p.getInventory().getFreeSlot() < 0) {
                overlay("§cShiny Only: make room in your inventory to take off non-shiny gear");
                return;
            }
            // inventory 39 (head) .. 36 (feet) = menu 5 .. 8, off hand 40 = menu 45
            int menuSlot = inv == OFFHAND_INV ? InventoryMenu.SHIELD_SLOT : InventoryMenu.ARMOR_SLOT_START + (39 - inv);
            mc.gameMode.handleContainerInput(p.inventoryMenu.containerId, menuSlot, 0, ContainerInput.QUICK_MOVE, p);
            overlay("§cShiny Only: took off non-shiny gear");
            return;
        }
    }

    private static boolean locked(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data != null && !data.isEmpty()) {
            Tag type = data.copyTag().getCompoundOrEmpty("PublicBukkitValues").get("realm:item_type");
            if (type != null && LOCKED_KINDS.contains(kind(type.toString().replace("\"", "")))) return true;
        }
        Identifier model = stack.get(DataComponents.ITEM_MODEL);
        return model != null && "telos".equals(model.getNamespace()) && LOCKED_KINDS.contains(kind(model.getPath()));
    }

    /** "telos:material/armour/heavy/..." or "armour/heavy/..." → "armour". */
    private static String kind(String id) {
        String path = id.substring(id.indexOf(':') + 1);
        if (path.startsWith("material/")) path = path.substring("material/".length());
        int slash = path.indexOf('/');
        return slash < 0 ? path : path.substring(0, slash);
    }

    private static void hint() {
        long now = System.currentTimeMillis();
        if (now - lastHint < HINT_GAP_MS) return;
        lastHint = now;
        overlay("§cShiny Only: only shiny armour, weapons and abilities");
    }

    private static void overlay(String text) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui != null) mc.gui.setOverlayMessage(Component.literal(text), false);
    }

    // ---- which character you're on ----

    /**
     * Every client tick: tells the server which Shiny Only character you're on ({@link ShinyOnly#report}), from the
     * pity tracker's character binding ({@link PityScopes}: Tab class, level, Fame, Tier Points and fragments, rebound
     * after the hub). No Telos lookup: the server only asks Telos on {@code /tm shiny-only}. Sent when it changes and
     * after every (re)connect.
     */
    public static void tick() {
        autoUnequip();
        if (ShinyOnly.takeReconnected()) reported = null;
        if (!ServerGate.onTelos() || !PityScopes.get().resolved()) return; // keep the last answer meanwhile
        String id = selfCharacter();
        String now = id == null ? "" : id;
        if (now.equals(reported)) return;
        if (ShinyOnly.report(id)) reported = now;
    }

    /**
     * You are on a Shiny Only character right now: the hardcore / group character the pity tracker is bound to
     * ({@link PityScopes#scope}) was linked to a Shiny Only character by {@code /tm shiny-only}. Local only, so it
     * follows a character switch as soon as the tracker rebinds, without asking Telos.
     */
    public static boolean selfActive() {
        return ServerGate.onTelos() && selfCharacter() != null;
    }

    /** The Shiny Only character id linked to the character you're on, or null. */
    private static String selfCharacter() {
        String scope = PityScopes.get().scope();
        if (!PityScopes.isCharacterScope(scope)) return null;
        String id = TrackingStore.of(PlayerAdapter.accountId()).shinyCharacter(scope);
        return id != null && ShinyOnly.isCharacter(id) ? id : null;
    }

    /**
     * After the server made a character Shiny Only: links it to the character the pity tracker is bound to. Returns
     * null when linked, else why not (shown to the player).
     */
    public static String link(String characterId) {
        if (characterId == null) return "the server sent no character";
        PityScopes ps = PityScopes.get();
        String scope = ps.scope();
        if (!ps.resolved() || !PityScopes.isCharacterScope(scope)) return "your character isn't recognised yet";
        TrackingStore store = TrackingStore.of(PlayerAdapter.accountId());
        String other = store.shinyScopeOf(characterId);
        if (other != null && !other.equals(scope)) {
            // Telos still named the character you played before this one
            return "Telos still showed your previous character. Wait a minute, then try again";
        }
        store.setShinyCharacter(scope, characterId);
        reported = null; // tell the server right away
        return null;
    }

    /** Ironman and group characters can be Shiny Only: the pity tracker must know which one you're on. */
    public static boolean characterKnown() {
        return PityScopes.get().resolved() && PityScopes.isCharacterScope(PityScopes.get().scope());
    }

    /** Your current mode from the Tab list: "hardcore" (ironman), "group", "normal", "seasonal" or "". */
    public static String currentMode() {
        TelosCharacter c = TelosCharacter.current().orElse(null);
        return c == null ? "" : c.mode();
    }

    // ---- shiny mode icons in text ----

    /** {@code text} with every mode icon in the moving shiny colours, or {@code text} itself if it has none. */
    public static Component shinyModeIcons(Component text) {
        if (text == null) return null;
        boolean[] found = {false};
        text.visit((style, s) -> {
            if (s.codePoints().anyMatch(TelosCharacter::isModeGlyph)) found[0] = true;
            return found[0] ? Optional.of(Boolean.TRUE) : Optional.empty();
        }, Style.EMPTY);
        if (!found[0]) return text;
        MutableComponent out = Component.empty();
        text.visit((style, s) -> {
            StringBuilder plain = new StringBuilder();
            for (int c = 0; c < s.length(); ) {
                int cp = s.codePointAt(c);
                int n = Character.charCount(cp);
                if (TelosCharacter.isModeGlyph(cp)) {
                    if (!plain.isEmpty()) {
                        out.append(Component.literal(plain.toString()).withStyle(style));
                        plain.setLength(0);
                    }
                    net.minecraft.network.chat.TextColor icon = AnimatedTextAdapter.shinyIcon(cp);
                    out.append(Component.literal(s.substring(c, c + n))
                            .withStyle(icon == null ? style : style.withColor(icon)));
                } else {
                    plain.append(s, c, c + n);
                }
                c += n;
            }
            if (!plain.isEmpty()) out.append(Component.literal(plain.toString()).withStyle(style));
            return Optional.empty();
        }, Style.EMPTY);
        return out;
    }

    /** Tab list entry: shiny mode icon if the entry's player is on a Shiny Only character. */
    public static Component tabName(PlayerInfo info, Component name) {
        if (name == null || info == null) return name;
        // your own character info ("Class: <mode icon> Lvl 70 Knight") while you're on a Shiny Only character
        if (selfActive() && name.getString().replaceFirst("^[^A-Za-z]+", "").startsWith("Class")) {
            return shinyModeIcons(name);
        }
        if (!ShinyOnly.any()) return name;
        String profileName = info.getProfile().name();
        boolean shiny = ShinyOnly.isPlayer(info.getProfile().id().toString()) || ShinyOnly.isPlayerName(profileName);
        if (!shiny) {
            Component display = info.getTabListDisplayName();
            if (display == null) return name;
            String s = display.getString().strip();
            int space = s.lastIndexOf(' ');
            shiny = ShinyOnly.isPlayerName(space < 0 ? s : s.substring(space + 1));
        }
        return shiny ? shinyModeIcons(name) : name;
    }

    /** Chat line: shiny mode icons if the sender is on a Shiny Only character. */
    public static Component chat(Component message) {
        if (message == null || !ShinyOnly.any()) return message;
        Matcher m = SENDER.matcher(message.getString());
        return m.find() && ShinyOnly.isPlayerName(m.group(1)) ? shinyModeIcons(message) : message;
    }

    /** A name tag whose player is on a Shiny Only character. */
    public static boolean shinyNametag(Display.TextDisplay display) {
        if (!ShinyOnly.any() || !NametagAdapter.isNametag(display)) return false;
        Player owner = NametagAdapter.owner(display);
        return owner != null && ShinyOnly.isPlayer(owner.getUUID().toString());
    }
}
