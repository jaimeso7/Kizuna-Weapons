package net.pglol.kizuna.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.pglol.kizuna.Brand;
import net.pglol.kizuna.BrandTitleScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * However Minecraft's title screen gets opened (another mod putting it back on screen its own way, as
 * Replay Mod does leaving its viewer), it hands straight over to the pack's own.
 */
@Mixin(TitleScreen.class)
public abstract class TitleScreenMixin {
    @Inject(method = "init", at = @At("HEAD"), cancellable = true)
    private void kizuna$ours(CallbackInfo ci) {
        if (!Brand.active || (Object) this instanceof BrandTitleScreen) return;
        ci.cancel();
        MinecraftClient.getInstance().send(() -> MinecraftClient.getInstance().setScreen(BrandTitleScreen.open()));
    }
}
