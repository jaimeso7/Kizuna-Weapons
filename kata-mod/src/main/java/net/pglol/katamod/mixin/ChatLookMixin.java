package net.pglol.katamod.mixin;

import net.minecraft.client.gui.hud.ChatHud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Chat in Kata's ink: every backing Minecraft draws behind it takes the interface's colour (its own fade kept). */
@Mixin(ChatHud.class)
public abstract class ChatLookMixin {
    @ModifyArg(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/DrawContext;fill(IIIII)V"), index = 4, require = 0)
    private int kata$ink(int col) {
        int a = col >>> 24;
        // The line backings: ink, a little stronger; the scroll bar and the unread marker: gold.
        if ((col & 0xFFFFFF) == 0) return Math.min(255, (int) (a * 1.35f)) << 24 | 0x0F1012;
        return (a << 24) | 0xE0A64A;
    }
}
