package net.pglol.kata;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;

/**
 * Grappling.
 *
 * The chokehold: grab someone close in front of you (G) and you've an arm round their neck, them held in
 * front of you. They fight it: their grip (how much of it they're holding off) climbs with every click and
 * your squeeze wears it down. Strike them in the side or the leg (left click) and it drops hard; dazed from
 * a concussion they start weak. Clicked all the way up, they break out and you're left off balance. Or
 * throw them off (right click): no harm done, only distance.
 *
 * Worn down under 40%, they can be taken (G): a drag. You've them by the head, the body limp and trailing;
 * slam them down (left click, twice at most) or throw them where you look (right click, the angle is
 * yours), until the drag's hold runs out (it drains, and faster for each slam).
 *
 * Holding someone, you move slowly; held, you go where you're held. The one holding is at the advantage,
 * but every grip can be fought.
 */
public final class Grapple {
    private Grapple() {}

    public static final int CHOKE = 1, DRAG = 2;
    public static final float SUBMIT = 0.4f;

    static final class Hold {
        final LivingEntity by, held;
        int phase = CHOKE, since, slams, lastHit, lastStruggle, slamAt = -1, lastSlip = -99, lastElbow = -99;
        float grip, drag = 1;

        Hold(LivingEntity by, LivingEntity held, float grip, int now) {
            this.by = by;
            this.held = held;
            this.grip = grip;
            this.since = now;
        }
    }

    /** By the one holding (entity id). */
    private static final Map<Integer, Hold> HOLDS = new HashMap<>();

    static Hold holding(LivingEntity e) {
        return HOLDS.get(e.getId());
    }

    static Hold heldIn(LivingEntity e) {
        for (Hold h : HOLDS.values()) if (h.held == e) return h;
        return null;
    }

    /** What a hold looks like from the one holding: its phase (0 none, CHOKE, DRAG), how far they're worn down, slams so far. */
    public static int phaseOf(LivingEntity by) {
        Hold h = holding(by);
        return h == null ? 0 : h.phase;
    }

    public static float gripOf(LivingEntity by) {
        Hold h = holding(by);
        return h == null ? 1 : h.grip;
    }

    public static int slamsOf(LivingEntity by) {
        Hold h = holding(by);
        return h == null ? 0 : h.slams;
    }

    public static int heldFor(LivingEntity by) {
        Hold h = holding(by);
        return h == null ? 0 : by.getServer().getTicks() - h.since;
    }

    public static boolean busy(LivingEntity e) {
        return holding(e) != null || heldIn(e) != null;
    }

    /** G: grab whoever's in front (an entity id); holding, take them into a drag (worn down) or let go. */
    static void clinch(ServerPlayerEntity p, int target) {
        clinch(p, p.getWorld().getEntityById(target) instanceof LivingEntity t ? t : null);
    }

