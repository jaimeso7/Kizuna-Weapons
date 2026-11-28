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
    /** When each holder last struck or slammed (for the swing). */
    private static final Map<Integer, Long> HITS = new HashMap<>();
    private static float grip = 0.6f, drag = 1, gripShown = 0.6f;
    private static int phase, slams;
    private static long hurtAt;

    static void init() {
        grabKey = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.kata_core.grab", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, "category.kata_core"));
    }

    /** From the server: a hold (holder, the held one's id | phase << 28, or -1), a grip update, a strike in a hold. */
    static void heard(int holder, int kind, int a) {
        if (kind == KataNet.HOLD) {
            if (a < 0) HOLDS.remove(holder);
            else HOLDS.put(holder, new Hold(a & 0x0FFFFFFF, a >>> 28));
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
        } else if (kind == KataNet.CLINCH_HIT) {
            HITS.put(holder, System.nanoTime());
            if (HITS.size() > 128) HITS.clear();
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

    /** The local player is held. */
    public static boolean held() {
        MinecraftClient mc = MinecraftClient.getInstance();
        return mc.player != null && heldBy(mc.player.getId()) >= 0;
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

    /** Left click: with the guard up, a grab; in a hold, the hold's (a strike, a slam); held, fighting it. True if taken. */
    static boolean click(ClientPlayerEntity p) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (holding()) {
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
        for (Entity e : p.getWorld().getOtherEntities(p, p.getBoundingBox().expand(2.5)))
            if (e instanceof LivingEntity && e.isAlive() && !(e instanceof net.minecraft.entity.decoration.ArmorStandEntity)) near.add(e);
        Hitbox.Contact c = Hitbox.sweep(near, 1, Ragdoll.toWorld(j[Ragdoll.RS], pos, yaw), Ragdoll.toWorld(j[Ragdoll.RH], pos, yaw), 0.2);
        if (c == null) c = Hitbox.sweep(near, 1, Ragdoll.toWorld(j[Ragdoll.LS], pos, yaw), Ragdoll.toWorld(j[Ragdoll.LH], pos, yaw), 0.2);
        if (c != null) Fight.send(KataNet.CLINCH, c.entity().getId(), 0);
    }

    private static boolean useWas;

    static void tick(MinecraftClient mc) {
        ClientPlayerEntity p = mc.player;
        if (p == null) {
            HOLDS.clear();
            return;
        }
        if (!tryDone && (System.nanoTime() - tryAt) / 1e9f >= TRY_CONTACT) reach(mc, p);
        // G holding someone: drag them (worn down) or let go.
        while (grabKey.wasPressed()) if (mc.currentScreen == null && holding()) Fight.send(KataNet.CLINCH, -1, 0);
        // Right click holding: the throw (the press itself; Minecraft's own use of the key never sees it).
        boolean use = mc.options.useKey.isPressed() && mc.currentScreen == null;
        if (holding() && use && !useWas) Fight.send(KataNet.CLINCH_THROW, Math.round(p.getPitch()), 0);
        useWas = use;
        gripShown += (grip - gripShown) * 0.35f;
    }

    /** Where a holder's dragging hand is (world): low at the side, a little behind; up and over in a slam. */
    private static net.minecraft.util.math.Vec3d hand(LivingEntity by, float td) {
        float yaw = net.minecraft.util.math.MathHelper.lerpAngleDegrees(td, by.prevBodyYaw, by.bodyYaw);
        net.minecraft.util.math.Vec3d fwd = net.minecraft.util.math.Vec3d.fromPolar(0, yaw), right = new net.minecraft.util.math.Vec3d(-fwd.z, 0, fwd.x);
        net.minecraft.util.math.Vec3d at = by.getLerpedPos(td).add(0, 0.72, 0).add(right.multiply(0.5)).add(fwd.multiply(-0.15));
        Long hit = HITS.get(by.getId());
        float k = hit == null ? 1 : MathHelper.clamp((System.nanoTime() - hit) / 1e9f / 0.45f, 0, 1);
        if (k < 1) {
            // The slam: up over the shoulder, then down hard in front.
            float up = MathHelper.sin(MathHelper.PI * Math.min(1, k / 0.6f));
            float down = MathHelper.clamp((k - 0.5f) / 0.5f, 0, 1);
            at = at.add(0, 1.1 * up - 0.6 * down, 0).add(fwd.multiply(0.9 * down));
        }
        return at;
    }

    /** Every frame: anyone dragged hangs by the head from the holder's hand (their ragdoll pinned there). */
    static void frame(MinecraftClient mc, float td) {
        if (mc.world == null) return;
        for (var en : HOLDS.entrySet()) {
            if (en.getValue().phase != Grapple.DRAG) continue;
            Entity by = mc.world.getEntityById(en.getKey()), t = mc.world.getEntityById(en.getValue().held);
            if (!(by instanceof LivingEntity lb) || !(t instanceof LivingEntity lt)) continue;
            Ragdoll r = Ragdoll.of(lt);
            if (r != null) r.headAt(hand(lb, td));
        }
        // Let go: no longer pinned.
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

    /** Holding someone, held, or reaching for a grab: the pose over whatever the body was doing. */
    static void pose(LivingEntity e, Pose out) {
        int id = e.getId();
        Hold mine = HOLDS.get(id);
        int by = heldBy(id);
        float t = (System.nanoTime() % 62_831_853_000L) / 1e9f;
        if (mine == null && by < 0) {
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
            Long hit = HITS.get(id);
            float since = hit == null ? 9 : (System.nanoTime() - hit) / 1e9f;
            out.gait = false;
            if (mine.phase == Grapple.CHOKE) {
                // The right arm hooked across their throat; the left cocked low at the side, and on each
                // strike driven in a short hook to the ribs and drawn back.
                out.set(Bone.RIGHT_ARM, -96, 34, 0).set(Bone.RIGHT_FOREARM, 96, 0, 0);
                float s = since < 0.3f ? MathHelper.sin(MathHelper.PI * since / 0.3f) : 0;
                out.set(Bone.LEFT_ARM, MathHelper.lerp(s, -38, -78), MathHelper.lerp(s, 0, -34), MathHelper.lerp(s, -24, -6)).set(Bone.LEFT_FOREARM, MathHelper.lerp(s, 96, 34), 0, 0);
                out.set(Bone.CHEST, 6, out.get(Bone.CHEST, Pose.YAW) + 10 * s, 0);
                out.set(Bone.HEAD, 12, 0, 0);
            } else {
                // Their head in the right hand, down at the side; leaning into the pull. A slam: the arm
                // swings up over the shoulder and down in front.
                float k = since < 0.45f ? since / 0.45f : 1;
                float up = k < 1 ? MathHelper.sin(MathHelper.PI * Math.min(1, k / 0.6f)) : 0;
                float down = k < 1 ? MathHelper.clamp((k - 0.5f) / 0.5f, 0, 1) : 0;
                out.set(Bone.RIGHT_ARM, MathHelper.lerp(up, 18, -170) + -80 * down, -4, 22).set(Bone.RIGHT_FOREARM, 14, 0, 0);
                out.set(Bone.LEFT_ARM, -30, 0, -22).set(Bone.LEFT_FOREARM, 50, 0, 0);
                out.set(Bone.CHEST, 14 + 20 * down, out.get(Bone.CHEST, Pose.YAW), -6);
            }
            return;
        }
        Hold h = HOLDS.get(by);
        if (h == null || h.phase != Grapple.CHOKE) return; // a drag: the ragdoll does it
        // Choked: held tight against the holder's chest, feet off the floor, clawing at the arm, the
        // legs dangling and swinging as they're carried.
        MinecraftClient mc = MinecraftClient.getInstance();
        Entity holder = mc.world == null ? null : mc.world.getEntityById(by);
        if (holder instanceof LivingEntity hl) {
            float td = mc.getRenderTickCounter().getTickDelta(false);
            float yaw = net.minecraft.util.math.MathHelper.lerpAngleDegrees(td, hl.prevBodyYaw, hl.bodyYaw);
            net.minecraft.util.math.Vec3d want = hl.getLerpedPos(td).add(net.minecraft.util.math.Vec3d.fromPolar(0, yaw).multiply(0.36)).add(0, 0.14, 0);
            net.minecraft.util.math.Vec3d at = e.getLerpedPos(td);
            float vy = net.minecraft.util.math.MathHelper.lerpAngleDegrees(td, e.prevBodyYaw, e.bodyYaw);
            Vector3f a = Animator.toModel(want, at, vy), b = Animator.toModel(at, at, vy);
            out.offset[0] += a.x - b.x;
            out.offset[1] += a.y - b.y;
            out.offset[2] += a.z - b.z;
            out.set(Bone.ROOT, 0, MathHelper.wrapDegrees(yaw - vy), 0);
            double sp = Math.min(1, hl.getVelocity().horizontalLength() * 6);
            float swing = MathHelper.sin(t * 6) * (6 + 16 * (float) sp);
            out.set(Bone.RIGHT_LEG, 10 + 22 * (float) sp + swing, 0, 4).set(Bone.RIGHT_SHIN, 26, 0, 0);
            out.set(Bone.LEFT_LEG, 10 + 22 * (float) sp - swing, 0, -4).set(Bone.LEFT_SHIN, 30, 0, 0);
        }
        float claw = MathHelper.sin(t * 9) * 8;
        out.set(Bone.RIGHT_ARM, -128 + claw, -18, 14).set(Bone.RIGHT_FOREARM, 88, 0, 0);
        out.set(Bone.LEFT_ARM, -122 - claw, 18, -14).set(Bone.LEFT_FOREARM, 92, 0, 0);
        out.set(Bone.HEAD, -26, 0, 0).set(Bone.CHEST, -10, 0, 0);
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
    }
}
