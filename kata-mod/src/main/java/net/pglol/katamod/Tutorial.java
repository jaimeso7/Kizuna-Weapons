package net.pglol.katamod;

import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.LadderBlock;
import net.minecraft.block.ChainBlock;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.state.property.Properties;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.pglol.kata.KataCore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The training space: a world of nothing but white, lit everywhere, where how a runner moves is learned and
 * worked out. Like the runner's vision, what you can use is red (the wall you can climb, the edge you can
 * hang from, the rail you can vault, the bar you can swing on) and everything else is white.
 *
 * The starter courses are put down once (never over anything built since; "/kata tutorial rebuild" puts
 * them back on purpose), in lanes running north from the spawn pad, each with its name and what it teaches
 * floating at its start:
 *   1 VAULT      low walls, a kong box, a rail: run at them, don't stop
 *   2 CLIMB      walls 2, 3 and 4 high: run up them, catch the edge, pull up
 *   3 GAPS       rooftop to rooftop, gaps 2 to 5 (5 needs the run), and a drop across to a lower roof
 *   4 DROP       ledges 3, 5, 7 and 10 up: when you have to roll (crouch as you land) and when it hurts
 *   5 SLIDE      beams at chest height: sprint and crouch under them, one after the next
 *   6 BARS       monkey bars, a chain to climb, a chain span to cross hand over hand
 *   7 DESCENT    a building's face, ledge under ledge: hang, drop, catch, all the way down safe
 *   8 RUN        all of it in one line over rooftops, against the clock in your head
 */
public final class Tutorial {
    private Tutorial() {}

    public static final RegistryKey<World> WORLD = RegistryKey.of(RegistryKeys.WORLD, Identifier.of(KataCore.ID, "tutorial"));
    /** Ground level (the first block above the white floor). */
    static final int G = 41;
    private static final int VERSION = 1;
    private static final BlockPos SPAWN = new BlockPos(0, G, 8);

    private static final Map<UUID, Back> BACK = new HashMap<>();

    private record Back(RegistryKey<World> world, Vec3d pos, float yaw, float pitch) { }

    private static final BlockState WHITE = Blocks.WHITE_CONCRETE.getDefaultState(), RED = Blocks.RED_CONCRETE.getDefaultState(),
        GREY = Blocks.LIGHT_GRAY_CONCRETE.getDefaultState(), AIR = Blocks.AIR.getDefaultState(), GLASS = Blocks.WHITE_STAINED_GLASS.getDefaultState();

    static void register() {
        ServerLifecycleEvents.SERVER_STARTED.register(Tutorial::open);
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(Tutorial::tick);
        ServerLifecycleEvents.SERVER_STOPPED.register(s -> {
            pending = null;
            buildAt = -1;
        });
        CommandRegistrationCallback.EVENT.register((d, reg, env) -> {
            d.register(CommandManager.literal("tutorial")
                .executes(c -> go(c.getSource()))
                .then(CommandManager.literal("leave").executes(c -> leave(c.getSource()))));
            d.register(CommandManager.literal("kata").requires(s -> s.hasPermissionLevel(2))
                .then(CommandManager.literal("tutorial").then(CommandManager.literal("rebuild").executes(c -> {
                    ServerWorld w = c.getSource().getServer().getWorld(WORLD);
                    if (w == null) return 0;
                    if (c.getSource().getPlayer() == null || !in(c.getSource().getPlayer())) {
                        c.getSource().sendError(Text.literal("Go in first (/tutorial): the courses are put down round you."));
                        return 0;
                    }
                    build(w);
                    c.getSource().sendFeedback(() -> Text.literal("The training courses are back as they started."), true);
                    return 1;
                }))));
        });
    }

    public static boolean in(ServerPlayerEntity p) {
        return p.getWorld().getRegistryKey() == WORLD;
    }

    private static void open(MinecraftServer s) {
        ServerWorld w = s.getWorld(WORLD);
        if (w == null) {
            KataCore.LOG.warn("The training world isn't loaded");
            return;
        }
        Path f = s.getSavePath(WorldSavePath.ROOT).resolve("kata_core").resolve("tutorial.txt");
        try {
            if (Files.exists(f) && Files.readString(f, StandardCharsets.UTF_8).trim().equals(String.valueOf(VERSION))) return;
            // Not now (nothing out there is loaded for real, and things put into chunks nobody has loaded keep
            // the world from closing): when someone first comes in, with everything round them loaded.
            pending = f;
        } catch (Exception e) {
            KataCore.LOG.error("Could not check the training courses", e);
        }
    }

