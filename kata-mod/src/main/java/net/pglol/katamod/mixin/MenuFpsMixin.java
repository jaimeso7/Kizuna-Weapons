package net.pglol.katamod.mixin;

import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Kata's start and its menus move: they run at your frame rate, not Minecraft's 60 for menus. */
@Mixin(MinecraftClient.class)
public abstract class MenuFpsMixin {
    @Inject(method = "getFramerateLimit", at = @At("RETURN"), cancellable = true, require = 0)
    private void kata$fps(CallbackInfoReturnable<Integer> cir) {
        MinecraftClient mc = (MinecraftClient) (Object) this;
        if (mc.world == null) cir.setReturnValue(mc.options.getMaxFps().getValue());
    }
}
