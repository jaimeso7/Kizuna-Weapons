package com.example.raijin;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LightningEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.pglol.kata.api.KataAddon;
import net.pglol.kata.api.KataApi;

import java.util.ArrayList;
import java.util.List;

/**
 * Raijin: an example power mod on Kata Core. Everything players see of it (the trees on the Arts tab,
 * the abilities, the animations) is data in resources/kata/. This class is what the abilities DO, on the
 * server, and the progression that feeds them. Copy it, rename it, make it yours.
 *
 * The parts of a power mod, and where each lives here:
 *  1. Actives: KataApi.onUse(id, ...) below. Kata Core checks it's learned, slotted and off cooldown,
 *     plays its "anim", then calls you. Return true if it went off (its cooldown starts).
 *  2. Passives: just a rank you read where it applies (here: in onLanded and in a fall).
 *  3. Progression: points to spend and a level, from whatever you like (here: kills and a level every 5).
 *  4. Abilities learned in the world ("learn": "granted"): KataApi.grant from your own teacher, quest or
 *     item (here: a command standing in for the shrine keeper).
 */
public final class Raijin implements KataAddon {
    public static final String ID = "raijin";

    static String id(String name) {
        return ID + ":" + name;
    }

    @Override
    public void init() {
        // ---- 1. actives ----
        KataApi.onUse(id("thunder_palm"), Raijin::thunderPalm);
        KataApi.onUse(id("chain_spark"), Raijin::chainSpark);
        KataApi.onUse(id("flash_step"), Raijin::flashStep);
        KataApi.onUse(id("storm_drum"), Raijin::stormDrum);

        // ---- 2. passives ----
        // Static skin: a strike that lands sometimes jolts them for more (Kata Core tells you of every one).
        KataApi.onLanded((by, target, move, part, power, down) -> {
            if (!(by instanceof ServerPlayerEntity p)) return;
            int r = KataApi.rank(p, id("static_skin"));
            if (r > 0 && p.getRandom().nextFloat() < 0.12f * r) {
                target.damage(p.getDamageSources().indirectMagic(p, p), 1.5f + r);
                sparks((ServerWorld) p.getWorld(), target.getPos().add(0, target.getHeight() * 0.6, 0), 10);
                p.getWorld().playSound(null, target.getX(), target.getY(), target.getZ(), SoundEvents.BLOCK_BEEHIVE_SHEAR, SoundCategory.PLAYERS, 0.6f, 1.8f);
            }
        });
        // Light feet: less from a fall (here, by letting the fall count shorter as you land).
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (entity instanceof ServerPlayerEntity p && source.isOf(net.minecraft.entity.damage.DamageTypes.FALL)) {
                int r = KataApi.rank(p, id("light_feet"));
                if (r > 0 && amount <= 2 * r) return false; // small falls: nothing
            }
            return true;
        });

        // ---- 3. progression ----
        // A point for every kill of something hostile or another player; a level every five points earned.
        ServerLivingEntityEvents.AFTER_DEATH.register((dead, source) -> {
            if (!(source.getAttacker() instanceof ServerPlayerEntity p) || dead == p) return;
            if (!(dead instanceof net.minecraft.entity.mob.Monster) && !(dead instanceof ServerPlayerEntity)) return;
            KataApi.givePoints(p, 1);
            int earned = p.getStatHandler().getStat(net.minecraft.stat.Stats.CUSTOM.getOrCreateStat(net.minecraft.stat.Stats.MOB_KILLS)) + 1;
            if (earned % 5 == 0) {
                KataApi.setLevel(p, KataApi.level(p) + 1);
                p.sendMessage(Text.literal("The storm in you grows: level " + KataApi.level(p)), true);
            }
        });

        // ---- 4. learned in the world ----
        // Standing in for your own teacher NPC or quest: /raijin teach <player> gives the Storm drum (if
        // they've met its level and requirements), /raijin points <n> gives points (ops, for testing).
        CommandRegistrationCallback.EVENT.register((d, reg, env) -> d.register(CommandManager.literal(ID)
            .requires(s -> s.hasPermissionLevel(2))
            .then(CommandManager.literal("teach").executes(c -> {
                ServerPlayerEntity p = c.getSource().getPlayerOrThrow();
                KataApi.grant(p, id("storm_drum"), 1);
                p.sendMessage(Text.literal("The shrine keeper teaches you the Storm drum."), false);
                return 1;
            }))
            .then(CommandManager.literal("points").then(CommandManager.argument("n", IntegerArgumentType.integer(-99, 99)).executes(c -> {
                KataApi.givePoints(c.getSource().getPlayerOrThrow(), IntegerArgumentType.getInteger(c, "n"));
                return 1;
            })))
            .then(CommandManager.literal("level").then(CommandManager.argument("n", IntegerArgumentType.integer(0, 99)).executes(c -> {
                KataApi.setLevel(c.getSource().getPlayerOrThrow(), IntegerArgumentType.getInteger(c, "n"));
                return 1;
            })))));
    }

    // ---- what the actives do ----

    /** A bolt straight ahead, through everyone in its line. */
    static boolean thunderPalm(ServerPlayerEntity p, int rank) {
        ServerWorld w = (ServerWorld) p.getWorld();
        Vec3d from = p.getEyePos().add(0, -0.4, 0), dir = p.getRotationVec(1);
        double reach = 5 + 2 * rank;
        for (double d = 0.6; d <= reach; d += 0.5) sparks(w, from.add(dir.multiply(d)), 2);
        Box line = new Box(from, from.add(dir.multiply(reach))).expand(0.6);
        for (Entity e : w.getOtherEntities(p, line)) {
            if (!(e instanceof LivingEntity l) || !l.isAlive()) continue;
            Vec3d to = l.getPos().add(0, l.getHeight() / 2, 0).subtract(from);
            if (to.crossProduct(dir).length() > 1.1 || to.dotProduct(dir) < 0) continue; // not on the line
            l.damage(p.getDamageSources().indirectMagic(p, p), 3 + 1.5f * rank);
            l.takeKnockback(0.4 + 0.1 * rank, -dir.x, -dir.z);
        }
        w.playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.ENTITY_LIGHTNING_BOLT_IMPACT, SoundCategory.PLAYERS, 0.8f, 1.6f);
        return true;
    }

    /** A spark from the nearest foe to the next, and on. */
    static boolean chainSpark(ServerPlayerEntity p, int rank) {
        ServerWorld w = (ServerWorld) p.getWorld();
        List<LivingEntity> hit = new ArrayList<>();
        Vec3d at = p.getPos();
        for (int jump = 0; jump < 2 + 2 * rank; jump++) {
            LivingEntity next = null;
            double best = 6 * 6;
            for (Entity e : w.getOtherEntities(p, new Box(at, at).expand(6))) {
                if (!(e instanceof LivingEntity l) || !l.isAlive() || hit.contains(l)) continue;
                double d = l.squaredDistanceTo(at);
                if (d < best) {
                    best = d;
                    next = l;
                }
            }
            if (next == null) break;
            Vec3d to = next.getPos().add(0, next.getHeight() / 2, 0);
            for (double k = 0; k <= 1; k += 0.1) sparks(w, at.add(0, 1, 0).lerp(to, k), 1);
            next.damage(p.getDamageSources().indirectMagic(p, p), 2.5f + rank);
            hit.add(next);
            at = next.getPos();
        }
        if (hit.isEmpty()) return false; // nobody near: nothing spent
        w.playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.BLOCK_BEEHIVE_SHEAR, SoundCategory.PLAYERS, 0.8f, 2.0f);
        return true;
    }

    /** A burst forward in a flicker of light. */
    static boolean flashStep(ServerPlayerEntity p, int rank) {
        Vec3d look = p.getRotationVec(1).multiply(1, 0, 1).normalize();
        sparks((ServerWorld) p.getWorld(), p.getPos().add(0, 1, 0), 12);
        p.addVelocity(look.x * (0.9 + 0.25 * rank), 0.15, look.z * (0.9 + 0.25 * rank));
        p.velocityModified = true;
        p.getWorld().playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.ENTITY_BREEZE_JUMP, SoundCategory.PLAYERS, 0.6f, 1.4f);
        return true;
    }

    /** Lightning all round you (only for whoever the shrine keeper taught). */
    static boolean stormDrum(ServerPlayerEntity p, int rank) {
        ServerWorld w = (ServerWorld) p.getWorld();
        for (int i = 0; i < 6; i++) {
            double a = Math.PI * 2 * i / 6;
            LightningEntity bolt = EntityType.LIGHTNING_BOLT.create(w);
            if (bolt == null) continue;
            bolt.refreshPositionAfterTeleport(p.getX() + Math.cos(a) * 4, p.getY(), p.getZ() + Math.sin(a) * 4);
            bolt.setChanneler(p);
            w.spawnEntity(bolt);
        }
        return true;
    }

    static void sparks(ServerWorld w, Vec3d at, int n) {
        w.spawnParticles(ParticleTypes.ELECTRIC_SPARK, at.x, at.y, at.z, n, 0.15, 0.15, 0.15, 0.05);
    }
}
