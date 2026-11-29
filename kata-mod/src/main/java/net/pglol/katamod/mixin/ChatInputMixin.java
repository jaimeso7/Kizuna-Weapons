package net.pglol.katamod.mixin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ChatScreen;
import net.pglol.kata.client.Ui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Typing in chat: the line you write on is an ink bar with a vermilion edge under it. */
@Mixin(ChatScreen.class)
public abstract class ChatInputMixin {
    @ModifyArg(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/DrawContext;fill(IIIII)V"), index = 4, require = 0)
    private int kata$ink(int col) {
        return 0xE00F1012;
    }

    @Inject(method = "render", at = @At("TAIL"), require = 0)
    private void kata$edge(DrawContext c, int mx, int my, float d, CallbackInfo ci) {
        int w = c.getScaledWindowWidth(), h = c.getScaledWindowHeight();
        c.fill(2, h - 3, w - 2, h - 2, Ui.alpha(0xC8342B, 0.9f));
        c.fill(2, h - 14, 4, h - 3, Ui.alpha(0xE0A64A, 0.9f));
    }
}
