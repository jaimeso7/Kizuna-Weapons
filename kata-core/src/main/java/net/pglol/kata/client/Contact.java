package net.pglol.kata.client;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.pglol.kata.Fighting.Path;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Limbs meeting limbs. A blocked strike is met where it really is: the defender's blocking forearm (or
 * palm, or shin) is driven to the attacker's striking fist or foot as both are drawn, and the strike
 * stops there and recoils off it, instead of each body playing its own animation past the other.
 *
 * How it meets it depends on the strike and where it's coming:
 *  - high (head height) and straight: a palm parry, the hand on the fist pushing it aside, or a rising
 *    block, the forearm across above the brow taking it underneath
 *  - from the side (hooks, backfists, elbows, roundhouses): an outside block, the forearm upright on
 *    that side, the elbow down; heavy ones taken on both forearms (the other hand braced behind)
 *  - low (the body, a kick): a sweeping low block, the forearm down and out across it
 *  - a low kick: a shin check (the knee up to it; see Fight.blockShape)
 * Each block varies (seeded from the moment it happens), so the same strike isn't met the same way
 * twice running.
 *
 * Every body's drawn pose is kept (see record), so any body's limbs can be found where they're drawn:
 * the base for anything that has to touch something on someone else (blocks, catches, grabs).
 */
public final class Contact {
    private Contact() {}

    // ---- where everyone's limbs are, as drawn

    private record Shown(Pose pose, Vec3d pos, float yaw, long at) { }

    private static final Map<Integer, Shown> SHOWN = new HashMap<>();

    /** The pose a body was just drawn in (called last thing, once it's final). */
    public static void record(LivingEntity e, Pose out, float td) {
        SHOWN.put(e.getId(), new Shown(out.copy(), e.getLerpedPos(td), MathHelper.lerpAngleDegrees(td, e.prevBodyYaw, e.bodyYaw), System.nanoTime()));
        if (SHOWN.size() > 256) SHOWN.clear();
    }

    /** A joint of someone's body (Ragdoll's joint numbers) where it was last drawn, or null. */
    public static Vec3d joint(int id, int j) {
        Shown s = SHOWN.get(id);
        if (s == null || System.nanoTime() - s.at > 300_000_000L) return null;
        Vector3f[] jj = Ragdoll.joints(s.pose);
        return j >= 0 && j < jj.length ? Ragdoll.toWorld(jj[j], s.pos, s.yaw) : null;
    }

    // ---- blocks

    /** A block happening: who's blocking whom, on which of the defender's sides, against what, when, which way. */
    private record Meet(int attacker, boolean right, Path path, long at, int style) { }

    private static final Map<Integer, Meet> MEETS = new HashMap<>();
    /** Strikes stopped on a block, by the attacker: when. */
    private static final Map<Integer, Long> STOPPED = new HashMap<>();

    /** The server says entity blocked (packed: bit 0 their right side, bits 1-4 path + 1, from bit 6 the attacker's id). */
    static void blocked(int defender, int packed) {
        int pi = ((packed >> 1) & 0x1F) - 1;
        Path path = pi >= 0 && pi < Path.values().length ? Path.values()[pi] : Path.HOOK;
        int attacker = packed >>> 6;
        long now = System.nanoTime();
        MEETS.put(defender, new Meet(attacker, (packed & 1) != 0, path, now, (int) ((now >> 20) & 0xFFFF)));
        if (attacker > 0) STOPPED.put(attacker, now);
        if (MEETS.size() > 128) MEETS.clear();
        if (STOPPED.size() > 128) STOPPED.clear();
    }

    /**
     * A strike's extension (k: 1 at full reach) for an attacker whose strike was just blocked: held
     * where it met the block, short of full reach, then drawn back off it.
     */
    static float stopK(int attacker, float k) {
        Long t = STOPPED.get(attacker);
        if (t == null || k <= 0) return k;
        float since = (System.nanoTime() - t) / 1e9f;
        if (since > 0.6f) {
            STOPPED.remove(attacker);
            return k;
        }
        float met = 0.82f;
        if (since < 0.07f) return Math.min(k, met);
        float back = smooth((since - 0.07f) / 0.3f);
        return Math.min(k, met * (1 - 0.75f * back));
    }

