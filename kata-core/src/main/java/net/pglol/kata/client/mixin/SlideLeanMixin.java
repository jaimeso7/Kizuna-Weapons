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
        // Also once up out of a slide (or anything else that put the body at crawl height): Minecraft eases
        // its swimming lean back out over a few frames, a swim stroke bent forward; not swimming or
        // crawling, there's none.
        if ((Object) this instanceof PlayerEntity p && (net.pglol.kata.KataNet.sliding(p) || net.pglol.kata.KataNet.holding(p)
            || (!p.isTouchingWater() && !p.isInSwimmingPose() && !p.isSwimming()))) cir.setReturnValue(0f);
    }
}
