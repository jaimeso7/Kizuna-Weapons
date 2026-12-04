package net.pglol.kata.client.mixin;

import net.minecraft.entity.EntityPose;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A run slide is low: crawl height (under a gap a body can't stand or crouch in), on your side and the
 * server's both, so you really get through. (Drawn as the slide, not as swimming: see SlideLeanMixin.)
 */
@Mixin(PlayerEntity.class)
public abstract class SlidePoseMixin {
    @Inject(method = "updatePose", at = @At("HEAD"), cancellable = true, require = 0)
    private void kata$slide(CallbackInfo ci) {
        PlayerEntity self = (PlayerEntity) (Object) this;
        if (net.pglol.kata.KataNet.sliding(self)) {
            self.setPose(EntityPose.SWIMMING);
            ci.cancel();
        }
    }
}
