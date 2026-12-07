package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.pglol.kata.Dummy;
import net.pglol.kata.Fighting;
import net.pglol.kata.Fighting.Move;
import net.pglol.kata.Fighting.Path;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;

/**
 * How a training dummy's body moves, from what the server says it's doing:
 *  - squared up when someone's close, a tight guard when it blocks
 *  - its jabs, straights and kicks
 *  - jolted by a block, snapping a parry, catching a kick, reeling when staggered
 *  - knocked down, a real ragdoll that gets back up
 * Springs smooth everything so it moves like a body.
 */
public final class DummyAnim {
    private DummyAnim() {}

    private static final class State {
        final float[][] ang = new float[Bone.values().length][3], vel = new float[Bone.values().length][3];
        long last;
        boolean ragdoll, wasDown, reported;
        long lastReport;
        Pose prev;
        int knocks;
        Pose shown = new Pose();
        // Flying: where its body was, how fast it was going (blocks a second), and that the wall it met was told.
        Vec3d lastPel, pelV = Vec3d.ZERO;
        long ragSince;
        long splatSent = -1;
        // Stuck to a wall: since when, and how far it's slumped down it.
        long splatSince;
        float sit;
        boolean stuckDone;
    }

    private static final Map<Integer, State> STATES = new HashMap<>();

    /** Any angle (or offset) that came out not a number goes back to what it was before; the rest stays. */
    static void heal(Pose p, Pose before) {
        for (Bone b : Bone.values())
            for (int a = 0; a < 3; a++) if (!Float.isFinite(p.get(b, a))) p.set(b, a, Float.isFinite(before.get(b, a)) ? before.get(b, a) : 0);
        for (int a = 0; a < 3; a++) if (!Float.isFinite(p.offset[a])) p.offset[a] = Float.isFinite(before.offset[a]) ? before.offset[a] : 0;
    }

    private static boolean broken(Pose p) {
        for (Bone b : Bone.values()) for (int a = 0; a < 3; a++) if (!Float.isFinite(p.get(b, a))) return true;
        for (float o : p.offset) if (!Float.isFinite(o)) return true;
        return false;
    }

    /** The pose it's showing (for its hitboxes), without moving its animation on. */
    /**
     * Turn bone b of `out` part way (f) from how it was last frame, as one rotation (never angle by angle:
     * the same turn can be written two ways, and easing each angle separately between the two swings the
     * limb through poses it never had). Written back as plain angles.
     */
    private static void blendTurn(Pose out, Pose prev, Bone b, float f) {
        org.joml.Quaternionf qa = new org.joml.Quaternionf().rotationZYX(prev.rad(b, Pose.ROLL), prev.rad(b, Pose.YAW), prev.rad(b, Pose.PITCH));
        org.joml.Quaternionf qb = new org.joml.Quaternionf().rotationZYX(out.rad(b, Pose.ROLL), out.rad(b, Pose.YAW), out.rad(b, Pose.PITCH));
        if (qa.dot(qb) < 0) qb.mul(-1);
        Vector3f e = new org.joml.Matrix3f().set(qa.slerp(qb, f)).getEulerAnglesZYX(new Vector3f());
        float pd = (float) Math.toDegrees(e.x), yd = (float) Math.toDegrees(e.y), rd = (float) Math.toDegrees(e.z);
        // Always the plain form (yaw within a quarter turn). The same turn written the other way round
        // (pitch and roll half a turn over, yaw mirrored) looks the same this frame, but it stuck: every
        // reaction and strike added on top of it next frame bent the wrong way (the head pinned looking
        // down, the body twisted off where it stood) until a knockdown reset the body.
        // Nor wound round by whole turns frame on frame (that drifted too): plain angles, every frame.
        out.set(b, pd, yd, rd);
    }

    static Pose current(Dummy d, float td) {
        State s = STATES.get(d.getId());
        return s != null ? s.shown : new Pose();
    }

