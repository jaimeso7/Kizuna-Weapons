package net.pglol.kata.client;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.Fighting;
import net.pglol.kata.Fighting.Path;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;

/**
 * The body's own weight, over whatever animates it (the walk, a strike, a chain, a dodge, a grapple):
 * the second-to-last layer, before {@link Fluid#settle}.
 *
 * Every bone carries a small offset from the pose it's given, with a speed, pulled back by a spring tuned
 * to that part: the hips heavy and quiet, the chest a little looser, the head loose on the neck, the
 * arms hanging free off the shoulders. Nothing here decides a shape; it only gives the shapes mass:
 *  - The body's own movement drives it: speeding up leaves the chest behind, stopping throws it on,
 *    a turn leaves it facing where it was, a landing drops the head and the arms.
 *  - Blows drive it: where a hit lands, the part it lands on is knocked the way the blow went, at once
 *    (the frame it touches), and the knock runs on down the body (the chest snaps the head after it and
 *    drags the arms).
 *  - Contact drives it: a fist or foot that lands is stopped by the mass it met (it rebounds); a guard
 *    that takes a strike gives under it and pushes back.
 * Each part passes some of its swing on to the parts hanging off it, so motion runs down the body a beat
 * at a time instead of all of it moving at once.
 */
public final class Physique {
    private Physique() {}

    private static final Bone[] BONES = Bone.values();
    private static final int N = BONES.length;
    /** Each part's spring (natural frequency, radians a second) and damping (1: settles with no swing past). */
    private static final float[] OMEGA = new float[N], ZETA = new float[N];
    /** The part it hangs off, and how much of that part's swing it's left behind by. */
    private static final Bone[] PARENT = new Bone[N];
    private static final float[] CARRY = new float[N];
    /** The furthest it gives (degrees), so nothing folds the wrong way however hard it's hit. */
    private static final float[] LIMIT = new float[N];

    static {
        tune(Bone.ROOT, 3.0f, 0.62f, null, 0, 14);
        tune(Bone.CHEST, 3.4f, 0.42f, Bone.ROOT, 0.45f, 26);
        tune(Bone.HEAD, 4.2f, 0.36f, Bone.CHEST, 0.85f, 40);
        tune(Bone.RIGHT_ARM, 2.7f, 0.34f, Bone.CHEST, 0.7f, 40);
        tune(Bone.LEFT_ARM, 2.7f, 0.34f, Bone.CHEST, 0.7f, 40);
        tune(Bone.RIGHT_FOREARM, 3.4f, 0.4f, Bone.RIGHT_ARM, 0.55f, 32);
        tune(Bone.LEFT_FOREARM, 3.4f, 0.4f, Bone.LEFT_ARM, 0.55f, 32);
        tune(Bone.RIGHT_LEG, 4.6f, 0.62f, Bone.ROOT, 0.25f, 22);
        tune(Bone.LEFT_LEG, 4.6f, 0.62f, Bone.ROOT, 0.25f, 22);
        tune(Bone.RIGHT_SHIN, 5.0f, 0.55f, Bone.RIGHT_LEG, 0.4f, 28);
        tune(Bone.LEFT_SHIN, 5.0f, 0.55f, Bone.LEFT_LEG, 0.4f, 28);
    }

    private static void tune(Bone b, float hz, float zeta, Bone parent, float carry, float limit) {
        OMEGA[b.ordinal()] = (float) (2 * Math.PI * hz);
        ZETA[b.ordinal()] = zeta;
        PARENT[b.ordinal()] = parent;
        CARRY[b.ordinal()] = carry;
        LIMIT[b.ordinal()] = limit;
    }

    /** The whole body's shift (model pixels): its own spring, a little heavier than the hips' tilt. */
    private static final float MOVE_OMEGA = (float) (2 * Math.PI * 3.2), MOVE_ZETA = 0.6f, MOVE_LIMIT = 3.5f;

    private static final class Body {
        final float[][] ang = new float[N][3], vel = new float[N][3];
        final float[] move = new float[3], moveV = new float[3];
        // Where the body's going (blocks a second, flat: forward, sideways; and up), smoothed, and how fast that's changing.
        float vF, vS, vU, aF, aS, aU, turn, aTurn, lastYaw = Float.NaN;
        double lx, ly, lz;
        long at;
        boolean seen;
    }

