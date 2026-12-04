package net.pglol.kata;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.particle.BlockStateParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;
import net.minecraft.world.WorldEvents;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Walls take a beating and come back. A strike that meets a wall instead of a body cracks it (the crack
 * shows and grows with each blow); hit enough, or a body slammed into it hard enough, and the block
 * breaks out. Cracks fade after a few seconds without being hit, and a broken block grows back where it
 * was a few seconds later (once nobody's standing in its space). Nothing is ever dropped or lost: blocks
 * with contents, unbreakable ones and very hard ones only ever crack, and anything still broken when the
 * server stops (or after a crash, on the next start) is put back.
 */
public final class Walls {
    private Walls() {}

    /** Whether blocks can break out at all (cracks always show). Toggled with /kata walls. */
    public static boolean breaking = true;
    /** How long a broken block stays out (ticks). */
    private static final int REGROW = 140;
    /** Cracks start fading after this long without a blow (ticks). */
    private static final int FADE_AFTER = 60;

    private static final class Crack {
        final int id;
        float dmg;
        int last, shown = -1;

        Crack(int id) {
            this.id = id;
        }
    }

    private record Key(RegistryKey<World> dim, BlockPos pos) { }

    private record Broken(RegistryKey<World> dim, BlockPos pos, BlockState state, int at) { }

    private static final Map<Key, Crack> CRACKS = new HashMap<>();
    private static final List<Broken> BROKEN = new ArrayList<>();
    private static int ids;
    private static MinecraftServer server;

    static void register() {
        ServerTickEvents.END_SERVER_TICK.register(Walls::tick);
        ServerLifecycleEvents.SERVER_STARTED.register(s -> {
            server = s;
            recover(s);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> {
            clearChunks();
            restoreAll(s);
        });
        // A chunk of rubble saved with the world (a crash, a chunk unloaded mid-flight): gone when it comes back.
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents.ENTITY_LOAD.register((e, w) -> {
            if (e.getCommandTags().contains(DEBRIS) && CHUNKS.stream().noneMatch(c -> c.e == e)) e.discard();
        });
    }

    // ---- strikes meeting a wall ----

    /**
     * A strike that touched nobody: if the limb's line ran into a wall within reach, it hits the wall.
     * Lights chip it; a full heavy cracks it deep (two of them and it's through).
     */
    static void strike(ServerPlayerEntity p, Fighting.Move m, float power) {
        float pitch = MathHelper.clamp(p.getPitch(), -35, 35);
        Vec3d look = Vec3d.fromPolar(pitch, p.getYaw());
        Vec3d from = p.getEyePos().add(0, m.leg() ? -0.75 : -0.25, 0);
        double reach = m.leg() ? 2.2 : 1.9;
        BlockHitResult r = p.getWorld().raycast(new RaycastContext(from, from.add(look.multiply(reach)), RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, p));
        if (r.getType() != HitResult.Type.BLOCK || !(p.getWorld() instanceof ServerWorld w)) return;
        float amount = (m.heavy() ? 0.28f + 0.5f * power : 0.11f) * (m.leg() ? 1.2f : 1f);
        BlockState hitState = w.getBlockState(r.getBlockPos());
        crack(w, r.getBlockPos(), amount, r.getPos(), p);
        // A heavy one knocks chips out of the face.
        if (m.heavy() && !w.getBlockState(r.getBlockPos()).isAir()) debris(w, r.getPos(), hitState, r.getSide(), 2 + (int) (power * 3), 0.14);
    }

    /**
     * A body slammed into a wall at speed (blocks a tick): the blocks it hit at the back and shoulders
     * crack or burst.
     */
    static void slam(Entity p, double speed) {
        if (!(p.getWorld() instanceof ServerWorld w)) return;
        float amount = (float) MathHelper.clamp((speed - 0.15) * 3.2, 0.35, 1.8);
        Box b = p.getBoundingBox();
        Entity by = p instanceof ServerPlayerEntity ? p : null;
        // The face it hit (the side with the most wall at the back and shoulders): a crater there.
        for (Direction d : Direction.Type.HORIZONTAL) {
            double cx = (b.minX + b.maxX) / 2 + d.getOffsetX() * (b.getLengthX() / 2 + 0.2);
            double cz = (b.minZ + b.maxZ) / 2 + d.getOffsetZ() * (b.getLengthZ() / 2 + 0.2);
            for (double y : new double[] {1.1, 0.4, 1.6}) {
                BlockPos at = BlockPos.ofFloored(cx, b.minY + y, cz);
                if (w.getBlockState(at).getCollisionShape(w, at).isEmpty()) continue;
                crater(w, at, new Vec3d(cx, b.minY + y, cz), amount, by, d.getOpposite());
                return;
            }
        }
    }

    /** A body driven into the ground (a slam): a crater in the floor under it. */
    public static void crater(ServerWorld w, BlockPos center, Vec3d at, float amount, Entity by) {
        crater(w, center, at, amount, by, Direction.UP);
    }

    /**
     * A crater: the block hit takes the blow, the ones around it in the same face crack with it (less the
     * further out), and chunks of it burst out of the face (out the way `out`), tumbling down and lying a
     * moment before they're gone.
     */
    public static void crater(ServerWorld w, BlockPos center, Vec3d at, float amount, Entity by, Direction out) {
        BlockState s = w.getBlockState(center);
        crack(w, center, amount, at, by);
        // The face's own two directions (a wall: along it and up it; the floor: both ways across it).
        Direction.Axis n = out.getAxis();
        for (int i = -1; i <= 1; i++)
            for (int j = -1; j <= 1; j++) {
                if (i == 0 && j == 0) continue;
                BlockPos q = switch (n) {
                    case X -> center.add(0, i, j);
                    case Z -> center.add(i, j, 0);
                    default -> center.add(i, 0, j);
                };
                float fall = (Math.abs(i) + Math.abs(j) == 1 ? 0.6f : 0.35f) * amount;
                if (w.random.nextFloat() < 0.85f) crack(w, q, fall, Vec3d.ofCenter(q), by);
            }
        if (!s.isAir()) debris(w, at, s, out, 7 + (int) (amount * 10), 0.12 + amount * 0.18);
    }

    // ---- chunks knocked out of a wall: small pieces of the block itself, thrown out, tumbling, then gone ----

    private static final class Chunk {
        final net.minecraft.entity.decoration.DisplayEntity.BlockDisplayEntity e;
        Vec3d v;
        int life;

        Chunk(net.minecraft.entity.decoration.DisplayEntity.BlockDisplayEntity e, Vec3d v, int life) {
            this.e = e;
            this.v = v;
            this.life = life;
        }
    }

    private static final List<Chunk> CHUNKS = new ArrayList<>();
    private static final String DEBRIS = "kata_debris";

    private static void debris(ServerWorld w, Vec3d at, BlockState s, Direction out, int count, double speed) {
        debris(w, at, s, out, count, speed, 0.12f, 0.2f, 0);
    }

    private static void debris(ServerWorld w, Vec3d at, BlockState s, Direction out, int count, double speed, float minSize, float sizeRange, int life) {
        if (CHUNKS.size() > 220) return;
        Vec3d o = new Vec3d(out.getOffsetX(), out.getOffsetY(), out.getOffsetZ());
        for (int i = 0; i < count; i++) {
            try {
                var e = new net.minecraft.entity.decoration.DisplayEntity.BlockDisplayEntity(net.minecraft.entity.EntityType.BLOCK_DISPLAY, w);
                float sc = minSize + w.random.nextFloat() * sizeRange;
                org.joml.Quaternionf q = new org.joml.Quaternionf().rotateXYZ(w.random.nextFloat() * 6.28f, w.random.nextFloat() * 6.28f, w.random.nextFloat() * 6.28f);
                net.minecraft.nbt.NbtCompound nbt = new net.minecraft.nbt.NbtCompound();
                nbt.put("block_state", net.minecraft.nbt.NbtHelper.fromBlockState(s));
                net.minecraft.nbt.NbtCompound tr = new net.minecraft.nbt.NbtCompound();
                tr.put("translation", floats(-sc / 2, -sc / 2, -sc / 2));
                tr.put("left_rotation", floats(q.x, q.y, q.z, q.w));
                tr.put("scale", floats(sc, sc, sc));
                tr.put("right_rotation", floats(0, 0, 0, 1));
                nbt.put("transformation", tr);
                nbt.putInt("teleport_duration", 2);
                e.readNbt(nbt);
                Vec3d spot = speed <= 0 ? at.add((w.random.nextDouble() - 0.5) * 0.7, (w.random.nextDouble() - 0.5) * 0.7, (w.random.nextDouble() - 0.5) * 0.7)
                    : at.add(o.multiply(0.15)).add((w.random.nextDouble() - 0.5) * 0.6, (w.random.nextDouble() - 0.5) * 0.6, (w.random.nextDouble() - 0.5) * 0.6);
                e.refreshPositionAndAngles(spot.x, spot.y, spot.z, 0, 0);
                e.addCommandTag(DEBRIS);
                Vec3d v = o.multiply(speed * (0.5 + w.random.nextDouble()))
                    .add((w.random.nextDouble() - 0.5) * speed, w.random.nextDouble() * speed * 0.8, (w.random.nextDouble() - 0.5) * speed);
                Chunk c = new Chunk(e, v, life > 0 ? life : 120 + w.random.nextInt(80)); // lying in the rubble a good while
                CHUNKS.add(c); // (listed first: a piece of ours isn't taken for an old one as it loads)
                if (!w.spawnEntity(e)) CHUNKS.remove(c);
            } catch (Exception ex) {
                return; // (pieces are only for show)
            }
        }
    }

    private static net.minecraft.nbt.NbtList floats(float... f) {
        net.minecraft.nbt.NbtList l = new net.minecraft.nbt.NbtList();
        for (float x : f) l.add(net.minecraft.nbt.NbtFloat.of(x));
        return l;
    }

    private static void tickChunks() {
        for (Iterator<Chunk> it = CHUNKS.iterator(); it.hasNext(); ) {
            Chunk c = it.next();
            if (!c.e.isAlive() || --c.life <= 0) {
                c.e.discard();
                it.remove();
                continue;
            }
            if (c.v.lengthSquared() < 1e-5) continue; // lying where it fell
            Vec3d p = c.e.getPos(), next = p.add(c.v);
            BlockPos b = BlockPos.ofFloored(next);
            if (!c.e.getWorld().getBlockState(b).getCollisionShape(c.e.getWorld(), b).isEmpty()) {
                // Hit something: it skids and stops (a bounce off the floor, a dead stop on a wall).
                boolean floor = c.v.y < 0 && !c.e.getWorld().getBlockState(BlockPos.ofFloored(p.x, next.y, p.z)).getCollisionShape(c.e.getWorld(), BlockPos.ofFloored(p.x, next.y, p.z)).isEmpty();
                c.v = floor ? new Vec3d(c.v.x * 0.4, Math.abs(c.v.y) < 0.12 ? 0 : -c.v.y * 0.25, c.v.z * 0.4) : new Vec3d(-c.v.x * 0.2, c.v.y, -c.v.z * 0.2);
                if (c.v.horizontalLengthSquared() < 0.0004 && Math.abs(c.v.y) < 0.01) c.v = Vec3d.ZERO;
                continue;
            }
            c.e.setPosition(next);
            c.v = new Vec3d(c.v.x * 0.96, c.v.y - 0.045, c.v.z * 0.96);
        }
    }

    private static void clearChunks() {
        for (Chunk c : CHUNKS) c.e.discard();
        CHUNKS.clear();
    }

    /** A blow of `amount` (1 is through) on the block at pos, felt at `at`. */
    public static void crack(ServerWorld w, BlockPos pos, float amount, Vec3d at, Entity by) {
        BlockState s = w.getBlockState(pos);
        if (s.isAir() || s.getCollisionShape(w, pos).isEmpty()) return;
        float hard = s.getHardness(w, pos);
        if (hard < 0) return; // bedrock and the like: not a mark on it
        // Harder stuff takes more (stone about as given, deepslate and bricks a little more).
        amount /= Math.max(0.6f, Math.min(3f, hard / 1.5f + 0.2f));
        int now = w.getServer().getTicks();
        Key k = new Key(w.getRegistryKey(), pos.toImmutable());
        Crack c = CRACKS.computeIfAbsent(k, x -> new Crack(-1_000_000 - (ids++ & 0xFFFFF)));
        c.dmg += amount;
        c.last = now;
        // Dust and chips off it, and the knock of it.
        w.spawnParticles(new BlockStateParticleEffect(ParticleTypes.BLOCK, s), at.x, at.y, at.z, 4 + (int) (amount * 18), 0.12, 0.12, 0.12, 0.12);
        w.playSound(null, pos, s.getSoundGroup().getHitSound(), SoundCategory.BLOCKS, 0.7f + amount, 0.6f + w.random.nextFloat() * 0.2f);
        if (c.dmg >= 1 && canBreak(w, pos, s, by)) {
            w.setBlockBreakingInfo(c.id, pos, -1);
            CRACKS.remove(k);
            w.syncWorldEvent(WorldEvents.BLOCK_BROKEN, pos, Block.getRawIdFromState(s));
            Vec3d fromHit = Vec3d.ofCenter(pos).subtract(at);
            debris(w, Vec3d.ofCenter(pos), s, Direction.getFacing(-fromHit.x, -fromHit.y, -fromHit.z), 9, 0.22);
            // What's left of it in the hole: jagged pieces still stuck in its edges, until it grows back.
            debris(w, Vec3d.ofCenter(pos), s, Direction.UP, 5, 0, 0.3f, 0.2f, REGROW);
            // Out, with nothing dropped and nothing next to it knocked off.
            w.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS | Block.SKIP_DROPS | Block.FORCE_STATE);
            BROKEN.add(new Broken(w.getRegistryKey(), pos.toImmutable(), s, now));
            save();
            return;
        }
        c.dmg = Math.min(c.dmg, 0.95f);
        show(w, pos, c);
    }

    private static boolean canBreak(ServerWorld w, BlockPos pos, BlockState s, Entity by) {
        if (!breaking || s.hasBlockEntity() || !s.getFluidState().isEmpty() || s.getHardness(w, pos) > 4) return false;
        if (!w.getWorldBorder().contains(pos)) return false;
        return !(by instanceof ServerPlayerEntity sp) || sp.canModifyAt(w, pos);
    }

    private static void show(ServerWorld w, BlockPos pos, Crack c) {
        int stage = MathHelper.clamp((int) (c.dmg * 10), 0, 9);
        if (c.dmg <= 0.02f) stage = -1;
        if (stage != c.shown) {
            w.setBlockBreakingInfo(c.id, pos, stage);
            c.shown = stage;
        }
    }

    // ---- healing ----

    private static void tick(MinecraftServer s) {
        server = s;
        if (!CHUNKS.isEmpty()) tickChunks();
        int now = s.getTicks();
        if (!CRACKS.isEmpty() && now % 5 == 0) {
            for (Iterator<Map.Entry<Key, Crack>> it = CRACKS.entrySet().iterator(); it.hasNext(); ) {
                var e = it.next();
                Crack c = e.getValue();
                if (now - c.last < FADE_AFTER) continue;
                ServerWorld w = s.getWorld(e.getKey().dim());
                c.dmg -= 0.06f;
                if (w == null) {
                    it.remove();
                    continue;
                }
                show(w, e.getKey().pos(), c);
                if (c.dmg <= 0.02f) it.remove();
            }
        }
        if (BROKEN.isEmpty()) return;
        boolean changed = false;
        for (Iterator<Broken> it = BROKEN.iterator(); it.hasNext(); ) {
            Broken b = it.next();
            if (now - b.at < REGROW) continue;
            ServerWorld w = s.getWorld(b.dim);
            if (w == null) {
                it.remove();
                changed = true;
                continue;
            }
            // Not into anyone standing in the gap: it waits for them.
            if (!w.getEntitiesByClass(LivingEntity.class, new Box(b.pos), e -> e.isAlive()).isEmpty()) continue;
            if (w.getBlockState(b.pos).isAir()) {
                w.setBlockState(b.pos, b.state, Block.NOTIFY_LISTENERS | Block.FORCE_STATE);
                Vec3d c = Vec3d.ofCenter(b.pos);
                w.spawnParticles(new BlockStateParticleEffect(ParticleTypes.BLOCK, b.state), c.x, c.y, c.z, 10, 0.3, 0.3, 0.3, 0.02);
                w.playSound(null, b.pos, b.state.getSoundGroup().getPlaceSound(), SoundCategory.BLOCKS, 0.6f, 0.8f);
            }
            it.remove();
            changed = true;
        }
        if (changed) save();
    }

    private static void restoreAll(MinecraftServer s) {
        for (Broken b : BROKEN) {
            ServerWorld w = s.getWorld(b.dim);
            if (w != null && w.getBlockState(b.pos).isAir()) w.setBlockState(b.pos, b.state, Block.NOTIFY_LISTENERS | Block.FORCE_STATE);
        }
        BROKEN.clear();
        CRACKS.clear();
        save();
    }

    // ---- kept on disk while anything's out, so a crash never leaves a hole ----

    private static Path file() {
        return server == null ? null : server.getSavePath(WorldSavePath.ROOT).resolve("kata_walls.txt");
    }

    private static void save() {
        Path f = file();
        if (f == null) return;
        try {
            if (BROKEN.isEmpty()) {
                Files.deleteIfExists(f);
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (Broken b : BROKEN)
                sb.append(b.dim.getValue()).append(' ').append(b.pos.getX()).append(' ').append(b.pos.getY()).append(' ').append(b.pos.getZ())
                    .append(' ').append(Block.getRawIdFromState(b.state)).append('\n');
            Files.writeString(f, sb.toString(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            KataCore.LOG.warn("Couldn't note the broken walls", e);
        }
    }

    private static void recover(MinecraftServer s) {
        Path f = file();
        if (f == null || !Files.exists(f)) return;
        try {
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                String[] t = line.trim().split(" ");
                if (t.length != 5) continue;
                ServerWorld w = s.getWorld(RegistryKey.of(RegistryKeys.WORLD, Identifier.of(t[0])));
                if (w == null) continue;
                BlockPos pos = new BlockPos(Integer.parseInt(t[1]), Integer.parseInt(t[2]), Integer.parseInt(t[3]));
                BlockState st = Block.getStateFromRawId(Integer.parseInt(t[4]));
                if (w.getBlockState(pos).isAir() && !st.isAir()) w.setBlockState(pos, st, Block.NOTIFY_LISTENERS | Block.FORCE_STATE);
            }
            Files.deleteIfExists(f);
        } catch (Exception e) {
            KataCore.LOG.warn("Couldn't put back the walls broken before the last stop", e);
        }
    }
}