    private static Path pending;
    private static int buildAt = -1;

    /** A moment after someone's arrived: the courses put down where they stand, if they never were. */
    private static void tick(MinecraftServer s) {
        if (buildAt < 0 || s.getTicks() < buildAt) return;
        buildAt = -1;
        ServerWorld w = s.getWorld(WORLD);
        if (w == null || pending == null || w.getPlayers().isEmpty()) return;
        try {
            build(w);
            Files.createDirectories(pending.getParent());
            Files.writeString(pending, String.valueOf(VERSION), StandardCharsets.UTF_8);
            pending = null;
            KataCore.LOG.info("Training courses built");
        } catch (Exception e) {
            KataCore.LOG.error("Could not build the training courses", e);
        }
    }

    private static int go(ServerCommandSource src) {
        ServerPlayerEntity p = src.getPlayer();
        if (p == null) return 0;
        ServerWorld w = src.getServer().getWorld(WORLD);
        if (w == null) {
            src.sendError(Text.literal("The training space isn't loaded."));
            return 0;
        }
        if (!in(p)) BACK.put(p.getUuid(), new Back(p.getWorld().getRegistryKey(), p.getPos(), p.getYaw(), p.getPitch()));
        p.teleport(w, SPAWN.getX() + 0.5, SPAWN.getY(), SPAWN.getZ() + 0.5, 180f, 0f);
        if (pending != null && buildAt < 0) buildAt = src.getServer().getTicks() + 40; // (once the ground round them has loaded)
        p.sendMessage(Text.literal("Training. Red is what you can use. ").formatted(Formatting.WHITE)
            .append(Text.literal("/tutorial leave").formatted(Formatting.RED)).append(Text.literal(" to go back.").formatted(Formatting.WHITE)), false);
        return 1;
    }

    private static int leave(ServerCommandSource src) {
        ServerPlayerEntity p = src.getPlayer();
        if (p == null || !in(p)) return 0;
        Back b = BACK.remove(p.getUuid());
        ServerWorld to = b == null ? null : src.getServer().getWorld(b.world());
        if (to != null) p.teleport(to, b.pos().x, b.pos().y, b.pos().z, b.yaw(), b.pitch());
        else {
            ServerWorld town = src.getServer().getWorld(Town.WORLD);
            if (town != null) Town.bring(p);
            else {
                ServerWorld ow = src.getServer().getOverworld();
                BlockPos sp = ow.getSpawnPos();
                p.teleport(ow, sp.getX() + 0.5, sp.getY(), sp.getZ() + 0.5, 0, 0);
            }
        }
        return 1;
    }

    // ------------------------------------------------------------------ building it

    private static ServerWorld w;

    private static void set(int x, int y, int z, BlockState s) {
        w.setBlockState(new BlockPos(x, y, z), s, 2);
    }

