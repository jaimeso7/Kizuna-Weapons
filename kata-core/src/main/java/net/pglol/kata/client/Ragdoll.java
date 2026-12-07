package net.pglol.kata.client;

import net.minecraft.block.BlockState;
import net.minecraft.fluid.FluidState;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.World;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A physical body: fifteen points (head, neck, pelvis, shoulders, elbows, hands, hips, knees, feet)
 * held at their lengths by constraints, thrown about by gravity and their own momentum, and stopped by
 * the real block shapes they land on, with friction. Nothing is animated: it falls the way it falls.
 *
 * It starts from the body's pose at that moment and carries on with the speed it had, so a fall from
 * height hits feet first and crumples, tumbles or slides depending on how it came in and what it hit.
 * Once it has come to rest the player gets up from wherever and however they ended up.
 *
 * Every client runs it for the players it sees, so everyone sees the same kind of fall. The rig is
 * then posed from the points: the torso from pelvis, neck and shoulders, arms and legs reach for where
 * their hands and feet are.
 */
public final class Ragdoll {
    // Points.
    static final int PELVIS = 0, NECK = 1, HEAD = 2, RS = 3, RE = 4, RH = 5, LS = 6, LE = 7, LH = 8,
        RHIP = 9, RK = 10, RF = 11, LHIP = 12, LK = 13, LF = 14, N = 15;
    private static final int[][] LINKS = {
        {PELVIS, NECK}, {NECK, HEAD}, {NECK, RS}, {NECK, LS}, {RS, LS}, {PELVIS, RHIP}, {PELVIS, LHIP}, {RHIP, LHIP},
        // Torso braces (keep it a box, not a noodle).
        {RS, RHIP}, {LS, LHIP}, {RS, LHIP}, {LS, RHIP}, {HEAD, RS}, {HEAD, LS},
        // Limbs.
        {RS, RE}, {RE, RH}, {LS, LE}, {LE, LH}, {RHIP, RK}, {RK, RF}, {LHIP, LK}, {LK, LF},
    };
    /** Limbs that may not fold flat: shoulder-hand and hip-foot keep at least this share of full length. */
    private static final int[][] SPANS = {{RS, RH}, {LS, LH}, {RHIP, RF}, {LHIP, LF}};
    /** Keep-apart distances between limbs and the torso (metres), so legs can't fold up under the body
     *  and arms can't fold into it: {point, point, at least}. */
    private static final double[][] CLEAR = {
        {RF, NECK, 0.78}, {LF, NECK, 0.78}, {RK, NECK, 0.62}, {LK, NECK, 0.62},
        {RF, RS, 0.72}, {RF, LS, 0.72}, {LF, RS, 0.72}, {LF, LS, 0.72},
        {RK, RS, 0.5}, {RK, LS, 0.5}, {LK, RS, 0.5}, {LK, LS, 0.5},
        {RF, LF, 0.14}, {RK, LK, 0.14},
        {RH, PELVIS, 0.3}, {LH, PELVIS, 0.3}, {RH, LS, 0.3}, {LH, RS, 0.3}, {RE, LS, 0.25}, {LE, RS, 0.25},
    };
    private static final float RADIUS = 0.09f, GRAVITY = 28.8f, MU = 0.6f; // MU: friction against the ground and walls
    private static final float MIN_TIME = 0.45f, MAX_TIME = 3.0f, GET_UP = 0.8f;

    private static final Map<Integer, Ragdoll> ACTIVE = new HashMap<>();

    final double[] x = new double[N], y = new double[N], z = new double[N];
    final double[] px = new double[N], py = new double[N], pz = new double[N];
    final double[] rest = new double[LINKS.length], span = new double[SPANS.length];
    float age, still, getUp = -1, acc;
    /** Get up now (someone else's body whose own game has them up already). */
    boolean comeRound;
    /** Someone else's body: it only gets up when their game says theirs is (not on its own). */
    boolean followsOwner;
    /** A death: once it first comes down on the ground it rolls on with what it carried (see roll). */
    boolean rollsOnLanding;
    /** A dead body (see layOut): limbs go long and loose, and it moves as one heavy thing. */
    private boolean dead, frozen;
    private double[] spanFrom;
    private boolean rolled;
    /** Got up on purpose (space): up quicker. */
    boolean quickUp;
    /** Knocked down in a fight (not a fall): air slows it across, and it's up again quickly. */
    boolean combat;
    /** The next body to go limp was knocked down in a fight. */
    static boolean nextCombat;
    /** Which points are under water (for the smack on the way in), and when it last splashed. */
    final boolean[] wet = new boolean[N];
    /** Hands caught on a ledge while limp (world points they're held to), or null. */
    Vec3d pinR, pinL;
    /** Held up by the head (a grapple's drag): the head kept there, the body hanging and trailing from it. */
    Vec3d pinHead;
    /** Floating in water it lies there until told to come round (a movement key). */
    boolean wake;
    float lastSplash = -1;
    /** Which way the body lay when it started getting up (degrees, like a player's yaw). */
    float lieYaw;
    boolean faceUp;

    // Getting up: face down push up onto the hands; face up sit up; then onto a knee and stand.
    static final Pose PUSH = new Pose(), SIT = new Pose();

    static {
        PUSH.set(Bone.ROOT, 58, 0, 0);
        PUSH.set(Bone.CHEST, -12, 0, 0);
        PUSH.set(Bone.HEAD, -30, 0, 0);
        PUSH.set(Bone.RIGHT_ARM, -62, 0, 8).set(Bone.RIGHT_FOREARM, 12, 0, 0);
        PUSH.set(Bone.LEFT_ARM, -62, 0, -8).set(Bone.LEFT_FOREARM, 12, 0, 0);
        PUSH.set(Bone.RIGHT_LEG, -15, 0, 3).set(Bone.RIGHT_SHIN, 75, 0, 0);
        PUSH.set(Bone.LEFT_LEG, -5, 0, -3).set(Bone.LEFT_SHIN, 60, 0, 0);
        PUSH.offset[1] = 9;

        SIT.set(Bone.ROOT, -12, 0, 0);
        SIT.set(Bone.CHEST, 18, 0, 0);
        SIT.set(Bone.RIGHT_ARM, 35, 0, 18).set(Bone.RIGHT_FOREARM, 10, 0, 0);
        SIT.set(Bone.LEFT_ARM, 35, 0, -18).set(Bone.LEFT_FOREARM, 10, 0, 0);
        SIT.set(Bone.RIGHT_LEG, -80, 0, 6).set(Bone.RIGHT_SHIN, 40, 0, 0);
        SIT.set(Bone.LEFT_LEG, -88, 0, -6).set(Bone.LEFT_SHIN, 15, 0, 0);
        SIT.offset[1] = 11;
    }

    /** Turns a whole pose about the vertical through the feet by deg (model space), offset and all. */
    static void turn(Pose p, float deg) {
        if (Math.abs(deg) < 0.01f) return;
        Quaternionf y = new Quaternionf().rotationY((float) Math.toRadians(deg));
        setRot(p, Bone.ROOT, new Quaternionf(y).mul(rot(p, Bone.ROOT)));
        Vector3f o = y.transform(new Vector3f(p.offset[0], p.offset[1], p.offset[2]));
        p.offset[0] = o.x;
        p.offset[1] = o.y;
        p.offset[2] = o.z;
    }

    /** How far through getting up the body has turned from the way it lay to the way you face. */
    float turnShare() {
        float u = MathHelper.clamp((getUp - 0.3f) / 0.65f, 0, 1);
        return u * u * (3 - 2 * u);
    }

