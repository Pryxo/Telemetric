package dev.telemetric.mixin;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.network.chat.Style;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Looks up a glyph by code point and style (the shiny mode icon swap in {@link FontAnimatedColorMixin}). */
@Mixin(Font.class)
public interface FontAccessor {

    @Invoker("getGlyph")
    BakedGlyph telemetric$getGlyph(int codePoint, Style style);
}
