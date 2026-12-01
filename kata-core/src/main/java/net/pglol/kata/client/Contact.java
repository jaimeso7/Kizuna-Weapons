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
    /** Strikes stopped on a block (or slapped aside by a parry), by the attacker: when. */
    private static final Map<Integer, Long> STOPPED = new HashMap<>();
    /** ...by whom, whether it was a parry, and which of the attacker's joints was met. */
    private static final Map<Integer, int[]> STOP_INFO = new HashMap<>();
    /** Slips: the one who got out of the way, from whom, when. */
    private static final Map<Integer, long[]> EVADES = new HashMap<>();

    /** The server says entity blocked (packed: bit 0 their right side, bits 1-4 path + 1, from bit 6 the attacker's id). */
    static void blocked(int defender, int packed) {
        int pi = ((packed >> 1) & 0x1F) - 1;
        Path path = pi >= 0 && pi < Path.values().length ? Path.values()[pi] : Path.HOOK;
        int attacker = packed >>> 6;
        long now = System.nanoTime();
        MEETS.put(defender, new Meet(attacker, (packed & 1) != 0, path, now, (int) ((now >> 20) & 0xFFFF)));
        if (attacker > 0) {
            STOPPED.put(attacker, now);
            STOP_INFO.put(attacker, new int[] {defender, 0, -1});
        }
        if (MEETS.size() > 128) MEETS.clear();
        if (STOPPED.size() > 128) STOPPED.clear();
    }

    /** A parry: the defender's hand slaps the strike aside, and the attacker's limb is flung wide. */
    static void parried(int defender, int attacker, boolean kick) {
        long now = System.nanoTime();
        MEETS.put(defender, new Meet(attacker, false, kick ? Path.FRONT_KICK : Path.STRAIGHT, now, -1));
        if (attacker > 0) {
            STOPPED.put(attacker, now);
            STOP_INFO.put(attacker, new int[] {defender, 1, -1});
        }
    }

    /** A slip: the strike went past them. */
    static void evaded(int defender, int attacker) {
        EVADES.put(defender, new long[] {attacker, System.nanoTime()});
        if (EVADES.size() > 128) EVADES.clear();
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
        // In fast (50 ms; already there if the guard was tracking it in), held through the impact, eased
        // off by half a second.
        float w = t < 0.05f ? Math.max(t / 0.05f, TRACKED.getOrDefault(e.getId(), 0f)) : t < 0.2f ? 1 : 1 - (t - 0.2f) / 0.3f;
        w = smooth(w);
        if (w <= 0) return;
        meet(e, td, out, m, w, t);
    }

    /** How far the guard was following a strike in, last frame (so the block carries on from there). */
    private static final Map<Integer, Float> TRACKED = new HashMap<>();

    /**
     * The guard up and a strike coming in: the guard arm goes out to meet it as it comes, frame by
     * frame, from where both bodies are drawn (so it's there when it lands, not after the server says
     * so). The block itself (apply) takes over from wherever this has got to.
     */
    static void track(LivingEntity e, float td, Pose out) {
        int id = e.getId();
        if (MEETS.containsKey(id)) return;
        boolean guard = e instanceof net.minecraft.entity.player.PlayerEntity pe ? Fight.guardUpOf(pe) : e instanceof net.pglol.kata.Dummy d && d.guarding();
        if (!guard || e.getWorld() == null) {
            TRACKED.remove(id);
            return;
        }
        Vec3d pos = e.getLerpedPos(td);
        Vec3d chest = pos.add(0, e.getHeight() * 0.7, 0);
        float yaw = MathHelper.lerpAngleDegrees(td, e.prevBodyYaw, e.bodyYaw);
        Vec3d fwd = Vec3d.fromPolar(0, yaw), rightV = new Vec3d(-fwd.z, 0, fwd.x);
        LivingEntity from = null;
        Vec3d tip = null;
        net.pglol.kata.Fighting.Move mv = null;
        double best = 1.2;
        for (Entity o : e.getWorld().getOtherEntities(e, e.getBoundingBox().expand(3))) {
            if (!(o instanceof LivingEntity a)) continue;
            net.pglol.kata.Fighting.Move sm = Fight.strikeOf(a);
            if (sm == null) continue;
            int j = nearestEnd(a.getId(), chest, sm.path().leg());
            Vec3d q = j >= 0 ? joint(a.getId(), j) : null;
            if (q == null || q.subtract(chest).dotProduct(fwd) < -0.1) continue; // in front
            double d = q.distanceTo(chest);
            if (d < best) {
                best = d;
                from = a;
                tip = q;
                mv = sm;
            }
        }
        if (from == null) {
            TRACKED.remove(id);
            return;
        }
        float w = smooth((float) (1.2 - best) / 0.65f) * 0.92f;
        TRACKED.put(id, w);
        if (w <= 0.01f) return;
        // The same block, and the same one for the whole of this strike (seeded by who and when).
        Meet fake = new Meet(from.getId(), tip.subtract(chest).dotProduct(rightV) > 0, mv.path(), System.nanoTime(), from.getId() * 31 + from.age / 25);
        meet(e, td, out, fake, w, 0.05f);
    }

    /** Someone with their guard up right in front of this body, in reach of its strike (it stops at the guard). */
    static boolean guardAhead(LivingEntity e) {
        if (e.getWorld() == null) return false;
        Vec3d f = Vec3d.fromPolar(0, e.getYaw());
        for (Entity o : e.getWorld().getOtherEntities(e, e.getBoundingBox().expand(2.8))) {
            if (!(o instanceof LivingEntity a)) continue;
            boolean guard = a instanceof net.minecraft.entity.player.PlayerEntity pa ? Fight.guardUpOf(pa) : a instanceof net.pglol.kata.Dummy d && d.guarding();
            if (!guard) continue;
            Vec3d to = a.getPos().subtract(e.getPos()).multiply(1, 0, 1);
            double d = to.length();
            if (d < 2.8 && d > 1e-3 && to.dotProduct(f) / d > 0.55) return true;
        }
        return false;
    }

    private static void meet(LivingEntity e, float td, Pose out, Meet m, float w, float t) {
        if (m.path == Path.LOW_KICK) return; // checked on the shin (Fight.blockShape)

        Vec3d pos = e.getLerpedPos(td);
        float yaw = MathHelper.lerpAngleDegrees(td, e.prevBodyYaw, e.bodyYaw);
        Vec3d fwd = Vec3d.fromPolar(0, yaw), rightV = new Vec3d(-fwd.z, 0, fwd.x);
        Vec3d chest = pos.add(0, e.getHeight() * 0.7, 0);
        boolean onRight = m.right;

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
        if (m.style < 0 && tip != null) onRight = tip.subtract(chest).dotProduct(rightV) > 0; // a parry: towards wherever it is
        Vec3d side = onRight ? rightV : rightV.multiply(-1);
        // Which of theirs was met (the attacker's limb gets pushed off by it: see deflect).
        if (m.attacker > 0 && tip != null) {
            int[] info = STOP_INFO.get(m.attacker);
            if (info != null && info[2] < 0) info[2] = nearestEnd(m.attacker, chest, m.path.leg());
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
        int v = Math.floorMod(m.style, 3);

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
        // After it meets, the block carries on into it: out and forward, driving the strike off its line
        // (a parry far harder than a block).
        boolean parry = m.style < 0;
        float drive = smooth((t - 0.05f) / 0.12f) * (parry ? 1 : 0.6f);
        hand = hand.add(side.multiply(0.2 * drive)).add(fwd.multiply(0.1 * drive));
        if (parry) {
            // The palm onto it, whichever side it's coming: the hand on that side.
            hand = at.add(side.multiply(0.05 + 0.28 * drive)).add(fwd.multiply(0.06 * drive)).add(0, 0.04, 0);
            pole = new Vector3f(0, 1, 0.3f);
            both = false;
        }
        boolean rightArm = m.right;
        if (parry && tip != null) rightArm = tip.subtract(chest).dotProduct(rightV) > 0;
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
        float sgn = onRight ? 1 : -1;
        out.set(Bone.CHEST, Pose.YAW, out.get(Bone.CHEST, Pose.YAW) + sgn * 8 * w);
        out.set(Bone.CHEST, Pose.ROLL, out.get(Bone.CHEST, Pose.ROLL) - sgn * 3 * w);
        out.set(Bone.HEAD, Pose.PITCH, out.get(Bone.HEAD, Pose.PITCH) + 6 * w); // chin down behind it
    }

    private static int nearestEnd(int id, Vec3d to, boolean leg) {
        int[] ends = leg ? new int[] {Ragdoll.RF, Ragdoll.LF, Ragdoll.RK, Ragdoll.LK} : new int[] {Ragdoll.RH, Ragdoll.LH, Ragdoll.RE, Ragdoll.LE};
        double best = 99;
        int bj = -1;
        for (int j : ends) {
            Vec3d q = joint(id, j);
            if (q != null && q.squaredDistanceTo(to) < best) {
                best = q.squaredDistanceTo(to);
                bj = j;
            }
        }
        return bj;
    }

    /**
     * The attacker's side of it: the limb that was met pushed off its line by the block (flung wide by a
     * parry), the shoulder and chest turned open with it, the body rocked back a little.
     */
    static void deflect(LivingEntity e, Pose out) {
        Long at = STOPPED.get(e.getId());
        int[] info = STOP_INFO.get(e.getId());
        if (at == null || info == null) return;
        float t = (System.nanoTime() - at) / 1e9f;
        if (t > 0.6f) return;
        boolean parry = info[1] == 1;
        float w = t < 0.05f ? 0 : t < 0.14f ? smooth((t - 0.05f) / 0.09f) : 1 - smooth((t - 0.14f) / (parry ? 0.42f : 0.3f));
        if (w <= 0) return;
        int j = info[2];
        boolean leg = j == Ragdoll.RF || j == Ragdoll.LF || j == Ragdoll.RK || j == Ragdoll.LK;
        boolean right = j == Ragdoll.RH || j == Ragdoll.RE || j == Ragdoll.RF || j == Ragdoll.RK;
        if (j < 0) return;
        float out_ = right ? -1 : 1; // the limb's outside, in the model
        float amt = parry ? 1 : 0.55f;
        if (leg) {
            Bone lg = right ? Bone.RIGHT_LEG : Bone.LEFT_LEG;
            out.set(lg, Pose.ROLL, out.get(lg, Pose.ROLL) - out_ * 28 * amt * w);
            out.set(lg, Pose.PITCH, out.get(lg, Pose.PITCH) + 18 * amt * w);
        } else {
            Bone arm = right ? Bone.RIGHT_ARM : Bone.LEFT_ARM, fore = right ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM;
            out.set(arm, Pose.ROLL, out.get(arm, Pose.ROLL) - out_ * 34 * amt * w);
            out.set(arm, Pose.YAW, out.get(arm, Pose.YAW) - out_ * 18 * amt * w);
            out.set(fore, Pose.PITCH, out.get(fore, Pose.PITCH) + 16 * amt * w);
        }
        // Turned open on that side, rocked back.
        out.set(Bone.CHEST, Pose.YAW, out.get(Bone.CHEST, Pose.YAW) - out_ * 16 * amt * w);
        out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) - 8 * amt * w);
        out.set(Bone.HEAD, Pose.PITCH, out.get(Bone.HEAD, Pose.PITCH) - 6 * amt * w);
        out.offset[2] += 1.2f * amt * w;
    }

    /**
     * The slip, seen: the body taken off the line of the strike that's coming, away from wherever its
     * fist or foot actually is: under a high one coming straight (a duck), aside from one coming at a
     * side (a slip), back from a kick (a sway).
     */
    static void slip(LivingEntity e, float td, Pose out) {
        long[] ev = EVADES.get(e.getId());
        if (ev == null) return;
        float t = (System.nanoTime() - ev[1]) / 1e9f;
        if (t > 0.45f) {
            EVADES.remove(e.getId());
            return;
        }
        float w = t < 0.06f ? smooth(t / 0.06f) : t < 0.2f ? 1 : 1 - smooth((t - 0.2f) / 0.25f);
        Vec3d pos = e.getLerpedPos(td);
        float yaw = MathHelper.lerpAngleDegrees(td, e.prevBodyYaw, e.bodyYaw);
        Vec3d fwd = Vec3d.fromPolar(0, yaw), rightV = new Vec3d(-fwd.z, 0, fwd.x);
        Vec3d chest = pos.add(0, e.getHeight() * 0.7, 0);
        int att = (int) ev[0];
        Vec3d tip = null;
        boolean leg = false;
        if (att > 0) {
            int jh = nearestEnd(att, chest, false), jl = nearestEnd(att, chest, true);
            Vec3d h = jh >= 0 ? joint(att, jh) : null, l = jl >= 0 ? joint(att, jl) : null;
            if (h != null && (l == null || h.squaredDistanceTo(chest) <= l.squaredDistanceTo(chest))) tip = h;
            else if (l != null) {
                tip = l;
                leg = true;
            }
        }
        double lateral = tip == null ? 0.3 : tip.subtract(chest).dotProduct(rightV);
        double height = tip == null ? 1.5 : tip.y - pos.y;
        if (leg && height < e.getHeight() * 0.8) {
            // A sway back from the kick: hips back, chest up and back, hands up.
            out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) - 16 * w);
            out.set(Bone.HEAD, Pose.PITCH, out.get(Bone.HEAD, Pose.PITCH) - 8 * w);
            out.offset[2] += 2.6f * w;
            out.offset[1] += 0.8f * w;
        } else if (height > e.getHeight() * 0.72 && Math.abs(lateral) < 0.22) {
            // A duck under it.
            out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) + 30 * w);
            out.set(Bone.HEAD, Pose.PITCH, out.get(Bone.HEAD, Pose.PITCH) - 14 * w);
            out.offset[1] += 3.4f * w;
            out.set(Bone.RIGHT_SHIN, Pose.PITCH, out.get(Bone.RIGHT_SHIN, Pose.PITCH) + 40 * w);
            out.set(Bone.LEFT_SHIN, Pose.PITCH, out.get(Bone.LEFT_SHIN, Pose.PITCH) + 40 * w);
            out.set(Bone.RIGHT_LEG, Pose.PITCH, out.get(Bone.RIGHT_LEG, Pose.PITCH) - 20 * w);
            out.set(Bone.LEFT_LEG, Pose.PITCH, out.get(Bone.LEFT_LEG, Pose.PITCH) - 20 * w);
        } else {
            // A slip to the side away from it (left is +x in the model).
            // The weight goes over onto the far leg (that knee bends, the near one straightens), the hips
            // shift, the torso bends off the line and turns with it, the head furthest of all; the guard
            // stays up by the face on the side it went past.
            float sd = lateral > 0 ? 1 : -1;
            out.set(Bone.ROOT, Pose.ROLL, out.get(Bone.ROOT, Pose.ROLL) + 6 * sd * w);
            out.set(Bone.CHEST, Pose.ROLL, out.get(Bone.CHEST, Pose.ROLL) + 24 * sd * w);
            out.set(Bone.CHEST, Pose.YAW, out.get(Bone.CHEST, Pose.YAW) + 14 * sd * w);
            out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) + 8 * w);
            out.set(Bone.HEAD, Pose.ROLL, out.get(Bone.HEAD, Pose.ROLL) + 14 * sd * w);
            out.offset[0] += 3.2f * sd * w;
            out.offset[1] += 1.4f * w;
            Bone far = sd > 0 ? Bone.LEFT_SHIN : Bone.RIGHT_SHIN, farLeg = sd > 0 ? Bone.LEFT_LEG : Bone.RIGHT_LEG;
            out.set(far, Pose.PITCH, out.get(far, Pose.PITCH) + 34 * w);
            out.set(farLeg, Pose.PITCH, out.get(farLeg, Pose.PITCH) - 18 * w);
            Bone nearArm = sd > 0 ? Bone.RIGHT_ARM : Bone.LEFT_ARM;
            out.set(nearArm, Pose.PITCH, out.get(nearArm, Pose.PITCH) - 14 * w);
        }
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
