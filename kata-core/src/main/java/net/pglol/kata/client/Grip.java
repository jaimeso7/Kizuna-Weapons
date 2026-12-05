package net.pglol.kata.client;

import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.Grapple;
import net.pglol.kata.KataNet;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;

/**
 * Grappling, on this side (see Grapple): G grabs whoever's in front (and, holding, drags them once
 * they're worn down, or lets go); holding, left click strikes their side or leg (in a drag, slams them)
 * and right click throws; held, every left click fights the grip. The bodies: an arm locked round the
 * neck, the free hand driving into the ribs; the one held clawing at the arm, head forced up; in a drag,
 * held up by the head, the body hanging limp and trailing, slammed down. The grip bar shows both of them
 * how the fight for it is going.
 */
public final class Grip {
    private Grip() {}

    public static KeyBinding grabKey;

    private record Hold(int held, int phase) { }

    /** Who holds whom (by the holder's id), as the server says. */
    private static final Map<Integer, Hold> HOLDS = new HashMap<>();
    /** When each holder last struck, slammed or threw (for the swing), and which (1 strike, 2 slam, 3 throw). */
    private static final Map<Integer, Long> HITS = new HashMap<>();
    private static final Map<Integer, Integer> HIT_KIND = new HashMap<>();
    /** Holders winding up a throw (since when). */
    private static final Map<Integer, Long> AIMS = new HashMap<>();
    private static float grip = 0.6f, drag = 1, gripShown = 0.6f;
    private static int phase, slams;
    private static long hurtAt;
    /** This side's throw: right click held again (the wind-up), then a left click held to charge it. */
    private static boolean aiming, charging;
    private static long chargeAt;
    private static final float CHARGE_FULL = 0.8f;

    static void init() {
        grabKey = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.kata_core.grab", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, "category.kata_core"));
    }

    /** From the server: a hold (holder, the held one's id | phase << 28, or -1), a grip update, a strike in a hold. */
    static void heard(int holder, int kind, int a) {
        if (kind == KataNet.HOLD) {
            if (a < 0) {
                HOLDS.remove(holder);
                AIMS.remove(holder);
                FACING.remove(holder);
            } else HOLDS.put(holder, new Hold(a & 0x0FFFFFFF, a >>> 28));
            if (HOLDS.size() > 128) HOLDS.clear();
        } else if (kind == KataNet.GRIP) {
            float g = (a & 0xFF) / 100f;
            if (g < grip - 0.05f) hurtAt = System.nanoTime();
            grip = g;
            drag = ((a >> 8) & 0xFF) / 100f;
            phase = (a >> 16) & 0xF;
            slams = (a >> 20) & 0xF;
        } else if (kind == KataNet.CLINCH_TRY) {
            tried(holder);
        } else if (kind == KataNet.THROW_AIM) {
            if (a == 1) AIMS.put(holder, System.nanoTime());
            else AIMS.remove(holder);
        } else if (kind == KataNet.CLINCH_HIT) {
            HITS.put(holder, System.nanoTime());
            HIT_KIND.put(holder, a);
            if (a == 3) AIMS.remove(holder);
            if (HITS.size() > 128) {
                HITS.clear();
                HIT_KIND.clear();
            }
        }
    }

    static int heldBy(int id) {
        for (var en : HOLDS.entrySet()) if (en.getValue().held == id) return en.getKey();
        return -1;
    }

    /** The local player is holding someone. */
    public static boolean holding() {
        MinecraftClient mc = MinecraftClient.getInstance();
        return mc.player != null && HOLDS.containsKey(mc.player.getId());
    }

    private static boolean dragging() {
        MinecraftClient mc = MinecraftClient.getInstance();
        Hold h = mc.player == null ? null : HOLDS.get(mc.player.getId());
        return h != null && h.phase == Grapple.DRAG;
    }

    /** The local player is held. */
    public static boolean held() {
        MinecraftClient mc = MinecraftClient.getInstance();
        return mc.player != null && heldBy(mc.player.getId()) >= 0;
    }

    /** Someone (by entity id) is being dragged. */
    public static boolean isDragged(int id) {
        return dragger(id) >= 0;
    }