    private static final Map<Integer, Body> BODIES = new HashMap<>();

    private static Body of(int id) {
        Body b = BODIES.get(id);
        if (b == null) {
            if (BODIES.size() > 256) BODIES.clear();
            BODIES.put(id, b = new Body());
        }
        return b;
    }

    // ---- blows, blocks and contact ----

    /** A knock to one part, as the most it'll swing (degrees) on its own spring before coming back. */
    private static void kick(Body s, Bone b, int axis, float peak) {
        int i = b.ordinal();
        // A spring set going from rest by a speed v reaches about v / omega * 0.62 (at this damping).
        s.vel[i][axis] += peak * OMEGA[i] * 1.6f;
    }

    private static void shove(Body s, int axis, float peak) {
        s.moveV[axis] += peak * MOVE_OMEGA * 1.6f;
    }

    /** For addons: knock a part of a body by about this much (degrees). */
    public static void knock(int id, Bone b, int axis, float peak) {
        kick(of(id), b, MathHelper.clamp(axis, 0, 2), peak);
    }

    /** For addons: shove the whole body (model pixels). */
    public static void shove(int id, float x, float y, float z) {
        Body s = of(id);
        shove(s, 0, x);
        shove(s, 1, y);
        shove(s, 2, z);
    }

    /** How hard a blow is, for the body it lands on (a light 1, a well-held heavy about 2). */
    private static float force(boolean heavy, float power) {
        return heavy ? 1.3f + 0.7f * power : 1;
    }

    /**
     * A strike lands on a body, now: the part it met knocked the way the blow went, the rest following.
     * side: +1 if it came in on their right, -1 their left.
     */
    public static void struck(int id, Fighting.Part part, Path path, float side, boolean heavy, float power) {
        Body s = of(id);
        float f = force(heavy, power);
        switch (part) {
            case HEAD -> {
                if (path == Path.UPPER) {
                    kick(s, Bone.HEAD, Pose.PITCH, -26 * f);
                    kick(s, Bone.CHEST, Pose.PITCH, -9 * f);
                    shove(s, 1, -0.6f * f);
                } else if (path == Path.STRAIGHT || path == Path.PALM || path == Path.SUPERMAN || path == Path.OVERHAND || path == Path.KNEE || path == Path.FRONT_KICK) {
                    kick(s, Bone.HEAD, Pose.PITCH, -20 * f);
                    kick(s, Bone.CHEST, Pose.PITCH, -7 * f);
                    shove(s, 2, 1.4f * f);
                } else {
                    // A hook or a round kick: the head snapped round the way it was going, the shoulders after it.
                    kick(s, Bone.HEAD, Pose.YAW, -28 * side * f);
                    kick(s, Bone.HEAD, Pose.ROLL, 12 * side * f);
                    kick(s, Bone.CHEST, Pose.YAW, -9 * side * f);
                    kick(s, Bone.ROOT, Pose.ROLL, 3 * side * f);
                    shove(s, 0, 0.8f * side * f);
                }
                // The arms fly loose a moment.
                kick(s, Bone.RIGHT_ARM, Pose.ROLL, 8 * f);
                kick(s, Bone.LEFT_ARM, Pose.ROLL, -8 * f);
            }
            case TORSO -> {
                // Folded round it: the chest in over the blow, the head dropping after, the hips shoved back.
                kick(s, Bone.CHEST, Pose.PITCH, 16 * f);
                kick(s, Bone.CHEST, Pose.YAW, -7 * side * f);
                kick(s, Bone.HEAD, Pose.PITCH, 10 * f);
                kick(s, Bone.ROOT, Pose.PITCH, -4 * f);
                kick(s, Bone.RIGHT_FOREARM, Pose.PITCH, 14 * f);
                kick(s, Bone.LEFT_FOREARM, Pose.PITCH, 14 * f);
                kick(s, Bone.RIGHT_ARM, Pose.PITCH, -8 * f);
                kick(s, Bone.LEFT_ARM, Pose.PITCH, -8 * f);
                shove(s, 2, 1.6f * f);
                shove(s, 1, 0.5f * f);
            }
            case LEG -> {
                Bone leg = side > 0 ? Bone.RIGHT_LEG : Bone.LEFT_LEG, shin = side > 0 ? Bone.RIGHT_SHIN : Bone.LEFT_SHIN;
                kick(s, leg, Pose.PITCH, 10 * f);
                kick(s, shin, Pose.PITCH, 22 * f);
                kick(s, Bone.ROOT, Pose.ROLL, 4 * side * f);
                kick(s, Bone.CHEST, Pose.ROLL, 7 * side * f);
                kick(s, Bone.RIGHT_ARM, Pose.ROLL, 6 * f);
                kick(s, Bone.LEFT_ARM, Pose.ROLL, -6 * f);
                shove(s, 1, 1.2f * f);
            }
            default -> {
                Bone arm = side > 0 ? Bone.RIGHT_ARM : Bone.LEFT_ARM, fore = side > 0 ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM;
                kick(s, arm, Pose.PITCH, 16 * f);
                kick(s, fore, Pose.PITCH, 12 * f);
                kick(s, Bone.CHEST, Pose.YAW, -8 * side * f);
                shove(s, 2, 0.8f * f);
            }
        }
    }

