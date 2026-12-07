package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

/**
 * The fighter's sense: anyone winding a strike up at you is marked, a glint over their head (gold; red for a
 * heavy) that tightens as it comes; anyone doing it out of your view gets a mark at the edge of the screen,
 * pointing round to them. Nobody gets the drop on you unseen. Tap guard while one's marked and close: the
 * counter (see Fight.senseCounter).
 */
public final class Sense {
    private Sense() {}

    /** How long before contact a counter can be read (seconds). */
    static final float WINDOW = 0.55f;

    static void render(MatrixStack ms, VertexConsumerProvider vcp, Camera cam, float td) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.world == null) return;
        var threats = Fight.threats(mc.player);
        if (threats.isEmpty()) return;
        VertexConsumer vc = vcp.getBuffer(RenderLayer.getLightning());
        Matrix4f m = ms.peek().getPositionMatrix();
        Vec3d c = cam.getPos();
        // Facing the camera: its right and up.
        float yaw = (float) Math.toRadians(cam.getYaw()), pitch = (float) Math.toRadians(cam.getPitch());
        Vec3d right = new Vec3d(-Math.cos(yaw), 0, -Math.sin(yaw));
        Vec3d fwd = new Vec3d(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
        Vec3d up = right.crossProduct(fwd).normalize();
        long now = System.nanoTime();
        for (Fight.Threat t : threats) {
            Entity e = t.e();
            Vec3d at = e.getLerpedPos(td).add(0, e.getHeight() + 0.42, 0).subtract(c);
            float urgent = MathHelper.clamp(1 - t.left() / 0.8f, 0, 1);
            boolean readable = t.left() <= WINDOW;
            float pulse = readable ? 0.75f + 0.25f * MathHelper.sin(now / 1e9f * 30) : 1;
            int r = 255, g = t.heavy() ? 70 : 200, b = t.heavy() ? 60 : 60;
            float size = (0.16f + 0.1f * urgent) * pulse;
            // A diamond, and a sharp streak through it (the "now" of it).
            diamond(vc, m, at, right, up, size, r, g, b, 0.85f);
            diamond(vc, m, at, right, up, size * 0.45f, 255, 255, 255, 0.9f * (0.4f + 0.6f * urgent));
            if (readable) {
                Vec3d a = at.add(up.multiply(size * 1.9)), z = at.subtract(up.multiply(size * 1.9));
                quad(vc, m, a.add(right.multiply(0.012)), a.subtract(right.multiply(0.012)), z.subtract(right.multiply(0.012)), z.add(right.multiply(0.012)), 255, 255, 255, 0.7f);
            }
        }
    }

    private static void diamond(VertexConsumer vc, Matrix4f m, Vec3d c, Vec3d r, Vec3d u, float s, int cr, int cg, int cb, float a) {
        Vec3d top = c.add(u.multiply(s)), bot = c.subtract(u.multiply(s)), lf = c.subtract(r.multiply(s * 0.72)), rt = c.add(r.multiply(s * 0.72));
        quad(vc, m, top, rt, bot, lf, cr, cg, cb, a);
    }

    private static void quad(VertexConsumer vc, Matrix4f m, Vec3d a, Vec3d b, Vec3d c, Vec3d d, int r, int g, int bl, float al) {
        v(vc, m, a, r, g, bl, al);
        v(vc, m, b, r, g, bl, al);
        v(vc, m, c, r, g, bl, al);
        v(vc, m, d, r, g, bl, al);
    }

    private static void v(VertexConsumer vc, Matrix4f m, Vec3d p, int r, int g, int b, float a) {
        vc.vertex(m, (float) p.x, (float) p.y, (float) p.z).color(r, g, b, (int) (MathHelper.clamp(a, 0, 1) * 255));
    }

    /** Off-screen attackers: a chevron at the edge, round the way they are. */
    static void hud(DrawContext ctx) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.options.hudHidden || mc.currentScreen != null) return;
        var threats = Fight.threats(mc.player);
        if (threats.isEmpty()) return;
        int w = ctx.getScaledWindowWidth(), h = ctx.getScaledWindowHeight();
        float yaw = mc.gameRenderer.getCamera().getYaw();
        for (Fight.Threat t : threats) {
            Vec3d to = t.e().getPos().subtract(mc.player.getPos());
            float ang = MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(-to.x, to.z)) - yaw);
            if (Math.abs(ang) < 50) continue; // in view: the glint over them says it
            double rad = Math.toRadians(ang);
            int cx = w / 2 + (int) (Math.sin(rad) * w * 0.28), cy = h / 2 - (int) (Math.cos(rad) * h * 0.3);
            int col = t.heavy() ? 0xFFFF463C : 0xFFFFC83C;
            float urgent = MathHelper.clamp(1 - t.left() / 0.8f, 0, 1);
            boolean now = t.left() <= WINDOW;
            float pulse = now ? 1 + 0.18f * MathHelper.sin(System.nanoTime() / 1e9f * 26) : 1;
            // Sized from the screen (a big screen at a big GUI scale still gets a big, clear mark).
            int s = Math.round(Math.min(w, h) * (0.03f + 0.02f * urgent) * pulse);
            int th = Math.max(2, s / 5);
            double px = Math.sin(rad), py = -Math.cos(rad), qx = -py, qy = px;
            double tx = cx + px * s, ty = cy + py * s;
            // A dark outline under it (reads over sky, snow, anything), then the mark itself.
            for (int pass = 0; pass < 2; pass++) {
                int c = pass == 0 ? 0xC0000000 : col, t2 = pass == 0 ? th + 2 : th;
                for (int sgn = -1; sgn <= 1; sgn += 2) {
                    double ex = cx + qx * s * sgn, ey = cy + qy * s * sgn;
                    int steps = s * 2;
                    for (int i = 0; i <= steps; i++) {
                        double f = i / (double) steps;
                        int x = (int) Math.round(MathHelper.lerp(f, ex, tx)), y = (int) Math.round(MathHelper.lerp(f, ey, ty));
                        ctx.fill(x - t2 / 2, y - t2 / 2, x + (t2 + 1) / 2, y + (t2 + 1) / 2, c);
                    }
                }
            }
        }
    }
}