    /** Getting up from limp at k (0..1): through the keyframes for how it lies, rotations blended as
     *  rotations (no spinning through odd angles), the head easing back to where the player looks. */
    Pose getUpPose(Pose limp, float k, float lookPitch, float lookYaw) {
        Pose[] keys = {limp, faceUp ? SIT : PUSH, Presets.KNEEL, new Pose()};
        float[] at = {0, 0.34f, 0.68f, 1};
        int seg = k < at[1] ? 0 : k < at[2] ? 1 : 2;
        float u = MathHelper.clamp((k - at[seg]) / (at[seg + 1] - at[seg]), 0, 1);
        u = u * u * (3 - 2 * u);
        Pose a = keys[seg], b = keys[seg + 1];
        Pose out = Pose.lerp(a, b, u);
        Quaternionf qa = rot(a, Bone.ROOT), qb = rot(b, Bone.ROOT);
        setRot(out, Bone.ROOT, qa.slerp(qb, u));
        // Head: the whole head's turn, from the body's (limp) to the player's look.
        float hk = MathHelper.clamp(k / 0.5f, 0, 1);
        Quaternionf limpHead = rot(limp, Bone.ROOT);
        Quaternionf look = new Quaternionf().rotationZYX(0, (float) Math.toRadians(lookYaw), (float) Math.toRadians(lookPitch));
        Vector3f he = new Matrix3f().set(limpHead.slerp(look, hk * hk * (3 - 2 * hk))).getEulerAnglesZYX(new Vector3f());
        out.set(Bone.HEAD, (float) Math.toDegrees(he.x) - lookPitch, (float) Math.toDegrees(he.y) - lookYaw, (float) Math.toDegrees(he.z));
        out.gait = true;
        return out;
    }

    private static Quaternionf rot(Pose p, Bone b) {
        return new Quaternionf().rotationZYX(p.rad(b, Pose.ROLL), p.rad(b, Pose.YAW), p.rad(b, Pose.PITCH));
    }

    private static void setRot(Pose p, Bone b, Quaternionf q) {
        Vector3f e = new Matrix3f().set(q).getEulerAnglesZYX(new Vector3f());
        p.set(b, (float) Math.toDegrees(e.x), (float) Math.toDegrees(e.y), (float) Math.toDegrees(e.z));
    }

    public static Ragdoll of(LivingEntity p) {
        return ACTIVE.get(p.getId());
    }

    public static void stop(LivingEntity p) {
        ACTIVE.remove(p.getId());
    }

    /** Go limp from the pose last shown, carrying on at velocity v (blocks per second). */
    public static void start(LivingEntity p, Pose from, float bodyYaw, Vec3d v) {
        Ragdoll r = new Ragdoll();
        Vec3d pos = p.getPos();
        Vector3f[] m = joints(from == null ? new Pose() : from);
        for (int i = 0; i < N; i++) {
            Vec3d w = toWorld(m[i], pos, bodyYaw);
            r.x[i] = w.x;
            r.y[i] = w.y;
            r.z[i] = w.z;
        }
        // Keep everything just above whatever it's standing on.
        r.settleOut(p.getWorld());
        double h = 1 / 240.0; // one physics step: the body starts exactly as fast as you were falling
        // A little forward topple and spin so no two falls come out alike.
        double yaw = Math.toRadians(bodyYaw);
        double fx = -Math.sin(yaw), fz = Math.cos(yaw);
        double spin = (p.getRandom().nextDouble() - 0.5) * 0.8;
        for (int i = 0; i < N; i++) {
            double up = r.y[i] - pos.y;
            double vx = v.x + fx * up * 0.5 + fz * up * spin * 0.4, vz = v.z + fz * up * 0.5 - fx * up * spin * 0.4;
            r.px[i] = r.x[i] - vx * h;
            r.py[i] = r.y[i] - v.y * h;
            r.pz[i] = r.z[i] - vz * h;
        }
        for (int k = 0; k < LINKS.length; k++) r.rest[k] = r.dist(LINKS[k][0], LINKS[k][1]);
        for (int k = 0; k < SPANS.length; k++) r.span[k] = r.full(SPANS[k]) * 0.62;
        r.combat = nextCombat;
        nextCombat = false;
        ACTIVE.put(p.getId(), r);
        if (ACTIVE.size() > 64) ACTIVE.clear();
    }

    /** A limb's full length: shoulder to elbow to hand (or hip to knee to foot). */
    private double full(int[] span) {
        int a = span[0], c = span[1], b = a == RS ? RE : a == LS ? LE : a == RHIP ? RK : LK;
        return dist(a, b) + dist(b, c);
    }

    /** Pairs that aren't joined keep apart (no part of the body passes into another). */
    private static final boolean[][] JOINED = new boolean[N][N];

    static {
        for (int[] l : LINKS) JOINED[l[0]][l[1]] = JOINED[l[1]][l[0]] = true;
        for (int i = 0; i < N; i++) JOINED[i][i] = true;
    }

    private double dist(int a, int b) {
        return Math.sqrt((x[a] - x[b]) * (x[a] - x[b]) + (y[a] - y[b]) * (y[a] - y[b]) + (z[a] - z[b]) * (z[a] - z[b]));
    }

    /** True once it has got back up (done with). */
    boolean finished() {
        return getUp >= 1;
    }

    /** At rest and ready to get up (or out of time). */
    /** Seconds left stuck against a wall it slammed into (see step). */
    float stuck;

    /** Stuck where it is, as it is, for this long (a wall it was thrown into). */
    void stick(float secs) {
        stuck = secs;
    }

    /** Stuck as it is, driven a little way into what it hit (push: how far, which way). */
    void stick(float secs, Vec3d push) {
        stuck = secs;
        for (int i = 0; i < N; i++) {
            x[i] += push.x;
            y[i] += push.y;
            z[i] += push.z;
            px[i] = x[i];
            py[i] = y[i];
            pz[i] = z[i];
        }
    }

    boolean resting() {
        return getUp >= 0;
    }

    // ---- physics ----

