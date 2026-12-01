package net.pglol.katamod;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.particle.DustParticleEffect;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import org.joml.Vector3f;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Event areas: any patch of floor marked out as a mat, whatever it's made of (a dojo's boards, a gym's
 * rubber, a basement's concrete for underground fights), saved with the world. Each one runs bouts the
 * same way the Budokan does (see Tournament): the first one on it chooses the bout.
 *
 * Marked out by ops, standing on it: /kata arena corner1, walk to the opposite corner, /kata arena
 * corner2, then /kata arena save <name> [tournament|dojo|underground|training]. While marking, the
 * outline shows in the air. /kata arena list, /kata arena delete <name>, /kata arena show <name>.
 *  - tournament: a referee, credits and pass progress for bouts
 *  - dojo: a referee, no credits (sparring)
 *  - underground: no referee, credits doubled
 *  - training: no referee, no credits, bots only
 */
public final class Arenas {
    private Arenas() {}

    /** An area: its name, kind, world, the inclusive blocks of the mat, and the height people stand at on it. */
    public record Area(String name, String kind, String world, int x0, int z0, int x1, int z1, int y) {
        boolean referee() {
            return kind.equals("tournament") || kind.equals("dojo");
        }

        int credits(int base) {
            return switch (kind) {
                case "underground" -> base * 2;
                case "tournament" -> base;
                default -> 0;
            };
        }

        boolean botsOnly() {
            return kind.equals("training");
        }
    }

    static final String[] KINDS = {"tournament", "dojo", "underground", "training"};
    private static final List<Area> AREAS = new ArrayList<>();
    private static final Map<UUID, BlockPos[]> MARKING = new HashMap<>();
    private static final Map<UUID, Area> SHOWING = new HashMap<>();
    private static MinecraftServer server;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** The built-in one: the Budokan's mat in town. */
    static Area budokan() {
        int cx = Town.lx(1) + 43, cz = Town.lz(2) + 43;
        return new Area("budokan", "tournament", Town.WORLD.getValue().toString(), cx - 6, cz - 6, cx + 5, cz + 5, Town.G + 1);
    }

    static List<Area> all() {
        List<Area> a = new ArrayList<>();
        a.add(budokan());
        a.addAll(AREAS);
        return a;
    }

    static ServerWorld world(MinecraftServer s, Area a) {
        return s.getWorld(RegistryKey.of(RegistryKeys.WORLD, Identifier.of(a.world())));
    }

    private static Path file(MinecraftServer s) {
        return s.getSavePath(WorldSavePath.ROOT).resolve("kata_arenas.json");
    }