    public static Pose pose(Dummy d, float td) {
        if (Corpses.is(d.getId())) return Corpses.pose(d, td); // a body left by a death: only its ragdoll
        State s = STATES.computeIfAbsent(d.getId(), k -> new State());
        if (STATES.size() > 128) STATES.clear();
        long now = System.nanoTime();
        float dt = s.last == 0 ? 0 : MathHelper.clamp((now - s.last) / 1e9f, 0, 0.1f);
        s.last = now;
        if (s.shown != null && !s.ragdoll && s.prev != null && Fight.frozen(d)) return s.shown; // the hit-stop
        float by = MathHelper.lerpAngleDegrees(td, d.prevBodyYaw, d.bodyYaw);

        // Stuck against a wall it was knocked into: the limp body stays stuck there as it hit, sliding
        // slowly down it, until it comes off (then down, and up again as from any knockdown).
        if (d.splatted() > 0) {
            if (s.splatSince == 0) {
                s.splatSince = now;
                s.sit = 0;
                s.stuckDone = false;
            }
            // Stuck the moment the body is against what it was driven into (a wall, the ground).
            Ragdoll r0 = Ragdoll.of(d);
            if (!s.stuckDone && s.ragdoll && r0 != null) {
                Vec3d pel = r0.pelvis();
                boolean against = r0.stuck > 0 || !d.getWorld().isSpaceEmpty(new net.minecraft.util.math.Box(pel.x - 0.45, pel.y - 0.45, pel.z - 0.45, pel.x + 0.45, pel.y + 0.3, pel.z + 0.45));
                if (against) {
                    var wall = d.splatWall();
                    r0.stick(d.splatted() / 20f, d.splatDown() ? new Vec3d(0, -0.14, 0) : new Vec3d(wall.getOffsetX() * 0.2, 0, wall.getOffsetZ() * 0.2));
                    s.stuckDone = true;
                }
            }
        } else s.splatSince = 0;
        // Knocked down: limp, then up again.
        boolean fresh = d.down() > 0 && (!s.wasDown || d.knocks() != s.knocks);
        s.wasDown = d.down() > 0;
        // (Thrown while its body had been put away: a new flight needs a body to fly.)
        if (s.ragdoll && Ragdoll.of(d) == null && d.down() > 0 && d.knocks() != s.knocks) s.ragdoll = false;
        if (fresh && !s.ragdoll) {
            s.ragdoll = true;
            Ragdoll.nextCombat = true;
            Ragdoll.start(d, s.shown, by, d.knockVelocity().multiply(20)); // the knock's own speed (the velocity can arrive a tick late)
            s.knocks = d.knocks();
            s.ragSince = now;
            s.lastPel = null;
            s.reported = false;
        }
        if (s.ragdoll) {
            Ragdoll r = Ragdoll.of(d);
            if (r != null && d.knocks() != s.knocks) {
                r.impulse(d.knockVelocity()); // hit again while down (or thrown out of a hold)
                s.ragSince = now; // a new flight: it can be stuck to a wall by this one
                s.lastPel = null;
            }
            s.knocks = d.knocks();
            if (r != null && !r.finished()) {
                r.step(d.getWorld(), dt);
                // Flung into a wall (in the first couple of seconds of the flight): stopped dead against it,
                // a wall right there the way it was going. The server's told; it sticks it there.
                Vec3d pel = r.pelvis();
                if (s.lastPel != null && dt > 0) {
                    Vec3d v = pel.subtract(s.lastPel).multiply(1 / dt);
                    double is = Math.hypot(v.x, v.z), was = Math.hypot(s.pelV.x, s.pelV.z);
                    // Thrown (or knocked) this way: a wall right there at the body that way, and the body
                    // no longer flying on at the speed it was sent (however close it was thrown from).
                    Vec3d kv = d.knockVelocity();
                    double kh = Math.hypot(kv.x, kv.z);
                    if (s.splatSent != s.ragSince && r.stuck <= 0 && !Grip.isDragged(d.getId()) && kh > 0.1 && now - s.ragSince < 2_000_000_000L
                        && is < Math.max(0.8, kh * 20 * 0.4)) {
                        Vec3d way = new Vec3d(kv.x, 0, kv.z).normalize();
                        boolean wall = false;
                        for (double reach = 0.2; reach <= 0.55 && !wall; reach += 0.175) {
                            Vec3d probe = pel.add(way.multiply(reach));
                            wall = !d.getWorld().isSpaceEmpty(new net.minecraft.util.math.Box(probe.x - 0.08, pel.y - 0.1, probe.z - 0.08, probe.x + 0.08, pel.y + 0.6, probe.z + 0.08));
                        }
                        if (wall) {
                            s.splatSent = s.ragSince;
                            r.stick(1.5f, way.multiply(0.2)); // stuck there now, as it hit, dented into it (the server's word follows)
                            int dir = net.minecraft.util.math.Direction.getFacing(way.x, 0, way.z).getHorizontal();
                            int speed = MathHelper.clamp((int) Math.round(Math.max(was, kh * 20)), 0, 255);
                            if (net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.canSend(net.pglol.kata.KataNet.Fight.ID))
                                net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.send(new net.pglol.kata.KataNet.Fight(net.pglol.kata.KataNet.DUMMY_SPLAT, d.getId(), dir | speed << 2));
                        }
                    }
                    s.pelV = v;
                }
                s.lastPel = pel;
                Pose limp = r.pose(d, d.getLerpedPos(td), by, td);
                // Tell the server where the body is: as it flies (so the dummy really is there, to be hit
                // again where it lies), and once more when it comes to rest (then it gets up there).
                boolean rest = r.resting() && !s.reported;
                if (!Grip.isDragged(d.getId()) && (rest || now - s.lastReport > 150_000_000L)) {
                    s.lastReport = now;
                    if (rest) s.reported = true;
                    Vec3d off = r.pelvis().subtract(d.getPos()).add(0, -0.7, 0);
                    if (off.lengthSquared() > 0.04 || rest) {
                        if (net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.canSend(net.pglol.kata.KataNet.Fight.ID))
                            net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.send(new net.pglol.kata.KataNet.Fight(
                                rest ? net.pglol.kata.KataNet.DUMMY_REST : net.pglol.kata.KataNet.DUMMY_AT, d.getId(),
                                Fighting.packOffset(off.x, Math.max(-0.5, off.y), off.z)));
                    }
                }
                s.shown = r.resting() ? r.getUpPose(limp, r.getUp, 0, 0) : limp;
                s.prev = s.shown.copy(); // getting up carries on from where the body lies
                return s.shown;
            }
            Ragdoll.stop(d);
            s.ragdoll = false;
            for (float[] v : s.vel) java.util.Arrays.fill(v, 0);
        }

        Pose want = target(d, td);
        // Springs (stiffer for arms in a strike).
        boolean striking = d.move() >= 0;
        int steps = Math.max(1, (int) Math.ceil(dt / (1 / 240f)));
        float h = dt / Math.max(1, steps);
        for (int i = 0; i < steps && dt > 0; i++) {
            for (Bone b : Bone.values()) {
                int bi = b.ordinal();
                float k = striking ? 420 : 200, c = 2 * 0.9f * (float) Math.sqrt(k);
                for (int a = 0; a < 3; a++) {
                    float acc = k * (want.get(b, a) - s.ang[bi][a]) - c * s.vel[bi][a];
                    s.vel[bi][a] += acc * h;
                    s.ang[bi][a] += s.vel[bi][a] * h;
                }
            }
        }
        Pose out = new Pose();
        for (Bone b : Bone.values()) for (int a = 0; a < 3; a++) out.set(b, a, dt > 0 ? s.ang[b.ordinal()][a] : want.get(b, a));
        System.arraycopy(want.offset, 0, out.offset, 0, 3);
        Pose before = out.copy();
        StrikeGlow.clear(d.getId());
        strike(d, td, by, out);
        Fight.dodgeShape(d, out); // a dodge or a flip, the same as a player's
        heal(out, before); // a solve that went wrong in one place: only that place falls back (the strike still shows)
        // Never a jump between frames: each angle (and the body's offset) moves the short way round, fast
        // but continuously, from what was shown last frame.
        if (dt > 0 && s.prev != null) {
            float f = Math.min(1, dt * 28);
            for (Bone b : Bone.values()) blendTurn(out, s.prev, b, f);
            for (int a = 0; a < 3; a++) out.offset[a] = s.prev.offset[a] + (out.offset[a] - s.prev.offset[a]) * f;
        }
        s.prev = out.copy();
        Clips.pose(d, out); // authored animations an addon plays on it
        net.pglol.kata.api.client.KataClientApi.runLayers(d, td, out);
        Fight.react(d, out); // a hit landing on it
        Contact.track(d, td, out); // guard up: the arm out to what's coming in
        Contact.apply(d, td, out); // a block: met where the strike really is
        Contact.deflect(d, out); // its own strike met: pushed off its line
        Contact.slip(d, td, out); // a slip: off the line of what's coming
        Grip.pose(d, out); // caught in a hold
        Bow.pose(d, out);
        Physique.apply(d, td, out); // its weight: sway, blows, contact
        Animator.ground(d, td, dt, out, d.down() <= 0 && d.splatted() <= 0 && !Fight.kicking(d)); // its feet on the real ground under them
        Fluid.settle(d.getId(), out); // last: nothing jumps from one frame to the next
        Contact.record(d, out, td);
        Afterimages.record(d, out, td);
        s.shown = out;
        return out;
    }

