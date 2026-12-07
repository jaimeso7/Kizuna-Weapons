package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.network.OtherClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.pglol.kata.Dummy;
import net.pglol.kata.rig.Pose;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Deaths that look like deaths: no red flash, no tipping over sideways. The moment a fighter (a player or an
 * NPC) dies, the one who died is hidden and a body is left in their place, limp from the pose they were in,
 * carried on by the blow that killed them (a ragdoll, never getting up). It lies where it falls a while,
 * then fades away into the ground in a drift of ash. Every screen does the same from the same moment and the
 * same blow, so everyone sees much the same fall.
 */
public final class Corpses {
    private Corpses() {}

    /** How long a body lies (s), and how long its fade takes at the end. */
    static final float LIE = 10, FADE = 3;

    private static final class Body {
        final Entity e;
        final long born = System.nanoTime();
        long last = System.nanoTime();
        /** Who died; where the body's points are told about (the same for every screen); whether this game is
         *  the one that tells (the one who died, or who killed a fighter), and what it last heard if not. */
        int dead;
        Vec3d anchor = Vec3d.ZERO;
        boolean owner;
        short[] heard;
        long heardAt;
        Vec3d heardAnchor;
        int sendTicks;
        Body(Entity e) {
            this.e = e;
        }
    }

    /** A body's points told before this screen had made the body (dead id -> {anchor, points}). */
    private static final Map<Integer, Object[]> EARLY = new HashMap<>();

    /** Another game's word on where a dead body lies and how. */
    static void heard(int dead, Vec3d anchor, short[] pts) {
        for (Body b : BODIES.values()) {
            if (b.dead != dead || b.owner) continue;
            b.heard = pts;
            b.heardAnchor = anchor;
            b.heardAt = System.nanoTime();
            return;
        }
        EARLY.put(dead, new Object[] {anchor, pts, System.nanoTime()});
        if (EARLY.size() > 32) EARLY.clear();
    }

    private static final Map<Integer, Body> BODIES = new HashMap<>();
    /** The ones who died, hidden (their bodies stand in for them) until they're gone or back. */
    private static final Set<Integer> HIDDEN = new HashSet<>();
    private static int nextId = -1_000_000;

    public static boolean is(int id) {
        return BODIES.containsKey(id);
    }

    public static boolean hidden(int id) {
        return HIDDEN.contains(id);
    }

    /** Every tick: a body for each fighter who's just died; the old ones fade and go. */
    static void tick(MinecraftClient mc) {
        ClientWorld w = mc.world;
        if (w == null) {
            BODIES.clear();
            HIDDEN.clear();
            return;
        }
        for (Entity e : w.getEntities()) {
            if (!(e instanceof AbstractClientPlayerEntity || e instanceof Dummy) || is(e.getId())) continue;
            LivingEntity l = (LivingEntity) e;
            if (l.isAlive()) {
                HIDDEN.remove(e.getId()); // back (a respawn): seen again
                continue;
            }
            if (HIDDEN.contains(e.getId()) || l.deathTime > 3) continue;
            spawn(w, l);
        }
        long now = System.nanoTime();
        for (Iterator<Map.Entry<Integer, Body>> it = BODIES.entrySet().iterator(); it.hasNext(); ) {
            Body b = it.next().getValue();
            float age = (now - b.born) / 1e9f;
            Ragdoll r = b.e instanceof LivingEntity le ? Ragdoll.of(le) : null;
            // Its time: it comes apart, pixel by pixel, into embers and ash (see Dissolve), and is gone.
            if (age > LIE && r != null && !b.e.isRemoved() && b.e instanceof LivingEntity le) {
                Dissolve.depart(le, 1, 1.9f);
                Ragdoll.stop(le);
                w.removeEntity(b.e.getId(), Entity.RemovalReason.DISCARDED);
                it.remove();
                continue;
            }
            if (age > LIE + FADE || r == null || b.e.isRemoved()) {
                if (r != null) Ragdoll.stop((LivingEntity) b.e);
                if (!b.e.isRemoved()) w.removeEntity(b.e.getId(), Entity.RemovalReason.DISCARDED);
                it.remove();
                continue;
            }
            // The one game that owns this body tells the rest where it is, until it's come to rest.
            if (b.owner && r != null && ++b.sendTicks % 2 == 0 && age < 8 && !r.frozen()
                && net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.canSend(net.pglol.kata.KataNet.Corpse.ID))
                net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.send(new net.pglol.kata.KataNet.Corpse(b.dead, b.anchor.x, b.anchor.y, b.anchor.z, r.pack(b.anchor)));
            if (b.owner && r != null && r.frozen() && b.sendTicks >= 0) {
                b.sendTicks = -1000; // (once more, at rest: the last word on it)
                if (net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.canSend(net.pglol.kata.KataNet.Corpse.ID))
                    net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.send(new net.pglol.kata.KataNet.Corpse(b.dead, b.anchor.x, b.anchor.y, b.anchor.z, r.pack(b.anchor)));
            }
            // Keep the body's entity with the body (light, sound and culling go by it).
            Vec3d pel = r.pelvis();
            b.e.setPosition(pel.x, pel.y - 0.7, pel.z);
            // The fade: it settles down into the ground, a drift of ash and dust lifting off it.
            if (age > LIE) {
                float f = (age - LIE) / FADE;
                if (w.random.nextFloat() < 0.6f) {
                    Vec3d at = pel.add((w.random.nextDouble() - 0.5) * 0.9, (w.random.nextDouble() - 0.3) * 0.3, (w.random.nextDouble() - 0.5) * 0.9);
                    w.addParticle(w.random.nextBoolean() ? ParticleTypes.WHITE_ASH : ParticleTypes.ASH, at.x, at.y, at.z, 0, 0.02 + 0.03 * f, 0);
                    if (w.random.nextFloat() < 0.15f) w.addParticle(ParticleTypes.SMOKE, at.x, at.y, at.z, 0, 0.01, 0);
                }
            }
        }
        if (BODIES.size() > 16) { // (a battlefield: the oldest go first)
            Body oldest = null;
            for (Body b : BODIES.values()) if (oldest == null || b.born < oldest.born) oldest = b;
            if (oldest != null) {
                if (oldest.e instanceof LivingEntity le) {
                    Dissolve.depart(le, 1, 2.0f);
                    Ragdoll.stop(le);
                }
                w.removeEntity(oldest.e.getId(), Entity.RemovalReason.DISCARDED);
                BODIES.remove(oldest.e.getId());
            }
        }
    }

