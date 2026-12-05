package net.pglol.kata.client;

import net.minecraft.block.Block;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.MovementType;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Moving on the ground with weight, instead of Minecraft's walking: the same top speeds (whatever the
 * game gives you: walking, the fast walk, the run, effects, the ground you're on), but a body getting
 * there.
 *  - Setting off builds speed over a moment, quicker from a standstill, slower near a full run.
 *  - Letting go eases off to a stop (a step or two), not a dead halt.
 *  - Changing direction carves: the speed you have sideways to where you now want to go bleeds off,
 *    more slowly the faster you're going, so a sprint turns wide and a walk turns on the spot.
 *  - Ice and the like: less grip for all of it.
 * The legs are told how far the body really went (so the stride slows as the body does), and the
 * Physique layer sees the same speeding up, slowing and turning in the body.
 *
 * Only on the ground and only when nothing else is moving you (a strike's lunge, a hold, parkour, a chain,
 * water, ladders, flying, riding); otherwise Minecraft's own (or that system's) as before.
 */
public final class Locomotion {
    private Locomotion() {}

    /** On a ladder, back held (not crouching): a quick slide down it, hands and feet on the rails. */
    private static boolean slide(ClientPlayerEntity p) {
        if (!p.isClimbing() || p.isOnGround() || p.isSneaking() || p.input.movementForward > -0.1f || p.getAbilities().flying
            || Rigging.ladderAt(p) == null) return false;
        Vec3d v = p.getVelocity();
        // Builds to a quick (not falling) pace, and the hands squeeze it off over the last couple of
        // blocks so the feet come down onto the ground rather than into it.
        double vy = Math.max(-0.4, Math.min(-0.18, v.y - 0.04));
        double below = 3;
        net.minecraft.util.math.BlockPos.Mutable m = new net.minecraft.util.math.BlockPos.Mutable();
        for (int i = 0; i <= 3; i++) {
            m.set(p.getBlockX(), (int) Math.floor(p.getY() - 0.01) - i, p.getBlockZ());
            var shape = p.getWorld().getBlockState(m).getCollisionShape(p.getWorld(), m);
            if (!shape.isEmpty() && !p.getWorld().getBlockState(m).isIn(net.minecraft.registry.tag.BlockTags.CLIMBABLE)) {
                below = p.getY() - (m.getY() + shape.getMax(net.minecraft.util.math.Direction.Axis.Y));
                break;
            }
        }
        if (below < 2.2) vy = Math.max(vy, -0.1 - 0.13 * Math.max(0, below) / 2.2);
        p.setVelocity(0, vy, 0);
        p.move(MovementType.SELF, new Vec3d(0, vy, 0));
        p.setVelocity(0, vy, 0);
        p.fallDistance = 0;
        return true;
    }

    private static int offLadder;
    private static boolean ladderJump;
    private static float ladderLean;

