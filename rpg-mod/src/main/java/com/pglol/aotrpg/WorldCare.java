package com.pglol.aotrpg;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.CropBlock;
import net.minecraft.block.FluidBlock;
import net.minecraft.block.SaplingBlock;
import net.minecraft.block.StemBlock;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtHelper;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.GameMode;
import net.minecraft.world.World;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Keeps the world clean.
 * Protection: players cannot break or place blocks in the overworld (Paradis, Marley), except in
 * build zones set by operators. Operators in creative mode can always build.
 * Regeneration: blocks destroyed by anything else (titans, explosions, fire, mobs) are remembered
 * and put back after a delay, when no player is right there. Blocks that mobs or falling blocks drop
 * where there was air (thrown debris) are removed again. Commands and operator edits are permanent.
 */
public final class WorldCare {
    public static final class Zone {
        public String name;
        public int x1, z1, x2, z2;

        boolean contains(int x, int z) {
            return x >= Math.min(x1, x2) && x <= Math.max(x1, x2) && z >= Math.min(z1, z2) && z <= Math.max(z1, z2);
        }
    }

    public static final class Config {
        public boolean protect = true;
        public boolean regen = true;
        public int regenDelaySeconds = 300;
        public int blocksPerSecond = 80;
        /** Vanilla loot tables in chests and barrels (off: loot comes from quests, bosses and drops). */
        public boolean vanillaChestLoot = false;
        /** Vanilla monsters, patrols and wandering traders in this world (off: titans are the only monsters,
         *  whatever world this is: a new one gets the same, nothing to set up). */
        public boolean vanillaMobs = false;
        public List<Zone> buildZones = new ArrayList<>();
    }

    /** debris: something landed here (thrown or fallen blocks); put the original back over it. */
    private record Entry(BlockState state, NbtCompound be, long at, boolean debris) { }

    /** Above zero while a non-player entity ticks (falling blocks, mobs): blocks they place are debris. */
    public static int mobTicking;

    private static final int MAX_ENTRIES = 250_000;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    /** Set while a command runs or we restore, so those changes are not recorded. */
    private static final ThreadLocal<Integer> quiet = ThreadLocal.withInitial(() -> 0);

    public Config config = new Config();
    private final Map<Long, Entry> changed = new HashMap<>();
    private MinecraftServer server;
    private Path dir;
    private boolean full;

    public static void quiet(boolean on) {
        quiet.set(Math.max(0, quiet.get() + (on ? 1 : -1)));
    }

