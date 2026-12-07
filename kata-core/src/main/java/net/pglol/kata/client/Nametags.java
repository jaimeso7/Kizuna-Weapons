package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

import java.util.HashMap;
import java.util.Map;

/**
 * Other players' tags, in place of the vanilla ones: a slim name on a faint see-through strip, a thin
 * health line under it and a hairline of breath under that. Out of the way at range: they fade softly
 * in as you come within about ten blocks and are fully there by six, and fade out as you leave.
 */
public final class Nametags {
    private Nametags() {}

    private static final Map<Integer, Float> SHOWN = new HashMap<>(), BARS = new HashMap<>();
    private static final Map<Integer, Long> HURT_AT = new HashMap<>();
    private static long last;
    private static final int LIGHT = LightmapTextureManager.MAX_LIGHT_COORDINATE;

    static void render(MatrixStack ms, VertexConsumerProvider vcp, Camera cam) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null || mc.options.hudHidden) return;
        long now = System.nanoTime();
        float dt = last == 0 ? 0 : Math.min(0.1f, (now - last) / 1e9f);
        last = now;
        float td = mc.getRenderTickCounter().getTickDelta(true);
        Vec3d eye = cam.getPos();
        TextRenderer tr = mc.textRenderer;
        // Who's winding a strike up at you right now (their plate says so: see threat).
        Map<Integer, Fight.Threat> threats = new HashMap<>();
        for (Fight.Threat t : Fight.threats(mc.player)) threats.put(t.e().getId(), t);
        for (PlayerEntity e : mc.world.getPlayers()) {
            if (e == mc.player || Corpses.is(e.getId()) || Corpses.hidden(e.getId()) || Dissolve.hiding(e.getId())) continue;
            Vec3d at = e.getLerpedPos(td).add(0, e.getHeight() + 0.42, 0);
            double d = at.distanceTo(eye);
            boolean see = !e.isInvisible() && !e.isSpectator() && (!e.isSneaking() && d < 10 || threats.containsKey(e.getId()) && d < 12);
            float want = see ? MathHelper.clamp((float) (10 - d) / 4f, 0, 1) : 0;
            float a = SHOWN.getOrDefault(e.getId(), 0f);
            a += (want - a) * (1 - (float) Math.exp(-dt / 0.35f));
            SHOWN.put(e.getId(), a);
            if (a < 0.03f) continue;

            ms.push();
            ms.translate(at.x - eye.x, at.y - eye.y, at.z - eye.z);
            ms.multiply(cam.getRotation());
            ms.scale(0.022f, -0.022f, 0.022f); // facing the camera (the camera's rotation already turns it round)
            Matrix4f m = ms.peek().getPositionMatrix();

            String name = e.getName().getString();
            float tw = tr.getWidth(name);
            int bw = Math.max(36, (int) tw + 8);
            float x0 = -bw / 2f, x1 = bw / 2f;
            VertexConsumer bg = vcp.getBuffer(RenderLayer.getTextBackground());
            // The strip: faint, see-through, behind name and bars alike.
            quad(bg, m, x0, -2, x1, 14, 0, argb(a * 0.28f, 0x000000));
            // Health: a two-pixel line, red over a darker track.
            float hp = MathHelper.clamp(e.getHealth() / Math.max(1, e.getMaxHealth()), 0, 1);
            float lx0 = x0 + 3, lx1 = x1 - 3, lw = lx1 - lx0;
            // (Each layer clearly in front of the one behind it: drawn at the same depth they flicker and swap
            // with the angle, and under shaders the dark track can win outright.)
            quad(bg, m, lx0, 9, lx1, 10.6f, -0.8f, argb(a * 0.45f, 0x2A0E0E));
            quad(bg, m, lx0, 9, lx0 + lw * hp, 10.6f, -1.6f, argb(a * 0.95f, hp < 0.25f ? 0xFFE04A : hp < 0.5f ? 0xFF9A3C : 0xFF4F45));
            // Breath: a hairline under it, pale.
            float st = MathHelper.clamp(Fight.poise(e.getId()), 0, 1);
            quad(bg, m, lx0, 11.4f, lx1, 12.6f, -0.8f, argb(a * 0.4f, 0x3A3A3A));
            quad(bg, m, lx0, 11.4f, lx0 + lw * st, 12.6f, -1.6f, argb(a * 0.95f, st < 0.2f ? 0x9A9A9A : 0xFFF3CF));
            tr.draw(name, -tw / 2f, 0, argb(a * 0.92f, 0xF4ECE2), false, m, vcp, TextRenderer.TextLayerType.POLYGON_OFFSET, 0, LIGHT);
            threat(ms, vcp, tr, threats.get(e.getId()), x0, x1, a);
            ms.pop();
        }
        // Fighters (NPCs): a bolder bar than a player's, seen from further off, with the numbers on it,
        // shown while they're in a fight or hurt.
        for (net.minecraft.entity.Entity ent : mc.world.getEntities()) {
            if (!(ent instanceof net.pglol.kata.Dummy e) || !e.isAlive() || Corpses.is(e.getId()) || Dissolve.hiding(e.getId())) continue;
            double d0 = e.getLerpedPos(td).add(0, e.getHeight(), 0).distanceTo(eye);
            // Need to know: the bar while they're fighting (you or anyone), or were hurt in the last few
            // seconds; just the name when you look right at them close by; otherwise nothing over them.
            if (e.hurtTime > 0) HURT_AT.put(e.getId(), System.currentTimeMillis());
            boolean hurtLately = System.currentTimeMillis() - HURT_AT.getOrDefault(e.getId(), 0L) < 6000;
            boolean bar = !e.isInvisible() && d0 < 28 && (e.inFight() || hurtLately);
            float aware = AwarenessFx.level(e.getId());
            boolean lookedAt = (mc.targetedEntity == e && d0 < 10) || (aware > 0.05f && d0 < 24);
            float want = bar || lookedAt || threats.containsKey(e.getId()) ? MathHelper.clamp((float) (28 - d0) / 6f, 0, 1) : 0;
            float a = SHOWN.getOrDefault(e.getId(), 0f);
            a += (want - a) * (1 - (float) Math.exp(-dt / 0.25f));
            SHOWN.put(e.getId(), a);
            float bw0 = BARS.getOrDefault(e.getId(), 0f);
            bw0 += ((bar ? 1 : 0) - bw0) * (1 - (float) Math.exp(-dt / 0.2f));
            BARS.put(e.getId(), bw0);
            if (a < 0.03f) continue;
            // Small, and kept a readable size further off; it sits wholly above the head (the plate's
            // height is allowed for at its size), never into the body.
            float sc = 0.016f * (float) Math.max(1, d0 / 12);
            float plateH = 16;
            Vec3d at = e.getLerpedPos(td).add(0, e.getHeight() + 0.42 + plateH * sc, 0);
            ms.push();
            ms.translate(at.x - eye.x, at.y - eye.y, at.z - eye.z);
            ms.multiply(cam.getRotation());
            ms.scale(sc, -sc, sc);
            Matrix4f m = ms.peek().getPositionMatrix();
            String name = e.hasCustomName() ? e.getCustomName().getString() : "Fighter";
            float tw = tr.getWidth(name);
            VertexConsumer bg = vcp.getBuffer(RenderLayer.getTextBackground());
            // Their awareness of you, before the name: a grey eye filling, a yellow "?", a red "!".
            String mk = aware > 0.05f ? AwarenessFx.mark(e.getId()) : "";
            float mw = mk.isEmpty() ? 0 : tr.getWidth(mk) + 3;
            float nx = -(tw + mw) / 2f;
            if (!mk.isEmpty())
                tr.draw(mk, nx, 0, argb(a * (0.45f + 0.55f * MathHelper.clamp(aware, 0, 1)), AwarenessFx.colorOf(e.getId())), true, m, vcp, TextRenderer.TextLayerType.POLYGON_OFFSET, 0, LIGHT);
            tr.draw(name, nx + mw, 0, argb(a * 0.95f, e.inFight() || AwarenessFx.alerted(e.getId()) ? 0xFFD6A0 : 0xF4ECE2), true, m, vcp, TextRenderer.TextLayerType.POLYGON_OFFSET, 0, LIGHT);
            if (bw0 > 0.03f) {
                // A slim bar under the name (no numbers): health, and breath as a hairline under it.
                float ba = a * bw0;
                float half = 22;
                float hp = MathHelper.clamp(e.getHealth() / Math.max(1, e.getMaxHealth()), 0, 1);
                // (Bright, so it reads under shaders and at dusk: a lit red, an orange, a hot yellow-red.)
                quad(bg, m, -half - 1, 10, half + 1, 15.6f, 0, argb(ba * 0.55f, 0x0A0A0A));
                // (Each layer clearly in front of the last: at hair-thin depth gaps they flicker and swap with the
                // angle, and head-on under shaders the dark backing won.)
                quad(bg, m, -half, 11, half, 13.4f, -0.8f, argb(ba * 0.5f, 0x4A2222));
                quad(bg, m, -half, 11, -half + 2 * half * hp, 13.4f, -1.6f, argb(ba, hp < 0.25f ? 0xFFE04A : hp < 0.5f ? 0xFF9A3C : 0xFF4F45));
                float st = MathHelper.clamp(Fight.poise(e.getId()), 0, 1);
                quad(bg, m, -half, 13.9f, half, 15.2f, -0.8f, argb(ba * 0.45f, 0x3A3A3A));
                quad(bg, m, -half, 13.9f, -half + 2 * half * st, 15.2f, -1.6f, argb(ba, st < 0.2f ? 0x9A9A9A : 0xFFF3CF));
            }
            threat(ms, vcp, tr, threats.get(e.getId()), -Math.max(23, (tw + mw) / 2f + 2), Math.max(23, (tw + mw) / 2f + 2), a);
            ms.pop();
        }
        if (SHOWN.size() > 128) {
            SHOWN.clear();
            BARS.clear();
            HURT_AT.clear();
        }
    }

    /**
     * Their strike's coming at you: the classic warning, on their plate. A bold "!" over it (gold; red for a
     * heavy), the plate edged in the same colour, flashing once it's in the counter's window.
     */
    private static void threat(MatrixStack ms, VertexConsumerProvider vcp, TextRenderer tr, Fight.Threat t, float x0, float x1, float a) {
        if (t == null) return;
        boolean now = t.left() <= Sense.WINDOW;
        float flash = now ? 0.55f + 0.45f * MathHelper.sin(System.nanoTime() / 1e9f * 28) : 1;
        int col = t.heavy() ? 0xFF463C : 0xFFC83C;
        float al = Math.max(0.6f, a) * flash;
        Matrix4f m = ms.peek().getPositionMatrix();
        VertexConsumer bg = vcp.getBuffer(RenderLayer.getTextBackground());
        // The edge round the plate.
        quad(bg, m, x0 - 2, -4, x1 + 2, -2.8f, -2.4f, argb(al, col));
        quad(bg, m, x0 - 2, 16.4f, x1 + 2, 17.6f, -2.4f, argb(al, col));
        quad(bg, m, x0 - 2, -4, x0 - 0.8f, 17.6f, -2.4f, argb(al, col));
        quad(bg, m, x1 + 0.8f, -4, x1 + 2, 17.6f, -2.4f, argb(al, col));
        // The "!" over it, big.
        ms.push();
        ms.translate(0, -22, -2.4f);
        float sc = now ? 2.6f : 2.1f;
        ms.scale(sc, sc, 1);
        String mark = t.heavy() ? "!!" : "!";
        tr.draw(mark, -tr.getWidth(mark) / 2f, 0, argb(al, col), true, ms.peek().getPositionMatrix(), vcp, TextRenderer.TextLayerType.POLYGON_OFFSET, 0, LIGHT);
        ms.pop();
    }

    private static void quad(VertexConsumer vc, Matrix4f m, float x0, float y0, float x1, float y1, float z, int c) {
        vc.vertex(m, x0, y0, z).color(c).light(LIGHT);
        vc.vertex(m, x0, y1, z).color(c).light(LIGHT);
        vc.vertex(m, x1, y1, z).color(c).light(LIGHT);
        vc.vertex(m, x1, y0, z).color(c).light(LIGHT);
        // and the back, so it shows from either side whatever the culling
        vc.vertex(m, x1, y0, z).color(c).light(LIGHT);
        vc.vertex(m, x1, y1, z).color(c).light(LIGHT);
        vc.vertex(m, x0, y1, z).color(c).light(LIGHT);
        vc.vertex(m, x0, y0, z).color(c).light(LIGHT);
    }

    private static int argb(float a, int rgb) {
        return ((int) (MathHelper.clamp(a, 0, 1) * 255) << 24) | (rgb & 0xFFFFFF);
    }
}
