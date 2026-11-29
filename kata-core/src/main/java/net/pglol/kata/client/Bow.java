package net.pglol.kata.client;

import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.KataNet;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;
import org.lwjgl.glfw.GLFW;

import java.util.HashMap;
import java.util.Map;

/**
 * The bow (V): heels together, hands flat at the sides, a bend from the waist with the back straight and
 * the eyes down, held a breath, and up. Anyone can, any time; an event asking for one shows the prompt.
 */
public final class Bow {
    private Bow() {}

    public static KeyBinding key;
    private static final Map<Integer, Long> BOWS = new HashMap<>();
    private static boolean asked;
    private static long askedAt, sentAt;
    private static final float LEN = 1.6f;

    static void init() {
        key = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.kata_core.bow", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_V, "category.kata_core"));
    }

    static void heard(int entity, int kind, int a) {
        if (kind == KataNet.BOW) {
            BOWS.put(entity, System.nanoTime());
            if (BOWS.size() > 128) BOWS.clear();
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc.player != null && entity == mc.player.getId()) asked = false; // taken
        } else if (kind == KataNet.BOW_ASK) {
            asked = a == 1;
            askedAt = System.nanoTime();
        }
    }

    static void tick(MinecraftClient mc) {
        if (mc.player == null) {
            asked = false;
            return;
        }
        while (key.wasPressed()) {
            if (mc.currentScreen != null || Grip.involved() || Rigging.active() || !mc.player.isOnGround()) continue;
            if ((System.nanoTime() - sentAt) / 1e9f < LEN) continue;
            sentAt = System.nanoTime();
            Fight.send(KataNet.BOW, 0, 0);
        }
    }

    public static boolean bowing(LivingEntity e) {
        Long at = BOWS.get(e.getId());
        return at != null && (System.nanoTime() - at) / 1e9f < LEN;
    }

    private static float smooth(float x) {
        x = MathHelper.clamp(x, 0, 1);
        return x * x * (3 - 2 * x);
    }

    static void pose(LivingEntity e, Pose out) {
        Long at = BOWS.get(e.getId());
        if (at == null) return;
        float s = (System.nanoTime() - at) / 1e9f;
        if (s >= LEN) {
            BOWS.remove(e.getId());
            return;
        }
        // Into it, held, and up again.
        float k = s < 0.45f ? smooth(s / 0.45f) : s < 1.05f ? 1 : 1 - smooth((s - 1.05f) / (LEN - 1.05f));
        // Standing to attention first (feet together, hands to the sides), then the bend.
        float stand = Math.min(1, s / 0.2f) * (s < 1.05f ? 1 : 1 - smooth((s - 1.05f) / (LEN - 1.05f)));
        for (Bone b : new Bone[] {Bone.RIGHT_ARM, Bone.LEFT_ARM, Bone.RIGHT_FOREARM, Bone.LEFT_FOREARM, Bone.RIGHT_LEG, Bone.LEFT_LEG, Bone.RIGHT_SHIN, Bone.LEFT_SHIN})
            for (int a = 0; a < 3; a++) out.set(b, a, MathHelper.lerp(stand, out.get(b, a), 0));
        out.set(Bone.RIGHT_ARM, Pose.ROLL, MathHelper.lerp(stand, out.get(Bone.RIGHT_ARM, Pose.ROLL), 3));
        out.set(Bone.LEFT_ARM, Pose.ROLL, MathHelper.lerp(stand, out.get(Bone.LEFT_ARM, Pose.ROLL), -3));
        out.set(Bone.RIGHT_ARM, Pose.PITCH, -8 * k);
        out.set(Bone.LEFT_ARM, Pose.PITCH, -8 * k);
        out.set(Bone.CHEST, Pose.PITCH, MathHelper.lerp(stand, out.get(Bone.CHEST, Pose.PITCH), 0) + 34 * k);
        out.set(Bone.HEAD, Pose.PITCH, MathHelper.lerp(stand, out.get(Bone.HEAD, Pose.PITCH), 0) + 14 * k);
        out.offset[2] = MathHelper.lerp(stand, out.offset[2], 0) + 1.2f * k; // the hips go back a little as the chest goes forward
        out.gait = false;
    }

    /** An event asks for a bow: the prompt, off to the side of the crosshair. */
    static void hud(DrawContext c) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (!asked || mc.options.hudHidden || mc.currentScreen != null || mc.player == null) return;
        var tr = mc.textRenderer;
        String k = key.getBoundKeyLocalizedText().getString().toUpperCase(java.util.Locale.ROOT), label = "Bow";
        int w = c.getScaledWindowWidth(), h = c.getScaledWindowHeight();
        int kw = tr.getWidth(k) + 8, lw = tr.getWidth(label), total = kw + 6 + lw;
        float in = smooth((System.nanoTime() - askedAt) / 1e9f / 0.3f);
        float pulse = 0.75f + 0.25f * MathHelper.sin((System.nanoTime() % 6_283_000_000L) / 1e9f * 4);
        int x = w / 2 - total / 2, y = (int) (h * 0.62f + 8 * (1 - in));
        c.fill(x - 4, y - 3, x + total + 4, y + 12, Ui.alpha(0x0E0F11, 0.6f * in));
        c.fill(x, y - 1, x + kw, y + 10, Ui.alpha(0xE0A64A, in * pulse));
        c.drawText(tr, k, x + 4, y + 1, Ui.alpha(0x111111, in), false);
        c.drawText(tr, label, x + kw + 6, y + 1, Ui.alpha(0xE8E2D6, in), false);
    }
}
