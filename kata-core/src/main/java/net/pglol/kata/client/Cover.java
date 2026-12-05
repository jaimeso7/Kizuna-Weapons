package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.MovementType;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.pglol.kata.KataNet;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;

/**
 * Wall hugging (Q): the back to the wall beside you, low behind something short (stairs, a counter, a
 * half wall), standing against anything taller. The body feels the wall it's on: where it ends either
 * side, how high its top is, how far off it you are. A/D (or whatever way you push along it) shuffles
 * along it and stops short of each end; holding right click peeks: round the end you're at, or (low)
 * up over the top. The hand on the open side holds the corner, the other rests flat on the wall, the
 * head turns out; the camera goes to the open side. Q again, jumping, stepping away, a strike, locking
 * on or being hit lets go of it. The server hears it: watchers see less of someone in cover (see
 * Awareness), and everyone sees the pose.
 */
public final class Cover {
    private Cover() {}

    private static boolean active, low;
    /** Out from the wall (the way the body faces with its back to it). */
    private static Direction normal = Direction.NORTH;
    private static int peek; // 0 none, -1 / 1 round the end on that side (the body's left / right), 2 over the top
    private static int awayTicks, lastAlong = 1, sent = -1;
    private static float peekK;
    /** How close the body's middle comes to the wall's end (its shoulder just short of the corner). */
    static final double END = 0.36;

    /** What the body feels of a wall at its back. */
    record Feel(double gap, double left, double right, double top) { }

    public static boolean active() {
        return active;
    }

    static boolean low() {
        return active && low;
    }

    /** How far up out of low cover the head is (peeking over the top). */
    static float rise() {
        return active && peek == 2 ? peekK : 0;
    }

    /** The body's right as it stands facing out from the wall. */
    private static Vec3d right(Direction n) {
        return new Vec3d(-n.getOffsetZ(), 0, n.getOffsetX());
    }

    private static boolean solid(World w, double x, double y, double z) {
        return !w.isSpaceEmpty(new Box(x - 0.03, y - 0.03, z - 0.03, x + 0.03, y + 0.03, z + 0.03));
    }

    /**
     * The wall behind a body at pos facing out along n: how far off it the back is, how far along it
     * runs each way before it ends (up to 1.5), how high its top is over the feet. Null if there's no wall.
     */
    static Feel feel(World w, Vec3d pos, Direction n) {
        return feel(w, pos, n, 0.95);
    }

    /** As feel, finding the wall out to reach from the body's middle. */
    static Feel feel(World w, Vec3d pos, Direction n, double reach) {
        Vec3d in = new Vec3d(-n.getOffsetX(), 0, -n.getOffsetZ());
        double gap = -1;
        for (double s = 0.28; s <= reach; s += 0.03) {
            Vec3d c = pos.add(in.multiply(s));
            if (solid(w, c.x, pos.y + 0.55, c.z)) {
                gap = s - 0.3;
                break;
            }
        }
        if (gap < 0) return null;
        Vec3d r = right(n);
        double depth = 0.3 + gap + 0.06;
        double top = 0;
        for (double h = 0.3; h <= 2.0; h += 0.1) {
            Vec3d c = pos.add(in.multiply(depth));
            if (!solid(w, c.x, pos.y + h, c.z)) break;
            top = h;
        }
        if (top < 0.45) return null; // a kerb, a slab: nothing to hide behind
        double[] ends = new double[2];
        for (int sd = 0; sd < 2; sd++) {
            double sign = sd == 0 ? -1 : 1, e = 1.5;
            for (double s = 0; s <= 1.5; s += 0.05) {
                Vec3d c = pos.add(in.multiply(depth)).add(r.multiply(sign * s));
                if (!solid(w, c.x, pos.y + Math.min(0.5, top - 0.1), c.z)) {
                    e = s;
                    break;
                }
            }
            ends[sd] = e;
        }
        return new Feel(gap, ends[0], ends[1], top);
    }

    // ---- in and out ----