    /** The local player is being dragged (their body hangs from someone's hand). */
    public static boolean dragged() {
        MinecraftClient mc = MinecraftClient.getInstance();
        return mc.player != null && dragger(mc.player.getId()) >= 0;
    }

    public static boolean involved() {
        return holding() || held();
    }

    // ---- the grab: guard held, then a click: both hands reach in (quicker than any strike) ----

    /** Reaching for a grab, by whose id, since when (for the arms, everyone's). */
    private static final Map<Integer, Long> TRIES = new HashMap<>();
    private static long tryAt;
    private static boolean tryDone = true;
    private static final float TRY_CONTACT = 0.14f, TRY_LEN = 0.32f;

    static void tried(int entity) {
        TRIES.put(entity, System.nanoTime());
        if (TRIES.size() > 128) TRIES.clear();
    }

    /** Left click: with the guard up, a grab; in a hold, the hold's (a strike, a slam, the throw's charge); held, fighting it. */
    static boolean click(ClientPlayerEntity p) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (holding()) {
            if (aiming) {
                // Wound up: the click is the throw, held for power and let go to throw.
                if (!charging) {
                    charging = true;
                    chargeAt = System.nanoTime();
                }
                return true;
            }
            // Looking down at them: the leg; otherwise the side.
            Fight.send(KataNet.CLINCH_HIT, p.getPitch() > 25 ? 1 : 0, 0);
            return true;
        }
        if (held()) {
            Fight.send(KataNet.STRUGGLE, 0, 0);
            return true;
        }
        if (mc.options.useKey.isPressed() && KitClient.kata(p) && Fight.fists(p) && (System.nanoTime() - tryAt) / 1e9f > 0.6f) {
            tryAt = System.nanoTime();
            tryDone = false;
            tried(p.getId());
            Fight.send(KataNet.CLINCH_TRY, 0, 0);
            return true;
        }
        return false;
    }

    /** The reach lands: if the hands really met a body, that's the grab. */
    private static void reach(MinecraftClient mc, ClientPlayerEntity p) {
        tryDone = true;
        Pose pose = Animator.pose(p, 1);
        Vector3f[] j = Ragdoll.joints(pose);
        float yaw = p.bodyYaw;
        var pos = p.getPos();
        java.util.List<Entity> near = new java.util.ArrayList<>();
        for (Entity e : p.getWorld().getOtherEntities(p, p.getBoundingBox().expand(4)))
            if (e instanceof LivingEntity && e.isAlive() && !(e instanceof net.minecraft.entity.decoration.ArmorStandEntity)) near.add(e);
        Hitbox.Contact c = Hitbox.sweep(near, 1, Ragdoll.toWorld(j[Ragdoll.RS], pos, yaw), Ragdoll.toWorld(j[Ragdoll.RH], pos, yaw), 0.2);
        if (c == null) c = Hitbox.sweep(near, 1, Ragdoll.toWorld(j[Ragdoll.LS], pos, yaw), Ragdoll.toWorld(j[Ragdoll.LH], pos, yaw), 0.2);
        if (c != null) {
            Fight.send(KataNet.CLINCH, c.entity().getId(), 0);
            return;
        }
        // The hands went out and someone's right there in front within arm's length: that's them.
        Vec3d face = Vec3d.fromPolar(0, p.getYaw());
        Entity best = null;
        double bd = 2.3 * 2.3;
        for (Entity e : near) {
            // Down: where the body really lies (its ragdoll), not its box.
            Vec3d at = e.getPos();
            Ragdoll rd = e instanceof LivingEntity le ? Ragdoll.of(le) : null;
            if (rd != null) at = rd.pelvis();
            Vec3d to = at.subtract(pos).multiply(1, 0, 1);
            double d2 = to.lengthSquared();
            if (d2 < bd && d2 > 1e-4 && to.normalize().dotProduct(face) > 0.45) {
                bd = d2;
                best = e;
            }
        }
        if (best != null) Fight.send(KataNet.CLINCH, best.getId(), 0);
    }

    private static boolean useWas = true;

    static float charge() {
        return charging ? MathHelper.clamp((System.nanoTime() - chargeAt) / 1e9f / CHARGE_FULL, 0, 1) : 0;
    }

    static void tick(MinecraftClient mc) {
        ClientPlayerEntity p = mc.player;
        if (p == null) {
            HOLDS.clear();
            return;
        }
        if (!tryDone && (System.nanoTime() - tryAt) / 1e9f >= TRY_CONTACT) reach(mc, p);
        // G holding someone: drag them (worn down) or let go.
        while (grabKey.wasPressed()) if (mc.currentScreen == null && holding()) Fight.send(KataNet.CLINCH, -1, 0);
        boolean use = mc.options.useKey.isPressed() && mc.currentScreen == null;
        if (holding()) {
            // Dragging someone you're not squared up to anybody: no lock, free to turn and run.
            if (dragging()) Fight.target = -1;
            // Right click pressed again (not the hold left over from the grab): the wind-up. Let go of it
            // without throwing and it's back to the hold.
            if (use && !useWas && !aiming) {
                aiming = true;
                AIMS.put(p.getId(), System.nanoTime());
                Fight.send(KataNet.THROW_AIM, 1, 0);
            }
            if (aiming && !use && !charging) {
                aiming = false;
                AIMS.remove(p.getId());
                Fight.send(KataNet.THROW_AIM, 0, 0);
            }
            // The charge let go: the throw, as hard as it was wound.
            if (charging && !mc.options.attackKey.isPressed()) {
                Fight.send(KataNet.CLINCH_THROW, Math.round(p.getPitch()), Math.round(charge() * 100));
                charging = false;
                aiming = false;
            }
        } else {
            aiming = false;
            charging = false;
        }
        useWas = use;
        gripShown += (grip - gripShown) * 0.35f;
    }

    // ---- where things are ----

    private static final double PX = 0.9375 / 16;

    /** Holders' bodies as last drawn (the way the body really faces, which trails the head's turn). */
    private static final Map<Integer, Float> FACING = new HashMap<>();

    private static float face(LivingEntity e, float td) {
        Float f = FACING.get(e.getId());
        return f != null ? f : MathHelper.lerpAngleDegrees(td, e.prevHeadYaw, e.headYaw);
    }

    /** A point by someone, in blocks: to their right, up from their feet, forward, along where they face. */
    private static Vec3d by(LivingEntity e, float td, double right, double up, double fwd) {
        Vec3d f = Vec3d.fromPolar(0, face(e, td)), r = new Vec3d(-f.z, 0, f.x);
        return e.getLerpedPos(td).add(r.multiply(right)).add(0, up, 0).add(f.multiply(fwd));
    }

    /** The same from model pixels (x to the left, y down from the top of the body (24 at the feet), z back). */
    private static Vec3d byPx(LivingEntity e, float td, float x, float y, float z) {
        return by(e, td, -x * PX, (24 - y) * PX, -z * PX);
    }

    /** A world point in someone's model space (as their pose is posed). */
    private static Vector3f model(LivingEntity e, float td, Vec3d w) {
        return Animator.toModel(w, e.getLerpedPos(td), MathHelper.lerpAngleDegrees(td, e.prevBodyYaw, e.bodyYaw));
    }

    private static float smooth(float x) {
        x = MathHelper.clamp(x, 0, 1);
        return x * x * (3 - 2 * x);
    }

    private static Vec3d mix(Vec3d a, Vec3d b, float k) {
        return a.add(b.subtract(a).multiply(k));
    }

    private static float since(Map<Integer, Long> m, int id) {
        Long t = m.get(id);
        return t == null ? 99 : (System.nanoTime() - t) / 1e9f;
    }

    /** The slam's arc, from its start (seconds): lifted overhead, brought down hard in front, the arm back. */
    static final float SLAM_UP = 0.4f, SLAM_DOWN = 0.55f, SLAM_END = 0.8f;

    /** Where the holder's dragging hand is (world): low at the side and behind; overhead and down in a slam; back and up winding a throw. */
    private static Vec3d hand(LivingEntity holder, float td) {
        Vec3d rest = by(holder, td, 0.62, 0.8, -0.32);
        int id = holder.getId();
        float s = HIT_KIND.getOrDefault(id, 0) == 2 ? since(HITS, id) : 99;
        if (s < SLAM_END) {
            Vec3d top = by(holder, td, 0.15, 2.45, -0.1), ground = by(holder, td, 0.15, 0.22, 1.25);
            if (s < SLAM_UP) return mix(rest, top, smooth(s / SLAM_UP));
            if (s < SLAM_DOWN) {
                double th = (s - SLAM_UP) / (SLAM_DOWN - SLAM_UP) * Math.PI / 2;
                return by(holder, td, 0.15, 0.22 + 2.23 * Math.cos(th), -0.1 + 1.35 * Math.sin(th));
            }
            return mix(ground, rest, smooth((s - SLAM_DOWN) / (SLAM_END - SLAM_DOWN)));
        }
        if (AIMS.containsKey(id)) {
            float a = smooth(since(AIMS, id) / 0.3f);
            MinecraftClient mc = MinecraftClient.getInstance();
            float c = mc.player != null && mc.player.getId() == id ? charge() : MathHelper.clamp((since(AIMS, id) - 0.3f) / CHARGE_FULL, 0, 1);
            float sh = c * (float) Math.sin(System.nanoTime() / 1e9 * 40) * 0.03f;
            return mix(rest, by(holder, td, 0.5 + sh, 1.6 + 0.3 * c, -0.6 - 0.35 * c), a);
        }
        return rest;
    }

    /** Every frame: anyone dragged hangs by the head from the holder's hand (their ragdoll pinned there). */
    static void frame(MinecraftClient mc, float td) {
        if (mc.world == null) return;
        for (var en : HOLDS.entrySet()) {
            if (en.getValue().phase != Grapple.DRAG) continue;
            Entity by = mc.world.getEntityById(en.getKey()), t = mc.world.getEntityById(en.getValue().held);
            if (!(by instanceof LivingEntity lb) || !(t instanceof LivingEntity lt)) continue;
            Ragdoll r = Ragdoll.of(lt);
            if (r != null) r.headAt(hand(lb, td).add(0, -0.12, 0));
        }
        // Let go (or thrown): no longer pinned.
        for (Entity e : mc.world.getEntities()) {
            if (!(e instanceof LivingEntity l)) continue;
            Ragdoll r = Ragdoll.of(l);
            if (r != null && r.pinHead != null && dragger(e.getId()) < 0) r.headAt(null);
        }
    }

    private static int dragger(int id) {
        for (var en : HOLDS.entrySet()) if (en.getValue().held == id && en.getValue().phase == Grapple.DRAG) return en.getKey();
        return -1;
    }

    // ---- the bodies ----

    private static final Vector3f R_SHOULDER = new Vector3f(-5, 2, 0), L_SHOULDER = new Vector3f(5, 2, 0);

    private static void handTo(Pose out, boolean right, Vector3f target, Vector3f pole) {
        org.joml.Matrix4f inv = Animator.armFrame(out).invert();
        if (right) Animator.reach(out, Bone.RIGHT_ARM, Bone.RIGHT_FOREARM, R_SHOULDER, target, inv, 1, pole);
        else Animator.reach(out, Bone.LEFT_ARM, Bone.LEFT_FOREARM, L_SHOULDER, target, inv, 1, pole);
    }

    /** Holding someone, held, or reaching for a grab: the pose over whatever the body was doing. */
    static void pose(LivingEntity e, Pose out) {
        int id = e.getId();
        Hold mine = HOLDS.get(id);
        int byId = heldBy(id);
        MinecraftClient mc = MinecraftClient.getInstance();
        float td = mc.getRenderTickCounter().getTickDelta(false);
        float t = (System.nanoTime() % 62_831_853_000L) / 1e9f;
        if (mine == null && byId < 0) {
            Long tr = TRIES.get(id);
            if (tr == null) return;
            float u = (System.nanoTime() - tr) / 1e9f / TRY_LEN;
            if (u >= 1) {
                TRIES.remove(id);
                return;
            }
            // Both hands shoot out low and wide to take hold, and come back.
            float k = MathHelper.sin(MathHelper.PI * Math.min(1, u * 1.3f));
            out.set(Bone.RIGHT_ARM, MathHelper.lerp(k, out.get(Bone.RIGHT_ARM, Pose.PITCH), -88), MathHelper.lerp(k, out.get(Bone.RIGHT_ARM, Pose.YAW), 14), MathHelper.lerp(k, out.get(Bone.RIGHT_ARM, Pose.ROLL), 4));
            out.set(Bone.LEFT_ARM, MathHelper.lerp(k, out.get(Bone.LEFT_ARM, Pose.PITCH), -88), MathHelper.lerp(k, out.get(Bone.LEFT_ARM, Pose.YAW), -14), MathHelper.lerp(k, out.get(Bone.LEFT_ARM, Pose.ROLL), -4));
            out.set(Bone.RIGHT_FOREARM, Pose.PITCH, MathHelper.lerp(k, out.get(Bone.RIGHT_FOREARM, Pose.PITCH), 18));
            out.set(Bone.LEFT_FOREARM, Pose.PITCH, MathHelper.lerp(k, out.get(Bone.LEFT_FOREARM, Pose.PITCH), 18));
            out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) + 14 * k);
            out.offset[2] -= 2.5f * k;
            return;
        }
        if (mine != null) {
            // Everything in a hold is placed off the way this body faces as drawn.
            FACING.put(id, MathHelper.lerpAngleDegrees(td, e.prevBodyYaw, e.bodyYaw) + out.get(Bone.ROOT, Pose.YAW));
            int kind = HIT_KIND.getOrDefault(id, 0);
            float hs = since(HITS, id);
            if (mine.phase == Grapple.CHOKE) {
                // Leaning back to take their weight. The right arm round their throat, the hand clamped on
                // their far shoulder; the left cocked at your side by their ribs, and on each strike driven
                // into them in a short hook and drawn back.
                out.set(Bone.CHEST, 14, 0, 0); // over them a little: they're leaned back against you
                out.set(Bone.RIGHT_ARM, -95, 30, 0).set(Bone.RIGHT_FOREARM, 90, 0, 0);
                out.set(Bone.LEFT_ARM, -40, 0, -20).set(Bone.LEFT_FOREARM, 90, 0, 0);
                // (They're leaned back against you, their neck just in front of your shoulder.)
                handTo(out, true, model(e, td, byPx(e, td, 3.2f, 0.6f, -10.2f)), new Vector3f(-1, 0.1f, -0.9f));
                float s = kind != 3 && hs < 0.32f ? MathHelper.sin(MathHelper.PI * hs / 0.32f) : 0;
                float idle = MathHelper.sin(t * 2.2f) * 0.4f;
                Vector3f cocked = model(e, td, byPx(e, td, 7.6f, 7.5f + idle, -1.5f)), in = model(e, td, byPx(e, td, 4.6f, 7.0f, -11.0f));
                handTo(out, false, new Vector3f(cocked).lerp(in, s), new Vector3f(1, 0.3f, 0.7f));
                out.set(Bone.CHEST, Pose.YAW, -10 * s);
                out.set(Bone.HEAD, Pose.PITCH, 14);
            } else {
                // Their head in your right hand. A slam: up on the toes lifting them overhead, then the
                // whole body brought down after them, knees bending into it. A throw wound up: turned
                // away, the arm back; let go, it whips through.
                float lift = kind == 2 && hs < SLAM_UP ? smooth(hs / SLAM_UP) : 0;
                float down = kind == 2 && hs >= SLAM_UP && hs < SLAM_END ? (hs < SLAM_DOWN ? smooth((hs - SLAM_UP) / (SLAM_DOWN - SLAM_UP)) : 1 - smooth((hs - SLAM_DOWN) / (SLAM_END - SLAM_DOWN))) : 0;
                boolean aim = AIMS.containsKey(id);
                float thrown = kind == 3 && hs < 0.4f ? 1 - hs / 0.4f : 0;
                // Running with them, the legs and the free arm keep the run; only a slam, a throw's wind-up or its
                // follow-through takes the body over.
                float busy = Math.max(Math.max(lift, down), Math.max(aim ? 1 : 0, thrown));
                out.set(Bone.CHEST, out.get(Bone.CHEST, Pose.PITCH) * (1 - busy) + (10 - 18 * lift + 42 * down) * busy,
                    out.get(Bone.CHEST, Pose.YAW) * (1 - busy) + ((aim ? 22 : 0) - 30 * thrown) * busy, out.get(Bone.CHEST, Pose.ROLL) - 6);
                if (down > 0) {
                    out.offset[1] += 3.5f * down;
                    out.set(Bone.RIGHT_LEG, MathHelper.lerp(down, out.get(Bone.RIGHT_LEG, Pose.PITCH), -26), 0, 3).set(Bone.RIGHT_SHIN, MathHelper.lerp(down, out.get(Bone.RIGHT_SHIN, Pose.PITCH), 50), 0, 0);
                    out.set(Bone.LEFT_LEG, MathHelper.lerp(down, out.get(Bone.LEFT_LEG, Pose.PITCH), -36), 0, -3).set(Bone.LEFT_SHIN, MathHelper.lerp(down, out.get(Bone.LEFT_SHIN, Pose.PITCH), 58), 0, 0);
                }
                out.set(Bone.RIGHT_ARM, 10, 0, 20).set(Bone.RIGHT_FOREARM, 20, 0, 0);
                if (thrown > 0) {
                    // The throw's follow-through: the arm whipped round and out in front.
                    out.set(Bone.RIGHT_ARM, -70 - 40 * thrown, -30 * thrown, 10).set(Bone.RIGHT_FOREARM, 10, 0, 0);
                } else {
                    Vector3f grip = model(e, td, hand(e, td));
                    handTo(out, true, grip, new Vector3f(-1, 0.4f, 0.5f));
                    // Overhead and down, both hands on them.
                    if (lift + down > 0.05f) handTo(out, false, new Vector3f(grip).add(3.5f, 1, 0), new Vector3f(1, 0.4f, 0.5f));
                }
            }
            return;
        }
        Hold h = HOLDS.get(byId);
        if (h == null || h.phase != Grapple.CHOKE) return; // a drag: the ragdoll does it
        // Choked: hauled back against the holder's chest by the neck, leaning back off their own feet, both
        // hands clawing at the arm round the throat; the heels drag out in front along the ground, and the
        // legs flop about as they're pulled along.
        Entity holder = mc.world == null ? null : mc.world.getEntityById(byId);
        if (!(holder instanceof LivingEntity hl)) return;
        float vy = MathHelper.lerpAngleDegrees(td, e.prevBodyYaw, e.bodyYaw);
        // Their head clear in front of the holder's, their throat in the holder's arm.
        final float LEAN = 22;
        Vec3d at = e.getLerpedPos(td), want = by(hl, td, 0, 0, 1.15);
        Vector3f a = Animator.toModel(want, at, vy), b = Animator.toModel(at, at, vy);
        out.offset[0] = a.x - b.x;
        out.offset[1] = a.y - b.y;
        out.offset[2] = a.z - b.z;
        out.set(Bone.ROOT, -LEAN, MathHelper.wrapDegrees(face(hl, td) - vy), 0);
        out.set(Bone.CHEST, -4, 0, 0).set(Bone.HEAD, 12, 0, 0);
        // Pulled along: the faster, the more the legs flop (knees buckling, feet scuffing side to side).
        double sp = Math.min(1, new Vec3d(hl.getX() - hl.prevX, 0, hl.getZ() - hl.prevZ).length() * 5);
        float f = (float) sp;
        float a1 = MathHelper.sin(t * 7.3f) * (3 + 14 * f), a2 = MathHelper.sin(t * 6.1f + 1.7f) * (3 + 14 * f);
        float r1 = MathHelper.sin(t * 4.7f + 0.6f) * (2 + 9 * f), r2 = MathHelper.sin(t * 5.3f + 2.2f) * (2 + 9 * f);
        // Legs out in front (the body leans back over them), heels on the ground.
        out.set(Bone.RIGHT_LEG, -LEAN * 0.25f + a1, 0, 5 + r1).set(Bone.RIGHT_SHIN, 8 + Math.abs(a1) * 0.8f, 0, 0);
        out.set(Bone.LEFT_LEG, -LEAN * 0.25f + a2, 0, -5 + r2).set(Bone.LEFT_SHIN, 10 + Math.abs(a2) * 0.8f, 0, 0);
        out.set(Bone.RIGHT_ARM, -120, -15, 10).set(Bone.RIGHT_FOREARM, 90, 0, 0);
        out.set(Bone.LEFT_ARM, -120, 15, -10).set(Bone.LEFT_FOREARM, 90, 0, 0);
        // Their forearm across the throat, where these hands claw at it.
        float claw = MathHelper.sin(t * 9) * 0.8f;
        handTo(out, true, model(e, td, byPx(hl, td, -1.5f + claw, 1.2f, -11.0f)), new Vector3f(-1, 0.6f, 0));
        handTo(out, false, model(e, td, byPx(hl, td, 1.8f - claw, 0.8f, -11.0f)), new Vector3f(1, 0.6f, 0));
        out.headFollow = 0;
        out.gait = false;
    }

    // ---- the bar ----

    static void hud(DrawContext c) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.options.hudHidden || mc.player == null || !involved()) return;
        var tr = mc.textRenderer;
        int w = c.getScaledWindowWidth(), h = c.getScaledWindowHeight(), bw = 150, x = w / 2 - bw / 2, y = (int) (h * 0.68f);
        boolean me = held();
        if (holding() && aiming) {
            // The throw winding: how hard it'll go.
            float k = charge();
            Ui.text(c, tr, charging ? "THROW" : "THROW  ·  HOLD LEFT CLICK", x, y + 12, 0.6f, 0xFFF0E9DC);
            c.fill(x, y + 21, x + bw, y + 24, 0x9A0E0F11);
            c.fill(x, y + 21, x + (int) (bw * k), y + 24, k >= 1 ? 0xFFD9472B : 0xFFF0E9DC);
        }
        if (phase == Grapple.DRAG && holding()) {
            Ui.text(c, tr, "DRAG", x, y - 9, 0.6f, 0xFFE0A64A);
            c.fill(x, y, x + bw, y + 4, 0x9A0E0F11);
            c.fill(x, y, x + (int) (bw * drag), y + 4, 0xFFE0A64A);
            Ui.text(c, tr, "SLAMS " + (2 - slams), x + bw - 40, y - 9, 0.6f, 0xFFF0E9DC);
            return;
        }
        float hurt = MathHelper.clamp(1 - (System.nanoTime() - hurtAt) / 1e9f / 0.4f, 0, 1);
        String label = me ? "BREAK FREE" : "THEIR GRIP";
        Ui.text(c, tr, label, x, y - 9, 0.6f, me ? 0xFFF0E9DC : 0xFFA79F8E);
        c.fill(x - 1, y - 1, x + bw + 1, y + 6, 0xAA0E0F11);
        int col = gripShown < Grapple.SUBMIT ? 0xFFD9472B : 0xFFF0E9DC;
        c.fill(x, y, x + (int) (bw * gripShown), y + 5, col);
        if (hurt > 0) c.fill(x, y, x + (int) (bw * gripShown), y + 5, Ui.alpha(0xD9472B, 0.8f * hurt));
        // The line it has to stay above.
        int sx = x + (int) (bw * Grapple.SUBMIT);
        c.fill(sx, y - 2, sx + 1, y + 7, 0xFFE0A64A);
        if (!me && gripShown < Grapple.SUBMIT) Ui.text(c, tr, "G", sx + 4, y + 8, 0.6f, 0xFFE0A64A);
        // The ways out, under your bar.
        if (me) Ui.text(c, tr, "CLICK  struggle   ·   GUARD  elbow   ·   DODGE  slip" + (gripShown >= 0.5f ? " (now!)" : ""), x, y + 9, 0.5f, gripShown >= 0.5f ? 0xFFE0A64A : 0xFFA79F8E);
    }
}