    /**
     * Its stride, a player's: the legs swing with how fast it's really going, the knees fold through the
     * swing (more running); running (sprinting) the arms sweep back as a player's run does, and the body
     * leans into it. Squared up and stepping (fighting), only the legs: the hands stay up.
     */
    private static void gait(Dummy d, float td, Pose o, boolean squared) {
        float speed = MathHelper.clamp(d.limbAnimator.getSpeed(td), 0, 1.2f);
        if (speed < 0.05f || !d.isOnGround()) return;
        float w = Math.min(1, speed * 1.4f);
        // (Running only while it really goes at a run: a walk is a walk, whatever was last set.)
        float run = d.isSprinting() && speed > 0.55f ? MathHelper.clamp((speed - 0.55f) / 0.25f, 0, 1) : 0;
        float phase = d.limbAnimator.getPos(td) * 0.6662f;
        float c = MathHelper.cos(phase), sn = MathHelper.sin(phase);
        // Which way it's really going against the way it faces: squared up and going sideways (circling,
        // stepping off the line), the feet side-step (the leading one out, the other closing to it), never a
        // forward stride sliding sideways across the floor.
        float by = MathHelper.lerpAngleDegrees(td, d.prevBodyYaw, d.bodyYaw);
        net.minecraft.util.math.Vec3d fw = net.minecraft.util.math.Vec3d.fromPolar(0, by);
        double vx = d.getX() - d.prevX, vz = d.getZ() - d.prevZ;
        double along = vx * fw.x + vz * fw.z, side = vx * -fw.z + vz * fw.x; // + to its right
        float sideK = squared && run == 0 ? (float) MathHelper.clamp(Math.abs(side) / (Math.abs(along) + Math.abs(side) + 1e-4), 0, 1) : 0;
        float stride = ((squared && run == 0 ? 22 : 32) + 26 * run) * (1 - 0.9f * sideK);
        o.set(Bone.RIGHT_LEG, Pose.PITCH, o.get(Bone.RIGHT_LEG, Pose.PITCH) * (1 - w) + c * stride * w);
        o.set(Bone.LEFT_LEG, Pose.PITCH, o.get(Bone.LEFT_LEG, Pose.PITCH) * (1 - w) - c * stride * w);
        if (sideK > 0.05f) {
            float sgn = side > 0 ? 1 : -1, out = Math.max(0, sn), in = Math.max(0, -sn), k = sideK * w;
            // (+roll takes the right leg out to its right; the left mirrors.)
            float rRoll = sgn > 0 ? 15 * out : -6 * in, lRoll = sgn > 0 ? 6 * in : -15 * out;
            o.set(Bone.RIGHT_LEG, Pose.ROLL, o.get(Bone.RIGHT_LEG, Pose.ROLL) + rRoll * k);
            o.set(Bone.LEFT_LEG, Pose.ROLL, o.get(Bone.LEFT_LEG, Pose.ROLL) + lRoll * k);
            float rLift = sgn > 0 ? out : in, lLift = sgn > 0 ? in : out;
            o.set(Bone.RIGHT_SHIN, Pose.PITCH, o.get(Bone.RIGHT_SHIN, Pose.PITCH) + 22 * rLift * k);
            o.set(Bone.LEFT_SHIN, Pose.PITCH, o.get(Bone.LEFT_SHIN, Pose.PITCH) + 22 * lLift * k);
            o.set(Bone.RIGHT_LEG, Pose.PITCH, o.get(Bone.RIGHT_LEG, Pose.PITCH) - 10 * rLift * k);
            o.set(Bone.LEFT_LEG, Pose.PITCH, o.get(Bone.LEFT_LEG, Pose.PITCH) - 10 * lLift * k);
        }
        float fold = 30 + 62 * run;
        o.set(Bone.RIGHT_SHIN, Pose.PITCH, MathHelper.lerp(w, o.get(Bone.RIGHT_SHIN, Pose.PITCH), Math.max(0, sn) * fold + (1 - Math.abs(sn)) * 9));
        o.set(Bone.LEFT_SHIN, Pose.PITCH, MathHelper.lerp(w, o.get(Bone.LEFT_SHIN, Pose.PITCH), Math.max(0, -sn) * fold + (1 - Math.abs(sn)) * 9));
        o.offset[1] += w * (0.5f + 1.2f * run * Math.abs(c));
        if (run > 0) {
            // The run: arms swept back loose, the chest into it.
            float k = w;
            o.set(Bone.RIGHT_ARM, MathHelper.lerp(k, o.get(Bone.RIGHT_ARM, Pose.PITCH), 66 + c * 18), 12 * k, MathHelper.lerp(k, o.get(Bone.RIGHT_ARM, Pose.ROLL), 20));
            o.set(Bone.LEFT_ARM, MathHelper.lerp(k, o.get(Bone.LEFT_ARM, Pose.PITCH), 66 - c * 18), -12 * k, MathHelper.lerp(k, o.get(Bone.LEFT_ARM, Pose.ROLL), -20));
            o.set(Bone.RIGHT_FOREARM, Pose.PITCH, MathHelper.lerp(k, o.get(Bone.RIGHT_FOREARM, Pose.PITCH), 18));
            o.set(Bone.LEFT_FOREARM, Pose.PITCH, MathHelper.lerp(k, o.get(Bone.LEFT_FOREARM, Pose.PITCH), 18));
            o.set(Bone.CHEST, Pose.PITCH, o.get(Bone.CHEST, Pose.PITCH) + 16 * k);
        } else if (!squared) {
            float amp = 30 * w;
            o.set(Bone.RIGHT_ARM, Pose.PITCH, -c * amp);
            o.set(Bone.LEFT_ARM, Pose.PITCH, c * amp);
        }
    }

