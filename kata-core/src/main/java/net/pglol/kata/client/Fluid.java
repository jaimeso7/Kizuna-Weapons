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
 *  - Last of all, {@link #settle} keeps each limb from turning faster than a body can: a limb that
 *    would jump (two solutions swapping, a layer switching on in a single frame) is carried there
 *    through the frames instead, the short way round. Real strikes are well inside the limits, so
 *    they're untouched; only snaps are caught.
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

    // ---- the last pass ----

    private static final Bone[] LIMBS = {Bone.RIGHT_ARM, Bone.LEFT_ARM, Bone.RIGHT_FOREARM, Bone.LEFT_FOREARM,
        Bone.RIGHT_LEG, Bone.LEFT_LEG, Bone.RIGHT_SHIN, Bone.LEFT_SHIN, Bone.CHEST}; // not the head: it follows the view exactly

    /** How fast each can turn (degrees a second): a fast kick or punch is well inside these. */
    private static float limit(Bone b) {
        return switch (b) {
            case RIGHT_ARM, LEFT_ARM -> 2600;
            case RIGHT_LEG, LEFT_LEG -> 2200;
            case RIGHT_FOREARM, LEFT_FOREARM, RIGHT_SHIN, LEFT_SHIN -> 3000;
            default -> 1500;
        };
    }

    private static final class Last {
        final Quaternionf[] q = new Quaternionf[LIMBS.length];
        final float[] bend = new float[LIMBS.length];
        long at;
    }

    private static final Map<Integer, Last> LAST = new HashMap<>();

    /** The pose as it will be drawn: no limb jumps from one frame to the next. */
    public static void settle(int id, Pose out) {
        long now = System.nanoTime();
        Last l = LAST.get(id);
        if (l == null) {
            if (LAST.size() > 512) LAST.clear();
            LAST.put(id, l = new Last());
        }
        float dt = l.at == 0 ? 0 : (now - l.at) / 1e9f;
        // Drawn again within the same frame (a second view of the same body: a shadow pass, a picture of
        // it in a menu): as it is, and it doesn't count as the next frame.
        if (l.at != 0 && dt >= 0 && dt < 0.003f) return;
        boolean fresh = l.at == 0 || dt > 0.25f || dt <= 0; // first seen, or not drawn for a while: as it is
        l.at = now;
        for (int i = 0; i < LIMBS.length; i++) {
            Bone b = LIMBS[i];
            // A body can move fast (a flip, a catch): only a jump bigger than any real frame's worth is
            // caught, and carried over a few frames, never slowed below a fast frame's movement.
            float max = Math.max(limit(b) * dt, 40);
            if (hinge(b)) {
                float want = out.get(b, Pose.PITCH);
                if (!fresh && Math.abs(want - l.bend[i]) > max) out.set(b, Pose.PITCH, l.bend[i] + Math.signum(want - l.bend[i]) * max);
                l.bend[i] = out.get(b, Pose.PITCH);
                continue;
            }
            Quaternionf q = rot(out, b);
            Quaternionf was = l.q[i];
            if (!fresh && was != null) {
                if (was.dot(q) < 0) q.mul(-1);
                float ang = (float) Math.toDegrees(2 * Math.acos(MathHelper.clamp(Math.abs(was.dot(q)), 0, 1)));
                if (ang > max && ang > 1e-3f) {
                    q = new Quaternionf(was).slerp(q, max / ang);
                    write(out, b, q, out.get(b, Pose.PITCH), out.get(b, Pose.YAW), out.get(b, Pose.ROLL));
                }
            }
            l.q[i] = rot(out, b);
        }
    }

    /** Someone gone: forget them. */
    public static void forget(int id) {
        LAST.remove(id);
    }
}