    /** Anyone (a player, or an NPC fighter) grabbing t, or, holding, taking them into a drag or letting go. */
    public static void clinch(LivingEntity p, LivingEntity target) {
        Hold h = holding(p);
        int now = p.getServer().getTicks();
        if (h != null) {
            if (h.phase == CHOKE && h.grip < SUBMIT) {
                h.phase = DRAG;
                h.drag = 1;
                h.since = now;
                // Limp: a real ragdoll, held up by the head (each game pins it to the holder's hand).
                Fighting.knockdown(h.held, new Vec3d(0, 0.05, 0));
                sound(h.held, SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK, 0.7f);
                announce(h);
            } else release(h, false);
            return;
        }
        LivingEntity t = target;
        if (heldIn(p) != null || t == null || t == p || !t.isAlive()) return;
        // (Down on the ground the body lies where it flew, not where its box was left: judged generously.)
        boolean lying = (t instanceof Dummy dd && dd.down() > 0) || Fighting.lying(t, 80, 30); // (or their body's ragdoll streamed lately: lying, getting up)
        if (busy(t) || p.squaredDistanceTo(t) > (lying ? 7.0 * 7.0 : 2.0 * 2.0) || Meditation.untouchable(t)) return;
        if (t instanceof ServerPlayerEntity tp && (tp.isCreative() || tp.isSpectator())) return;
        // Down on the ground: picked up by the collar, limp, straight into a drag.
        boolean downed = lying;
        if (downed) {
            if (now < NO_GRAB.getOrDefault(p.getId(), 0)) return;
            Hold hd = new Hold(p, t, 0.3f, now);
            hd.phase = DRAG;
            hd.drag = 1;
            hd.since = now;
            HOLDS.put(p.getId(), hd);
            Fighting.settle(t); // nothing still owed it from before (a push, a float) flings it out of the hold
            Fighting.knockdown(t, new Vec3d(0, 0.05, 0));
            Meditation.combat(p);
            Meditation.combat(t);
            sound(t, SoundEvents.ITEM_ARMOR_EQUIP_LEATHER.value(), 1.0f);
            announce(hd);
            return;
        }
        // No grabbing again straight after a hold (either of them): a grab is an opening taken, not a
        // lock kept on someone.
        if (now < NO_GRAB.getOrDefault(p.getId(), 0) || now < NO_GRAB.getOrDefault(t.getId(), 0)) return;
        // A raised guard pushes a grab off: the reach is caught and shoved away, and you're left open.
        if (Fighting.guarding(t)) {
            Vec3d back = p.getPos().subtract(t.getPos()).multiply(1, 0, 1);
            back = back.lengthSquared() > 1e-4 ? back.normalize() : Vec3d.ZERO;
            p.setVelocity(back.multiply(0.35).add(0, 0.05, 0));
            p.velocityModified = true;
            Fighting.stagger(p, 12);
            NO_GRAB.put(p.getId(), now + 40); // pushed off: not straight back in
            sound(t, SoundEvents.ITEM_SHIELD_BLOCK, 1.3f);
            return;
        }
        Vec3d face = Vec3d.fromPolar(0, p.getYaw()), to = t.getPos().subtract(p.getPos()).multiply(1, 0, 1);
        if (to.lengthSquared() > 1e-4 && to.normalize().dotProduct(face) < 0.3) return; // in front of you
        // From behind they're caught worse; dazed, worse still.
        Vec3d theirs = Vec3d.fromPolar(0, t.getYaw());
        boolean behind = theirs.dotProduct(face) > 0.3;
        float grip = (behind ? 0.5f : 0.62f) * (Fighting.dazed(t) ? 0.6f : 1);
        Hold h2 = new Hold(p, t, grip, now);
        HOLDS.put(p.getId(), h2);
        Fighting.settle(t); // nothing still owed it from before (a push, a float) flings it out of the hold
        Meditation.combat(p);
        Meditation.combat(t);
        sound(t, SoundEvents.ITEM_ARMOR_EQUIP_LEATHER.value(), 1.0f);
        announce(h2);
    }

    /** Left click holding: a strike to the side or leg (the grip drops); in a drag, a slam. */
    public static void hit(LivingEntity p, int part) {
        Hold h = holding(p);
        int now = p.getServer().getTicks();
        if (h == null || now - h.lastHit < (h.phase == DRAG ? 20 : 10) || h.slamAt >= 0) return;
        h.lastHit = now;
        if (h.phase == CHOKE) {
            h.grip = Math.max(0, h.grip - 0.13f);
            h.held.timeUntilRegen = 0;
            h.held.damage(p instanceof ServerPlayerEntity sp ? p.getDamageSources().playerAttack(sp) : p.getDamageSources().mobAttack(p), part == 1 ? 0.25f : 0.3f); // a short dig to loosen them, not a beating
            Fighting.relayAround(h.held, KataNet.HIT, (part == 1 ? Fighting.Part.LEG : Fighting.Part.TORSO).ordinal() | Fighting.Path.HOOK.ordinal() << 2);
            sound(h.held, SoundEvents.ENTITY_PLAYER_ATTACK_STRONG, 1.1f);
        } else {
            if (h.slams >= 2) return;
            // Lifted overhead and brought down: it lands (the damage, the dust) as the arm comes down.
            h.slams++;
            h.slamAt = now;
            sound(h.held, SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, 0.6f);
        }
        Fighting.relayAround(p, KataNet.CLINCH_HIT, h.phase);
        send(h);
    }

