package dev.telemetric.game;

import com.mojang.authlib.GameProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.world.entity.player.PlayerSkin;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Skin textures by UUID, for player heads in HUDs (Party HUD). A player whose real tab entry is on your server uses
 * that entry's skin; anyone else is looked up once (Mojang profile, off-thread) and kept for the session. Until the
 * skin is there, the default skin for that UUID is returned. Draw the face with UV (8, 8) and the hat with (40, 8), 8×8
 * each, of the 64×64 texture.
 */
public final class PlayerHeadAdapter {

    private static final Map<UUID, Supplier<PlayerSkin>> LOOKUPS = new ConcurrentHashMap<>();
    private static final Set<UUID> ASKED = ConcurrentHashMap.newKeySet();

    private PlayerHeadAdapter() {}

    /** The skin texture id of {@code uuid} ({@code ns:path}), or null for a malformed UUID. Client thread. */
    public static String skin(String uuid) {
        UUID id;
        try {
            id = UUID.fromString(uuid);
        } catch (IllegalArgumentException | NullPointerException e) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.getConnection() != null) {
            PlayerInfo info = mc.getConnection().getPlayerInfo(id);
            if (info != null) return texture(info.getSkin());
        }
        Supplier<PlayerSkin> lookup = LOOKUPS.get(id);
        if (lookup != null) return texture(lookup.get());
        if (ASKED.add(id)) {
            CompletableFuture.runAsync(() -> {
                GameProfile gp;
                try {
                    gp = mc.services().profileResolver().fetchById(id).orElse(null);
                } catch (RuntimeException e) {
                    gp = null;
                }
                if (gp != null) {
                    GameProfile profile = gp;
                    mc.execute(() -> LOOKUPS.put(id, mc.getSkinManager().createLookup(profile, true)));
                }
            });
        }
        return texture(DefaultPlayerSkin.get(id));
    }

    private static String texture(PlayerSkin skin) {
        return skin.body().texturePath().toString();
    }
}