    /** The body left by one who's just died: dressed as they were, limp from their last pose, flung by the blow. */
    private static void spawn(ClientWorld w, LivingEntity dead) {
        float by = dead.bodyYaw;
        Pose last = dead instanceof AbstractClientPlayerEntity p ? Animator.pose(p, 1) : DummyAnim.current((Dummy) dead, 1);
        LivingEntity body;
        if (dead instanceof AbstractClientPlayerEntity p) {
            // A body of its own (its own id), not a second you: the world doesn't take it for the living
            // player (no name over it, not someone near you to add), dressed in their skin.
            com.mojang.authlib.GameProfile gp = new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), p.getGameProfile().getName());
            net.minecraft.client.util.SkinTextures skin = p.getSkinTextures();
            body = new OtherClientPlayerEntity(w, gp) {
                @Override
                public net.minecraft.client.util.SkinTextures getSkinTextures() {
                    return skin;
                }
            };
        } else {
            Dummy d = new Dummy(net.pglol.kata.KataEntities.DUMMY, w);
            if (dead.hasCustomName()) d.setCustomName(dead.getCustomName());
            body = d;
        }
        for (EquipmentSlot s : EquipmentSlot.values()) body.equipStack(s, dead.getEquippedStack(s).copy());
        body.setId(nextId--);
        body.refreshPositionAndAngles(dead.getX(), dead.getY(), dead.getZ(), dead.getYaw(), dead.getPitch());
        body.setBodyYaw(by);
        body.prevBodyYaw = by;
        body.setHeadYaw(dead.getHeadYaw());
        body.setNoGravity(true);
        w.addEntity(body);
        Body nb = new Body(body);
        nb.dead = dead.getId();
        nb.anchor = dead.getPos();
        MinecraftClient mc = MinecraftClient.getInstance();
        nb.owner = dead == mc.player || Fight.killedByMe(dead.getId());
        Object[] early = EARLY.remove(dead.getId());
        if (early != null && !nb.owner) {
            nb.heardAnchor = (Vec3d) early[0];
            nb.heard = (short[]) early[1];
            nb.heardAt = (long) early[2];
        }
        BODIES.put(body.getId(), nb);
        HIDDEN.add(dead.getId());
        // Limp from the last pose, carried on by the blow (its speed, a little more: a body that dies falls hard).
        Vec3d v = dead.getVelocity();
        Vec3d fling = new Vec3d(v.x, Math.max(v.y, 0) + 0.05, v.z).multiply(20 * 1.15);
        Ragdoll.nextCombat = true;
        Ragdoll.start(body, last == null ? new Pose() : last, by, fling);
        Ragdoll r = Ragdoll.of(body);
        if (r != null) {
            r.followsOwner = true; // never gets up: only its own physics, until it fades
            r.rollsOnLanding = true;
            r.layOut();
        }
        Ragdoll.stop(dead);
    }

    /** The body's pose this frame: its ragdoll, stepped, sinking into the ground at the end. */
    static Pose pose(LivingEntity e, float td) {
        Body b = BODIES.get(e.getId());
        Ragdoll r = Ragdoll.of(e);
        if (b == null || r == null) return new Pose();
        long now = System.nanoTime();
        float dt = MathHelper.clamp((now - b.last) / 1e9f, 0, 0.1f);
        b.last = now;
        float age = (now - b.born) / 1e9f;
        if (age < LIE) {
            r.step(e.getWorld(), dt);
            // Told by the body's own game: drawn towards where it has it; once it stops telling (at rest), put
            // exactly there and left (every screen the same).
            if (!b.owner && b.heard != null) {
                if (System.nanoTime() - b.heardAt < 600_000_000L) r.match(b.heard, b.heardAnchor, 0.35f);
                else if (!r.frozen()) r.settleAs(b.heard, b.heardAnchor);
            }
            // Down on the ground it stays where it fell: no slow slide across it.
            if (age > 0.25f && r.supported(e.getWorld())) r.damp((float) Math.pow(0.02, dt));
        }
        else r.sink(dt * 0.22);
        return r.pose(e, e.getLerpedPos(td), e.bodyYaw, td);
    }
}
