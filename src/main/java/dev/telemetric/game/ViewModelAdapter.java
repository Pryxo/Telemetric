package dev.telemetric.game;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * First-person hands and held items, plus third-person held-item size (View Model module).
 * {@code ItemInHandRendererMixin}, {@code ItemInHandLayerMixin} and {@code LivingEntityMixin} read the rules here; every effect only applies on Telos.
 */
public final class ViewModelAdapter {

    private ViewModelAdapter() {}

    /**
     * One hand's offset. Values are written for the right arm; the left arm mirrors X position and Y/Z rotation, so
     * "outwards" means the same for both hands.
     */
    public record Transform(float x, float y, float z, float pitch, float yaw, float roll, float scale) {
        public static final Transform NONE = new Transform(0, 0, 0, 0, 0, 0, 1);

        boolean isNone() {
            return equals(NONE);
        }
    }

    /** What the transform moves. */
    public enum Target { BOTH, ITEM, ARM }

    /**
     * @param swingSpeed  1 = vanilla, 2 = twice as fast
     * @param hideTitles  hide both hands while a full-screen Telos title (black/white/static) is shown
     * @param selfMain    third-person size of the item in your main hand (1 = vanilla)
     * @param selfOff     … in your off hand
     * @param otherMain   size of the item in other players' main hand
     * @param otherOff    … in their off hand
     * @param whitelistOn first-person position/rotation/size only for held items named in {@code whitelist}
     * @param whitelist   lower-case plain item names
     */
    public record Rules(Transform main, Transform off, Target target, float swingSpeed, boolean noSwing,
                        boolean noEquip, boolean noAttackDip, boolean hideEmptyHand, boolean hideOffHand,
                        boolean hideTitles, float selfMain, float selfOff,
                        float otherMain, float otherOff, boolean whitelistOn, Set<String> whitelist) {}

    private static volatile Rules rules;

    /** Null means vanilla. */
    public static void setRules(Rules r) {
        rules = r;
    }

    private static Rules active() {
        Rules r = rules;
        return r != null && ServerGate.onTelos() ? r : null;
    }

    // ---- rendering (ItemInHandRendererMixin) --------------------------------------------------------------------

    /** True if this hand should not be drawn at all. */
    public static boolean hideHand(InteractionHand hand) {
        Rules r = active();
        if (r == null) return false;
        if (r.hideOffHand() && hand == InteractionHand.OFF_HAND) return true;
        return r.hideTitles() && HudHideAdapter.fullscreenTitle();
    }

    /** False hides the bare arm (drawn when the hand holds nothing). */
    public static boolean drawBareArm() {
        Rules r = active();
        return r == null || !r.hideEmptyHand();
    }

    public static void transformItem(PoseStack pose, InteractionHand hand, HumanoidArm arm, ItemStack stack) {
        Rules r = active();
        if (r != null && r.target() != Target.ARM && listed(r, stack)) apply(pose, r, hand, arm);
    }

    public static void transformArm(PoseStack pose, InteractionHand hand, HumanoidArm arm, ItemStack stack) {
        Rules r = active();
        if (r != null && r.target() != Target.ITEM && listed(r, stack)) apply(pose, r, hand, arm);
    }

    /** True without a whitelist; with one, only for a held item whose plain name is listed (never the bare arm). */
    private static boolean listed(Rules r, ItemStack stack) {
        if (!r.whitelistOn()) return true;
        if (stack == null || stack.isEmpty()) return false;
        return r.whitelist().contains(CombatAdapter.plainName(stack.getHoverName()).toLowerCase(Locale.ROOT));
    }

    /** Plain names of the items in your hands and inventory, first of each name only (View Model whitelist picker). */
    public static List<String> carriedItemNames() {
        var p = Minecraft.getInstance().player;
        if (p == null) return List.of();
        List<ItemStack> stacks = new ArrayList<>();
        stacks.add(p.getMainHandItem());
        stacks.add(p.getOffhandItem());
        stacks.addAll(p.getInventory().getNonEquipmentItems());
        Set<String> seen = new LinkedHashSet<>();
        List<String> out = new ArrayList<>();
        for (ItemStack s : stacks) {
            if (s == null || s.isEmpty()) continue;
            String name = CombatAdapter.plainName(s.getHoverName());
            if (!name.isBlank() && seen.add(name.toLowerCase(Locale.ROOT))) out.add(name);
        }
        return out;
    }

    private static void apply(PoseStack pose, Rules r, InteractionHand hand, HumanoidArm arm) {
        Transform t = hand == InteractionHand.MAIN_HAND ? r.main() : r.off();
        if (t.isNone()) return;
        float s = arm == HumanoidArm.RIGHT ? 1f : -1f;
        pose.translate(s * t.x(), t.y(), t.z());
        if (t.pitch() != 0) pose.mulPose(Axis.XP.rotationDegrees(t.pitch()));
        if (t.yaw() != 0) pose.mulPose(Axis.YP.rotationDegrees(s * t.yaw()));
        if (t.roll() != 0) pose.mulPose(Axis.ZP.rotationDegrees(s * t.roll()));
        if (t.scale() != 1) pose.scale(t.scale(), t.scale(), t.scale());
    }

    /** The swing progress the first-person renderer uses (0 freezes the hand). */
    public static float swingProgress(float vanilla) {
        Rules r = active();
        return r != null && r.noSwing() ? 0f : vanilla;
    }

    /** Third-person held-item size for the player with this entity id ({@code PlayerItemInHandLayerMixin}). */
    public static float heldItemScale(int entityId, boolean mainHand) {
        Rules r = active();
        if (r == null) return 1f;
        var self = Minecraft.getInstance().player;
        boolean me = self != null && self.getId() == entityId;
        return me ? (mainHand ? r.selfMain() : r.selfOff()) : (mainHand ? r.otherMain() : r.otherOff());
    }

    // ---- equip + attack dip (ItemInHandRendererMixin#tick) -----------------------------------------------------

    /** True swaps a new held item in instantly instead of lowering and raising the hand. */
    public static boolean instantSwap(boolean vanilla) {
        Rules r = active();
        return vanilla || (r != null && r.noEquip());
    }

    /** The attack-cooldown hand height (1 = fully raised). */
    public static float swapScale(float vanilla) {
        Rules r = active();
        return r != null && r.noAttackDip() ? 1f : vanilla;
    }

    // ---- swing speed (LivingEntityMixin) -----------------------------------------------------------------------

    /** The swing duration in ticks for {@code entity}; only your own player changes. */
    public static int swingDuration(LivingEntity entity, int vanilla) {
        Rules r = active();
        if (r == null || r.swingSpeed() == 1f || entity != Minecraft.getInstance().player) return vanilla;
        return Math.max(1, Math.round(vanilla / r.swingSpeed()));
    }
}
