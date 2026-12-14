package dev.telemetric.mixin;

import dev.telemetric.data.EmojiImages;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Animated (GIF) emojis ({@link EmojiImages}): text holds the emoji's first frame character; this swaps it for the
 * current frame where the font looks up each character's glyph while preparing text for drawing. All frames have
 * the same width, so layout and widths are unaffected. {@code require = 0}: if a font mod replaces this code, GIF
 * emojis just show their first frame.
 */
@Mixin(targets = "net.minecraft.client.gui.Font$PreparedTextBuilder")
public abstract class FontEmojiFrameMixin {

    @ModifyArg(method = "accept(ILnet/minecraft/network/chat/Style;I)Z", require = 0, index = 0,
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/Font;getGlyph(ILnet/minecraft/network/chat/Style;)Lnet/minecraft/client/gui/font/glyphs/BakedGlyph;"))
    private int telemetric$emojiFrame(int codepoint) {
        return EmojiImages.frame(codepoint);
    }
}
