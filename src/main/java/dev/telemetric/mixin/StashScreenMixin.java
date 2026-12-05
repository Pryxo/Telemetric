package dev.telemetric.mixin;

import dev.telemetric.game.StashAdapter;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * While the stash overlay replaces the Telos stash, the container's own drawing (slots,
 * labels/texture glyph, carried item, tooltip) is skipped, and the overlay draws everything in
 * {@code ScreenEvents.afterExtract}. {@code hoveredSlot} is cleared so the vanilla slot keys (Q, 1-9, F) do nothing.
 * <p>
 * The real slots are invisible but still at their vanilla positions, under the overlay's page cards. Other mods find
 * the slot under the mouse with {@code getHoveredSlot(x, y)} and click it themselves, outside the screen's own mouse
 * handling (Mouse Tweaks: Shift + drag quick-moves, wheel moves, RMB drag) — that moved hidden items, e.g. an item the
 * overlay just shift-clicked out went straight back in. So no slot is ever "under the mouse" while the overlay is up.
 */
@Mixin(AbstractContainerScreen.class)
public abstract class StashScreenMixin {

    @Shadow
    protected Slot hoveredSlot;

    @Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true)
    private void telemetric$hideForStash(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta,
                                         CallbackInfo ci) {
        if (StashAdapter.replacesScreen((Object) this)) {
            hoveredSlot = null;
            ci.cancel();
        }
    }

    @Inject(method = "getHoveredSlot", at = @At("HEAD"), cancellable = true)
    private void telemetric$noSlotUnderOverlay(double mouseX, double mouseY, CallbackInfoReturnable<Slot> cir) {
        if (StashAdapter.replacesScreen((Object) this)) cir.setReturnValue(null);
    }
}