    void step(World w, float dt) {
        age += dt;
        if (frozen) return; // a dead body that's come to rest: it lies exactly as it lies, for good
        if (getUp >= 0) {
            getUp = Math.min(1, getUp + dt / (quickUp ? 0.38f : combat ? 0.6f : GET_UP));
            return;
        }
        if (stuck > 0) {
            // Slammed into a wall and stuck there, the way it hit: held still, sliding slowly down it (its
            // own weight dragging it), until it comes off (or the floor stops it).
            stuck -= dt;
            double slide = 0.3 * dt;
            boolean floor = false;
            for (int i = 0; i < N; i++) {
                net.minecraft.util.math.BlockPos b = net.minecraft.util.math.BlockPos.ofFloored(x[i], y[i] - slide - RADIUS, z[i]);
                if (!w.getBlockState(b).getCollisionShape(w, b).isEmpty()) floor = true;
            }
            for (int i = 0; i < N; i++) {
                if (!floor) y[i] -= slide;
                px[i] = x[i];
                py[i] = y[i];
                pz[i] = z[i];
            }
            if (stuck <= 0) stuck = 0;
            return;
        }
        // Fixed steps (Verlet keeps speed as distance per step, so the step can't change size).
        acc = Math.min(acc + dt, 0.1f);
        int steps = (int) (acc * 240);
        if (steps == 0) return;
        acc -= steps / 240f;
        double h = 1 / 240.0;
        double moved = 0;
        // The same air drag a falling player has (0.98 a tick), so the body and the camera fall as one.
        double drag = Math.pow(0.98, 20 * h);
        // Knocked down: it doesn't sail. Across, the air slows it hard (a couple of body lengths at most).
        double across = combat ? drag * Math.exp(-1.4 * h) : drag;
        if (dead && spanFrom != null) {
            // the limbs fall out long: arms nearly straight, legs straight, over about half a second
            float f = Math.min(1, age / 0.5f);
            for (int k = 0; k < SPANS.length; k++) {
                double full = spanFrom[k] / 0.62, want = full * (k < 2 ? 0.9 : 0.97);
                span[k] = MathHelper.lerp(f, spanFrom[k], want);
            }
        }
        for (int s = 0; s < steps; s++) {
            // Dead: one body, one weight (until it's lying still, when the parts settle where they lie).
            if (dead && still < 0.25f) together(0.12);
            for (int i = 0; i < N; i++) {
                double vx = (x[i] - px[i]) * across, vy = (y[i] - py[i]) * drag, vz = (z[i] - pz[i]) * across;
                double sp = Math.sqrt(vx * vx + vy * vy + vz * vz), cap = 45 * h; // (never so fast a step goes through a wall)
                if (sp > cap) {
                    vx *= cap / sp;
                    vy *= cap / sp;
                    vz *= cap / sp;
                }
                px[i] = x[i];
                py[i] = y[i];
                pz[i] = z[i];
                x[i] += vx;
                y[i] += vy - GRAVITY * h * h;
                z[i] += vz;
                moved += Math.abs(vx) + Math.abs(vy) + Math.abs(vz);
            }
            for (int i = 0; i < N; i++) water(w, i, h);
            for (int it = 0; it < 4; it++) {
                for (int k = 0; k < LINKS.length; k++) keep(LINKS[k][0], LINKS[k][1], rest[k], false);
                for (int k = 0; k < SPANS.length; k++) keep(SPANS[k][0], SPANS[k][1], span[k], true);
                for (int a = 0; a < N; a++)
                    for (int b = a + 1; b < N; b++) if (!JOINED[a][b]) keep(a, b, 0.2, true);
                for (double[] c : CLEAR) keep((int) c[0], (int) c[1], c[2], true);
                volume();
                hinges();
            }
            for (int i = 0; i < N; i++) collide(w, i);
            if (pinR != null) hold(RH, pinR);
            if (pinL != null) hold(LH, pinL);
            if (pinHead != null) {
                hold(HEAD, pinHead);
                collide(w, HEAD); // held by the head, never through a wall
            }
        }
        crash(w);
        if (rollsOnLanding && !rolled && age > 0.08f && supported(w)) roll(h);
        double speed = moved / N / (steps * h);
        still = speed < 0.35 ? still + dt : 0;
        // In water the body floats up and lies there a while (about 3 s) before it comes round.
        boolean afloat = inWater();
        // Never up while it's still falling or flying: only lying on something (the floor, a roof it landed
        // on) counts as still, and the time limits only run once it's down on something (or after a long
        // while, whatever happened).
        boolean lying = afloat || supported(w);
        if (!lying) still = 0;
        if (dead && lying && still > 0.35f && age > 0.6f) {
            frozen = true;
            for (int i = 0; i < N; i++) {
                px[i] = x[i];
                py[i] = y[i];
                pz[i] = z[i];
            }
        }
        boolean settled = age > (combat ? 0.3f : MIN_TIME) && still > (combat ? 0.06 : 0.12);
        boolean longDown = age > (combat ? 1.4f : MAX_TIME);
        boolean ready = afloat ? wake && age > 1.0f : (lying && (settled || longDown)) || age > 12;
        if (comeRound || (!followsOwner && ready)) {
            getUp = 0;
            // Which way up it ended: chest towards the sky (on its back) or not.
            double ux = x[NECK] - x[PELVIS], uy = y[NECK] - y[PELVIS], uz = z[NECK] - z[PELVIS];
            double rx = x[RS] - x[LS], ry = y[RS] - y[LS], rz = z[RS] - z[LS];
            // Front = up x right (world, y up): pointing up means lying on the back.
            double fy = uz * rx - ux * rz;
            faceUp = fy > 0.25 * Math.sqrt(ux * ux + uy * uy + uz * uz) * Math.sqrt(rx * rx + ry * ry + rz * rz);
            // The way it gets up facing: face down it pushes up and stands facing where its head was;
            // on its back it sits up and faces down its legs.
            double dx, dz;
            if (faceUp) {
                dx = (x[RF] + x[LF]) / 2 - x[PELVIS];
                dz = (z[RF] + z[LF]) / 2 - z[PELVIS];
            } else {
                dx = ux;
                dz = uz;
            }
            if (dx * dx + dz * dz < 1e-4) {
                dx = rz; // fall back to square to the shoulders
                dz = -rx;
            }
            lieYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        }
    }

    /**
     * Knees only bend forward and elbows only bend back, like real ones: a joint that has been folded
     * the wrong way is mirrored across its limb's line (lengths stay the same, no speed is added).
     */
    private void hinges() {
        double ux = x[NECK] - x[PELVIS], uy = y[NECK] - y[PELVIS], uz = z[NECK] - z[PELVIS];
        double rx = x[RS] - x[LS] + x[RHIP] - x[LHIP], ry = y[RS] - y[LS] + y[RHIP] - y[LHIP], rz = z[RS] - z[LS] + z[RHIP] - z[LHIP];
        // Front = up x right.
        double fx = uy * rz - uz * ry, fy = uz * rx - ux * rz, fz = ux * ry - uy * rx;
        double fn = Math.sqrt(fx * fx + fy * fy + fz * fz);
        if (fn < 1e-6) return;
        fx /= fn;
        fy /= fn;
        fz /= fn;
        hinge(RHIP, RK, RF, fx, fy, fz, 1);
        hinge(LHIP, LK, LF, fx, fy, fz, 1);
        hinge(RS, RE, RH, fx, fy, fz, -1);
        hinge(LS, LE, LH, fx, fy, fz, -1);
    }

    /**
     * Dead: no one's holding the arms and legs bent any more, so they fall out long (over the first moments,
     * not in a snap), and the body flies, hits and bounces as one weight rather than a bag of loose parts.
     */
    /** As another game has this dead body: put there exactly and left lying (no more of its own physics). */
    void settleAs(short[] s, Vec3d pos) {
        match(s, pos, 1);
        frozen = true;
        for (int i = 0; i < N; i++) {
            px[i] = x[i];
            py[i] = y[i];
            pz[i] = z[i];
        }
    }

    boolean frozen() {
        return frozen;
    }

    void layOut() {
        dead = true;
        spanFrom = span.clone();
    }