    public void open(MinecraftServer server) {
        this.server = server;
        dir = server.getSavePath(WorldSavePath.ROOT).resolve("aot_rpg");
        changed.clear();
        try {
            Path f = dir.resolve("protection.json");
            if (Files.exists(f)) config = GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), Config.class);
        } catch (Exception e) {
            AotRpg.LOG.error("Could not read protection.json", e);
        }
        if (config == null) config = new Config();
        if (config.buildZones == null) config.buildZones = new ArrayList<>();
        saveConfig();
        try {
            Path f = dir.resolve("regen.nbt");
            if (Files.exists(f)) {
                NbtCompound root = NbtIo.readCompressed(f, NbtSizeTracker.ofUnlimitedBytes());
                NbtList list = root.getList("b", NbtElement.COMPOUND_TYPE);
                for (int i = 0; i < list.size(); i++) {
                    NbtCompound c = list.getCompound(i);
                    BlockState st = NbtHelper.toBlockState(Registries.BLOCK.getReadOnlyWrapper(), c.getCompound("s"));
                    changed.put(c.getLong("p"), new Entry(st, c.contains("e") ? c.getCompound("e") : null, c.getLong("t"), c.getBoolean("d")));
                }
            }
        } catch (Exception e) {
            AotRpg.LOG.error("Could not read regen.nbt", e);
        }
    }

    private static final java.util.Set<String> BANNED = java.util.Set.of(
        "zombie", "husk", "drowned", "zombie_villager", "skeleton", "stray", "bogged", "creeper", "spider",
        "cave_spider", "enderman", "witch", "slime", "phantom", "silverfish", "pillager", "vindicator", "evoker",
        "ravager", "vex", "wandering_trader", "trader_llama", "illusioner", "breeze");

    /** At start: no vanilla natural spawning (the titan pack spawns animals and titans itself). */
    public void spawnRules(MinecraftServer s) {
        if (config.vanillaMobs) return;
        var g = s.getGameRules();
        g.get(net.minecraft.world.GameRules.DO_MOB_SPAWNING).set(false, s);
        g.get(net.minecraft.world.GameRules.DO_PATROL_SPAWNING).set(false, s);
        g.get(net.minecraft.world.GameRules.DO_TRADER_SPAWNING).set(false, s);
        g.get(net.minecraft.world.GameRules.DO_INSOMNIA).set(false, s);
    }

    /** A vanilla monster turning up in the overworld anyway (old chunks, spawners): gone. */
    public boolean unwanted(net.minecraft.entity.Entity e) {
        if (config.vanillaMobs || e.hasCustomName() || e.getWorld().getRegistryKey() != World.OVERWORLD) return false;
        var id = net.minecraft.registry.Registries.ENTITY_TYPE.getId(e.getType());
        return id.getNamespace().equals("minecraft") && BANNED.contains(id.getPath());
    }

    public void saveConfig() {
        try {
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("protection.json"), GSON.toJson(config), StandardCharsets.UTF_8);
        } catch (Exception e) {
            AotRpg.LOG.error("Could not save protection.json", e);
        }
    }

    public void save() {
        if (dir == null) return;
        try {
            NbtList list = new NbtList();
            for (var e : changed.entrySet()) {
                NbtCompound c = new NbtCompound();
                c.putLong("p", e.getKey());
                c.put("s", NbtHelper.fromBlockState(e.getValue().state()));
                if (e.getValue().be() != null) c.put("e", e.getValue().be());
                c.putLong("t", e.getValue().at());
                if (e.getValue().debris()) c.putBoolean("d", true);
                list.add(c);
            }
            NbtCompound root = new NbtCompound();
            root.put("b", list);
            Files.createDirectories(dir);
            NbtIo.writeCompressed(root, dir.resolve("regen.nbt"));
        } catch (Exception e) {
            AotRpg.LOG.error("Could not save regen.nbt", e);
        }
    }

    public int pending() {
        return changed.size();
    }

    public boolean inBuildZone(int x, int z) {
        for (Zone zn : config.buildZones) if (zn.contains(x, z)) return true;
        return false;
    }

    /** Can this player change blocks here? */
    public boolean canBuild(PlayerEntity p, BlockPos pos) {
        if (p.getWorld().getRegistryKey() == Homes.WORLD) {
            // In the home world you build only in your own home and yard.
            if (p instanceof ServerPlayerEntity sp && sp.interactionManager.getGameMode() == GameMode.CREATIVE && sp.hasPermissionLevel(2)) return true;
            return p instanceof ServerPlayerEntity sp && AotRpg.HOMES.canBuild(sp, pos);
        }
        // The balloons are nobody's to take apart.
        if (p.getWorld().getRegistryKey() == Extraction.SKY) {
            return p instanceof ServerPlayerEntity sp && sp.interactionManager.getGameMode() == GameMode.CREATIVE && sp.hasPermissionLevel(2);
        }
        if (!config.protect || p.getWorld().getRegistryKey() != World.OVERWORLD) return true;
        if (p instanceof ServerPlayerEntity sp && sp.interactionManager.getGameMode() == GameMode.CREATIVE && sp.hasPermissionLevel(2)) return true;
        return inBuildZone(pos.getX(), pos.getZ()) || (p instanceof ServerPlayerEntity sp && AotRpg.HOMES.ownsPlotAt(sp, pos));
    }

    public void deny(PlayerEntity p) {
        if (p instanceof ServerPlayerEntity sp) {
            sp.sendMessage(Text.literal("This land is protected.").formatted(Formatting.GRAY), true);
            sp.playerScreenHandler.syncState();
        }
    }

    private static boolean transientBlock(BlockState s) {
        return s.isAir() || s.getBlock() instanceof FluidBlock || s.isOf(Blocks.FIRE) || s.isOf(Blocks.SOUL_FIRE)
            || s.isOf(Blocks.MOVING_PISTON) || s.isOf(Blocks.FROSTED_ICE);
    }

    /** Fires lit on protected land (a shifter's rampage, burning titans): put out after a few seconds. */
    private final Map<Long, Long> fires = new java.util.HashMap<>();

    /** What wrecked, burnt ground turns into (a shifter's steam and blast, a titan's stamp): never natural growth. */
    private static boolean scorch(BlockState s) {
        return s.isOf(Blocks.BLACKSTONE) || s.isOf(Blocks.BASALT) || s.isOf(Blocks.SMOOTH_BASALT) || s.isOf(Blocks.POLISHED_BASALT)
            || s.isOf(Blocks.COBBLESTONE) || s.isOf(Blocks.MOSSY_COBBLESTONE) || s.isOf(Blocks.COBBLED_DEEPSLATE) || s.isOf(Blocks.GRAVEL)
            || s.isOf(Blocks.COARSE_DIRT) || s.isOf(Blocks.ROOTED_DIRT) || s.isOf(Blocks.MAGMA_BLOCK) || s.isOf(Blocks.NETHERRACK)
            || s.isOf(Blocks.OBSIDIAN) || s.isOf(Blocks.CRYING_OBSIDIAN) || s.isOf(Blocks.TUFF) || s.isOf(Blocks.SOUL_SOIL)
            || s.isOf(Blocks.SOUL_SAND) || s.isOf(Blocks.GILDED_BLACKSTONE) || s.isOf(Blocks.DEEPSLATE) || s.isOf(Blocks.ANDESITE)
            || s.isOf(Blocks.STONE) || s.isOf(Blocks.CRACKED_STONE_BRICKS) || s.isOf(Blocks.CRACKED_DEEPSLATE_BRICKS)
            || s.isOf(Blocks.CRACKED_POLISHED_BLACKSTONE_BRICKS) || s.isOf(Blocks.COAL_BLOCK) || s.isOf(Blocks.BLACK_CONCRETE_POWDER)
            || s.isOf(Blocks.GRAY_CONCRETE_POWDER);
    }

    /** Unmistakably burnt (what a blast leaves, never what the land was built from). */
    private static boolean charred(BlockState s) {
        return s.isOf(Blocks.BLACKSTONE) || s.isOf(Blocks.BASALT) || s.isOf(Blocks.SMOOTH_BASALT) || s.isOf(Blocks.POLISHED_BASALT)
            || s.isOf(Blocks.COARSE_DIRT) || s.isOf(Blocks.MAGMA_BLOCK) || s.isOf(Blocks.NETHERRACK) || s.isOf(Blocks.SOUL_SOIL)
            || s.isOf(Blocks.GILDED_BLACKSTONE) || s.isOf(Blocks.COAL_BLOCK);
    }

    /**
     * Burnt ground that was never recorded (wrecked before regen knew to watch for it): within the radius,
     * charred blocks (and cobble / gravel right beside them) become ground again: grass on top, dirt under;
     * lone burnt stumps standing in the open go. Not recorded itself.
     */
    public static int heal(ServerWorld w, BlockPos at, int radius) {
        int n = 0;
        quiet(true);
        try {
            BlockPos.Mutable m = new BlockPos.Mutable();
            for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radius * radius) continue;
                int x = at.getX() + dx, z = at.getZ() + dz;
                int top = w.getTopY(net.minecraft.world.Heightmap.Type.WORLD_SURFACE, x, z);
                for (int y = top; y >= Math.max(w.getBottomY(), at.getY() - 24); y--) {
                    m.set(x, y, z);
                    BlockState s = w.getBlockState(m);
                    boolean burnt = charred(s);
                    if (!burnt && (s.isOf(Blocks.COBBLESTONE) || s.isOf(Blocks.GRAVEL) || s.isOf(Blocks.COBBLED_DEEPSLATE))) burnt = nearCharred(w, m);
                    if (!burnt) {
                        if (!s.isAir() && y < top - 6) break; // past the wreck: sound ground below
                        continue;
                    }
                    int open = 0;
                    for (var d : net.minecraft.util.math.Direction.Type.HORIZONTAL) if (w.getBlockState(m.offset(d)).isAir()) open++;
                    BlockState to;
                    if (open >= 3) to = Blocks.AIR.getDefaultState();
                    else to = w.getBlockState(m.up()).isAir() ? Blocks.GRASS_BLOCK.getDefaultState() : Blocks.DIRT.getDefaultState();
                    w.setBlockState(m, to, Block.NOTIFY_LISTENERS);
                    n++;
                }
            }
        } finally {
            quiet(false);
        }
        return n;
    }

    private static boolean nearCharred(ServerWorld w, BlockPos p) {
        for (int dx = -2; dx <= 2; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -2; dz <= 2; dz++)
            if (charred(w.getBlockState(p.add(dx, dy, dz)))) return true;
        return false;
    }

    /** Called from the World mixin before any block change on the server. */
    public void beforeChange(ServerWorld w, BlockPos pos, BlockState next) {
        if ((next.isOf(Blocks.FIRE) || next.isOf(Blocks.SOUL_FIRE)) && config.protect && w.getRegistryKey() == World.OVERWORLD
            && quiet.get() == 0 && !inBuildZone(pos.getX(), pos.getZ()) && !HomePlots.ownedAt(pos) && fires.size() < 20000) {
            fires.putIfAbsent(pos.asLong(), w.getTime());
        }
        // Cheapest checks first: this runs for every block change on the server.
        boolean destroyed = next.isAir() || next.getBlock() instanceof FluidBlock || next.isOf(Blocks.FIRE) || next.isOf(Blocks.SOUL_FIRE);
        boolean burnt = !destroyed && scorch(next);
        if (!destroyed && !burnt && mobTicking <= 0) return;
        if (!config.regen || full || w.getRegistryKey() != World.OVERWORLD || quiet.get() > 0) return;
        long key = pos.asLong();
        if (!destroyed) {
            // A block appearing where there was air or water while a mob or falling block ticks:
            // debris from titans and explosions (villager crops and saplings are left alone).
            if (next.getBlock() instanceof CropBlock || next.getBlock() instanceof StemBlock || next.getBlock() instanceof SaplingBlock) return;
            BlockState old = w.getBlockState(pos);
            if (old.isOf(Blocks.MOVING_PISTON) || inBuildZone(pos.getX(), pos.getZ())) return;
            if (!transientBlock(old)) {
                // Not dropped on open ground but made into something else: ground burnt and wrecked by a
                // shifter (scorched stone, coarse dirt...), or anything a mob or titan turned. The original
                // goes back over it, like debris.
                if (old.getBlock() == next.getBlock() || changed.containsKey(key) || HomePlots.ownedAt(pos) && !burnt) return;
                NbtCompound be = null;
                BlockEntity ent = w.getBlockEntity(pos);
                if (ent != null) {
                    be = ent.createNbt(w.getRegistryManager());
                    be.remove("Items");
                }
                changed.put(key, new Entry(old, be, w.getTime(), true));
                if (changed.size() >= MAX_ENTRIES) full = true;
                return;
            }
            Entry e = changed.get(key);
            if (e != null) {
                if (!e.debris()) changed.put(key, new Entry(e.state(), e.be(), e.at(), true));
            } else {
                changed.put(key, new Entry(old, null, w.getTime(), true));
            }
            return;
        }
        if (changed.containsKey(key)) return; // keep the first, original state
        BlockState old = w.getBlockState(pos);
        // Owned plots too: what titans, shifters and explosions wreck there is put back like anywhere
        // else. What the owner breaks by hand is forgotten straight after (see the block-break hook).
        if (transientBlock(old) || inBuildZone(pos.getX(), pos.getZ())) return;
        NbtCompound be = null;
        BlockEntity ent = w.getBlockEntity(pos);
        if (ent != null) {
            be = ent.createNbt(w.getRegistryManager());
            be.remove("Items"); // contents dropped already; never duplicate loot
        }
        changed.put(key, new Entry(old, be, w.getTime(), false));
        if (changed.size() >= MAX_ENTRIES) {
            full = true;
            AotRpg.LOG.warn("World regeneration is tracking {} blocks; not recording more until some are restored.", MAX_ENTRIES);
        }
    }

    /** Puts out fires on protected land that have burned for 3 seconds (they never spread through town). */
    private void snuff() {
        ServerWorld w = server.getOverworld();
        long now = w.getTime();
        quiet(true);
        try {
            for (var it = fires.entrySet().iterator(); it.hasNext(); ) {
                var e = it.next();
                if (now - e.getValue() < 60) continue;
                it.remove();
                BlockPos pos = BlockPos.fromLong(e.getKey());
                if (!w.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) continue;
                BlockState s = w.getBlockState(pos);
                if (s.isOf(Blocks.FIRE) || s.isOf(Blocks.SOUL_FIRE)) {
                    w.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS);
                    if (w.random.nextInt(4) == 0) {
                        w.spawnParticles(net.minecraft.particle.ParticleTypes.SMOKE, pos.getX() + 0.5, pos.getY() + 0.3, pos.getZ() + 0.5, 3, 0.2, 0.1, 0.2, 0.01);
                    }
                }
            }
        } finally {
            quiet(false);
        }
    }

    /**
     * Harvested (a felled tree, a mined vein): it grows back, but not for a while, and never while
     * anyone watches (the usual rule for mending).
     */
    public void regrowLater(BlockPos pos, long extraTicks) {
        Entry e = changed.get(pos.asLong());
        if (e != null) changed.put(pos.asLong(), new Entry(e.state(), e.be(), e.at() + extraTicks, e.debris()));
    }

    /** A block an operator removed on purpose stays removed. */
    public void forget(BlockPos pos) {
        changed.remove(pos.asLong());
    }

    public void forgetAll() {
        changed.clear();
        full = false;
    }

    /** Once a second: restore what is due, bottom up, away from players. */
    public void tick(long ticks, boolean force) {
        mobTicking = 0; // safety: never left raised by an entity that crashed mid-tick
        if (!fires.isEmpty() && ticks % 20 == 3) snuff();
        if (changed.isEmpty() || (!config.regen && !force)) return;
        if (ticks % (20 * 300) == 0) save();
        if (!force && ticks % 20 != 0) return;
        ServerWorld w = server.getOverworld();
        long now = w.getTime();
        // Towns mend quickly (at most a minute after the damage).
        long delay = Math.min(config.regenDelaySeconds, 60) * 20L;
        int budget = force ? Integer.MAX_VALUE : Math.max(160, config.blocksPerSecond);
        // Only gather what can be mended this second (never sort the whole backlog), and open at most
        // one far-off chunk a second (loading chunks from disk is what costs).
        int loads = force ? 256 : 1;
        java.util.Set<Long> opened = new java.util.HashSet<>();
        List<Map.Entry<Long, Entry>> due = new ArrayList<>();
        for (var e : changed.entrySet()) {
            if (!force && now - e.getValue().at() < delay) continue;
            BlockPos pos = BlockPos.fromLong(e.getKey());
            int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
            if (!w.isChunkLoaded(cx, cz)) {
                long ck = net.minecraft.util.math.ChunkPos.toLong(cx, cz);
                if (!opened.contains(ck)) {
                    if (opened.size() >= loads) continue;
                    opened.add(ck);
                }
            }
            due.add(e);
            if (!force && due.size() >= budget * 2) break;
        }
        if (due.isEmpty()) return;
        for (long ck : opened) w.getChunk(net.minecraft.util.math.ChunkPos.getPackedX(ck), net.minecraft.util.math.ChunkPos.getPackedZ(ck));
        due.sort((x, y) -> Integer.compare(BlockPos.unpackLongY(x.getKey()), BlockPos.unpackLongY(y.getKey())));
        quiet(true);
        try {
            for (var e : due) {
                if (budget <= 0) break;
                BlockPos pos = BlockPos.fromLong(e.getKey());
                if (!w.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) continue;
                if (!force && w.getClosestPlayer(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 4, false) != null) continue;
                changed.remove(e.getKey());
                BlockState cur = w.getBlockState(pos);
                Entry en = e.getValue();
                if (cur.isOf(Blocks.MOVING_PISTON) || cur.equals(en.state())) continue;
                // Debris is always cleared; otherwise something new there (a villager replanted,
                // an operator built) is left alone.
                if (!en.debris() && !transientBlock(cur)) continue;
                w.setBlockState(pos, en.state(), Block.NOTIFY_LISTENERS | Block.FORCE_STATE);
                if (en.be() != null) {
                    BlockEntity ent = w.getBlockEntity(pos);
                    if (ent != null) {
                        ent.read(en.be(), w.getRegistryManager());
                        ent.markDirty();
                    }
                }
                budget--;
            }
        } finally {
            quiet(false);
        }
        if (changed.size() < MAX_ENTRIES * 9 / 10) full = false;
    }
}