    /** Ticks from the slam's start to the body hitting the ground (the client's arc lands then too). */
    static final int SLAM_LAND = 11;

    private static void slamLands(Hold h) {
        LivingEntity by = h.by, t = h.held;
        h.slamAt = -1;
        if (h.slams >= 2) {
            // The second one finishes it: driven into the ground and left there, stuck in it, the ground
            // broken under them (no carrying on with the drag).
            t.timeUntilRegen = 0;
            if (by instanceof ServerPlayerEntity sp) t.damage(sp.getDamageSources().playerAttack(sp), 3f);
            else t.damage(by.getDamageSources().mobAttack(by), 3f);
            Fighting.relayAround(t, KataNet.HIT, Fighting.Part.TORSO.ordinal() | Fighting.Path.OVERHAND.ordinal() << 2 | 1 << 8 | 2 << 9);
            release(h, true);
            Fighting.knockdown(t, new Vec3d(0, -0.6, 0));
            if (t instanceof Dummy d) d.embed();
            Fighting.tell(t, KataNet.EMBED, 0);
            if (t.getWorld() instanceof net.minecraft.server.world.ServerWorld sw) {
                var below = net.minecraft.util.math.BlockPos.ofFloored(t.getX(), t.getY() - 0.2, t.getZ());
                Walls.crater(sw, below, t.getPos(), 0.9f, by);
            }
            sound(t, SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK, 0.5f);
            sound(t, SoundEvents.ENTITY_GENERIC_EXPLODE.value(), 1.4f);
            return;
        }
        h.drag -= 0.35f;
        t.timeUntilRegen = 0;
        if (by instanceof ServerPlayerEntity sp) t.damage(sp.getDamageSources().playerAttack(sp), 2f);
        else t.damage(by.getDamageSources().mobAttack(by), 2f);
        Fighting.relayAround(t, KataNet.HIT, Fighting.Part.TORSO.ordinal() | Fighting.Path.OVERHAND.ordinal() << 2 | 1 << 8 | 2 << 9);
        Vec3d at = by.getPos().add(Vec3d.fromPolar(0, by.getYaw()).multiply(1.1));
        if (t.getWorld() instanceof net.minecraft.server.world.ServerWorld sw) {
            sw.spawnParticles(net.minecraft.particle.ParticleTypes.POOF, at.x, by.getY() + 0.1, at.z, 16, 0.45, 0.05, 0.45, 0.04);
            var below = net.minecraft.util.math.BlockPos.ofFloored(at.x, by.getY() - 0.5, at.z);
            sw.spawnParticles(new net.minecraft.particle.BlockStateParticleEffect(net.minecraft.particle.ParticleTypes.BLOCK, sw.getBlockState(below)), at.x, by.getY() + 0.1, at.z, 30, 0.5, 0.05, 0.5, 0.15);
        }
        sound(t, SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK, 0.6f);
        sound(t, SoundEvents.ENTITY_GENERIC_EXPLODE.value(), 1.8f);
        send(h);
        if (h.drag <= 0) release(h, false);
    }

    /** Right click held, then a left click (held to charge it, power 0..100): throw them. Out of a chokehold just away
     *  from you (no harm); out of a drag where you look, as hard as it was charged. */
    public static void throwThem(LivingEntity p, int pitchDeg, int power) {
        Hold h = holding(p);
        if (h == null || h.slamAt >= 0) return;
        float k = MathHelper.clamp(power / 100f, 0, 1);
        Fighting.relayAround(p, KataNet.CLINCH_HIT, 3); // the throwing arm swings through
        Vec3d look = Vec3d.fromPolar(MathHelper.clamp(p.getPitch(), -60, 30), p.getYaw());
        LivingEntity t = h.held;
        boolean drag = h.phase == DRAG;
        release(h, true);
        if (drag) {
            // Limp and flying, as far as it was wound up: into a wall, it hits the wall.
            Vec3d v = look.multiply(0.85 + 1.1 * k).add(0, 0.25 + 0.3 * k, 0);
            Fighting.knockdown(t, v, 1.95, 0.85);
            t.timeUntilRegen = 0;
            t.damage(p instanceof ServerPlayerEntity sp ? p.getDamageSources().playerAttack(sp) : p.getDamageSources().mobAttack(p), 1f + 1.5f * k);
        } else {
            Vec3d away = new Vec3d(look.x, 0, look.z).normalize().multiply(0.7).add(0, 0.2, 0);
            t.setVelocity(away);
            t.velocityModified = true;
        }
        sound(t, SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, 0.8f);
    }