    /**
     * The striking limb meets a body: stopped by its weight, it gives back along itself (the arm or leg
     * driven back at the shoulder or hip, the joint giving), and the body behind it takes the jolt.
     */
    public static void landed(int id, boolean right, boolean leg, boolean heavy, float power) {
        Body s = of(id);
        float f = heavy ? 1.2f + 0.5f * power : 1;
        if (leg) {
            kick(s, right ? Bone.RIGHT_LEG : Bone.LEFT_LEG, Pose.PITCH, 7 * f);
            kick(s, right ? Bone.RIGHT_SHIN : Bone.LEFT_SHIN, Pose.PITCH, 9 * f);
            kick(s, Bone.ROOT, Pose.PITCH, -2 * f);
        } else {
            kick(s, right ? Bone.RIGHT_ARM : Bone.LEFT_ARM, Pose.PITCH, 7 * f);
            kick(s, right ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM, Pose.PITCH, 8 * f);
            kick(s, Bone.CHEST, Pose.YAW, (right ? 4 : -4) * f);
        }
        kick(s, Bone.CHEST, Pose.PITCH, -3 * f);
        shove(s, 2, 0.5f * f);
    }

    /** A guard takes a strike: the blocking arm gives under it and the body behind it sets against it. */
    public static void blocked(int id, boolean rightArm, boolean heavy) {
        Body s = of(id);
        float f = heavy ? 1.6f : 1;
        Bone arm = rightArm ? Bone.RIGHT_ARM : Bone.LEFT_ARM, fore = rightArm ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM;
        kick(s, arm, Pose.PITCH, 9 * f);
        kick(s, fore, Pose.PITCH, 10 * f);
        kick(s, rightArm ? Bone.LEFT_FOREARM : Bone.RIGHT_FOREARM, Pose.PITCH, 4 * f);
        kick(s, Bone.CHEST, Pose.PITCH, -4 * f);
        kick(s, Bone.CHEST, Pose.YAW, (rightArm ? -5 : 5) * f);
        kick(s, Bone.HEAD, Pose.PITCH, 4 * f);
        shove(s, 2, 0.9f * f);
    }

    /** A strike stopped dead on a guard: it bounces off it, the arm thrown back, the body checked. */
    public static void bounced(int id, boolean right, boolean leg) {
        Body s = of(id);
        if (leg) {
            kick(s, right ? Bone.RIGHT_LEG : Bone.LEFT_LEG, Pose.PITCH, 10);
            kick(s, right ? Bone.RIGHT_SHIN : Bone.LEFT_SHIN, Pose.PITCH, 12);
        } else {
            kick(s, right ? Bone.RIGHT_ARM : Bone.LEFT_ARM, Pose.PITCH, 11);
            kick(s, right ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM, Pose.PITCH, 12);
        }
        kick(s, Bone.CHEST, Pose.PITCH, -5);
        shove(s, 2, 0.7f);
    }

    // ---- every frame ----

