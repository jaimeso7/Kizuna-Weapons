package net.pglol.kata.client.mixin;

import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Sliding is at crawl height but not laid face down like swimming: the body is drawn as the slide. */
@Mixin(LivingEntity.class)
public abstract class SlideLeanMixin {
    @Inject(method = "getLeaningPitch", at = @At("HEAD"), cancellable = true, require = 0)
    private void kata$lean(float tickDelta, CallbackInfoReturnable<Float> cir) {
        if ((Object) this instanceof PlayerEntity p && (net.pglol.kata.KataNet.sliding(p) || net.pglol.kata.KataNet.holding(p))) cir.setReturnValue(0f);
    }
}