    private static Pose target(Dummy d, float td) {
        MinecraftClient mc = MinecraftClient.getInstance();
        State st = STATES.get(d.getId());
        if (d.splatted() > 0 && st != null && st.splatSince != 0 && !st.ragdoll) {
            st.sit += ((d.isOnGround() ? 1 : 0) - st.sit) * 0.05f;
            return Animator.splatShape((System.nanoTime() - st.splatSince) / 1e9f, st.sit * st.sit * (3 - 2 * st.sit));
        }
        // Hands up whenever it's in a fight (anyone it's after, seen from any distance), or squaring up to
        // you close by; otherwise at ease.
        // (Only squaring up to someone close who's squared up themselves, locked on, guarding or swinging:
        // walking past isn't a challenge.)
        boolean near = d.inFight() || mc.player != null && mc.player.squaredDistanceTo(d) < 6 * 6 && (Fight.locked() || Fight.guard || Fight.striking());
        Pose o;
        if (d.guarding()) {
            o = Presets.GUARD.copy();
            o.set(Bone.RIGHT_FOREARM, Pose.PITCH, 118).set(Bone.LEFT_FOREARM, Pose.PITCH, 122);
            o.set(Bone.RIGHT_ARM, Pose.PITCH, o.get(Bone.RIGHT_ARM, Pose.PITCH) - 14);
            o.set(Bone.LEFT_ARM, Pose.PITCH, o.get(Bone.LEFT_ARM, Pose.PITCH) - 14);
            o.set(Bone.CHEST, Pose.PITCH, o.get(Bone.CHEST, Pose.PITCH) + 8);
            switch (d.blockKind()) {
                // Meeting the strike: the arm on its side goes out to it, forearm up to take it.
                case 1 -> o.set(Bone.RIGHT_ARM, -75, -10, 38).set(Bone.RIGHT_FOREARM, 70, 0, 0).set(Bone.CHEST, 6, -10, 0);
                case 2 -> o.set(Bone.LEFT_ARM, -75, 10, -38).set(Bone.LEFT_FOREARM, 70, 0, 0).set(Bone.CHEST, 6, 10, 0);
                // Checking a kick: the knee comes up and out to take it on the shin.
                case 3 -> o.set(Bone.LEFT_LEG, -62, 0, -18).set(Bone.LEFT_SHIN, 85, 0, 0).set(Bone.RIGHT_SHIN, 12, 0, 0);
                default -> { }
            }
        } else if (near && !(d.isSprinting() && d.limbAnimator.getSpeed(td) > 0.55f) || d.move() >= 0) { // (running: out of the stance, into the run)
            o = Pose.lerp(new Pose(), Presets.GUARD, 0.65f);
            o.set(Bone.RIGHT_FOREARM, Pose.PITCH, 75).set(Bone.LEFT_FOREARM, Pose.PITCH, 80);
            Fight.styleStance("taijutsu", o); // a sparring partner squares up the way it fights
        } else {
            // At ease: weight on one leg, arms loose, a slow breath.
            float t = (d.age + td) / 20f;
            o = new Pose();
            o.set(Bone.CHEST, 2 + MathHelper.sin(t * 1.3f) * 1.2f, 0, 0);
            o.set(Bone.RIGHT_ARM, 0, 0, 4).set(Bone.LEFT_ARM, 0, 0, -4);
            o.set(Bone.RIGHT_FOREARM, 8, 0, 0).set(Bone.LEFT_FOREARM, 8, 0, 0);
            o.set(Bone.LEFT_LEG, -4, 0, -3).set(Bone.LEFT_SHIN, 8, 0, 0);
            gait(d, td, o, false);
            return o;
        }
        if (!d.guarding() && d.move() < 0) gait(d, td, o, true);

        // Reactions.
        int ra = d.reactionAge();
        float rk = ra < 3 ? 1 : MathHelper.clamp(1 - (ra - 3 + td) / 8f, 0, 1);
        if (rk > 0) {
            switch (d.reaction()) {
                case Dummy.BLOCK_R, Dummy.BLOCK_L -> {
                    float side = d.reaction() == Dummy.BLOCK_R ? 1 : -1;
                    o.set(Bone.CHEST, o.get(Bone.CHEST, Pose.PITCH) - 14 * rk, o.get(Bone.CHEST, Pose.YAW) - 16 * rk * side, 6 * rk * side);
                    o.set(Bone.HEAD, -10 * rk, 0, 0);
                }
                case Dummy.PARRY -> o.set(Bone.LEFT_ARM, -70 * rk, 0, -55 * rk).set(Bone.CHEST, 4, 18 * rk, 0);
                case Dummy.CATCH -> o.set(Bone.RIGHT_ARM, -55 - 60 * (1 - rk), 10, 0).set(Bone.LEFT_ARM, -55 - 60 * (1 - rk), -10, 0)
                    .set(Bone.RIGHT_FOREARM, 35, 0, 0).set(Bone.LEFT_FOREARM, 35, 0, 0);
                default -> { }
            }
        }
        o = Fight.blockShape(o, d); // met with the limb that takes it, as a player's block is
        if (d.staggered() > 0) {
            o.set(Bone.CHEST, -16, 0, 0).set(Bone.HEAD, -20, 0, 0);
            o.set(Bone.RIGHT_ARM, -25, 0, 38).set(Bone.LEFT_ARM, -25, 0, -38);
            o.set(Bone.RIGHT_FOREARM, 25, 0, 0).set(Bone.LEFT_FOREARM, 25, 0, 0);
            o.offset[2] = 1.5f;
        }
        return o;
    }

