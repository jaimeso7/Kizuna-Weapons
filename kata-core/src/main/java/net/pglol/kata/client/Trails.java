package net.pglol.kata.client;

import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/**
 * Flowing trails behind the striking fist or foot of air strikes (and heavies): a thin ribbon of light
 * that follows the limb's path, widest at the limb, thinning and fading behind it in a quarter second.
 * Pale for air strikes, warm for heavies.
 */
public final class Trails {
    private Trails() {}

    private record Point(Vec3d at, long time, boolean heavy) { }

    private static final Map<Integer, ArrayDeque<Point>> TRAILS = new HashMap<>();
    private static final long LIFE = 250_000_000L;

    /** Where a striking limb is this frame. */
    static void add(int entity, Vec3d at, boolean heavy) {
        ArrayDeque<Point> q = TRAILS.computeIfAbsent(entity, k -> new ArrayDeque<>());
        long now = System.nanoTime();
        if (!q.isEmpty() && q.peekLast().at.squaredDistanceTo(at) < 0.0004) return;
        q.addLast(new Point(at, now, heavy));
        while (q.size() > 24) q.removeFirst();
        if (TRAILS.size() > 64) TRAILS.clear();
    }

    static void render(MatrixStack ms, VertexConsumerProvider vcp, Vec3d cam) {
        if (TRAILS.isEmpty()) return;
        long now = System.nanoTime();
        VertexConsumer vc = vcp.getBuffer(RenderLayer.getLightning());
        Matrix4f m = ms.peek().getPositionMatrix();
        for (var it = TRAILS.values().iterator(); it.hasNext(); ) {
            ArrayDeque<Point> q = it.next();
            while (!q.isEmpty() && now - q.peekFirst().time > LIFE) q.removeFirst();
            if (q.size() < 2) {
                if (q.isEmpty()) it.remove();
                continue;
            }
            Point[] raw = q.toArray(new Point[0]);
            // A smooth curve through the points (Catmull-Rom), not straight lines frame to frame: the
            // ribbon reads as the arc the limb swept, however the frames fell.
            java.util.List<Point> sm = new java.util.ArrayList<>();
            for (int i = 0; i < raw.length - 1; i++) {
                Point p0 = raw[Math.max(0, i - 1)], p1 = raw[i], p2 = raw[i + 1], p3 = raw[Math.min(raw.length - 1, i + 2)];
                for (int k = 0; k < 4; k++) {
                    double t = k / 4.0, t2 = t * t, t3 = t2 * t;
                    Vec3d at = p0.at.multiply(-0.5 * t3 + t2 - 0.5 * t).add(p1.at.multiply(1.5 * t3 - 2.5 * t2 + 1))
                        .add(p2.at.multiply(-1.5 * t3 + 2 * t2 + 0.5 * t)).add(p3.at.multiply(0.5 * t3 - 0.5 * t2));
                    sm.add(new Point(at, p1.time + (long) ((p2.time - p1.time) * t), p2.heavy));
                }
            }
            sm.add(raw[raw.length - 1]);
            Point[] p = sm.toArray(new Point[0]);
            for (int i = 1; i < p.length; i++) {
                Point a = p[i - 1], b = p[i];
                float ka = 1 - (now - a.time) / (float) LIFE, kb = 1 - (now - b.time) / (float) LIFE;
                if (ka <= 0 && kb <= 0) continue;
                Vec3d seg = b.at.subtract(a.at);
                Vec3d mid = a.at.add(b.at).multiply(0.5);
                Vec3d side = seg.crossProduct(mid.subtract(cam));
                if (side.lengthSquared() < 1e-8) continue;
                side = side.normalize();
                double wa = 0.09 * Math.pow(Math.max(0, ka), 0.7), wb = 0.09 * Math.pow(Math.max(0, kb), 0.7);
                int r = b.heavy ? 255 : 210, g = b.heavy ? 214 : 232, bl = b.heavy ? 160 : 255;
                vertex(vc, m, a.at.add(side.multiply(wa)).subtract(cam), r, g, bl, ka * 0.55f);
                vertex(vc, m, a.at.subtract(side.multiply(wa)).subtract(cam), r, g, bl, ka * 0.55f);
                vertex(vc, m, b.at.subtract(side.multiply(wb)).subtract(cam), r, g, bl, kb * 0.55f);
                vertex(vc, m, b.at.add(side.multiply(wb)).subtract(cam), r, g, bl, kb * 0.55f);
            }
        }
    }

    private static void vertex(VertexConsumer vc, Matrix4f m, Vec3d p, int r, int g, int b, float a) {
        vc.vertex(m, (float) p.x, (float) p.y, (float) p.z).color(r, g, b, (int) (Math.max(0, a) * 255));
    }
}
