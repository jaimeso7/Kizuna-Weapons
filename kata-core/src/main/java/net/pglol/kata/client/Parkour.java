package net.pglol.kata.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.MovementType;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.pglol.kata.KataCore;
import net.pglol.kata.KataNet;

import java.util.HashMap;
import java.util.Map;

/**
 * Basic parkour, grounded in what a person can do: no sticking to flat walls. You get up things by
 * jumping, running a couple of steps up a wall, catching lips with your hands, pulling yourself up and
 * springing from one ledge to the next. Worked out on your own game (that's where Minecraft moves you)
 * and shown to everyone.
 *
 * Space decides how far you go: a tap near a ledge just catches it (hang); holding space or tapping it
 * twice climbs all the way. A small marker shows where your hands will go (white: a jump away, green:
 * grab now).
 *
 *  - Vault: running or fast walking at something low and thin (up to 1.5 blocks), press jump: over it
 *    with one hand planted, keeping your speed.
 *  - Climb onto: hold or double-tap jump at something up to about 2.3 blocks high: pull up onto it.
 *  - Ledge hang: tap jump near a lip you can reach. A/D shuffle along it, sneak drops.
 *  - Up from a hang: hold or double-tap jump. Room on top: pull up onto it. No room (a window sill
 *    with wall above): spring up to the next lip in reach.
 *  - Wall run-up: at a full run into a wall, jump and you run two or three steps up it, catching any
 *    lip your hands reach on the way.
 *  - Kicking off: only jump together with the movement key pointing away from the wall throws you
 *    back off it (whichever way the camera faces). Jump alone never does.
 */
public final class Parkour {
    private Parkour() {}

    /** Synced by ordinal: add new moves at the end. */
    // Momentum: last tick's velocity (what you hit things with), and how long you've been flying fast.
    private static Vec3d lastVel = Vec3d.ZERO;
    /** Limp, hands caught on a ledge: where you'd hang when you come round (null if not). */
    private static Vec3d limpHang;
    private static boolean wasMoving;
    private static boolean lastFlying, lastWater;
    // A leap cut short in the air carries on as a real flight: for a while the hands still go for the
    // lip it was aimed at, in the direction it was aimed.
    private static int flightTicks;
    private static Direction flightDir = Direction.NORTH;
    private static int fastAir;
    /** Hitting a wall this fast (blocks a tick, ~11 m/s) knocks you flat; landing this fast across the
     *  ground tumbles you; flung through the air this fast you lose control. */
    private static final double SLAM_SPEED = 0.55, TUMBLE_SPEED = 0.7, FLUNG_SPEED = 1.0;
    /** Last on the ground on something slippery (ice): a fast skip off it isn't a fall. */
    private static boolean onIce;

    private static boolean slippery(ClientPlayerEntity p) {
        var b = net.minecraft.util.math.BlockPos.ofFloored(p.getX(), p.getY() - 0.2, p.getZ());
        return p.getWorld().getBlockState(b).getBlock().getSlipperiness() > 0.7f;
    }
    // Walking in to a ledge before the hop: ticks so far (0 = not), its height and the way.
    private static int stepIn;
    private static double stepRise;
    private static Direction stepDir = Direction.NORTH;

    /** While limp: the feet's height against the pelvis (eases to a hip's height). */
    private static double ragOff = Double.NaN;

    public enum Mode { NONE, VAULT, HANG, RUNUP, PULL, MANTLE, HOP, CORNER, LAND, FACEPLANT, RAGDOLL, SPLAT, SLIDE }

    /** What the animator needs: the move, how far into it (0..1), shuffle side, step phase, seconds in. */
    /** rough: how hard a landing was (0..1). */
    public record View(Mode mode, float progress, int side, float phase, float secs, float rough) {
        static final View NONE = new View(Mode.NONE, 0, 0, 0, 0, 0);
    }

    private static double vaultSpeed;
    private static final int VAULT_TICKS = 11, PULL_TICKS = 13, MANTLE_TICKS = 9, HOP_TICKS = 7, RUNUP_TICKS = 13;
    private static final float RUNUP_COST = 0.12f;
    /** Hanging: the lip is this far above your feet, so straight-ish arms reach it (shoulders at 1.29). */
    public static final double HANG_H = 1.72;
    /** A pull-up's side meaning "over a thin wall and down the far side" (see overThin). */
    public static final int OVER = 5;
    private static final int OVER_TICKS = 20, OVER_MANTLE_TICKS = 15;
    /** This climb goes over a thin top (a wall, a fence, a rail) and steps down onto the floor behind it. */
    private static boolean pullOver;
    /** Where the foot comes down behind it (NaN: a drop, nothing to step to), and how far under the top
     *  the wall shows its real top (walls and fences block half a block above what you see of them). */
    private static double overFloor = Double.NaN, overDropV;

    /**
     * Walls, fences and gates block movement half a block above their visible top. Holding one there, the
     * hands would grip thin air: how far below the lip at l the top really shows (0 for anything else).
     */
    static double dropAt(net.minecraft.world.World w, Vec3d at, Direction d, double l) {
        for (double k = 0.3; k <= 0.96; k += 0.11) {
            BlockPos b = BlockPos.ofFloored(at.x + d.getOffsetX() * k, l - 0.06, at.z + d.getOffsetZ() * k);
            var st = w.getBlockState(b);
            if (!rail(st)) continue;
            var col = st.getCollisionShape(w, b);
            if (col.isEmpty() || Math.abs(b.getY() + col.getMax(Direction.Axis.Y) - l) > 0.1) continue;
            var seen = st.getOutlineShape(w, b);
            if (seen.isEmpty()) return 0;
            return MathHelper.clamp(col.getMax(Direction.Axis.Y) - seen.getMax(Direction.Axis.Y), 0, 0.6);
        }
        return 0;
    }

    /** Hand points down onto what's really seen of a wall or fence top (not its invisible blocking height). */
    static Vec3d[] lowered(net.minecraft.world.World w, Vec3d[] h) {
        if (h == null || w == null) return h;
        Vec3d[] out = h.clone();
        for (int i = 0; i < out.length; i++) {
            Vec3d q = out[i];
            if (q == null) continue;
            BlockPos b = BlockPos.ofFloored(q.x, q.y - 0.06, q.z);
            var st = w.getBlockState(b);
            if (!rail(st)) continue;
            var col = st.getCollisionShape(w, b);
            var seen = st.getOutlineShape(w, b);
            if (col.isEmpty() || seen.isEmpty() || Math.abs(b.getY() + col.getMax(Direction.Axis.Y) - q.y) > 0.12) continue;
            out[i] = new Vec3d(q.x, b.getY() + seen.getMax(Direction.Axis.Y), q.z);
        }
        return out;
    }

    /** How far the body sits down into a wall's invisible top as it goes over (for the animator). */
    static float overDrop(PlayerEntity p) {
        if (p == MinecraftClient.getInstance().player) return (float) overDropV;
        var w = p.getWorld();
        for (double dy = 0.05; dy <= 0.7; dy += 0.1) {
            BlockPos b = BlockPos.ofFloored(p.getX(), p.getY() - dy, p.getZ());
            var st = w.getBlockState(b);
            if (!rail(st)) continue;
            var col = st.getCollisionShape(w, b);
            var seen = st.getOutlineShape(w, b);
            if (!col.isEmpty() && !seen.isEmpty()) return (float) MathHelper.clamp(col.getMax(Direction.Axis.Y) - seen.getMax(Direction.Axis.Y), 0, 0.6);
        }
        return 0;
    }
    private static final int CORNER_TICKS = 11;
    private static Direction cornerTo = Direction.NORTH;
    private static float yawFrom, yawTo;
    private static Vec3d[] handsFrom, handsTo, pullHands;
    private static Vec3d cornerEdge;
    private static int cornerLead;
    private static Vec3d cornerMid;

    // Ledge jumps wind up first (a coil on the arms) for this many ticks.
    private static int hopWind;
    /** The leap's arc height above the straight line, and its length in ticks (both fitted to the gap). */
    private static double hopLift;
    private static int hopTicks = HOP_TICKS;

    // Landings: a crouch pressed just before touching down catches it (rougher the higher you fell);
    // too high, or a high fall without the crouch, and you go down on your face.
    private static final int CATCH_WINDOW = 6, FACEPLANT_TICKS = 28;
    private static final double LAND_MIN = 3.5, FACEPLANT_UNCAUGHT = 7, FACEPLANT_ALWAYS = 13;
    private static Vec3d airVel = Vec3d.ZERO;
    /** The knock (or throw) that sent you flying: which way, how hard (blocks a tick). */
    private static Vec3d knockVel = Vec3d.ZERO;
    private static boolean stoodUp;
    private static Vec3d[] hopHands;
    /** A ledge jump that turns you round (to the wall behind), or null. */
    private static Direction hopTurn;
    private static double peakY;
    private static int sneakAge = 99, landTicks = 12, slideChain;
    private static boolean lastSneak;
    private static float landRough;

    /** Movement while landing: slowed through a caught landing, none while face down. */
    public static float speedScale() {
        return mode == Mode.FACEPLANT || mode == Mode.RAGDOLL ? 0 : mode == Mode.LAND && (side & SPIDER_BURST) == 0 ? 0.45f : 1; // (bursting out of a catch: the run's own pace)
    }

