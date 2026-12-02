package dev.telemetric.game;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Reads the health of the real players loaded around you (for the Heal Indicator). Telos syncs other players' current
 * and max health through the normal entity data, so {@code getHealth()/getMaxHealth()} are the real values.
 */
public final class AllyHealthAdapter {

    /**
     * One player in range. {@code x/y/z} are the interpolated feet, {@code groundY} the floor under them (feet Y while
     * standing, the block top below while jumping or falling), {@code width/height} the hitbox size.
     */
    public record Ally(int id, String name, boolean self, double x, double y, double z, double groundY,
                       double width, double height, float health, float max, double distanceSq) {
        /** 0..1; 1 when the max is unknown. */
        public float fraction() {
            return max <= 0 ? 1f : Math.clamp(health / max, 0f, 1f);
        }
    }

    private static final int MAX_DROP = 6;

    private AllyHealthAdapter() {}

    /**
     * Real players (version-4 UUIDs) within {@code range} blocks, nearest first. Skips dead, invisible and spectating
     * players and anyone Hide Players hides. Empty outside a world.
     */
    public static List<Ally> scan(double range, boolean includeSelf, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer me = mc.player;
        if (level == null || me == null) return List.of();
        double r2 = range * range;
        List<Ally> out = new ArrayList<>();
        for (Player pl : level.players()) {
            boolean self = pl == me;
            if (self && !includeSelf) continue;
            if (!self && pl.getUUID().version() != 4) continue;
            if (pl.isRemoved() || !pl.isAlive() || pl.getHealth() <= 0 || pl.isSpectator()) continue;
            if (!self && (pl.isInvisibleTo(me) || PlayerVisibilityAdapter.isHidden(pl))) continue;
            double d2 = pl.distanceToSqr(me);
            if (d2 > r2) continue;
            double x = Mth.lerp(partialTick, pl.xo, pl.getX());
            double y = Mth.lerp(partialTick, pl.yo, pl.getY());
            double z = Mth.lerp(partialTick, pl.zo, pl.getZ());
            double ground = pl.onGround() ? y : BossStageAdapter.groundY(level, pl, y + 0.01, MAX_DROP);
            out.add(new Ally(pl.getId(), pl.getScoreboardName(), self, x, y, z, ground, pl.getBbWidth(),
                    pl.getBbHeight(), pl.getHealth(), pl.getMaxHealth(), d2));
        }
        out.sort(Comparator.comparingDouble(Ally::distanceSq));
        return out;
    }
}
