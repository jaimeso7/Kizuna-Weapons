package net.pglol.katamod.mixin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.hud.ChatHud;
import net.minecraft.client.gui.hud.MessageIndicator;
import net.minecraft.network.message.MessageSignatureData;
import net.minecraft.text.Text;
import net.minecraft.text.TranslatableTextContent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Chat, Kata's way and kept minimal: names are a gold handle (no brackets) and the words follow; the lines
 * float over the world on only a faint ink backing; typing, they sit in one quiet ink sheet with a
 * vermilion edge instead of a box behind every line.
 */
@Mixin(ChatHud.class)
public abstract class ChatLookMixin {
    @ModifyArg(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/DrawContext;fill(IIIII)V"), index = 4, require = 0)
    private int kata$ink(int col) {
        ChatHud self = (ChatHud) (Object) this;
        int a = col >>> 24;
        if ((col & 0xFFFFFF) != 0) return (a << 24) | 0xE0A64A; // the scroll bar: gold
        if (self.isChatFocused()) return 0; // the sheet behind (below) does it
        return ((int) (a * 0.55f)) << 24 | 0x0F1012;
    }

    @Inject(method = "render", at = @At("HEAD"), require = 0)
    private void kata$sheet(DrawContext c, int tick, int mx, int my, boolean focused, CallbackInfo ci) {
        ChatHud self = (ChatHud) (Object) this;
        if (!self.isChatFocused()) return;
        double s = self.getChatScale();
        int w = (int) Math.ceil(self.getWidth() * s) + 14, h = (int) Math.ceil(self.getHeight() * s) + 6;
        int bottom = c.getScaledWindowHeight() - 38, top = bottom - h;
        c.fill(0, top, w, bottom, 0xC80F1012);
        c.fill(0, top, 2, bottom, 0xFFC8342B);
        c.fill(2, top, w, top + 1, 0x55E0A64A);
    }

    @ModifyVariable(method = "addMessage(Lnet/minecraft/text/Text;Lnet/minecraft/network/message/MessageSignatureData;Lnet/minecraft/client/gui/hud/MessageIndicator;)V", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 0)
    private Text kata$handle(Text message) {
        try {
            if (message.getContent() instanceof TranslatableTextContent t && t.getKey().equals("chat.type.text") && t.getArgs().length >= 2) {
                Object name = t.getArgs()[0], body = t.getArgs()[1];
                Text n = name instanceof Text nt ? nt.copy() : Text.literal(String.valueOf(name));
                Text b = body instanceof Text bt ? bt : Text.literal(String.valueOf(body));
                return Text.empty().append(n.copy().styled(st -> st.withColor(0xE0A64A))).append(Text.literal("  ")).append(b);
            }
        } catch (Throwable ignored) {
        }
        return message;
    }
}
