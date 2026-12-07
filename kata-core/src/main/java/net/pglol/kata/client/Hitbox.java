package net.pglol.kata.client;

import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.pglol.kata.Fighting.Part;
import net.pglol.kata.rig.Pose;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * Bodies as the boxes they're drawn with: the head's 8-pixel cube, the 8x12x4 torso, each arm's 4x4
 * (3x4 slim) box split at the elbow, each leg's 4x4 box split at the knee, posed where they really
 * are this frame (from the skeleton as drawn, or the ragdoll's points when limp). A strike's limb is
 * a moving segment with the limb's own thickness; it touches a part when it comes within that
 * thickness of the part's box. Pixel for pixel with what's on screen.
 */
public final class Hitbox {
    private Hitbox() {}

    /** One model pixel, in blocks (the player model is drawn at 15/16 scale). */
    static final double PX = 0.9375 / 16;

    /** A part as its box: centre, three unit axes (x across, y along, z through), half sizes along them. */
    public record Box(Part part, Vec3d c, Vec3d ax, Vec3d ay, Vec3d az, double hx, double hy, double hz) {
        /** The world corners (for drawing). */
        public Vec3d[] corners() {
            Vec3d[] out = new Vec3d[8];
            int i = 0;
            for (int sx = -1; sx <= 1; sx += 2)
                for (int sy = -1; sy <= 1; sy += 2)
                    for (int sz = -1; sz <= 1; sz += 2)
                        out[i++] = c.add(ax.multiply(sx * hx)).add(ay.multiply(sy * hy)).add(az.multiply(sz * hz));
            return out;
        }
    }

    public record Hit(Part part, Vec3d point, double along) { }

    private record Cached(long frame, float td, List<Box> boxes) { }

    private static final java.util.Map<Integer, Cached> CACHE = new java.util.HashMap<>();

    /** The body's parts, in the world, now (worked out once a frame per body, however many ask). */
    public static List<Box> of(Entity e, float td) {
        Cached c = CACHE.get(e.getId());
        if (c != null && c.frame == Animator.frame && c.td == td) return c.boxes;
        List<Box> b = build(e, td);
        if (CACHE.size() > 128) CACHE.clear();
        CACHE.put(e.getId(), new Cached(Animator.frame, td, b));
        return b;
    }

    private static List<Box> build(Entity e, float td) {
        Vec3d pos = e.getLerpedPos(td);
        // (A dummy is drawn a touch behind where it is, smoothing the server's corrections: the boxes go where
        // the body is drawn, not where the entity is.)
        if (e instanceof net.pglol.kata.Dummy dm) pos = pos.add(DummyRenderer.drawnOffset(dm));
        // Limp (knocked flying, held up in an air string, down): where its ragdoll's points are.
        Ragdoll rd = e instanceof LivingEntity le ? Ragdoll.of(le) : null;
        if (rd != null && !rd.resting()) {
            Vec3d[] w = rd.points(td);
            Vec3d up = w[Ragdoll.HEAD].subtract(w[Ragdoll.NECK]);
            Vec3d across = w[Ragdoll.LS].subtract(w[Ragdoll.RS]);
            Vec3d fwd = across.crossProduct(up);
            // (A limp body splays and settles into the floor: its parts a touch fuller than standing, so a
            // strike that meets it as drawn always counts.)
            List<Box> lb = body(w, up, fwd, slim(e), true);
            List<Box> out = new ArrayList<>();
            for (Box b : lb) out.add(new Box(b.part(), b.c(), b.ax(), b.ay(), b.az(), b.hx() + 1.5 * PX, b.hy() + 1.5 * PX, b.hz() + 1.5 * PX));
            return out;
        }
        if (e instanceof PlayerEntity || e instanceof net.pglol.kata.Dummy) {
            LivingEntity p = (LivingEntity) e;
            float yaw = MathHelper.lerpAngleDegrees(td, p.prevBodyYaw, p.bodyYaw);
            Pose pose = p instanceof PlayerEntity pl ? Animator.pose(pl, td) : DummyAnim.current((net.pglol.kata.Dummy) p, td);
            Vector3f[] j = Ragdoll.joints(pose);
            Vec3d[] w = new Vec3d[j.length];
            for (int i = 0; i < j.length; i++) w[i] = Ragdoll.toWorld(j[i], pos, yaw);
            // The head turns with the look (yaw and pitch), on the neck.
            float hy = MathHelper.lerpAngleDegrees(td, p.prevHeadYaw, p.headYaw), hp = p.getPitch(td);
            Vec3d fwd = Vec3d.fromPolar(hp, hy), up = Vec3d.fromPolar(hp - 90, hy);
            return body(w, up, fwd, slim(e), false);
        }
        // Anything else: its box, the top quarter of it the head.
        List<Box> out = new ArrayList<>();
        double h = e.getHeight(), half = Math.max(0.1, e.getWidth() / 2);
        Vec3d X = new Vec3d(1, 0, 0), Y = new Vec3d(0, 1, 0), Z = new Vec3d(0, 0, 1);
        out.add(new Box(Part.HEAD, pos.add(0, h * 0.875, 0), X, Y, Z, half * 0.8, h * 0.125, half * 0.8));
        out.add(new Box(Part.TORSO, pos.add(0, h * 0.375, 0), X, Y, Z, half, h * 0.375, half));
        return out;
    }

    private static boolean slim(Entity e) {
        if (e instanceof net.pglol.kata.Dummy) return true; // drawn slim-armed (see DummyRenderer)
        return e instanceof net.minecraft.client.network.AbstractClientPlayerEntity cp
            && cp.getSkinTextures().model() == net.minecraft.client.util.SkinTextures.Model.SLIM;
    }

    /** The model's boxes on the skeleton's points (world), the head turned to headUp / headFwd. */
    private static List<Box> body(Vec3d[] w, Vec3d headUp, Vec3d headFwd, boolean slim, boolean limp) {
        List<Box> out = new ArrayList<>();
        Vec3d across = w[Ragdoll.LS].subtract(w[Ragdoll.RS]); // shoulder to shoulder: the chest's own twist and lean
        // Head: an 8-pixel cube sitting on the neck.
        Vec3d hu = norm(headUp, new Vec3d(0, 1, 0)), hf = perp(headFwd, hu, new Vec3d(0, 0, 1)), hx = hu.crossProduct(hf);
        Vec3d headC = limp ? w[Ragdoll.HEAD] : w[Ragdoll.NECK].add(hu.multiply(4 * PX));
        out.add(new Box(Part.HEAD, headC, hx, hu, hf, 4 * PX, 4 * PX, 4 * PX));
        // Torso: 8 across, 12 down, 4 through, neck to pelvis.
        Vec3d ty = norm(w[Ragdoll.NECK].subtract(w[Ragdoll.PELVIS]), new Vec3d(0, 1, 0));
        Vec3d tx = perp(across, ty, new Vec3d(1, 0, 0)), tz = tx.crossProduct(ty);
        out.add(new Box(Part.TORSO, w[Ragdoll.NECK].add(w[Ragdoll.PELVIS]).multiply(0.5), tx, ty, tz, 4 * PX, 6 * PX, 2 * PX));
        // Arms: 4 (3 slim) across, the top 2 pixels over the shoulder joint, split at the elbow; a pixel out from
        // the joint's line (half a pixel slim), as the model has them.
        double aw = slim ? 1.5 : 2, out1 = slim ? 0.5 : 1;
        limb(out, Part.ARM, w[Ragdoll.RS], w[Ragdoll.RE], w[Ragdoll.RH], tx.multiply(-1), aw, 2, out1);
        limb(out, Part.ARM, w[Ragdoll.LS], w[Ragdoll.LE], w[Ragdoll.LH], tx, aw, 2, out1);
        // Legs: 4 x 4, hip to knee to foot.
        limb(out, Part.LEG, w[Ragdoll.RHIP], w[Ragdoll.RK], w[Ragdoll.RF], tx.multiply(-1), 2, 0, 0);
        limb(out, Part.LEG, w[Ragdoll.LHIP], w[Ragdoll.LK], w[Ragdoll.LF], tx, 2, 0, 0);
        return out;
    }

    /** Upper (root to mid, starting `over` pixels before root) and lower (mid to end) boxes of a limb. */
    private static void limb(List<Box> out, Part part, Vec3d root, Vec3d mid, Vec3d end, Vec3d outward, double halfW, double over, double shift) {
        seg(out, part, root, mid, outward, halfW, over, shift);
        seg(out, part, mid, end, outward, halfW, 0, shift);
    }

    private static void seg(List<Box> out, Part part, Vec3d a, Vec3d b, Vec3d outward, double halfW, double over, double shift) {
        Vec3d d = b.subtract(a);
        double len = d.length();
        if (len < 1e-4) return;
        Vec3d ay = d.multiply(1 / len);
        Vec3d ax = perp(outward, ay, Math.abs(ay.y) < 0.9 ? new Vec3d(0, 1, 0) : new Vec3d(1, 0, 0)), az = ax.crossProduct(ay);
        Vec3d start = a.subtract(ay.multiply(over * PX));
        double full = len + over * PX;
        Vec3d c = start.add(ay.multiply(full / 2)).add(ax.multiply(shift * PX));
        out.add(new Box(part, c, ax, ay, az, halfW * PX, full / 2, halfW * PX));
    }

    private static Vec3d norm(Vec3d v, Vec3d fallback) {
        return v.lengthSquared() < 1e-10 ? fallback : v.normalize();
    }

    /** v made square to the unit axis (its part along the axis taken out), unit length. */
    private static Vec3d perp(Vec3d v, Vec3d axis, Vec3d fallback) {
        Vec3d p = v.subtract(axis.multiply(v.dotProduct(axis)));
        if (p.lengthSquared() < 1e-8) {
            p = fallback.subtract(axis.multiply(fallback.dotProduct(axis)));
            if (p.lengthSquared() < 1e-8) p = axis.crossProduct(new Vec3d(0, 0, 1));
        }
        return p.normalize();
    }

    // ---- touching ----

    /**
     * How far the segment a-b passes from the box (0 inside it), where along a-b (0..1) that is, and the point
     * of the box nearest it. The distance along a segment to a box is convex, so its least is found exactly.
     */
    public static double[] near(Box bx, Vec3d a, Vec3d b) {
        double[] la = local(bx, a), lb = local(bx, b);
        double lo = 0, hi = 1;
        for (int i = 0; i < 40; i++) {
            double m1 = lo + (hi - lo) / 3, m2 = hi - (hi - lo) / 3;
            if (dist(bx, la, lb, m1) <= dist(bx, la, lb, m2)) hi = m2;
            else lo = m1;
        }
        double t = (lo + hi) / 2;
        double x = la[0] + (lb[0] - la[0]) * t, y = la[1] + (lb[1] - la[1]) * t, z = la[2] + (lb[2] - la[2]) * t;
        double cx = MathHelper.clamp(x, -bx.hx(), bx.hx()), cy = MathHelper.clamp(y, -bx.hy(), bx.hy()), cz = MathHelper.clamp(z, -bx.hz(), bx.hz());
        Vec3d onBox = bx.c().add(bx.ax().multiply(cx)).add(bx.ay().multiply(cy)).add(bx.az().multiply(cz));
        return new double[] {dist(bx, la, lb, t), t, onBox.x, onBox.y, onBox.z};
    }

    private static double[] local(Box bx, Vec3d p) {
        Vec3d d = p.subtract(bx.c());
        return new double[] {d.dotProduct(bx.ax()), d.dotProduct(bx.ay()), d.dotProduct(bx.az())};
    }

    private static double dist(Box bx, double[] la, double[] lb, double t) {
        double x = la[0] + (lb[0] - la[0]) * t, y = la[1] + (lb[1] - la[1]) * t, z = la[2] + (lb[2] - la[2]) * t;
        double dx = Math.max(0, Math.abs(x) - bx.hx()), dy = Math.max(0, Math.abs(y) - bx.hy()), dz = Math.max(0, Math.abs(z) - bx.hz());
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** The first part a strike from `from` towards `to` (no further than reach) meets, a fist's width included; null if it misses. */
    public static Hit trace(Entity target, float td, Vec3d from, Vec3d to, double reach) {
        Vec3d dir = to.subtract(from);
        double len = dir.length();
        if (len < 1e-4) return null;
        Vec3d end = from.add(dir.multiply(reach / len));
        Hit best = null;
        for (Box bx : of(target, td)) {
            double[] n = near(bx, from, end);
            if (n[0] > 0.06) continue;
            if (best == null || n[1] < best.along) best = new Hit(bx.part(), new Vec3d(n[2], n[3], n[4]), n[1]);
        }
        return best;
    }

    public record Contact(Entity entity, Hit hit) { }

    /**
     * The first body among others that a moving limb (from a to b, its thickness r) touches: any part of
     * anyone, whoever it was aimed at. null if it touches nobody.
     */
    public static Contact sweep(Iterable<Entity> others, float td, Vec3d a, Vec3d b, double r) {
        Contact best = null;
        for (Entity e : others) {
            for (Box bx : of(e, td)) {
                double[] n = near(bx, a, b);
                if (n[0] > r) continue;
                if (best == null || n[1] < best.hit.along()) best = new Contact(e, new Hit(bx.part(), new Vec3d(n[2], n[3], n[4]), n[1]));
            }
        }
        return best;
    }

    /** The first body along a strike's line from `from` towards `to` (up to reach), among others. */
    public static Contact traceAll(Iterable<Entity> others, float td, Vec3d from, Vec3d to, double reach) {
        Vec3d dir = to.subtract(from);
        double len = dir.length();
        if (len < 1e-4) return null;
        return sweep(others, td, from, from.add(dir.multiply(reach / len)), 0.06);
    }
}
