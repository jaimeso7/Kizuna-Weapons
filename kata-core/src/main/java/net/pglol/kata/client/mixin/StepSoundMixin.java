package net.pglol.kata.client.mixin;

import net.minecraft.block.BlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Your own footsteps are played by Kata on your feet (see Footsteps), not by distance walked. */
@Mixin(Entity.class)
public abstract class StepSoundMixin {
    @Inject(method = "playStepSound", at = @At("HEAD"), cancellable = true, require = 0)
    private void kata$ownSteps(BlockPos pos, BlockState state, CallbackInfo ci) {
        if ((Object) this instanceof PlayerEntity p && net.pglol.kata.client.Footsteps.own(p)) ci.cancel();
    }
}
