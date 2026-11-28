package net.pglol.kata.client.mixin;

import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Esc is the meditation menu (on its System tab), not Minecraft's game menu. F3+Esc still just pauses. */
@Mixin(MinecraftClient.class)
public abstract class GameMenuMixin {
    @Inject(method = "openGameMenu", at = @At("HEAD"), cancellable = true)
    private void kata$menu(boolean pauseOnly, CallbackInfo ci) {
        MinecraftClient mc = (MinecraftClient) (Object) this;
        if (pauseOnly || mc.player == null || mc.currentScreen != null) return;
        mc.setScreen(new net.pglol.kata.client.MeditationScreen(net.pglol.kata.client.MeditationScreen.SYSTEM));
        ci.cancel();
    }
}