    /**
     * On a ladder (off the ground): you hold it. Forward (whichever way you look) climbs, back slides down
     * it, nothing (or crouch) holds still; there's no stepping or turning off the side of it. The ways off
     * are the top, the bottom, or a jump out from where you are.
     */
    private static boolean ladder(ClientPlayerEntity p) {
        boolean jump = net.minecraft.client.MinecraftClient.getInstance().options.jumpKey.isPressed();
        boolean jumpEdge = jump && !ladderJump;
        ladderJump = jump;
        if (offLadder > 0) {
            // Jumped off: a real leap out, not Minecraft's ladder holding you to it on the way out.
            offLadder--;
            if (!p.isClimbing() || p.isOnGround()) {
                offLadder = 0;
                return false;
            }
            Vec3d v = p.getVelocity().add(0, -0.08, 0);
            p.move(MovementType.SELF, v);
            p.setVelocity(v.x * 0.98, v.y * 0.98, v.z * 0.98);
            return true;
        }
        if (!p.isClimbing() || p.isOnGround() || p.getAbilities().flying || p.hasVehicle() || p.isTouchingWater()) return false;
        net.minecraft.util.math.BlockPos lb = Rigging.ladderAt(p);
        if (lb == null) return false;
        net.minecraft.util.math.Direction fd = p.getWorld().getBlockState(lb).get(net.minecraft.block.LadderBlock.FACING);
        Vec3d n = new Vec3d(fd.getOffsetX(), 0, fd.getOffsetZ()); // out from the wall
        if (jumpEdge) {
            // Off backwards from where you are, pushing off with the feet.
            offLadder = 12;
            p.setVelocity(n.x * 0.32, 0.36, n.z * 0.32);
            p.move(MovementType.SELF, p.getVelocity());
            p.fallDistance = 0;
            return true;
        }
        if (slide(p)) return true;
        float fwd = p.input.movementForward;
        // At the top: the hands go up onto the edge and pull you over onto it.
        if (fwd > 0.1f && Parkour.ladderTop(p, fd.getOpposite())) {
            p.setVelocity(Vec3d.ZERO);
            return true;
        }
        double vy = fwd > 0.1f ? 0.12 : 0;
        // Come onto it from the top (backed off the edge): the body lowers itself down it until the hands
        // are on the edge and the feet on the rungs, rather than stopping stood up out of it.
        net.minecraft.util.math.BlockPos tb = lb;
        while (p.getWorld().getBlockState(tb.up()).getBlock() instanceof net.minecraft.block.LadderBlock) tb = tb.up();
        if (fwd <= 0.1f && tb.getY() + 1 - p.getY() < 1.55) vy = -0.09;
        // Held to the rungs: right up against the wall, centred on the ladder (eased, never a snap).
        // A and D lean the body out to that side on the rails (a little, the hands staying on).
        Vec3d right = new Vec3d(n.z, 0, -n.x);
        float want = -p.input.movementSideways * 0.28f;
        ladderLean += MathHelper.clamp(want - ladderLean, -0.05f, 0.05f);
        Vec3d hold = new Vec3d(lb.getX() + 0.5 - n.x * 0.19, 0, lb.getZ() + 0.5 - n.z * 0.19).add(right.multiply(ladderLean));
        double dx = (hold.x - p.getX()) * 0.5, dz = (hold.z - p.getZ()) * 0.5;
        // Climbing at the top: the push into the wall is what steps you off onto it.
        if (fwd > 0.1f) {
            dx -= n.x * 0.12;
            dz -= n.z * 0.12;
        }
        p.move(MovementType.SELF, new Vec3d(dx, vy, dz));
        p.setVelocity(0, vy, 0);
        p.fallDistance = 0;
        return true;
    }

    /**
     * Flying (creative): you fly the way you look, up and down as well as across (W at the sky climbs,
     * at the ground dives); space and crouch still rise and sink, a little quicker than Minecraft's; and a
     * touch quicker across too.
     */
    private static boolean fly(ClientPlayerEntity p) {
        if (!p.getAbilities().flying || p.isSpectator() || p.isFallFlying() || p.hasVehicle()) return false;
        double acc = p.getAbilities().getFlySpeed() * (p.isSprinting() ? 2 : 1) * 1.12;
        float fwd = p.input.movementForward, sw = p.input.movementSideways;
        Vec3d look = p.getRotationVector();
        Vec3d flat = Vec3d.fromPolar(0, p.getYaw());
        Vec3d left = new Vec3d(flat.z, 0, -flat.x);
        Vec3d wish = look.multiply(fwd).add(left.multiply(sw));
        if (wish.lengthSquared() > 1) wish = wish.normalize();
        Vec3d v = p.getVelocity(); // (space and crouch have already added their rise and sink to it)
        double vx = (v.x + wish.x * acc) * 0.91, vz = (v.z + wish.z * acc) * 0.91;
        double vy = (v.y + wish.y * acc * 3.3) * 0.75;
        Vec3d nv = new Vec3d(vx, vy, vz);
        p.move(MovementType.SELF, nv);
        p.setVelocity(nv);
        p.fallDistance = 0;
        return true;
    }

