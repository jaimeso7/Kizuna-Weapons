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

    /** Left click: in a hold, it's the hold's (a strike or a slam), held, fighting it. True if it was taken. */
    static boolean click(ClientPlayerEntity p) {
        if (holding()) {
            // Looking down at them: the leg; otherwise the side.
            Fight.send(KataNet.CLINCH_HIT, p.getPitch() > 25 ? 1 : 0, 0);
            return true;
        }
        if (held()) {
            Fight.send(KataNet.STRUGGLE, 0, 0);
            return true;
        }
        return false;
    }

    static void tick(MinecraftClient mc) {
        ClientPlayerEntity p = mc.player;
        if (p == null) {
            HOLDS.clear();
            return;
        }
        while (grabKey.wasPressed()) {
            if (mc.currentScreen != null || !KitClient.kata(p)) continue;
            if (holding()) Fight.send(KataNet.CLINCH, -1, 0);
            else if (!held()) {
                Entity t = Fight.targetEntity(mc);
                if (t == null) t = Fight.softTarget(p, null);
                if (t instanceof LivingEntity && t.squaredDistanceTo(p) < 2.2 * 2.2) Fight.send(KataNet.CLINCH, t.getId(), 0);
            }
        }
        // Right click while holding: the throw.
        if (holding()) while (mc.options.useKey.wasPressed()) Fight.send(KataNet.CLINCH_THROW, Math.round(p.getPitch()), 0);
        gripShown += (grip - gripShown) * 0.35f;
    }

    // ---- the bodies ----

    /** Holding someone, or held: the pose over whatever the body was doing. */
    static void pose(LivingEntity e, Pose out) {
        int id = e.getId();
        Hold mine = HOLDS.get(id);
        int by = heldBy(id);
        float t = (System.nanoTime() % 62_831_853_000L) / 1e9f;
        if (mine != null) {
            Long hit = HITS.get(id);
            float swing = hit == null ? 0 : MathHelper.clamp(1 - (System.nanoTime() - hit) / 1e9f / 0.3f, 0, 1);
            float s = MathHelper.sin(MathHelper.PI * (1 - swing));
            if (mine.phase == Grapple.CHOKE) {
                // The right arm locked round the neck, the left hand on it to cinch it; a strike: the left
                // drives a short hook into the ribs (or a knee into the leg) and comes back.
                out.set(Bone.RIGHT_ARM, -78, 38, 8).set(Bone.RIGHT_FOREARM, 112, 0, 0);
                out.set(Bone.LEFT_ARM, MathHelper.lerp(s, -70, -40), MathHelper.lerp(s, -30, 10), MathHelper.lerp(s, -6, -30)).set(Bone.LEFT_FOREARM, MathHelper.lerp(s, 100, 60), 0, 0);
                out.set(Bone.CHEST, 10, out.get(Bone.CHEST, Pose.YAW) - 8 * s, 0);
                out.set(Bone.HEAD, 10, 0, 0);
                out.set(Bone.RIGHT_LEG, -12, 0, 6).set(Bone.RIGHT_SHIN, 20, 0, 0);
                out.set(Bone.LEFT_LEG, 10, 0, -6).set(Bone.LEFT_SHIN, 14, 0, 0);
            } else {
                // By the head: the right arm out and down holding them up; a slam: it comes up and over.
                float up = s;
                out.set(Bone.RIGHT_ARM, MathHelper.lerp(up, -62, -165), -6, 10).set(Bone.RIGHT_FOREARM, MathHelper.lerp(up, 18, 30), 0, 0);
                out.set(Bone.LEFT_ARM, -20, 0, -24).set(Bone.LEFT_FOREARM, 40, 0, 0);
                out.set(Bone.CHEST, 18 + 14 * up, 0, 0);
            }
            return;
        }
        if (by < 0) return;
        Hold h = HOLDS.get(by);
        if (h == null) return;
        if (h.phase == Grapple.CHOKE) {
            // Clawing at the arm round the neck, head forced up, feet scrabbling.
            float claw = MathHelper.sin(t * 9) * 8;
            out.set(Bone.RIGHT_ARM, -128 + claw, -18, 14).set(Bone.RIGHT_FOREARM, 88, 0, 0);
            out.set(Bone.LEFT_ARM, -122 - claw, 18, -14).set(Bone.LEFT_FOREARM, 92, 0, 0);
            out.set(Bone.HEAD, -26, 0, 0).set(Bone.CHEST, -10, 0, 0);
            out.set(Bone.RIGHT_LEG, -8 + MathHelper.sin(t * 7) * 14, 0, 4).set(Bone.RIGHT_SHIN, 24, 0, 0);
            out.set(Bone.LEFT_LEG, -8 - MathHelper.sin(t * 7) * 14, 0, -4).set(Bone.LEFT_SHIN, 24, 0, 0);
            out.headFollow = 0;
        } else {
            // Hanging limp off a hand by the head, the legs trailing; slammed: flat on the ground for a beat.
            Long hit = HITS.get(by);
            float slam = hit == null ? 0 : MathHelper.clamp(1 - (System.nanoTime() - hit) / 1e9f / 0.45f, 0, 1);
            out.set(Bone.HEAD, 20, 0, 0).set(Bone.CHEST, 16, 0, 0);
            out.set(Bone.RIGHT_ARM, 8, 0, 14).set(Bone.RIGHT_FOREARM, 10, 0, 0);
            out.set(Bone.LEFT_ARM, 8, 0, -14).set(Bone.LEFT_FOREARM, 12, 0, 0);
            out.set(Bone.RIGHT_LEG, 18, 0, 6).set(Bone.RIGHT_SHIN, 22, 0, 0);
            out.set(Bone.LEFT_LEG, 24, 0, -6).set(Bone.LEFT_SHIN, 30, 0, 0);
            Fight.tip(out, new Vector3f(1, 0, 0), -(50 + 40 * slam)); // laid back off the hand, slammed flatter
            out.offset[1] += 6 + 8 * slam;
        }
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