    /** Pulls every point's speed part way to the speed it'd have if the body were one rigid thing (its
     *  centre's speed plus its spin): limbs ride with the body instead of flailing on their own. */
    private void together(double k) {
        double cx = 0, cy = 0, cz = 0, vx = 0, vy = 0, vz = 0;
        for (int i = 0; i < N; i++) {
            cx += x[i]; cy += y[i]; cz += z[i];
            vx += x[i] - px[i]; vy += y[i] - py[i]; vz += z[i] - pz[i];
        }
        cx /= N; cy /= N; cz /= N; vx /= N; vy /= N; vz /= N;
        double lx = 0, ly = 0, lz = 0, in = 0;
        for (int i = 0; i < N; i++) {
            double rx = x[i] - cx, ry = y[i] - cy, rz = z[i] - cz;
            double ux = x[i] - px[i] - vx, uy = y[i] - py[i] - vy, uz = z[i] - pz[i] - vz;
            lx += ry * uz - rz * uy;
            ly += rz * ux - rx * uz;
            lz += rx * uy - ry * ux;
            in += rx * rx + ry * ry + rz * rz;
        }
        if (in < 1e-6) return;
        double wx = lx / in, wy = ly / in, wz = lz / in;
        for (int i = 0; i < N; i++) {
            double rx = x[i] - cx, ry = y[i] - cy, rz = z[i] - cz;
            double tx = vx + wy * rz - wz * ry, ty = vy + wz * rx - wx * rz, tz = vz + wx * ry - wy * rx;
            double ux = x[i] - px[i], uy = y[i] - py[i], uz = z[i] - pz[i];
            ux += (tx - ux) * k; uy += (ty - uy) * k; uz += (tz - uz) * k;
            px[i] = x[i] - ux;
            py[i] = y[i] - uy;
            pz[i] = z[i] - uz;
        }
    }

    // ---- the body has volume ----

    /** Arm and leg pieces: {from, to}. */
    private static final int[][] SEGS = {{RS, RE}, {RE, RH}, {LS, LE}, {LE, LH}, {RHIP, RK}, {RK, RF}, {LHIP, LK}, {LK, LF}};
    private static final double PXM = 0.9375 / 16;

    /**
     * Solid parts: no arm or leg passes into the torso (an 8 x 12 x 4 pixel block, the limb's own thickness
     * around it), and no limb through another (two 4-pixel limbs can only lie side by side). A limb pushed
     * out of the torso is moved most of the way itself; the torso gives a little.
     */
    private void volume() {
        double ox = (x[NECK] + x[PELVIS]) / 2, oy = (y[NECK] + y[PELVIS]) / 2, oz = (z[NECK] + z[PELVIS]) / 2;
        double ux = x[NECK] - x[PELVIS], uy = y[NECK] - y[PELVIS], uz = z[NECK] - z[PELVIS];
        double ul = Math.sqrt(ux * ux + uy * uy + uz * uz);
        if (ul < 1e-4) return;
        ux /= ul; uy /= ul; uz /= ul;
        double rx = x[LS] - x[RS] + x[LHIP] - x[RHIP], ry = y[LS] - y[RS] + y[LHIP] - y[RHIP], rz = z[LS] - z[RS] + z[LHIP] - z[RHIP];
        double t = rx * ux + ry * uy + rz * uz;
        rx -= ux * t; ry -= uy * t; rz -= uz * t;
        double rl = Math.sqrt(rx * rx + ry * ry + rz * rz);
        if (rl < 1e-4) return;
        rx /= rl; ry /= rl; rz /= rl;
        double fx = uy * rz - uz * ry, fy = uz * rx - ux * rz, fz = ux * ry - uy * rx;
        double hu = ul / 2, hr = 4 * PXM + 1.6 * PXM, hf = 2 * PXM + 1.8 * PXM;
        double[] ax = {rx, ry, rz}, ay = {ux, uy, uz}, az = {fx, fy, fz};
        for (int[] sg : SEGS) {
            boolean rooted = sg[0] == RS || sg[0] == LS || sg[0] == RHIP || sg[0] == LHIP;
            // the end of the piece, and its middle (a forearm across the chest with both ends out still counts)
            for (int k = 0; k < 2; k++) {
                if (k == 1 && rooted) continue; // (the upper half starts at the torso's own corner)
                double px0 = k == 0 ? x[sg[1]] : (x[sg[0]] + x[sg[1]]) / 2, py0 = k == 0 ? y[sg[1]] : (y[sg[0]] + y[sg[1]]) / 2, pz0 = k == 0 ? z[sg[1]] : (z[sg[0]] + z[sg[1]]) / 2;
                double dx = px0 - ox, dy = py0 - oy, dz = pz0 - oz;
                double a = dx * rx + dy * ry + dz * rz, b = dx * ux + dy * uy + dz * uz, c = dx * fx + dy * fy + dz * fz;
                double pa = hr - Math.abs(a), pb = hu - Math.abs(b), pc = hf - Math.abs(c);
                if (pa <= 0 || pb <= 0 || pc <= 0) continue;
                // out the shortest way (never out past the neck or hips: those are where limbs join it)
                double[] dir;
                double depth;
                if (pa < pc) { dir = ax; depth = pa * Math.signum(a == 0 ? (sg[0] == RS || sg[0] == RE || sg[0] == RHIP || sg[0] == RK ? -1 : 1) : a); }
                else { dir = az; depth = pc * Math.signum(c == 0 ? 1 : c); }
                double mx = dir[0] * depth, my = dir[1] * depth, mz = dir[2] * depth;
                if (k == 0) shove(sg[1], mx * 0.85, my * 0.85, mz * 0.85);
                else {
                    shove(sg[0], mx * 0.85, my * 0.85, mz * 0.85);
                    shove(sg[1], mx * 0.85, my * 0.85, mz * 0.85);
                }
                for (int q : new int[] {NECK, PELVIS, RS, LS, RHIP, LHIP}) shove(q, -mx * 0.15 / 3, -my * 0.15 / 3, -mz * 0.15 / 3);
            }
        }
        // limb through limb
        for (int i = 0; i < SEGS.length; i++)
            for (int j = i + 1; j < SEGS.length; j++) {
                if (i / 2 == j / 2) continue; // same limb
                apart(SEGS[i][0], SEGS[i][1], SEGS[j][0], SEGS[j][1], 3.6 * PXM, SEGS[i][0] == RS || SEGS[i][0] == LS || SEGS[i][0] == RHIP || SEGS[i][0] == LHIP,
                    SEGS[j][0] == RS || SEGS[j][0] == LS || SEGS[j][0] == RHIP || SEGS[j][0] == LHIP);
            }
    }

    private void shove(int i, double dx, double dy, double dz) {
        x[i] += dx;
        y[i] += dy;
        z[i] += dz;
    }

    /** Two limb pieces (a-b, c-d) at least `min` apart at their closest; a rooted piece's root stays put. */
    private void apart(int a, int b, int c, int d, double min, boolean rootAB, boolean rootCD) {
        double d1x = x[b] - x[a], d1y = y[b] - y[a], d1z = z[b] - z[a];
        double d2x = x[d] - x[c], d2y = y[d] - y[c], d2z = z[d] - z[c];
        double rx = x[a] - x[c], ry = y[a] - y[c], rz = z[a] - z[c];
        double A = d1x * d1x + d1y * d1y + d1z * d1z, E = d2x * d2x + d2y * d2y + d2z * d2z, F = d2x * rx + d2y * ry + d2z * rz;
        if (A < 1e-8 || E < 1e-8) return;
        double C = d1x * rx + d1y * ry + d1z * rz, B = d1x * d2x + d1y * d2y + d1z * d2z;
        double den = A * E - B * B;
        double s = den > 1e-9 ? MathHelper.clamp((B * F - C * E) / den, 0, 1) : 0;
        double t = (B * s + F) / E;
        if (t < 0) { t = 0; s = MathHelper.clamp(-C / A, 0, 1); }
        else if (t > 1) { t = 1; s = MathHelper.clamp((B - C) / A, 0, 1); }
        double qx = x[a] + d1x * s - (x[c] + d2x * t), qy = y[a] + d1y * s - (y[c] + d2y * t), qz = z[a] + d1z * s - (z[c] + d2z * t);
        double dist = Math.sqrt(qx * qx + qy * qy + qz * qz);
        if (dist >= min) return;
        if (dist < 1e-5) { qx = 0; qy = 1; qz = 0; dist = 1; }
        double k = (min - (dist >= 1 ? 0 : dist)) / dist * 0.5;
        if (dist == 1 && qy == 1) k = min * 0.5;
        // each piece moves its share, split between its ends by where along it the contact is
        double wa = rootAB ? 0 : 1 - s, wb = s * (rootAB ? 1.6 : 1), wc = rootCD ? 0 : 1 - t, wd = t * (rootCD ? 1.6 : 1);
        shove(a, qx * k * wa, qy * k * wa, qz * k * wa);
        shove(b, qx * k * wb, qy * k * wb, qz * k * wb);
        shove(c, -qx * k * wc, -qy * k * wc, -qz * k * wc);
        shove(d, -qx * k * wd, -qy * k * wd, -qz * k * wd);
    }

