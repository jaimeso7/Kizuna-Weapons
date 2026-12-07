package net.pglol.kata;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Kata Core: the body, movement and combat core for Kizuna's fighting games. */
public final class KataCore implements ModInitializer {
    public static final String ID = "kata_core";
    public static final Logger LOG = LoggerFactory.getLogger("Kata Core");
    /** No hunger: food stays full (so it never stops anyone running) and there's no hunger bar. */
    public static boolean noHunger = true;
    /** Body physics: a touch less gravity (falls a little slower) and a slightly stronger jump, so a
     *  jump has more air under it without clearing 1.5-block fences (Minecraft: 0.08 and 0.42). */
    public static final double GRAVITY = 0.072, JUMP = 0.48; // about 1.6 blocks: a fighter's spring, not a hop

    public static void body(ServerPlayerEntity p) {
        var g = p.getAttributeInstance(net.minecraft.entity.attribute.EntityAttributes.GENERIC_GRAVITY);
        if (g != null) g.setBaseValue(GRAVITY);
        var j = p.getAttributeInstance(net.minecraft.entity.attribute.EntityAttributes.GENERIC_JUMP_STRENGTH);
        if (j != null) j.setBaseValue(JUMP);
        // Falls only start to hurt past 4 blocks (Minecraft: 3).
        var f = p.getAttributeInstance(net.minecraft.entity.attribute.EntityAttributes.GENERIC_SAFE_FALL_DISTANCE);
        if (f != null) f.setBaseValue(SAFE_FALL);
    }

    public static final double SAFE_FALL = 4;
    /** True only while the server checks a player's movement (see MoveCheckMixin / AirMoveMixin). */
    public static boolean moveCheck;
    /** A caught landing (crouch just before touching down) takes this share of the fall damage. */
    public static final float CAUGHT_DAMAGE = 0.35f;
    private static final java.util.Map<java.util.UUID, Integer> BRACED = new java.util.HashMap<>();

    /** The player pressed crouch while falling (their game says so the moment it happens). */
    public static void brace(ServerPlayerEntity p) {
        BRACED.put(p.getUuid(), p.getServer().getTicks());
        if (BRACED.size() > 512) BRACED.clear();
    }

    private static final java.util.Map<java.util.UUID, Integer> SLAMMED = new java.util.HashMap<>();

    /**
     * The player hit a wall at speed (blocks a tick). Hurts like flying into one with elytra: nothing
     * at a jog, more the harder you hit. Only ever about the player themselves, once a half second.
     */
    public static void impact(ServerPlayerEntity p, double speed) {
        int now = p.getServer().getTicks();
        Integer last = SLAMMED.get(p.getUuid());
        if (last != null && now - last < 10) return;
        SLAMMED.put(p.getUuid(), now);
        if (SLAMMED.size() > 512) SLAMMED.clear();
        float dmg = (float) (Math.min(speed, 4) * 10 - 3);
        if (dmg > 0.5f && !p.isCreative() && !p.isSpectator()) p.damage(p.getDamageSources().flyIntoWall(), dmg);
        Walls.slam(p, speed); // and the wall takes it too
    }

    /**
     * Their game says they're holding a chain, bars or a rope (or getting up onto one), and there really is
     * one right by them.
     */
    public static boolean holdingThin(ServerPlayerEntity p) {
        int[] m = KataNet.MODES.get(p.getUuid());
        if (m == null || ((m[0] < 16 || m[0] > 20) && m[0] != 1)) return false; // holding on, or vaulting a rail
        var box = p.getBoundingBox().expand(1.5);
        var w = p.getWorld();
        for (net.minecraft.util.math.BlockPos b : net.minecraft.util.math.BlockPos.iterate(net.minecraft.util.math.MathHelper.floor(box.minX), net.minecraft.util.math.MathHelper.floor(box.minY), net.minecraft.util.math.MathHelper.floor(box.minZ),
                net.minecraft.util.math.MathHelper.floor(box.maxX), net.minecraft.util.math.MathHelper.floor(box.maxY), net.minecraft.util.math.MathHelper.floor(box.maxZ))) {
            var blk = w.getBlockState(b).getBlock();
            if (blk instanceof net.minecraft.block.ChainBlock || blk instanceof net.minecraft.block.PaneBlock || blk instanceof net.minecraft.block.FenceBlock
                || blk instanceof net.minecraft.block.WallBlock || blk instanceof net.minecraft.block.RodBlock || blk instanceof net.minecraft.block.FenceGateBlock) return true;
        }
        return false;
    }

    /** Braced in the last half second: the landing is caught. */
    public static boolean braced(ServerPlayerEntity p) {
        Integer at = BRACED.get(p.getUuid());
        return at != null && p.getServer().getTicks() - at <= 10;
    }

    /** A ring of sparring partners round p, all on them, taking turns. */
    private static int spar(ServerPlayerEntity p, int count, int skill) {
        for (int i = 0; i < count; i++) {
            Dummy d = new Dummy(KataEntities.DUMMY, p.getWorld());
            double a = Math.PI * 2 * i / count + p.getRandom().nextDouble() * 0.4;
            double x = p.getX() + Math.cos(a) * 5.5, z = p.getZ() + Math.sin(a) * 5.5;
            int y = p.getWorld().getTopY(net.minecraft.world.Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, (int) Math.floor(x), (int) Math.floor(z));
            if (Math.abs(y - p.getY()) > 4) y = (int) Math.floor(p.getY());
            float yaw = (float) Math.toDegrees(Math.atan2(-(p.getX() - x), p.getZ() - z));
            d.refreshPositionAndAngles(x, y, z, yaw, 0);
            d.setCustomName(Text.literal("Sparring partner"));
            d.skill = skill;
            d.respawn = false;
            d.spar = true;
            d.setHome(net.minecraft.util.math.BlockPos.ofFloored(x, y, z));
            p.getWorld().spawnEntity(d);
            d.engage(p, 20 * 120);
        }
        p.sendMessage(Text.literal(count + " sparring partner" + (count == 1 ? "" : "s") + " on you. Watch for the marks; tap guard in time to counter. /kata spar stop to end it."), false);
        return count;
    }