    private static void fill(int x0, int y0, int z0, int x1, int y1, int z1, BlockState s) {
        for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++)
            for (int y = Math.min(y0, y1); y <= Math.max(y0, y1); y++)
                for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++) set(x, y, z, s);
    }

    /** A box of white with its top row red (a wall to climb: the edge you catch is red). */
    private static void climbWall(int x0, int x1, int z0, int z1, int h) {
        fill(x0, G, z0, x1, G + h - 2, z1, WHITE);
        fill(x0, G + h - 1, z0, x1, G + h - 1, z1, RED);
    }

    /** A rooftop: white block of a building, red rim round its top. */
    private static void roof(int x0, int x1, int z0, int z1, int h) {
        fill(x0, G, z0, x1, G + h - 1, z1, WHITE);
        for (int x = x0; x <= x1; x++) {
            set(x, G + h - 1, z0, RED);
            set(x, G + h - 1, z1, RED);
        }
        for (int z = z0; z <= z1; z++) {
            set(x0, G + h - 1, z, RED);
            set(x1, G + h - 1, z, RED);
        }
        // windows down its long sides (a building, not a block)
        for (int y = G + 1; y < G + h - 2; y += 3)
            for (int z = Math.max(z0, z1) - 1; z > Math.min(z0, z1); z -= 2) {
                set(x0, y, z, GLASS);
                set(x1, y, z, GLASS);
            }
    }

    private static void ladder(int x, int y0, int y1, int z, Direction facing) {
        BlockState l = Blocks.LADDER.getDefaultState().with(LadderBlock.FACING, facing);
        for (int y = y0; y <= y1; y++) set(x, y, z, l);
    }

    /** Floating words over a lane's start. */
    private static void label(double x, double y, double z, String title, String how) {
        String json = "[{\"text\":\"" + title + "\",\"color\":\"#E8322E\",\"bold\":true},{\"text\":\"\\n" + how + "\",\"color\":\"#3A3A3A\",\"bold\":false}]";
        String cmd = String.format(java.util.Locale.ROOT,
            "summon text_display %.1f %.1f %.1f {Tags:[\"kata_tut\"],billboard:\"center\",alignment:\"center\",line_width:220,background:0,see_through:0b,"
                + "transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],translation:[0f,0f,0f],scale:[1.6f,1.6f,1.6f]},text:'%s'}",
            x, y, z, json.replace("'", "\\'"));
        run(cmd);
    }

    private static void run(String cmd) {
        MinecraftServer s = w.getServer();
        ServerCommandSource src = s.getCommandSource().withWorld(w).withSilent().withLevel(4);
        s.getCommandManager().executeWithPrefix(src, cmd);
    }

    static void build(ServerWorld world) {
        w = world;
        // Clear the starter area back to white floor and open air (only the courses' own ground).
        fill(-52, G, -96, 52, G + 22, 14, AIR);
        fill(-52, G - 1, -96, 52, G - 1, 14, WHITE);
        run("kill @e[type=text_display,tag=kata_tut]");

        // ---- the spawn pad: a grey square ringed in red, the lanes laid out in front of it ----
        fill(-6, G - 1, 2, 6, G - 1, 14, GREY);
        for (int x = -6; x <= 6; x++) {
            set(x, G - 1, 2, RED);
            set(x, G - 1, 14, RED);
        }
        for (int z = 2; z <= 14; z++) {
            set(-6, G - 1, z, RED);
            set(6, G - 1, z, RED);
        }
        label(0.5, G + 4.5, 4.5, "TRAINING", "Red is what you can use: climb it, hang from it, vault it, swing on it.\\nEight lanes ahead, left to right. /tutorial leave to go back.");
        // A red line on the floor out to each lane's start.
        int[] lanes = {-42, -30, -18, -6, 6, 18, 30, 42};
        for (int lx : lanes) for (int z = -10; z <= 1; z++) set(lx, G - 1, z, z % 2 == 0 ? RED : GREY);
        for (int x = -42; x <= 42; x++) set(x, G - 1, -10, GREY);

        vaultLane(-42);
        climbLane(-30);
        gapLane(-18);
        dropLane(-6);
        slideLane(6);
        barsLane(18);
        descentLane(30);
        runLane(42);
    }

    /** 1: low walls in a line, run straight through them (each one a different vault). */
    private static void vaultLane(int cx) {
        label(cx + 0.5, G + 3.5, -11.5, "1 · VAULT", "Sprint at them and keep going: over, never stop.\\nLow wall, the long box (flip it), rail, the double (one vault), the high wall.");
        int x0 = cx - 2, x1 = cx + 2;
        fill(x0, G, -18, x1, G, -18, RED);              // a low wall
        fill(x0, G, -26, x1, G, -28, RED);              // a kong box (deep: dive over it hands first)
        for (int x = x0; x <= x1; x++) set(x, G, -36, Blocks.IRON_BARS.getDefaultState()); // a rail
        fill(x0, G, -44, x1, G, -44, RED);              // two in quick succession
        fill(x0, G, -47, x1, G, -47, RED);
        fill(x0, G, -55, x1, G + 1, -55, WHITE);        // a waist-high: climb-vault (step up, over)
        fill(x0, G + 1, -55, x1, G + 1, -55, RED);
        finish(cx, -60);
    }

    /** 2: walls 2, 3 and 4 high, each with a roof behind and a way down. */
    private static void climbLane(int cx) {
        label(cx + 0.5, G + 3.5, -11.5, "2 · CLIMB", "Run straight at the wall and jump into it: up it,\\ncatch the red edge, pull up. 2, then 3, then 4 high.");
        int x0 = cx - 2, x1 = cx + 2;
        int z = -18;
        for (int h : new int[] {2, 3, 4}) {
            climbWall(x0, x1, z - 4, z, h);
            ladder(cx, G, G + h - 1, z - 5, Direction.NORTH); // the way back down, behind
            z -= 14;
        }
        finish(cx, z + 4);
    }

    /** 3: up onto a rooftop, then roof to roof over gaps 2 to 5, and a drop across to a lower one. */
    private static void gapLane(int cx) {
        label(cx + 0.5, G + 3.5, -11.5, "3 · GAPS", "Up the stairs, then roof to roof. Run and you stride the near ones\\n(2, 3) by yourself; 4 and 5 need the jump. Then down across to the low roof.");
        int x0 = cx - 2, x1 = cx + 2, h = 6;
        // stairs up the side
        for (int i = 0; i < h; i++) {
            if (i > 0) fill(x0, G, -14 - i, x1, G + i - 1, -14 - i, WHITE);
            fill(x0, G + i, -14 - i, x1, G + i, -14 - i, Blocks.QUARTZ_STAIRS.getDefaultState().with(Properties.HORIZONTAL_FACING, Direction.NORTH));
        }
        int z = -20;
        roof(x0, x1, z - 5, z, h);
        z -= 6;
        for (int gap : new int[] {2, 3, 4, 5}) {
            z -= gap;
            roof(x0, x1, z - 5, z, h);
            z -= 6;
        }
        // the drop across: a gap of 3 to a roof 3 lower
        z -= 3;
        roof(x0, x1, z - 5, z, h - 3);
        ladder(cx, G, G + h - 4, z - 6, Direction.NORTH);
        finish(cx, z - 9);
    }

    /** 4: ledges 3, 5, 7 and 10 up: drop off each onto its red square, and learn which ones need the roll. */
    private static void dropLane(int cx) {
        label(cx + 0.5, G + 3.5, -11.5, "4 · DROP", "Climb each one and drop onto the red square.\\nFrom 4 up crouch as you land (roll). From 7 up you must, or it hurts.");
        int x0 = cx - 2, x1 = cx + 2;
        int z = -16;
        for (int h : new int[] {3, 5, 7, 10}) {
            fill(x0, G, z - 3, x1, G + h - 1, z, WHITE);
            fill(x0, G + h - 1, z - 3, x1, G + h - 1, z - 3, RED);   // the edge you go off
            ladder(cx, G, G + h - 1, z + 1, Direction.SOUTH);         // up the near face
            fill(x0, G - 1, z - 8, x1, G - 1, z - 5, RED);            // where you land
            label(cx + 0.5, G + h + 1.5, z - 1.5, h + " UP", h >= 7 ? "roll or fall hard" : h >= 4 ? "roll it" : "land it");
            z -= 14;
        }
        finish(cx, z + 4);
    }

    /** 5: beams at chest height one after another: slide under each (sprint, crouch). */
    private static void slideLane(int cx) {
        label(cx + 0.5, G + 3.5, -11.5, "5 · SLIDE", "Sprint, then crouch: slide under the red beams.\\nChain them: slide, up, slide again.");
        int x0 = cx - 2, x1 = cx + 2;
        for (int z : new int[] {-20, -26, -30, -34, -42, -44}) {
            fill(x0, G + 1, z, x1, G + 1, z, RED);
            set(x0 - 1, G, z, WHITE);
            set(x0 - 1, G + 1, z, WHITE);
            set(x1 + 1, G, z, WHITE);
            set(x1 + 1, G + 1, z, WHITE);
        }
        finish(cx, -50);
    }

    /** 6: monkey bars overhead, a chain to climb, a chain span to cross. */
    private static void barsLane(int cx) {
        label(cx + 0.5, G + 3.5, -11.5, "6 · BARS", "Jump up to the bars and swing along them.\\nThen climb the chain, and cross the span hand over hand.");
        int x0 = cx - 2, x1 = cx + 2;
        // monkey bars between two posts
        fill(x0 - 1, G, -16, x0 - 1, G + 3, -16, WHITE);
        fill(x1 + 1, G, -16, x1 + 1, G + 3, -16, WHITE);
        fill(x0 - 1, G, -32, x0 - 1, G + 3, -32, WHITE);
        fill(x1 + 1, G, -32, x1 + 1, G + 3, -32, WHITE);
        for (int z = -16; z >= -32; z--) set(cx, G + 3, z, Blocks.IRON_BARS.getDefaultState());
        // a chain hanging from a beam: climb it to the platform
        fill(cx - 2, G + 8, -40, cx + 2, G + 8, -44, WHITE);
        fill(cx - 2, G + 8, -40, cx + 2, G + 8, -40, RED);
        BlockState vchain = Blocks.CHAIN.getDefaultState().with(ChainBlock.AXIS, Direction.Axis.Y);
        for (int y = G + 1; y <= G + 8; y++) set(cx, y, -39, vchain);
        set(cx, G + 9, -39, WHITE);
        // the span: a chain across to a second platform
        BlockState zchain = Blocks.CHAIN.getDefaultState().with(ChainBlock.AXIS, Direction.Axis.Z);
        for (int z = -45; z >= -56; z--) set(cx, G + 8, z, zchain);
        fill(cx - 2, G, -57, cx + 2, G + 8, -61, WHITE);
        fill(cx - 2, G + 8, -57, cx + 2, G + 8, -57, RED);
        ladder(cx, G, G + 8, -62, Direction.NORTH);
        finish(cx, -66);
    }

    /** 7: a building's face with ledges stepping down it: get down from the top without falling. */
    private static void descentLane(int cx) {
        label(cx + 0.5, G + 3.5, -11.5, "7 · DESCENT", "Up the ladder round the back, then down the front:\\nhang off a red ledge, drop, catch the next one. Never jump.");
        int x0 = cx - 3, x1 = cx + 3, h = 16;
        int zf = -20; // the front face (south side)
        fill(x0, G, zf - 6, x1, G + h - 1, zf - 1, WHITE);
        fill(x0, G + h - 1, zf - 1, x1, G + h - 1, zf - 1, RED);
        // ledges sticking out of the face every 3 blocks, alternating sides so each drop is a little way over
        int side = 0;
        for (int y = G + h - 4; y >= G + 3; y -= 3) {
            int lx0 = side % 2 == 0 ? x0 : cx, lx1 = side % 2 == 0 ? cx : x1;
            fill(lx0, y, zf, lx1, y, zf, RED);
            side++;
        }
        for (int y = G + 1; y < G + h - 2; y += 3) for (int x = x0 + 1; x < x1; x += 2) set(x, y, zf - 1, GLASS);
        ladder(cx, G, G + h - 1, zf - 7, Direction.NORTH);
        finish(cx, zf + 6 > -12 ? -14 : zf + 6);
    }

    /** 8: all of it at once, one line over the rooftops. */
    private static void runLane(int cx) {
        label(cx + 0.5, G + 3.5, -11.5, "8 · RUN", "Everything, no stopping: climb, run the roofs, jump, vault,\\nslide, drop and roll, climb again. Count your time.");
        int x0 = cx - 2, x1 = cx + 2;
        climbWall(x0, x1, -22, -16, 3);                       // up
        roof(x0, x1, -36, -23, 3);                            // roof run (joined on)
        fill(x0, G + 3, -30, x1, G + 3, -30, RED);            // a vault on the roof
        roof(x0, x1, -52, -40, 3);                            // a 3 gap to the next
        fill(x0, G + 4, -46, x1, G + 4, -46, RED);            // a duct to slide under
        fill(x0, G + 3, -46, x0, G + 3, -46, WHITE);
        fill(x1, G + 3, -46, x1, G + 3, -46, WHITE);
        fill(x0, G - 1, -60, x1, G - 1, -56, RED);            // drop off the end and roll
        climbWall(x0, x1, -72, -66, 4);                       // and up again
        fill(x0, G + 3, -73, x1, G + 3, -80, WHITE);
        ladder(cx, G, G + 3, -81, Direction.NORTH);
        finish(cx, -86);
    }

    /** A lane's end: a red stripe across the floor. */
    private static void finish(int cx, int z) {
        fill(cx - 3, G - 1, z, cx + 3, G - 1, z, RED);
        fill(cx - 3, G - 1, z - 1, cx + 3, G - 1, z - 1, GREY);
    }
}
