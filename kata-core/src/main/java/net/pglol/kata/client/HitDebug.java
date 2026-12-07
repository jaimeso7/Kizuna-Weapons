package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;
import net.pglol.kata.Fighting.Move;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Seeing the touch (/kdebug): every body's limb hitboxes drawn where they are (yellow), your striking
 * limb as it goes (red, green the frame it touches), and for every strike one line of data: the move,
 * what it touched (or how close it came, to which part of whom), and what the server made of it. The
 * lines go to the chat and to kata_hits.log in the game folder, to send back.
 */
public final class HitDebug {
    private HitDebug() {}

    /** The striking limb as last swept: shoulder (hip), elbow (knee), fist (foot), and whether it touched. */
    private static Vec3d root, mid, tip;
    private static double radius;
    private static boolean touched;
    private static long seenAt;
    /** Over the current strike: the closest any part of the limb came to a body (gap past the surfaces). */
    private static double best = Double.MAX_VALUE;
    private static String bestWhat = "";

    static boolean on() {
        return Fight.debug;
    }

    /** One frame of the swing's contact window: what the limb is, what it touched, how close it came. */
    static void swing(PlayerEntity p, Move m, Vec3d r0, Vec3d m0, Vec3d t0, Vec3d prev, double r, Hitbox.Contact touch, List<Entity> others, float td) {
        if (!on()) return;
        root = r0;
        mid = m0;
        tip = t0;
        radius = r;
        touched = touch != null;
        seenAt = System.nanoTime();
        // The nearest approach of each segment of the limb to each part of each body.
        Vec3d[][] segs = {{r0, m0}, {m0, t0}, {prev, t0}};
        for (Entity e : others) {
            for (Hitbox.Box c : Hitbox.of(e, td)) {
                for (Vec3d[] sg : segs) {
                    if (sg[0] == null || sg[1] == null) continue;
                    double gap = Hitbox.near(c, sg[0], sg[1])[0] - r;
                    if (gap < best) {
                        best = gap;
                        bestWhat = e.getName().getString() + " " + c.part().name().toLowerCase(Locale.ROOT);
                    }
                }
            }
        }
    }

    /** The strike went out (to the server): the line for it. */
    static void sent(Move m, int hit, boolean byTouch) {
        if (!on()) return;
        String what = hit >= 0 ? (byTouch ? "limb touched" : "landed along its line") : best <= 0 ? "slipped (they were mid-dodge as it met them)" : "touched nobody";
        String s = best == Double.MAX_VALUE ? m.name() + ": " + what + "; no swing seen near anyone (the limb wasn't drawn in its window)"
            : String.format(Locale.ROOT, "%s: %s; closest %s at %.2f m %s", m.name(), what, bestWhat, Math.max(0, best), best < 0 ? "(overlapping)" : "(apart)");
        log(s);
        best = Double.MAX_VALUE;
        bestWhat = "";
    }

    /** What the server made of it (Fight's debug reply). */
    static void server(String s) {
        if (on()) log("  server: " + s);
    }

    private static long chargeLogged;

    /** Charging a heavy (with /kdebug on): the arm as it's drawn, once a second, to the log file only. */
    static void charge(Move m, float wind, float k, Pose out, boolean right) {
        if (!on() || System.nanoTime() - chargeLogged < 1_000_000_000L) return;
        chargeLogged = System.nanoTime();
        org.joml.Vector3f[] j = Ragdoll.joints(out);
        int sh = right ? Ragdoll.RS : Ragdoll.LS, el = right ? Ragdoll.RE : Ragdoll.LE, ha = right ? Ragdoll.RH : Ragdoll.LH;
        Bone arm = right ? Bone.RIGHT_ARM : Bone.LEFT_ARM, fore = right ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM;
        String s = String.format(Locale.ROOT,
            "charge %s %s wind=%.2f k=%.2f chest(p/y/r)=%.0f/%.0f/%.0f root(y)=%.0f arm(p/y/r)=%.0f/%.0f/%.0f fore(p)=%.0f shoulder=%s elbow=%s hand=%s",
            m.name(), right ? "right" : "left", wind, k, out.get(Bone.CHEST, Pose.PITCH), out.get(Bone.CHEST, Pose.YAW), out.get(Bone.CHEST, Pose.ROLL),
            out.get(Bone.ROOT, Pose.YAW), out.get(arm, Pose.PITCH), out.get(arm, Pose.YAW), out.get(arm, Pose.ROLL), out.get(fore, Pose.PITCH),
            v(j[sh]), v(j[el]), v(j[ha]));
        MinecraftClient mc = MinecraftClient.getInstance();
        try {
            Files.writeString(mc.runDirectory.toPath().resolve("kata_hits.log"), java.time.LocalTime.now().withNano(0) + " " + s + System.lineSeparator(),
                StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) { }
    }

    private static String v(org.joml.Vector3f a) {
        return String.format(Locale.ROOT, "(%.1f %.1f %.1f)", a.x, a.y, a.z);
    }

    private static void log(String s) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null) mc.player.sendMessage(net.minecraft.text.Text.literal("[hit] " + s), false);
        try {
            Path f = mc.runDirectory.toPath().resolve("kata_hits.log");
            Files.writeString(f, java.time.LocalTime.now().withNano(0) + " " + s + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) { }
    }