    /**
     * A body that dies on its feet and goes down moving doesn't stop dead where it lands: it rolls over with
     * what it carried, once (the ground's grip turns its slide into a tumble), then lies.
     */
    private void roll(double h) {
        rolled = true;
        double cx = 0, cy = 0, cz = 0, vx = 0, vz = 0;
        for (int i = 0; i < N; i++) {
            cx += x[i]; cy += y[i]; cz += z[i];
            vx += (x[i] - px[i]) / h;
            vz += (z[i] - pz[i]) / h;
        }
        cx /= N; cy /= N; cz /= N; vx /= N; vz /= N;
        double sp = Math.sqrt(vx * vx + vz * vz);
        double dx, dz;
        if (sp > 0.4) { dx = vx / sp; dz = vz / sp; }
        else { // barely moving: it rolls off its own side (the way the shoulders are lower)
            double sx = x[LS] - x[RS], sz = z[LS] - z[RS], sl = Math.sqrt(sx * sx + sz * sz);
            if (sl < 1e-4) return;
            double side = y[LS] < y[RS] ? 1 : -1;
            dx = sx / sl * side; dz = sz / sl * side;
        }
        // Spin about the axis lying across the way it goes (up x dir), faster the faster it came in.
        double w = MathHelper.clamp(2.2 + sp * 0.9, 2.2, 6.5);
        double axx = dz, axz = -dx; // up x dir = (dz, 0, -dx)
        for (int i = 0; i < N; i++) {
            double ox = x[i] - cx, oy = y[i] - cy, oz = z[i] - cz;
            // w * (axis x r), axis = (axx, 0, axz)
            double rvx = (0 * oz - axz * oy), rvy = (axz * ox - axx * oz), rvz = (axx * oy - 0 * ox);
            double lift = 0.9; // a little up, so it goes over rather than ploughing in
            px[i] -= (rvx * w) * h;
            py[i] -= (rvy * w + lift) * h;
            pz[i] -= (rvz * w) * h;
        }
    }

    private void hinge(int a, int m, int b, double fx, double fy, double fz, double sign) {
        double lx = x[b] - x[a], ly = y[b] - y[a], lz = z[b] - z[a];
        double ll = lx * lx + ly * ly + lz * lz;
        if (ll < 1e-6) return;
        // The front, square to the limb's line.
        double t = (fx * lx + fy * ly + fz * lz) / ll;
        double nx = fx - lx * t, ny = fy - ly * t, nz = fz - lz * t;
        double nn = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (nn < 0.2) return; // limb points along the front: no clear "wrong way"
        nx /= nn;
        ny /= nn;
        nz /= nn;
        double off = (x[m] - x[a]) * nx + (y[m] - y[a]) * ny + (z[m] - z[a]) * nz;
        if (off * sign >= -0.01) return;
        double mx = -2 * off * nx, my = -2 * off * ny, mz = -2 * off * nz;
        x[m] += mx;
        y[m] += my;
        z[m] += mz;
        px[m] += mx;
        py[m] += my;
        pz[m] += mz;
    }

    /** How much each point floats against its weight (torso and head float, limbs about neutral). */
    private static final double[] FLOAT = new double[N];

    static {
        // A limp body floats all the way up and lies out on the surface: chest and head highest, arms
        // and thighs at the top too, only the hands and feet dipping a little under.
        java.util.Arrays.fill(FLOAT, 1.22);
        for (int i : new int[] {PELVIS, NECK, RS, LS, RHIP, LHIP}) FLOAT[i] = 1.4;
        FLOAT[HEAD] = 1.4;
        for (int i : new int[] {RH, LH}) FLOAT[i] = 1.14;
        for (int i : new int[] {RF, LF}) FLOAT[i] = 1.1;
    }

    /**
     * Water: a point going in fast smacks the surface (most of its speed gone, a splash); under the
     * surface the water drags it and holds it up, more the deeper it is, so the body floats.
     */
    private void water(World w, int i, double h) {
        BlockPos bp = BlockPos.ofFloored(x[i], y[i], z[i]);
        FluidState fs = w.getFluidState(bp);
        double depth = fs.isIn(FluidTags.WATER) ? bp.getY() + fs.getHeight(w, bp) - y[i] : -1;
        // Water above too: fully under, however near the top of its own block it is (else the body would
        // stall under every block's top instead of rising to the surface).
        if (depth > 0 && w.getFluidState(bp.up()).isIn(FluidTags.WATER)) depth = 1;
        boolean in = depth > 0;
        if (in) {
            double vx = x[i] - px[i], vy = y[i] - py[i], vz = z[i] - pz[i];
            if (!wet[i]) {
                double sp = Math.sqrt(vx * vx + vy * vy + vz * vz) / h;
                if (sp > 3) {
                    // The smack: the water doesn't get out of the way.
                    vx *= 0.45;
                    vy *= 0.3;
                    vz *= 0.45;
                    splash(w, x[i], bp.getY() + fs.getHeight(w, bp), z[i], sp);
                }
            }
            double keep = Math.exp(-3.5 * h);
            vx *= keep;
            vy *= Math.exp(-5.5 * h); // water resists going up and down most: a gentle drift to the top
            vz *= keep;
            vy += GRAVITY * FLOAT[i] * Math.min(1, depth / 0.2) * h * h; // full lift a little under the top: it rides at the surface
            px[i] = x[i] - vx;
            py[i] = y[i] - vy;
            pz[i] = z[i] - vz;
        }
        wet[i] = in;
    }

    private void splash(World w, double sx, double sy, double sz, double speed) {
        int n = (int) Math.min(24, 4 + speed * 1.2);
        for (int k = 0; k < n; k++) {
            double a = w.random.nextDouble() * Math.PI * 2, r = w.random.nextDouble() * 0.4;
            w.addParticle(ParticleTypes.SPLASH, sx + Math.cos(a) * r, sy, sz + Math.sin(a) * r, Math.cos(a) * 0.1, 0.2 + speed * 0.01, Math.sin(a) * 0.1);
            if (k % 3 == 0) w.addParticle(ParticleTypes.BUBBLE, sx, sy - 0.2, sz, 0, -0.05, 0);
        }
        if (lastSplash < 0 || age - lastSplash > 0.3f) {
            lastSplash = age;
            w.playSound(sx, sy, sz, speed > 10 ? SoundEvents.ENTITY_PLAYER_SPLASH_HIGH_SPEED : SoundEvents.ENTITY_PLAYER_SPLASH,
                SoundCategory.PLAYERS, (float) Math.min(1, 0.3 + speed * 0.05), 0.9f + w.random.nextFloat() * 0.2f, false);
        }
    }

    /** Is the body in water (any of its torso)? */
    boolean inWater() {
        return wet[PELVIS] || wet[NECK];
    }