    @Override
    public void onInitialize() {
        net.pglol.kata.api.KataApi.init(); // addons built on the core: their styles, animations, modules and code
        CommandRegistrationCallback.EVENT.register((d, reg, env) -> d.register(CommandManager.literal("kata")
            .requires(s -> s.hasPermissionLevel(2))
            .then(CommandManager.literal("dummy").executes(c -> {
                ServerPlayerEntity p = c.getSource().getPlayerOrThrow();
                Dummy dummy = new Dummy(KataEntities.DUMMY, p.getWorld());
                net.minecraft.util.math.Vec3d at = p.getPos().add(net.minecraft.util.math.Vec3d.fromPolar(0, p.getYaw()).multiply(2.5));
                dummy.refreshPositionAndAngles(at.x, p.getY(), at.z, p.getYaw() + 180, 0);
                dummy.setCustomName(Text.literal("Training dummy"));
                dummy.training = true;
                p.getWorld().spawnEntity(dummy);
                c.getSource().sendFeedback(() -> Text.literal("Training dummy placed. Right click to guard, R to lock on, left click to punch."), false);
                return 1;
            }))
            // Sparring: a crowd of fighters on you (the ring, the turns, the sense and the counter, to practise).
            .then(CommandManager.literal("spar")
                .then(CommandManager.literal("stop").executes(c -> {
                    int n = 0;
                    for (net.minecraft.server.world.ServerWorld w : c.getSource().getServer().getWorlds()) {
                        java.util.List<Dummy> all = new java.util.ArrayList<>();
                        for (net.minecraft.entity.Entity e : w.iterateEntities()) if (e instanceof Dummy dm && dm.spar) all.add(dm);
                        for (Dummy dm : all) dm.discard();
                        n += all.size();
                    }
                    int count = n;
                    c.getSource().sendFeedback(() -> Text.literal("Sparring over (" + count + " gone)."), false);
                    return count;
                }))
                .then(CommandManager.argument("count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 8))
                    .executes(c -> spar(c.getSource().getPlayerOrThrow(), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "count"), 2))
                    .then(CommandManager.argument("skill", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 3))
                        .executes(c -> spar(c.getSource().getPlayerOrThrow(), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "count"),
                            com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "skill"))))))
            .then(CommandManager.literal("dummies").then(CommandManager.literal("clear").executes(c -> {
                // Every dummy in every world (stuck ones, leftover bots).
                int n = 0;
                for (net.minecraft.server.world.ServerWorld w : c.getSource().getServer().getWorlds()) {
                    java.util.List<Dummy> all = new java.util.ArrayList<>();
                    for (net.minecraft.entity.Entity e : w.iterateEntities()) if (e instanceof Dummy dm) all.add(dm);
                    for (Dummy dm : all) dm.discard();
                    n += all.size();
                }
                int count = n;
                c.getSource().sendFeedback(() -> Text.literal("Removed " + count + " dumm" + (count == 1 ? "y." : "ies.")), true);
                return count;
            })))
            .then(CommandManager.literal("walls")
                .then(CommandManager.literal("on").executes(c -> {
                    Walls.breaking = true;
                    c.getSource().sendFeedback(() -> Text.literal("Walls break under blows (and grow back)."), true);
                    return 1;
                }))
                .then(CommandManager.literal("off").executes(c -> {
                    Walls.breaking = false;
                    c.getSource().sendFeedback(() -> Text.literal("Walls only crack now."), true);
                    return 1;
                })))
            .then(CommandManager.literal("testzone").executes(c -> {
                ServerPlayerEntity p = c.getSource().getPlayerOrThrow();
                int n = TestZone.build(p);
                c.getSource().sendFeedback(() -> Text.literal("Test zone built (" + n + " blocks). Press O for the pose editor."), false);
                return 1;
            }))));
        KataEntities.init();
        KataNet.register();
        Fighting.register();
        Injuries.register();
        Meditation.register();
        Walls.register();
        Kit.GEAR.identifier(); // the gear attachment is registered with the player's data
        Kit.register();
        Vitality.register(); // fighters' health (/gamerule kataHealth)
        Carry.init(); // players carried over to a new world (/carry)
        ServerTickEvents.END_SERVER_TICK.register(Meditation::tick);
        ServerTickEvents.END_SERVER_TICK.register(Kit::tick);
        ServerTickEvents.END_SERVER_TICK.register(Grapple::tick);
        ServerTickEvents.END_SERVER_TICK.register(Dummy::comeBack);
        net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.JOIN.register((h, s, server) -> Kit.sync(h.getPlayer()));
        Awareness.register();
        net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.JOIN.register((h, s, server) -> body(h.getPlayer()));
        net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents.AFTER_RESPAWN.register((oldP, newP, alive) -> body(newP));
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (!noHunger) return;
            for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
                var food = p.getHungerManager();
                if (food.getFoodLevel() < 20) food.setFoodLevel(20);
            }
        });
        LOG.info("Kata Core ready");
    }
}