    /** The defender's limb onto the strike (after everything else: the last word on the blocking arm). */
    static void apply(LivingEntity e, float td, Pose out) {
        Meet m = MEETS.get(e.getId());
        if (m == null) return;
        float t = (System.nanoTime() - m.at) / 1e9f;
        if (t > 0.5f) {
            MEETS.remove(e.getId());
            return;
        }
        // In fast (50 ms), held through the impact, eased off by half a second.
        float w = t < 0.05f ? t / 0.05f : t < 0.2f ? 1 : 1 - (t - 0.2f) / 0.3f;
        w = smooth(w);
        if (w <= 0) return;
        if (m.path == Path.LOW_KICK) return; // checked on the shin (Fight.blockShape)

        Vec3d pos = e.getLerpedPos(td);
        float yaw = MathHelper.lerpAngleDegrees(td, e.prevBodyYaw, e.bodyYaw);
        Vec3d fwd = Vec3d.fromPolar(0, yaw), rightV = new Vec3d(-fwd.z, 0, fwd.x);
        Vec3d side = m.right ? rightV : rightV.multiply(-1);
        Vec3d chest = pos.add(0, e.getHeight() * 0.7, 0);

        // The strike, where it's drawn: the attacker's striking end nearest the defender (fist, foot or knee).
        Vec3d tip = null;
        if (m.attacker > 0) {
            boolean leg = m.path.leg();
            int[] ends = leg ? new int[] {Ragdoll.RF, Ragdoll.LF, Ragdoll.RK, Ragdoll.LK} : new int[] {Ragdoll.RH, Ragdoll.LH, Ragdoll.RE, Ragdoll.LE};
            double best = 9;
            for (int j : ends) {
                Vec3d q = joint(m.attacker, j);
                if (q == null) continue;
                double d = q.squaredDistanceTo(chest);
                if (d < best) {
                    best = d;
                    tip = q;
                }
            }
        }
        // Where it's met: on the line from the chest to the strike, an arm's bend out from the body
        // (never inside it, never further than an arm reaches).
        double height = (tip != null ? tip.y : chest.y + 0.2) - pos.y;
        Vec3d to = tip != null ? tip.subtract(chest) : fwd.multiply(0.55).add(side.multiply(0.22)).add(0, 0.2, 0);
        if (to.lengthSquared() < 1e-4) to = fwd;
        double reach = MathHelper.clamp(to.length(), 0.38, 0.62);
        Vec3d at = chest.add(to.normalize().multiply(reach));
        Vec3d up = new Vec3d(0, 1, 0), across = side.multiply(-1);

        boolean high = height > e.getHeight() * 0.78, low = height < e.getHeight() * 0.55;
        boolean curved = switch (m.path) {
            case HOOK, BACKFIST, ELBOW, OVERHAND, ROUNDHOUSE -> true;
            default -> false;
        };
        boolean heavy = m.path == Path.ROUNDHOUSE || m.path == Path.OVERHAND;
        int v = m.style % 3;

        // The block: which arm, where its hand goes so that the forearm (or the palm) is what meets it,
        // and which way the elbow points.
        Vec3d hand;
        Vector3f pole;
        boolean both = false;
        if (low) {
            // A low sweep: the forearm down and out across it, the hand past it on the outside.
            hand = at.add(side.multiply(0.18)).add(0, -0.08, 0);
            pole = new Vector3f(0, 0.3f, 1);
        } else if (curved) {
            // An outside block: the forearm upright on that side, taking it mid-forearm; heavy ones
            // braced with the other hand behind it.
            hand = at.add(up.multiply(0.24)).add(side.multiply(0.03));
            pole = new Vector3f(0, 1, 0.4f);
            both = heavy || v == 2;
        } else if (high && v != 1) {
            // A rising block: the forearm across above the brow, under it, the hand out past the far side.
            hand = at.add(across.multiply(0.22)).add(0, 0.12, 0);
            pole = new Vector3f(0, 0.2f, 1);
        } else {
            // A palm parry: the palm on the fist, pushing it out past the shoulder as it comes.
            float push = smooth(t / 0.18f);
            hand = at.add(side.multiply(0.14 * push));
            pole = new Vector3f(0, 1, 0.2f);
        }
        boolean rightArm = m.right;
        Matrix4f inv = Animator.armFrame(out).invert();
        Vector3f sR = new Vector3f(-5, 2, 0), sL = new Vector3f(5, 2, 0);
        Vector3f target = Animator.toModel(hand, pos, yaw);
        Vector3f p = new Vector3f(pole.x * (rightArm ? -1 : 1), pole.y, pole.z);
        if (rightArm) Animator.reach(out, Bone.RIGHT_ARM, Bone.RIGHT_FOREARM, sR, target, inv, w, p);
        else Animator.reach(out, Bone.LEFT_ARM, Bone.LEFT_FOREARM, sL, target, inv, w, p);
        if (both) {
            // The other hand flat behind the blocking forearm.
            Vector3f t2 = Animator.toModel(at.add(across.multiply(0.12)).add(up.multiply(0.06)).subtract(to.normalize().multiply(0.08)), pos, yaw);
            if (rightArm) Animator.reach(out, Bone.LEFT_ARM, Bone.LEFT_FOREARM, sL, t2, inv, w, new Vector3f(1, 0.5f, 0.3f));
            else Animator.reach(out, Bone.RIGHT_ARM, Bone.RIGHT_FOREARM, sR, t2, inv, w, new Vector3f(-1, 0.5f, 0.3f));
        }
        // The body takes it: braced into it, the chest turning a touch away from the side it came.
        float sgn = m.right ? 1 : -1;
        out.set(Bone.CHEST, Pose.YAW, out.get(Bone.CHEST, Pose.YAW) + sgn * 8 * w);
        out.set(Bone.CHEST, Pose.ROLL, out.get(Bone.CHEST, Pose.ROLL) - sgn * 3 * w);
        out.set(Bone.HEAD, Pose.PITCH, out.get(Bone.HEAD, Pose.PITCH) + 6 * w); // chin down behind it
    }

    /** Who's struck a block in the last moment (for the attacker's hit-stop). */
    static boolean justStopped(Entity e) {
        Long t = STOPPED.get(e.getId());
        return t != null && System.nanoTime() - t < 70_000_000L;
    }

    private static float smooth(float x) {
        x = MathHelper.clamp(x, 0, 1);
        return x * x * (3 - 2 * x);
    }

    /** Which side of target a point is on (1 their right, -1 their left), for telling the server. */
    static int sideOf(Entity target, Vec3d point) {
        Vec3d f = Vec3d.fromPolar(0, target.getYaw());
        Vec3d r = new Vec3d(-f.z, 0, f.x);
        double d = point.subtract(target.getPos()).dotProduct(r);
        return d >= 0 ? 1 : -1;
    }

    static MinecraftClient mc() {
        return MinecraftClient.getInstance();
    }
}