    /**
     * Hit while limp (or getting up): the force goes into the body (velocity in blocks a tick, a little
     * more into the upper body) and it's sent flying again; any getting up starts over.
     */
    public void impulse(Vec3d v) {
        if (v.length() > 0.3) stuck = 0; // a real knock tears it off the wall it was stuck to
        double k = 20 / 240.0; // blocks a tick to distance a physics step
        for (int i = 0; i < N; i++) {
            double s = i == HEAD || i == NECK || i == RS || i == LS ? 1.15 : i == RF || i == LF ? 0.8 : 1;
            px[i] -= v.x * k * s;
            py[i] -= v.y * k * s;
            pz[i] -= v.z * k * s;
        }
        still = 0;
        age = Math.min(age, 0.3f);
        getUp = -1;
        pinR = pinL = null;
    }

    /** This body's points relative to pos, as shorts in 1/256 blocks (to send). */
    short[] pack(Vec3d pos) {
        short[] s = new short[N * 3 + 1];
        s[N * 3] = (short) (getUp < 0 ? -1 : Math.round(getUp * 1000)); // getting up yet (and how far)
        for (int i = 0; i < N; i++) {
            s[i * 3] = (short) Math.max(-32000, Math.min(32000, Math.round((x[i] - pos.x) * 256)));
            s[i * 3 + 1] = (short) Math.max(-32000, Math.min(32000, Math.round((y[i] - pos.y) * 256)));
            s[i * 3 + 2] = (short) Math.max(-32000, Math.min(32000, Math.round((z[i] - pos.z) * 256)));
        }
        return s;
    }

    /**
     * Someone else's body: pull every point towards where their own game has it (relative to pos), a
     * share k of the way, without adding speed (so it settles into the same pose: on its back or its
     * front, limbs where they are).
     */
    void match(short[] s, Vec3d pos, float k) {
        if (s == null || s.length < N * 3) return;
        for (int i = 0; i < N; i++) {
            double tx = pos.x + s[i * 3] / 256.0, ty = pos.y + s[i * 3 + 1] / 256.0, tz = pos.z + s[i * 3 + 2] / 256.0;
            double dx = (tx - x[i]) * k, dy = (ty - y[i]) * k, dz = (tz - z[i]) * k;
            x[i] += dx;
            px[i] += dx;
            y[i] += dy;
            py[i] += dy;
            z[i] += dz;
            pz[i] += dz;
        }
    }

    /** The last points heard for someone else's body, and when. */
    private static final java.util.Map<Integer, short[]> HEARD = new java.util.HashMap<>();
    private static final java.util.Map<Integer, Long> HEARD_AT = new java.util.HashMap<>();
    private static int sendTicks;

    static void heard(int entity, short[] points) {
        HEARD.put(entity, points);
        HEARD_AT.put(entity, System.nanoTime());
        if (HEARD.size() > 64) {
            HEARD.clear();
            HEARD_AT.clear();
        }
    }

    /** Their game's latest points for this body, if heard in the last half second. */
    static short[] heardFor(int entity) {
        Long at = HEARD_AT.get(entity);
        return at != null && System.nanoTime() - at < 500_000_000L ? HEARD.get(entity) : null;
    }

    /** Every other tick while you're limp: send where your body's points are, for everyone else. */
    static void syncOut(net.minecraft.client.network.ClientPlayerEntity p) {
        Ragdoll r = of(p);
        if (r == null || ++sendTicks < 2) return;
        sendTicks = 0;
        if (net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.canSend(net.pglol.kata.KataNet.Rag.ID))
            net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.send(new net.pglol.kata.KataNet.Rag(r.pack(p.getPos())));
    }

    /** Move the whole body by d (blocks) without changing how it's moving: carried along. */
    public void carry(Vec3d d) {
        for (int i = 0; i < N; i++) {
            x[i] += d.x;
            px[i] += d.x;
            y[i] += d.y;
            py[i] += d.y;
            z[i] += d.z;
            pz[i] += d.z;
        }
    }

    /**
     * Someone else's limp body, seen from here: it goes where their player really is (their own game runs
     * the fall and moves them; this one only flops the limbs). Carried by however far they moved since
     * last frame, then any drift pulled back: across always, up and down only when well off (lying on the
     * ground the pelvis is lower than in flight).
     */
    public void follow(Vec3d at, Vec3d was, float dt) {
        Vec3d want = at.add(0, 0.7, 0), pel = pelvis();
        if (was == null || pel.distanceTo(want) > 4) {
            carry(want.subtract(pel));
            return;
        }
        carry(at.subtract(was));
        Vec3d err = want.subtract(pelvis());
        double k = Math.min(1, dt * 6);
        double ey = Math.abs(err.y) > 1 ? (err.y - Math.signum(err.y)) * k : 0;
        carry(new Vec3d(err.x * k, ey, err.z * k));
    }

    /** Held by the head at this point (null: let go). While held it stays down, however still it lies. */
    public void headAt(Vec3d at) {
        pinHead = at;
        if (at != null) {
            still = 0;
            age = Math.min(age, 0.3f);
            getUp = -1;
            comeRound = false;
            quickUp = false;
        }
    }

    /** Catch the ledge: the hands are held at these points, the body hangs and swings from them. */
    public void pin(Vec3d right, Vec3d left) {
        pinR = right;
        pinL = left;
    }

    public boolean pinned() {
        return pinR != null || pinL != null;
    }

    private void hold(int i, Vec3d at) {
        x[i] = px[i] = at.x;
        y[i] = py[i] = at.y;
        z[i] = pz[i] = at.z;
    }

    /** Hold points a and b at length len (only pushing apart when min). */
    private void keep(int a, int b, double len, boolean min) {
        double dx = x[b] - x[a], dy = y[b] - y[a], dz = z[b] - z[a];
        double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (d < 1e-6 || (min && d >= len)) return;
        double k = (d - len) / d * 0.5;
        x[a] += dx * k;
        y[a] += dy * k;
        z[a] += dz * k;
        x[b] -= dx * k;
        y[b] -= dy * k;
        z[b] -= dz * k;
    }

    /** Push a point out of any block it's in, the shortest way; it loses most of its speed along that
     *  surface (friction) and all of it into it. */
    private void collide(World w, int i) {
        BlockPos.Mutable bp = new BlockPos.Mutable();
        for (int bx = MathHelper.floor(x[i] - RADIUS); bx <= MathHelper.floor(x[i] + RADIUS); bx++) {
            for (int by = MathHelper.floor(y[i] - RADIUS); by <= MathHelper.floor(y[i] + RADIUS); by++) {
                for (int bz = MathHelper.floor(z[i] - RADIUS); bz <= MathHelper.floor(z[i] + RADIUS); bz++) {
                    bp.set(bx, by, bz);
                    BlockState st = w.getBlockState(bp);
                    if (st.isAir()) continue;
                    VoxelShape shape = st.getCollisionShape(w, bp);
                    if (shape.isEmpty()) continue;
                    List<Box> boxes = shape.getBoundingBoxes();
                    hitState = st;
                    for (Box b0 : boxes) push(i, b0.offset(bx, by, bz).expand(RADIUS));
                }
            }
        }
    }

    /** The hardest the body went into anything this frame (m/s), where, and what it hit. */
    private double bump;
    private Vec3d bumpAt;
    private BlockState hitState, bumpState;
    private float lastCrash = -1;