    static void toggle(ClientPlayerEntity p) {
        if (active) {
            exit(p);
            return;
        }
        if (!p.isOnGround() || Parkour.view(p).mode() != Parkour.Mode.NONE || Rigging.active() || p.getAbilities().flying || p.isSwimming() || p.hasVehicle()) return;
        Direction best = null;
        Feel bf = null;
        // The wall you're looking at (its side, within a couple of blocks): you step over to it.
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.crosshairTarget instanceof net.minecraft.util.hit.BlockHitResult bh && bh.getType() == net.minecraft.util.hit.HitResult.Type.BLOCK
            && bh.getSide().getAxis().isHorizontal() && bh.getPos().squaredDistanceTo(p.getPos().add(0, 1, 0)) < 2.6 * 2.6) {
            Feel f = feel(p.getWorld(), p.getPos(), bh.getSide(), 2.3);
            if (f != null && f.left + f.right >= 0.3) {
                best = bh.getSide();
                bf = f;
            }
        }
        // Else the nearest wall right beside or behind you.
        if (best == null) for (Direction d : Direction.Type.HORIZONTAL) {
            Feel f = feel(p.getWorld(), p.getPos(), d);
            if (f == null || f.gap > 0.6 || f.left + f.right < 0.3) continue;
            if (bf == null || f.gap < bf.gap - 0.05) {
                best = d;
                bf = f;
            }
        }
        if (best == null) return; // nowhere to put your back: nothing happens
        active = true;
        normal = best;
        low = bf.top < 1.45;
        peek = 0;
        peekK = 0;
        awayTicks = 0;
        p.setSprinting(false);
    }

    static void exit(ClientPlayerEntity p) {
        active = false;
        peek = 0;
        sync();
    }

    // ---- every tick, in place of walking (see TravelMixin) ----

    public static boolean travel(ClientPlayerEntity p) {
        if (!active) return false;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (!p.isOnGround() || Parkour.view(p).mode() != Parkour.Mode.NONE || Rigging.active() || p.getAbilities().flying || p.isSwimming() || p.hasVehicle()
            || Fight.locked() || p.hurtTime == p.maxHurtTime - 1 || mc.options.jumpKey.isPressed()
            || (Move.sprintHeld(mc) && mc.currentScreen == null)) { // (breaking into a run lets go of it too)
            exit(p);
            return false;
        }
        Feel f = feel(p.getWorld(), p.getPos(), normal, 2.3);
        if (f == null) {
            exit(p);
            return false;
        }
        low = f.top < 1.45;
        boolean arriving = f.gap > 0.12; // still stepping over to the wall
        Vec3d n = new Vec3d(normal.getOffsetX(), 0, normal.getOffsetZ()), r = right(normal);
        float yaw = p.getYaw();
        Vec3d look = Vec3d.fromPolar(0, yaw);
        Vec3d wish = look.multiply(p.input.movementForward).add(new Vec3d(look.z, 0, -look.x).multiply(p.input.movementSideways));
        double along = wish.dotProduct(r), away = wish.dotProduct(n);
        // Walking away from it (straight off or at an angle): let go, and walk on.
        if (away > 0.45 && !arriving) {
            if (++awayTicks >= 3) {
                exit(p);
                return false;
            }
        } else awayTicks = 0;
        // Along it, a shuffle, stopping short of the end (the body still behind the wall, the head can lean out).
        double speed = low ? 0.06 : 0.075;
        double mv = Math.abs(along) > 0.2 ? Math.signum(along) * speed : 0;
        if (mv != 0) lastAlong = mv > 0 ? 1 : -1;
        double room = mv > 0 ? f.right : f.left;
        // (Stops with the shoulder at the end: the body stays behind the wall, only a peek leans out.)
        if (mv != 0) mv = Math.signum(mv) * Math.min(Math.abs(mv), Math.max(0, room - END));
        // Back flush to it (stepping over to it first, if it was a little way off); settled, left alone,
        // so it doesn't nudge in and out every tick (that's what ran the footsteps against the wall).
        double off = f.gap - 0.02;
        double pull = Math.abs(off) < 0.05 && !arriving ? 0 : MathHelper.clamp(off, -0.04, arriving ? 0.22 : 0.08);
        Vec3d v = r.multiply(mv).subtract(n.multiply(pull));
        Vec3d vel = p.getVelocity();
        if (Math.abs(mv) < 1e-4 && pull == 0) {
            // Still: nothing moves the feet (only gravity, straight down).
            p.setVelocity(0, vel.y, 0);
            if (!p.isOnGround()) p.move(MovementType.SELF, p.getVelocity());
            p.setVelocity(0, (vel.y - 0.08) * 0.98, 0);
        } else {
            p.setVelocity(v.x, vel.y, v.z);
            p.move(MovementType.SELF, p.getVelocity());
            p.setVelocity(v.x * 0.5, (vel.y - 0.08) * 0.98, v.z * 0.5);
        }
        p.fallDistance = 0;
        // Peeking (right click held): round the end you're at (or the way you last went), else over the top.
        boolean want = mc.options.useKey.isPressed() && mc.currentScreen == null;
        int pk = 0;
        if (want) {
            int side = f.right < END + 0.12 && (f.left >= END + 0.12 || lastAlong > 0) ? 1 : f.left < END + 0.12 ? -1 : 0;
            pk = side != 0 ? side : low ? 2 : 0;
        }
        if (pk != peek) peekK = 0;
        peek = pk;
        peekK = Math.min(1, peekK + (peek != 0 ? 0.18f : 0));
        p.setSprinting(false);
        sync();
        return true;
    }

    /** Tell the server (and everyone) when it changes: 1 | low << 1 | peek (0 none, 1 left, 2 right, 3 over) << 2 | wall side << 4. */
    private static void sync() {
        int pk = peek == -1 ? 1 : peek == 1 ? 2 : peek == 2 ? 3 : 0;
        int a = active ? 1 | (low ? 2 : 0) | pk << 2 | normal.getHorizontal() << 4 : 0;
        if (a == sent) return;
        sent = a;
        Fight.send(KataNet.COVER, a, 0);
    }

    // ---- others, as the server passed it on ----

    private static final Map<Integer, Integer> OTHERS = new HashMap<>();
    private static final Map<Integer, float[]> W = new HashMap<>();

    static void heard(int entity, int a) {
        if (a == 0) OTHERS.remove(entity);
        else OTHERS.put(entity, a);
        if (OTHERS.size() > 256) OTHERS.clear();
    }

    /** This body's cover as packed for the wire (yours from here, others' as heard); 0 if none. */
    private static int packed(PlayerEntity p) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null && p.getId() == mc.player.getId()) return sent < 0 ? 0 : sent;
        return OTHERS.getOrDefault(p.getId(), 0);
    }

    // ---- the body ----

    /** Is this body in cover (or easing out of it): the cover layer has its arms, not the wall-touch one. */
    static boolean covering(PlayerEntity p) {
        float[] st = W.get(p.getId());
        return (packed(p) & 1) != 0 || (st != null && st[0] > 0.02f);
    }

    /**
     * Back to the wall: the body turned out from it, knees soft (or down low behind short cover). Moving
     * along it, the feet shuffle sideways (the leading foot steps out, the other closes to it), the head
     * looks the way it's going, the leading hand slides along the wall ahead and the trailing one stays flat
     * on it behind. At an end, the body turns into the corner, its hand on the edge; peeking round it, the
     * shoulder and head go out past it. Peeking over low cover, it turns to face the wall and rises, the
     * hands on its top.
     */
    static void pose(PlayerEntity p, float td, float dt, Pose out) {
        int a = packed(p);
        // [0] weight, [1] peek weight, [2] last packed, [3] step phase, [4] smoothed speed along the wall,
        // [5] which way it's leading (-1 / 1), [6] the turn into the corner (eased)
        float[] st = W.computeIfAbsent(p.getId(), k -> new float[] {0, 0, 0, 0, 0, 1, 0});
        if (W.size() > 256) W.clear();
        boolean on = (a & 1) != 0;
        st[0] += ((on ? 1 : 0) - st[0]) * Math.min(1, dt * (on ? 9 : 7));
        int pk = (a >> 2) & 3;
        st[1] += ((pk != 0 ? 1 : 0) - st[1]) * Math.min(1, dt * 8);
        float w = st[0];
        if (w < 0.01f) return;
        if (on) st[2] = a;
        int aa = (int) st[2];
        Direction n = Direction.fromHorizontal((aa >> 4) & 3);
        boolean isLow = (aa & 2) != 0;
        int peekNow = (aa >> 2) & 3;
        float pkW = st[1] * w;
        Vec3d pos = p.getLerpedPos(td);
        float body = MathHelper.lerpAngleDegrees(td, p.prevBodyYaw, p.bodyYaw);
        Vec3d in = new Vec3d(-n.getOffsetX(), 0, -n.getOffsetZ()), r = right(n);
        Feel f = feel(p.getWorld(), pos, n);

        // Moving along it: how fast, which way it leads, the step cycle.
        double along = (p.getX() - p.prevX) * r.x + (p.getZ() - p.prevZ) * r.z; // blocks a tick, + to its right
        st[4] += ((float) along - st[4]) * Math.min(1, dt * 12);
        float sp = st[4];
        if (Math.abs(sp) > 0.01f) st[5] = Math.signum(sp);
        int lead = (int) st[5];
        st[3] += Math.abs(sp) * 20 * dt / 0.32f * MathHelper.PI; // a step every third of a block
        float moving = MathHelper.clamp(Math.abs(sp) / 0.05f, 0, 1);

        // The open side: where it peeks, else the end it's nearest (or the way it's going).
        int open = peekNow == 2 ? 1 : peekNow == 1 ? -1 : f == null ? lead : f.right < f.left - 0.05 ? 1 : f.left < f.right - 0.05 ? -1 : lead;
        double edge = f == null ? 9 : open > 0 ? f.right : f.left;
        float atEnd = (float) MathHelper.clamp((END + 0.3 - edge) / 0.3, 0, 1);
        // Turned into the corner at an end (the shoulder leading round it), more peeking round it.
        float turnWant = (peekNow == 1 || peekNow == 2 ? 42 : 24 * atEnd) * open;
        st[6] += (turnWant - st[6]) * Math.min(1, dt * 7);

        // Facing out from the wall, turned into the corner (in the world's yaw, which turns right as it grows);
        // round to face the wall peeking over the top.
        float face = n.asRotation() + st[6] + (peekNow == 3 ? 180 * pkW : 0);
        out.set(Bone.ROOT, Pose.YAW, MathHelper.lerp(w, out.get(Bone.ROOT, Pose.YAW), MathHelper.wrapDegrees(face - body)));

        // The legs: soft knees (or crouched low), stepping sideways along the wall.
        float ph = st[3], sn = MathHelper.sin(ph);
        float stepOut = Math.max(0, sn) * moving, stepIn = Math.max(0, -sn) * moving;
        // (+roll takes the right leg out to its side, -roll the left.)
        float rOut = lead > 0 ? 14 * stepOut : -5 * stepIn, lOut = lead > 0 ? 5 * stepIn : -14 * stepOut;
        float rLift = lead > 0 ? stepOut : stepIn, lLift = lead > 0 ? stepIn : stepOut;
        if (isLow) {
            float up = peekNow == 3 ? pkW : 0;
            Fluid.toward(out, Bone.RIGHT_LEG, w, -82 + 30 * up - 8 * rLift, 0, 10 + rOut);
            Fluid.toward(out, Bone.LEFT_LEG, w, -70 + 30 * up - 8 * lLift, 0, -10 + lOut);
            Fluid.toward(out, Bone.RIGHT_SHIN, w, 118 - 40 * up + 10 * rLift, 0, 0);
            Fluid.toward(out, Bone.LEFT_SHIN, w, 112 - 40 * up + 10 * lLift, 0, 0);
            Fluid.toward(out, Bone.CHEST, w, 8 + 10 * up, 0, 0);
            out.offset[1] += (5.2f - 3.0f * up + 0.4f * Math.abs(sn) * moving) * w;
        } else {
            Fluid.toward(out, Bone.RIGHT_LEG, w, -10 - 14 * rLift, 0, 4 + rOut);
            Fluid.toward(out, Bone.LEFT_LEG, w, -6 - 14 * lLift, 0, -4 + lOut);
            Fluid.toward(out, Bone.RIGHT_SHIN, w, 20 + 26 * rLift, 0, 0);
            Fluid.toward(out, Bone.LEFT_SHIN, w, 14 + 26 * lLift, 0, 0);
            Fluid.toward(out, Bone.CHEST, w, -4, 0, 0);
            out.offset[1] += (1.0f + 0.5f * Math.abs(sn) * moving) * w;
        }
        // Peeking round an end: the shoulder and the body lean out past it.
        if (peekNow == 1 || peekNow == 2) {
            // Over the edge: the hips shift that way, the chest bends further out, the head goes past it.
            out.offset[0] += -open * 5.5f * pkW; // (the model's +x is its left)
            out.set(Bone.CHEST, Pose.ROLL, out.get(Bone.CHEST, Pose.ROLL) + open * 22 * pkW);
            out.set(Bone.CHEST, Pose.YAW, out.get(Bone.CHEST, Pose.YAW) - open * 10 * pkW);
        }
        // (The head is yours: it looks wherever the camera does, over the body as it's turned to the wall.)
        // The arms are authored, not reached for: the wall is behind a turned body, and reaching back to it
        // twists the elbows. (+roll takes the right arm out to its side; the left mirrors it.)
        if (peekNow == 3) {
            // Over the top: both forearms on it, the hands at its lip.
            arm(out, 1, w * pkW, -78, 10, 34);
            arm(out, -1, w * pkW, -78, 10, 34);
            return;
        }
        int lh = moving > 0.2f ? lead : open;
        float slide = 6 * sn * moving;              // the leading hand slides out and back with the step
        float corner = atEnd * (1 - pkW);           // at the end, the hand curls round its edge
        float round = (peekNow == 1 || peekNow == 2) ? pkW : 0;
        float lowK = isLow ? 1 : 0;
        // Leading arm: out along the wall, palm flat on it (a touch behind the body's line) -> on the corner -> up
        // on the edge by the face, peeking round it.
        // (Never past the end: out only as far as the wall runs beyond the shoulder, about 0.6 of arm.)
        double room = lh > 0 ? (f == null ? 1.5 : f.right) : (f == null ? 1.5 : f.left);
        float fit = (float) Math.toDegrees(Math.asin(MathHelper.clamp((room - 0.3) / 0.62, 0, 1)));
        float lp = MathHelper.lerp(lowK, 8, -6), lr = Math.min(MathHelper.lerp(lowK, 62, 48) + slide, Math.max(12, fit)), lf = 18;
        // At the end: the hand on the corner's edge, just at the shoulder, not out past it into the air.
        lp = MathHelper.lerp(corner, lp, 4); lr = MathHelper.lerp(corner, lr, Math.max(14, fit + 8)); lf = MathHelper.lerp(corner, lf, 30);
        lp = MathHelper.lerp(round, lp, -62); lr = MathHelper.lerp(round, lr, 28); lf = MathHelper.lerp(round, lf, 62);
        arm(out, lh, w, lp, 0, lr, lf);
        // Trailing arm: flat on the wall behind the hip -> peeking, up by the chest, ready.
        float tp = MathHelper.lerp(lowK, 18, 4), tr = 12 - 0.4f * slide, tf = 10;
        tp = MathHelper.lerp(round, tp, -38); tr = MathHelper.lerp(round, tr, -10); tf = MathHelper.lerp(round, tf, 88);
        arm(out, -lh, w * 0.95f, tp, 0, tr, tf);
    }

    /** One arm (side +1 right, -1 left) toward a pitch / roll (right-handed: + out) and elbow bend. */
    private static void arm(Pose out, int side, float w, float pitch, float roll, float bend) {
        arm(out, side, w, pitch, 0, roll, bend);
    }

    private static void arm(Pose out, int side, float w, float pitch, float yaw, float roll, float bend) {
        Fluid.toward(out, side > 0 ? Bone.RIGHT_ARM : Bone.LEFT_ARM, w, pitch, side * yaw, side * roll);
        Fluid.toward(out, side > 0 ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM, w, bend, 0, 0);
    }

    // ---- the camera ----

    /**
     * Which shoulder the camera wants in cover (+1 its right, -1 its left, 0 no preference): out on the
     * side the wall opens to (the end you're at, or peeking round), where there's something to see.
     */
    static float cameraSide(Vec3d camRight) {
        if (!active) return 0;
        var p = MinecraftClient.getInstance().player;
        if (p == null) return 0;
        Feel f = feel(p.getWorld(), p.getPos(), normal);
        if (f == null) return 0;
        int open = peek == 1 ? 1 : peek == -1 ? -1 : f.right < f.left ? 1 : f.left < f.right ? -1 : lastAlong;
        double d = right(normal).multiply(open).dotProduct(camRight);
        return Math.abs(d) < 0.2 ? 0 : (float) Math.signum(d);
    }

    /** How far the camera leans out with a peek round an end (blocks, along the camera's right). */
    static Vec3d cameraLean(Vec3d camRight) {
        if (!active || (peek != 1 && peek != -1)) return Vec3d.ZERO;
        Vec3d out = right(normal).multiply(peek * 0.45 * peekK);
        return out;
    }
}