    /** The pose with the body's weight in it. Called once a frame per body, after every other layer but the last. */
    public static void apply(LivingEntity e, float td, Pose out) {
        Body s = of(e.getId());
        long now = System.nanoTime();
        float dt = s.at == 0 ? 0 : (now - s.at) / 1e9f;
        s.at = now;
        // Not drawn for a while (out of sight, or a hit-stop held it): pick up from rest, no lurch.
        if (dt > 0.25f || !s.seen) {
            s.seen = true;
            for (int i = 0; i < N; i++) for (int a = 0; a < 3; a++) {
                if (dt > 0.25f) s.ang[i][a] = s.vel[i][a] = 0;
            }
            s.lx = e.getX();
            s.ly = e.getY();
            s.lz = e.getZ();
            s.lastYaw = Float.NaN;
            dt = 0;
        }
        dt = Math.min(dt, 1 / 20f);
        // How the body itself is moving: from its game ticks (steady), smoothed, and how that's changing.
        float yaw = MathHelper.lerpAngleDegrees(td, e.prevBodyYaw, e.bodyYaw) + out.get(Bone.ROOT, Pose.YAW);
        if (dt > 0) {
            double r = Math.toRadians(yaw);
            double fx = -Math.sin(r), fz = Math.cos(r);
            double vx = (e.getX() - e.prevX) * 20, vy = (e.getY() - e.prevY) * 20, vz = (e.getZ() - e.prevZ) * 20;
            float f = (float) (vx * fx + vz * fz), sd = (float) (vx * fz - vz * fx), up = (float) vy;
            float kv = 1 - (float) Math.exp(-dt / 0.06f), ka = 1 - (float) Math.exp(-dt / 0.07f);
            float nF = s.vF + (f - s.vF) * kv, nS = s.vS + (sd - s.vS) * kv, nU = s.vU + (up - s.vU) * kv;
            s.aF += (MathHelper.clamp((nF - s.vF) / dt, -60, 60) - s.aF) * ka;
            s.aS += (MathHelper.clamp((nS - s.vS) / dt, -60, 60) - s.aS) * ka;
            s.aU += (MathHelper.clamp((nU - s.vU) / dt, -80, 80) - s.aU) * ka;
            s.vF = nF;
            s.vS = nS;
            s.vU = nU;
            float tr = Float.isNaN(s.lastYaw) ? 0 : MathHelper.clamp(MathHelper.wrapDegrees(yaw - s.lastYaw) / dt, -1500, 1500);
            float nT = s.turn + (tr - s.turn) * kv;
            s.aTurn += (MathHelper.clamp((nT - s.turn) / dt, -20000, 20000) - s.aTurn) * ka;
            s.turn = nT;
        }
        s.lastYaw = yaw;
        boolean ground = e.isOnGround();
        // How much of the body's own push shows (the walk already swings the chest and arms its own way:
        // this is the weight on top, so a little; off the ground and on anything held, more).
        float sway = out.gait && ground ? 0.45f : 1;
        // In steps small enough that the stiff parts stay steady.
        int steps = dt <= 0 ? 0 : Math.max(1, (int) Math.ceil(dt / (1 / 240f)));
        float h = steps == 0 ? 0 : dt / steps;
        float[][] acc = new float[N][3];
        for (int k = 0; k < steps; k++) {
            for (Bone b : BONES) {
                int i = b.ordinal();
                float w = OMEGA[i], c = 2 * ZETA[i] * w;
                for (int a = 0; a < 3; a++) {
                    if (Fluid.hinge(b) && a != Pose.PITCH) continue;
                    float force = drive(s, b, a) * sway;
                    // Left behind by the part it hangs off (it swings, this stays a beat).
                    Bone par = PARENT[i];
                    if (par != null) force -= CARRY[i] * acc[par.ordinal()][a];
                    float ac = force - w * w * s.ang[i][a] - c * s.vel[i][a];
                    acc[i][a] = ac;
                    s.vel[i][a] = MathHelper.clamp(s.vel[i][a] + ac * h, -2400, 2400);
                    s.ang[i][a] += s.vel[i][a] * h;
                    float lim = LIMIT[i];
                    if (s.ang[i][a] > lim) {
                        s.ang[i][a] = lim;
                        s.vel[i][a] = Math.min(0, s.vel[i][a]);
                    } else if (s.ang[i][a] < -lim) {
                        s.ang[i][a] = -lim;
                        s.vel[i][a] = Math.max(0, s.vel[i][a]);
                    }
                }
            }
            float mc = 2 * MOVE_ZETA * MOVE_OMEGA;
            for (int a = 0; a < 3; a++) {
                // A landing sinks the body; it comes back up.
                float force = a == 1 ? Math.max(0, s.aU) * 0.5f * sway * MOVE_OMEGA * MOVE_OMEGA / 60f : 0;
                float ac = force - MOVE_OMEGA * MOVE_OMEGA * s.move[a] - mc * s.moveV[a];
                s.moveV[a] += ac * h;
                s.move[a] = MathHelper.clamp(s.move[a] + s.moveV[a] * h, -MOVE_LIMIT, MOVE_LIMIT);
            }
        }
        // Laid over the pose. A hand or foot that's holding on (a chain, a ladder, a ledge) stays where it
        // holds: the weight shows in the body hanging off it, not in the limb sliding off its hold.
        float armHold = 0, legHold = 0, body = 1;
        if (e instanceof net.minecraft.entity.player.PlayerEntity pl) {
            Rigging.Mode rm = Rigging.of(pl);
            if (rm == Rigging.Mode.HANG || rm == Rigging.Mode.CLIMB || rm == Rigging.Mode.MOUNT || rm == Rigging.Mode.OVER) armHold = 1;
            if (rm == Rigging.Mode.CLIMB || rm == Rigging.Mode.ROPE) legHold = 1;
            if (pl.isClimbing() && Rigging.ladderAt(pl) != null) armHold = legHold = 1;
            armHold = Math.max(armHold, Parkour.handWeight(pl));
            // Flipping up onto a chain: the body's being thrown round on purpose (the climb's own rise and
            // fall isn't a blow to sway from).
            if (rm == Rigging.Mode.MOUNT) legHold = 1;
            body = rm == Rigging.Mode.MOUNT ? 0.2f : 1;
        }
        for (Bone b : BONES) {
            int i = b.ordinal();
            float keep = switch (b) {
                case RIGHT_ARM, LEFT_ARM, RIGHT_FOREARM, LEFT_FOREARM -> 1 - armHold;
                case RIGHT_LEG, LEFT_LEG, RIGHT_SHIN, LEFT_SHIN -> 1 - legHold;
                default -> body;
            };
            if (keep <= 0) continue;
            if (Fluid.hinge(b)) {
                // An elbow or knee gives only the way it bends.
                float base = out.get(b, Pose.PITCH), give = s.ang[i][Pose.PITCH] * keep;
                if (Math.abs(give) > 1e-3f) out.set(b, Pose.PITCH, Math.max(Math.min(base, 0), base + give));
                continue;
            }
            for (int a = 0; a < 3; a++) {
                float give = s.ang[i][a] * keep;
                if (Math.abs(give) > 1e-3f) out.set(b, a, out.get(b, a) + give);
            }
        }
        for (int a = 0; a < 3; a++) out.offset[a] += s.move[a] * body;
    }

