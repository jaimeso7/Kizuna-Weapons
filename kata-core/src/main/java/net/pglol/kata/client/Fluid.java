package net.pglol.kata.client;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Keeping every body's motion fluid, whatever drives it (springs, strikes, reaching, authored shapes).
 *
 * The rules every animation layer keeps to:
 *  - A bone's three angles are one rotation. Blending a bone towards a shape is done as a rotation
 *    ({@link #toward}), never angle by angle: the same rotation can be written two ways, and blending
 *    the numbers between two ways swings the limb through its other side.
 *  - Solvers (the arm and leg IK) write their result the one standard way (see Animator.solve), so a
 *    shape layered on top means the same thing from one frame to the next.
 *  - Last of all, {@link #settle} joins everything up (inertial blending): wherever the pose would
 *    jump between frames (a layer switching on or off, a move cut short, two solutions swapping), the
 *    body carries on from where it was drawn and settles onto the new pose, decelerating into it.
 *    Continuous motion passes untouched, so a strike keeps its snap; only the joins flow.
 */
public final class Fluid {
    private Fluid() {}

    /** The rotation a bone's angles stand for (the order the model is drawn in). */
    public static Quaternionf rot(Pose p, Bone b) {
        return new Quaternionf().rotationZYX(p.rad(b, Pose.ROLL), p.rad(b, Pose.YAW), p.rad(b, Pose.PITCH));
    }

    /** Write a rotation into a bone, as the angles nearest to (pitch, yaw, roll) given (of its two ways). */
    public static void write(Pose p, Bone b, Quaternionf q, float np, float ny, float nr) {
        Vector3f e = new Matrix3f().set(q).getEulerAnglesZYX(new Vector3f());
        float pd = (float) Math.toDegrees(e.x), yd = (float) Math.toDegrees(e.y), rd = (float) Math.toDegrees(e.z);
        float ap = pd + 180, ay = 180 - yd, ar = rd + 180;
        float d1 = Math.abs(MathHelper.wrapDegrees(pd - np)) + Math.abs(MathHelper.wrapDegrees(yd - ny)) + Math.abs(MathHelper.wrapDegrees(rd - nr));
        float d2 = Math.abs(MathHelper.wrapDegrees(ap - np)) + Math.abs(MathHelper.wrapDegrees(ay - ny)) + Math.abs(MathHelper.wrapDegrees(ar - nr));
        if (d2 < d1) {
            pd = ap;
            yd = ay;
            rd = ar;
        }
        // Kept close to the numbers it had (no 360s added or lost).
        p.set(b, np + MathHelper.wrapDegrees(pd - np), ny + MathHelper.wrapDegrees(yd - ny), nr + MathHelper.wrapDegrees(rd - nr));
    }

    /** A bone part way (w) to a shape, as one rotation, the short way round. */
    public static void toward(Pose out, Bone b, float w, float pitch, float yaw, float roll) {
        if (w <= 0) return;
        if (hinge(b)) {
            out.set(b, Pose.PITCH, MathHelper.lerp(Math.min(1, w), out.get(b, Pose.PITCH), pitch));
            return;
        }
        float p0 = out.get(b, Pose.PITCH), y0 = out.get(b, Pose.YAW), r0 = out.get(b, Pose.ROLL);
        if (w >= 1) {
            out.set(b, pitch, yaw, roll);
            return;
        }
        Quaternionf a = rot(out, b);
        Quaternionf t = new Quaternionf().rotationZYX((float) Math.toRadians(roll), (float) Math.toRadians(yaw), (float) Math.toRadians(pitch));
        if (a.dot(t) < 0) t.mul(-1);
        // Written near the shape's own numbers as it gets there (so the layers after it see the shape).
        float np = MathHelper.lerp(w, p0, pitch), ny = MathHelper.lerp(w, y0, yaw), nr = MathHelper.lerp(w, r0, roll);
        write(out, b, a.slerp(t, w), np, ny, nr);
    }

    /** Elbows and knees: they only bend one way, so they're just their bend. */
    static boolean hinge(Bone b) {
        return b == Bone.RIGHT_FOREARM || b == Bone.LEFT_FOREARM || b == Bone.RIGHT_SHIN || b == Bone.LEFT_SHIN;
    }

    // ---- the last pass: inertial blending ----

    private static final Bone[] LIMBS = {Bone.RIGHT_ARM, Bone.LEFT_ARM, Bone.RIGHT_FOREARM, Bone.LEFT_FOREARM,
        Bone.RIGHT_LEG, Bone.LEFT_LEG, Bone.RIGHT_SHIN, Bone.LEFT_SHIN, Bone.CHEST, Bone.ROOT}; // not the head: it follows the view exactly

    /**
     * How quickly a join settles (seconds to half way). Short enough that nothing reads as late, long
     * enough that a change of move is a body changing direction, not a cut.
     */
    private static final float HALF_LIFE = 0.11f; // (a join between one move and the next eases over about a tenth of a second)
    /** A frame-to-frame turn bigger than this (degrees) is a join, not motion (strikes move far less a frame). */
    private static final float JUMP = 12, JUMP_HINGE = 16, JUMP_MOVE = 1.6f, JUMP_ROOT = 30; // (the body spins fast in a spinning kick: a bigger turn a frame is still motion)

    private static final class Last {
        final Quaternionf[] target = new Quaternionf[LIMBS.length], shown = new Quaternionf[LIMBS.length];
        /** The offset still being worked off (a rotation vector, radians) and how fast it's changing. */
        final Vector3f[] off = new Vector3f[LIMBS.length], vel = new Vector3f[LIMBS.length];
        final float[] bendT = new float[LIMBS.length], bendShown = new float[LIMBS.length], bendOff = new float[LIMBS.length], bendVel = new float[LIMBS.length];
        final float[] moveT = new float[3], moveShown = new float[3], moveOff = new float[3], moveVel = new float[3];
        long at;
        boolean primed;

        Last() {
            for (int i = 0; i < LIMBS.length; i++) {
                off[i] = new Vector3f();
                vel[i] = new Vector3f();
            }
        }
    }

    private static final Map<Integer, Last> LAST = new HashMap<>();

    /**
     * The pose as it will be drawn, joined up. Whatever the layers do (a strike starting or cut off, a
     * reaction, a block, a dodge, a move ending), where the pose would jump from one frame to the next
     * the body carries on from where it was, with the speed it had, and settles onto the new pose
     * (critically damped: no overshoot, no wobble). Motion that's already continuous, the strike itself
     * speeding into contact included, passes untouched.
     */
    public static void settle(int id, Pose out) {
        long now = System.nanoTime();
        Last l = LAST.get(id);
        if (l == null) {
            if (LAST.size() > 512) LAST.clear();
            LAST.put(id, l = new Last());
        }
        float dt = l.at == 0 ? 0 : (now - l.at) / 1e9f;
        // Drawn again within the same frame (a second view of the same body): as it was.
        if (l.at != 0 && dt >= 0 && dt < 0.003f) return;
        boolean fresh = !l.primed || dt > 0.25f || dt <= 0; // first seen, or not drawn for a while: as it is
        l.at = now;
        float omega = 1.678f / HALF_LIFE * 1.0f;
        for (int i = 0; i < LIMBS.length; i++) {
            Bone b = LIMBS[i];
            if (hinge(b)) {
                float t = out.get(b, Pose.PITCH);
                if (fresh) {
                    l.bendOff[i] = l.bendVel[i] = 0;
                } else if (Math.abs(t - l.bendT[i]) > JUMP_HINGE) {
                    l.bendOff[i] = l.bendShown[i] - t; // carry on from where it was drawn
                }
                if (!fresh) {
                    float a = -omega * omega * l.bendOff[i] - 2 * omega * l.bendVel[i];
                    l.bendVel[i] += a * dt;
                    l.bendOff[i] += l.bendVel[i] * dt;
                }
                l.bendT[i] = t;
                float shown = t + l.bendOff[i];
                out.set(b, Pose.PITCH, shown);
                l.bendShown[i] = shown;
                continue;
            }
            Quaternionf q = rot(out, b);
            if (fresh || l.target[i] == null) {
                l.off[i].zero();
                l.vel[i].zero();
            } else {
                Quaternionf was = l.target[i];
                float jump = (float) Math.toDegrees(2 * Math.acos(MathHelper.clamp(Math.abs(was.dot(q)), 0, 1)));
                if (jump > (b == Bone.ROOT ? JUMP_ROOT : JUMP)) {
                    // A join: the offset that keeps the body where it was drawn, to be worked off from here.
                    Quaternionf o = new Quaternionf(l.shown[i]).mul(new Quaternionf(q).conjugate());
                    if (o.w < 0) o.mul(-1);
                    l.off[i].set(rotVec(o));
                }
                Vector3f a = new Vector3f(l.off[i]).mul(-omega * omega).sub(new Vector3f(l.vel[i]).mul(2 * omega));
                l.vel[i].add(a.mul(dt));
                l.off[i].add(new Vector3f(l.vel[i]).mul(dt));
            }
            l.target[i] = new Quaternionf(q);
            Quaternionf shown = l.off[i].lengthSquared() < 1e-8f ? new Quaternionf(q) : fromRotVec(l.off[i]).mul(q);
            if (l.off[i].lengthSquared() >= 1e-8f) write(out, b, shown, out.get(b, Pose.PITCH), out.get(b, Pose.YAW), out.get(b, Pose.ROLL));
            l.shown[i] = shown;
        }
        // The body's own shift (bob, drop, lean) joined up the same way.
        for (int a = 0; a < 3; a++) {
            float t = out.offset[a];
            if (fresh) l.moveOff[a] = l.moveVel[a] = 0;
            else {
                if (Math.abs(t - l.moveT[a]) > JUMP_MOVE) l.moveOff[a] = l.moveShown[a] - t;
                float acc = -omega * omega * l.moveOff[a] - 2 * omega * l.moveVel[a];
                l.moveVel[a] += acc * dt;
                l.moveOff[a] += l.moveVel[a] * dt;
            }
            l.moveT[a] = t;
            out.offset[a] = t + l.moveOff[a];
            l.moveShown[a] = out.offset[a];
        }
        l.primed = true;
    }

    private static Vector3f rotVec(Quaternionf q) {
        float sinHalf = (float) Math.sqrt(q.x * q.x + q.y * q.y + q.z * q.z);
        if (sinHalf < 1e-6f) return new Vector3f(q.x, q.y, q.z).mul(2);
        float ang = 2 * (float) Math.atan2(sinHalf, q.w);
        return new Vector3f(q.x, q.y, q.z).mul(ang / sinHalf);
    }

    private static Quaternionf fromRotVec(Vector3f r) {
        float ang = r.length();
        if (ang < 1e-6f) return new Quaternionf();
        return new Quaternionf().rotationAxis(ang, r.x / ang, r.y / ang, r.z / ang);
    }

    /** Someone gone: forget them. */
    public static void forget(int id) {
        LAST.remove(id);
    }
}
