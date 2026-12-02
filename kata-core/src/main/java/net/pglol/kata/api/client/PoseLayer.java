package net.pglol.kata.api.client;

import net.minecraft.entity.LivingEntity;
import net.pglol.kata.rig.Pose;

/**
 * A layer of animation an addon lays over every body, each frame: after the strikes and the animations
 * (so it can hold a weapon, glow a hand, pose a power), before blocks and contact meet limbs, and before
 * the body's weight and the final smoothing (so whatever it does sways and joins up like everything else).
 *
 * Change only the bones you mean to. Blend towards a shape as one rotation with
 * {@link KataClientApi#toward}, never angle by angle.
 */
@FunctionalInterface
public interface PoseLayer {
    void pose(LivingEntity body, float tickDelta, Pose out);
}
