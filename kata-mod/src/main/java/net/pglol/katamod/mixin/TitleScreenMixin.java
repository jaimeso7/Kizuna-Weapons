package net.pglol.katamod.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.pglol.katamod.client.KataBoot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * However Minecraft's title screen gets opened (another mod putting it back on screen its own way, as
 * Replay Mod does leaving its viewer), it hands straight over to Kata's.
 */
@Mixin(TitleScreen.class)
public abstract class TitleScreenMixin {
    @Inject(method = "init", at = @At("HEAD"), cancellable = true, require = 0)
    private void kata$ours(CallbackInfo ci) {
        ci.cancel();
        MinecraftClient.getInstance().send(() -> MinecraftClient.getInstance().setScreen(KataBoot.title(null)));
    }
}