    // ---- drawing ----

    static void render(MatrixStack ms, VertexConsumerProvider vcp, Vec3d cam, float td) {
        if (!on()) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) return;
        VertexConsumer vc = vcp.getBuffer(RenderLayer.getLines());
        MatrixStack.Entry en = ms.peek();
        for (Entity e : mc.world.getOtherEntities(null, mc.player.getBoundingBox().expand(8))) {
            if (!(e instanceof LivingEntity) || !e.isAlive()) continue;
            for (Hitbox.Box c : Hitbox.of(e, td)) box(vc, en, c, cam, 255, 220, 40);
        }
        if (root != null && System.nanoTime() - seenAt < 600_000_000L) {
            int g = touched ? 255 : 40, r = touched ? 40 : 255;
            capsule(vc, en, root.subtract(cam), mid.subtract(cam), radius, r, g, 40);
            capsule(vc, en, mid.subtract(cam), tip.subtract(cam), radius, r, g, 40);
        }
    }

    /** A part's box as its twelve edges. */
    private static void box(VertexConsumer vc, MatrixStack.Entry en, Hitbox.Box b, Vec3d cam, int r, int g, int bl) {
        Vec3d[] k = b.corners(); // index: x * 4 + y * 2 + z (each 0 or 1)
        int[][] edges = {{0, 1}, {2, 3}, {4, 5}, {6, 7}, {0, 2}, {1, 3}, {4, 6}, {5, 7}, {0, 4}, {1, 5}, {2, 6}, {3, 7}};
        for (int[] e : edges) line(vc, en, k[e[0]].subtract(cam), k[e[1]].subtract(cam), r, g, bl);
    }

    /** A capsule as lines: its axis, and a ring at each end the size of its radius. */
    private static void capsule(VertexConsumer vc, MatrixStack.Entry en, Vec3d a, Vec3d b, double r, int cr, int cg, int cb) {
        line(vc, en, a, b, cr, cg, cb);
        Vec3d ax = b.subtract(a);
        if (ax.lengthSquared() < 1e-8) ax = new Vec3d(0, 1, 0);
        ax = ax.normalize();
        Vec3d u = Math.abs(ax.y) < 0.9 ? ax.crossProduct(new Vec3d(0, 1, 0)).normalize() : ax.crossProduct(new Vec3d(1, 0, 0)).normalize();
        Vec3d w = ax.crossProduct(u).normalize();
        for (Vec3d c : new Vec3d[] {a, b}) {
            List<Vec3d> ring = new ArrayList<>();
            for (int i = 0; i <= 10; i++) {
                double t = Math.PI * 2 * i / 10;
                ring.add(c.add(u.multiply(Math.cos(t) * r)).add(w.multiply(Math.sin(t) * r)));
            }
            for (int i = 0; i < 10; i++) line(vc, en, ring.get(i), ring.get(i + 1), cr, cg, cb);
        }
        // The sides, so the tube reads as a tube.
        for (int i = 0; i < 4; i++) {
            double t = Math.PI * 0.5 * i;
            Vec3d o = u.multiply(Math.cos(t) * r).add(w.multiply(Math.sin(t) * r));
            line(vc, en, a.add(o), b.add(o), cr, cg, cb);
        }
    }

    private static void line(VertexConsumer vc, MatrixStack.Entry en, Vec3d a, Vec3d b, int r, int g, int bl) {
        Vec3d n = b.subtract(a);
        if (n.lengthSquared() < 1e-10) return;
        n = n.normalize();
        vc.vertex(en, (float) a.x, (float) a.y, (float) a.z).color(r, g, bl, 255).normal(en, (float) n.x, (float) n.y, (float) n.z);
        vc.vertex(en, (float) b.x, (float) b.y, (float) b.z).color(r, g, bl, 255).normal(en, (float) n.x, (float) n.y, (float) n.z);
    }

    private static double segDist(Vec3d p1, Vec3d q1, Vec3d p2, Vec3d q2) {
        Vec3d d1 = q1.subtract(p1), d2 = q2.subtract(p2), r = p1.subtract(p2);
        double a = d1.dotProduct(d1), e = d2.dotProduct(d2), f = d2.dotProduct(r);
        double s, t;
        if (a < 1e-9 && e < 1e-9) return p1.distanceTo(p2);
        if (a < 1e-9) {
            s = 0;
            t = Math.max(0, Math.min(1, f / e));
        } else {
            double c = d1.dotProduct(r);
            if (e < 1e-9) {
                t = 0;
                s = Math.max(0, Math.min(1, -c / a));
            } else {
                double b = d1.dotProduct(d2), den = a * e - b * b;
                s = den > 1e-9 ? Math.max(0, Math.min(1, (b * f - c * e) / den)) : 0;
                t = (b * s + f) / e;
                if (t < 0) {
                    t = 0;
                    s = Math.max(0, Math.min(1, -c / a));
                } else if (t > 1) {
                    t = 1;
                    s = Math.max(0, Math.min(1, (b - c) / a));
                }
            }
        }
        return p1.add(d1.multiply(s)).distanceTo(p2.add(d2.multiply(t)));
    }
}
