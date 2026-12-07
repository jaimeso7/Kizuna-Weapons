package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.MovementType;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;

/**
 * Stairs and steps, walked and run like a person does them:
 *  - Going down, the feet stay on the steps: walking off the edge of one onto the next a half block
 *    below (any drop up to a step's height) puts you straight down on it, instead of a little fall onto
 *    every step (which looked like falling, and turned the feet off). A jump, or a real drop, is left be.
 *  - Up or down, the body and the camera ease over each step instead of popping the half block in one go
 *    (Minecraft lifts you up a step all at once); the feet plant on the steps under them meanwhile.
 */
public final class Steps {
    private Steps() {}

    private static boolean wasGround;

    /** After the game's own movement each tick: down onto the step below, if that's all it was. */
    static void tick(MinecraftClient mc) {
        ClientPlayerEntity p = mc.player;
        if (p == null) {
            wasGround = false;
            return;
        }
        boolean free = Parkour.view(p).mode() == Parkour.Mode.NONE && !Rigging.active() && !p.getAbilities().flying && !p.isSwimming()
            && !p.isTouchingWater() && !p.hasVehicle() && !p.isClimbing() && !p.isFallFlying() && !Cover.active();
        if (free && wasGround && !p.isOnGround() && p.getVelocity().y <= 0 && !mc.options.jumpKey.isPressed()) {
            Vec3d at = p.getPos();
            // Ground within a step under you (not a ledge): down onto it.
            if (!p.getWorld().isSpaceEmpty(p, p.getBoundingBox().offset(0, -0.62, 0))) {
                p.move(MovementType.SELF, new Vec3d(0, -0.62, 0));
                if (p.isOnGround()) {
                    // Standing weight, not zero: with no speed down at all, the game's next move doesn't press
                    // into the floor and calls you off the ground (then this snaps you again, every tick, and
                    // everything that needs your feet down, a slide, a bow, waits for a jump to break it).
                    p.setVelocity(p.getVelocity().x, -0.0784, p.getVelocity().z);
                    p.fallDistance = 0;
                } else p.setPosition(at); // (not ground after all: as it was)
            }
        }
        wasGround = p.isOnGround();
    }

    // ---- easing over each step, for any body (the camera uses yours) ----

    private static final Map<Integer, double[]> EASE = new HashMap<>();

    /**
     * How far below where the game has it this body is shown (blocks; negative above): a step up or down
     * taken in one go, let out over a moment. td: the frame's tick fraction.
     */
    static float offset(PlayerEntity p, float td) {
        double[] s = EASE.computeIfAbsent(p.getId(), k -> new double[] {Double.NaN, 0, System.nanoTime()});
        if (EASE.size() > 256) EASE.clear();
        double y = MathHelper.lerp(td, p.prevY, p.getY());
        long now = System.nanoTime();
        double dt = MathHelper.clamp((now - s[2]) / 1e9, 0, 0.1);
        s[2] = now;
        if (Double.isNaN(s[0])) s[0] = y;
        double dy = y - s[0];
        s[0] = y;
        // On the ground (or just snapped down onto it), stepping: the body is held back where it was and
        // eased up (or down) to where it is.
        boolean stepping = p.isOnGround() && Math.abs(dy) > 0.01 && Math.abs(dy) < 0.7 && Math.abs(p.getVelocity().y) < 0.2;
        if (stepping) s[1] += dy;
        // Let go the quicker the faster it's going (running up, the steps come faster than a slow ease
        // lets out, and the body would sink into them), and never more than a quarter block behind.
        double hs = Math.hypot(p.getX() - p.prevX, p.getZ() - p.prevZ);
        s[1] *= Math.exp(-dt * (14 + hs * 90));
        if (Math.abs(s[1]) > 0.25) s[1] = Math.signum(s[1]) * 0.25;
        if (!p.isOnGround() && Math.abs(s[1]) > 1e-3) s[1] *= Math.exp(-dt * 20); // (off the ground: let go quickly)
        return (float) s[1];
    }
}