    /**
     * Its strike, solved like a player's: the fist (or foot) travels from its guard to the nearest
     * player and stops on whatever part of them it meets first (a raised forearm, say).
     */
    private static void strike(Dummy d, float td, float by, Pose out) {
        int id = d.move();
        if (id < 0 || id >= Fighting.MOVES.length) return;
        Move m = Fighting.MOVES[id];
        float s = (d.moveAge() + td) / 20f;
        int hit = m.hits() > 1 && m.interval() > 0 ? Math.min(m.hits() - 1, (int) (s / m.interval())) : 0;
        float u = s - hit * m.interval();
        float end = hit < m.hits() - 1 ? m.interval() : m.length() - hit * m.interval();
        float c = m.contact(), k;
        if (u < c) {
            float x = u / c;
            k = x * x * (1.4f - 0.4f * x);
        } else if (u < c + 0.05f) k = 1;
        else k = 1 - MathHelper.clamp((u - c - 0.05f) / Math.max(0.05f, end - c - 0.05f), 0, 1);
        k = k * k * (3 - 2 * k);
        k = Contact.stopK(d.getId(), k); // blocked: stopped where it met the block, then drawn back
        if (k > 0.86f && Contact.guardAhead(d)) k = 0.86f; // never drawn through a raised arm
        boolean right = Fighting.rightLimb(m, Fighting.TR, hit);
        float out_ = right ? -1 : 1, sign = right ? -1 : 1;
        // The striking limb glows as it comes (the same as a player's).
        // The wind-up, plain to read: the limb drawn back and the body coiled away before it goes, lit up
        // from the start.
        float cock = u < c ? MathHelper.sin(MathHelper.PI * Math.min(1, u / (c * 0.6f))) * (1 - u / c * 0.7f) : 0;
        float glowK = u < c ? 0.35f + 0.65f * (u / c) : k;
        StrikeGlow.set(d.getId(), m.leg() ? (right ? StrikeGlow.RIGHT_LEG : StrikeGlow.LEFT_LEG) : (right ? StrikeGlow.RIGHT_ARM : StrikeGlow.LEFT_ARM), m.heavy(), glowK, 0, 1);
        Vec3d pos = d.getLerpedPos(td);
        MinecraftClient mc = MinecraftClient.getInstance();
        Vec3d aimW = null;
        // At whoever it's really fighting (the same on every screen), else whoever is nearest.
        net.minecraft.entity.LivingEntity foe = d.foe();
        if (foe == null && mc.player != null && mc.player.squaredDistanceTo(d) < 5 * 5) foe = mc.player;
        if (foe != null && foe.squaredDistanceTo(d) < 5 * 5) {
            Vec3d from = d.getEyePos().add(0, m.leg() ? -0.85 : -0.3, 0);
            Vec3d want = foe.getLerpedPos(td).add(0, foe.getHeight() * (m.leg() ? 0.55 : 0.86), 0);
            // Guarding: it lands on the forearms in front of their face.
            boolean up = foe == mc.player ? Fight.guard : foe instanceof net.minecraft.entity.player.PlayerEntity pl && Fight.guardUpOf(pl);
            if (up && !m.leg()) want = foe.getCameraPosVec(td).add(Vec3d.fromPolar(0, foe.getYaw(td)).multiply(0.38)).add(0, -0.15, 0);
            Vec3d dd = want.subtract(from);
            Vec3d face = Vec3d.fromPolar(0, by);
            // Only in front of it (an aim behind it would wrench the arm round).
            if ((dd.x * face.x + dd.z * face.z) > 0.2 * dd.horizontalLength()) {
                double max = m.leg() ? 1.3 : 1.2;
                aimW = dd.length() > max ? from.add(dd.normalize().multiply(max)) : want;
            }
        }
        if (aimW == null) aimW = d.getEyePos().add(Vec3d.fromPolar(0, by).multiply(1.0)).add(0, m.leg() ? -0.75 : -0.2, 0);
        Vector3f aim = Animator.toModel(aimW, pos, by);
        if (cock > 0) {
            out.set(Bone.CHEST, Pose.YAW, out.get(Bone.CHEST, Pose.YAW) - sign * 22 * cock);
            out.set(Bone.ROOT, Pose.YAW, out.get(Bone.ROOT, Pose.YAW) - sign * 10 * cock);
            if (m.leg()) {
                out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) - 10 * cock);
                Bone lg = right ? Bone.RIGHT_LEG : Bone.LEFT_LEG, sh = right ? Bone.RIGHT_SHIN : Bone.LEFT_SHIN;
                out.set(lg, Pose.PITCH, out.get(lg, Pose.PITCH) - 40 * cock);
                out.set(sh, Pose.PITCH, out.get(sh, Pose.PITCH) + 60 * cock);
            } else {
                Bone ar = right ? Bone.RIGHT_ARM : Bone.LEFT_ARM, fa = right ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM;
                out.set(ar, Pose.PITCH, out.get(ar, Pose.PITCH) + 28 * cock);
                out.set(fa, Pose.PITCH, out.get(fa, Pose.PITCH) + 30 * cock);
            }
        }
        if (m.leg()) {
            Bone leg = right ? Bone.RIGHT_LEG : Bone.LEFT_LEG, shin = right ? Bone.RIGHT_SHIN : Bone.LEFT_SHIN;
            Vector3f hip = new Vector3f(right ? -1.9f : 1.9f, 12, 0);
            boolean round = m.path() == Path.ROUNDHOUSE;
            out.set(Bone.ROOT, Pose.YAW, out.get(Bone.ROOT, Pose.YAW) + sign * (round ? 40 : 8) * k);
            out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) - 14 * k);
            Vector3f chamber = new Vector3f(hip.x + (round ? out_ * 3 : 0), 16, -3);
            Vector3f foot = k < 0.4f ? new Vector3f(hip.x, 24, 0).lerp(chamber, k / 0.4f) : new Vector3f(chamber).lerp(aim, (k - 0.4f) / 0.6f);
            Animator.kickLeg(out, leg, shin, hip, foot, Ragdoll.rootFrame(out).invert(), 1, round ? new Vector3f(out_, -0.2f, -0.4f) : new Vector3f(0, 0, -1));
        } else {
            out.set(Bone.CHEST, Pose.YAW, out.get(Bone.CHEST, Pose.YAW) + sign * (m.lead() ? 12 : 28) * k);
            out.set(Bone.ROOT, Pose.YAW, out.get(Bone.ROOT, Pose.YAW) + sign * (m.lead() ? 5 : 11) * k);
            out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) + 5 * k);
            out.offset[2] -= 2 * k;
            Vector3f guard = Ragdoll.joints(out)[right ? Ragdoll.RH : Ragdoll.LH];
            Vector3f fist = new Vector3f(guard).lerp(aim, k);
            if (m.path() == Path.HOOK) fist.add(out_ * 6 * MathHelper.sin(MathHelper.PI * k), 0, 0);
            Animator.reach(out, right ? Bone.RIGHT_ARM : Bone.LEFT_ARM, right ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM,
                new Vector3f(right ? -5 : 5, 2, 0), fist, Animator.armFrame(out).invert(), 1, new Vector3f(out_ * 0.3f, 1, 0.45f));
        }
    }

    /** The world-space spot a dummy's ragdoll pelvis is at (for following it), or null. */
    static Vec3d pelvis(Dummy d) {
        Ragdoll r = Ragdoll.of(d);
        return r == null ? null : r.pelvis();
    }
}