    /** The held one, clicking: fighting the grip. */
    /**
     * The held one's ways out (kind): 0 a click (fighting the grip a little each time); 1 a slip (the
     * dodge key: worked half loose, out in one go; too tight, it only loosens it a little); 2 an elbow
     * back into them (the guard key: loosens it a lot and hurts them, once a second).
     */
    static void struggle(ServerPlayerEntity p, int kind) {
        Hold h = heldIn(p);
        if (h == null || h.phase != CHOKE) return;
        int now = p.getServer().getTicks();
        if (kind == 1) {
            if (now - h.lastSlip < 20) return;
            h.lastSlip = now;
            if (h.grip >= 0.5f) {
                breakOut(h);
                return;
            }
            h.grip = Math.min(1, h.grip + 0.08f);
            send(h);
            return;
        }
        if (kind == 2) {
            if (now - h.lastElbow < 24) return;
            h.lastElbow = now;
            h.grip = Math.min(1, h.grip + 0.17f);
            h.by.timeUntilRegen = 0;
            h.by.damage(p.getDamageSources().playerAttack(p), 0.8f);
            Fighting.relayAround(h.by, KataNet.HIT, Fighting.Part.TORSO.ordinal() | Fighting.Path.ELBOW.ordinal() << 2);
            sound(h.by, SoundEvents.ENTITY_PLAYER_ATTACK_STRONG, 0.9f);
            send(h);
            if (h.grip >= 1) breakOut(h);
            return;
        }
        struggle(p);
    }

    static void struggle(ServerPlayerEntity p) {
        Hold h = heldIn(p);
        int now = p.getServer().getTicks();
        if (h == null || h.phase != CHOKE || now - h.lastStruggle < 2) return;
        h.lastStruggle = now;
        h.grip = Math.min(1, h.grip + (Fighting.dazed(p) ? 0.028f : 0.042f));
        send(h);
        if (h.grip >= 1) breakOut(h);
    }

    private static void breakOut(Hold h) {
        LivingEntity by = h.by, t = h.held;
        release(h, true);
        Vec3d away = t.getPos().subtract(by.getPos()).multiply(1, 0, 1);
        away = away.lengthSquared() > 1e-4 ? away.normalize() : Vec3d.fromPolar(0, by.getYaw());
        t.setVelocity(away.multiply(0.45).add(0, 0.15, 0));
        t.velocityModified = true;
        Fighting.stagger(by, 22); // left off balance
        sound(t, SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK, 1.3f);
    }

    /** Whatever hold e is in (holding or held), let go. */
    public static void letGo(LivingEntity e) {
        Hold h = holding(e);
        if (h == null) h = heldIn(e);
        if (h != null) release(h, true);
    }

    /** Not grabbing (or being grabbed) again before this server tick, by entity. */
    private static final Map<Integer, Integer> NO_GRAB = new HashMap<>();

    static void release(Hold h, boolean quiet) {
        HOLDS.remove(h.by.getId());
        if (h.by.getServer() != null) {
            int now = h.by.getServer().getTicks();
            NO_GRAB.put(h.by.getId(), now + 90);
            NO_GRAB.put(h.held.getId(), now + 70); // the one let go gets to recover
            if (NO_GRAB.size() > 512) NO_GRAB.clear();
        }
        Fighting.relayAround(h.by, KataNet.HOLD, -1);
        if (h.held instanceof ServerPlayerEntity sp && ServerPlayNetworking.canSend(sp, KataNet.FightOf.ID))
            ServerPlayNetworking.send(sp, new KataNet.FightOf(h.by.getId(), KataNet.HOLD, -1));
        if (!quiet && h.phase == DRAG) Fighting.knockdown(h.held, new Vec3d(0, 0.02, 0)); // let drop
    }

