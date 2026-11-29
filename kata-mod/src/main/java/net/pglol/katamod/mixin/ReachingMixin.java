package net.pglol.katamod.mixin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.pglol.katamod.client.KataBoot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Reaching the server: the dojo's scene carries on instead of Minecraft's grey screen. */
@Mixin(ConnectScreen.class)
public abstract class ReachingMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0)
    private void kata$render(DrawContext c, int mx, int my, float d, CallbackInfo ci) {
        KataBoot.reaching(c, false);
        ci.cancel();
    }
}