    /** Crashing into a wall or the floor hard: it's felt (dust off the surface, the thud of the body). */
    private void crash(World w) {
        // (a dead body's settling never thuds: only the real impacts of its fall)
        if (bump > 6.5 && bumpAt != null && bumpState != null && age - lastCrash > 0.22f && !(dead && age > 2.5f)) {
            lastCrash = age;
            float k = (float) Math.min(1, (bump - 6.5) / 8);
            var fx = new net.minecraft.particle.BlockStateParticleEffect(net.minecraft.particle.ParticleTypes.BLOCK, bumpState);
            for (int n = 0; n < 8 + (int) (14 * k); n++)
                w.addParticle(fx, bumpAt.x + (Math.random() - 0.5) * 0.5, bumpAt.y + (Math.random() - 0.5) * 0.5, bumpAt.z + (Math.random() - 0.5) * 0.5, (Math.random() - 0.5) * 0.3, Math.random() * 0.25, (Math.random() - 0.5) * 0.3);
            for (int n = 0; n < 3 + (int) (4 * k); n++)
                w.addParticle(net.minecraft.particle.ParticleTypes.POOF, bumpAt.x, bumpAt.y, bumpAt.z, (Math.random() - 0.5) * 0.08, 0.03, (Math.random() - 0.5) * 0.08);
            if (w instanceof net.minecraft.client.world.ClientWorld cw) {
                cw.playSound(bumpAt.x, bumpAt.y, bumpAt.z, bumpState.getSoundGroup().getHitSound(), net.minecraft.sound.SoundCategory.PLAYERS, 0.8f + 0.4f * k, 0.7f, false);
                cw.playSound(bumpAt.x, bumpAt.y, bumpAt.z, net.minecraft.sound.SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK, net.minecraft.sound.SoundCategory.PLAYERS, 0.5f + 0.5f * k, 0.55f, false);
            }
        }
        bump = 0;
    }

    private boolean push(int i, Box b) {
        if (!b.contains(x[i], y[i], z[i])) return false;
        // Out through the face it came in by (where it was last step), else the nearest face.
        int best = -1;
        if (py[i] >= b.maxY - 1e-4) best = 3;
        else if (py[i] <= b.minY + 1e-4) best = 2;
        else if (px[i] <= b.minX + 1e-4) best = 0;
        else if (px[i] >= b.maxX - 1e-4) best = 1;
        else if (pz[i] <= b.minZ + 1e-4) best = 4;
        else if (pz[i] >= b.maxZ - 1e-4) best = 5;
        if (best < 0) {
            double[] d = {x[i] - b.minX, b.maxX - x[i], y[i] - b.minY, b.maxY - y[i], z[i] - b.minZ, b.maxZ - z[i]};
            best = 3;
            for (int k = 0; k < 6; k++) if (d[k] < d[best]) best = k;
        }
        // Hard hits rebound some of the speed going into the surface (a body bounces and, struck on one
        // side only, flips over what it hit); soft contacts give it all up so the body settles. Sliding
        // along the surface, friction takes speed in proportion to how hard the point presses into it
        // (real friction): a hand brushing a wall slides freely, a body lying on the ground stops.
        int axis = best / 2;
        double face = switch (best) { case 0 -> b.minX; case 1 -> b.maxX; case 2 -> b.minY; case 3 -> b.maxY; case 4 -> b.minZ; default -> b.maxZ; };
        double[] pos = {x[i], y[i], z[i]};
        double[] v = {x[i] - px[i], y[i] - py[i], z[i] - pz[i]};
        double vn = v[axis];
        boolean inward = best % 2 == 0 ? vn > 0 : vn < 0;
        double into = inward ? Math.abs(vn) : 0;
        if (into * 240 > bump) {
            bump = into * 240;
            bumpAt = new Vec3d(x[i], y[i], z[i]);
            bumpState = hitState;
        }
        pos[axis] = face;
        int a1 = (axis + 1) % 3, a2 = (axis + 2) % 3;
        double vt = Math.sqrt(v[a1] * v[a1] + v[a2] * v[a2]);
        double keepT = vt > 1e-9 ? Math.max(0, 1 - MU * into / vt) : 0;
        v[a1] *= keepT;
        v[a2] *= keepT;
        v[axis] = inward ? -(dead ? deadBounce(vn) : rebound(vn)) : v[axis];
        x[i] = pos[0];
        y[i] = pos[1];
        z[i] = pos[2];
        px[i] = pos[0] - v[0];
        py[i] = pos[1] - v[1];
        pz[i] = pos[2] - v[2];
        return true;
    }

    /**
     * What comes back out of a hit going in at v (distance a step): above about 4 m/s, a third of it
     * (a little more the harder the hit, up to 45 %); below that nothing. Returned as the
     * speed into the surface times the share that comes back out.
     */
    /** A dead weight hitting the floor: it comes back up off it (less each time), the whole body with it. */
    private static double deadBounce(double v) {
        double s = Math.abs(v) * 240;
        if (s < 2.2) return 0;
        return v * Math.min(0.42, 0.22 + (s - 2.2) * 0.03);
    }

    private static double rebound(double v) {
        double s = Math.abs(v) * 240; // m/s
        if (s < 4) return 0;
        double e = Math.min(0.45, 0.3 + (s - 4) * 0.012);
        return v * e;
    }

    private void settleOut(World w) {
        for (int i = 0; i < N; i++) {
            px[i] = x[i];
            py[i] = y[i];
            pz[i] = z[i];
            collide(w, i);
        }
    }

    /** Where the pelvis lies now (for standing the player up there). */
    /** Sunk into the ground by d (a body fading away): no physics, just down. */
    void sink(double d) {
        for (int i = 0; i < N; i++) {
            y[i] -= d;
            py[i] -= d;
        }
    }

    /** Every point of the body in the world, between the last physics step and this one. */
    Vec3d[] points(float td) {
        Vec3d[] w = new Vec3d[N];
        for (int i = 0; i < N; i++) w[i] = new Vec3d(x[i], y[i], z[i]);
        return w;
    }

        /** Lying on the ground, it doesn't slide on: its speed across bled off (f kept of it). */
    void damp(float f) {
        for (int i = 0; i < N; i++) {
            px[i] = x[i] - (x[i] - px[i]) * f;
            pz[i] = z[i] - (z[i] - pz[i]) * f;
        }
    }

    /** Lying on something: the pelvis, the chest or both feet just above solid ground. */
    boolean supported(World w) {
        // (A point counts only in the open with ground just under it: pressed into a wall it's stuck to, or
        // sliding down one, the wall under it is no floor, and a body pinned mid-air never gets up there.)
        if (stuck > 0) return false;
        int on = 0;
        for (int i : new int[] {PELVIS, NECK, RF, LF, HEAD}) {
            net.minecraft.util.math.BlockPos at = net.minecraft.util.math.BlockPos.ofFloored(x[i], y[i], z[i]);
            if (!w.getBlockState(at).getCollisionShape(w, at).isEmpty()) continue; // in something: not lying on it
            net.minecraft.util.math.BlockPos b = net.minecraft.util.math.BlockPos.ofFloored(x[i], y[i] - RADIUS - 0.12, z[i]);
            if (!w.getBlockState(b).getCollisionShape(w, b).isEmpty()) on++;
        }
        // And not falling any more (its pelvis barely moving down).
        return on >= 2 && py[PELVIS] - y[PELVIS] < 0.02;
    }

        Vec3d pelvis() {
        return new Vec3d(x[PELVIS], y[PELVIS], z[PELVIS]);
    }

    // ---- the rig from the points ----

