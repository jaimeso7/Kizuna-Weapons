package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.particle.DustParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;

/**
 * Creative flight, for the look of it: a soft trail of vapour behind anyone flying at speed (from the
 * feet, hanging in the air a moment and thinning away like a jet's contrail), and taking off into flight
 * at a run, a burst: the speed thrown on along where you look, a ring of air bursting out round you and
 * the view punching out with it (a soft whoosh, no bang).
 */
public final class FlightFx {
    private FlightFx() {}

    private static final DustParticleEffect VAPOUR = new DustParticleEffect(new Vector3f(0.92f, 0.95f, 1.0f), 1.1f);
    private static final DustParticleEffect VAPOUR_FAINT = new DustParticleEffect(new Vector3f(0.85f, 0.9f, 0.98f), 0.7f);
    private static final Map<Integer, Vec3d> LAST = new HashMap<>();
    private static boolean wasFlying;
    private static double runSpeed;
    /** The view's punch out from a burst (decays). */
    static float kick;

    public static void tick(MinecraftClient mc) {
        kick *= 0.9f;
        if (mc.world == null || mc.player == null) {
            LAST.clear();
            return;
        }
        burst(mc.player);
        for (AbstractClientPlayerEntity pl : mc.world.getPlayers()) {
            boolean me = pl == mc.player;
            boolean flying = me ? pl.getAbilities().flying && !pl.isSpectator()
                : pl.isCreative() && !pl.isOnGround() && !pl.isFallFlying() && !pl.hasVehicle() && !pl.isTouchingWater() && pl.getY() - pl.prevY > -0.45;
            Vec3d now = pl.getPos();
            Vec3d was = LAST.put(pl.getId(), now);
            if (!flying || was == null || pl.isInvisible()) continue;
            Vec3d d = now.subtract(was);
            double sp = d.length();
            if (sp < 0.28 || sp > 6) continue;
            // From the feet, which trail behind (the body's flat out at speed), a little apart.
            Vec3d dir = d.multiply(1 / sp);
            Vec3d side = new Vec3d(-dir.z, 0, dir.x);
            if (side.lengthSquared() < 1e-4) side = new Vec3d(1, 0, 0);
            side = side.normalize();
            Vec3d tail = now.add(0, 0.55, 0).subtract(dir.multiply(1.0));
            Vec3d tailWas = was.add(0, 0.55, 0).subtract(dir.multiply(1.0));
            int n = Math.min(6, 1 + (int) (sp * 3));
            boolean thick = sp > 0.55;
            for (int i = 0; i < n; i++) {
                double k = (i + 0.5) / n;
                Vec3d c = tailWas.lerp(tail, k);
                for (int s = -1; s <= 1; s += 2) {
                    Vec3d q = c.add(side.multiply(0.12 * s));
                    mc.world.addParticle(thick ? VAPOUR : VAPOUR_FAINT, q.x, q.y, q.z, 0, 0, 0);
                }
            }
        }
        if (LAST.size() > 256) LAST.clear();
    }

    /** Taking off into flight at a run: thrown on with the speed, a ring of air bursting out round you. */
    private static void burst(ClientPlayerEntity p) {
        boolean flying = p.getAbilities().flying && !p.isSpectator();
        double hs = Math.hypot(p.getX() - p.prevX, p.getZ() - p.prevZ);
        if (!flying) runSpeed = p.isSprinting() ? Math.max(hs, runSpeed * 0.8) : 0;
        if (flying && !wasFlying && runSpeed > 0.2) {
            Vec3d look = p.getRotationVector();
            Vec3d flat = Vec3d.fromPolar(0, p.getYaw());
            Vec3d go = look.multiply(0.6).add(flat.multiply(0.4)).normalize().multiply(MathHelper.clamp(runSpeed * 4.5, 1.2, 2.2));
            p.setVelocity(go.x, Math.max(go.y, 0.25), go.z);
            kick = 1;
            ImpactFrames.jolt(0, -2, 0.4f);
            p.getWorld().playSound(p.getX(), p.getY(), p.getZ(), net.minecraft.sound.SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, net.minecraft.sound.SoundCategory.PLAYERS, 0.45f, 0.55f, false);
            p.getWorld().playSound(p.getX(), p.getY(), p.getZ(), net.minecraft.sound.SoundEvents.ITEM_ELYTRA_FLYING, net.minecraft.sound.SoundCategory.PLAYERS, 0.15f, 1.6f, false);
            // The ring: round you, across the way you're going.
            Vec3d ax = go.normalize();
            Vec3d u = Math.abs(ax.y) > 0.9 ? new Vec3d(1, 0, 0) : ax.crossProduct(new Vec3d(0, 1, 0)).normalize();
            Vec3d w = ax.crossProduct(u).normalize();
            Vec3d c = p.getPos().add(0, 0.9, 0);
            for (int i = 0; i < 28; i++) {
                double a = i / 28.0 * Math.PI * 2;
                Vec3d r = u.multiply(Math.cos(a)).add(w.multiply(Math.sin(a)));
                Vec3d q = c.add(r.multiply(0.6));
                Vec3d v = r.multiply(0.35).subtract(ax.multiply(0.05));
                p.getWorld().addParticle(ParticleTypes.CLOUD, q.x, q.y, q.z, v.x, v.y, v.z);
            }
        }
        wasFlying = flying;
    }
}