    public static boolean travel(ClientPlayerEntity p) {
        if (fly(p)) return true;
        if (ladder(p)) return true;
        if (!p.isOnGround() || p.getAbilities().flying || p.isFallFlying() || p.isTouchingWater() || p.isInLava() || p.isClimbing()
            || p.hasVehicle() || p.isSleeping() || p.isSpectator() || p.isSwimming() || p.isDead()
            || p.hasStatusEffect(net.minecraft.entity.effect.StatusEffects.LEVITATION)
            || Parkour.view(p).mode() != Parkour.Mode.NONE || Grip.involved() || Meditate.local || Fight.drivesMovement()) return false;
        BlockPos under = BlockPos.ofFloored(p.getX(), p.getBoundingBox().minY - 0.5000001, p.getZ());
        Block ground = p.getWorld().getBlockState(under).getBlock();
        // Soul sand, honey: Minecraft's own (they slow you their own way).
        if (ground.getVelocityMultiplier() < 0.999f || p.getWorld().getBlockState(p.getBlockPos()).getBlock().getVelocityMultiplier() < 0.999f) return false;
        float slip = ground.getSlipperiness();
        float fr = slip * 0.91f;
        // The top speed Minecraft would settle at here (per tick), at full input.
        double top = p.getMovementSpeed() * (0.21600002f / (fr * fr * fr)) / (1 - fr);
        // How much grip there is to change speed with (ice: little).
        double grip = MathHelper.clamp((0.6 / slip) * (0.6 / slip), 0.06, 1);

        double f = p.input.movementForward, s = p.input.movementSideways;
        double len = Math.sqrt(f * f + s * s);
        Vec3d v = p.getVelocity();
        double vx = v.x, vz = v.z;
        double sp = Math.hypot(vx, vz);
        double runShare = MathHelper.clamp(sp / 0.45, 0, 1);
        if (len > 1e-3) {
            double yaw = Math.toRadians(p.getYaw());
            double sin = Math.sin(yaw), cos = Math.cos(yaw);
            double wx = s * cos - f * sin, wz = f * cos + s * sin;
            double wl = Math.hypot(wx, wz);
            wx /= wl;
            wz /= wl;
            double want = top * Math.min(1, len);
            // Split what you have into along where you want to go and across it.
            double along = vx * wx + vz * wz;
            double ax = vx - wx * along, az = vz - wz * along;
            // Along: building up (quick from still, slower near a run), or easing down to a slower pace.
            double k = along < want ? (0.32 - 0.16 * runShare) * grip : 0.22 * grip;
            along += (want - along) * k;
            // Bunny hops: each jump's push doesn't stack on the last landing (a little over a run, and no
            // more), unless something else gave you that speed (off a chain's swing).
            if (along > want * 1.12 && !Rigging.carrying()) along = Math.max(want * 1.12, along * 0.8);
            // Across: carved off; slowly at speed (a wide turn), fast at a walk (a step to the side).
            double turnK = (0.5 - 0.3 * runShare) * grip;
            ax *= 1 - turnK;
            az *= 1 - turnK;
            vx = wx * along + ax;
            vz = wz * along + az;
        } else {
            // Nothing held: easing off to a stop over a step or two (faster from a walk).
            double k = (0.34 - 0.12 * runShare) * grip;
            vx *= 1 - k;
            vz *= 1 - k;
            if (Math.hypot(vx, vz) < 0.003) vx = vz = 0;
        }
        double x0 = p.getX(), z0 = p.getZ();
        Vec3d d = new Vec3d(vx, v.y, vz);
        p.setVelocity(d);
        p.move(MovementType.SELF, d);
        Vec3d a = p.getVelocity(); // (what a wall stopped is gone)
        p.setVelocity(a.x, (a.y - p.getFinalGravity()) * 0.98, a.z);
        // The legs: from how far the body really went.
        float moved = (float) Math.hypot(p.getX() - x0, p.getZ() - z0);
        p.limbAnimator.updateLimbs(Math.min(moved * 4, 1), 0.4f);
        return true;
    }
}