    /** The push of the body's own motion on a part (degrees a second squared). */
    private static float drive(Body s, Bone b, int axis) {
        float aF = s.aF, aS = s.aS, aU = s.aU, aT = s.aTurn;
        return switch (b) {
            // Speeding up leaves the chest behind (it leans back), stopping throws it forward; a side push
            // tips it the other way; a turn leaves it facing where it was; a landing folds it a touch.
            case CHEST -> switch (axis) {
                case Pose.PITCH -> -aF * 95 - aU * 18;
                case Pose.YAW -> -aT * 0.35f;
                default -> -aS * 75;
            };
            // The head rides the chest (CARRY does most of it) and nods on a landing.
            case HEAD -> axis == Pose.PITCH ? -aU * 30 : 0;
            // The arms hang: thrown back by a push forward, out by a push sideways, up by a landing.
            case RIGHT_ARM, LEFT_ARM -> switch (axis) {
                case Pose.PITCH -> aF * 130;
                case Pose.YAW -> -aT * 0.25f;
                default -> aS * 110 + (b == Bone.RIGHT_ARM ? aU : -aU) * 25;
            };
            case RIGHT_FOREARM, LEFT_FOREARM -> axis == Pose.PITCH ? Math.abs(aF) * 40 + Math.max(0, aU) * 30 : 0;
            // Off the ground the legs trail the body.
            case RIGHT_LEG, LEFT_LEG -> switch (axis) {
                case Pose.PITCH -> aF * 70;
                case Pose.ROLL -> aS * 50;
                default -> 0;
            };
            case RIGHT_SHIN, LEFT_SHIN -> axis == Pose.PITCH ? Math.max(0, aU) * 45 : 0;
            default -> 0;
        };
    }

    /** Someone gone: forget them. */
    public static void forget(int id) {
        BODIES.remove(id);
    }
}