    private static void load(MinecraftServer s) {
        AREAS.clear();
        try {
            Path f = file(s);
            if (Files.exists(f)) {
                List<Area> got = GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), new TypeToken<List<Area>>() {}.getType());
                if (got != null) AREAS.addAll(got);
            }
        } catch (Exception e) {
            net.pglol.kata.KataCore.LOG.error("Couldn't read the event areas", e);
        }
    }

    private static void save() {
        if (server == null) return;
        try {
            Files.writeString(file(server), GSON.toJson(AREAS), StandardCharsets.UTF_8);
        } catch (Exception e) {
            net.pglol.kata.KataCore.LOG.error("Couldn't save the event areas", e);
        }
    }

    static void register() {
        ServerLifecycleEvents.SERVER_STARTED.register(s -> {
            server = s;
            load(s);
            Tournament.areasChanged();
        });
        ServerTickEvents.END_SERVER_TICK.register(Arenas::outlines);
        CommandRegistrationCallback.EVENT.register((d, reg, env) -> d.register(CommandManager.literal("kata").then(CommandManager.literal("arena")
            .requires(src -> src.hasPermissionLevel(2))
            .then(CommandManager.literal("corner1").executes(c -> corner(c.getSource(), 0)))
            .then(CommandManager.literal("corner2").executes(c -> corner(c.getSource(), 1)))
            .then(CommandManager.literal("save").then(CommandManager.argument("name", StringArgumentType.word())
                .executes(c -> save(c.getSource(), StringArgumentType.getString(c, "name"), "dojo"))
                .then(CommandManager.argument("kind", StringArgumentType.word()).suggests((c, b) -> {
                    for (String k : KINDS) b.suggest(k);
                    return b.buildFuture();
                }).executes(c -> save(c.getSource(), StringArgumentType.getString(c, "name"), StringArgumentType.getString(c, "kind"))))))
            .then(CommandManager.literal("delete").then(CommandManager.argument("name", StringArgumentType.word()).suggests((c, b) -> {
                for (Area a : AREAS) b.suggest(a.name());
                return b.buildFuture();
            }).executes(c -> delete(c.getSource(), StringArgumentType.getString(c, "name")))))
            .then(CommandManager.literal("show").then(CommandManager.argument("name", StringArgumentType.word()).suggests((c, b) -> {
                for (Area a : all()) b.suggest(a.name());
                return b.buildFuture();
            }).executes(c -> show(c.getSource(), StringArgumentType.getString(c, "name")))))
            .then(CommandManager.literal("list").executes(c -> {
                for (Area a : all())
                    c.getSource().sendFeedback(() -> Text.literal(a.name() + "  (" + a.kind() + ")  " + (a.x1() - a.x0() + 1) + "x" + (a.z1() - a.z0() + 1)
                        + " at " + a.x0() + " " + a.y() + " " + a.z0() + "  " + a.world()), false);
                return 1;
            })))));
    }

    private static int corner(ServerCommandSource src, int i) {
        ServerPlayerEntity p = src.getPlayer();
        if (p == null) return 0;
        BlockPos[] m = MARKING.computeIfAbsent(p.getUuid(), k -> new BlockPos[2]);
        m[i] = BlockPos.ofFloored(p.getPos());
        src.sendFeedback(() -> Text.literal("Corner " + (i + 1) + " set at " + m[i].getX() + " " + m[i].getY() + " " + m[i].getZ()
            + (m[0] != null && m[1] != null ? ". Now /kata arena save <name> [kind]" : ". Now the opposite corner.")), false);
        return 1;
    }

    private static int save(ServerCommandSource src, String name, String kind) {
        ServerPlayerEntity p = src.getPlayer();
        if (p == null) return 0;
        BlockPos[] m = MARKING.get(p.getUuid());
        if (m == null || m[0] == null || m[1] == null) {
            src.sendError(Text.literal("Mark two corners first (/kata arena corner1, corner2)."));
            return 0;
        }
        if (!java.util.List.of(KINDS).contains(kind)) {
            src.sendError(Text.literal("Kinds: tournament, dojo, underground, training"));
            return 0;
        }
        if (name.equals("budokan")) {
            src.sendError(Text.literal("That name's the Budokan's."));
            return 0;
        }
        int x0 = Math.min(m[0].getX(), m[1].getX()), x1 = Math.max(m[0].getX(), m[1].getX());
        int z0 = Math.min(m[0].getZ(), m[1].getZ()), z1 = Math.max(m[0].getZ(), m[1].getZ());
        if (x1 - x0 < 5 || z1 - z0 < 5) {
            src.sendError(Text.literal("Too small for a bout: at least 6 by 6."));
            return 0;
        }
        AREAS.removeIf(a -> a.name().equals(name));
        Area a = new Area(name, kind, p.getWorld().getRegistryKey().getValue().toString(), x0, z0, x1, z1, Math.min(m[0].getY(), m[1].getY()));
        AREAS.add(a);
        MARKING.remove(p.getUuid());
        save();
        Tournament.areasChanged();
        SHOWING.put(p.getUuid(), a);
        src.sendFeedback(() -> Text.literal("Saved " + name + " (" + kind + "), " + (x1 - x0 + 1) + " by " + (z1 - z0 + 1) + "."), true);
        return 1;
    }

    private static int delete(ServerCommandSource src, String name) {
        boolean gone = AREAS.removeIf(a -> a.name().equals(name));
        if (!gone) {
            src.sendError(Text.literal("No area called " + name + "."));
            return 0;
        }
        save();
        Tournament.areasChanged();
        src.sendFeedback(() -> Text.literal("Deleted " + name + "."), true);
        return 1;
    }

    private static int show(ServerCommandSource src, String name) {
        ServerPlayerEntity p = src.getPlayer();
        for (Area a : all())
            if (a.name().equals(name) && p != null) {
                SHOWING.put(p.getUuid(), a);
                return 1;
            }
        src.sendError(Text.literal("No area called " + name + "."));
        return 0;
    }

    /** While marking (or just saved, or asked to show): the outline traced in the air, for whoever's doing it. */
    private static void outlines(MinecraftServer s) {
        if (s.getTicks() % 6 != 0) return;
        for (ServerPlayerEntity p : s.getPlayerManager().getPlayerList()) {
            BlockPos[] m = MARKING.get(p.getUuid());
            Area a = SHOWING.get(p.getUuid());
            int x0, z0, x1, z1, y;
            Vector3f col;
            if (m != null && (m[0] != null || m[1] != null)) {
                BlockPos c0 = m[0] != null ? m[0] : p.getBlockPos(), c1 = m[1] != null ? m[1] : p.getBlockPos();
                x0 = Math.min(c0.getX(), c1.getX());
                x1 = Math.max(c0.getX(), c1.getX());
                z0 = Math.min(c0.getZ(), c1.getZ());
                z1 = Math.max(c0.getZ(), c1.getZ());
                y = Math.min(c0.getY(), c1.getY());
                col = new Vector3f(0.88f, 0.65f, 0.29f);
            } else if (a != null) {
                if (p.age % 400 == 0) {
                    SHOWING.remove(p.getUuid());
                    continue;
                }
                x0 = a.x0();
                x1 = a.x1();
                z0 = a.z0();
                z1 = a.z1();
                y = a.y();
                col = new Vector3f(0.78f, 0.2f, 0.17f);
            } else continue;
            ServerWorld w = (ServerWorld) p.getWorld();
            DustParticleEffect dust = new DustParticleEffect(col, 1.2f);
            for (double t = 0; t <= 1.0001; t += 1.0 / Math.max(1, (x1 - x0 + 1))) {
                double x = MathHelper.lerp(t, x0, x1 + 1);
                w.spawnParticles(p, dust, true, x, y + 0.1, z0, 1, 0, 0, 0, 0);
                w.spawnParticles(p, dust, true, x, y + 0.1, z1 + 1, 1, 0, 0, 0, 0);
            }
            for (double t = 0; t <= 1.0001; t += 1.0 / Math.max(1, (z1 - z0 + 1))) {
                double z = MathHelper.lerp(t, z0, z1 + 1);
                w.spawnParticles(p, dust, true, x0, y + 0.1, z, 1, 0, 0, 0, 0);
                w.spawnParticles(p, dust, true, x1 + 1, y + 0.1, z, 1, 0, 0, 0, 0);
            }
        }
    }
}