    /** How fast a player was going as they hit the ground (blocks per second), for the ragdoll. */
    public static Vec3d impact(PlayerEntity p) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null && p.getId() == mc.player.getId()) return airVel.multiply(20);
        Vec3d v = p.getPos().subtract(p.prevX, p.prevY, p.prevZ).multiply(20);
        return new Vec3d(v.x, Math.min(v.y, -9), v.z);
    }

    /** The share of a ledge jump spent winding up (for the animator). */
    public static float hopWindShare() {
        return hopWind / (float) (hopTicks + hopWind);
    }

    // Shuffling, hand over hand: the lead hand reaches out (REACH ticks), then the body follows while the
    // other hand comes in (FOLLOW ticks). Let go of the key and the step in progress finishes, quicker.
    private static final double STEP = 0.3;
    /** Stamina for one quick (sprint-held) shuffle step: about 60 steps from full. */
    private static final float QUICK_SHUFFLE_COST = 1 / 60f;
    private static boolean cycQuick;
    private static final float REACH = 4, FOLLOW = 5, HURRY = 2.5f;
    private static int cyc, cycSide, lead;
    private static float cycK, cycRate;
    private static boolean hurry;
    private static Vec3d cycFrom, cycTo, handFrom, handTo;
    private static Vec3d[] plant;

    // ---- your own state ----
    private static Mode mode = Mode.NONE;
    private static int ticks, side, cooldown;
    private static Direction dir = Direction.NORTH;
    private static double ledgeY;
    private static Vec3d from, to;
    private static boolean lastJump, lastGround = true;
    private static double groundY;
    private static float phase;
    private static long started;
    private static Mode sentMode = Mode.NONE;
    private static int sentSide;
    // Space: a tap grabs; holding it (HOLD ticks) or a second tap within DOUBLE ticks climbs.
    private static final int HOLD = 5, DOUBLE = 8, INTENT = 16;
    private enum Intent { NONE, GRAB, CLIMB }
    private static Intent intent = Intent.NONE;
    /** A running jump at something: ticks left to adapt to it, the way it was made, and how far the arms reach for an edge ahead. */
    private static int approachT;
    private static Direction approachDir = Direction.NORTH;
    private static float reachWant, reachShown;

    /** Reaching for an edge ahead in the air (yours: 0..1, eased). */
    static float reaching(PlayerEntity p, float dt) {
        if (p != MinecraftClient.getInstance().player) return 0;
        float want = mode == Mode.NONE ? reachWant : 0;
        reachShown += (want - reachShown) * Math.min(1, dt * (want > reachShown ? 24 : 6));
        return reachShown;
    }
    private static int pressAge = 99, intentAge;

    /** The marker: where your hands would go (the lip's edge), and whether space grabs it right now. */
    public static volatile Vec3d marker;
    public static volatile boolean markerReady;
    public static volatile Direction markerDir = Direction.NORTH;
    /** Where each hand would hold (right, left), for the marker. */
    public static volatile Vec3d[] markerHands;
    /** Where the hands go down on what's being vaulted (right, left). */
    private static Vec3d[] vaultHands;

    /** Your vault's planted hand (right, left), or null when not vaulting. */
    static Vec3d[] vaultHands(PlayerEntity p) {
        if (p == MinecraftClient.getInstance().player) return mode == Mode.VAULT ? lowered(p.getWorld(), vaultHands) : null;
        RemoteVault rv = REMOTE_VAULT.get(p.getId());
        return rv != null && view(p).mode() == Mode.VAULT ? lowered(p.getWorld(), rv.hands) : null;
    }

    /** Someone else's vault, worked out from the world as it starts (where their hands go, over a rail or not). */
    private record RemoteVault(Vec3d[] hands, boolean rail) { }
    private static final Map<Integer, RemoteVault> REMOTE_VAULT = new HashMap<>();

    private static RemoteVault remoteVault(PlayerEntity p) {
        var w = p.getWorld();
        Vec3d at = p.getPos(), v = p.getVelocity();
        Direction d = v.horizontalLengthSquared() > 0.0025 ? Direction.getFacing(v.x, 0, v.z) : p.getHorizontalFacing();
        double feet = at.y;
        for (double k = 0.3; k <= 1.6; k += 0.1) {
            BlockPos b = BlockPos.ofFloored(at.x + d.getOffsetX() * k, feet + 0.2, at.z + d.getOffsetZ() * k);
            var st = w.getBlockState(b);
            var shape = st.getCollisionShape(w, b);
            if (shape.isEmpty()) continue;
            boolean isRail = rail(st);
            double top = b.getY() + shape.getMax(Direction.Axis.Y);
            for (int up = 1; up <= 2; up++) { // a stack of it: the top of the stack
                BlockPos u = b.up(up);
                var us = w.getBlockState(u).getCollisionShape(w, u);
                if (us.isEmpty()) break;
                top = u.getY() + us.getMax(Direction.Axis.Y);
            }
            Vec3d[] h = isRail ? railHands(w, at, d, top) : null;
            if (h == null) {
                isRail = false;
                h = handPoints(w, at, d, top);
            }
            return new RemoteVault(h, isRail);
        }
        return null;
    }
    /** How far off the wall the marker's lip is (0 when touching it). */
    private static double markerDist;

    // ---- the hands ----

    /** Can a hand hold here: something solid just under the point, a little room above it. */
    /** A hand can take hold here (a top edge, rails and bars included). */
    private static boolean railHoldable(net.minecraft.world.World w, Vec3d q) {
        return railUnder(w, new Box(q.x - 0.03, q.y - 0.1, q.z - 0.03, q.x + 0.03, q.y - 0.01, q.z + 0.03))
            && w.isSpaceEmpty(new Box(q.x - 0.03, q.y + 0.01, q.z - 0.03, q.x + 0.03, q.y + 0.25, q.z + 0.03));
    }

    private static boolean holdable(net.minecraft.world.World w, Vec3d q) {
        return ledgeUnder(w, new Box(q.x - 0.03, q.y - 0.1, q.z - 0.03, q.x + 0.03, q.y - 0.01, q.z + 0.03))
            && w.isSpaceEmpty(new Box(q.x - 0.03, q.y + 0.01, q.z - 0.03, q.x + 0.03, q.y + 0.25, q.z + 0.03));
    }

    /**
     * Where the two hands go on a lip whose top is at y, in front of a body at 'at' facing d: a hand's
     * width either side of centre, just over the edge. A hand whose side runs out (an end, a corner)
     * slides in towards the middle so it never grips air. Returns {right, left}.
     */
    public static Vec3d[] handPoints(net.minecraft.world.World w, Vec3d at, Direction d, double y) {
        // Just over its real edge (found, not assumed: a rail or bars stand back in their block), or on the
        // middle of a rail's top when it's that thin.
        double edge = 0.36;
        for (double k = 0.15; k <= 1.1; k += 0.02) {
            double qx = at.x + d.getOffsetX() * k, qz = at.z + d.getOffsetZ() * k;
            if (railUnder(w, new Box(qx - 0.01, y - 0.06, qz - 0.01, qx + 0.01, y - 0.005, qz + 0.01))) {
                double depth = 0;
                while (depth < 0.3 && railUnder(w, new Box(qx + d.getOffsetX() * depth - 0.01, y - 0.06, qz + d.getOffsetZ() * depth - 0.01,
                    qx + d.getOffsetX() * depth + 0.01, y - 0.005, qz + d.getOffsetZ() * depth + 0.01))) depth += 0.02;
                edge = k + (depth < 0.3 ? depth / 2 : 0.05);
                break;
            }
        }
        Vec3d face = new Vec3d(at.x + d.getOffsetX() * edge, y, at.z + d.getOffsetZ() * edge);
        Vec3d r = new Vec3d(-d.getOffsetZ(), 0, d.getOffsetX());
        Vec3d[] out = new Vec3d[2];
        for (int i = 0; i < 2; i++) {
            int s = i == 0 ? 1 : -1;
            out[i] = face;
            for (double o = 0.24; o >= -0.001; o -= 0.04) {
                Vec3d q = face.add(r.multiply(s * o));
                if (railHoldable(w, q)) {
                    out[i] = q;
                    break;
                }
            }
        }
        return out;
    }

    /** The wall you're on faces this way (yaw), for turning the body to it (turning smoothly round corners). */
    public static float hangYaw(PlayerEntity p) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null && p.getId() == mc.player.getId()) {
            if (mode == Mode.CORNER) return MathHelper.lerpAngleDegrees(ease((progress(Mode.CORNER, (System.nanoTime() - started) / 1e9f) - 0.15f) / 0.8f), yawFrom, yawTo);
            if (mode == Mode.HOP && hopTurn != null) {
                float k = (progress(Mode.HOP, (System.nanoTime() - started) / 1e9f) - hopWindShare()) / (1 - hopWindShare());
                // (Out of a slide, the turn is done early, before the hands arrive.)
                if (side == 3) k = Math.min(1, k / 0.6f);
                return MathHelper.lerpAngleDegrees(ease(MathHelper.clamp(k, 0, 1)), yawFrom, yawTo);
            }
            return dir.asRotation();
        }
        return wallOf(p, p.getPos()).asRotation();
    }

    /** On a wall (hanging, rounding a corner, pulling up, springing up): the body faces it. */
    public static boolean onWall(PlayerEntity p) {
        Mode m = view(p).mode();
        return m == Mode.HANG || m == Mode.CORNER || m == Mode.PULL || m == Mode.MANTLE || m == Mode.HOP;
    }

    /** Your own hands are placed exactly by parkour (hand over hand); others' are smoothed by the animator. */
    public static boolean exactHands(PlayerEntity p) {
        MinecraftClient mc = MinecraftClient.getInstance();
        return mc.player != null && p.getId() == mc.player.getId() && mode != Mode.NONE;
    }

    /** How much the hands are planted (1 hanging; letting go late in a pull-up as the body comes over). */
    public static float handWeight(PlayerEntity p) {
        View v = view(p);
        return switch (v.mode()) {
            case HANG, CORNER -> 1;
            case PULL -> v.side() == OVER ? 1 - MathHelper.clamp((v.progress() - 0.7f) / 0.15f, 0, 1) // on the top until the legs are over
                : 1 - MathHelper.clamp((v.progress() - 0.6f) / 0.25f, 0, 1);
            // The hands stay on the lip while winding up for a ledge jump, then let go.
            // (Off a roof into a catch: the hands come onto their places on the edge through the turn.)
            case HOP -> v.side() == 3 ? ease(MathHelper.clamp((v.progress() - 0.3f) / 0.45f, 0, 1))
                : 1 - MathHelper.clamp((v.progress() - hopWindShare()) / 0.08f, 0, 1);
            case MANTLE -> v.side() == OVER ? 1 - MathHelper.clamp((v.progress() - 0.65f) / 0.18f, 0, 1)
                : 1 - MathHelper.clamp((v.progress() - 0.45f) / 0.3f, 0, 1);
            default -> 0;
        };
    }

    /** Where this hanging player's hands hold, or null if they aren't hanging. */
    public static Vec3d[] hands(PlayerEntity p, float td) {
        MinecraftClient mc = MinecraftClient.getInstance();
        Vec3d at = p.getLerpedPos(td);
        if (mc.player != null && p.getId() == mc.player.getId()) {
            if (mode == Mode.HANG) {
                if (plant == null) plant = handPoints(p.getWorld(), at, dir, ledgeY);
                Vec3d[] h = {plant[0], plant[1]};
                if (cyc != 0 && handFrom != null) {
                    // The hand on its way: a quick little arc, between ticks too.
                    float k = MathHelper.clamp(cycK + cycRate * td, 0, 1);
                    float e = ease(k);
                    double arc = cyc == 3 ? 0 : 0.06 * MathHelper.sin(MathHelper.PI * k);
                    h[cyc == 1 ? lead : 1 - lead] = handFrom.lerp(handTo, e).add(0, arc, 0);
                }
                return lowered(p.getWorld(), h);
            }
            if (mode == Mode.HOP && hopHands != null) return lowered(p.getWorld(), hopHands);
            if (mode == Mode.CORNER && handsFrom != null) {
                // Hand over hand round the corner: the leading hand reaches round onto the next face first,
                // the body follows it round, then the trailing hand lets go and comes round after it.
                float k = progress(Mode.CORNER, (System.nanoTime() - started) / 1e9f);
                int l = cornerLead;
                Vec3d[] h = new Vec3d[2];
                h[l] = round(handsFrom[l], handsTo[l], ease((k - 0.0f) / 0.5f));
                h[1 - l] = round(handsFrom[1 - l], handsTo[1 - l], ease((k - 0.45f) / 0.5f));
                return lowered(p.getWorld(), h);
            }
            if ((mode == Mode.PULL || mode == Mode.MANTLE) && pullHands != null) return pullHands;
            return null;
        }
        Remote r = REMOTE.get(p.getId());
        if (r == null || (r.mode != Mode.HANG && r.mode != Mode.CORNER)) return null;
        // (Hanging lower from a wall or fence: its lip is that much above the usual reach.)
        Direction wd = wallOf(p, at);
        double l = at.y + HANG_H;
        for (double dr : new double[] {0, 0.5, 0.25, 0.375}) {
            Vec3d q = new Vec3d(at.x + wd.getOffsetX() * 0.5, at.y + HANG_H + dr - 0.03, at.z + wd.getOffsetZ() * 0.5);
            if (holdable(p.getWorld(), q) || holdable(p.getWorld(), q.add(wd.getOffsetX() * 0.1, 0, wd.getOffsetZ() * 0.1))) {
                l = at.y + HANG_H + dr;
                break;
            }
        }
        return lowered(p.getWorld(), handPoints(p.getWorld(), at, wd, l));
    }

    /**
     * The wall someone else is hanging on (they can look anywhere while they hang): the side with a lip at
     * their hands, nearest the way they face.
     */
    static Direction wallOf(PlayerEntity p, Vec3d at) {
        Direction face = p.getHorizontalFacing();
        double y = at.y + HANG_H;
        for (Direction d : new Direction[] {face, face.rotateYClockwise(), face.rotateYCounterclockwise(), face.getOpposite()}) {
            Vec3d q = new Vec3d(at.x + d.getOffsetX() * 0.5, y - 0.03, at.z + d.getOffsetZ() * 0.5);
            if (holdable(p.getWorld(), q) || holdable(p.getWorld(), q.add(d.getOffsetX() * 0.1, 0, d.getOffsetZ() * 0.1))) return d;
        }
        return face;
    }

    // ---- everyone else, from the server ----
    private record Remote(Mode mode, int side, long started, long heard) { }
    private static final Map<Integer, Remote> REMOTE = new HashMap<>();

    public static void remote(int entity, int m, int s) {
        Rigging.remote(entity, m);
        Mode md = m >= 0 && m < Mode.values().length ? Mode.values()[m] : Mode.NONE;
        if (md == Mode.NONE) REMOTE.remove(entity);
        else {
            // The same mode again (their heartbeat): keep when it started, note we heard it.
            Remote was = REMOTE.get(entity);
            long start = was != null && was.mode == md ? was.started : System.nanoTime();
            // Out of a held spider catch: the burst plays from where it was held.
            if (md == Mode.LAND && was != null && was.mode == Mode.LAND && (s & SPIDER_BURST) != 0 && (was.side & SPIDER_BURST) == 0)
                start = System.nanoTime() - (long) (Math.round(landTicksOf(LAND_SPIDER, 0.5f) * SPIDER_SET) / 20f * 1e9f);
            REMOTE.put(entity, new Remote(md, s, start, System.nanoTime()));
            if (md == Mode.VAULT && (was == null || was.mode != Mode.VAULT)) {
                var w = MinecraftClient.getInstance().world;
                RemoteVault rv = w != null && w.getEntityById(entity) instanceof PlayerEntity pe ? remoteVault(pe) : null;
                if (rv != null) REMOTE_VAULT.put(entity, rv);
                else REMOTE_VAULT.remove(entity);
                if (REMOTE_VAULT.size() > 128) REMOTE_VAULT.clear();
            }
        }
        if (REMOTE.size() > 512) REMOTE.clear();
    }

    public static View view(PlayerEntity p) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null && p.getId() == mc.player.getId()) {
            if (mode == Mode.NONE) return View.NONE;
            float secs = (System.nanoTime() - started) / 1e9f;
            float pr = mode == Mode.VAULT ? Math.min(1, secs / (vaultTicks(side) / 20f)) : progress(mode, secs);
            if (mode == Mode.LAND && (side & SPIDER_HOLD) != 0) pr = Math.min(pr, SPIDER_SET);
            return new View(mode, pr, side, phase, secs, landRough);
        }
        Remote r = REMOTE.get(p.getId());
        if (r == null) return View.NONE;
        float secs = (System.nanoTime() - r.started) / 1e9f;
        // Short moves fade on their own; a hang or a ragdoll lasts until their game says otherwise (it
        // keeps saying so every second; if that stops for 4 s, they are let go of).
        boolean lasting = r.mode == Mode.HANG || r.mode == Mode.RAGDOLL || (r.mode == Mode.LAND && (r.side & SPIDER_HOLD) != 0);
        if (lasting ? (System.nanoTime() - r.heard) / 1e9f > 4 : secs > (r.mode == Mode.SPLAT ? 3.2f : 2)) return View.NONE; // lasting: until their heartbeat stops
        float moved = (float) Math.sqrt(p.squaredDistanceTo(p.prevX, p.prevY, p.prevZ));
        int landT = landTicksOf(landKind(r.side), 0.5f);
        if ((r.side & SPIDER_BURST) != 0) landT = Math.round(landT * SPIDER_SET) + BURST_TICKS;
        float prog = r.mode == Mode.LAND ? ((r.side & SPIDER_HOLD) != 0 ? Math.min(SPIDER_SET, secs / (landT / 20f)) : Math.min(1, secs / (landT / 20f)))
            : (r.mode == Mode.PULL || r.mode == Mode.MANTLE) && r.side == OVER ? Math.min(1, secs / ((r.mode == Mode.PULL ? OVER_TICKS : OVER_MANTLE_TICKS) / 20f))
            : r.mode == Mode.VAULT ? Math.min(1, secs / (vaultTicks(r.side) / 20f))
            : progress(r.mode, secs);
        return new View(r.mode, prog, r.side, secs * 9 * Math.min(1, moved * 12), secs, 0.5f);
    }

    private static float progress(Mode m, float secs) {
        int t = switch (m) {
            case VAULT -> VAULT_TICKS;
            case PULL -> pullOver ? OVER_TICKS : PULL_TICKS;
            case MANTLE -> pullOver ? OVER_MANTLE_TICKS : MANTLE_TICKS;
            case HOP -> hopTicks + hopWind;
            case LAND -> landTicks;
            case FACEPLANT -> FACEPLANT_TICKS;
            case RUNUP -> RUNUP_TICKS;
            case CORNER -> CORNER_TICKS;
            default -> 0;
        };
        return t == 0 ? 0 : Math.min(1, secs / (t / 20f));
    }

    // ---- geometry ----

    /**
     * Something in this box to hold as a ledge: a solid top that isn't a chain, bars, a fence or a rod
     * (those are held their own way, see Rigging; their thin shapes aren't ledges).
     */
    /** Anything solid in b, rails and bars included (what a vaulting hand presses on). */
    private static boolean railUnder(net.minecraft.world.World w, Box b) {
        net.minecraft.util.math.BlockPos.Mutable m = new net.minecraft.util.math.BlockPos.Mutable();
        for (int x = MathHelper.floor(b.minX); x <= MathHelper.floor(b.maxX); x++)
            for (int y = MathHelper.floor(b.minY); y <= MathHelper.floor(b.maxY); y++)
                for (int z = MathHelper.floor(b.minZ); z <= MathHelper.floor(b.maxZ); z++) {
                    m.set(x, y, z);
                    var st = w.getBlockState(m);
                    if (st.isAir()) continue;
                    for (Box s : st.getCollisionShape(w, m).getBoundingBoxes()) if (s.offset(x, y, z).intersects(b)) return true;
                }
        return false;
    }

    private static boolean ledgeUnder(net.minecraft.world.World w, Box b) {
        net.minecraft.util.math.BlockPos.Mutable m = new net.minecraft.util.math.BlockPos.Mutable();
        for (int x = MathHelper.floor(b.minX); x <= MathHelper.floor(b.maxX); x++)
            for (int y = MathHelper.floor(b.minY); y <= MathHelper.floor(b.maxY); y++)
                for (int z = MathHelper.floor(b.minZ); z <= MathHelper.floor(b.maxZ); z++) {
                    m.set(x, y, z);
                    var st = w.getBlockState(m);
                    if (st.isAir() || Rigging.grip(st)) continue;
                    for (Box s : st.getCollisionShape(w, m).getBoundingBoxes()) if (s.offset(x, y, z).intersects(b)) return true;
                }
        return false;
    }

    /** A player-wide column at (x, y, z), h tall (a hair narrower than the player, to slide past edges). */
    private static Box column(double x, double y, double z, double h) {
        return new Box(x - 0.29, y, z - 0.29, x + 0.29, y + h, z + 0.29);
    }

    private static boolean empty(ClientPlayerEntity p, Box b) {
        return p.getWorld().isSpaceEmpty(p, b);
    }

    private static Vec3d ahead(Vec3d at, double d) {
        return at.add(dir.getOffsetX() * d, 0, dir.getOffsetZ() * d);
    }

    /** Solid right in front, from y0 to y1 above the feet. */
    private static boolean wall(ClientPlayerEntity p, Vec3d at, double y0, double y1) {
        Vec3d a = ahead(at, 0.36);
        return !empty(p, new Box(a.x - 0.2, at.y + y0, a.z - 0.2, a.x + 0.2, at.y + y1, a.z + 0.2));
    }

    /** Room straight up beside the wall, from the feet (or where you are) to y. */
    private static boolean clearUp(ClientPlayerEntity p, Vec3d at, double feetY, double y) {
        double from = Math.max(feetY, p.getY());
        return y <= from || empty(p, column(at.x, from, at.z, y - from));
    }

    /**
     * The top of whatever is in front where a player could stand on it: the lowest height between lo
     * and hi above feetY, with room straight up beside it to get there. null if there's none.
     */
    private static Double ledge(ClientPlayerEntity p, Vec3d at, double feetY, double lo, double hi) {
        Vec3d top = ahead(at, 0.8);
        for (double dy = lo; dy <= hi + 1e-6; dy += 1 / 16.0) {
            double y = feetY + dy;
            if (!empty(p, column(top.x, y, top.z, 1.8))) continue;
            if (!ledgeUnder(p.getWorld(), column(top.x, y - 0.07, top.z, 0.07))) continue;
            return clearUp(p, at, feetY, y + 1.8) ? y : null;
        }
        return null;
    }

    /** A lip the hands can hold: a top edge in front with a little room above it (no need to stand). */
    private static Double lip(ClientPlayerEntity p, Vec3d at, double feetY, double lo, double hi) {
        Vec3d top = ahead(at, 0.55);
        for (double dy = lo; dy <= hi + 1e-6; dy += 1 / 16.0) {
            double y = feetY + dy;
            Box hands = new Box(top.x - 0.2, y, top.z - 0.2, top.x + 0.2, y + 0.35, top.z + 0.2);
            boolean ok = empty(p, hands) && ledgeUnder(p.getWorld(), new Box(top.x - 0.2, y - 0.07, top.z - 0.2, top.x + 0.2, y, top.z + 0.2));
            // A narrow lip (the top of the block a wall stands on, a sill, a step in a facade): the probe a
            // set distance ahead lands on what stands behind it. Feel for its real front edge instead, and
            // the room for the fingers right over that edge.
            if (!ok) ok = narrowLip(p, at, y);
            if (!ok) continue;
            return clearUp(p, at, feetY, y + 0.2) ? y : null;
        }
        return null;
    }

    /** A lip whose top at y is too shallow for the usual probe: its front edge found, and finger room over it. */
    private static boolean narrowLip(ClientPlayerEntity p, Vec3d at, double y) {
        double face = -1;
        for (double s = 0.2; s <= 0.95; s += 0.03) {
            Vec3d c = ahead(at, s);
            if (!empty(p, new Box(c.x - 0.02, y - 0.06, c.z - 0.02, c.x + 0.02, y - 0.01, c.z + 0.02))) {
                face = s;
                break;
            }
        }
        if (face < 0) return false;
        Vec3d a = ahead(at, face + 0.005), b = ahead(at, face + 0.14);
        double lat = 0.2, fx = Math.abs(dir.getOffsetX()), fz = Math.abs(dir.getOffsetZ());
        double x0 = Math.min(a.x, b.x) - lat * fz, x1 = Math.max(a.x, b.x) + lat * fz, z0 = Math.min(a.z, b.z) - lat * fx, z1 = Math.max(a.z, b.z) + lat * fx;
        // Finger room right over the edge (whatever stands further back), and the edge itself there under it.
        if (!empty(p, new Box(x0, y + 0.005, z0, x1, y + 0.3, z1))) return false;
        return ledgeUnder(p.getWorld(), new Box(x0, y - 0.07, z0, x1, y, z1));
    }

    /**
     * Where the body hangs from a hold on the lip at l: right up against the face, or, if something sticks
     * out of the wall under the edge (a sill, a shutter, trim, the wall below standing proud), as little
     * further out as clears it (the arms reaching a little more). The flush spot if nothing clears.
     */
    private static Vec3d hangAt(ClientPlayerEntity p, Vec3d hold, double l) {
        Vec3d away = new Vec3d(-dir.getOffsetX(), 0, -dir.getOffsetZ());
        // On a wall or a fence the hands hold its real (seen) top: the body hangs that much lower.
        double y = l - HANG_H - dropAt(p.getWorld(), hold, dir, l);
        for (double off = 0; off <= 0.33; off += 0.08) {
            Vec3d h = new Vec3d(hold.x, y, hold.z).add(away.multiply(off));
            if (empty(p, column(h.x, h.y, h.z, 1.8))) return h;
        }
        return new Vec3d(hold.x, y, hold.z);
    }

    /** How far under the lip the hands hang from right now (more on a wall or fence: see dropAt). */
    private static double hangH(ClientPlayerEntity p, Vec3d at) {
        return HANG_H + dropAt(p.getWorld(), at, dir, ledgeY);
    }

    /** Still a lip at the hands from a hang at 'at' (wherever off the face the body hangs). */
    private static boolean stillHeld(ClientPlayerEntity p, Vec3d at) {
        if (heldFacing(p, at)) return true;
        // Facing the wrong way for the lip (turned round in a catch): face the one that's really there.
        Direction keep = dir;
        for (Direction d : Direction.Type.HORIZONTAL) {
            if (d == keep) continue;
            dir = d;
            if (heldFacing(p, at)) {
                if (Rigging.trace) p.sendMessage(net.minecraft.text.Text.literal("hang: lip found facing " + d + " (was " + keep + ")"), false);
                plant = null;
                return true;
            }
        }
        dir = keep;
        return false;
    }

    /**
     * Shuffling along: only onto where there's really edge under the middle of you (no further out past
     * the end of it than you'd hang anywhere: the end of a trapdoor, a sill, a corner).
     */
    private static boolean shuffleHeld(ClientPlayerEntity p, Vec3d at) {
        Vec3d f = new Vec3d(dir.getOffsetX(), 0, dir.getOffsetZ()), r = new Vec3d(-f.z, 0, f.x);
        for (double k = 0.35; k <= 0.95; k += 0.05) {
            Vec3d q = at.add(f.multiply(k));
            double hw = 0.07; // narrow across: the middle of the body, not a hand's breadth beyond it
            Box under = new Box(q.x - Math.abs(r.x) * hw - Math.abs(f.x) * 0.03, ledgeY - 0.07, q.z - Math.abs(r.z) * hw - Math.abs(f.z) * 0.03,
                q.x + Math.abs(r.x) * hw + Math.abs(f.x) * 0.03, ledgeY - 0.002, q.z + Math.abs(r.z) * hw + Math.abs(f.z) * 0.03);
            Box above = under.offset(0, 0.08, 0).stretch(0, 0.25, 0);
            if (ledgeUnder(p.getWorld(), under) && empty(p, above)) return true;
        }
        return false;
    }

    private static boolean heldFacing(ClientPlayerEntity p, Vec3d at) {
        Vec3d f = new Vec3d(dir.getOffsetX(), 0, dir.getOffsetZ());
        double hh = hangH(p, at);
        for (double k = 0; k <= 0.41; k += 0.1)
            if (lip(p, at.add(f.multiply(k)), at.y, hh - 0.25, hh + 0.25) != null) return true;
        // Or the block the hands caught is still there in front at that height (whatever's above it).
        var w = p.getWorld();
        for (double k = 0.35; k <= 0.95; k += 0.15) {
            BlockPos b = BlockPos.ofFloored(at.x + f.x * k, ledgeY - 0.06, at.z + f.z * k);
            var shape = w.getBlockState(b).getCollisionShape(w, b);
            if (!shape.isEmpty() && Math.abs(b.getY() + shape.getMax(Direction.Axis.Y) - ledgeY) < 0.15) return true;
        }
        // Or simply: the ledge is still under the hands where they hold.
        Vec3d[] h = handPoints(p.getWorld(), at, dir, ledgeY);
        for (Vec3d q : h)
            if (q != null && Math.abs(q.y - ledgeY) < 0.3 && ledgeUnder(p.getWorld(), new Box(q.x - 0.1, ledgeY - 0.12, q.z - 0.1, q.x + 0.1, ledgeY - 0.005, q.z + 0.1))
                && empty(p, new Box(q.x - 0.08, ledgeY + 0.02, q.z - 0.08, q.x + 0.08, ledgeY + 0.3, q.z + 0.08))) return true;
        return false;
    }

    /** Where to hold on: centred 0.31 from the face of the block in front at height y. */
    private static Vec3d snap(Vec3d at, double y) {
        // Against the face that's really there: found by feeling along from the body to the first solid at
        // the edge's height (a probe a set distance ahead can land in the air just past the edge, and the
        // body would hang a block out from the wall).
        var wr = MinecraftClient.getInstance().world;
        if (wr != null) {
            double fx = dir.getOffsetX(), fz = dir.getOffsetZ();
            for (double k = 0; k <= 1.6; k += 0.02) {
                double qx = at.x + fx * k, qz = at.z + fz * k;
                if (railUnder(wr, new Box(qx - 0.005, y - 0.05, qz - 0.005, qx + 0.005, y - 0.001, qz + 0.005))) {
                    double s2 = k - 0.31;
                    return new Vec3d(at.x + fx * s2, at.y, at.z + fz * s2);
                }
            }
        }
        Vec3d a = ahead(at, 0.6);
        BlockPos b = BlockPos.ofFloored(a.x, y, a.z);
        double x = at.x, z = at.z;
        // Against its real face: a fence, bars or a wall stand in the middle of their block, not at its edge.
        double lo = 0, hi = 1;
        var w = MinecraftClient.getInstance().world;
        if (w != null) {
            var shape = w.getBlockState(b).getCollisionShape(w, b);
            if (!shape.isEmpty()) {
                Direction.Axis ax = dir.getAxis();
                lo = shape.getMin(ax);
                hi = Math.min(1, shape.getMax(ax));
                if (lo < 0 || lo > 1) lo = 0;
            }
        }
        switch (dir) {
            case EAST -> x = b.getX() + lo - 0.31;
            case WEST -> x = b.getX() + hi + 0.31;
            case SOUTH -> z = b.getZ() + lo - 0.31;
            case NORTH -> z = b.getZ() + hi + 0.31;
            default -> { }
        }
        return new Vec3d(x, at.y, z);
    }

    // ---- each tick, after Minecraft has moved you ----

    static void tick(MinecraftClient mc) {
        ClientPlayerEntity p = mc.player;
        if (p == null) {
            mode = Mode.NONE;
            marker = null;
            return;
        }
        if (Rigging.active()) {
            // Holding on to something thin (see Rigging): parkour waits, and the drop starts again from here.
            if (mode != Mode.NONE && mode != Mode.RAGDOLL) set(Mode.NONE);
            peakY = p.getY();
            sentMode = Mode.NONE; // Rigging says what we're doing meanwhile
            lastJump = true;
            return;
        }
        boolean jump = mc.options.jumpKey.isPressed() && mc.currentScreen == null;
        boolean jumpEdge = jump && !lastJump;
        lastJump = jump;
        boolean sneak = mc.options.sneakKey.isPressed() && mc.currentScreen == null;
        boolean ground = p.isOnGround();
        float fwd = p.input.movementForward;
        if (cooldown > 0) cooldown--;
        // Standing on something with no real speed up or down: on the ground, whatever left the game thinking
        // otherwise (a snap, a pose change, a held velocity). Everything that needs the feet down (a slide, a
        // bow, a launcher, a dodge) reads it, and none of them should wait on a jump to put it right.
        if (!p.isOnGround() && Math.abs(p.getVelocity().y) < 0.1 && (mode == Mode.NONE || mode == Mode.LAND || mode == Mode.SLIDE)
            && !p.getAbilities().flying && !p.isClimbing() && !p.isTouchingWater() && !Rigging.active()
            && !p.getWorld().isSpaceEmpty(p, p.getBoundingBox().offset(0, -0.04, 0))) {
            p.setOnGround(true);
            if (p.getVelocity().y > -0.0784) p.setVelocity(p.getVelocity().x, -0.0784, p.getVelocity().z);
        }

        // Tap, hold or double tap.
        pressAge++;
        if (jumpEdge) {
            boolean twice = pressAge <= DOUBLE;
            pressAge = 0;
            intent = twice ? Intent.CLIMB : Intent.GRAB;
            intentAge = 0;
        } else if (jump && pressAge >= HOLD && intent == Intent.GRAB) intent = Intent.CLIMB;
        if (intent != Intent.NONE && ++intentAge > INTENT && !jump) intent = Intent.NONE;
        boolean climbAsk = intent == Intent.CLIMB;
        boolean away = away(p);
        sneakAge++;
        if (sneak && !lastSneak) {
            sneakAge = 0;
            // Crouching to catch a landing: tell the server now (it works out fall damage on touchdown).
            if (!ground && p.getVelocity().y < -0.3 && ClientPlayNetworking.canSend(KataNet.Act.ID))
                ClientPlayNetworking.send(new KataNet.Act(KataNet.BRACE, 0));
        }
        lastSneak = sneak;
        if (!ground) airVel = p.getVelocity();

        boolean free = p.getAbilities().flying || p.isSpectator() || p.hasVehicle() || p.isTouchingWater() || p.isFallFlying() || p.isDead();
        // Water ends any move, except going limp: a limp body lands in it and floats (see Ragdoll).
        boolean wetOnly = p.isTouchingWater() && !(p.getAbilities().flying || p.isSpectator() || p.hasVehicle() || p.isFallFlying() || p.isDead());
        if (free && mode != Mode.NONE && !(mode == Mode.RAGDOLL && wetOnly)) set(Mode.NONE);
        // Water. Hitting it hard (about ten blocks of fall) smacks you limp on the surface; otherwise a
        // body floats: you come up and tread water chest-deep (crouch to dive, swim and jump as usual).
        boolean water = p.isTouchingWater();
        if (water && mode == Mode.NONE && !p.getAbilities().flying && !p.isSpectator() && !p.hasVehicle()) {
            if (!lastWater && lastVel.y < -1.0) {
                airVel = lastVel;
                landRough = 1;
                stoodUp = false;
                p.setSprinting(false);
                set(Mode.RAGDOLL);
            } else if (!sneak && !p.isSwimming()) {
                double sub = p.getFluidHeight(net.minecraft.registry.tag.FluidTags.WATER);
                double lift = MathHelper.clamp((sub - 1.0) * 0.08, 0, 0.05);
                Vec3d v = p.getVelocity();
                if (lift > 0 && v.y < 0.12) p.setVelocity(v.x, Math.min(0.12, v.y + lift), v.z);
            }
        }
        lastWater = water;
        // Speed: slamming into a wall, landing fast across the ground, or being flung hard through the
        // air puts you down, with all the speed you had.
        // Ice: skipping across it fast is just ice, not a fall.
        if (ground) onIce = slippery(p);
        if (!free && (mode == Mode.NONE || mode == Mode.VAULT) && !Fight.controlled() && !(onIce && !p.horizontalCollision)) {
            double hs = lastVel.horizontalLength();
            boolean slam = !ground && p.horizontalCollision && hs > SLAM_SPEED;
            boolean tumble = ground && !lastGround && hs > TUMBLE_SPEED;
            fastAir = !ground && p.getVelocity().horizontalLength() > FLUNG_SPEED ? fastAir + 1 : 0;
            // Stopping flight at speed: nothing is holding you up any more and you're still going.
            // Stopping flight at speed: nothing holds you up any more and you're still going.
            boolean dropped = lastFlying && !ground && p.getVelocity().length() > 0.6;
            // Flung through the air with something to catch right there (a chain, bars): you get the chance to.
            if (fastAir >= 2 && !slam && !tumble && (Rigging.reachable(p) || ledge(p, p.getPos(), p.getY(), -1.5, 2.5) != null)) fastAir = 0; // something to get to: the chance to
            if (slam || tumble || dropped || fastAir >= 2) {
                airVel = slam || tumble ? lastVel : p.getVelocity().multiply(dropped ? 0.8 : 1);
                landRough = 1;
                stoodUp = false;
                p.setSprinting(false);
                stepIn = 0;
                set(Mode.RAGDOLL);
                if (slam && ClientPlayNetworking.canSend(KataNet.Act.ID))
                    ClientPlayNetworking.send(new KataNet.Act(KataNet.IMPACT, (int) Math.min(127, Math.round(hs * 20))));
            }
        }
        // Landings.
        boolean airMode = mode == Mode.NONE || mode == Mode.VAULT;
        // (On a ladder you're holding on, not falling: the fall is measured from where you let go.)
        if (!airMode || ground || p.isClimbing()) {
            if (ground && !lastGround && airMode && !free && !p.isClimbing()) land(p, peakY - p.getY());
            peakY = p.getY();
        } else {
            // (Flying, there's no fall: landing out of flight is from where you were last flying.)
            peakY = p.getAbilities().flying ? p.getY() : Math.max(peakY, p.getY());
            if (mode == Mode.NONE && !free && p.getVelocity().y < -0.5) brace(p);
        }

        switch (mode) {
            case NONE -> {
                if (free || cooldown > 0) break;
                dir = p.getHorizontalFacing();
                Vec3d at = p.getPos();
                boolean justJumped = jumpEdge && lastGround && !ground && p.getVelocity().y > 0.3;
                // (Taking off running, whether the jump was a fresh press or held from the last one: a
                // bunny hop is meant too.)
                boolean tookOff = lastGround && !ground && p.getVelocity().y > 0.3;
                if (tookOff && fwd > 0.1 && p.isSprinting() && !justJumped) Fight.launched(1.0f);
                // Crouch at a run: a slide. Down low on the hip, carried on by the run's own speed (more for a
                // moment, then it bleeds away), under anything a crawl fits under.
                // (Judged by how far you really went last tick: on the ground the game's own velocity is only
                // about half of it, and a run sat right on the line, so it took a jump first. A fast walk covers
                // about 0.22 a tick, a run about 0.43.)
                double moved = Math.hypot(p.getX() - p.prevX, p.getZ() - p.prevZ);
                // (Just up out of a slide and still pushing on: still running, whatever the sprint flag says, and the
                // next crouch slides again at once: slides chain back to back as long as there's breath for them.)
                if (slideChain > 0) slideChain--;
                boolean chaining = slideChain > 0 && fwd > 0.1f;
                boolean running = p.isSprinting() || Move.mode == Move.Mode.RUN || (Move.sprintHeld(mc) && fwd > 0.1f) || chaining;
                double need = chaining ? 0.15 : 0.3;
                if (ground && sneakAge <= 3 && running && !Move.winded() && Math.max(moved, Math.max(lastVel.horizontalLength(), p.getVelocity().horizontalLength()) * 1.6) > need
                    && Fight.strikeOf(p) == null) {
                    Vec3d v = moved > 1e-3 ? new Vec3d(p.getX() - p.prevX, 0, p.getZ() - p.prevZ) : lastVel.horizontalLength() > p.getVelocity().horizontalLength() ? lastVel : p.getVelocity();
                    double hs = Math.hypot(v.x, v.z);
                    slideDir = new Vec3d(v.x / hs, 0, v.z / hs);
                    slideSpeed = MathHelper.clamp(Math.max(moved, hs) * 1.3, 0.56, 0.95); // (thrown into it: it goes)
                    sneakAge = 99; // (the press is used: one slide for it)
                    Move.crouchOn = false; // (a slide's press is never a crouch left on after it)
                    Move.spend(0.08f); // each slide costs breath: back to back until there's none left
                    set(Mode.SLIDE);
                    p.setSprinting(false);
                    slideGroundY = p.getY();
                    var st = p.getWorld().getBlockState(p.getBlockPos().down());
                    p.getWorld().playSound(p.getX(), p.getY(), p.getZ(), net.minecraft.sound.SoundEvents.BLOCK_WOOL_STEP, net.minecraft.sound.SoundCategory.PLAYERS, 0.5f, 0.7f, false);
                    p.getWorld().playSound(p.getX(), p.getY(), p.getZ(), net.minecraft.sound.SoundEvents.ENTITY_PLAYER_SMALL_FALL, net.minecraft.sound.SoundCategory.PLAYERS, 0.5f, 0.8f, false);
                    break;
                }
                // Jumping for a ledge at your side (pressing that way, or looking right at it): the jump
                // itself goes for it, from the floor, on the arc that gets the hands there.
                if (tookOff && !Fight.clinging() && sideLeap(p, at)) break;
                if (justJumped && fwd > 0.1 && (p.isSprinting() || Move.mode == Move.Mode.RUN) && leap(p, at, true)) break;
                if (justJumped && fwd > 0.1 && p.isSprinting()) {
                    // A running jump: it's meant (no speed ragdoll on the way to wherever you're going), and
                    // off an edge (nothing under the next stride or two) it's a leap: the run goes into it.
                    Vec3d a1 = ahead(at, 1.1), a2 = ahead(at, 1.9);
                    boolean edge = empty(p, column(a1.x, at.y - 1.3, a1.z, 1.2)) && empty(p, column(a2.x, at.y - 1.3, a2.z, 1.2));
                    Vec3d v = p.getVelocity();
                    double hs = Math.hypot(v.x, v.z);
                    if (edge && hs > 0.15) {
                        double boost = Math.min(0.62, hs * 1.25) / hs;
                        p.setVelocity(v.x * boost, v.y + 0.04, v.z * boost);
                    }
                    Fight.launched(edge ? 2.2f : 1.2f);
                }
                // Running into something waist high: straight over it (or up onto it if it's deep), no
                // jump needed, however close it is.
                // A rail (a fence, bars) coming up on a run: off the last stride before it, a hand going down
                // on its top, not up against it first.
                if (ground && fwd > 0.1 && (Move.mode == Move.Mode.RUN || p.isSprinting()) && Math.max(recentRun, Math.max(lastVel.horizontalLength(), p.getVelocity().horizontalLength())) > 0.12) {
                    Vec3d dv = new Vec3d(dir.getOffsetX(), 0, dir.getOffsetZ());
                    Double railAt = null;
                    // (Seen a stride or two out by the speed you're at: the hand goes down on it, the body never meets it.)
                    double railLook = MathHelper.clamp(Math.max(recentRun, p.getVelocity().horizontalLength()) * 3.2, 0.6, 1.4);
                    for (double d = 0.0; d <= railLook && railAt == null; d += 0.15) railAt = fenceTop(p, at.add(dv.multiply(d)), at.y);
                    if (railAt != null && vault(p, at, at.y, railAt)) break;
                }
                // Running at a gap: over it in a stride (as far as a stride carries; further than that, jump it).
                if (ground && !jump && fwd > 0.1 && (Move.mode == Move.Mode.RUN || p.isSprinting()) && leap(p, at)) break;
                // (Looking ahead by the speed you're at: the hand goes down as the last stride lands, not
                // after running into it.)
                double runSp = Math.max(lastVel.horizontalLength(), p.getVelocity().horizontalLength());
                Vec3d vaultAt = null;
                if (ground && fwd > 0.1 && Move.mode == Move.Mode.RUN && runSp > 0.12) {
                    Vec3d dvv = new Vec3d(dir.getOffsetX(), 0, dir.getOffsetZ());
                    double look = MathHelper.clamp(runSp * 2.6, 0.15, 0.9);
                    for (double d = 0; d <= look + 1e-6 && vaultAt == null; d += 0.15) {
                        Vec3d pr = at.add(dvv.multiply(d));
                        if (d > 0 && !empty(p, column(pr.x, at.y + 0.05, pr.z, 1.75))) break;
                        if (wall(p, pr, 0.1, 0.9)) vaultAt = pr;
                    }
                }
                if (vaultAt != null) {
                    Double low = ledge(p, vaultAt, at.y, 0.62, 1.3); // (a slab or a step: just stepped up)
                    if (low == null) low = fenceTop(p, vaultAt, at.y);
                    if (low != null && vault(p, vaultAt, at.y, low)) break;
                }
                if (justJumped && fwd > 0.1) {
                    double feet = groundY;
                    Double low = ledge(p, at, feet, 0.62, 1.6);
                    if (low == null) low = fenceTop(p, at, feet);
                    if (low != null && Move.mode != Move.Mode.WALK && vault(p, at, feet, low)) break;
                    // Chest high (up to a little over two): straight up and over it on the hands, quick, the hands on
                    // its real top (no run up the face reaching for a ledge higher up).
                    if (low == null) {
                        Double chest = ledge(p, at, feet, 1.6, 2.3);
                        if (chest != null && startPath(p, Mode.MANTLE, chest)) break;
                    }
                    // Full run into a wall with nothing low to get onto: run up it.
                    if (low == null && Move.mode == Move.Mode.RUN && wall(p, at, 0.2, 1.8) && (Move.stamina > RUNUP_COST || p.isCreative())) {
                        if (!p.isCreative()) Move.stamina -= RUNUP_COST;
                        from = at;
                        p.setVelocity(Vec3d.ZERO);
                        set(Mode.RUNUP);
                        break;
                    }
                }
                // A jump made running at something (even early, well short of it): the body adapts to what
                // it meets. Reaching for an edge in reach ahead on the way; on meeting it, onto a low top,
                // hands on an edge within reach, or up a tall wall if there's still lift in the jump.
                if ((justJumped || tookOff) && fwd > 0.1 && Move.mode != Move.Mode.WALK) {
                    approachT = 30;
                    approachDir = dir;
                }
                if (ground || Fight.clinging() || Fight.noLedge()) approachT = 0;
                reachWant = 0;
                // Running at a wall with a lip up there to jump for: the arms are already coming up for it
                // in the last strides, so the reach carries on through the take-off rather than starting
                // after it.
                if (ground && fwd > 0.1 && Move.mode == Move.Mode.RUN && !Fight.clinging()) {
                    Vec3d dv = new Vec3d(dir.getOffsetX(), 0, dir.getOffsetZ());
                    for (double d = 0.4; d <= 2.0; d += 0.4)
                        if (lip(p, at.add(dv.multiply(d)), at.y, 1.4, 3.0) != null) {
                            reachWant = (float) (0.45 - d * 0.12);
                            break;
                        }
                }
                if (approachT > 0 && !ground) {
                    approachT--;
                    Direction keepDir = dir;
                    dir = approachDir;
                    Vec3d dv = new Vec3d(dir.getOffsetX(), 0, dir.getOffsetZ());
                    for (double d = 0.4; d <= 2.8; d += 0.4)
                        if (lip(p, at.add(dv.multiply(d)), at.y, 0.6, 3.0) != null) {
                            reachWant = (float) MathHelper.clamp(1.4 - d * 0.35, 0.3, 1);
                            break;
                        }
                    boolean met = false;
                    if (wall(p, at, 0.1, 1.7)) {
                        Double top = ledge(p, at, at.y, -0.3, 1.4);
                        if (top != null && startPath(p, Mode.MANTLE, top)) met = true;
                        else {
                            Double l = lip(p, at, at.y, 1.2, 2.7);
                            if (l != null && grab(p, at, l)) met = true;
                            else if (p.getVelocity().y > -0.3 && wall(p, at, 1.8, 3.2) && (Move.stamina > RUNUP_COST || p.isCreative())) {
                                if (!p.isCreative()) Move.stamina -= RUNUP_COST;
                                from = at;
                                p.setVelocity(Vec3d.ZERO);
                                set(Mode.RUNUP);
                                met = true;
                            }
                        }
                        approachT = 0;
                    }
                    if (met) {
                        reachWant = 0;
                        break;
                    }
                    dir = keepDir;
                }
                if (flightTicks > 0 && (ground || --flightTicks <= 0)) flightTicks = 0;
                if (flightTicks > 0 && !Fight.clinging() && !Fight.noLedge()) {
                    dir = flightDir;
                    if (wall(p, at, 0.3, 1.7)) {
                        Double l = lip(p, at, at.y, 1.3, 2.3);
                        if (l != null && grab(p, at, l)) {
                            flightTicks = 0;
                            break;
                        }
                    }
                    dir = p.getHorizontalFacing();
                }
                // On a wall in a cling (a double jump): no climbing out of it; the jump is the wall jump.
                if (Fight.clinging() || Fight.noLedge()) { }
                else if (!ground && intent != Intent.NONE && wall(p, at, 0.3, 1.7)) reach(p, at, climbAsk);
                else if (!ground && mode == Mode.NONE) reflex(p, sneak, false, jump || pressAge < 14);
            }
            case VAULT -> {
                ticks++;
                // Carried over at the speed you came in with: no stall on top, no hop in place.
                if (!ground && !(vaultRail && !railDone) && !(side == VAULT_FLIP && !railDone)) {
                    Vec3d v = p.getVelocity();
                    p.setVelocity(dir.getOffsetX() * vaultSpeed, v.y, dir.getOffsetZ() * vaultSpeed);
                }
                // Over the top of a wall with a long drop the far side: the hands catch its far edge on the way
                // down, the body turning in to hang from it (not a fall off the building).
                if (side >= VAULT_LEAP && !ground && p.getVelocity().y < 0 && p.getY() < vaultTop - 0.7) {
                    set(Mode.NONE); // short of it: the hands go for the edge instead (the air's own catch)
                    break;
                }
                if (side < VAULT_FLIP && !ground && ticks > 2 && p.getY() < vaultTop - 0.35 && p.getVelocity().y < 0 && dropUnder(p) > 3) {
                    slideDir = new Vec3d(dir.getOffsetX(), 0, dir.getOffsetZ());
                    slideGroundY = vaultTop;
                    slideSpeed = Math.max(0.3, vaultSpeed);
                    if (edgeCatch(p, false)) break;
                    if (Rigging.trace) p.sendMessage(net.minecraft.text.Text.literal("vault: no edge to catch behind"), false);
                }
                if (side >= VAULT_LEAP && ground && ticks > 3) {
                    // Down: the leap's extra speed gone at once (a run's own speed on), feet where they were meant
                    // to come down, ready to go again for the next.
                    Vec3d v = p.getVelocity();
                    double hs = Math.hypot(v.x, v.z), keep = Math.min(hs, 0.28);
                    if (hs > 1e-4) p.setVelocity(v.x / hs * keep, v.y, v.z / hs * keep);
                    recentRun = Math.max(recentRun, 0.3);
                    set(Mode.NONE);
                    break;
                }
                if (ticks > vaultTicks(side) + 6 || (ground && ticks > 3 && ((!vaultRail && side != VAULT_FLIP) || railDone))) set(Mode.NONE);
            }
            case HANG -> {
                Vec3d at = p.getPos();
                ticks++;
                // (Crouch held on from a slide that ended on this edge is still the slide's: let go of it
                // first; a fresh press drops you.)
                if (!sneak) sneakLatch = false;
                if (sneak && !sneakLatch) drop(p, 0.08);
                else if (jumpEdge && away) {
                    if (!backJump(p, at)) kickOff(p);
                } else if ((toward(p) && ticks > 4 && (cyc == 0 || cyc == 3)) || (climbAsk && !jumpEdge && ticks > 2)) {
                    // W (or holding space after the catch): up and over; no room on top: the lip above.
                    // How you go up comes from how you caught it: still swinging on one hand, the legs swing
                    // up and hook it; straight off a fresh catch, a pop up over it; otherwise the pull.
                    intent = Intent.NONE;
                    int how = catchSide != 0 && ticks < 30 ? catchSide : ticks < 12 ? 2 : 0;
                    if (startPath(p, Mode.PULL, ledgeY)) { if (!pullOver) side = how; }
                    else {
                        Double up = lip(p, at, ledgeY, 0.5, 3.1);
                        if (up != null) hop(p, at, up);
                    }
                } else if (jumpEdge && ticks > 2) {
                    // Space: a ledge jump. With A/D, across to a lip that way; on its own, up to the lip
                    // above (or over the top if there's nothing above).
                    intent = Intent.NONE;
                    float sw = p.input.movementSideways;
                    int sideWant = sw > 0.1f ? -1 : sw < -0.1f ? 1 : 0;
                    if (sideWant != 0) sideJump(p, at, sideWant);
                    else {
                        Double up = lip(p, at, ledgeY, 0.5, 3.1);
                        if (up != null) hop(p, at, up);
                        else startPath(p, Mode.PULL, ledgeY);
                    }
                } else if (!stillHeld(p, at)) {
                    if (Rigging.trace) {
                        Vec3d top = ahead(at, 0.55);
                        double y = ledgeY;
                        boolean handsFree = empty(p, new Box(top.x - 0.2, y, top.z - 0.2, top.x + 0.2, y + 0.35, top.z + 0.2));
                        boolean under = ledgeUnder(p.getWorld(), new Box(top.x - 0.2, y - 0.07, top.z - 0.2, top.x + 0.2, y, top.z + 0.2));
                        boolean up = clearUp(p, at, at.y, y + 0.2);
                        var bs = p.getWorld().getBlockState(BlockPos.ofFloored(top.x, y - 0.06, top.z));
                        p.sendMessage(net.minecraft.text.Text.literal(String.format(java.util.Locale.ROOT, "hang: no lip at the hands (feet %.2f, ledge %.2f, facing %s, at %.2f %.2f; hands free %s, under %s, room %s, block %s)", at.y, ledgeY, dir, at.x, at.z, handsFree, under, up, bs.getBlock().getName().getString())), false);
                    }
                    drop(p, 0); // the lip went (broken, or slid off the end)
                }
            }
            case RUNUP -> {
                if (sneak) set(Mode.NONE);
                else if (jumpEdge && away) kickOff(p);
            }
            case LAND -> {
                // Rolling: carried on through it at the speed you came down with. Scrambling: slowed to a
                // crawl, then picking up into the run.
                int lk = landKind(side);
                if (lk == LAND_ROLL || lk == LAND_SCRAMBLE) {
                    float k = ticks / (float) landTicks;
                    double sp = lk == LAND_ROLL ? Math.max(0.2, landSpeed * 0.92) : landSpeed * (k < 0.55f ? 0.35 : MathHelper.lerp((k - 0.55f) / 0.45f, 0.35f, 0.8f));
                    Vec3d look = Vec3d.fromPolar(0, p.getYaw());
                    if (k > 0.5f && fwd > 0.1 && landWay(side) == WAY_FWD) landDir = landDir.lerp(look, 0.15).normalize();
                    Vec3d v = p.getVelocity();
                    p.setVelocity(landDir.x * sp, v.y, landDir.z * sp);
                } else if (lk == LAND_SPIDER) {
                    Vec3d v = p.getVelocity();
                    float sw = p.input.movementSideways;
                    boolean move = Math.abs(fwd) > 0.1f || Math.abs(sw) > 0.1f || jumpEdge;
                    int set = Math.round(landTicks * SPIDER_SET);
                    if ((side & SPIDER_BURST) != 0) {
                        // Bursting out: already running (the run moves you; the pose blends out over it).
                        if (fwd > 0.1f) p.setSprinting(true);
                    } else if (ticks >= set && !move) {
                        // Settled low: it stays there, ready, until you move.
                        ticks = set;
                        side |= SPIDER_HOLD;
                        started = System.nanoTime() - (long) (set / 20f * 1e9f);
                        p.setVelocity(0, v.y, 0);
                        p.setSprinting(false);
                        break;
                    } else if (ticks >= set || (move && ticks >= set / 2)) {
                        // Moved: out of it in a burst the way you're going, into a sprint.
                        Vec3d look = Vec3d.fromPolar(0, p.getYaw());
                        Vec3d wish = look.multiply(fwd).add(new Vec3d(look.z, 0, -look.x).multiply(sw));
                        if (wish.lengthSquared() < 1e-3) wish = look;
                        landDir = wish.normalize();
                        side = (side & ~SPIDER_HOLD) | SPIDER_BURST;
                        ticks = set;
                        landTicks = set + BURST_TICKS;
                        started = System.nanoTime() - (long) (set / 20f * 1e9f);
                        // Straight into the pace it's going to keep (no dash and stall before the run picks
                        // up): the speed of the run (or the walk) it's going into, the way you're going.
                        boolean run = fwd > 0.1f && Move.sprintHeld(MinecraftClient.getInstance()) && !Move.winded();
                        double pace = run ? 0.42 : fwd > 0.1f ? 0.22 : 0.15;
                        if (jumpEdge) p.setVelocity(landDir.x * Math.max(pace, 0.3), 0.42, landDir.z * Math.max(pace, 0.3)); // up out of it into a leap
                        else p.setVelocity(landDir.x * pace, v.y, landDir.z * pace);
                        if (fwd > 0.1f) p.setSprinting(true);
                    } else {
                        // The little speed there was skids out under the wide stance and dies.
                        float k = ticks / (float) landTicks;
                        double sp = landSpeed * Math.max(0, 0.7 - k * 2.2);
                        p.setVelocity(landDir.x * sp, v.y, landDir.z * sp);
                    }
                }
                if (++ticks >= landTicks) {
                    if ((lk == LAND_ROLL || lk == LAND_SCRAMBLE || (side & SPIDER_BURST) != 0) && fwd > 0.1) p.setSprinting(true); // up and running
                    set(Mode.NONE);
                }
            }
            case FACEPLANT -> {
                if (++ticks >= FACEPLANT_TICKS) set(Mode.NONE);
            }
            case SLIDE -> {
                ticks++;
                if (jumpEdge && ground) {
                    // Out of the slide into a jump: the slide's speed goes into it.
                    set(Mode.NONE);
                    p.setVelocity(slideDir.x * Math.max(slideSpeed, 0.3), 0.42, slideDir.z * Math.max(slideSpeed, 0.3));
                    p.setSprinting(true);
                    Fight.launched(1.2f);
                    break;
                }
                slideAir = ground ? 0 : slideAir + 1;
                if (ground) slideGroundY = p.getY();
                // Slid off an edge: spun round and caught by the hands on the edge just left.
                if (slideAir >= 1 && slideAir <= 6 && sneak) {
                    if (edgeCatch(p, true)) break;
                    if (Rigging.trace) p.sendMessage(net.minecraft.text.Text.literal("slide catch: no edge found behind (air tick " + slideAir + ")"), false);
                }
                // Off an edge: falling on with the speed; let go of crouch, or slowed right down: up.
                if (slideAir > 7 || slideSpeed < 0.1 || (!sneak && ticks > 5)) {
                    set(Mode.NONE);
                    Move.crouchOn = false; // up out of it on your feet, ready to run (and slide again)
                    if (ground && fwd > 0.1) {
                        p.setSprinting(true); // straight back into the run
                        slideChain = 30;
                    }
                    if (!ground) p.setVelocity(slideDir.x * slideSpeed, p.getVelocity().y, slideDir.z * slideSpeed);
                    else if (fwd > 0.1 && slideSpeed > 0.15) p.setSprinting(true); // up and running
                    break;
                }
                // The scrape of it along the ground.
                if (ground && ticks % 4 == 0 && slideSpeed > 0.2) {
                    var st = p.getWorld().getBlockState(p.getBlockPos().down());
                    p.getWorld().playSound(p.getX(), p.getY(), p.getZ(), net.minecraft.sound.SoundEvents.BLOCK_WOOL_STEP, net.minecraft.sound.SoundCategory.PLAYERS, (float) (0.12 + slideSpeed * 0.2), 0.65f + (float) slideSpeed * 0.3f, false); // cloth on the ground, a soft scrape
                }
            }
            case SPLAT -> {
                ticks++;
                // Grabbed off it: the hold takes the body.
                if (ticks > 4 && Grip.involved()) {
                    set(Mode.NONE);
                    break;
                }
                // Hit again while stuck there: it keeps you there a little longer (a beat a blow, not forever).
                if (p.hurtTime == p.maxHurtTime && p.hurtTime > 0) splatEnd = Math.min(SPLAT_MAX, Math.max(splatEnd, ticks + 12));
                if (ticks >= splatEnd) {
                    // Coming off it: pushed off the wall onto your feet.
                    set(Mode.NONE);
                    p.setVelocity(-splatDir.getOffsetX() * 0.12, 0.05, -splatDir.getOffsetZ() * 0.12);
                }
            }
            case RAGDOLL -> {
                ticks++;
                Ragdoll r = Ragdoll.of(p);
                // Knocked flying by a fight into a wall: stuck there stunned (it can be hit, or grabbed off it).
                // (The limp body flies on its own: it's the body that's watched, stopping dead with a wall
                // right there the way it was going.)
                // Driven into the ground (a slam): stuck in it the moment the body's down on it.
                if (embedT > 0) {
                    embedT--;
                    if (r != null) {
                        Vec3d pel = r.pelvis();
                        if (!p.getWorld().isSpaceEmpty(new Box(pel.x - 0.4, pel.y - 0.45, pel.z - 0.4, pel.x + 0.4, pel.y, pel.z + 0.4))) {
                            r.stick(2.0f, new Vec3d(0, -0.14, 0)); // pressed down into the broken ground
                            embedT = 0;
                        }
                    }
                }
                // Stuck to a wall: a blow keeps it pinned there a beat longer.
                if (r != null && r.stuck > 0 && p.hurtTime == p.maxHurtTime && p.hurtTime > 0) r.stuck = Math.max(r.stuck, 0.6f);
                if (combatFlight > 0) {
                    combatFlight--;
                    if (r != null) {
                        Vec3d pel = r.pelvis();
                        if (lastPel != null) {
                            Vec3d d = pel.subtract(lastPel);
                            double hs = Math.hypot(d.x, d.z);
                            // Thrown this way: a wall right at the body that way, and it's no longer flying on at
                            // the speed it was sent (however close to the wall it was thrown from).
                            double kh = Math.hypot(knockVel.x, knockVel.z);
                            if (ticks > 1 && !Grip.dragged() && kh > 0.1 && hs < Math.max(0.04, kh * 0.4)) {
                                Vec3d way = new Vec3d(knockVel.x, 0, knockVel.z).normalize();
                                boolean wall = false;
                                for (double reach = 0.2; reach <= 0.55 && !wall; reach += 0.175) {
                                    Vec3d probe = pel.add(way.multiply(reach));
                                    wall = !p.getWorld().isSpaceEmpty(new Box(probe.x - 0.08, pel.y - 0.1, probe.z - 0.08, probe.x + 0.08, pel.y + 0.6, probe.z + 0.08));
                                }
                                if (wall) {
                                    splat(p, way.multiply(Math.max(pelSpeed, kh)));
                                    break;
                                }
                            }
                            pelSpeed = hs;
                            pelDir = d;
                        }
                        lastPel = pel;
                    }
                }
                // Still in the air and not yet hit anything: a hand can still find a lip.
                // Still in the air: a hand can still find a lip. The limp body catches it (it keeps hanging
                // limp from its hands, swinging), and takes hold properly if it comes round still there.
                if (!ground && r != null && !r.resting() && ticks > 2 && limpHang == null) reflex(p, sneak, true);
                // Floating limp: it lies on the water until you move. Then up if there's ground under you,
                // or you start swimming.
                var in = p.input;
                boolean moving = Math.abs(in.movementForward) > 0.1f || Math.abs(in.movementSideways) > 0.1f || jump;
                boolean pressed = moving && !wasMoving; // a fresh press: keys still held from before don't count
                wasMoving = moving;
                if (r != null && r.inWater() && !r.resting() && ticks > 40) {
                    if (pressed) {
                        Vec3d pel = r.pelvis();
                        boolean floor = !empty(p, new Box(pel.x - 0.25, pel.y - 1.6, pel.z - 0.25, pel.x + 0.25, pel.y - 0.05, pel.z + 0.25));
                        if (floor) r.wake = true;
                        else {
                            Ragdoll.stop(p);
                            set(Mode.NONE);
                            p.setVelocity(0, 0.05, 0);
                            break;
                        }
                    }
                }
                if (r != null && r.resting() && limpHang != null) {
                    Vec3d hang = limpHang;
                    limpHang = null;
                    Ragdoll.stop(p);
                    p.setPosition(hang);
                    p.setVelocity(Vec3d.ZERO);
                    p.fallDistance = 0;
                    set(Mode.HANG);
                    break;
                }
                if (ticks > 4 && (r == null || r.finished())) set(Mode.NONE);
                else if (r != null && r.resting() && !stoodUp) {
                    // Coming round. Get up where the body ended up; afloat with nothing to stand on, just swim.
                    stoodUp = true;
                    Vec3d pel = r.pelvis();
                    if (r.inWater()) {
                        Double floor = null;
                        for (double d = 0; d <= 1.6; d += 0.1) {
                            if (!empty(p, new Box(pel.x - 0.25, pel.y - d - 0.05, pel.z - 0.25, pel.x + 0.25, pel.y - d, pel.z + 0.25))) {
                                floor = pel.y - d;
                                break;
                            }
                        }
                        if (floor == null) {
                            set(Mode.NONE);
                            p.setVelocity(0, 0.05, 0);
                            break;
                        }
                        if (empty(p, column(pel.x, floor, pel.z, 1.8))) p.setPosition(pel.x, floor, pel.z);
                    } else if (empty(p, column(pel.x, p.getY(), pel.z, 1.8))) p.setPosition(pel.x, p.getY(), pel.z);
                }
            }
            default -> { }
        }
        if (ground) {
            groundY = p.getY();
            if (intent != Intent.NONE && !jump && pressAge > DOUBLE) intent = Intent.NONE;
        }
        lastGround = ground;
        // In flow: the run a little quicker for each link of the chain (a few percent each, three at most).
        int fl = flowLevel();
        if (fl > 0 && ground && mode == Mode.NONE && (p.isSprinting() || Move.mode == Move.Mode.RUN)) {
            Vec3d fv = p.getVelocity();
            double k = 1 + 0.025 * fl;
            p.setVelocity(fv.x * k, fv.y, fv.z * k);
        }
        lastVel = p.getVelocity();
        recentRun = Math.max(recentRun * 0.8, ground ? lastVel.horizontalLength() : 0);
        lastFlying = p.getAbilities().flying;
        updateMarker(p, ground);
        syncOut();
    }

    /**
     * Falling: how far to the ground below, and whether this fall is a ragdoll. A really high one goes
     * limp before it lands (a block or two up) so the body falls into the impact; a crouch timed
     * just before touching down turns a merely high one into a caught landing instead.
     */
    private static void brace(ClientPlayerEntity p) {
        double below = -1;
        for (double d = 0; d <= 16; d += 0.25) {
            if (!empty(p, new Box(p.getX() - 0.25, p.getY() - d - 0.01, p.getZ() - 0.25, p.getX() + 0.25, p.getY() - d, p.getZ() + 0.25))) {
                below = d;
                break;
            }
        }
        double fallen = peakY - p.getY();
        double total = below < 0 ? fallen + 16 : fallen + below;
        boolean huge = total >= FACEPLANT_ALWAYS, caught = sneakAge <= CATCH_WINDOW || Rigging.carrying();
        // A big drop: the body gives up early, a few blocks into the fall, and you ride it all the way
        // down. A medium one you didn't brace for: limp a block or so before the ground.
        if ((huge && fallen >= 3.5) || (!caught && below >= 0 && total >= FACEPLANT_UNCAUGHT && below <= 1.2)) {
            landRough = 1;
            stoodUp = false;
            p.setSprinting(false);
            set(Mode.RAGDOLL);
        }
    }

    /** Kinds of caught landing (sent as the LAND act's side). */
    static final int LAND_CAUGHT = 0, LAND_ROLL = 1, LAND_SCRAMBLE = 2, LAND_SPIDER = 3;

    /**
     * Down and pressing a way with space: out of it in a roll that way (any way at all: forward, back, to
     * a side or between), up on the feet at the end of it. False if the body can't (not down, in water,
     * not on the ground).
     */
    static boolean techRoll(ClientPlayerEntity p, Vec3d wish) {
        if (mode != Mode.RAGDOLL || wish.lengthSquared() < 1e-4) return false;
        Ragdoll r = Ragdoll.of(p);
        if (r == null || r.inWater() || !p.isOnGround()) return false;
        Vec3d pel = r.pelvis();
        if (empty(p, column(pel.x, p.getY(), pel.z, 1.8))) p.setPosition(pel.x, p.getY(), pel.z);
        Ragdoll.stop(p);
        stoodUp = true;
        landRough = 0;
        landTicks = landTicksOf(LAND_ROLL, 0);
        landSpeed = 0.34;
        landDir = new Vec3d(wish.x, 0, wish.z).normalize();
        float rel = MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(-landDir.x, landDir.z)) - p.getYaw());
        int way = Math.abs(rel) < 55 ? WAY_FWD : Math.abs(rel) > 125 ? WAY_BACK : rel > 0 ? WAY_LEFT : WAY_RIGHT;
        p.setBodyYaw(p.getYaw());
        set(Mode.LAND);
        side = LAND_ROLL | way << 2;
        p.setVelocity(landDir.x * landSpeed, p.getVelocity().y, landDir.z * landSpeed);
        return true;
    }
    /** Which way the body was going as it came down, against where it faced (sent in the side's top bits). */
    static final int WAY_FWD = 0, WAY_BACK = 1, WAY_LEFT = 2, WAY_RIGHT = 3;

    /** A landing's kind and way, from the LAND act's side. */
    static int landKind(int side) {
        return side & 3;
    }

    /** The spider catch held (low, waiting) and bursting out of it (sent in the side's bits 16 and 32). */
    static final int SPIDER_HOLD = 16, SPIDER_BURST = 32;
    /** How far into the spider catch it settles and holds; how long the burst out of it takes. */
    static final float SPIDER_SET = 0.58f;
    static final int BURST_TICKS = 7;

    /** Bursting out of the spider catch: the legs are the run's already (the pose only blends out over it). */
    public static boolean bursting() {
        return mode == Mode.LAND && (side & SPIDER_BURST) != 0;
    }

    static int landWay(int side) {
        return (side >> 2) & 3;
    }
    private static double landSpeed;
    private static Vec3d landDir = Vec3d.ZERO;

    static int landTicksOf(int kind, float rough) {
        return switch (kind) {
            case LAND_ROLL -> 15;
            case LAND_SCRAMBLE -> 24;
            case LAND_SPIDER -> 15 + Math.round(rough * 8);
            default -> 9 + Math.round(rough * 10);
        };
    }

    private static void land(ClientPlayerEntity p, double h) {
        // (Off a swing with its speed: meant, and landed into a roll, not dropped limp.)
        boolean caught = sneakAge <= CATCH_WINDOW || Rigging.carrying();
        if (h >= FACEPLANT_ALWAYS || (!caught && h >= FACEPLANT_UNCAUGHT)) {
            // Too high: the body goes limp on impact and lands how it lands.
            landRough = 1;
            stoodUp = false;
            p.setSprinting(false);
            set(Mode.RAGDOLL);
            p.setVelocity(Vec3d.ZERO);
        } else if (caught && h >= LAND_MIN) {
            landRough = (float) MathHelper.clamp((h - LAND_MIN) / (FACEPLANT_ALWAYS - LAND_MIN), 0, 1);
            // Coming down still: caught low on the feet (a hand down from higher). Coming down moving: a
            // roll over the shoulder, the speed carried through it; from higher, too much to roll clean,
            // down onto the hands, a scramble on all fours, and up into the run.
            double hs = Math.hypot(lastVel.x, lastVel.z);
            // Dropping straight down off something low: caught on the knees. Stepping off at a walk (up to a
            // normal walk's pace): the spider catch, low and wide, a leg out and a hand down. Any faster: the
            // speed goes into a roll; from high up, too much to roll clean, a scramble.
            int kind = hs < 0.05 && h < 4.5 ? LAND_CAUGHT : hs < 0.235 ? LAND_SPIDER : h < 8.5 ? LAND_ROLL : LAND_SCRAMBLE;
            landTicks = landTicksOf(kind, landRough);
            landSpeed = hs;
            landDir = hs > 1e-3 ? new Vec3d(lastVel.x / hs, 0, lastVel.z / hs) : Vec3d.fromPolar(0, p.getYaw());
            // Which way that was against where the body faces (a roll goes the way you were going).
            int way = WAY_FWD;
            if (hs > 0.05) {
                float rel = MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(-landDir.x, landDir.z)) - p.getBodyYaw());
                way = Math.abs(rel) < 55 ? WAY_FWD : Math.abs(rel) > 125 ? WAY_BACK : rel > 0 ? WAY_LEFT : WAY_RIGHT;
            }
            set(Mode.LAND);
            side = kind | way << 2; // (sent with it: everyone sees the same landing, the same way)
        }
    }

    /** In the air at a wall with space pressed: climb onto it (hold / double tap) or catch its lip. */
    private static void reach(ClientPlayerEntity p, Vec3d at, boolean climbAsk) {
        if (climbAsk) {
            Double top = ledge(p, at, at.y, 0.3, 2.3);
            if (top != null && startPath(p, Mode.MANTLE, top)) {
                intent = Intent.NONE;
                return;
            }
        }
        Double l = lip(p, at, at.y, 1.3, 2.3);
        if (l != null && grab(p, at, l) && climbAsk) {
            intent = Intent.NONE;
            if (!startPath(p, Mode.PULL, ledgeY)) {
                Double up = lip(p, p.getPos(), ledgeY, 0.5, 3.1);
                if (up != null) hop(p, p.getPos(), up);
            }
        }
    }

    /**
     * A fence, a wall, railings or bars right in front, standing on the ground you're on: the height of its
     * top (to vault over it, a hand on the top rail), or null.
     */
    private static Double fenceTop(ClientPlayerEntity p, Vec3d at, double feet) {
        Vec3d a = ahead(at, 0.55);
        BlockPos b = BlockPos.ofFloored(a.x, feet + 0.2, a.z);
        var w = p.getWorld();
        var st = w.getBlockState(b);
        var blk = st.getBlock();
        if (!rail(st)) return null;
        // Only a single one (not a fence stacked on a wall: that's a climb).
        var above = w.getBlockState(b.up());
        if (!above.getCollisionShape(w, b.up()).isEmpty()) return null;
        double top = b.getY() + st.getCollisionShape(w, b).getMax(Direction.Axis.Y);
        return top - feet <= 1.6 && top - feet >= 0.62 ? top : null;
    }

    /** A fence, a wall, railings or bars (or a shut gate): a rail to vault, held on its top. */
    private static boolean rail(net.minecraft.block.BlockState st) {
        var blk = st.getBlock();
        return blk instanceof net.minecraft.block.FenceBlock || blk instanceof net.minecraft.block.WallBlock || blk instanceof net.minecraft.block.PaneBlock
            || (blk instanceof net.minecraft.block.FenceGateBlock && !st.get(net.minecraft.state.property.Properties.OPEN));
    }

    /**
     * The hands on a rail's top (y), right where it is: on its middle line (not out in the air short of
     * it), a hand's width either side of where the body crosses, each sliding in along it to where there's
     * really rail under it (a post at the end, a gap, a corner). Null if there's none in front.
     */
    private static Vec3d[] railHands(net.minecraft.world.World w, Vec3d at, Direction d, double y) {
        Vec3d f = new Vec3d(d.getOffsetX(), 0, d.getOffsetZ()), r = new Vec3d(-d.getOffsetZ(), 0, d.getOffsetX());
        // Its near face and far face along the way you're going, at the top: the middle of the two.
        double near = -1, far = -1;
        for (double k = 0.05; k <= 2.0; k += 0.02) {
            Vec3d q = new Vec3d(at.x + f.x * k, y, at.z + f.z * k);
            boolean on = railUnder(w, new Box(q.x - 0.01, y - 0.06, q.z - 0.01, q.x + 0.01, y - 0.005, q.z + 0.01));
            if (on && near < 0) near = k;
            if (!on && near >= 0) {
                far = k;
                break;
            }
        }
        if (near < 0) return null;
        if (far < 0) far = near + 0.1;
        railNear = near;
        railFar = far;
        Vec3d mid = new Vec3d(at.x + f.x * (near + far) / 2, y, at.z + f.z * (near + far) / 2);
        Vec3d[] out = new Vec3d[2];
        for (int i = 0; i < 2; i++) {
            int sgn = i == 0 ? 1 : -1;
            out[i] = mid;
            for (double o = 0.26; o >= -0.26; o -= 0.03) {
                Vec3d q = mid.add(r.multiply(sgn * o));
                if (railUnder(w, new Box(q.x - 0.02, y - 0.06, q.z - 0.02, q.x + 0.02, y - 0.005, q.z + 0.02))) {
                    out[i] = q;
                    break;
                }
            }
        }
        return out;
    }

    /** Vaults: over it with one hand down (right or left), a dive over on both hands, or up onto a deep top. */
    static final int VAULT_RIGHT = 0, VAULT_LEFT = 1, VAULT_KONG = 2, VAULT_STEP = 3;
    /** A deep box (up to four long) taken at a run: a step up onto its edge and a front flip clean over the rest,
     *  one leg out long. A gap taken at a run: a stride leap over it (lead leg right or left), no jump needed. */
    static final int VAULT_FLIP = 4, VAULT_LEAP = 5, VAULT_LEAP_L = 6;
    private static final int FLIP_TICKS = 15, LEAP_TICKS = 13;

    /** How long a vault of this kind takes (ticks). */
    static int vaultTicks(int kind) {
        return kind == VAULT_FLIP ? FLIP_TICKS : kind >= VAULT_LEAP ? LEAP_TICKS : VAULT_TICKS;
    }

    /** The best run speed of the last moments (a stride's bump into a rail doesn't take your speed away). */
    private static double recentRun;
    private static boolean vaultAlt, vaultRail;
    /** A rail vault's path: from where you took off, the rail's near and far faces (along the way), its top. */
    private static double railNear, railFar, railTop, railFeet, vaultTop, flipFar, flipH;
    private static Vec3d railFrom;
    private static boolean railDone;

    /** Vaulting a rail (a fence, bars): the body carried just over it, not lifted. */
    static boolean vaultRail(PlayerEntity p) {
        if (p == MinecraftClient.getInstance().player) return mode == Mode.VAULT && vaultRail;
        RemoteVault rv = REMOTE_VAULT.get(p.getId());
        return rv != null && rv.rail && view(p).mode() == Mode.VAULT;
    }

    /** Over (or onto) the top at low in front: false if there's no room up there for a body. */
    private static boolean vault(ClientPlayerEntity p, Vec3d at, double feet, double low) {
        double h = low - feet;
        Vec3d over = ahead(at, 1.05);
        if (!empty(p, column(over.x, low + 0.05, over.z, 1.8))) return false;
        boolean thin = empty(p, column(ahead(at, 1.9).x, feet, ahead(at, 1.9).z, 1.8));
        double speed = Math.max(0.4, Math.max(recentRun, Math.max(lastVel.horizontalLength(), p.getVelocity().horizontalLength())) * 1.05);
        int kind;
        double boxFar = -1;
        if (!thin) {
            // How deep it is: a box you can flip over (up to about four long, room above it), or something to
            // step up onto and run on.
            for (double d = 1.0; d <= 4.4; d += 0.1) {
                Vec3d a = ahead(at, d);
                if (empty(p, column(a.x, feet + 0.05, a.z, Math.max(0.3, h - 0.1)))) {
                    boxFar = d;
                    break;
                }
            }
            Vec3d midTop = ahead(at, Math.max(1, boxFar / 2));
            boolean roomOver = boxFar > 0 && empty(p, column(midTop.x, low + 0.05, midTop.z, 2.1));
            boolean landing = boxFar > 0 && !empty(p, column(ahead(at, boxFar + 1.0).x, feet - 3.2, ahead(at, boxFar + 1.0).z, 3.15));
            kind = boxFar > 0 && boxFar <= 4.1 && h <= 1.35 && speed > 0.42 && roomOver && landing && Move.mode == Move.Mode.RUN ? VAULT_FLIP : VAULT_STEP;
        }
        else if (speed > 0.52 && h > 0.8) kind = VAULT_KONG;
        else kind = (vaultAlt = !vaultAlt) ? VAULT_RIGHT : VAULT_LEFT;
        vaultSpeed = kind == VAULT_STEP ? Math.max(0.34, speed * 0.92) : speed;
        if (kind == VAULT_FLIP) vaultSpeed = MathHelper.clamp((boxFar + 0.85) / (FLIP_TICKS - 1), 0.3, 0.5); // (the turn over takes its time: the path paced to it)
        // Another low one just past this one (a wall, a gap, a wall): the vault carries over both.
        double reachOn = 0;
        if (thin && kind != VAULT_FLIP) {
            double next = -1, nextFar = -1;
            for (double d = 1.3; d <= 3.0; d += 0.1) {
                Vec3d a = ahead(at, d);
                boolean solid = !empty(p, column(a.x, feet + 0.05, a.z, 0.5));
                if (solid && next < 0) next = d;
                if (!solid && next > 0) {
                    nextFar = d;
                    break;
                }
            }
            if (next > 0 && nextFar > 0 && nextFar < 4.2 && empty(p, column(ahead(at, next).x, low + 0.05, ahead(at, next).z, 1.8))) {
                reachOn = nextFar;
                vaultSpeed = Math.max(vaultSpeed, (nextFar + 0.7) / 11.0);
            }
        }
        vaultTop = low;
        vaultRail = false;
        for (double d = 0.3; d <= 1.6 && kind != VAULT_STEP; d += 0.1) {
            Vec3d a = ahead(at, d);
            if (rail(p.getWorld().getBlockState(BlockPos.ofFloored(a.x, feet + 0.2, a.z)))) {
                vaultRail = true;
                break;
            }
        }
        Vec3d[] rh = vaultRail ? railHands(p.getWorld(), at, dir, low) : null;
        if (rh == null) vaultRail = false;
        vaultHands = rh != null ? rh : handPoints(p.getWorld(), at, dir, low);
        if (kind == VAULT_FLIP) vaultRail = false;
        double vy = (kind == VAULT_STEP ? 0.44 : kind == VAULT_FLIP ? 0.6 : 0.4) + Math.max(0, h - 1.0) * 0.32 + (reachOn > 0 ? 0.07 : 0);
        if (kind == VAULT_FLIP) {
            vaultHands = null;
            vy = 0;
            flipFar = boxFar;
            flipH = h;
            railFeet = feet;
            railFrom = at;
            railDone = false;
        }
        if (vaultRail) {
            // Over a rail: only as high as clears it (the hips just over the top, the hand pressing the body
            // over), not a jump into the air. The kick off the ground fits the height.
            vy = 0;
            kind = kind == VAULT_KONG && h > 1.2 ? VAULT_KONG : (vaultAlt ? VAULT_RIGHT : VAULT_LEFT);
            vaultSpeed = MathHelper.clamp(vaultSpeed, 0.3, 0.42);
            railTop = low;
            railFeet = feet;
            railFrom = at;
            railDone = false;
        }
        p.setVelocity(dir.getOffsetX() * vaultSpeed, vy, dir.getOffsetZ() * vaultSpeed);
        p.setOnGround(false);
        boolean wasRail = vaultRail;
        set(Mode.VAULT);
        vaultRail = wasRail;
        side = kind;
        if (kind == VAULT_FLIP) railDone = false;
        Fight.launched(1.2f);
        return true;
    }

    /**
     * At a run with the ground ending a step ahead and somewhere to land across the gap (level, a little up,
     * or down to three below), near enough for a stride: a leap over it, timed to land just past the far
     * edge. Too far for a stride: nothing (jump it).
     */
    private static boolean leap(ClientPlayerEntity p, Vec3d at) {
        return leap(p, at, false);
    }

    /** jumped: space was pressed at it (the leap a jump gives: further, up to what a running jump can make). */
    private static boolean leap(ClientPlayerEntity p, Vec3d at, boolean jumped) {
        double sp = Math.max(recentRun, Math.hypot(p.getVelocity().x, p.getVelocity().z));
        if (sp < 0.18 || p.isSneaking()) return false;
        if (jumped) at = new Vec3d(at.x, groundY, at.z); // (measured from the ground it left, not the height the jump's already at)
        var w = p.getWorld();
        // Where the ground you're running on ends, straight ahead (a thin probe under the feet, not the
        // body's width: the edge itself, to a twentieth of a block).
        double edge = -1;
        for (double d = 0; d <= 1.4; d += 0.05) {
            Vec3d a = ahead(at, d);
            if (w.isSpaceEmpty(p, new Box(a.x - 0.04, at.y - 0.45, a.z - 0.04, a.x + 0.04, at.y - 0.02, a.z + 0.04))) {
                edge = d;
                break;
            }
        }
        // Off it this stride or the next (by the speed you're going): any later and you'd run off it.
        if (edge < 0 || edge > (jumped ? 1.3 : Math.max(0.4, sp * 1.7))) return false;
        Vec3d e1 = ahead(at, edge + 0.2);
        if (!empty(p, column(e1.x, at.y + 0.05, e1.z, 1.8))) return false; // (a wall, not a gap)
        // The far side: the first place across to stand (level, a little up, or a little down).
        double land = -1, landY = 0;
        for (double d = edge + 0.3; d <= edge + (jumped ? 5.6 : 4.2) && land < 0; d += 0.05) {
            Vec3d a = ahead(at, d);
            for (int by = MathHelper.floor(at.y + 0.6); by >= MathHelper.floor(at.y - 3.0); by--) {
                BlockPos b = BlockPos.ofFloored(a.x, by, a.z);
                var shape = w.getBlockState(b).getCollisionShape(w, b);
                if (shape.isEmpty()) continue;
                double top = by + shape.getMax(Direction.Axis.Y);
                if (top > at.y + 0.6 || top < at.y - 3.0) break;
                if (!w.isSpaceEmpty(p, new Box(a.x - 0.04, top + 0.02, a.z - 0.04, a.x + 0.04, top + 1.8, a.z + 0.04))) break;
                land = d;
                landY = top;
                break;
            }
        }
        if (land < 0 || land - edge > (jumped ? 5.3 : 3.3)) return false; // nowhere, or further than a stride: jump it
        if (landY < at.y - 1.2) return false;            // (a step down, a drop: just run off it)
        // A real gap: nothing to stand on under its middle for a good way down.
        Vec3d mid = ahead(at, (edge + land) / 2);
        if (!w.isSpaceEmpty(p, new Box(mid.x - 0.1, at.y - 1.8, mid.z - 0.1, mid.x + 0.1, at.y - 0.05, mid.z + 0.1))) return false;
        if (!empty(p, column(mid.x, Math.max(at.y, landY) + 0.05, mid.z, 2.2))) return false; // nothing overhead
        // The leap: high enough for the gap, and timed (the same physics the game flies you on) to come
        // down with the whole body over the far edge, a little in past it.
        double rise = landY - at.y;
        double vy = MathHelper.clamp((jumped ? 0.44 : 0.4) + (land - edge) * 0.025 + Math.max(0, rise) * 0.32, 0.4, 0.66);
        double y = 0, v = vy;
        int t = 0;
        while (t < 40) {
            y += v;
            v = (v - 0.08) * 0.98;
            t++;
            if (v < 0 && y <= rise) break;
        }
        double want = land + 0.42; // (the body's back edge just in over the far edge: feet down on it)
        vaultSpeed = MathHelper.clamp(want / Math.max(4, t), 0.2, 0.66);
        leapLand = landY;
        leapEnd = ahead(at, want);
        vaultTop = at.y;
        vaultHands = null;
        p.setVelocity(dir.getOffsetX() * vaultSpeed, vy, dir.getOffsetZ() * vaultSpeed);
        p.setOnGround(false);
        set(Mode.VAULT);
        vaultRail = false;
        side = (vaultAlt = !vaultAlt) ? VAULT_LEAP : VAULT_LEAP_L;
        Fight.launched(2.2f);
        return true;
    }

    /** Where a leap comes down (its height; the point), so the landing is set right there. */
    private static double leapLand;
    private static Vec3d leapEnd;

    private static boolean sideLeap(ClientPlayerEntity p, Vec3d at) {
        Direction face = p.getHorizontalFacing();
        Vec3d look = Vec3d.fromPolar(0, p.getYaw());
        Vec3d wish = look.multiply(p.input.movementForward).add(new Vec3d(look.z, 0, -look.x).multiply(p.input.movementSideways));
        Direction keep = dir;
        for (Direction d : new Direction[] {face.rotateYClockwise(), face.rotateYCounterclockwise()}) {
            Vec3d dv = new Vec3d(d.getOffsetX(), 0, d.getOffsetZ());
            if (look.dotProduct(dv) < 0.45 && wish.dotProduct(dv) < 0.3) continue;
            dir = d;
            if (airCatch(p, at, d, p.getVelocity(), look, 1.0, HANG_H + 1.1)) return true; // the jump itself can carry you up to it
        }
        dir = keep;
        return false;
    }

    /**
     * Off something held (a chain, bars) for a ledge within a jump of it: above (a trapdoor, a roof edge,
     * the lip of a balcony), backed off a little if that's what it takes to get the hands to it, or across
     * to the side. The nearest that can really be reached wins (the way you look, or press, first). The
     * jump is a real arc into a hang on it; the climb carries on from there.
     */
    public static boolean reachLedge(ClientPlayerEntity p, Vec3d want) {
        if (mode != Mode.NONE || cooldown > 0) return false;
        Vec3d from = p.getPos();
        Direction keep = dir;
        double best = 99;
        Vec3d bestHang = null;
        Direction bestDir = null;
        double bestL = 0;
        for (Direction d : Direction.Type.HORIZONTAL) {
            Vec3d dv = new Vec3d(d.getOffsetX(), 0, d.getOffsetZ()), r = new Vec3d(-d.getOffsetZ(), 0, d.getOffsetX());
            dir = d;
            for (double back = -0.6; back <= 1.21; back += 0.3)
                for (double lat = -1.5; lat <= 1.51; lat += 0.5) {
                    Vec3d c = from.subtract(dv.multiply(back)).add(r.multiply(lat));
                    if (!empty(p, column(c.x, c.y, c.z, 1.8))) continue;
                    Double l = lip(p, c, c.y, HANG_H - 0.4, HANG_H + 1.5);
                    if (l == null) continue;
                    Vec3d hold = snap(c, l - 0.03);
                    Vec3d hang = hangAt(p, hold, l);
                    if (!empty(p, column(hang.x, hang.y, hang.z, 1.8))) continue;
                    // Nearer is better; the way you want to go (look or keys) better still; up better than across.
                    double cost = hang.distanceTo(from) - 0.6 * Math.max(0, want.dotProduct(hang.subtract(from).normalize())) - 0.3 * Math.max(0, hang.y - from.y);
                    if (cost < best) {
                        best = cost;
                        bestHang = hang;
                        bestDir = d;
                        bestL = l;
                    }
                }
        }
        if (bestHang == null) {
            dir = keep;
            return false;
        }
        dir = bestDir;
        hopHands = null;
        hopTurn = null;
        from = p.getPos();
        Parkour.from = from;
        to = bestHang;
        ledgeY = bestL;
        hopWind = 3;
        if (!planArc(p)) {
            dir = keep;
            return false;
        }
        set(Mode.HOP);
        Vec3d r = new Vec3d(-dir.getOffsetZ(), 0, dir.getOffsetX());
        double across = bestHang.subtract(p.getPos()).dotProduct(r);
        side = Math.abs(across) > 0.4 ? (across > 0 ? 1 : -1) : 0;
        p.fallDistance = 0;
        return true;
    }

    /**
     * Off the edge of a roof in a slide: the body whips round and the hands catch the edge it just went
     * over, the slide's speed going into the swing under it.
     */
    /** How far down to anything under you (up to 6). */
    private static double dropUnder(ClientPlayerEntity p) {
        for (double d = 0; d <= 6; d += 0.25)
            if (!empty(p, new Box(p.getX() - 0.25, p.getY() - d - 0.1, p.getZ() - 0.25, p.getX() + 0.25, p.getY() - d, p.getZ() + 0.25))) return d;
        return 6;
    }

    private static boolean edgeCatch(ClientPlayerEntity p, boolean fromSlide) {
        boolean ok = slideCatch(p);
        if (ok && !fromSlide) {
            side = 0;
            sneakLatch = false;
        }
        return ok;
    }

    private static boolean slideCatch(ClientPlayerEntity p) {
        Direction back = Direction.getFacing(-slideDir.x, 0, -slideDir.z);
        Direction keep = dir;
        dir = back;
        Vec3d from = p.getPos();
        for (double k = 0; k <= 2.4; k += 0.05) {
            Vec3d c = from.subtract(slideDir.multiply(k));
            Double l = lip(p, new Vec3d(c.x, slideGroundY - HANG_H, c.z), slideGroundY - HANG_H, HANG_H - 0.35, HANG_H + 0.25);
            if (l == null) continue;
            Vec3d hold = snap(new Vec3d(c.x, l - HANG_H, c.z), l - 0.03);
            Vec3d hang = hangAt(p, hold, l);
            if (!empty(p, column(hang.x, hang.y, hang.z, 1.8))) continue;
            Direction faced = Direction.getFacing(slideDir.x, 0, slideDir.z);
            Direction keepD = dir;
            dir = back;
            hopHands = handPoints(p.getWorld(), hang, back, l); // where the hands will hold: they go there
            dir = keepD;
            hopTurn = back;
            // Round the way you're already looking (a definite way round, never a flip-flop at 180).
            float lookRel = MathHelper.wrapDegrees(p.getYaw() - faced.asRotation());
            float turnSign = lookRel >= 0 ? 1 : -1;
            yawFrom = faced.asRotation();
            yawTo = yawFrom + 179.5f * turnSign;
            Parkour.from = from;
            to = hang;
            ledgeY = l;
            hopWind = 0;
            slideCatching = true;
            if (!planArc(p)) {
                slideCatching = false;
                continue;
            }
            hopTicks = Math.max(hopTicks, 9);
            set(Mode.HOP);
            dir = faced; // turning round through the flight (see hangYaw)
            side = 3; // (the animator: still down in the slide as it whips round)
            catchSwing = (float) MathHelper.clamp(slideSpeed * 6, 1.2, 3.2);
            sneakLatch = true; // still holding crouch from the slide: that's not letting go of the edge
            // The view swings round with the body to face the wall (eased, a little each frame).
            float turnView = MathHelper.wrapDegrees(back.asRotation() - p.getYaw());
            if (Math.abs(turnView) > 150 && Math.signum(turnView) != turnSign) turnView += 360 * turnSign;
            Fight.guide(turnView);
            p.fallDistance = 0;
            p.getWorld().playSound(p.getX(), p.getY(), p.getZ(), net.minecraft.sound.SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, net.minecraft.sound.SoundCategory.PLAYERS, 0.5f, 1.4f, false);
            return true;
        }
        dir = keep;
        return false;
    }

    /** How hard the body swings on under a catch made coming in fast along the wall (for the animator). */
    static float catchSwing = 2.2f;

    /** Lunging through the air for a lip at your side: it lands one-handed, a beat before the other hand. */
    private static boolean airCatching;

    private static boolean airCatch(ClientPlayerEntity p, Vec3d at, Direction d, Vec3d vel, Vec3d look, double maxAcross, double maxUp) {
        Vec3d dv = new Vec3d(d.getOffsetX(), 0, d.getOffsetZ());
        for (double dist = 0; dist <= maxAcross + 1e-6; dist += 0.1) {
            Vec3d c = at.add(dv.multiply(dist));
            if (!empty(p, column(c.x, c.y, c.z, 1.8))) return false; // something between: not that way
            if (!wall(p, c, 0.3, 1.7)) continue;
            Double l = lip(p, c, c.y, 0.9, maxUp);
            if (l == null || l > peakY + HANG_H + 1.2) return false;
            Vec3d hold = snap(c, l - 0.03);
            Vec3d hang = hangAt(p, hold, l);
            if (!empty(p, column(hang.x, hang.y, hang.z, 1.8))) return false;
            Vec3d r = new Vec3d(-d.getOffsetZ(), 0, d.getOffsetX());
            double along = vel.dotProduct(r);
            // Coming in fast along the wall, the leading hand gets there first and the body swings on under
            // it (harder the faster); coming in square, slowly, both hands take it at once.
            int s = Math.abs(along) > 0.15 ? (along > 0 ? 1 : -1) : 0;
            catchSwing = (float) MathHelper.clamp(Math.abs(along) * 7, 0.8, 3.2);
            hopHands = null;
            hopTurn = null;
            from = at;
            to = hang;
            ledgeY = l;
            hopWind = 0;
            if (!planArc(p)) return false;
            set(Mode.HOP);
            side = s;
            airCatching = true;
            p.fallDistance = 0;
            return true;
        }
        return false;
    }

    /** The side a lip was caught from (1 right, -1 left: the body swinging on that way; 0 square on). */
    private static int catchSide;

    /**
     * Caught moving along the wall: one hand has it, the body swinging on past under it, and the other
     * hand comes up onto the lip a beat later.
     */
    private static void oneHand(ClientPlayerEntity p, Vec3d vel) {
        Vec3d r = new Vec3d(-dir.getOffsetZ(), 0, dir.getOffsetX());
        double along = vel.dotProduct(r);
        if (Math.abs(along) < 0.08) return;
        int s = along > 0 ? 1 : -1;
        side = s;
        catchSide = s;
        plant = handPoints(p.getWorld(), p.getPos(), dir, ledgeY);
        lead = s > 0 ? 0 : 1;
        handFrom = plant[1 - lead].add(0, -0.6, 0).subtract(r.multiply(0.25 * s));
        handTo = plant[1 - lead];
        cyc = 3;
        cycK = 0;
        cycRate = 1 / 8f;
    }

    /** Catch the lip whose top is at l: hands on it, body hanging below. */
    private static boolean grab(ClientPlayerEntity p, Vec3d at, double l) {
        Vec3d hold = snap(at, l - 0.03);
        Vec3d hang = hangAt(p, hold, l);
        if (!empty(p, column(hang.x, hang.y, hang.z, 1.8))) return false;
        ledgeY = l;
        p.setPosition(hang);
        p.setVelocity(Vec3d.ZERO);
        p.fallDistance = 0;
        set(Mode.HANG);
        catchSide = 0;
        return true;
    }

    /** Spring up from a hang to the lip at l above. */
    private static void hop(ClientPlayerEntity p, Vec3d at, double l) {
        Vec3d hold = snap(at, l - 0.03);
        Vec3d hang = hangAt(p, hold, l);
        if (!empty(p, column(hang.x, hang.y, hang.z, 1.8))) {
            if (Rigging.trace) p.sendMessage(net.minecraft.text.Text.literal("leap up: no room to hang at the lip above"), false);
            return;
        }
        Vec3d keepFrom = from, keepTo = to;
        from = at;
        to = hang;
        // A clear way up to it (out round a sill on the way if need be), or no leap.
        if (!planArc(p)) {
            if (Rigging.trace) p.sendMessage(net.minecraft.text.Text.literal("leap up: no clear way to the lip above"), false);
            from = keepFrom;
            to = keepTo;
            return;
        }
        hopHands = handPoints(p.getWorld(), at, dir, ledgeY);
        ledgeY = l;
        hopWind = 4;
        set(Mode.HOP);
    }

    /** Leap sideways (1 right, -1 left) to the nearest lip on the same wall, up to ~2.4 blocks across. */
    private static void sideJump(ClientPlayerEntity p, Vec3d at, int side) {
        Vec3d r = new Vec3d(-dir.getOffsetZ(), 0, dir.getOffsetX()).multiply(side);
        for (double d = 0.6; d <= 2.4; d += 0.15) {
            for (double dy = 0; dy <= 1.2; dy = dy <= 0 ? -dy + 0.25 : -dy) {
                if (dy < -1.0) continue;
                Vec3d c = at.add(r.multiply(d)).add(0, dy, 0);
                if (!empty(p, column(c.x, c.y, c.z, 1.8))) continue;
                Double l = lip(p, c, c.y, HANG_H - 0.2, HANG_H + 0.2);
                if (l == null) continue;
                Vec3d hold = snap(c, l - 0.03);
                Vec3d hang = hangAt(p, hold, l);
                if (!empty(p, column(hang.x, hang.y, hang.z, 1.8))) continue;
                hopHands = handPoints(p.getWorld(), at, dir, ledgeY);
                from = at;
                to = hang;
                ledgeY = l;
                hopWind = 4;
                planArc(p);
                set(Mode.HOP);
                Parkour.side = side;
                return;
            }
        }
    }

    /** Leap backwards, turning round in the air, to a lip on the wall behind (up to ~3 blocks away). */
    /**
     * Jump pressed on the ground. Facing a lip you can get your hands to, the jump is read from what's
     * between you and it: with floor all the way you walk in to the wall and hop straight up, just as
     * high as the hands need; over a real gap you leap it, just far and high enough to arrive at the
     * lip. Anything else is an ordinary jump (false).
     */
    public static boolean preJump(ClientPlayerEntity p) {
        if (mode != Mode.NONE || cooldown > 0 || !p.isOnGround() || Move.mode == Move.Mode.RUN
            || p.getAbilities().flying || p.isTouchingWater() || p.input.movementForward < -0.3f) return false;
        Direction keep = dir;
        dir = p.getHorizontalFacing();
        try {
            Vec3d at = p.getPos();
            double feet = p.getY();
            double dist = wallDist(p, at, feet);
            if (dist < 0) return false;
            Double l = lip(p, ahead(at, dist), feet, 1.3, 3.5);
            // Low enough to jump onto, vault or climb straight up: those have their own moves.
            if (l == null || l - feet < 1.7) return false;
            double rise = l - (feet + 2.15);
            if (rise > 1.3) return false;
            boolean gap = false;
            for (double s = 0.1; s < dist; s += 0.2) {
                Vec3d c = ahead(at, s);
                if (empty(p, new Box(c.x - 0.15, feet - 1.0, c.z - 0.15, c.x + 0.15, feet - 0.01, c.z + 0.15))) {
                    gap = true;
                    break;
                }
            }
            if (!gap && dist > 0.12) {
                stepIn = 1;
                stepRise = rise;
                stepDir = dir;
                return true;
            }
            leap(p, dist, rise);
            return true;
        } finally {
            dir = keep;
        }
    }

    /** How far you can go straight ahead before touching what's in front (up to head-and-reach height). */
    private static double wallDist(ClientPlayerEntity p, Vec3d at, double feet) {
        for (double s = 0; s <= 1.8; s += 0.04) {
            Vec3d c = ahead(at, s);
            if (!empty(p, column(c.x, feet + 0.1, c.z, 2.3))) return s;
        }
        return -1;
    }

    /** Off the ground towards the lip: just high enough for the hands and just far enough to arrive. */
    private static void leap(ClientPlayerEntity p, double dist, double rise) {
        double g = KataCore.GRAVITY;
        double h = Math.max(0.15, rise + 0.12);
        double vy = Math.sqrt(2 * g * h) * 1.05 + 0.01;
        double apex = vy / g;
        double vx = dist <= 0.05 ? 0.02 : Math.min(0.5, (dist + 0.05) / Math.max(2, apex * 0.9));
        p.setVelocity(dir.getOffsetX() * vx, vy, dir.getOffsetZ() * vx);
        if (intent == Intent.NONE) intent = Intent.GRAB;
        intentAge = 0;
    }

    /** Walking in to the wall under a lip, then the hop up to it. */
    private static boolean stepIn(ClientPlayerEntity p) {
        Direction keep = dir;
        dir = stepDir;
        try {
            if (!p.isOnGround() || p.input.movementForward < -0.3f || ++stepIn > 40) {
                stepIn = 0;
                return false;
            }
            double dist = wallDist(p, p.getPos(), p.getY());
            if (dist < 0) {
                stepIn = 0;
                return false;
            }
            if (dist <= 0.08) {
                stepIn = 0;
                leap(p, dist, stepRise);
                return false; // Minecraft carries out the hop
            }
            double sp = Math.min(0.2, dist);
            Vec3d v = p.getVelocity();
            p.setVelocity(dir.getOffsetX() * sp, v.y, dir.getOffsetZ() * sp);
            return false; // walked by Minecraft (so the legs walk too)
        } finally {
            dir = keep;
        }
    }

    /**
     * Through the air you keep your momentum: real air drag (it grows with the square of the speed) in
     * place of Minecraft's heavy air brake, and your legs can only steer you a little, up to about a
     * running speed. A fast flight you stop, a leap, a launch: the speed carries until something
     * stops it.
     */
    private static boolean air(ClientPlayerEntity p) {
        if (p.isOnGround() || p.getAbilities().flying || p.isFallFlying() || p.isTouchingWater() || p.isInLava()
            || p.isClimbing() || p.hasVehicle() || p.isSpectator()
            || p.hasStatusEffect(net.minecraft.entity.effect.StatusEffects.LEVITATION)
            || p.hasStatusEffect(net.minecraft.entity.effect.StatusEffects.SLOW_FALLING)) return false;
        Vec3d v = p.getVelocity();
        double f = p.input.movementForward, s = p.input.movementSideways;
        double len = Math.sqrt(f * f + s * s);
        if (len > 1e-3) {
            if (len > 1) {
                f /= len;
                s /= len;
            }
            double yaw = Math.toRadians(p.getYaw());
            double sin = Math.sin(yaw), cos = Math.cos(yaw);
            double wx = s * cos - f * sin, wz = f * cos + s * sin;
            double wl = Math.sqrt(wx * wx + wz * wz);
            double accel = (p.isSprinting() ? 0.026 : 0.02) * Math.min(1, wl);
            double cap = p.isSprinting() ? 0.36 : 0.22;
            wx /= wl;
            wz /= wl;
            double along = v.x * wx + v.z * wz;
            double add = MathHelper.clamp(cap - along, 0, accel);
            v = v.add(wx * add, 0, wz * add);
        }
        double hs = v.horizontalLength();
        double keepShare = Math.max(0, 1 - 0.0032 * hs) * 0.995;
        v = new Vec3d(v.x * keepShare, v.y, v.z * keepShare);
        p.setVelocity(v);
        p.move(MovementType.SELF, v);
        Vec3d a = p.getVelocity();
        p.setVelocity(a.x, (a.y - p.getFinalGravity()) * 0.98, a.z);
        return true;
    }

    /**
     * The catch reflex: falling past a lip (a real fall, not stepping off the edge you were on), the
     * hands go for it, whichever side of you it's on, facing first. Too fast and the grip can't take
     * it; holding crouch means letting yourself drop.
     */
    private static boolean reflex(ClientPlayerEntity p, boolean sneak, boolean limp) {
        return reflex(p, sneak, limp, false);
    }

    private static boolean reflex(ClientPlayerEntity p, boolean sneak, boolean limp, boolean reaching) {
        double vy = p.getVelocity().y;
        double fallen = peakY - p.getY();
        boolean fall = !sneak && (limp || fallen >= 2.5) && vy <= -0.35 && vy >= -1.1 && cooldown == 0;
        // Jump held through the air, at the top of it or coming down: the hands go for a lip at your side
        // too, the one you're looking towards.
        boolean reach = !limp && reaching && !sneak && cooldown == 0 && vy >= -1.1;
        if (!fall && !reach) return false;
        Direction keep = dir;
        Direction face = p.getHorizontalFacing();
        Vec3d at = p.getPos();
        Vec3d vel = p.getVelocity();
        Vec3d look = Vec3d.fromPolar(0, p.getYaw());
        // Where the keys are taking you (pressed up against it counts as going for it).
        Vec3d wish = look.multiply(p.input.movementForward).add(new Vec3d(look.z, 0, -look.x).multiply(p.input.movementSideways));
        for (Direction d : new Direction[] {face, face.rotateYClockwise(), face.rotateYCounterclockwise(), face.getOpposite()}) {
            dir = d;
            Vec3d dv = new Vec3d(d.getOffsetX(), 0, d.getOffsetZ());
            boolean wanted = look.dotProduct(dv) > 0.25 || wish.dotProduct(dv) > 0.3;
            if (!fall && !wanted) continue;
            if (reach && wanted) {
                // Low enough to get onto: up onto it from the side, turning into it. (Beside you, only
                // a low one: anything higher you catch first, and climb from the hang.)
                Double top = wall(p, at, 0.1, 1.2) ? ledge(p, at, at.y, -0.3, d == face ? 1.4 : 0.6) : null;
                if (top != null) {
                    int fromSide = d == face ? 0 : d == face.rotateYClockwise() ? 1 : -1;
                    if (startPath(p, Mode.MANTLE, top)) {
                        side = fromSide;
                        return true;
                    }
                }
                // A lip at your side, up to a long arm and a lunge away: the body goes for it (a quick arc in
                // to it), one hand gets it first and the body swings on under it.
                if (d != face && airCatch(p, at, d, vel, look, 0.7, HANG_H + 0.5)) return true; // in the air: only what an arm can really reach
                if (vy > 0.12) continue; // a lip: only once the jump has topped out
            }
            if (!wall(p, at, 0.3, 1.7)) continue;
            Double l = lip(p, at, at.y, 1.3, 2.3);
            if (l == null || (!limp && l > peakY + 0.5)) continue; // not one you've just come off
            if (limp) {
                // Limp: the hands catch it, the body hangs from them; no grip taken yet.
                Ragdoll r = Ragdoll.of(p);
                Vec3d hold = snap(at, l - 0.03);
                Vec3d hang = hangAt(p, hold, l);
                if (r == null || !empty(p, column(hang.x, hang.y, hang.z, 1.8))) continue;
                Vec3d[] hands = handPoints(p.getWorld(), hang, d, l);
                if (!holdable(p.getWorld(), hands[0]) || !holdable(p.getWorld(), hands[1]) || hands[0].squaredDistanceTo(hands[1]) < 0.09) continue;
                r.pin(hands[0], hands[1]);
                ledgeY = l;
                limpHang = hang;
                return true;
            }
            if (grab(p, at, l)) {
                oneHand(p, vel);
                return true;
            }
        }
        dir = keep;
        return false;
    }

    /** Knocked off your feet by a hit (a full heavy, a big kick, a caught kick thrown back): limp, flying. */
    private static boolean combatDown;

    /** Was the fall that's starting a fight's knockdown? (Asked once, as the body goes limp.) */
    static boolean takeCombatDown() {
        boolean c = combatDown;
        combatDown = false;
        return c;
    }

    public static void knockdown(ClientPlayerEntity p, Vec3d v) {
        if (p.getAbilities().flying || p.isSpectator() || p.hasVehicle()) return;
        if (mode == Mode.RAGDOLL && Ragdoll.of(p) != null) {
            // Already down: knocked flying again (thrown out of a drag: the limp body goes with it).
            Ragdoll r = Ragdoll.of(p);
            r.impulse(v);
            stoodUp = false;
            limpHang = null;
            combatFlight = 40; // a new flight (a throw out of a hold): a wall can stop it
            knockVel = v;
            lastPel = null;
            return;
        }
        airVel = v;
        p.setVelocity(v);
        combatDown = true; // a fight's knockdown: up again quickly
        combatFlight = 40; // and a wall in the way stops you dead against it
        knockVel = v;
        lastPel = null;
        pelSpeed = 0;
        landRough = 1;
        stoodUp = false;
        stepIn = 0;
        p.setSprinting(false);
        set(Mode.RAGDOLL);
    }

    // ---- stuck against a wall you were knocked into ----

    private static int combatFlight, splatEnd, embedT;

    /** Slammed into the ground by a hold: stuck in it once the body hits it. */
    static void embed() {
        embedT = 30;
    }
    // The run slide: which way, how fast (blocks a tick), and ticks off the ground.
    private static boolean sneakLatch, slideCatching;
    /** A leap's swing out from the wall at its middle (blocks), and which way is out. */
    private static double hopOut;
    private static Vec3d hopAway = Vec3d.ZERO;
    private static Vec3d slideDir = Vec3d.ZERO;
    private static double slideSpeed, slideGroundY;
    private static int slideAir;
    private static Vec3d lastPel, pelDir = Vec3d.ZERO;
    private static double pelSpeed;
    private static Direction splatDir = Direction.NORTH;
    private static final int SPLAT_TICKS = 30, SPLAT_MAX = 60;

    /** Stuck stunned against a wall (no strikes, no guard, no moving off it). */
    public static boolean splatted() {
        return mode == Mode.SPLAT;
    }

    /** The way the wall is from someone stuck to it (theirs as they sent it; yours as it is). */
    static Direction splatWall(PlayerEntity p) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null && p.getId() == mc.player.getId()) return splatDir;
        return Direction.fromHorizontal(Math.max(0, view(p).side()));
    }

    private static void splat(ClientPlayerEntity p, Vec3d v) {
        splatDir = Direction.getFacing(v.x, 0, v.z);
        combatFlight = 0;
        // The limp body stays stuck to the wall exactly as it hit it (the force of it in how it landed),
        // sliding slowly down it, then drops off it and gets up as from any knockdown.
        Ragdoll r = Ragdoll.of(p);
        if (r != null) r.stick(SPLAT_TICKS / 20f, new Vec3d(v.x, 0, v.z).normalize().multiply(0.2)); // dented into it
        p.setVelocity(Vec3d.ZERO);
        p.fallDistance = 0;
        Afterimages.stun(p.getId());
        ImpactFrames.jolt(0, 6, 0.8f);
        double hs = v.horizontalLength();
        if (ClientPlayNetworking.canSend(KataNet.Act.ID))
            ClientPlayNetworking.send(new KataNet.Act(KataNet.IMPACT, (int) Math.min(127, Math.round(hs * 20))));
    }

    /** Where a leap from `from` to `to` is at k (0..1): off fast, easing into the catch, lifted by lift. */
    private static Vec3d arc(float k, double lift) {
        if (slideCatching) {
            // Off a roof edge in a slide: down past the edge first, then swung in under it to the hang (the
            // body never goes through the roof it just left).
            float down = ease(Math.min(1, k / 0.6f)), in = ease(MathHelper.clamp((k - 0.3f) / 0.7f, 0, 1));
            return new Vec3d(MathHelper.lerp(in, from.x, to.x), MathHelper.lerp(down, from.y, to.y), MathHelper.lerp(in, from.z, to.z));
        }
        // (A lunge at a ledge beside you arrives at speed, not eased to a stop: the swing on under the hand
        // is that speed carrying on, from the very moment it closes.)
        float u = airCatching ? k * (0.6f + 0.4f * k) : 1 - (1 - k) * (1 - k);
        double up = lift * MathHelper.sin(MathHelper.PI * k);
        // Swung out from the wall on the way (round something standing out of it), back in to the hold.
        double out = hopOut * MathHelper.sin(MathHelper.PI * k);
        return new Vec3d(MathHelper.lerp(u, from.x, to.x) + hopAway.x * out, MathHelper.lerp(u, from.y, to.y) + up, MathHelper.lerp(u, from.z, to.z) + hopAway.z * out);
    }

    /**
     * Fit the leap to the gap: as low an arc as gets the whole body through clear air (checked all the
     * way along), and a flight time that grows with the distance. False if no arc is clear.
     */
    private static boolean planArc(ClientPlayerEntity p) {
        double across = Math.hypot(to.x - from.x, to.z - from.z);
        hopTicks = MathHelper.clamp((int) Math.round(5 + across * 2.2), HOP_TICKS, 14);
        double base = Math.min(0.5, across * 0.25);
        hopAway = new Vec3d(-dir.getOffsetX(), 0, -dir.getOffsetZ());
        for (double outB : slideCatching ? new double[] {0} : new double[] {0, 0.35, 0.7})
            for (double extra : new double[] {0, 0.25, 0.5, 0.8, 1.1}) {
                hopOut = outB;
                boolean clear = true;
                for (int i = 1; i < 16 && clear; i++) {
                    Vec3d c = arc(i / 16f, base + extra);
                    // A touch slimmer than the body: grazing an edge is fine, going through a block isn't.
                    clear = empty(p, new Box(c.x - 0.25, c.y + 0.05, c.z - 0.25, c.x + 0.25, c.y + 1.75, c.z + 0.25));
                }
                if (clear) {
                    hopLift = base + extra;
                    return true;
                }
            }
        hopLift = base;
        hopOut = 0;
        return false;
    }

    private static boolean backJump(ClientPlayerEntity p, Vec3d at) {
        Direction keep = dir, back = dir.getOpposite();
        Vec3d b = new Vec3d(back.getOffsetX(), 0, back.getOffsetZ());
        dir = back;
        try {
            Vec3d fbHang = null;
            double fbLip = 0;
            for (double d = 0.6; d <= 4.2; d += 0.12) {
                for (double dy = 0; dy <= 1.5; dy = dy <= 0 ? -dy + 0.25 : -dy) {
                    Vec3d c = at.add(b.multiply(d)).add(0, dy, 0);
                    if (!empty(p, column(c.x, c.y, c.z, 1.8))) continue;
                    Double l = lip(p, c, c.y, HANG_H - 0.2, HANG_H + 0.2);
                    if (l == null) continue;
                    Vec3d hold = snap(c, l - 0.03);
                    Vec3d hang = hangAt(p, hold, l);
                    if (!empty(p, column(hang.x, hang.y, hang.z, 1.8))) continue;
                    from = at;
                    to = hang;
                    if (!planArc(p)) {
                        // Nothing clear to fly through to this one: remember it, try further on.
                        if (fbHang == null) {
                            fbHang = hang;
                            fbLip = l;
                        }
                        continue;
                    }
                    return backLeap(p, at, keep, back, hang, l);
                }
            }
            // No perfectly clear arc anywhere: go for the nearest lip all the same (a leap that hits
            // something carries on as a free flight and still catches it).
            if (fbHang != null) {
                from = at;
                to = fbHang;
                planArc(p);
                return backLeap(p, at, keep, back, fbHang, fbLip);
            }
            return false;
        } finally {
            if (mode != Mode.HOP) dir = keep;
        }
    }

    private static boolean backLeap(ClientPlayerEntity p, Vec3d at, Direction keep, Direction back, Vec3d hang, double l) {
        dir = keep;
        hopHands = handPoints(p.getWorld(), at, keep, ledgeY);
        hopTurn = back;
        yawFrom = keep.asRotation();
        yawTo = back.asRotation();
        from = at;
        to = hang;
        ledgeY = l;
        hopWind = 4;
        set(Mode.HOP);
        return true;
    }

    private static void kickOff(ClientPlayerEntity p) {
        set(Mode.NONE);
        cooldown = 8;
        intent = Intent.NONE;
        p.setVelocity(-dir.getOffsetX() * 0.38, 0.42, -dir.getOffsetZ() * 0.38);
    }

    /** On a wall the keys are the wall's: W climbs (towards it), S is away, A/D along it; the camera doesn't matter. */
    private static boolean toward(ClientPlayerEntity p) {
        return wallForward(p) > 0.5f;
    }

    private static boolean away(ClientPlayerEntity p) {
        return wallForward(p) < -0.5f;
    }

    /**
     * Forward/back as the wall sees it. Normally that's just W and S, whatever the camera does; but
     * turned right round to look behind you (at a ledge there, say), W means "that way": away from the
     * wall.
     */
    private static float wallForward(ClientPlayerEntity p) {
        float f = p.input.movementForward;
        return lookingBack(p) ? -f : f;
    }

    private static boolean lookingBack(ClientPlayerEntity p) {
        return Math.abs(MathHelper.wrapDegrees(p.getYaw() - dir.asRotation())) > 110;
    }

    /**
     * At the top of a ladder (facing the wall it's on): hands up onto the edge and pulled up over it onto
     * the top (a step over if it's low). False if there's no top to get onto here.
     */
    static boolean ladderTop(ClientPlayerEntity p, Direction face) {
        if (mode != Mode.NONE || cooldown > 0) return false;
        Direction keep = dir;
        dir = face;
        Vec3d at = p.getPos();
        Double top = ledge(p, at, at.y, 0.25, 1.7);
        if (top != null && startPath(p, top - at.y > 1.05 ? Mode.PULL : Mode.MANTLE, top)) return true;
        dir = keep;
        return false;
    }

    /** Where the marker goes: the lip you're holding, or the nearest one in front you could catch. */
    private static void updateMarker(ClientPlayerEntity p, boolean ground) {
        if (mode == Mode.HANG) {
            setMarker(p.getPos(), ledgeY, true, dir);
            return;
        }
        if (mode != Mode.NONE && mode != Mode.RUNUP) {
            marker = null;
            return;
        }
        Direction keep = dir;
        dir = p.getHorizontalFacing();
        Vec3d at = p.getPos();
        try {
            for (double k = 0; k <= 0.9; k += 0.45) {
                Vec3d probe = ahead(at, k);
                if (k > 0 && !empty(p, column(probe.x, at.y, probe.z, 1.8))) break;
                if (!wall(p, probe, 0.3, 2.6)) continue;
                // Hanging reach now (in the air), or with a jump (or a run-up) from the ground.
                Double now = !ground && k == 0 ? lip(p, probe, at.y, 1.3, 2.3) : null;
                Double reach = now != null ? now : lip(p, probe, at.y, 1.3, ground ? (Move.mode == Move.Mode.RUN ? 4.4 : 3.3) : 2.3);
                if (reach != null) {
                    setMarker(probe, reach, now != null, dir);
                    markerDist = k;
                    return;
                }
                break;
            }
            marker = null;
        } finally {
            dir = keep;
        }
    }

    private static void setMarker(Vec3d at, double y, boolean ready, Direction d) {
        Direction keep = dir;
        dir = d;
        Vec3d c = snap(at, y - 0.03);
        dir = keep;
        marker = new Vec3d(c.x + d.getOffsetX() * 0.31, y, c.z + d.getOffsetZ() * 0.31);
        markerHands = handPoints(MinecraftClient.getInstance().world, c, d, y);
        markerDir = d;
        markerReady = ready;
    }

    private static void drop(ClientPlayerEntity p, double push) {
        set(Mode.NONE);
        cooldown = 5;
        intent = Intent.NONE;
        p.setVelocity(-dir.getOffsetX() * push, 0, -dir.getOffsetZ() * push);
    }

    /** Up beside the wall to top, then over onto it. false if there isn't room. */
    /**
     * If what you're climbing is less than about half a block deep with open air beyond it, where to
     * go to clear it (just past it, at the top's height: you drop down the far side from there).
     */
    private static Vec3d overThin(ClientPlayerEntity p, Vec3d up, double top) {
        // Feel along the top from the body: where it starts (a wall stands back in its block, off the face
        // under it) and where it ends. Thin (a wall, a fence, a rail, a coping): over it, not stood on.
        double front = -1, back = -1;
        for (double s = 0.2; s <= 1.6; s += 0.04) {
            Vec3d c = ahead(up, s);
            boolean solid = !empty(p, new Box(c.x - 0.05, top - 0.1, c.z - 0.05, c.x + 0.05, top - 0.01, c.z + 0.05));
            if (solid && front < 0) front = s;
            else if (!solid && front >= 0) {
                back = s;
                break;
            }
        }
        if (front < 0 || back < 0 || back - front > 0.7) return null;
        Vec3d beyond = ahead(up, back + 0.34), mid = ahead(up, (front + back) / 2);
        // Room to come over it and stand up past it.
        if (!empty(p, column(beyond.x, top + 0.02, beyond.z, 1.8)) || !empty(p, column(mid.x, top + 0.02, mid.z, 1.8))) return null;
        // The floor behind it, where the foot steps down: the gap between the wall and the floor is seen
        // and stepped down into, not jumped off from the top.
        overFloor = Double.NaN;
        for (double y = top; y >= top - 2.6; y -= 1 / 16.0) {
            if (!empty(p, column(beyond.x, y - 1 / 16.0, beyond.z, 1 / 16.0))) {
                if (empty(p, column(beyond.x, y, beyond.z, 1.8))) overFloor = y;
                break;
            }
        }
        return new Vec3d(beyond.x, top + 0.02, beyond.z);
    }

    /** The way over a thin top (k 0..1): up to it, across over it (seated on it a moment), down to the floor. */
    private static Vec3d overPath(float k) {
        double topY = to.y, floor = Double.isNaN(overFloor) ? topY : overFloor;
        if (k < 0.42f) {
            float u = ease(k / 0.42f);
            return new Vec3d(from.x, MathHelper.lerp(u, from.y, topY + 0.04), from.z);
        }
        if (k < 0.76f) {
            float u = ease((k - 0.42f) / 0.34f);
            return new Vec3d(MathHelper.lerp(u, from.x, to.x), topY + 0.04 + 0.08 * MathHelper.sin(MathHelper.PI * u), MathHelper.lerp(u, from.z, to.z));
        }
        float u = (k - 0.76f) / 0.24f;
        u = u * u * (3 - 2 * u); // the foot finds the floor, the weight follows it down
        return new Vec3d(to.x, MathHelper.lerp(u, topY + 0.04, floor), to.z);
    }

    private static boolean startPath(ClientPlayerEntity p, Mode m, double top) {
        Vec3d at = p.getPos();
        Vec3d up = new Vec3d(at.x, top + 0.01, at.z);
        Vec3d end = ahead(up, 0.8);
        if (!empty(p, column(at.x, at.y, at.z, top + 1.8 - at.y))) return false;
        // A thin top (a rail, a fence, a wall's coping): over it and down onto the floor behind, not stood on.
        Vec3d over = overThin(p, up, top);
        if (over != null) end = over;
        else {
            end = standOn(p, up, top);
            if (end == null) return false;
        }
        from = at;
        to = end;
        ledgeY = top;
        // The hands on what's really there (a wall's own top, on its middle line).
        Vec3d[] rh = over != null ? railHands(p.getWorld(), at, dir, top) : null;
        pullHands = lowered(p.getWorld(), rh != null ? rh : handPoints(p.getWorld(), snap(at, top - 0.03), dir, top));
        double drop = over != null ? dropAt(p.getWorld(), at, dir, top) : 0;
        p.setVelocity(Vec3d.ZERO);
        p.fallDistance = 0;
        set(m);
        if (over != null) {
            pullOver = true;
            overDropV = drop;
            side = OVER;
            if (Rigging.trace) p.sendMessage(net.minecraft.text.Text.literal(String.format(java.util.Locale.ROOT, "climb over: floor %s below the top",
                Double.isNaN(overFloor) ? "none (a drop)" : String.format(java.util.Locale.ROOT, "%.2f", top - overFloor))), false);
        }
        return true;
    }

    /**
     * Where the pull-up ends, on top: just in over the edge if there's room to stand; on a stepped top (a
     * roof of stairs, a ledge with a step up behind it) nearer the edge, or up onto the next step.
     * null if nowhere up there takes a standing body.
     */
    private static Vec3d standOn(ClientPlayerEntity p, Vec3d up, double top) {
        for (double d : new double[] {0.8, 0.55, 1.05}) {
            Vec3d e = ahead(up, d);
            for (double rise = 0; rise <= 1.05 + 1e-6; rise += 1 / 16.0) {
                Vec3d at = e.add(0, rise, 0);
                if (!empty(p, column(at.x, at.y, at.z, 1.8))) continue;
                if (empty(p, column(at.x, at.y - 0.1, at.z, 0.1))) break; // nothing under it: not this way
                // The way up to a higher step is clear (nothing over the edge in between).
                if (rise > 0.05 && !empty(p, column(up.x + (at.x - up.x) * 0.5, top + 0.05, up.z + (at.z - up.z) * 0.5, rise + 1.7))) break;
                return at;
            }
        }
        return null;
    }

    // ---- flow: parkour moves linked one into the next without a stop build speed ----

    private static int flow;
    private static long flowAt;

    /** A move begun (a vault, a leap, a slide, a climb): linked to the last within a breath, the chain grows. */
    private static void flowNote() {
        long now = System.nanoTime();
        flow = now - flowAt < 1_800_000_000L ? flow + 1 : 1;
        flowAt = now;
        if (flow >= 3) Hud.pop("FLOW " + flow, flow >= 8 ? 0xFFFF5A4A : flow >= 5 ? 0xFFFFC54A : 0xFFFFFFFF);
    }

    /** The chain's hold on your speed now (0 none .. 3): it fades if you stop linking moves. */
    static int flowLevel() {
        if (System.nanoTime() - flowAt > 2_500_000_000L) flow = 0;
        return flow >= 3 ? Math.min(3, flow - 2) : 0;
    }

    private static void set(Mode m) {
        if (m != mode && (m == Mode.VAULT || m == Mode.SLIDE || m == Mode.PULL || m == Mode.MANTLE || m == Mode.HOP || m == Mode.RUNUP)) flowNote();
        if (Rigging.trace && m != mode) {
            var me = MinecraftClient.getInstance().player;
            if (me != null) me.sendMessage(net.minecraft.text.Text.literal("parkour: " + mode + " -> " + m + (slideCatching ? " (slide catch)" : "")), false);
        }
        if (m != Mode.HOP) hopTurn = null;
        if (m != Mode.HOP && m != Mode.HANG) airCatching = false;
        if (m != Mode.HOP) slideCatching = false;
        vaultRail = false;
        pullOver = false; // (startPath sets it again for a climb over)
        if (m == Mode.RAGDOLL && mode != Mode.RAGDOLL) {
            ragOff = Double.NaN;
            limpHang = null;
        }
        mode = m;
        cyc = 0;
        plant = null;
        ticks = 0;
        side = 0;
        catchSide = 0;
        started = System.nanoTime();
    }

    private static int beatTicks;

    /** Say what we're doing again next tick (Rigging just told everyone it let go, over what this had said). */
    static void resend() {
        sentMode = null;
    }

    private static void syncOut() {
        // Down or hanging: say so again every second, so everyone watching stays in step (a lost packet,
        // someone who just came into view).
        boolean beat = (mode == Mode.RAGDOLL || mode == Mode.HANG || (mode == Mode.LAND && (side & SPIDER_HOLD) != 0)) && ++beatTicks >= 20;
        if (beat) {
            beatTicks = 0;
            if (ClientPlayNetworking.canSend(KataNet.Act.ID)) ClientPlayNetworking.send(new KataNet.Act(mode.ordinal(), side));
        }
        if (mode == sentMode && side == sentSide) return;
        sentMode = mode;
        sentSide = side;
        if (ClientPlayNetworking.canSend(KataNet.Act.ID)) ClientPlayNetworking.send(new KataNet.Act(mode.ordinal(), side));
    }

    // ---- during Minecraft's own movement step: true = parkour moved you this tick ----

    public static boolean travel(ClientPlayerEntity p) {
        if (mode == Mode.NONE) {
            if (stepIn > 0) return stepIn(p);
            return air(p);
        }
        switch (mode) {
            case HANG -> {
                p.setVelocity(Vec3d.ZERO);
                p.fallDistance = 0;
                // Shuffle along the lip, hand over hand (left is +sideways), if it carries on that way.
                float s = p.input.movementSideways;
                int want = s > 0.1f ? -1 : s < -0.1f ? 1 : 0;
                Vec3d at = p.getPos();
                if (plant == null) plant = handPoints(p.getWorld(), at, dir, ledgeY);
                if (cyc == 3) {
                    cycK += cycRate;
                    if (cycK >= 1) cyc = 0;
                    return true;
                }
                // Sprint held (with breath to spare): a quick shuffle, longer reaches at a faster beat,
                // costing a little stamina for each reach.
                boolean quick = want != 0 && Move.sprintHeld(MinecraftClient.getInstance()) && !Move.winded();
                if (cyc == 0 && want != 0) {
                    Vec3d r = new Vec3d(-dir.getOffsetZ(), 0, dir.getOffsetX()).multiply(want);
                    Vec3d next = null;
                    for (double d = quick ? STEP * 1.4 : STEP; d > 0.05; d -= 0.1) {
                        Vec3d n = at.add(r.multiply(d));
                        if (empty(p, column(n.x, n.y, n.z, 1.8)) && shuffleHeld(p, n)) {
                            next = n;
                            break;
                        }
                    }
                    if (next != null) {
                        cycSide = want;
                        lead = want > 0 ? 0 : 1;
                        cycFrom = at;
                        cycTo = next;
                        handFrom = plant[lead];
                        handTo = handPoints(p.getWorld(), next, dir, ledgeY)[lead];
                        cyc = 1;
                        cycK = 0;
                        hurry = false;
                        cycQuick = quick;
                        if (quick && !p.isCreative()) Move.spend(QUICK_SHUFFLE_COST);
                    } else if (corner(p, want)) return true;
                }
                side = cyc != 0 ? cycSide : 0;
                if (cyc != 0) {
                    if (want != cycSide) hurry = true;
                    cycRate = (cyc == 1 ? 1 / REACH : 1 / FOLLOW) * (hurry ? HURRY : 1) * (cycQuick ? 1.4f : 1);
                    cycK += cycRate;
                    phase += 0.4f;
                    if (cyc == 1 && cycK >= 1) {
                        // Lead hand planted: now the body comes across and the other hand follows it in.
                        plant[lead] = handTo;
                        int trail = 1 - lead;
                        handFrom = plant[trail];
                        handTo = handPoints(p.getWorld(), cycTo, dir, ledgeY)[trail];
                        cyc = 2;
                        cycK = 0;
                    } else if (cyc == 2) {
                        Vec3d target = cycFrom.lerp(cycTo, ease(Math.min(1, cycK)));
                        p.move(MovementType.SELF, target.subtract(at));
                        if (cycK >= 1) {
                            plant[1 - lead] = handTo;
                            cyc = 0;
                        }
                    }
                }
                return true;
            }
            case RUNUP -> {
                // Steps up the wall, strong at first and easing off (no dead stop), catching any lip in reach.
                ticks++;
                double vy = Math.max(0, 0.4 * (1 - Math.pow(ticks / (double) RUNUP_TICKS, 1.6)));
                p.setVelocity(Vec3d.ZERO);
                p.fallDistance = 0;
                phase += 0.75f;
                Vec3d at = p.getPos();
                if (intent != Intent.NONE || MinecraftClient.getInstance().options.jumpKey.isPressed()) {
                    Double l = lip(p, at, at.y, 1.3, 2.3);
                    if (l != null) {
                        boolean climb = intent == Intent.CLIMB;
                        if (grab(p, at, l) && climb) {
                            intent = Intent.NONE;
                            startPath(p, Mode.PULL, ledgeY);
                        }
                        return true;
                    }
                }
                if (vy <= 0.01 || ticks > RUNUP_TICKS || !wall(p, at, 0.2, 1.6) || !empty(p, column(at.x, at.y + vy, at.z, 1.8))) {
                    set(Mode.NONE);
                    // Run out of steps with the wall still there: catch it in a cling (jump out, dash up,
                    // wall to wall from there); otherwise ease off it.
                    if (wall(p, at, 0.2, 1.6)) Fight.clingFromRunUp(p, new Vec3d(-dir.getOffsetX(), 0, -dir.getOffsetZ()));
                    else p.setVelocity(-dir.getOffsetX() * 0.04, 0.05, -dir.getOffsetZ() * 0.04);
                    return true;
                }
                p.move(MovementType.SELF, new Vec3d(0, vy, 0));
                return true;
            }
            case SLIDE -> {
                // On the hip, the run's speed carried on: a touch of steering, friction bleeding it off (less
                // downhill, gone against a wall).
                Vec3d look = Vec3d.fromPolar(0, p.getYaw());
                if (look.dotProduct(slideDir) > 0) slideDir = slideDir.lerp(look, 0.035).normalize();
                slideSpeed *= p.isOnGround() ? (ticks < 10 ? 0.976 : 0.952) : 0.985; // (it holds its speed a while, then bleeds it)
                double vy = p.isOnGround() ? -0.08 : (p.getVelocity().y - 0.08) * 0.98;
                Vec3d v = new Vec3d(slideDir.x * slideSpeed, vy, slideDir.z * slideSpeed);
                double y0 = p.getY();
                p.move(MovementType.SELF, v);
                if (p.getY() < y0 - 0.05 && p.isOnGround()) slideSpeed = Math.min(0.9, slideSpeed * 1.03); // down a slope: it keeps going
                if (p.horizontalCollision) slideSpeed *= 0.3;
                p.setVelocity(slideDir.x * slideSpeed, p.isOnGround() ? 0 : vy, slideDir.z * slideSpeed);
                p.setSprinting(false);
                p.fallDistance = 0;
                return true;
            }
            case SPLAT -> {
                // Held against it, sliding slowly down it to the ground.
                Vec3d v = new Vec3d(splatDir.getOffsetX() * 0.02, p.isOnGround() ? 0 : -0.035, splatDir.getOffsetZ() * 0.02);
                p.setVelocity(v);
                p.move(MovementType.SELF, v);
                p.setVelocity(Vec3d.ZERO);
                p.fallDistance = 0;
                return true;
            }
            case FACEPLANT -> {
                p.setVelocity(0, Math.min(0, p.getVelocity().y), 0);
                return false;
            }
            case RAGDOLL -> {
                // You are the body: no walking; you go where it goes, up, down and across, so the camera
                // rides the whole fall and the impact with it instead of landing before it.
                Ragdoll r = Ragdoll.of(p);
                // Any sideways speed here came from outside (we hold it at zero): a hit while you're down.
                // It goes into the body, which goes flying again.
                Vec3d hitV = p.getVelocity();
                // (Dragged: that's the server pulling you along to the hand that holds you, not a hit; the
                // body hangs from the hand already, and kicking it every tick would spin it.)
                if (r != null && hitV.horizontalLengthSquared() > 0.02 && !Grip.dragged()) {
                    r.impulse(new Vec3d(hitV.x, Math.max(hitV.y, 0) + 0.1, hitV.z));
                    stoodUp = false;
                    limpHang = null;
                }
                p.setSprinting(false);
                if (r != null && !r.resting()) {
                    Vec3d pel = r.pelvis();
                    double dx = MathHelper.clamp(pel.x - p.getX(), -2.5, 2.5);
                    double dz = MathHelper.clamp(pel.z - p.getZ(), -2.5, 2.5);
                    // Feet a hip's height under the pelvis (the ground stops them when it's lying down).
                    // Eased in from wherever they were when it went limp, so the camera never jerks.
                    if (Double.isNaN(ragOff)) ragOff = p.getY() - pel.y;
                    ragOff += (-0.70 - ragOff) * 0.15;
                    double dy = MathHelper.clamp(pel.y + ragOff - p.getY(), -3.0, 0.3);
                    p.setVelocity(0, dy, 0);
                    p.move(MovementType.SELF, new Vec3d(dx, dy, dz));
                    return true;
                }
                double vy = p.isOnGround() ? 0 : (p.getVelocity().y - KataCore.GRAVITY) * 0.98;
                p.setVelocity(0, vy, 0);
                p.move(MovementType.SELF, new Vec3d(0, vy, 0));
                return true;
            }
            case CORNER -> {
                ticks++;
                float k = ease((ticks / (float) CORNER_TICKS - 0.15f) / 0.8f); // after the leading hand has reached
                // Two legs round the outside of the corner (a straight line would cut through the block).
                Vec3d target = k < 0.5f ? from.lerp(cornerMid, k * 2) : cornerMid.lerp(to, (k - 0.5f) * 2);
                p.setVelocity(Vec3d.ZERO);
                p.fallDistance = 0;
                p.move(MovementType.SELF, target.subtract(p.getPos()));
                if (ticks >= CORNER_TICKS) {
                    p.setPosition(to);
                    dir = cornerTo;
                    set(Mode.HANG);
                    ticks = 3;
                }
                return true;
            }
            case VAULT -> {
                if (side == VAULT_FLIP && !railDone) {
                    // The flip over a long box: a step up onto its near edge (the feet just onto its top), then
                    // over the rest close above it turning over, and down off the far end onto the floor: on its
                    // path, smooth, never thrown up into the air.
                    Vec3d f = new Vec3d(dir.getOffsetX(), 0, dir.getOffsetZ());
                    double end = flipFar + 0.85, up = 0.32;
                    double sNow = Math.min(end, ticks * vaultSpeed);
                    double top = flipH + 0.06, y;
                    if (sNow < up) y = top * ease((float) (sNow / up));
                    else if (sNow < flipFar) y = top + 0.35 * MathHelper.sin((float) (Math.PI * (sNow - up) / Math.max(0.3, flipFar - up)));
                    else y = top * (1 - Math.pow((sNow - flipFar) / (end - flipFar), 2));
                    Vec3d target = railFrom.add(f.multiply(sNow)).add(0, railFeet + y - railFrom.y, 0);
                    Vec3d was = p.getPos();
                    p.noClip = true;
                    p.move(MovementType.SELF, target.subtract(was));
                    p.noClip = false;
                    p.setOnGround(false);
                    p.fallDistance = 0;
                    if (sNow >= end) {
                        railDone = true;
                        p.setVelocity(f.x * vaultSpeed, -0.08, f.z * vaultSpeed);
                    } else p.setVelocity(p.getPos().subtract(was));
                    return true;
                }
                if (!vaultRail || railDone) return false;
                // Over a rail on the hand: the push off the last stride lifts the hips just over its top
                // (no higher), carried across at the run's speed, then down the far side under gravity.
                Vec3d f = new Vec3d(dir.getOffsetX(), 0, dir.getOffsetZ());
                double mid = (railNear + railFar) / 2, end = railFar + 0.32;
                double sNow = Math.min(end, ticks * vaultSpeed);
                // The feet a little under the top at the crossing: the legs are swung over beside it.
                double clear = Math.max(0.35, railTop - 0.3 - railFeet);
                double y;
                if (sNow < mid) y = railFeet + clear * MathHelper.sin((float) (Math.PI / 2 * sNow / mid));
                else y = railFeet + clear - 0.22 * Math.pow((sNow - mid) / Math.max(0.05, end - mid), 2);
                Vec3d target = railFrom.add(f.multiply(sNow)).add(0, y - railFrom.y, 0);
                Vec3d was = p.getPos();
                // Through the rail's own corner on the way (the legs are going over it to the side): the
                // body isn't stopped by it.
                p.noClip = true;
                p.move(MovementType.SELF, target.subtract(was));
                p.noClip = false;
                p.setOnGround(false);
                p.fallDistance = 0;
                if (sNow >= end) {
                    railDone = true;
                    p.setVelocity(f.x * vaultSpeed, -0.06, f.z * vaultSpeed);
                } else p.setVelocity(p.getPos().subtract(was));
                return true;
            }
            case PULL, MANTLE, HOP -> {
                int total = mode == Mode.PULL ? (pullOver ? OVER_TICKS : PULL_TICKS) : mode == Mode.MANTLE ? (pullOver ? OVER_MANTLE_TICKS : MANTLE_TICKS) : hopTicks;
                ticks++;
                if (mode == Mode.HOP && ticks <= hopWind) {
                    // The wind-up: hold on and coil before the leap.
                    p.setVelocity(Vec3d.ZERO);
                    p.fallDistance = 0;
                    return true;
                }
                float k = Math.min(1, (ticks - (mode == Mode.HOP ? hopWind : 0)) / (float) total);
                Vec3d target;
                if (mode == Mode.HOP) {
                    // A spring straight up, fast off the hands, easing into the catch.
                    target = arc(k, hopLift);
                } else if (pullOver) {
                    target = overPath(k);
                } else if (k < 0.62f) {
                    // Up first (most of it), then over onto the top.
                    float u = ease(k / 0.62f);
                    target = new Vec3d(from.x, MathHelper.lerp(u, from.y, to.y), from.z);
                } else {
                    float u = ease((k - 0.62f) / 0.38f);
                    target = new Vec3d(MathHelper.lerp(u, from.x, to.x), to.y, MathHelper.lerp(u, from.z, to.z));
                }
                p.fallDistance = 0;
                Vec3d was = p.getPos();
                p.move(MovementType.SELF, target.subtract(was));
                // The body really moves at the speed of the path, so whatever happens next, it carries.
                p.setVelocity(p.getPos().subtract(was));
                // Arrived (k at the end): the hands are on it, whatever the body brushed on the last step.
                boolean arrived = mode == Mode.HOP && k >= 1 && empty(p, new Box(to.x - 0.25, to.y + 0.05, to.z - 0.25, to.x + 0.25, to.y + 1.75, to.z + 0.25));
                if (arrived) p.setPosition(to);
                if (!arrived && p.getPos().squaredDistanceTo(target) > 0.04) {
                    // Brushed something on the way: a leap slides past an edge it only grazes (the path
                    // was checked clear before it started); a real block in the way turns it into a free
                    // flight that keeps its speed and still catches the lip it was aimed at.
                    if (mode == Mode.HOP && k > 0.6f && empty(p, new Box(to.x - 0.25, to.y + 0.05, to.z - 0.25, to.x + 0.25, to.y + 1.75, to.z + 0.25))) {
                        // Brushing the lip it's arriving at: that's the catch, not a miss.
                        p.setPosition(to);
                        p.setVelocity(Vec3d.ZERO);
                    } else if (mode == Mode.HOP && empty(p, new Box(target.x - 0.25, target.y + 0.05, target.z - 0.25, target.x + 0.25, target.y + 1.75, target.z + 0.25))) {
                        p.setPosition(target);
                        p.setVelocity(target.subtract(was));
                    } else if (mode == Mode.HOP && slideCatching) {
                        // Off a roof in a slide, the edge is right there and the path was checked clear: a
                        // scrape on the way (the eaves, a trim) holds the body back a moment, never lets go.
                        if (Rigging.trace) p.sendMessage(net.minecraft.text.Text.literal(String.format(java.util.Locale.ROOT, "slide catch: brushed at %.0f%%", k * 100)), false);
                    } else if (mode == Mode.HOP) {
                        if (Rigging.trace) p.sendMessage(net.minecraft.text.Text.literal(String.format(java.util.Locale.ROOT, "leap blocked at %.0f%%: flying on", k * 100)), false);
                        flightDir = hopTurn != null ? hopTurn : dir;
                        flightTicks = 20;
                        p.setVelocity(target.subtract(was).multiply(0.8));
                        set(Mode.NONE);
                    } else set(Mode.NONE);
                }
                else if (k >= 1) {
                    if (mode == Mode.HOP) {
                        int s = side == 3 ? 0 : side; // (3: out of a slide, both hands at once)
                        if (hopTurn != null) dir = hopTurn;
                        p.setPosition(to);
                        set(Mode.HANG);
                        side = s; // the animator swings the catch on in the direction of the leap
                        ticks = 0;
                        boolean lunged = airCatching;
                        airCatching = false;
                        if (lunged) catchSide = s;
                        else catchSwing = 2.2f;
                        if (s != 0) {
                            // The leading hand has it; the other comes up to the lip a beat later.
                            plant = handPoints(p.getWorld(), to, dir, ledgeY);
                            lead = s > 0 ? 0 : 1;
                            Vec3d r = new Vec3d(-dir.getOffsetZ(), 0, dir.getOffsetX()).multiply(s);
                            handFrom = plant[1 - lead].add(0, -0.55, 0).subtract(r.multiply(0.2));
                            handTo = plant[1 - lead];
                            cyc = 3;
                            cycK = 0;
                            cycRate = lunged ? 1 / 9f : 1 / 4f;
                        }
                    } else set(Mode.NONE);
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /**
     * Round a corner while shuffling towards side (1 right, -1 left): an inside corner (a wall that way)
     * turns you to face it; an outside corner (the lip turns away) wraps you round onto the next face.
     */
    private static boolean corner(ClientPlayerEntity p, int side) {
        Direction keep = dir;
        Vec3d at = p.getPos();
        Vec3d move = new Vec3d(-dir.getOffsetZ(), 0, dir.getOffsetX()).multiply(side);
        // Inside corner.
        Direction inner = side > 0 ? keep.rotateYClockwise() : keep.rotateYCounterclockwise();
        dir = inner;
        if (wall(p, at, 0.6, 1.9)) {
            Vec3d hold = snap(at, ledgeY - 0.03);
            Vec3d hang = new Vec3d(hold.x, at.y, hold.z);
            double hh = hangH(p, hang);
            if (empty(p, column(hang.x, hang.y, hang.z, 1.8)) && lip(p, hang, hang.y, hh - 0.15, hh + 0.15) != null) {
                return startCorner(p, keep, inner, at, hang, side);
            }
        }
        // Outside corner.
        Direction outer = side > 0 ? keep.rotateYCounterclockwise() : keep.rotateYClockwise();
        Vec3d fwd = new Vec3d(keep.getOffsetX(), 0, keep.getOffsetZ());
        for (double k = 0.35; k <= 0.75; k += 0.1) {
            Vec3d probe = at.add(fwd.multiply(0.62)).add(move.multiply(k));
            dir = outer;
            if (!empty(p, column(probe.x, probe.y, probe.z, 1.8)) || !wall(p, probe, 1.2, 1.9)) continue;
            Vec3d hold = snap(probe, ledgeY - 0.03);
            Vec3d hang = new Vec3d(hold.x, at.y, hold.z);
            double hh = hangH(p, hang);
            if (empty(p, column(hang.x, hang.y, hang.z, 1.8)) && lip(p, hang, hang.y, hh - 0.15, hh + 0.15) != null) {
                return startCorner(p, keep, outer, at, hang, side);
            }
        }
        dir = keep;
        return false;
    }

    /** Hand over hand round the corner: the body moves and turns there over a few ticks. */
    private static boolean startCorner(ClientPlayerEntity p, Direction old, Direction now, Vec3d at, Vec3d hang, int side) {
        net.minecraft.world.World w = p.getWorld();
        handsFrom = handPoints(w, at, old, ledgeY);
        handsTo = handPoints(w, hang, now, ledgeY);
        cornerLead = side > 0 ? 0 : 1;
        // Where the two faces' lips meet: both hands go round by it, never through the block or the air.
        Vec3d a = handsFrom[0], b = handsTo[0];
        cornerEdge = new Vec3d(old.getOffsetX() != 0 ? a.x : b.x, ledgeY, old.getOffsetZ() != 0 ? a.z : b.z);
        yawFrom = old.asRotation();
        yawTo = now.asRotation();
        dir = old;
        cornerTo = now;
        from = at;
        to = hang;
        // The way round: via the outside point that's clear (the middle if neither is).
        Vec3d m1 = new Vec3d(hang.x, at.y, at.z), m2 = new Vec3d(at.x, at.y, hang.z);
        cornerMid = empty(p, column(m1.x, m1.y, m1.z, 1.8)) ? m1 : empty(p, column(m2.x, m2.y, m2.z, 1.8)) ? m2 : at.lerp(hang, 0.5);
        set(Mode.CORNER);
        return true;
    }

    /** A hand's way round a corner: along the lip, round its edge, onto the other face, lifted a touch. */
    private static Vec3d round(Vec3d from, Vec3d to, float k) {
        if (k <= 0) return from;
        if (k >= 1) return to;
        Vec3d c = cornerEdge == null ? from.lerp(to, 0.5) : cornerEdge;
        double u = 1 - k;
        Vec3d q = from.multiply(u * u).add(c.multiply(2 * u * k)).add(to.multiply(k * k));
        return q.add(0, 0.07 * MathHelper.sin(MathHelper.PI * k), 0);
    }

    private static float ease(float x) {
        x = MathHelper.clamp(x, 0, 1);
        return x * x * (3 - 2 * x);
    }
}