    /** The pose for these points, for a player at pos facing bodyYaw. */
    Pose pose(LivingEntity p, Vec3d pos, float bodyYaw, float td) {
        Vector3f[] m = new Vector3f[N];
        for (int i = 0; i < N; i++) m[i] = Animator.toModel(new Vec3d(x[i], y[i], z[i]), pos, bodyYaw);
        Pose out = new Pose();
        out.gait = true;
        // Torso: up from pelvis to neck, right from left shoulder to right (the model's right is -x).
        Vector3f up = new Vector3f(m[NECK]).sub(m[PELVIS]).normalize();
        Vector3f right = new Vector3f(m[RS]).sub(m[LS]);
        right.sub(new Vector3f(up).mul(right.dot(up))).normalize();
        Vector3f c0 = new Vector3f(right).negate(), c1 = new Vector3f(up).negate();
        Vector3f c2 = new Vector3f(c0).cross(c1);
        Vector3f e = new Matrix3f(c0, c1, c2).getEulerAnglesZYX(new Vector3f());
        if (!Float.isFinite(e.x) || !Float.isFinite(e.y) || !Float.isFinite(e.z)) return out;
        out.set(Bone.ROOT, (float) Math.toDegrees(e.x), (float) Math.toDegrees(e.y), (float) Math.toDegrees(e.z));
        Quaternionf q = new Quaternionf().rotationZYX(e.z, e.y, e.x);
        Vector3f feet = new Vector3f(0, Rig.FEET_Y, 0), hipRest = new Vector3f(0, 12, 0);
        Vector3f turned = q.transform(new Vector3f(hipRest).sub(feet)).add(feet);
        Vector3f off = new Vector3f(m[PELVIS]).sub(turned);
        out.offset[0] = off.x;
        out.offset[1] = off.y;
        out.offset[2] = off.z;
        // The head turns with the body (Minecraft's own look is taken back out).
        float look = MathHelper.lerp(td, p.prevPitch, p.getPitch());
        float headYaw = MathHelper.wrapDegrees(MathHelper.lerpAngleDegrees(td, p.prevHeadYaw, p.headYaw) - bodyYaw);
        out.set(Bone.HEAD, (float) Math.toDegrees(e.x) - look, (float) Math.toDegrees(e.y) - headYaw, (float) Math.toDegrees(e.z));
        // Limbs reach for their hands and feet.
        Matrix4f inv = Animator.armFrame(out).invert();
        Animator.reach(out, Bone.RIGHT_ARM, Bone.RIGHT_FOREARM, new Vector3f(-5, 2, 0), m[RH], inv, 1);
        Animator.reach(out, Bone.LEFT_ARM, Bone.LEFT_FOREARM, new Vector3f(5, 2, 0), m[LH], inv, 1);
        Matrix4f invRoot = rootFrame(out).invert();
        Animator.stride(out, Bone.RIGHT_LEG, Bone.RIGHT_SHIN, new Vector3f(-1.9f, 12, 0), m[RF], invRoot);
        Animator.stride(out, Bone.LEFT_LEG, Bone.LEFT_SHIN, new Vector3f(1.9f, 12, 0), m[LF], invRoot);
        return out;
    }

    /** The legs' parent frame: the body's offset and lean about the feet (no chest bend), in pixels. */
    static Matrix4f rootFrame(Pose p) {
        return new Matrix4f().translate(p.offset[0], p.offset[1], p.offset[2])
            .translate(0, Rig.FEET_Y, 0)
            .rotate(new Quaternionf().rotationZYX(p.rad(Bone.ROOT, Pose.ROLL), p.rad(Bone.ROOT, Pose.YAW), p.rad(Bone.ROOT, Pose.PITCH)))
            .translate(0, -Rig.FEET_Y, 0);
    }

    /** Joint positions for a pose, in model pixels. */
    /**
     * Getting up never goes into the ground: if any part of the pose would be below the ground the
     * player stands on, the whole body is lifted just clear of it.
     */
    static void keepAbove(Pose pose, Vec3d pos, float bodyYaw, double ground) {
        double low = Double.MAX_VALUE;
        for (Vector3f m : joints(pose)) low = Math.min(low, toWorld(m, pos, bodyYaw).y);
        double sink = ground - (low - RADIUS);
        if (sink > 0) pose.offset[1] -= (float) (sink * 16 / 0.9375);
    }

    static Vector3f[] joints(Pose pose) {
        Vector3f[] m = new Vector3f[N];
        Matrix4f root = rootFrame(pose);
        Matrix4f chest = Animator.armFrame(pose);
        m[PELVIS] = root.transformPosition(new Vector3f(0, 12, 0));
        m[NECK] = chest.transformPosition(new Vector3f(0, 0, 0));
        m[HEAD] = chest.transformPosition(new Vector3f(0, -4.5f, 0));
        arm(m, chest, pose, Bone.RIGHT_ARM, Bone.RIGHT_FOREARM, new Vector3f(-5, 2, 0), RS, RE, RH);
        arm(m, chest, pose, Bone.LEFT_ARM, Bone.LEFT_FOREARM, new Vector3f(5, 2, 0), LS, LE, LH);
        leg(m, root, pose, Bone.RIGHT_LEG, Bone.RIGHT_SHIN, new Vector3f(-1.9f, 12, 0), RHIP, RK, RF);
        leg(m, root, pose, Bone.LEFT_LEG, Bone.LEFT_SHIN, new Vector3f(1.9f, 12, 0), LHIP, LK, LF);
        return m;
    }

    private static void arm(Vector3f[] m, Matrix4f frame, Pose p, Bone upper, Bone lower, Vector3f s, int a, int b, int c) {
        Quaternionf r = new Quaternionf().rotationZYX(p.rad(upper, Pose.ROLL), p.rad(upper, Pose.YAW), p.rad(upper, Pose.PITCH));
        float bend = p.rad(lower, Pose.PITCH);
        Vector3f elbow = r.transform(new Vector3f(0, 4, 0)).add(s);
        Vector3f hand = r.transform(new Vector3f(0, 4 + 6.5f * MathHelper.cos(bend), -6.5f * MathHelper.sin(bend))).add(s);
        m[a] = frame.transformPosition(new Vector3f(s));
        m[b] = frame.transformPosition(elbow);
        m[c] = frame.transformPosition(hand);
    }

    private static void leg(Vector3f[] m, Matrix4f frame, Pose p, Bone upper, Bone lower, Vector3f s, int a, int b, int c) {
        Quaternionf r = new Quaternionf().rotationZYX(p.rad(upper, Pose.ROLL), p.rad(upper, Pose.YAW), p.rad(upper, Pose.PITCH));
        float bend = p.rad(lower, Pose.PITCH);
        Vector3f knee = r.transform(new Vector3f(0, 6, 0)).add(s);
        Vector3f foot = r.transform(new Vector3f(0, 6 + 6 * MathHelper.cos(bend), 6 * MathHelper.sin(bend))).add(s);
        m[a] = frame.transformPosition(new Vector3f(s));
        m[b] = frame.transformPosition(knee);
        m[c] = frame.transformPosition(foot);
    }

    /** Model pixels to the world, for a player at pos facing bodyYaw (the renderer's own transform). */
    static Vec3d toWorld(Vector3f m, Vec3d pos, float bodyYaw) {
        Vector3f v = new Vector3f(m).div(16);
        v.y -= 1.501f;
        v.mul(0.9375f);
        v.x = -v.x;
        v.y = -v.y;
        new Quaternionf().rotationY((float) Math.toRadians(180 - bodyYaw)).transform(v);
        return new Vec3d(pos.x + v.x, pos.y + v.y, pos.z + v.z);
    }
}