    private static void announce(Hold h) {
        int a = h.held.getId() | h.phase << 28;
        Fighting.relayAround(h.by, KataNet.HOLD, a);
        if (h.held instanceof ServerPlayerEntity sp && ServerPlayNetworking.canSend(sp, KataNet.FightOf.ID))
            ServerPlayNetworking.send(sp, new KataNet.FightOf(h.by.getId(), KataNet.HOLD, a));
        send(h);
    }

    /** The grip bars, to the two in it. */
    private static void send(Hold h) {
        int v = Math.round(h.grip * 100) | Math.round(Math.max(0, h.drag) * 100) << 8 | h.phase << 16 | h.slams << 20;
        for (LivingEntity e : new LivingEntity[] {h.by, h.held})
            if (e instanceof ServerPlayerEntity sp && ServerPlayNetworking.canSend(sp, KataNet.FightOf.ID))
                ServerPlayNetworking.send(sp, new KataNet.FightOf(h.by.getId(), KataNet.GRIP, v));
    }

    private static void sound(LivingEntity e, net.minecraft.sound.SoundEvent s, float pitch) {
        e.getWorld().playSound(null, e.getX(), e.getY(), e.getZ(), s, SoundCategory.PLAYERS, 0.9f, pitch);
    }

    /** Every tick: the held one kept where they're held; the squeeze wears the grip; the drag runs down. */
    static void tick(MinecraftServer server) {
        if (HOLDS.isEmpty()) return;
        int now = server.getTicks();
        for (Hold h : new java.util.ArrayList<>(HOLDS.values())) {
            LivingEntity by = h.by, t = h.held;
            if (!by.isAlive() || !t.isAlive() || by.isRemoved() || t.isRemoved() || by.getWorld() != t.getWorld() || by.squaredDistanceTo(t) > 4 * 4) {
                release(h, true);
                continue;
            }
            Vec3d fwd = Vec3d.fromPolar(0, by.getYaw()), right = new Vec3d(-fwd.z, 0, fwd.x);
            // Choked: right up against the chest. Dragged: at your side and trailing, out of your way.
            Vec3d spot = h.phase == CHOKE ? by.getPos().add(fwd.multiply(1.15)) : by.getPos().add(fwd.multiply(-0.8)).add(right.multiply(0.7));
            if (h.slamAt >= 0) {
                // The slam: the body goes up over the holder and down in front.
                spot = by.getPos().add(fwd.multiply(now - h.slamAt < 8 ? 0 : 1.1));
                if (now - h.slamAt >= SLAM_LAND) slamLands(h);
                if (!HOLDS.containsKey(by.getId())) continue;
            }
            if (h.phase == DRAG && t instanceof Dummy d) d.keepDown(10);
            Vec3d v = spot.subtract(t.getPos()).multiply(0.5);
            if (v.length() > 0.7) v = v.normalize().multiply(0.7);
            t.setVelocity(v.x, h.phase == CHOKE ? Math.min(t.getVelocity().y, 0.0) : Math.min(t.getVelocity().y, 0.1), v.z);
            t.velocityModified = true;
            t.fallDistance = 0;
            if (h.phase == CHOKE) {
                t.setYaw(by.getYaw());
                t.setHeadYaw(by.getYaw());
                t.setBodyYaw(by.getYaw());
                // The squeeze.
                h.grip -= 0.0028f;
                // A dummy fights it too (slowly: you've time to work it).
                if (t instanceof Dummy && now % 5 == 0) h.grip += 0.011f + t.getRandom().nextFloat() * 0.011f;
                if (now % 40 == 0) {
                    t.timeUntilRegen = 0;
                    t.damage(t.getDamageSources().generic(), 0.3f);
                }
                h.grip = MathHelper.clamp(h.grip, 0, 1);
                if (h.grip >= 1) {
                    breakOut(h);
                    continue;
                }
            } else {
                h.drag -= 0.0045f;
                if (h.drag <= 0) {
                    release(h, false);
                    continue;
                }
            }
            if (now % 4 == 0) send(h);
        }
    }
}
