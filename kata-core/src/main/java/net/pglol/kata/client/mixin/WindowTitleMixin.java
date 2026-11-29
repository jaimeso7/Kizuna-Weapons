package net.pglol.kata.client.mixin;

import net.minecraft.client.MinecraftClient;
import net.pglol.kata.client.KataBrand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The window's name: Kata (Kata Core+ with only the core). */
@Mixin(MinecraftClient.class)
public abstract class WindowTitleMixin {
    @Inject(method = "getWindowTitle", at = @At("RETURN"), cancellable = true, require = 0)
    private void kata$title(CallbackInfoReturnable<String> cir) {
        cir.setReturnValue(KataBrand.windowTitle());
    }
}
