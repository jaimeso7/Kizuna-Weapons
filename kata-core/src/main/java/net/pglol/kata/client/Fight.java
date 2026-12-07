package net.pglol.kata.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.pglol.kata.Fighting;
import net.pglol.kata.Fighting.Move;
import net.pglol.kata.Fighting.Path;
import net.pglol.kata.KataNet;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;

/**
 * Hand to hand, your side.
 *
 * Bare hands:
 *  - left click: a quick click throws the next light of the chain; holding winds up the heavy,
 *    thrown on release (harder the longer it's held, breaking guard at full charge)
 *  - in the air: only the air moves (a superman punch, a flying knee, a dropkick...)
 *  - right click (held): guard; raised just as a hit arrives, facing it, it parries
 *  - R: lock on (the camera holds them; a mouse drag turns your stance)
 *
 * Strikes are thrown along real paths: fists and feet are solved onto the line they travel (straight,
 * hooking, rising, chambered kicks), driven by the hips and chest and the body's weight, and they land
 * on whatever body part they first touch.
 */
public final class Fight {
    private Fight() {}

    // ---- your own state ----
    static int target = -1;

    /** Locked on to this entity (or let go: -1), from outside (a bout says who you're facing). */
    public static void lockOn(int id) {
        target = id;
    }
    static int stance = Fighting.TR;
    static boolean guard;
    /** Who your last strike touched, and when (an impact on them is yours). */
    private static int lastStruck = -1;
    /** Knocked up in someone's air string: helpless until then (fight clock). */
    private static long juggledUntil;

    /** Hanging helpless in an air string (you): nothing to throw, block or dodge with. */
    static boolean juggled() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (clock() >= juggledUntil) return false;
        if (mc.player != null && (mc.player.isOnGround() || mc.player.isTouchingWater())) {
            juggledUntil = 0; // down: it's over
            return false;
        }
        return true;
    }
    /** The last strike of yours that landed: which limb (for a guard it bounces off) and when it was shown landing. */
    private static boolean lastRight, lastLeg;
    private static long predictedAt;
    private static long lastStruckAt;
    /** /kdebug: show the striking limb and report every strike's fate. */
    static boolean debug;
    /** The deck's move preview: what to show on your body while the deck draws it, from which stance, since when. */
    static Move previewMove;
    static int previewStance;
    static boolean previewing;
    static long previewStart;
    /** Frozen at this time into the move (frame export), or -1 to play. */
    static float previewFixed = -1;
    /** Which way the guard is turned: 0 square, 1 left, 2 right. */
    static int guardSide;
    private static boolean sentGuard;
    private static boolean pressing, charging;
    private static long pressAt, chargeAt;
    // The move in progress: what, from which stance and row, power, start, the next hit to land.
    private static Move cur;
    private static int curStance, nextHit;
    private static float curPower = 1;
    private static long curStart;
    private static boolean pendingLight;
    /** This press already threw its light (on the press, not the release). */
    private static boolean pressFired;
    private static int chain;
    private static long lastEnd;
    private static double flickX, flickY;
    /** A blocked hit's jolt (seconds left) and the side it came from (+1 right, -1 left). */
    private static float jolt;
    private static int joltSide;
    private static long brokenUntil, staggerUntil, parryAt, flinchUntil, readyAt;
    private static boolean curLanded, smashDive, pressInAir, smashLanding;
    /** A heavy waiting to go (its charge), or -1. */
    private static float pendingHeavy = -1;
    /** Hanging in the air (an air hit, given or taken): gravity eased right off until then. */
    private static long hangUntil;
    private static int parryKind, lastHurt;
    /** Where the striking fist or foot is in the world, this frame and last (what it runs into on the way). */
    private static Vec3d limbNow, limbPrev, limbMid, limbMidPrev, limbRoot;
    private static Fighting.Part lastPart = Fighting.Part.TORSO;
    /** One air attack per jump, unless it lands (then the air chain can carry on). */
    private static boolean airUsed, airLanded;
    private static int airStrikes;
    private static long pendingSince;

    // ---- everyone else (from the server) ----
    private record Act(Move move, int stance, float power, long start) { }
    private static final Map<Integer, Act> MOVES = new HashMap<>();
    private static final Map<Integer, Boolean> GUARDS = new HashMap<>();
    private static final Map<Integer, Integer> STANCES = new HashMap<>();
    private static final Map<Integer, Long> STANCE_AT = new HashMap<>();
    /** The turn each body is showing (eases to its stance's), and which way a spin goes (+1 right, -1 left). */
    private static final Map<Integer, Float> TURN = new HashMap<>();
    private static final Map<Integer, Integer> SPIN = new HashMap<>();
    /** Where a spin started from (degrees), so it turns smoothly all the way round. */
    private static final Map<Integer, Float> SPIN_FROM = new HashMap<>();
    /** A spinning kick's turn at contact (degrees, mod 360; NaN: lands at the end of the turn). */
    private static final Map<Integer, Float> SPIN_AT = new HashMap<>();

    /** Which way a spinning strike turns: its side leading, except the ones that wind the other way. */
    static int spinDir(Move m, boolean right) {
        int d = right ? 1 : -1;
        if (m.id().endsWith("butterfly_knee") || m.id().endsWith("kick_540")) d = -d;
        return d;
    }

    /**
     * Where a spinning kick's leg goes out, in the body's own frame (model space: y down, -z ahead), or
     * null for a spin that lands facing (a knee, a backfist): a back kick straight out behind, a hook
     * or spinning roundhouse out wide on its own side.
     */
    static Vector3f spinReach(Move m, boolean right) {
        float hx = right ? -1.9f : 1.9f, out_ = right ? -1 : 1;
        return switch (m.path()) {
            case BACK_KICK -> new Vector3f(hx, 12.5f, 11.8f);
            case ROUNDHOUSE -> new Vector3f(hx + out_ * 11.2f, 10.5f, -1.5f);
            default -> null;
        };
    }

    /** The body's turn at which a spinning kick's leg points straight at them (see spinReach). */
    static float spinContact(Move m, boolean right) {
        Vector3f e = spinReach(m, right);
        if (e == null) return Float.NaN;
        return (float) Math.toDegrees(Math.atan2(e.x, -e.z));
    }

    public static boolean guarding() {
        return guard || charging;
    }

    /** Throwing a strike or winding one up. */
    /** A kick (or a knee) in progress on this body: its legs are the kick's. */
    static boolean kicking(net.minecraft.entity.LivingEntity e) {
        if (e instanceof PlayerEntity p && mine(p)) return cur != null && cur.leg();
        Act a = MOVES.get(e.getId());
        return a != null && a.move.leg() && secs(a.start) < a.move.length();
    }

    static boolean striking() {
        return cur != null || charging;
    }

    public static boolean locked() {
        return target >= 0;
    }

    public static int stance() {
        return stance;
    }

    public static Entity targetEntity(MinecraftClient mc) {
        return mc.world == null || target < 0 ? null : mc.world.getEntityById(target);
    }

    /** Is the local player fighting bare-handed right now, or limp (the mouse buttons are Kata's)? */
    public static boolean bareHands() {
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        return p != null && (fists(p) || limp(p));
    }

    public static boolean limpNow() {
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        return p != null && limp(p);
    }

    /** Knocked flat (ragdoll, faceplant): no will, so no hands either. */
    static boolean limp(ClientPlayerEntity p) {
        Parkour.Mode m = Parkour.view(p).mode();
        return m == Parkour.Mode.RAGDOLL || m == Parkour.Mode.FACEPLANT;
    }

    /** Bare fists, free to fight (on your feet or in the air). */
    public static boolean fists(ClientPlayerEntity p) {
        Parkour.Mode m = Parkour.view(p).mode();
        return p.getMainHandStack().isEmpty() && !p.isSpectator() && (m == Parkour.Mode.NONE || m == Parkour.Mode.LAND);
    }

    private static boolean airborne(ClientPlayerEntity p) {
        return (!p.isOnGround() || secs(launchAt) < 0.15f) && !p.isTouchingWater() && !p.getAbilities().flying;
    }

    /** When the last launcher went up (space + click): it counts as in the air from that moment. */
    private static long launchAt;
    /** The strike in progress is a launcher (planted: no hop, and it sends them up). */
    private static boolean launcher, launcherNext;
    /** The air string's last strike, the kick-off (see begin). */
    private static boolean kickoff;

    /** One of the kick-offs, at random: the backflip kick, the corkscrew, the whirl kick. */
    private static Move kickoffMove() {
        String[][] options = {{"tenkyaku", "falling_moon"}, {"tenkyaku", "air_corkscrew"}, {"taijutsu", "whirl_kick"}};
        String[] o = options[(int) (Math.random() * options.length)];
        Fighting.Style s = Fighting.style(o[0]);
        if (s == null) return null;
        int i = s.index(o[1]);
        return i < 0 ? null : s.move(i);
    }
    /** A jump held back a moment in a fight (space might be the start of a launcher), and when. */
    private static long jumpDeferAt;
    private static boolean jumpBypass;

    /**
     * The launcher for the style you fight in: an uppercut for the hands, a kick rising from the ground up
     * through them for the kicking styles. Planted: it never leaves the ground.
     */
    private static Move launcherMove() {
        String st = Deck.style() == null ? "" : Deck.style().id();
        String[] want = switch (st) {
            case "tenkyaku" -> new String[] {"tenkyaku", "skyward_kick"};
            case "senpu" -> new String[] {"senpu", "rising_crescent"};
            default -> new String[] {"taijutsu", "uppercut"};
        };
        Fighting.Style s = Fighting.style(want[0]);
        if (s == null) return null;
        int i = s.index(want[1]);
        return i < 0 ? null : s.move(i);
    }

    /**
     * Space in a fight, on your feet with someone right in front: the jump waits a breath (a tenth of a
     * second) in case a click comes with it (then it's the launcher, not a jump). Otherwise it jumps.
     */
    public static boolean deferJump(ClientPlayerEntity p) {
        if (jumpBypass) return false;
        if (jumpDeferAt != 0) return secs(jumpDeferAt) < 0.2f; // still waiting on a click
        if (!p.isOnGround() || cur != null || !fists(p)) return false;
        if (MinecraftClient.getInstance().currentScreen != null) return false;
        Entity tg = targetEntity(MinecraftClient.getInstance());
        if (tg == null) tg = softTarget(p, null);
        if (tg == null || !tg.isOnGround() || tg.squaredDistanceTo(p) > 3.4 * 3.4) return false;
        jumpDeferAt = clock();
        return true;
    }

    /** The air string ended with its kick-off: no strike of any kind (nor a heavy's charge) until you're back on your feet. */
    private static boolean stringEnded;
    private static long stringEndedAt;

    private static boolean grounding(ClientPlayerEntity p) {
        if (!stringEnded) return false;
        if (stringEndedAt == 0) stringEndedAt = clock();
        if ((p.isOnGround() || p.isTouchingWater() || p.getAbilities().flying) && secs(stringEndedAt) > 0.15f) {
            stringEnded = false;
            stringEndedAt = 0;
            return false;
        }
        return true;
    }

    /**
     * Two strikes met head on: a crack of sparks where the limbs met, both bodies held a beat on it and
     * thrown apart, and if it's you, time catches and your strike's gone (a step back to set again).
     */
    private static void clashSeen(MinecraftClient mc, int aId, int bId) {
        if (mc.world == null) return;
        Entity a = mc.world.getEntityById(aId), b = mc.world.getEntityById(bId);
        if (a == null || b == null) return;
        Vec3d mid = a.getEyePos().add(b.getEyePos()).multiply(0.5).add(0, -0.35, 0);
        var r = mc.world.random;
        for (int i = 0; i < 26; i++)
            mc.world.addParticle(i % 3 == 0 ? net.minecraft.particle.ParticleTypes.ELECTRIC_SPARK : net.minecraft.particle.ParticleTypes.CRIT,
                mid.x, mid.y, mid.z, (r.nextDouble() - 0.5) * 1.1, (r.nextDouble() - 0.3) * 0.7, (r.nextDouble() - 0.5) * 1.1);
        mc.world.addParticle(net.minecraft.particle.ParticleTypes.FLASH, mid.x, mid.y, mid.z, 0, 0, 0);
        mc.world.playSound(mid.x, mid.y, mid.z, net.minecraft.sound.SoundEvents.BLOCK_ANVIL_LAND, net.minecraft.sound.SoundCategory.PLAYERS, 0.35f, 1.7f, false);
        mc.world.playSound(mid.x, mid.y, mid.z, net.minecraft.sound.SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK, net.minecraft.sound.SoundCategory.PLAYERS, 0.9f, 0.6f, false);
        freeze(aId, 0.12f);
        freeze(bId, 0.12f);
        Afterimages.parry(aId);
        Afterimages.parry(bId);
        HITS.remove(aId);
        HITS.remove(bId);
        if (mc.player != null && (aId == mc.player.getId() || bId == mc.player.getId())) {
            slowDown();
            ImpactFrames.jolt(0, -2, 0.9f);
            Hud.pop("CLASH", 0xFF9AD8FF);
            cur = null;
            followAt = 0;
            lastEnd = clock();
            readyAt = clock() + 250_000_000L;
        }
    }

    /** Who you've just finished (their id -> when): their body is yours to tell everyone about (see Corpses). */
    private static final Map<Integer, Long> killedAt = new HashMap<>();

    static boolean killedByMe(int id) {
        Long t = killedAt.get(id);
        if (killedAt.size() > 64) killedAt.clear();
        return t != null && System.nanoTime() - t < 3_000_000_000L;
    }

    /** A launcher that landed (when, on whom): the jump up after them follows by itself. */
    private static long followAt;
    private static int followWho = -1;

    /**
     * Up after the one you launched: a jump timed to meet them as they hang at the top, drawn in towards them
     * so you arrive in reach for the air string (the next click is an air strike).
     */
    private static void followJump(ClientPlayerEntity p) {
        if (followAt == 0 || secs(followAt) < 0.16f) return; // (time for the server to say it was met)
        followAt = 0;
        Entity t = p.getWorld().getEntityById(followWho);
        followWho = -1;
        // Met: blocked, parried or slipped, they never went up: no jump after them.
        React bl = t == null ? null : BLOCKS.get(t.getId());
        if (bl != null && secs(bl.at()) < 0.5f) return;
        if (t instanceof PlayerEntity tp && guardUp(tp) || t instanceof net.pglol.kata.Dummy dg && dg.guarding()) return;
        if (t == null || !t.isAlive() || !p.isOnGround() || p.isTouchingWater() || t.squaredDistanceTo(p) > 6 * 6) return;
        Vec3d to = t.getPos().subtract(p.getPos());
        Vec3d flat = new Vec3d(to.x, 0, to.z);
        double gap = flat.length();
        // Close in to about arm's length from them (never past them), over the rise.
        Vec3d in = gap > 1.0 ? flat.normalize().multiply(Math.min(0.32, (gap - 0.9) * 0.22)) : Vec3d.ZERO;
        double up = MathHelper.clamp(0.52 + Math.max(0, to.y) * 0.12, 0.52, 0.7);
        p.setVelocity(in.x, up, in.z);
        p.setOnGround(false);
        launchAt = clock();
        // (the uppercut's follow-through gives way to the jump: the next click is an air strike)
        if (cur != null && launcher) {
            cur = null;
            lastEnd = readyAt = clock();
        }
        hopping = false;
        airTarget = t.getId();
    }

    /** The held-back jump goes, if no launcher took it. */
    private static void deferredJump(ClientPlayerEntity p) {
        if (jumpDeferAt == 0 || secs(jumpDeferAt) < 0.2f) return;
        jumpDeferAt = 0;
        // (Still held: the game's own jump goes now. Tapped and let go already: it's jumped for you.)
        if (cur != null || !p.isOnGround() || MinecraftClient.getInstance().options.jumpKey.isPressed()) return;
        jumpBypass = true;
        try {
            p.jump();
        } finally {
            jumpBypass = false;
        }
    }

    /**
     * The fight's own clock (nanoseconds): real time, except through a slow-down (a dodged strike), when
     * it runs slow and then ramps back. Every strike, dodge and reaction shown here keeps to it.
     */
    static long clock() {
        return System.nanoTime() - lag;
    }

    private static long lag, slowAt;
    private static long lastFrame;

    /** A dodged strike: half a second of slow motion, ramping back to full speed. */
    static void slowDown() {
        slowAt = System.nanoTime();
    }

    /** How slow it is right now (0 normal .. ~0.65 at the slowest). */
    public static float slowness() {
        float s = (System.nanoTime() - slowAt) / 1e9f;
        if (slowAt == 0 || s > 0.55f) return 0;
        return 0.65f * (1 - ease(s / 0.55f));
    }

    private static void advanceClock() {
        long now = System.nanoTime();
        if (lastFrame != 0) lag += (long) ((now - lastFrame) * slowness());
        lastFrame = now;
    }

    private static float secs(long since) {
        return (clock() - since) / 1e9f;
    }

    /** Out of a dodge and not yet able to act (its i-frames are over, the step not finished). */
    static boolean flinching() {
        return clock() < flinchUntil;
    }

    static boolean recovering() {
        return dodgeAt != 0 && secs(dodgeAt) < DODGE_RECOVER;
    }

    /**
     * The dodge key with a direction. On the ground: back (or nothing) is a short step back, invulnerable
     * for a moment; forward ducks under (anything at the head); left or right slips aside (past straight
     * thrusts); with jump held, a hop (over low kicks). The avoids barely move your feet. In the air:
     * a flip whichever way you're pressing (once a jump), invulnerable while it starts.
     */
    private static void dodge(ClientPlayerEntity p) {
        if (limp(p) || staggered() || p.getAbilities().flying || juggled() || Parkour.splatted()) return;
        // Reeling from a hit, a dodge still gets you out (breaking out of their string costs a little
        // more breath); a strike being thrown is given up for it (its startup cancelled), not waited on.
        boolean breakOut = flinching();
        // In the air, a strike once thrown is thrown: no flipping out of it, nor straight after it.
        if (!p.isOnGround() && (cur != null || secs(lastBegin) < 0.45f)) return;
        if (cur != null && secs(curStart) < cur.contactOf(0)) {
            cur = null; // still winding up: the dodge wins
            lungeTicks = 0;
        } else if (cur != null && p.isOnGround() && nextHit >= cur.hits() && secs(curStart) > cur.contactOf(cur.hits() - 1) + 0.06f) {
            // Its work done, coming back from it: the recovery cut short by a step out (a little more breath).
            cur = null;
            lungeTicks = 0;
            net.pglol.kata.client.Move.spend(0.03f);
        }
        // Pressed a beat too soon (a strike past its contact, the last dodge's step): it isn't lost, it
        // goes the moment it can.
        if (cur != null || charging || recovering()) {
            dodgeQueued = clock();
            return;
        }
        dodgeQueued = 0;
        // Cheap to dodge once; each one straight after another that didn't slip anything costs a bit more.
        if (secs(dodgeAt) > 0.8f) dodgeStreak = 0;
        float cost = Math.min(0.22f, DODGE_COST * (1 + 0.35f * dodgeStreak) / Fighting.base(Deck.style()).agility()) + (breakOut ? 0.05f : 0);
        if (net.pglol.kata.client.Move.stamina < Math.min(cost, 0.03f)) {
            if (MinecraftClient.getInstance().player != null) MinecraftClient.getInstance().player.sendMessage(net.minecraft.text.Text.literal("Out of breath"), true);
            return;
        }
        if (breakOut) flinchUntil = 0;
        MinecraftClient mc = MinecraftClient.getInstance();
        float f = p.input.movementForward, sdw = p.input.movementSideways;
        Vec3d fw = Vec3d.fromPolar(0, p.getYaw()), left = new Vec3d(fw.z, 0, -fw.x);
        int dir;
        if (!p.isOnGround()) {
            if (flipUsed) return;
            flipUsed = true;
            // Any way at all: the angle of what you're pressing, in sixteenths (none: a back flip).
            double ang = Math.abs(f) + Math.abs(sdw) < 0.2f ? Math.PI : Math.atan2(sdw, f);
            int idx = Math.floorMod((int) Math.round(ang / (Math.PI * 2) * 16), 16);
            dir = 16 + idx;
            controlledUntil = clock() + 1_000_000_000L;
            Vec3d d = fw.multiply(Math.cos(idx * Math.PI / 8)).add(left.multiply(Math.sin(idx * Math.PI / 8)));
            Vec3d v = p.getVelocity();
            p.setVelocity(v.x * 0.6 + d.x * 0.16, Math.max(v.y, 0.4), v.z * 0.6 + d.z * 0.16); // a real second jump
        } else {
            if (mc.options.jumpKey.isPressed()) dir = 4;
            else if (Math.abs(sdw) > 0.3f && Math.abs(sdw) >= Math.abs(f)) dir = sdw > 0 ? 2 : 3;
            else dir = f > 0.3f ? 1 : 0;
            dodgeDir = switch (dir) {
                case 0 -> fw.multiply(-1);
                case 2 -> left;
                case 3 -> left.multiply(-1);
                default -> Vec3d.ZERO;
            };
            dodgeSpeed = dir == 0 ? 1 : 0.4f; // a step back; the slips barely move
            Afterimages.dodge(p.getId());
            dodgeTick = 0;
            if (dir == 4) p.setVelocity(p.getVelocity().x * 0.5, 0.34, p.getVelocity().z * 0.5);
        }
        net.pglol.kata.client.Move.stamina = Math.max(0, net.pglol.kata.client.Move.stamina - cost); net.pglol.kata.client.Move.exert();
        dodgeStreak++;
        dodgeAt = clock();
        pressing = false;
        DODGES.put(p.getId(), new React(dir, dodgeAt));
        send(KataNet.DODGE, dir, 0);
    }

    /**
     * Something you can put your back or feet to as a wall: solid, and not a thin thing hanging in the
     * air (a chain, a fence post, a bar): those are for the hands (see Chains), not a cling.
     */
    static boolean wallAt(net.minecraft.world.World w, net.minecraft.util.math.BlockPos b) {
        var st = w.getBlockState(b);
        if (st.getBlock() instanceof net.minecraft.block.ChainBlock) return false;
        var shape = st.getCollisionShape(w, b);
        if (shape.isEmpty()) return false;
        var box = shape.getBoundingBox();
        return Math.max(box.getLengthX(), box.getLengthZ()) >= 0.5;
    }

    /** Caught on something to hold (Rigging): every wall and air move lets go of you. */
    public static void letGo() {
        clingUntil = 0;
        runUntil = 0;
        thrustUntil = 0;
        controlledUntil = 0;
        pounceUntil = 0;
    }

    static boolean clinging() {
        return clock() < clingUntil;
    }

    /** The face of a wall you're right up against (its outward normal, flat), or null. */
    private static Vec3d wallNormal(ClientPlayerEntity p) {
        var w = p.getWorld();
        Vec3d best = null;
        double bestD = 0.5;
        for (net.minecraft.util.math.Direction d : net.minecraft.util.math.Direction.Type.HORIZONTAL) {
            boolean solid = false;
            for (int up = 0; up <= 1; up++) {
                net.minecraft.util.math.BlockPos b = net.minecraft.util.math.BlockPos.ofFloored(p.getX(), p.getY() + 0.4 + up * 0.9, p.getZ()).offset(d);
                if (wallAt(w, b)) solid = true;
            }
            if (!solid) continue;
            // How far you are from that face.
            double gap = switch (d) {
                case EAST -> Math.floor(p.getX()) + 1 - p.getX();
                case WEST -> p.getX() - Math.floor(p.getX());
                case SOUTH -> Math.floor(p.getZ()) + 1 - p.getZ();
                default -> p.getZ() - Math.floor(p.getZ());
            } - p.getWidth() / 2;
            if (gap < bestD) {
                bestD = gap;
                best = new Vec3d(-d.getOffsetX(), 0, -d.getOffsetZ());
            }
        }
        return best;
    }

    /** Land on the wall, sideways and crouched like a spider, for up to 1.5 s. */
    private static void cling(ClientPlayerEntity p, Vec3d normal) {
        if (!canCling(normal) || Rigging.active() || Rigging.near(p)) return; // something to hold instead
        if (clungThisJump && clingGrant > 0 && (lastCling == null || normal.dotProduct(lastCling) >= 0.3)) clingGrant--;
        lastCling = normal;
        thrustUntil = 0;
        clingNormal = normal;
        clingUntil = clock() + 1_500_000_000L;
        clungThisJump = true;
        flipUsed = false; // a jump off the wall can still flip
        p.setVelocity(0, 0, 0);
        int idx = Math.floorMod((int) Math.round(Math.atan2(normal.z, normal.x) / (Math.PI * 2) * 16), 16);
        DODGES.put(p.getId(), new React(32 + idx, clock()));
        send(KataNet.DODGE, 32 + idx, 0);
    }

    /**
     * Off the wall. At someone (locked on, or looking at them): a pounce straight at them, the opening air
     * strike thrown as you arrive. Otherwise a boost the way you're looking, pushed out from the wall.
     */
    private static void wallJump(MinecraftClient mc, ClientPlayerEntity p) {
        clingUntil = 0;
        if (Rigging.leap(p)) return; // a chain or bars in reach the way you're heading: off the wall onto it
        Entity t = targetEntity(mc);
        if (t == null && mc.targetedEntity instanceof LivingEntity l) t = l;
        if (t == null) t = lookedAt(p, 16);
        Vec3d look = p.getRotationVec(1);
        Vec3d dir;
        double speed;
        if (t != null) {
            dir = t.getPos().add(0, t.getHeight() * 0.5, 0).subtract(p.getEyePos().add(0, -0.4, 0)).normalize();
            speed = 1.0;
            pounceAt = t.getId();
            pounceUntil = clock() + 1_200_000_000L;
        } else {
            Vec3d n = clingNormal == null ? Vec3d.ZERO : clingNormal;
            // Never back into the wall: what's left of the look once its into-the-wall part is taken out.
            double into = look.dotProduct(n);
            Vec3d l2 = into < 0 ? look.subtract(n.multiply(into)) : look;
            // Looking up as you jump out: a lift on it (not a launch).
            double upHelp = 0.32 * MathHelper.clamp(look.y / 0.6, 0, 1);
            dir = l2.multiply(0.8).add(n.multiply(0.5)).add(0, upHelp, 0).normalize();
            speed = 0.84; // about 10% further out than before
            if (into < -0.3) {
                // Looking into the wall: no needle facing it, a backflip out off it instead.
                clingUntil = 0;
                runUntil = 0;
                Vec3d out = n.multiply(0.55).add(0, 0.5, 0);
                p.setVelocity(out.x, out.y, out.z);
                controlledUntil = clock() + 1_200_000_000L;
                double rel = Math.atan2(-(out.x * Math.cos(Math.toRadians(p.getYaw())) + out.z * Math.sin(Math.toRadians(p.getYaw()))),
                    -out.x * Math.sin(Math.toRadians(p.getYaw())) + out.z * Math.cos(Math.toRadians(p.getYaw())));
                int idx = Math.floorMod((int) Math.round(-rel / (Math.PI * 2) * 16), 16);
                DODGES.put(p.getId(), new React(16 + idx, clock()));
                send(KataNet.DODGE, 16 + idx, 0);
                flipUsed = true;
                thrustGrace = clock() + 250_000_000L;
                doubled = true;
                return;
            }
        }
        thrust(p, dir, speed);
    }

    /**
     * The needle: straight out the way it's aimed, body stretched along the line, arms ahead. Off a wall,
     * off the end of a wall run, or straight up a wall. Land it and you roll out (unless it's too fast).
     */
    private static void thrust(ClientPlayerEntity p, Vec3d dir, double speed) {
        clingUntil = 0;
        runUntil = 0;
        p.setVelocity(dir.x * speed, Math.max(dir.y * speed, -0.6), dir.z * speed);
        controlledUntil = clock() + 1_500_000_000L; // flying on purpose: land on your feet
        thrustUntil = clock() + 1_600_000_000L;
        thrustGrace = clock() + 250_000_000L; // don't catch straight back onto what you left
        doubled = true;
        rollBraced = false;
        double pitch = Math.toDegrees(-Math.asin(MathHelper.clamp(dir.y, -1, 1)));
        int code = 64 + MathHelper.clamp((int) Math.round((pitch + 90) / 15), 0, 12);
        DODGES.put(p.getId(), new React(code, clock()));
        send(KataNet.DODGE, code, 0);
        flipUsed = true;
    }

    /** Clinging and looking up the wall: a dash straight up it, and one more chance to catch on (or climb). */
    private static void upDash(ClientPlayerEntity p) {
        Vec3d n = clingNormal == null ? Vec3d.ZERO : clingNormal;
        clingGrant = 1;
        upDashed = true;
        dashNormal = n;
        dashTicks = 0;
        // Out from the wall a touch at first (clear of sills and lips right above you), drawn back in
        // as you rise (see dashTick), so you come up past the top rather than into what's on the wall.
        thrust(p, new Vec3d(n.x * 0.2, 1, n.z * 0.2).normalize(), 1.12);
        thrustGrace = clock() + 500_000_000L; // catch on again near the top of the dash
    }

    private static Vec3d dashNormal = Vec3d.ZERO;
    private static int dashTicks;

    /** Rising out of an up-wall dash: no grabbing ledges on the way (you go up past the roof), drawn back over the wall. */
    static boolean noLedge() {
        var p = MinecraftClient.getInstance().player;
        return upDashed && p != null && clock() < thrustUntil && p.getVelocity().y > 0;
    }

    private static void dashTick(ClientPlayerEntity p) {
        // A ledge caught out of the needle or a run: the climb takes over, no roll waiting for the ground.
        if ((clock() < thrustUntil || wallRunning()) && Parkour.view(p).mode() != Parkour.Mode.NONE) {
            thrustUntil = 0;
            runUntil = 0;
            React d = DODGES.get(p.getId());
            if (d != null && d.packed >= 48 && d.packed < 80) DODGES.remove(p.getId());
        }
        if (!noLedge()) return;
        dashTicks++;
        if (dashTicks > 4) {
            Vec3d v = p.getVelocity();
            double out = v.x * dashNormal.x + v.z * dashNormal.z;
            if (out > -0.12) p.setVelocity(v.x - dashNormal.x * 0.05, v.y, v.z - dashNormal.z * 0.05);
        }
    }

    /** Another wall this jump (wall to wall), or the same one if a dash earned it; the first one always. */
    private static boolean canCling(Vec3d n) {
        if (!clungThisJump) return true;
        if (clingGrant > 0) return true;
        return lastCling == null || n.dotProduct(lastCling) < 0.3;
    }

    /** The wall goes up past your head (a real wall to cling to or run on, not a ledge to climb). */
    private static boolean tallWall(ClientPlayerEntity p, Vec3d n) {
        // Well above your head, and nothing to climb on in reach (a ledge, a lip, a sill, a step on the
        // way up: those are for the climb, not a cling under them).
        var w = p.getWorld();
        for (double up : new double[] {2.3, 3.2, 4.1}) {
            net.minecraft.util.math.BlockPos b = net.minecraft.util.math.BlockPos.ofFloored(p.getX() - n.x * 0.8, p.getY() + up, p.getZ() - n.z * 0.8);
            if (!wallAt(w, b)) return false;
        }
        for (double up = 0.6; up <= 3.4; up += 0.4) {
            net.minecraft.util.math.BlockPos wallB = net.minecraft.util.math.BlockPos.ofFloored(p.getX() - n.x * 0.8, p.getY() + up, p.getZ() - n.z * 0.8);
            var shape = wallAt(w, wallB) ? w.getBlockState(wallB).getCollisionShape(w, wallB) : net.minecraft.util.shape.VoxelShapes.empty();
            if (!shape.isEmpty() && shape.getMax(net.minecraft.util.math.Direction.Axis.Y) < 0.99) return false; // a slab or step lip in the wall
            net.minecraft.util.math.BlockPos ahead = net.minecraft.util.math.BlockPos.ofFloored(p.getX() - n.x * 0.35, p.getY() + up, p.getZ() - n.z * 0.35);
            if (!ahead.equals(net.minecraft.util.math.BlockPos.ofFloored(p.getX(), p.getY() + up, p.getZ()))
                || wallAt(w, ahead)) {
                if (wallAt(w, ahead)) return false; // something sticking out of the wall to grab
            }
        }
        return true;
    }

    /** The end of a run up a wall (Parkour): into a cling on it. */
    static void clingFromRunUp(ClientPlayerEntity p, Vec3d normal) {
        clungThisJump = false;
        doubled = true;
        cling(p, normal);
    }

    /** A wall right in front of you at head height (for the catch an up-dash earned, near the top of a wall). */
    private static boolean wallAtHead(ClientPlayerEntity p, Vec3d n) {
        var w = p.getWorld();
        net.minecraft.util.math.BlockPos b = net.minecraft.util.math.BlockPos.ofFloored(p.getX() - n.x * 0.8, p.getY() + 1.5, p.getZ() - n.z * 0.8);
        return wallAt(w, b);
    }

    static boolean wallRunning() {
        return clock() < runUntil;
    }

    /** The wall being run along (its outward face), for the camera's lean. */
    static Vec3d runWall() {
        return runNormal;
    }

    /** Flying out of a wall jump, a cling or the end of a wall run (the needle). */
    static boolean needling() {
        return clock() < thrustUntil;
    }

    /** Running along a wall: sideways on it, momentum kept, an arc up then falling away. */
    private static void startRun(ClientPlayerEntity p, Vec3d n) {
        Vec3d v = p.getVelocity();
        Vec3d flat = new Vec3d(v.x, 0, v.z);
        Vec3d along = flat.subtract(n.multiply(flat.dotProduct(n)));
        if (along.lengthSquared() < 1e-4) return;
        runDir = along.normalize();
        runSpeed = Math.max(0.3, flat.length() * 1.05);
        runNormal = n;
        runAt = clock();
        runUntil = clock() + 1_400_000_000L;
        ranThisJump = true;
        lastCling = n;
        clungThisJump = true;
        int idx = Math.floorMod((int) Math.round(Math.atan2(n.z, n.x) / (Math.PI * 2) * 16), 16);
        DODGES.put(p.getId(), new React(48 + idx, clock()));
        send(KataNet.DODGE, 48 + idx, 0);
    }

    private static void runTick(ClientPlayerEntity p, boolean fresh) {
        float t = secs(runAt);
        Vec3d n = wallNormal(p);
        if (p.isOnGround() || p.input.movementForward < 0.2f) {
            runUntil = 0;
            return;
        }
        if (fresh) {
            // Jumping off mid-run: the needle, the way you look (never back into the wall).
            Vec3d look = p.getRotationVec(1), wn = runNormal;
            double into = look.dotProduct(wn);
            // Off the wall only as much as the look says: looking up, it's straight up along the wall (no
            // drift out from it); looking out level, a push clear of it.
            double out = 0.25 * (1 - MathHelper.clamp(look.y / 0.6, 0, 1));
            Vec3d d = (into < 0 ? look.subtract(wn.multiply(into)) : look).add(wn.multiply(out)).normalize();
            thrust(p, d, Math.max(0.95, runSpeed));
            return;
        }
        if (n == null || n.dotProduct(runNormal) < 0.7 || t > 1.4f) {
            // The wall ran out (or the run did): a moment to throw yourself off the end of it.
            runUntil = 0;
            runEndAt = clock();
            return;
        }
        double sp = Math.max(0.24, runSpeed * (1 - t * 0.12));
        double vy = 0.11 - t * 0.17;
        p.setVelocity(runDir.x * sp - n.x * 0.03, vy, runDir.z * sp - n.z * 0.03);
        p.fallDistance = 0;
        controlledUntil = clock() + 400_000_000L;
    }

    /** Someone alive in front of you within range (a narrow cone round where you look), or null. */
    private static Entity lookedAt(ClientPlayerEntity p, double range) {
        Vec3d eye = p.getEyePos(), look = p.getRotationVec(1);
        Entity best = null;
        double bestCos = 0.94;
        for (Entity e : p.getWorld().getOtherEntities(p, p.getBoundingBox().expand(range))) {
            if (!(e instanceof LivingEntity l) || !l.isAlive() || e.isSpectator()) continue;
            Vec3d to = e.getPos().add(0, e.getHeight() * 0.5, 0).subtract(eye);
            double d = to.length();
            if (d > range || d < 1e-3) continue;
            double cos = to.dotProduct(look) / d;
            if (cos > bestCos) {
                bestCos = cos;
                best = e;
            }
        }
        return best;
    }

    /** Flying at someone off a wall: when they're in reach, the opening air strike goes. */
    private static void pounce(MinecraftClient mc, ClientPlayerEntity p) {
        if (pounceAt < 0) return;
        Entity t = p.getWorld().getEntityById(pounceAt);
        if (t == null || clock() > pounceUntil || p.isOnGround()) {
            pounceAt = -1;
            return;
        }
        if (t.squaredDistanceTo(p) < 2.6 * 2.6 && cur == null) {
            pounceAt = -1;
            if (target < 0) target = t.getId();
            readyAt = 0;
            airUsed = false;
            begin(p, Deck.pick(Fighting.AIR, false, 0), 1);
        }
    }

    /** The dodge's step, eased over a few ticks: quick out, settling (never a shove). */
    private static void dodgeStep(ClientPlayerEntity p) {
        if (dodgeDir == null || dodgeTick >= DODGE_PROFILE.length) return;
        double sp = DODGE_PROFILE[dodgeTick++] * dodgeSpeed;
        Vec3d v = p.getVelocity();
        p.setVelocity(dodgeDir.x * sp + v.x * 0.2, v.y, dodgeDir.z * sp + v.z * 0.2);
    }

    /** Whoever this is mid-flip: how far round (0..1) and which way (sixteenths), else null. */
    static float[] flip(LivingEntity e) {
        React d = DODGES.get(e.getId());
        if (d == null || d.packed < 16) return null;
        float s = secs(d.at);
        if (s > FLIP_TIME) return null;
        return new float[] {s / FLIP_TIME, d.packed - 16};
    }

    private static boolean othersStaggered(PlayerEntity p) {
        Long u = STAGGERS.get(p.getId());
        return u != null && clock() < u;
    }

    private static boolean staggered() {
        return clock() < staggerUntil;
    }

    static void tick(MinecraftClient mc) {
        if (mc.player != null) syncOut(mc.player);
        else {
            FLYING.clear();
            flyWas = airWas = false;
            gaitSent = breathSent = -1;
            GUARD_SIDES.clear();
            AIMS.clear();
            GAITS.clear();
            BREATHED.clear();
            WINDED.clear();
        }
        ClientPlayerEntity p = mc.player;
        if (p == null) {
            target = -1;
            cur = null;
            guard = sentGuard = pressing = charging = false;
            MOVES.clear();
            GUARDS.clear();
            STANCES.clear();
            STANCE_AT.clear();
            TURN.clear();
            SPIN.clear();
            return;
        }
        while (KataClient.lockKey.wasPressed()) target = target >= 0 ? -1 : pick(p, 14, 60);
        Entity t = targetEntity(mc);
        if (target >= 0 && (t == null || !t.isAlive() || t.squaredDistanceTo(p) > 20 * 20)) target = nextTarget(p, -1); // down and out: on to the next one
        noteAttackers(p);

        boolean free = fists(p) && mc.currentScreen == null;
        // Dodge: a quick step out of the way, the way you're pressing (back if nothing). Strikes pass
        // through its first moments; then a short recovery when you can't guard or throw.
        if (p.isOnGround()) flipUsed = false;
        // Double jump: space again in the air (a fresh press, not the one you took off with) jumps again,
        // flipping whichever way you're pressing.
        boolean jumpNow = mc.options.jumpKey.isPressed() && mc.currentScreen == null;
        // A second jump needs the key let go of and pressed again after leaving the ground (this runs after
        // the move that lifted you, so the press you took off with must never count).
        // (On a ladder, a chain or bars you're holding on, not in the air: jumping off is a jump off it, never
        // a double jump or a flip.)
        if (p.isOnGround() || p.isTouchingWater() || p.isClimbing() || Rigging.active() || Parkour.view(p).mode() != Parkour.Mode.NONE) {
            airTicks = 0;
            releasedInAir = false;
        } else {
            airTicks++;
            if (!jumpNow) releasedInAir = true;
        }
        // Down (not in water): space gets you up straight away, if you've the breath for it.
        if (jumpNow && !jumpWas && limp(p) && net.pglol.kata.client.Move.stamina >= 0.2f) {
            Ragdoll rd = Ragdoll.of(p);
            // (Once it's going, more presses are ignored: no cancelling it, no paying for it twice.)
            // (resting() is the get-up already under way: a press then does nothing, it never starts over.)
            if (rd != null && !rd.comeRound && !rd.resting() && !rd.inWater() && p.isOnGround()) {
                // A way pressed: rolled out of it that way (any way). None: straight up where you lie.
                float f = p.input.movementForward, sw = p.input.movementSideways;
                Vec3d look = Vec3d.fromPolar(0, p.getYaw());
                Vec3d wish = look.multiply(f).add(new Vec3d(look.z, 0, -look.x).multiply(sw));
                if (!(Math.abs(f) + Math.abs(sw) > 0.2f && Parkour.techRoll(p, wish))) {
                    rd.comeRound = true;
                    rd.quickUp = true;
                }
                net.pglol.kata.client.Move.stamina -= 0.2f; net.pglol.kata.client.Move.exert();
            }
        }
        // Stringing someone in the air: you hang at their height, right with them.
        Entity held = heldByMe(p);
        if (held != null && !p.isOnGround()) {
            Vec3d v = p.getVelocity();
            p.setVelocity(v.x, MathHelper.clamp((held.getY() - p.getY()) * 0.25, -0.08, 0.12), v.z);
            p.fallDistance = 0;
        }
        // Coming down from a smash: the ground takes it (a shockwave, whether or not it hit anyone).
        if (smashLanding && (p.isOnGround() || p.isTouchingWater())) {
            smashLanding = false;
            send(KataNet.SMASH_LAND, 0, 0);
        }
        boolean fresh = jumpNow && !jumpWas && releasedInAir && airTicks > 2;
        jumpWas = jumpNow;
        landRoll(p);
        dashTick(p);
        if (pendingHopMove != null) {
            if (cur != pendingHopMove) pendingHopMove = null; // became the heavy (or something else): no hop
            else if (!pressing) {
                Vec3d v = p.getVelocity();
                float hop = pendingHop * (Fighting.flip(cur) == 2 ? 0.72f : 1);
                p.setVelocity(v.x, hop, v.z);
                p.setOnGround(false);
                hopping = true;
                floated = false;
                pendingHopMove = null;
            }
        }
        deferredJump(p);
        followJump(p);
        lungeTick(p);
        pushOnTick(p);
        separate(p);
        // Held in a hit-stop: you don't drift on through it.
        if (frozen(p) && p.isOnGround()) {
            Vec3d v = p.getVelocity();
            p.setVelocity(v.x * 0.1, v.y, v.z * 0.1);
        }
        boolean aloft = !p.isOnGround() && !p.isTouchingWater() && !p.getAbilities().flying && Parkour.view(p).mode() == Parkour.Mode.NONE;
        if (wallRunning()) runTick(p, fresh);
        else if (clinging()) {
            // On the wall: jump off it (looking up the wall: a dash up it), or drop when time's up or you touch down.
            p.fallDistance = 0;
            Vec3d v = p.getVelocity();
            p.setVelocity(0, Math.max(-0.03, Math.min(v.y, 0)) * 0.5, 0); // a slow slide
            if (fresh) {
                if (p.getPitch() < -50 && !upDashed) upDash(p);
                else wallJump(mc, p);
            } else if (p.isOnGround() || clock() > clingUntil) clingUntil = 0;
        } else if (fresh && aloft && runEndAt != 0 && secs(runEndAt) < 0.45f) {
            // Just off the end of a wall run: the needle, the way you look.
            runEndAt = 0;
            thrust(p, p.getRotationVec(1), Math.max(0.95, runSpeed));
        } else if (aloft && airTicks > 0 && !Rigging.active()) {
            // Coming into a wall in the air catches you on it by itself (like a ledge does): moving along
            // it at speed, you run it; facing into it, you cling. Another wall, or one a dash earned, again.
            Vec3d wall = wallNormal(p);
            boolean took = false;
            boolean earned = clingGrant > 0 && upDashed;
            if (wall != null && (earned ? wallAtHead(p, wall) : tallWall(p, wall)) && canCling(wall) && clock() > thrustGrace && !noLedge()) {
                Vec3d v = p.getVelocity();
                double hs = Math.hypot(v.x, v.z);
                Vec3d look = p.getRotationVec(1);
                double facing = new Vec3d(look.x, 0, look.z).normalize().dotProduct(wall);
                boolean forward = p.input.movementForward > 0.3f;
                // A run can start the moment you're off the ground (already alongside the wall as you jump);
                // a cling waits a few ticks (you jumped at it, not up beside it).
                if (forward && hs > 0.2 && Math.abs(v.x * wall.x + v.z * wall.z) / hs < 0.55 && !ranThisJump) {
                    startRun(p, wall);
                    took = true;
                } else if (airTicks > 3 && ((earned && v.y < 0.08) || (facing < -0.35 && (fresh || (doubled && forward && v.y < 0.08))))) {
                    cling(p, wall);
                    took = clinging();
                }
            }
            if (!took && fresh && !flipUsed) dodge(p);
            if (fresh) doubled = true;
        } else if (fresh && aloft && !flipUsed) {
            dodge(p);
            doubled = true;
        }
        if (p.isOnGround()) {
            clungThisJump = false;
            doubled = false;
            ranThisJump = false;
            upDashed = false;
            clingGrant = 0;
            lastCling = null;
        }
        pounce(mc, p);
        if (mc.world != null && mc.world.getTime() % 3 == 0) stars(mc);
        tethers(mc);
        while (KataClient.dodgeKey.wasPressed()) {
            // Held in a choke: the dodge is a slip out of it.
            if (Grip.held()) send(KataNet.STRUGGLE, 1, 0);
            else dodge(p);
        }
        // Held: the guard key drives an elbow back into them.
        boolean useNow = mc.options.useKey.isPressed() && mc.currentScreen == null;
        if (useNow && !useWas && Grip.held()) send(KataNet.STRUGGLE, 2, 0);
        useWas = useNow;
        if (dodgeQueued != 0 && secs(dodgeQueued) < 0.4f && cur == null && !charging && !recovering()) dodge(p);
        else if (dodgeQueued != 0 && secs(dodgeQueued) >= 0.4f) dodgeQueued = 0;
        dodgeStep(p);
        // The sense: guard tapped while someone's strike at you is marked and close: the counter.
        boolean senseUse = mc.options.useKey.isPressed() && mc.currentScreen == null;
        if (senseUse && !senseUseWas && free) senseCounter(p);
        senseUseWas = senseUse;
        counterTick(p);
        // Guard held while a strike's coming back from its last hit: straight into the guard, the recovery cut.
        if (free && cur != null && !cur.heavy() && mc.options.useKey.isPressed() && mc.currentScreen == null
            && nextHit >= cur.hits() && secs(curStart) > cur.contactOf(cur.hits() - 1) + 0.1f) {
            stanceTo(Fighting.end(cur, curStance));
            cur = null;
            lastEnd = clock();
        }
        guard = free && !Cover.active() && !juggled() && !Parkour.splatted() && !Grip.involved() && !net.pglol.kata.client.Move.winded() && mc.options.useKey.isPressed() && cur == null && !charging && !staggered() && !recovering() && clock() > brokenUntil;
        if (guard && target < 0) target = pick(p, 8, 50); // raising a guard locks onto whoever's in front
        // The guard covers the side of your stance (a left stance on the diamond guards the left); pressing
        // left or right while guarding turns it to that side instead; raised while pressing one, it's a
        // parry towards that side. Strikes coming in on the other side get round it.
        float sideIn = p.input.movementSideways;
        int gs = !guard ? 0 : sideIn > 0.3f ? 1 : sideIn < -0.3f ? 2 : Fighting.rightSide(stance) ? 2 : 1;
        if (guard != sentGuard || gs != guardSide) {
            sentGuard = guard;
            guardSide = gs;
            send(KataNet.GUARD, guard ? 1 | gs << 1 | (Math.abs(sideIn) > 0.3f ? 8 : 0) : 0, 0);
        }
        if (jolt > 0) jolt = Math.max(0, jolt - 0.05f);
        // A light landing on you doesn't stop a heavy you've started (you tank it); a heavy does (the
        // server sends that as a flinch).
        lastHurt = p.hurtTime;
        if (!free) pressing = charging = false;
    }

    /** Every frame: input timing (click or hold), the strike's progress, the camera on the opponent. */
    static void frame(MinecraftClient mc, float td, float dt) {
        advanceClock();
        ClientPlayerEntity p = mc.player;
        if (p == null) return;
        if (!airborne(p)) {
            airUsed = airLanded = false;
            airStrikes = 0;
        }
        // A kept press goes stale after a moment (it isn't fired long after you meant it).
        if (pendingLight && pendingSince != 0 && secs(pendingSince) > 0.35f && cur == null) {
            pendingLight = false;
            pendingSince = 0;
        }
        // The left button: released quickly, a light; held, a heavy winding up until it's let go.
        if (pressing) {
            boolean held = mc.options.attackKey.isPressed();
            // Held all the way: it goes by itself at full power (no letting go needed).
            if (held && charging && secs(chargeAt) >= Fighting.FULL_CHARGE) held = false;
            if (!held) {
                pressing = false;
                if (charging) {
                    charging = false;
                    send(KataNet.CHARGE, 0, 0);
                    float power = Math.min(1, secs(chargeAt) / Fighting.FULL_CHARGE);
                    // Still finishing the last strike (or the beat after it): it goes the moment it can.
                    if (cur != null || clock() < readyAt) pendingHeavy = power;
                    else begin(p, Deck.pick(row(p), true, 0), power);
                } else if (!pressFired) light(p);
                pressFired = false;
            } else if (charging && airborne(p) && !pressInAir) {
                // A charge from the ground doesn't carry into the air (no smash from a jump while holding).
                charging = false;
                pressing = false;
                send(KataNet.CHARGE, 0, 0);
            } else if (airborne(p) && pressInAir && secs(pressAt) >= Fighting.HEAVY_AFTER) {
                // Held in the air: the smash, straight away, cutting off whatever air strike was going.
                pressing = false;
                pendingLight = false;
                if (cur != null && cur.from() == Fighting.From.AIR) cur = null;
                readyAt = 0;
                begin(p, Deck.pick(Fighting.AIR, true, 0), 1);
            } else if (!charging && !grounding(p) && secs(pressAt) >= Fighting.HEAVY_AFTER && (cur == null || cur.from() != Fighting.From.AIR)) {
                // Held: the heavy starts charging now, even while the last strike finishes (the charge
                // isn't lost waiting for it), and goes as soon as it can. A light this same press started
                // (still winding up) is taken back: the hold was a heavy all along.
                if (pressFired && cur != null && !cur.heavy() && secs(curStart) < cur.contactOf(0)) {
                    net.pglol.kata.client.Move.stamina = Math.min(1, net.pglol.kata.client.Move.stamina + curCost);
                    cur = null;
                    lungeTicks = 0;
                    chain = Math.max(0, chain - 1);
                }
                pressFired = false;
                charging = true;
                pendingLight = false;
                chargeAt = clock();
                send(KataNet.CHARGE, 1, 0); // they see it building
            }
        }
        // Debug: the striking limb's path, as it goes.
        if (debug && cur != null && mc.world != null) {
            // (The limb itself is drawn as its hitbox: see HitDebug.)
            if (limbNow == null && mc.world.getTime() % 4 == 0) say("no limb to follow (your body isn't being drawn this frame)");
        }
        // The move in progress: each of its hits lands (on whatever it first touches), then it's done.
        if (cur != null) {
            float s = secs(curStart);
            if (nextHit < cur.hits()) {
                float c = cur.contactOf(nextHit);
                int early = -1;
                // Touching anyone, from early in the swing through the beat it holds at full extension:
                // the fist (or foot) along its path, and the whole forearm (or shin) as it is now.
                boolean drawn = limbNow != null;
                float late = c + (cur.heavy() ? 0.12f : 0.08f);
                if (drawn && s >= c - cur.contact() * 0.85f && s <= late) {
                    var others = nearby(p);
                    double r = cur.leg() ? 0.15 : 0.12; // a fist or shin's thickness, and a little
                    // The tip reaches a touch past the drawn fist or foot (a strike that visibly meets
                    // someone always counts).
                    Vec3d tip = limbMid != null && limbNow.squaredDistanceTo(limbMid) > 1e-6
                        ? limbNow.add(limbNow.subtract(limbMid).normalize().multiply(cur.leg() ? 0.16 : 0.13)) : limbNow;
                    Hitbox.Contact touch = limbPrev != null && limbPrev.squaredDistanceTo(limbNow) > 1e-6 ? Hitbox.sweep(others, td, limbPrev, tip, r) : null;
                    if (touch == null && limbMid != null) touch = Hitbox.sweep(others, td, limbMid, tip, r);
                    if (touch == null && limbMid != null && limbMidPrev != null) touch = Hitbox.sweep(others, td, limbMidPrev, limbMid, r); // the elbow (or knee) on its way
                    // The whole limb counts: the upper arm (or thigh) as it is now, shoulder (hip) to elbow (knee).
                    if (touch == null && limbMid != null && limbRoot != null && limbRoot.squaredDistanceTo(limbMid) > 1e-6) touch = Hitbox.sweep(others, td, limbRoot, limbMid, r + 0.02);
                    HitDebug.swing(p, cur, limbRoot, limbMid, tip, limbPrev, r, touch, others, td);
                    if (touch != null) {
                        lastPart = touch.hit().part();
                        early = touch.entity().getId();
                    }
                }
                // The hammer smash comes down on whoever's under you (anywhere close below or around).
                if (early < 0 && cur.from() == Fighting.From.AIR && cur.heavy() && s >= c) {
                    Entity under = null;
                    double best = 2.8;
                    for (Entity e : nearby(p)) {
                        double dy = e.getY() - p.getY(), dh = Math.hypot(e.getX() - p.getX(), e.getZ() - p.getZ());
                        if (dy > 1 || dy < -3.5 || dh > best) continue;
                        best = dh;
                        under = e;
                    }
                    if (under != null) {
                        early = under.getId();
                        lastPart = Fighting.Part.TORSO;
                    }
                }
                // Drawn (third person): it lands on a touch, or misses once the extension is over.
                // First person: at contact, along its line.
                if (early >= 0 || (drawn ? s > late : s >= c)) {
                    // Nothing touched by the drawn limb (a bent one, a hook or a knee, doesn't reach its full line): it
                    // still lands on whoever is right there along its line, in reach.
                    // (That line is only as long as the limb really got: no landing on someone it never came near.)
                    int hit = early >= 0 ? early : drawn ? lineStruck(mc, p, limbReach(p)) : struck(mc, p);
                    // An air strike at the one you're stringing (or a launcher at the one in front of you) lands
                    // whenever they're truly in that strike's reach: only a dodge (or, for the launcher, a guard)
                    // stops it. Their limp body twisting in the air never makes a strike that reached them miss.
                    if (hit < 0) hit = assured(p);
                    // Slipping it in a dodge: the limb passes through nothing (no crack, no hold), as the
                    // server will have it.
                    if (hit >= 0) {
                        React dg = DODGES.get(hit);
                        if (dg != null && secs(dg.at()) < (net.pglol.kata.Fighting.DODGE_IFRAMES + 5) / 20f) hit = -1;
                    }
                    boolean right = Fighting.rightLimb(cur, curStance, nextHit);
                    int packed = Fighting.id(cur) | (right ? 1 << 8 : 0) | (Math.round(curPower * 100) << 9) | (lastPart.ordinal() << 16) | (launcher ? 1 << 20 : 0) | (kickoff && cur.from() == Fighting.From.AIR ? 1 << 21 : 0);
                    // The kick-off: whatever it met, you spring back off it, up and away (space between you).
                    if (kickoff && cur.from() == Fighting.From.AIR) {
                        kickoff = false;
                        stringEnded = true; // that was the end of it: no more strikes till you land
                        stringEndedAt = clock();
                        pendingLight = false;
                        pendingHeavy = -1;
                        Vec3d back = Vec3d.fromPolar(0, p.getYaw()).multiply(-0.48);
                        p.setVelocity(back.x, 0.42, back.z);
                        hangUntil = 0;
                        airPullTicks = 0;
                        controlledUntil = clock() + 1_000_000_000L;
                    }
                    // Which side of them the limb as drawn actually came in on (the server blocks by that).
                    if (hit >= 0 && limbNow != null && mc.world.getEntityById(hit) instanceof LivingEntity hv)
                        packed |= (Contact.sideOf(hv, limbNow) > 0 ? 2 : 1) << 18;
                    send(KataNet.STRIKE, packed, hit);
                    HitDebug.sent(cur, hit, early >= 0);
                    if (hit < 0 && wallTouch(p, right)) {
                        // Into a wall: it stops the limb dead (a shorter hold than a body), and it rebounds.
                        float stop = stopOf(cur.heavy(), curPower) * 0.5f;
                        curStart += (long) (stop * 1e9);
                        freeze(p.getId(), stop);
                    }
                    if (hit >= 0) {
                        lastStruck = hit;
                        lastStruckAt = clock();
                        if (target >= 0 && hit != target && !Corpses.is(hit)) target = hit; // caught someone else: now it's them
                    }
                    if (debug && hit < 0 && drawn) {
                        // A player right beside you that the limb didn't touch: say so (dev build), so a miss is never a mystery.
                        for (Entity e : nearby(p)) {
                            if (e instanceof PlayerEntity && e.squaredDistanceTo(p) < 2.2 * 2.2) {
                                say("your " + cur.name() + " didn't touch " + e.getName().getString() + " (" + String.format("%.1f", e.distanceTo(p)) + " blocks away)");
                                break;
                            }
                        }
                    }
                    if (debug) {
                        Entity he = hit >= 0 ? p.getWorld().getEntityById(hit) : null;
                        say("strike " + cur.name() + " (" + (drawn ? "limb touch" : "first-person line") + "): "
                            + (he != null ? "touched " + he.getName().getString() + " " + lastPart : "touched nobody" + (drawn ? "" : "")) + ", nearby " + nearby(p).size());
                    }
                    nextHit++;
                    if (hit >= 0 && cur.from() == Fighting.From.AIR) airLanded = true;
                    // It lands: the strike holds still for a moment (the impact), longer for a heavy.
                    if (hit >= 0) {
                        // The hit stop: a heavy holds on contact longer the more it was charged.
                        float stop = stopOf(cur.heavy(), curPower);
                        curStart += (long) (stop * 1e9);
                        // Both bodies hold still for it, and you stop where you are (you don't skate on through them).
                        // You hold on it; they don't: their body takes the blow the frame it lands (not after
                        // the server has heard of it, not after the hold), so the impact reads as the impact.
                        freeze(p.getId(), stop);
                        lungeConnect(p);
                        if (cur.path() == Path.DROPKICK) {
                            // Both feet into them: the body stops on them and springs back off (you don't sail on
                            // past the one you kicked; you land short of them, facing them).
                            Entity kt = p.getWorld().getEntityById(hit);
                            Vec3d away = kt != null ? p.getPos().subtract(kt.getPos()).multiply(1, 0, 1) : Vec3d.fromPolar(0, p.getYaw()).multiply(-1);
                            away = away.lengthSquared() > 1e-4 ? away.normalize() : Vec3d.fromPolar(0, p.getYaw()).multiply(-1);
                            p.setVelocity(away.x * 0.32, 0.3, away.z * 0.32);
                            hopping = false;
                            airPullTicks = 0;
                            controlledUntil = clock() + 800_000_000L;
                        }
                        if (p.isOnGround() && cur.from() != Fighting.From.AIR) pushOn(hit, cur, stop);
                        predictHit(mc, p, hit, packed, right, stop);
                        // The view kicks the way the strike went: a hook from the right swings it left, a
                        // straight or a kick drives it in.
                        ImpactFrames.jolt(joltYaw(cur, right, true), joltPitch(cur, true), cur.heavy() ? 0.6f + 0.6f * curPower : launcher ? 0.85f : 0.45f); // (the launcher lands like a heavy)
                        // Landing it gives back half of what it cost (the first contact only).
                        // (Fighting well keeps you in it: three quarters back, and a little more breath besides.)
                        if (!curLanded) net.pglol.kata.client.Move.stamina = Math.min(1, net.pglol.kata.client.Move.stamina + curCost * 0.75f + 0.02f);
                        curLanded = true;
                    }
                    if (smashDive) {
                        smashDive = false;
                        smashLanding = true;
                        hangUntil = 0;
                        Vec3d v = p.getVelocity();
                        p.setVelocity(v.x * 0.3, -0.9, v.z * 0.3); // down after them
                    }
                    // A rising strike lifts you with it.
                    // The launcher's uppercut: the whole body drives up through it, the feet coming off the floor with
                    // the blow (a real jump behind the power), then down again under them.
                    if (launcher && hit >= 0) {
                        // The launcher landed: you go up after them on your own (no second press), a beat
                        // behind, rising to meet them where they hang, for the string.
                        followAt = clock();
                        followWho = hit;
                    } else if (cur.path() == Path.UPPER && (cur.heavy() || launcher) && p.isOnGround()) p.addVelocity(0, 0.3, 0);
                }
            }
            // Hit-confirm: a strike that landed flows into the next one pressed for, through its own recovery
            // (the body's already moving on): the string reads as one motion, not a list of moves.
            boolean flow = curLanded && pendingLight && nextHit >= cur.hits() && !cur.heavy() && s >= cur.length() * 0.68f;
            if (s >= cur.length() || flow) {
                stanceTo(Fighting.end(cur, curStance));
                // A beat before the next: longer after a heavy, longer still after a miss (none flowing on a hit).
                readyAt = flow ? clock() : clock() + (long) (((cur.heavy() ? 0.12 : 0.04) + (curLanded ? 0 : 0.05)) * 1e9);
                cur = null;
                lastEnd = clock();
            }
        }
        // A heavy let go of while the last strike was finishing: now.
        if (cur == null && pendingHeavy >= 0 && clock() >= readyAt) {
            float pw = pendingHeavy;
            pendingHeavy = -1;
            begin(p, Deck.pick(row(p), true, 0), pw);
        }
        // The next in the chain, pressed during the last, goes as soon as the beat between them is over.
        if (cur == null && pendingLight && clock() >= readyAt) {
            pendingLight = false;
            light(p);
        }
        // Locked on: the camera holds them.
        Entity t = targetEntity(mc);
        if (t == null) return;
        Vec3d to = t.getLerpedPos(td).add(0, t.getHeight() * 0.7, 0).subtract(p.getCameraPosVec(td));
        float yaw = (float) Math.toDegrees(Math.atan2(-to.x, to.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(to.y, Math.hypot(to.x, to.z)));
        float k = 1 - (float) Math.exp(-dt * 12);
        float ny = p.getYaw() + MathHelper.wrapDegrees(yaw - p.getYaw()) * k;
        float np = MathHelper.clamp(p.getPitch() + (pitch + 8 - p.getPitch()) * k, -60, 60);
        p.setYaw(ny);
        p.setPitch(np);
        p.prevYaw = ny;
        p.prevPitch = np;
    }

    /** The deck row to throw from: the air if you're off the ground, else your stance. */
    private static int row(ClientPlayerEntity p) {
        return airborne(p) ? Fighting.AIR : stance;
    }

    // ---- guiding the view: turns asked for (squaring up to someone, a lunge's aim, swinging round onto a
    // ledge) are eased in a little every frame, never stepped in a tick ----

    private static float guidePending;
    private static long guideAt;

    /** Turn the view (and body) this many degrees, smoothly over the next few frames. */
    static void guide(float degrees) {
        guidePending = MathHelper.clamp(guidePending + degrees, -200, 200);
    }

    /** Every frame: the next bit of any guided turn. */
    static void guideFrame() {
        long now = System.nanoTime();
        float dt = guideAt == 0 ? 0.016f : MathHelper.clamp((now - guideAt) / 1e9f, 0.001f, 0.1f);
        guideAt = now;
        var p = MinecraftClient.getInstance().player;
        if (p == null || Math.abs(guidePending) < 0.01f) {
            guidePending = 0;
            return;
        }
        float step = guidePending * (1 - (float) Math.exp(-dt * 12));
        guidePending -= step;
        p.setYaw(p.getYaw() + step);
        p.prevYaw += step;
        p.setBodyYaw(p.getBodyYaw() + step);
        p.prevBodyYaw += step;
    }

    /** Left button pressed. True when Kata handles it (bare fists). */
    public static boolean attack() {
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        if (p == null) return false;
        if (limp(p)) return true; // a limp body throws nothing (and doesn't swing either)
        if (KitClient.working()) {
            // At work: a block is mined; a click at someone ends the work and it's a punch again.
            var t = MinecraftClient.getInstance().crosshairTarget;
            if (!(t instanceof net.minecraft.util.hit.EntityHitResult)) return false;
            KitClient.send(net.pglol.kata.Kit.WORK, 0, 0);
            KitClient.working = false;
        }
        if (juggled() || Parkour.splatted()) return true; // knocked up in their string (or stuck on a wall): nothing to throw
        if (Cover.active()) Cover.exit(p); // out from cover with the strike
        if (!fists(p) && !Grip.involved()) return false;
        if (Grip.click(p)) return true; // a grab (guard up and a click), or in a hold the hold's
        // Coming out of a dodge: not lost, it goes the moment you can.
        if (recovering() && !guard) {
            pendingLight = true;
            return true;
        }
        if (guard || staggered() || flinching() || concussed(p)) return true; // hands up, off balance or reeling: nothing to throw
        pressing = true;
        pressAt = clock();
        pressInAir = airborne(p); // a smash comes only from a press made in the air
        // The light goes on the press itself, not on letting go (no waiting to see if it's a hold). Held
        // on past that, it becomes the heavy's wind-up instead (see the charge below).
        pressFired = false;
        if (cur == null && !charging && clock() >= readyAt) {
            light(p);
            pressFired = cur != null;
        }
        return true;
    }

    private static void light(ClientPlayerEntity p) {
        if (staggered()) return;
        // A heavy being held or waiting to go: this press is the heavy's, not another light.
        if (charging || pendingHeavy >= 0) {
            pendingLight = false;
            return;
        }
        if (cur != null) {
            // Pressed during a strike: the next in the chain follows straight on (not across ground and air).
            // (A flying kick is the exception: it carries straight on into the air row, an aerial assault.)
            // Any press during it is kept (never dropped for being early).
            if ((cur.from() == Fighting.From.AIR) == airborne(p) || (hopping && Fighting.flip(cur) != 2)) pendingLight = true;
            return;
        }
        if (clock() < readyAt) {
            pendingLight = true; // too soon: it goes on the beat
            return;
        }
        // Off a sprint on the ground: the running thrust, once (a way in, not a flurry). It doesn't lock
        // on; it bends onto anyone close ahead, or goes straight.
        if (p.isSprinting() && p.isOnGround() && !airborne(p)) {
            if (clock() < thrustReadyAt) return; // not again straight away: no spamming it
            thrustReadyAt = clock() + 1_100_000_000L;
            runThrustSpeed = p.getVelocity().horizontalLength();
            chain = 0;
            begin(p, Fighting.RUN_THRUST, 1);
            pendingLight = false;
            if (cur == Fighting.RUN_THRUST) p.setSprinting(false); // the run ends in the punch
            return;
        }
        // Space with the click, on your feet: the launcher. An uppercut (or a rising kick) from the ground that
        // sends them up off theirs, planted, for you to jump up after and string them.
        MinecraftClient lmc = MinecraftClient.getInstance();
        if ((lmc.options.jumpKey.isPressed() || secs(jumpDeferAt) < 0.25f) && p.isOnGround()) {
            Move lm = launcherMove();
            if (lm != null) {
                jumpDeferAt = 0; // the space was the launcher's: no jump after it
                launcherNext = true;
                chain = 0;
                begin(p, lm, 1);
                if (cur == lm) {
                    pendingLight = false;
                    return;
                }
                launcherNext = false;
            }
        }
        retarget(p);
        if (secs(lastEnd) > 0.55f) chain = 0;
        begin(p, Deck.pick(row(p), false, chain), 1);
        chain++;
    }

    private static boolean useWas;

    /** When another heavy can go. */
    private static long heavyReadyAt;

    /** When the running thrust can go again, and how fast you were running into it. */
    private static long thrustReadyAt;
    private static double runThrustSpeed;

    private static long lastBegin;

    private static void begin(ClientPlayerEntity p, Move m, float power) {
        lastBegin = clock();
        launcher = launcherNext;
        launcherNext = false;
        // Holding on to something: the strike that fits it (a swing kick hanging, nothing that leaves a rope).
        if (Rigging.active()) {
            m = Rigging.adapt(m);
            if (m == null) return;
        }
        if (flinching()) return; // reeling from a hit: block or parry, not throw
        if (grounding(p)) return; // the air string's over: nothing more till your feet are down
        if (m == null || staggered()) return;
        // In the air only air moves; on the ground none of them.
        if ((m.from() == Fighting.From.AIR) != airborne(p)) {
            // Pressed right on the leap or the landing: kept for the moment it fits, not lost.
            if (!m.heavy()) {
                pendingLight = true;
                pendingSince = clock();
            }
            return;
        }
        if (m.from() == Fighting.From.AIR) {
            if (airUsed && !airLanded && !m.heavy()) return; // one per jump, unless the last one landed (the smash always can)
            // Three to a string (the three air slots); the third is the kick-off: a backflip kick (or a
            // corkscrew, a whirl kick) that drives them away out of it and springs you back off them.
            if (!m.heavy() && airStrikes >= 3) return;
            kickoff = false;
            if (!m.heavy() && airStrikes == 2) {
                Move fin = kickoffMove();
                if (fin != null) m = fin;
                kickoff = true;
            }
            if (!m.heavy()) airStrikes++;
            airUsed = true;
            airLanded = false;
        }
        if (clock() < readyAt) return;
        // A beat between heavies (the server keeps to it too): no chaining them to bury a guard.
        if (m.heavy() && m.from() != Fighting.From.AIR && clock() < heavyReadyAt) return;
        if (net.pglol.kata.client.Move.winded()) return; // out of breath: nothing behind it
        if (m.heavy() && m.from() != Fighting.From.AIR) heavyReadyAt = clock() + 1_250_000_000L;
        // Breath: a light costs a little, a heavy a good deal more (the harder it's charged, the more).
        float cost = m.heavy() ? 0.12f + 0.1f * Math.max(0.3f, power) : m.from() == Fighting.From.AIR ? 0.04f : 0.05f;
        net.pglol.kata.client.Move.stamina = Math.max(0, net.pglol.kata.client.Move.stamina - cost); net.pglol.kata.client.Move.exert();
        curCost = cost;
        cur = m;
        curLanded = false;
        curStance = stance;
        curPower = m.heavy() ? Math.max(0.3f, power) : 1;
        curStart = clock();
        // A ground heavy: the hold was its wind-up (the load shown while charging), so it goes from
        // there straight through to the hit, not winding up all over again.
        // (A spinning one keeps its whole turn: the spin is timed from the start; other kicks skip less.)
        if (m.heavy() && m.from() != Fighting.From.AIR && !m.turns()) curStart -= (long) (m.contact() * (m.leg() ? 0.3f : 0.6f) * 1e9);
        nextHit = 0;
        limbNow = limbPrev = limbMid = limbMidPrev = limbRoot = null;
        if (m.heavy()) {
            chain = 0;
            pendingLight = false; // a light queued before the hold doesn't follow the heavy
        }
        boolean right = Fighting.rightLimb(m, stance, 0);
        // A spinning strike turns you as you throw it, its side leading the turn.
        if (m.turns()) {
            SPIN.put(p.getId(), spinDir(m, right));
            SPIN_AT.put(p.getId(), spinContact(m, right));
            stanceTo(Fighting.end(m, stance));
        }
        // Anyone it's aimed at sees it coming.
        Entity t = targetEntity(MinecraftClient.getInstance());
        send(KataNet.WINDUP, Fighting.id(m) | (right ? 1 << 8 : 0), t != null ? t.getId() : -1);
        // The body behind it: a step in on the ground; in the air, the lunge the move flies on.
        Vec3d f = Vec3d.fromPolar(0, p.getYaw());
        if (m.from() == Fighting.From.AIR) {
            Vec3d v = p.getVelocity();
            if (m.heavy() && m.path() == Path.DROPKICK) {
                // A flying dropkick: both feet driven on along the way you're flying (or looking), the
                // speed kept and a little more; it comes down on its own arc, not dragged to the floor.
                Vec3d look = Vec3d.fromPolar(0, p.getYaw());
                double hs = Math.hypot(v.x, v.z);
                Vec3d along = hs > 0.15 ? new Vec3d(v.x / hs, 0, v.z / hs).lerp(look, 0.5).normalize() : look;
                double sp = Math.max(hs * 1.15, 0.55);
                p.setVelocity(along.x * sp, Math.max(v.y, 0.08), along.z * sp);
            } else if (m.heavy()) {
                // The smash: a hitch at the top, then down with it.
                p.setVelocity(v.x * 0.3, Math.max(v.y, 0.12), v.z * 0.3);
                smashDive = true;
            } else {
                // Air strikes keep you up and drift you in to stay on them.
                // Pulled in to who you're stringing (or locked on to, or right in front of you), to just inside
                // a punch's reach, and up or down to their height.
                // Steered through the whole strike (see airSteer): onto the spot where this limb meets
                // them, timed to arrive as it lands.
                Entity tg = heldByMe(p);
                if (tg == null) tg = targetEntity(MinecraftClient.getInstance());
                // Whoever you were just hitting (flying on from it): them again.
                if (tg == null && lastStruck >= 0 && secs(lastStruckAt) < 1.5f) tg = p.getWorld().getEntityById(lastStruck);
                if (tg == null) tg = softTarget(p, m);
                if (tg == null) tg = airTargetOf(p);
                airTarget = tg != null ? tg.getId() : -1;
                airPullTicks = (int) Math.ceil(m.length() * 20) + 1;
            }
        } else if (p.isOnGround()) {
            startLunge(p, m);
            // A flying kick: up off the floor with it (it floats at the top, see lungeTick).
            float hop = launcher ? 0 : Fighting.hop(m); // (the launcher stays planted)
            if (hop > 0 && !m.heavy() && pressing) {
                // Thrown on the press: it only leaves the ground once the press is plainly a light (let go),
                // so a hold that turns into a heavy charges on the ground, not mid-hop.
                pendingHop = hop;
                pendingHopMove = m;
            } else if (hop > 0) {
                Vec3d v = p.getVelocity();
                if (Fighting.flip(m) == 2) hop *= 0.72f; // over forwards: just enough to turn over, then down on them
                p.setVelocity(v.x, hop * (m.heavy() ? 0.85f + 0.15f * curPower : 1), v.z);
                p.setOnGround(false);
                hopping = true;
                floated = false;
            }
        }
    }

    // ---- the lunge: every ground strike carries the body in behind it ----

    /** Ticks of the lunge left, how far it still has to carry you, which way, and who it's carrying you at. */
    private static int lungeTicks;
    private static double lungeLeft;
    private static Vec3d lungeDir = Vec3d.ZERO;
    private static int lungeAt = -1;
    /** In a flying kick (sprung off the floor by it), and whether it has reached the float at its top yet. */
    private static boolean hopping, floated;
    /** A light's hop waiting for its press to be let go (see begin). */
    private static float pendingHop;
    private static Move pendingHopMove;

    /**
     * A strike drives you forward through its startup (Absolver's skating): half a block to a block and a
     * half, more for a heavy the longer it was held. With someone in front of you it's soft-locked onto
     * them and scaled so the strike lands just in front of them, never running into their body.
     */
    private static void startLunge(ClientPlayerEntity p, Move m) {
        Entity tg = targetEntity(MinecraftClient.getInstance());
        if (tg == null) tg = lungeTarget(p);
        Vec3d f = Vec3d.fromPolar(0, p.getYaw());
        double max = (m.heavy() ? 1.0 + 0.9 * curPower : m.leg() ? 0.95 : 0.9) * Fighting.lungeScale(m);
        if (m == Fighting.RUN_THRUST) {
            // The run carries into it: further the faster you came, drawn onto who's close (within a couple
            // of blocks and a narrow cone), otherwise a straight drive on.
            max = 1.6 + MathHelper.clamp(runThrustSpeed * 4, 0, 1.2);
            Entity near = lungeTarget(p);
            tg = near != null && near.distanceTo(p) < 3.6 ? near : null;
            if (tg == null) {
                lungeDir = f;
                lungeLeft = max * 0.8;
                lungeAt = -1;
                lungeTurn = 1;
                lungeTicks = Math.max(3, Math.round(m.contactOf(0) * 20 * 0.9f));
                lungeTotal = lungeTicks;
                return;
            }
        }
        if (Fighting.hop(m) > 0) max += 0.5; // a flying kick covers ground
        // Free flow: in the thick of it (you've just landed one, or someone's coming at you), a strike thrown at
        // someone further off carries you across to them: one fluid line through a crowd, strike to strike.
        int crowd = crowd(p);
        if (!m.heavy() && m != Fighting.RUN_THRUST && crowd >= 2 && p.isOnGround() && (secs(lastStruckAt) < 1.6f || threatFromOther(p, tg))) {
            Entity far = flowTarget(p);
            if (far != null) {
                double fd = far.getPos().subtract(p.getPos()).horizontalLength();
                if (fd > 2.4 && fd < 6 && (tg == null || tg.distanceTo(p) > fd + 0.5 || tg == far)) {
                    tg = far;
                    max = Math.max(max, fd - (m.leg() ? 1.45 : 1.15));
                    Afterimages.dodge(p.getId()); // the blur of it
                }
            }
        }
        // One on one: a strike steps you in, it doesn't fly you across to them (closing distance is your feet's job).
        if (crowd < 2 && m != Fighting.RUN_THRUST) max = Math.min(max, m.heavy() ? 0.85 : 0.55);
        lungeTurn = Math.min(1.4f, Fighting.lungeScale(m));
        double stop = m.leg() ? 1.45 : 1.15; // centre to centre where the limb lands at full extension
        if (tg != null) {
            Vec3d to = tg.getPos().subtract(p.getPos()).multiply(1, 0, 1);
            double d = to.length();
            lungeDir = d > 1e-3 ? to.multiply(1 / d) : f;
            lungeLeft = MathHelper.clamp(d - stop, 0, max);
            lungeAt = tg.getId();
        } else {
            lungeDir = f;
            lungeLeft = max * 0.45; // nobody there: a short step in, not a charge at the air
            lungeAt = -1;
        }
        // Front-loaded: most of the distance is covered in the first ticks (a snap in, not a glide).
        lungeTicks = Math.max(2, Math.round(m.contactOf(0) * 20 * 0.7f));
        lungeTotal = lungeTicks;
    }

    // ---- who you're on, in a crowd ----

    /** The last one to come at you (strike landed or thrown), and when. */
    private static int lastAttacker = -1;
    private static long lastAttackedAt;

    private static void noteAttackers(ClientPlayerEntity p) {
        for (Threat t : threats(p)) if (t.left() < 0.12f) {
            lastAttacker = t.e().getId();
            lastAttackedAt = clock();
        }
    }

    /**
     * Locked on, a strike goes where you mean it: pushing a way (W/A/S/D, against where you look) at someone
     * else there, it goes to them (and free flow carries you over); with no way pushed, if the one you're on
     * isn't pressing you and someone else just came at you, it goes to that one. The lock follows.
     */
    private static void retarget(ClientPlayerEntity p) {
        if (target < 0 || p.input == null) return;
        float f = p.input.movementForward, s = p.input.movementSideways;
        if (Math.abs(f) + Math.abs(s) > 0.3f) {
            Vec3d look = Vec3d.fromPolar(0, p.getYaw());
            Vec3d way = look.multiply(f).add(new Vec3d(look.z, 0, -look.x).multiply(s)).normalize();
            Entity best = null;
            double bestScore = 1e9;
            for (Entity e : p.getWorld().getOtherEntities(p, p.getBoundingBox().expand(7.5))) {
                if (!fighter(e) || e.getId() == target) continue;
                Vec3d to = e.getPos().subtract(p.getPos()).multiply(1, 0, 1);
                double d = to.length();
                if (d > 7.5 || d < 1e-3) continue;
                double dot = to.dotProduct(way) / d;
                if (dot < 0.72) continue; // within about 45 degrees of the way pushed
                double score = d * (1.8 - dot);
                if (score < bestScore) {
                    bestScore = score;
                    best = e;
                }
            }
            // (Only if they're more that way than the one you're on already.)
            Entity cur0 = p.getWorld().getEntityById(target);
            if (best != null && (cur0 == null || cur0.getPos().subtract(p.getPos()).multiply(1, 0, 1).normalize().dotProduct(way) < 0.72)) {
                target = best.getId();
                return;
            }
        }
        Entity on = p.getWorld().getEntityById(target);
        boolean pressing = false;
        for (Threat t : threats(p)) if (t.e().getId() == target) pressing = true;
        if (lastAttacker >= 0 && lastAttacker != target && secs(lastAttackedAt) < 1.5f && !pressing && (on == null || on.distanceTo(p) > 3.2)) {
            Entity a = p.getWorld().getEntityById(lastAttacker);
            if (fighter(a) && a.distanceTo(p) < 6) target = lastAttacker;
        }
    }

    /** The next one to be on: whoever's coming at you soonest, else the nearest fighter close by. -1 if nobody. */
    private static int nextTarget(ClientPlayerEntity p, int not) {
        for (Threat t : threats(p)) if (t.e().getId() != not) return t.e().getId();
        Entity best = null;
        double bd = 10;
        for (Entity e : p.getWorld().getOtherEntities(p, p.getBoundingBox().expand(10))) {
            if (!fighter(e) || e.getId() == not) continue;
            double d = e.distanceTo(p);
            if (d < bd) {
                bd = d;
                best = e;
            }
        }
        return best == null ? -1 : best.getId();
    }

    private static boolean fighter(Entity e) {
        return e != null && e.isAlive() && !Corpses.is(e.getId()) && (e instanceof PlayerEntity && !e.isSpectator() || e instanceof net.pglol.kata.Dummy dd && dd.inFight());
    }

    /** How many fighters (players, dummies) are about you, within 8 blocks: two or more is a crowd. */
    private static int crowd(ClientPlayerEntity p) {
        int n = 0;
        for (Entity e : p.getWorld().getOtherEntities(p, p.getBoundingBox().expand(8))) {
            if (!(e instanceof PlayerEntity || e instanceof net.pglol.kata.Dummy) || !e.isAlive() || e.isSpectator() || Corpses.is(e.getId())) continue;
            if (Math.abs(e.getY() - p.getY()) > 3) continue;
            n++;
        }
        return n;
    }

    /** Someone other than who you're on is coming at you right now (free flow answers them). */
    private static boolean threatFromOther(ClientPlayerEntity p, Entity on) {
        for (Threat t : threats(p)) if (on == null || t.e().getId() != on.getId()) return true;
        return false;
    }

    /** Free flow's target: the nearest fighter within 7.5 blocks, close to where you look, on your level. */
    private static Entity flowTarget(ClientPlayerEntity p) {
        Vec3d look = Vec3d.fromPolar(0, p.getYaw());
        Entity best = null;
        double bestScore = 1e9;
        for (Entity e : p.getWorld().getOtherEntities(p, p.getBoundingBox().expand(7.5))) {
            if (!(e instanceof LivingEntity) || !e.isAlive() || e instanceof ArmorStandEntity || e.isSpectator() || Corpses.is(e.getId())) continue;
            if (!(e instanceof PlayerEntity || e instanceof net.pglol.kata.Dummy)) continue;
            Vec3d to = e.getPos().subtract(p.getPos()).multiply(1, 0, 1);
            double d = to.length();
            if (d > 7.5 || d < 1e-3 || Math.abs(e.getY() - p.getY()) > 1.6) continue;
            double dot = to.dotProduct(look) / d;
            if (dot < 0.82) continue; // within about 35 degrees
            double score = d * (1.6 - dot);
            if (score < bestScore) {
                bestScore = score;
                best = e;
            }
        }
        return best;
    }

    private static int lungeTotal;
    private static float lungeTurn = 1;

    /** Who a strike throws you at with nobody locked: the nearest in a wide cone ahead, a little out of reach too. */
    private static Entity lungeTarget(ClientPlayerEntity p) {
        Vec3d look = Vec3d.fromPolar(0, p.getYaw());
        Entity best = null;
        double bestD = Fighting.REACH + 2.2;
        for (Entity e : p.getWorld().getOtherEntities(p, p.getBoundingBox().expand(bestD))) {
            if (!(e instanceof LivingEntity) || !e.isAlive() || e instanceof ArmorStandEntity || e.isSpectator()) continue;
            Vec3d to = e.getPos().subtract(p.getPos()).multiply(1, 0, 1);
            double d = to.length();
            if (d > bestD || d < 1e-3 || to.dotProduct(look) / d < 0.5) continue; // within 60 degrees
            if (Math.abs(e.getY() - p.getY()) > 2.2) continue;
            best = e;
            bestD = d;
        }
        return best;
    }

    /** In the air, nobody locked: whoever's ahead where you look (up or down too), within a few blocks. */
    private static Entity airTargetOf(ClientPlayerEntity p) {
        Vec3d look = p.getRotationVec(1), eye = p.getEyePos();
        Entity best = null;
        double bestScore = 1e9;
        for (Entity e : p.getWorld().getOtherEntities(p, p.getBoundingBox().expand(5))) {
            if (!(e instanceof LivingEntity) || !e.isAlive() || e instanceof ArmorStandEntity || e.isSpectator()) continue;
            Vec3d to = e.getPos().add(0, e.getHeight() * 0.6, 0).subtract(eye);
            double d = to.length();
            if (d > 5 || d < 1e-3) continue;
            double dot = to.dotProduct(look) / d;
            if (dot < 0.55) continue; // within about 55 degrees of the look
            double score = d * (2 - dot);
            if (score < bestScore) {
                bestScore = score;
                best = e;
            }
        }
        return best;
    }

    /** An air strike's pull towards who it's at: where the velocity's going, and for how many more ticks. */
    private static int airPullTicks, airTarget = -1;

    /**
     * An air strike, each tick: where the body must be for this limb to meet them (its reach out from
     * the body, at the height it strikes), and the speed that gets it there exactly as the hit lands,
     * blended into the speed it has (momentum carries, then bends onto them). The body turns onto them
     * as it goes, so the limb comes in on their line. After the hit: held just there, in reach for the
     * next one. Nobody to hit: your own momentum, held up a little.
     */
    private static void airSteer(ClientPlayerEntity p) {
        Vec3d v = p.getVelocity();
        Entity tg = airTarget >= 0 && p.getWorld() != null ? p.getWorld().getEntityById(airTarget) : null;
        if (tg == null) {
            tg = heldByMe(p);
            if (tg == null && lastStruck >= 0 && secs(lastStruckAt) < 1.5f && p.getWorld() != null) tg = p.getWorld().getEntityById(lastStruck);
            if (tg != null) airTarget = tg.getId();
        }
        if (tg == null) {
            tg = airTargetOf(p);
            if (tg != null) airTarget = tg.getId();
        }
        if (tg == null || !tg.isAlive() || tg.squaredDistanceTo(p) > 7 * 7) {
            // No one to go after: the strike still drives you on the way you face (an air strike has force).
            Vec3d f = Vec3d.fromPolar(0, p.getYaw());
            p.setVelocity(MathHelper.lerp(0.35, v.x, f.x * 0.38), Math.max(v.y, -0.08), MathHelper.lerp(0.35, v.z, f.z * 0.38));
            return;
        }
        // Where they'll be when this one lands (they're flying on from the last): led, not chased.
        int i0 = Math.min(nextHit, cur.hits() - 1);
        float left0 = Math.max(0, cur.contactOf(i0) - secs(curStart));
        Vec3d tgV = tg.getPos().subtract(tg.prevX, tg.prevY, tg.prevZ);
        Vec3d tgAt = tg.getPos().add(tgV.multiply(Math.min(8, left0 * 20) * 0.8));
        Vec3d flat = tgAt.subtract(p.getPos()).multiply(1, 0, 1);
        double d = flat.length();
        Vec3d dir = d > 1e-3 ? flat.multiply(1 / d) : Vec3d.fromPolar(0, p.getYaw());
        // How far out the limb reaches at contact, from the body's middle to theirs.
        double reach = cur.leg() ? 1.25 : 0.95;
        // Punches at their head and chest, kicks from a little above (the leg comes up from the hip).
        double wantY = tgAt.y + (cur.leg() ? 0.05 : 0.2);
        // On their feet (the launcher, or jumping in at them): from just above their height, rising, not
        // pulled down onto the floor (that would land you and end it).
        if (tg.isOnGround()) wantY = Math.max(p.getY(), tgAt.y + 0.45);
        Vec3d want = new Vec3d(tgAt.x - dir.x * reach, wantY, tgAt.z - dir.z * reach);
        int i = Math.min(nextHit, cur.hits() - 1);
        float left = cur.contactOf(i) - secs(curStart);
        boolean after = nextHit >= cur.hits() || left < 0;
        int ticks = after ? 3 : Math.max(1, Math.round(left * 20));
        Vec3d need = want.subtract(p.getPos()).multiply(1.0 / ticks);
        // Fast enough to close and to keep up with them as the last hit sends them (the second and last of a
        // string chase a flying body), never so fast it sails past: the spot is short of them, not through them.
        double hs = Math.hypot(need.x, need.z), cap = MathHelper.clamp(Math.hypot(tgV.x, tgV.z) + 0.4, 0.6, 1.15);
        if (hs > cap) need = new Vec3d(need.x * cap / hs, need.y, need.z * cap / hs);
        // Gravity takes some of each tick back: allowed for, so the height is met, not fallen short of.
        double vy = MathHelper.clamp(need.y + 0.04, -0.4, 0.38);
        if (after) vy = Math.max(vy, -0.06);
        // After it lands: the follow-through carries you on after them (the same way they went), ready for
        // the next, rather than stopping dead where you hit them.
        if (after) need = need.add(new Vec3d(tgV.x, 0, tgV.z).multiply(0.5));
        double k = after ? 0.45 : 0.75;
        p.setVelocity(MathHelper.lerp(k, v.x, need.x), MathHelper.lerp(k, v.y, vy), MathHelper.lerp(k, v.z, need.z));
        // Square up to them (a little each tick, never a snap), unless locked on (then the view is theirs).
        if (target < 0) {
            float wantYaw = (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
            float diff = MathHelper.wrapDegrees(wantYaw - p.getYaw());
            if (Math.abs(diff) < 100) {
                guide(MathHelper.clamp(diff * 0.3f, -14, 14));
            }
        }
    }

    private static void lungeTick(ClientPlayerEntity p) {
        if (airPullTicks > 0) {
            airPullTicks--;
            if ((p.isOnGround() && secs(launchAt) > 0.2f) || cur == null || cur.from() != Fighting.From.AIR || cur.heavy() || frozen(p)) {
                if ((p.isOnGround() && secs(launchAt) > 0.2f) || cur == null) airPullTicks = 0;
            } else airSteer(p);
        }
        // A flying kick: up off the floor, then it hangs at the top (nearly weightless) through the kick.
        if (hopping) {
            if (cur == null || p.isOnGround() && !floatJustStarted(p)) hopping = false;
            else if (Fighting.flip(cur) == 2) {
                // The somersault heel: no hanging at the top; the heel drives down on them.
                floated = true;
                if (secs(curStart) >= cur.contact() * 0.8f && p.getVelocity().y > -0.5) p.setVelocity(p.getVelocity().x, -0.5, p.getVelocity().z);
            } else if (!floated && p.getVelocity().y < 0.06) {
                floated = true;
                float left = cur.length() - secs(curStart);
                hangUntil = Math.max(hangUntil, clock() + (long) (MathHelper.clamp(left * 0.5f, 0.12f, 0.32f) * 1e9)); // a beat at the top, not a slow drift
            }
        }
        if (lungeTicks <= 0) return;
        boolean air = hopping;
        if (cur == null || !(p.isOnGround() || air) || frozen(p)) {
            if (cur == null || !(p.isOnGround() || air)) lungeTicks = 0;
            return;
        }
        Entity tg = lungeAt >= 0 && p.getWorld() != null ? p.getWorld().getEntityById(lungeAt) : null;
        if (tg != null) {
            // Magnetism: the body turns in onto them a little each tick (never a snap), and the lunge
            // follows if they step aside.
            Vec3d to = tg.getPos().subtract(p.getPos()).multiply(1, 0, 1);
            double d = to.length();
            if (d > 1e-3) {
                lungeDir = lungeDir.multiply(0.6).add(to.multiply(0.4 / d)).normalize();
                if (target < 0) {
                    float want = (float) Math.toDegrees(Math.atan2(-to.x, to.z));
                    float diff = MathHelper.wrapDegrees(want - p.getYaw());
                    if (Math.abs(diff) < 75) {
                        guide(MathHelper.clamp(diff * 0.55f * lungeTurn, -18 * lungeTurn, 18 * lungeTurn));
                    }
                }
            }
            if (d < (cur.leg() ? 1.4 : 1.1)) lungeLeft = 0; // there: no further, or you'd be in them
        }
        // Front-loaded: the first tick takes the biggest share (a burst), tailing off into the strike.
        int done = lungeTotal - lungeTicks;
        float wt = 0, sum = 0;
        for (int i = done; i < lungeTotal; i++) {
            float wi = lungeTotal - i;
            sum += wi;
            if (i == done) wt = wi;
        }
        double step = sum > 0 ? lungeLeft * wt / sum : lungeLeft;
        lungeLeft -= step;
        lungeTicks--;
        Vec3d v = p.getVelocity();
        // A little extra on the ground (your own running is mostly taken out of it).
        double k = 1.0;
        // The lunge replaces your own running for its moment (a strike, not a sprint).
        p.setVelocity(v.x * 0.15 + lungeDir.x * step * k, v.y, v.z * 0.15 + lungeDir.z * step * k);
    }

    /** Just sprung off: the game may still call you on the ground for the tick you left it. */
    private static boolean floatJustStarted(ClientPlayerEntity p) {
        return cur != null && secs(curStart) < 0.12f;
    }

    /**
     * Bodies don't press into each other: closer than a shoulder's width to another fighter (a player, a
     * dummy) and you're eased back out, so a fight keeps a little room to move in and out of.
     */
    private static void separate(ClientPlayerEntity p) {
        if (!p.isOnGround() || Parkour.view(p).mode() != Parkour.Mode.NONE || p.getWorld() == null) return;
        double room = 0.9;
        Vec3d push = Vec3d.ZERO;
        for (Entity e : p.getWorld().getOtherEntities(p, p.getBoundingBox().expand(1.2))) {
            if (!(e instanceof LivingEntity l) || !l.isAlive() || e instanceof ArmorStandEntity || e.isSpectator()) continue;
            if (!(e instanceof PlayerEntity || e instanceof net.pglol.kata.Dummy)) continue;
            if (Math.abs(e.getY() - p.getY()) > 1.2) continue;
            Vec3d away = p.getPos().subtract(e.getPos()).multiply(1, 0, 1);
            double d = away.length();
            if (d >= room) continue;
            away = d > 1e-3 ? away.multiply(1 / d) : Vec3d.fromPolar(0, p.getYaw() + 180);
            push = push.add(away.multiply((room - d) * 0.35));
        }
        if (push.lengthSquared() > 1e-6) p.addVelocity(push.x, 0, push.z);
    }

    // ---- pressing: a blow that lands on the ground takes ground: you step in after them as they give it ----

    private static int pushTarget = -1, pushTicks;
    private static long pushFrom;
    private static double pushGap;

    /** After the hit-stop, for a few ticks: follow them in to where you hit them from. */
    private static void pushOn(int at, Move m, float stop) {
        pushTarget = at;
        pushTicks = m.heavy() ? 7 : 5;
        pushFrom = clock() + (long) (stop * 1e9);
        pushGap = m.leg() ? 1.45 : 1.15;
    }

    private static void pushOnTick(ClientPlayerEntity p) {
        if (pushTicks <= 0 || clock() < pushFrom) return;
        pushTicks--;
        Entity t = p.getWorld() == null ? null : p.getWorld().getEntityById(pushTarget);
        if (t == null || !p.isOnGround() || cur == null && pushTicks < 2 || Math.abs(t.getY() - p.getY()) > 1.2) {
            pushTicks = 0;
            return;
        }
        Vec3d to = t.getPos().subtract(p.getPos()).multiply(1, 0, 1);
        double d = to.length(), over = d - pushGap;
        if (over <= 0.02 || d < 1e-3) return;
        // Their give, matched step for step (a little short of it: they're moved, you choose to follow).
        double step = Math.min(0.32, over * 0.6);
        Vec3d v = p.getVelocity();
        p.setVelocity(v.x * 0.3 + to.x / d * step, v.y, v.z * 0.3 + to.z / d * step);
    }

    /** The lunge stops dead the moment the strike connects. */
    private static void lungeConnect(ClientPlayerEntity p) {
        lungeTicks = 0;
        lungeLeft = 0;
        Vec3d v = p.getVelocity();
        p.setVelocity(v.x * 0.4, v.y, v.z * 0.4); // the weight checks on contact, it doesn't stop dead (the press carries on in after)
    }

    // ---- hit-stop: both bodies freeze for a beat when a strike lands ----

    /** Who's held still by a landing strike, until when (fight clock). */
    private static final Map<Integer, Long> FREEZE = new HashMap<>();

    /** Held in a hit-stop right now (the body's pose doesn't move). */
    public static boolean frozen(Entity e) {
        Long u = FREEZE.get(e.getId());
        if (u == null) return false;
        if (clock() < u) return true;
        FREEZE.remove(e.getId());
        return false;
    }

    private static void freeze(int id, float secs) {
        FREEZE.merge(id, clock() + (long) (secs * 1e9), Math::max);
        if (FREEZE.size() > 128) FREEZE.clear();
    }

    /**
     * A block, met limb by limb (players and dummies alike), from what the server said was blocked:
     *  - a straight punch or palm: the forearm on its side meets it and pushes it out wide
     *  - a hook, backfist or elbow: the forearm up beside the head, elbow tight, to take it
     *  - an overhand: the forearm up over the head
     *  - an uppercut: both forearms crossed down in front of the chin
     *  - a roundhouse, back kick or knee: the elbow down over the ribs on that side, the other hand
     *    across to catch the leg
     *  - a front, side or dropkick: both palms down and forward, pushing the foot down
     *  - a low kick: the knee up and out, checking it on the shin
     * Quick to meet it (60 ms), held for the impact, eased off by 0.4 s.
     */
    static Pose blockShape(Pose g, LivingEntity e) {
        React b = BLOCKS.get(e.getId());
        if (b == null) return g;
        float t = secs(b.at);
        if (t > 0.4f || t < 0) return g;
        float meet = t < 0.06f ? t / 0.06f : t < 0.16f ? 1 : 1 - (t - 0.16f) / 0.24f;
        meet = meet * meet * (3 - 2 * meet);
        boolean r = (b.packed & 1) != 0;
        float s = r ? 1 : -1;
        int pi = (b.packed >> 1) - 1;
        Path path = pi >= 0 && pi < Path.values().length ? Path.values()[pi] : Path.HOOK;
        Bone arm = r ? Bone.RIGHT_ARM : Bone.LEFT_ARM, fore = r ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM;
        Bone oArm = r ? Bone.LEFT_ARM : Bone.RIGHT_ARM, oFore = r ? Bone.LEFT_FOREARM : Bone.RIGHT_FOREARM;
        Pose w = g.copy();
        switch (path) {
            case STRAIGHT, PALM, SUPERMAN -> {
                float push = MathHelper.clamp(t / 0.16f, 0, 1);
                push = push * push * (3 - 2 * push);
                w.set(arm, -86, (-4 - 24 * push) * s, (12 + 34 * push) * s).set(fore, 80 - 22 * push, 0, 0);
                w.set(Bone.CHEST, Pose.YAW, g.get(Bone.CHEST, Pose.YAW) - 10 * s * push);
            }
            case OVERHAND -> w.set(arm, -152, -10 * s, 24 * s).set(fore, 62, 0, 0).set(Bone.HEAD, Pose.PITCH, g.get(Bone.HEAD, Pose.PITCH) + 8);
            case UPPER -> {
                w.set(Bone.RIGHT_ARM, -52, 24, 6).set(Bone.LEFT_ARM, -52, -24, -6);
                w.set(Bone.RIGHT_FOREARM, 104, 0, 0).set(Bone.LEFT_FOREARM, 104, 0, 0);
                w.set(Bone.CHEST, Pose.PITCH, g.get(Bone.CHEST, Pose.PITCH) + 10);
            }
            case ROUNDHOUSE, BACK_KICK, KNEE -> {
                w.set(arm, -28, -6 * s, 16 * s).set(fore, 104, 0, 0);
                w.set(oArm, -48, -32 * s, -4 * s).set(oFore, 58, 0, 0);
                w.set(Bone.CHEST, Pose.ROLL, g.get(Bone.CHEST, Pose.ROLL) + 8 * s);
                w.set(Bone.CHEST, Pose.YAW, g.get(Bone.CHEST, Pose.YAW) + 12 * s);
            }
            case FRONT_KICK, SIDE_KICK, DROPKICK -> {
                w.set(Bone.RIGHT_ARM, -42, 20, 2).set(Bone.LEFT_ARM, -42, -20, -2);
                w.set(Bone.RIGHT_FOREARM, 38, 0, 0).set(Bone.LEFT_FOREARM, 38, 0, 0);
                w.set(Bone.CHEST, Pose.PITCH, g.get(Bone.CHEST, Pose.PITCH) + 14);
            }
            case LOW_KICK -> {
                Bone leg = r ? Bone.RIGHT_LEG : Bone.LEFT_LEG, shin = r ? Bone.RIGHT_SHIN : Bone.LEFT_SHIN;
                w.set(leg, -60, 0, 18 * s).set(shin, 85, 0, 0);
            }
            default -> w.set(arm, -75, -10 * s, 38 * s).set(fore, 70, 0, 0); // hooks, backfists, elbows
        }
        return Pose.lerp(g, w, meet);
    }

    /** Which way a strike kicks the view sideways (degrees, + to the right): hooks across, backfists out. */
    static float joltYaw(Move m, boolean right, boolean attacker) {
        float side = right ? 1 : -1;
        return switch (m.path()) {
            case HOOK, ROUNDHOUSE, ELBOW, BACK_KICK -> -side * (attacker ? 1.6f : 2.6f);
            case BACKFIST -> side * (attacker ? 1.4f : 2.2f);
            case OVERHAND -> -side * (attacker ? 0.8f : 1.4f);
            default -> 0;
        };
    }

    /** Which way a strike kicks the view up or down (degrees, + down). */
    static float joltPitch(Move m, boolean attacker) {
        return switch (m.path()) {
            case UPPER -> attacker ? -1.4f : -3.0f;
            case OVERHAND, SUPERMAN, DROPKICK -> attacker ? 1.2f : 1.8f;
            case LOW_KICK -> attacker ? 0.6f : 1.0f;
            case STRAIGHT, PALM, FRONT_KICK, SIDE_KICK, KNEE -> attacker ? 0.7f : -1.8f; // in, or the head snapped back
            default -> attacker ? 0.3f : -0.6f;
        };
    }

    /**
     * A strike landed on someone (seen by anyone near): both bodies hold for the hit-stop (the struck one,
     * and whoever's strike it was, their move paused right where it met), the view of the one it landed
     * on kicks the way it came from, and where it met: sparks and a ring of air thrown out round it.
     */
    /**
     * Your strike touches them: shown landing now, the way the server will say it did (it says so a
     * round trip later, and then nothing's started twice). Their body takes the knock, your limb takes the
     * rebound, the crack and the sparks are where it met.
     */
    /** A strike that touched nobody: did it meet a wall (the same line the server checks)? It rebounds off it. */
    private static boolean wallTouch(ClientPlayerEntity p, boolean right) {
        float pitch = MathHelper.clamp(p.getPitch(), -35, 35);
        Vec3d look = Vec3d.fromPolar(pitch, p.getYaw());
        Vec3d from = p.getEyePos().add(0, cur.leg() ? -0.75 : -0.25, 0);
        var r = p.getWorld().raycast(new net.minecraft.world.RaycastContext(from, from.add(look.multiply(cur.leg() ? 2.2 : 1.9)),
            net.minecraft.world.RaycastContext.ShapeType.COLLIDER, net.minecraft.world.RaycastContext.FluidHandling.NONE, p));
        if (r.getType() != net.minecraft.util.hit.HitResult.Type.BLOCK) return false;
        Physique.landed(p.getId(), right, cur.leg(), cur.heavy(), curPower);
        // It doesn't give: the jar of it comes straight back up the arm into the head (the view snaps back
        // off it and shakes), and the crack of it on the stone, right now.
        float k = cur.heavy() ? 0.7f + 0.6f * curPower : 0.55f;
        float side = right ? 1 : -1;
        ImpactFrames.jolt(-side * 2.2f * k, -3.2f * k, 1.2f * k);
        if (cur.heavy() && curPower >= 0.4f) ImpactFrames.hit(r.getPos(), 0.55f * curPower, ImpactFrames.ATTACKER);
        var w = p.getWorld();
        var st = w.getBlockState(r.getBlockPos());
        Vec3d at = r.getPos();
        var group = st.getSoundGroup();
        w.playSound(at.x, at.y, at.z, group.getBreakSound(), net.minecraft.sound.SoundCategory.PLAYERS, 0.8f + 0.4f * k, 0.55f + w.random.nextFloat() * 0.1f, false);
        w.playSound(at.x, at.y, at.z, net.minecraft.sound.SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK, net.minecraft.sound.SoundCategory.PLAYERS, 0.9f, 0.55f, false);
        if (cur.heavy()) w.playSound(at.x, at.y, at.z, net.minecraft.sound.SoundEvents.ENTITY_ZOMBIE_ATTACK_WOODEN_DOOR, net.minecraft.sound.SoundCategory.PLAYERS, 0.35f + 0.4f * curPower, 0.5f + 0.2f * curPower, false);
        for (int i = 0; i < 6 + (cur.heavy() ? 10 : 0); i++)
            w.addParticle(new net.minecraft.particle.BlockStateParticleEffect(net.minecraft.particle.ParticleTypes.BLOCK, st), at.x, at.y, at.z,
                (w.random.nextDouble() - 0.5) * 0.3, w.random.nextDouble() * 0.2, (w.random.nextDouble() - 0.5) * 0.3);
        return true;
    }

    private static void predictHit(MinecraftClient mc, ClientPlayerEntity p, int hit, int packed, boolean right, float stop) {
        if (mc.world == null || cur == null || !(mc.world.getEntityById(hit) instanceof LivingEntity he)) return;
        lastRight = right;
        lastLeg = cur.leg();
        predictedAt = clock();
        int sideBits = (packed >> 18) & 3;
        // Which side of them it came in on: as drawn, or else from the limb (a right hand lands on their left).
        boolean fromRight = sideBits == 2 || (sideBits == 0 && !right);
        int tier = !cur.heavy() ? 0 : curPower < 0.4f ? 0 : curPower < 0.8f ? 1 : 2;
        int react = lastPart.ordinal() | cur.path().ordinal() << 2 | (fromRight ? 1 << 7 : 0) | (cur.heavy() ? 1 << 8 : 0) | tier << 9;
        HITS.put(hit, new React(react, clock()));
        Physique.struck(hit, lastPart, cur.path(), fromRight ? 1 : -1, cur.heavy(), curPower);
        Physique.landed(p.getId(), right, cur.leg(), cur.heavy(), curPower);
        // The crack of it, now (the server's sound of it isn't played for you).
        mc.world.playSound(he.getX(), he.getY() + he.getHeight() * 0.6, he.getZ(),
            cur.heavy() ? net.minecraft.sound.SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK : net.minecraft.sound.SoundEvents.ENTITY_PLAYER_ATTACK_STRONG,
            net.minecraft.sound.SoundCategory.PLAYERS, 0.9f, (cur.heavy() ? 0.75f : 1f) + mc.world.random.nextFloat() * 0.2f, false);
        impactFx(mc, he, p, cur.heavy(), cur.heavy() ? (curPower >= 0.8f ? 1 : curPower >= 0.4f ? 0.6f : 0.3f) : 1, tier, react & 3);
    }

    private static void impact(MinecraftClient mc, int entity, int a) {
        if (mc.world == null || mc.player == null) return;
        Entity he = mc.world.getEntityById(entity);
        if (he == null || he.squaredDistanceTo(mc.player) > 40 * 40) return;
        int pathI = (a >> 2) & 0x1F;
        Path path = pathI < Path.values().length ? Path.values()[pathI] : Path.STRAIGHT;
        boolean heavy = (a & 1 << 8) != 0, fromRight = (a & 1 << 7) != 0;
        int tier = (a >> 9) & 3;
        float power = !heavy ? 1 : tier == 2 ? 1 : tier == 1 ? 0.6f : 0.3f;
        float stop = stopOf(heavy, power);
        boolean mine = entity == lastStruck && clock() - lastStruckAt < 800_000_000L;
        // Shown already, the moment your strike touched them (see predictHit).
        if (mine && clock() - predictedAt < 800_000_000L) return;
        // Someone else's: their body takes it now (it isn't held still: the one who threw it is).
        Physique.struck(entity, Fighting.Part.values()[(a & 3) % Fighting.Part.values().length], path, fromRight ? 1 : -1, heavy, power);
        // Whoever threw it (not you: your own strike already held on contact), mid-strike right beside them.
        if (!mine) {
            int best = -1;
            double bd = 4.5 * 4.5;
            for (var en : MOVES.entrySet()) {
                Entity o = mc.world.getEntityById(en.getKey());
                if (o == null || o == he || o == mc.player) continue;
                double d = o.squaredDistanceTo(he);
                if (d < bd && secs(en.getValue().start) < en.getValue().move.length()) {
                    bd = d;
                    best = en.getKey();
                }
            }
            if (best >= 0) {
                Act was = MOVES.get(best);
                MOVES.put(best, new Act(was.move, was.stance, was.power, was.start + (long) (stop * 1e9)));
                freeze(best, stop);
            } else {
                for (Entity o : mc.world.getOtherEntities(he, he.getBoundingBox().expand(4))) {
                    if (o instanceof net.pglol.kata.Dummy d && d.move() >= 0) {
                        freeze(o.getId(), stop);
                        break;
                    }
                }
            }
        }
        // The one it landed on: the view snaps the way the blow drove the head.
        if (entity == mc.player.getId()) {
            Move like = null;
            for (Move m : Fighting.MOVES) if (m.path() == path && m.heavy() == heavy) { like = m; break; }
            float yaw = like != null ? joltYaw(like, fromRight, false) : (fromRight ? -2 : 2);
            float pitch = like != null ? joltPitch(like, false) : -1;
            ImpactFrames.jolt(yaw, pitch, heavy ? 0.7f + 0.5f * power : 0.55f);
            ImpactFrames.struck();
        }
        impactFx(mc, he, mine ? mc.player : null, heavy, power, tier, a & 3);
    }

    /** Where it met: sparks thrown off it and a ring of air pushed out round the blow. */
    private static void impactFx(MinecraftClient mc, Entity he, Entity src, boolean heavy, float power, int tier, int part) {
        double hgt = he.getHeight();
        double y = switch (part) { case 0 -> hgt * 0.88; case 3 -> hgt * 0.3; default -> hgt * 0.62; };
        Vec3d at = he.getLerpedPos(1).add(0, y, 0);
        Vec3d along = he.getPos().subtract(mc.player.getPos()).multiply(1, 0, 1);
        if (src == null) {
            Entity best = null;
            double bd = 16;
            for (Entity o : mc.world.getOtherEntities(he, he.getBoundingBox().expand(3.5))) {
                if (!(o instanceof LivingEntity) || o.squaredDistanceTo(he) >= bd) continue;
                bd = o.squaredDistanceTo(he);
                best = o;
            }
            src = best;
        }
        if (src != null) along = he.getPos().subtract(src.getPos()).multiply(1, 0, 1);
        along = along.lengthSquared() > 1e-4 ? along.normalize() : Vec3d.fromPolar(0, he.getYaw());
        at = at.add(along.multiply(-0.3)); // on the near side of the body, where the limb met it
        var r = mc.world.random;
        int sparks = heavy ? 8 + tier * 4 : 5;
        for (int i = 0; i < sparks; i++) {
            Vec3d sv = along.multiply(0.3 + r.nextDouble() * 0.4).add((r.nextDouble() - 0.5) * 0.5, r.nextDouble() * 0.3, (r.nextDouble() - 0.5) * 0.5);
            mc.world.addParticle(i % 3 == 0 ? net.minecraft.particle.ParticleTypes.ELECTRIC_SPARK : net.minecraft.particle.ParticleTypes.CRIT, at.x, at.y, at.z, sv.x, sv.y, sv.z);
        }
        HitFx.add(at, along, heavy, power); // a hard ring of light and impact streaks, not smoke
        // A heavy lands with weight: a low thud under the crack.
        if (heavy) mc.world.playSound(at.x, at.y, at.z, net.minecraft.sound.SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK, net.minecraft.sound.SoundCategory.PLAYERS,
            0.5f + 0.4f * power, 0.5f, false);
    }

    /** How long a landing strike holds both bodies (seconds): a beat for a light, longer the more a heavy was held. */
    static float stopOf(boolean heavy, float power) {
        return !heavy ? 0.07f : power >= 0.8f ? 0.2f : power >= 0.4f ? 0.14f : 0.1f;
    }

    private static void stanceTo(int s) {
        if (s == stance) return;
        stance = s;
        send(KataNet.STANCE, s, 0);
    }

    /**
     * What the strike hits: traced along its line from the shoulder (the hip for a kick) into the locked
     * opponent (or whoever's under the crosshair), landing on the first body part it meets. -1 for a miss.
     */
    private static int struck(MinecraftClient mc, ClientPlayerEntity p) {
        // Your body is drawn (third person): only a real touch counts. The fist or foot at contact, with
        // the limb's thickness, against every body's limbs and torso; the crosshair doesn't come into it.
        if (limbNow != null) {
            Vec3d from = limbPrev != null ? limbPrev : limbNow;
            // (Against the bodies as drawn in the same frame the limb was: a body flying through the air is
            // drawn a little behind where it is this tick, and the limb that visibly meets it must count.)
            double rr = (cur.leg() ? 0.2 : 0.16) + (cur.from() == Fighting.From.AIR ? 0.12 : 0);
            Hitbox.Contact c = Hitbox.sweep(nearby(p), limbTd, from, limbNow, rr);
            if (c == null) return -1;
            lastPart = c.hit().part();
            return c.entity().getId();
        }
        return lineStruck(mc, p);
    }

    /** Along the strike's line: from the shoulder (the hip for a kick) to the one it's at, in reach. -1 for a miss. */
    private static int lineStruck(MinecraftClient mc, ClientPlayerEntity p) {
        return lineStruck(mc, p, Fighting.REACH + (cur.leg() ? Fighting.KICK_EXTRA : 0));
    }

    // ---- the sense: strikes coming at you, and the counter ----

    /** Someone winding a strike up at you: who, how long till it lands (s), whether it's a heavy. */
    record Threat(Entity e, float left, boolean heavy) { }

    private static boolean senseUseWas;
    /** Who the last parry was against (the server's word). */
    private static int parriedWho = -1;
    private static int counterOn = -1, counterTarget = -1;
    private static long counterStrikeAt, counterUntil;

    /** Everyone close winding a strike up at you right now, soonest first. */
    static java.util.List<Threat> threats(ClientPlayerEntity me) {
        java.util.List<Threat> out = new java.util.ArrayList<>();
        if (me.getWorld() == null) return out;
        for (Entity e : me.getWorld().getOtherEntities(me, me.getBoundingBox().expand(9))) {
            if (!(e instanceof LivingEntity) || !e.isAlive()) continue;
            Move m = null;
            float left = 9;
            if (e instanceof net.pglol.kata.Dummy d) {
                int id = d.move();
                if (id < 0 || id >= Fighting.MOVES.length || d.foe() != me) continue;
                m = Fighting.MOVES[id];
                left = (Math.round(m.contact() * 20) - d.moveAge()) / 20f;
            } else if (e instanceof PlayerEntity) {
                Act a = MOVES.get(e.getId());
                Integer at = AIMS.get(e.getId());
                if (a == null || at == null || at != me.getId()) continue;
                m = a.move;
                left = m.contact() - secs(a.start);
            }
            if (m == null || left < -0.05f || left > 1.2f) continue;
            out.add(new Threat(e, left, m.heavy()));
        }
        out.sort((x, y) -> Float.compare(x.left(), y.left()));
        return out;
    }

    /**
     * Guard tapped with a strike marked and close (it lands within the sense's window): you turn to them, their
     * strike is met (a parry, whichever way it comes: the server holds it for you), and your strike goes
     * straight back as it lands, a counter.
     */
    private static void senseCounter(ClientPlayerEntity p) {
        if (cur != null || staggered() || juggled() || net.pglol.kata.client.Move.stamina < 0.06f) return;
        for (Threat t : threats(p)) {
            if (t.left() > Sense.WINDOW || t.e().squaredDistanceTo(p) > 5.5 * 5.5) continue;
            send(KataNet.COUNTER_REQ, t.e().getId(), 0);
            counterOn = t.e().getId();
            parriedWho = -1; // (a new read: only a parry from now on counts for it)
            counterStrikeAt = clock() + (long) ((Math.max(0, t.left()) + 0.06f) * 1e9);
            counterUntil = counterStrikeAt + 600_000_000L;
            net.pglol.kata.client.Move.stamina = Math.max(0, net.pglol.kata.client.Move.stamina - 0.06f);
            return;
        }
    }

    /** The counter strike, once theirs has been met. */
    private static void counterTick(ClientPlayerEntity p) {
        if (counterOn < 0) return;
        if (clock() > counterUntil) {
            counterOn = -1;
            return;
        }
        if (clock() < counterStrikeAt || cur != null || flinching()) return;
        // Only once their strike was really met (the server says it was parried, against them): a read that
        // missed (the wrong side, too soon, too late) throws nothing at all.
        if (parriedWho != counterOn || secs(parryAt) > 0.8f) return;
        Entity t = p.getWorld() == null ? null : p.getWorld().getEntityById(counterOn);
        if (target >= 0 && t != null) target = t.getId(); // countered them: they're who you're on now
        counterOn = -1;
        if (t == null || !t.isAlive() || t.squaredDistanceTo(p) > 4 * 4) return;
        Vec3d to = t.getPos().subtract(p.getPos());
        guide(MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(-to.x, to.z)) - p.getYaw()));
        counterTarget = t.getId();
        readyAt = 0;
        begin(p, Deck.pick(row(p), false, 0), 1);
        if (cur == null) counterTarget = -1;
    }

    /**
     * Who an air strike (or the launcher) is sure to land on: the body it's at, if that body is really within
     * the strike's reach of you (from the eyes to the nearest point of their box), in front of you. -1 if none.
     */
    private static int assured(ClientPlayerEntity p) {
        if (cur == null) return -1;
        Entity tg = null;
        if (counterTarget >= 0 && p.getWorld() != null) {
            tg = p.getWorld().getEntityById(counterTarget); // the counter: it meets them
            counterTarget = -1;
        } else if (cur.from() == Fighting.From.AIR) {
            tg = heldByMe(p);
            if (tg == null && airTarget >= 0 && p.getWorld() != null) tg = p.getWorld().getEntityById(airTarget);
        } else if (launcher) {
            tg = lungeAt >= 0 && p.getWorld() != null ? p.getWorld().getEntityById(lungeAt) : null;
            if (tg == null) tg = softTarget(p, cur);
        }
        if (!(tg instanceof LivingEntity l) || !l.isAlive()) return -1;
        Vec3d eye = p.getEyePos();
        var b = tg.getBoundingBox();
        Vec3d near = new Vec3d(MathHelper.clamp(eye.x, b.minX, b.maxX), MathHelper.clamp(eye.y, b.minY, b.maxY), MathHelper.clamp(eye.z, b.minZ, b.maxZ));
        double reach = cur.leg() ? 2.0 : 1.7;
        if (eye.distanceTo(near) > reach) return -1;
        Vec3d to = tg.getPos().subtract(p.getPos()).multiply(1, 0, 1);
        if (to.lengthSquared() > 0.04 && to.normalize().dotProduct(Vec3d.fromPolar(0, p.getYaw())) < 0.3) return -1; // (in front)
        lastPart = launcher && cur.path() == Path.UPPER ? Fighting.Part.HEAD : Fighting.Part.TORSO;
        return tg.getId();
    }

    /** How far the drawn limb got from where it starts (shoulder or hip), a fist's width more. */
    private static double limbReach(ClientPlayerEntity p) {
        double full = Fighting.REACH + (cur.leg() ? Fighting.KICK_EXTRA : 0);
        if (limbNow == null) return full;
        return Math.min(full, origin(p, limbTd, cur).distanceTo(limbNow) + 0.3);
    }

    private static int lineStruck(MinecraftClient mc, ClientPlayerEntity p, double reach) {
        Entity t = targetEntity(mc);
        if (t == null) t = softTarget(p, cur);
        if (t == null && mc.targetedEntity instanceof LivingEntity c) t = c;
        Vec3d want = t != null ? wanted(p, 1, cur, t) : p.getCameraPosVec(1).add(p.getRotationVec(1).multiply(2)).add(0, -0.2, 0);
        Hitbox.Contact h = Hitbox.traceAll(nearby(p), 1, origin(p, 1, cur), want, reach);
        if (h == null) return -1;
        lastPart = h.hit().part();
        return h.entity().getId();
    }

    /**
     * Not locked on: whoever's right in front of you within reach (the nearest, in a wide cone round your
     * look), so your strike goes at their body and the limb really meets it. null if no one.
     */
    static Entity softTarget(PlayerEntity p, Move m) {
        if (!(p instanceof ClientPlayerEntity cp)) return null;
        double reach = Fighting.REACH + (m != null && m.leg() ? Fighting.KICK_EXTRA : 0) + 0.9;
        Vec3d look = Vec3d.fromPolar(0, p.getYaw());
        Entity best = null;
        double bestD = reach;
        for (Entity e : nearby(cp)) {
            Vec3d to = e.getPos().subtract(p.getPos()).multiply(1, 0, 1);
            double d = to.length();
            if (d > bestD || d < 1e-3) continue;
            if (to.dotProduct(look) / d < 0.15) continue; // in front or out to the side, not behind
            if (Math.abs(e.getY() - p.getY()) > 2.2) continue;
            best = e;
            bestD = d;
        }
        return best;
    }

    /** Bodies a strike could touch: anyone alive within reach but you. */
    private static java.util.List<Entity> nearby(ClientPlayerEntity p) {
        java.util.List<Entity> out = new java.util.ArrayList<>();
        for (Entity e : p.getWorld().getOtherEntities(p, p.getBoundingBox().expand(Fighting.REACH + 1))) {
            if (e instanceof LivingEntity && e.isAlive() && !(e instanceof ArmorStandEntity) && !e.isSpectator() && !Corpses.is(e.getId())) out.add(e);
        }
        return out;
    }

    /** Where a strike starts from (world): the shoulder, or the hip for a kick. */
    private static Vec3d origin(PlayerEntity p, float td, Move m) {
        return p.getCameraPosVec(td).add(0, m != null && m.leg() ? -0.85 : -0.3, 0);
    }

    /** Where on its target a strike goes: the head, the body, the legs. */
    private static Vec3d wanted(PlayerEntity p, float td, Move m, Entity t) {
        double h = m == null ? 0.88 : switch (m.path()) {
            case PALM, KNEE -> 0.6;
            case FRONT_KICK, SIDE_KICK, BACK_KICK, DROPKICK -> 0.46; // kicks: the belly and hips, not the chest
            case ROUNDHOUSE -> 0.62; // the ribs
            case LOW_KICK -> 0.28;
            case UPPER -> 0.82;
            default -> 0.88;
        };
        return t.getLerpedPos(td).add(0, t.getHeight() * h, 0);
    }

    /** The best opponent to lock: alive, in range, nearest the middle of the view. */
    private static int pick(ClientPlayerEntity p, double range, double cone) {
        Vec3d look = p.getRotationVec(1);
        Entity best = null;
        double bestScore = Double.MAX_VALUE;
        for (Entity e : p.getWorld().getOtherEntities(p, p.getBoundingBox().expand(range))) {
            if (!(e instanceof LivingEntity) || !e.isAlive() || e instanceof ArmorStandEntity || e.isSpectator() || e.isInvisible()) continue;
            Vec3d to = e.getPos().add(0, e.getHeight() * 0.6, 0).subtract(p.getEyePos());
            double d = to.length();
            if (d > range) continue;
            double ang = Math.toDegrees(Math.acos(MathHelper.clamp(to.normalize().dotProduct(look), -1, 1)));
            if (ang > cone) continue;
            double score = ang + d * 3;
            if (score < bestScore) {
                bestScore = score;
                best = e;
            }
        }
        return best == null ? -1 : best.getId();
    }

    /**
     * Mouse movement while locked on: a deliberate drag towards a quadrant turns you into it (side to
     * side changes the side, up and down the front or back). Small movements fade away.
     */
    public static void look(double dx, double dy) {
        flickX = flickX * 0.92 + dx;
        flickY = flickY * 0.92 + dy;
        double mag = Math.hypot(flickX, flickY);
        if (mag < 26 || cur != null) return;
        boolean top = Fighting.top(stance), right = Fighting.rightSide(stance);
        if (Math.abs(flickX) > mag * 0.45) right = flickX > 0;
        if (Math.abs(flickY) > mag * 0.45) top = flickY < 0;
        stanceTo(top ? (right ? Fighting.TR : Fighting.TL) : (right ? Fighting.BR : Fighting.BL));
        flickX = flickY = 0;
    }

    /** What the next press throws: the next light in the chain (a quick click), and the heavy (hold). */
    public static Move nextLight() {
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        int step = cur != null || secs(lastEnd) <= 0.55f ? chain : 0;
        return Deck.pick(p != null ? row(p) : stance, false, step);
    }

    public static Move nextHeavy() {
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        return Deck.pick(p != null ? row(p) : stance, true, 0);
    }

    public static boolean chargingHeavy() {
        return charging;
    }

    public static float charge() {
        return charging ? Math.min(1, secs(chargeAt) / Fighting.FULL_CHARGE) : 0;
    }

    /** Hits and blocks being shown on bodies (anyone's, yours too): what, and since when. */
    private record React(int packed, long at) { }
    private static final Map<Integer, React> HITS = new HashMap<>(), BLOCKS = new HashMap<>();
    /** The same for other players' blocked hits (side), parries (kind) and staggers (until). */
    private static final Map<Integer, React> JOLTS = new HashMap<>(), PARRIES = new HashMap<>(), DODGES = new HashMap<>();
    private static long dodgeAt;
    /** A dodge: how fast it carries you (blocks a tick), what it costs, how long until you can act again. */
    private static final float DODGE_COST = 0.09f, DODGE_RECOVER = 0.18f, FLIP_TIME = 0.5f;
    /** Dodges in a row that slipped nothing (a clean dodge resets it), and a press waiting to go. */
    private static int dodgeStreak;
    private static long dodgeQueued;
    private static final double[] DODGE_PROFILE = {0.24, 0.2, 0.13, 0.06};
    private static Vec3d dodgeDir;
    private static float dodgeSpeed;
    private static int dodgeTick = 99;
    private static boolean flipUsed, jumpWas, clungThisJump, releasedInAir;
    private static boolean ranThisJump, upDashed, rollBraced, doubled, groundWas = true;
    private static int clingGrant;
    private static Vec3d lastCling, runDir = Vec3d.ZERO, runNormal = Vec3d.ZERO;
    private static double runSpeed, lastVy, lastHs;
    private static long runUntil, runAt, runEndAt, thrustUntil, thrustGrace;

    /**
     * Coming down out of the needle: touching the ground you tuck and roll out of it, the speed carried
     * on along the ground. Too hot (dropping fast): no roll, you land as you land.
     */
    private static void landRoll(ClientPlayerEntity p) {
        boolean ground = p.isOnGround();
        if (clock() < thrustUntil) {
            if (p.getVelocity().y < -1.25) controlledUntil = 0; // too fast to roll: you'll come down hard
            // About to touch down: tell the server it's a caught landing (sent a moment early so it's in first).
            if (!rollBraced && p.getVelocity().y < 0 && p.getVelocity().y >= -1.25) {
                var w = p.getWorld();
                for (int k = 1; k <= 3; k++) {
                    var b = net.minecraft.util.math.BlockPos.ofFloored(p.getX(), p.getY() - k, p.getZ());
                    if (!w.getBlockState(b).getCollisionShape(w, b).isEmpty()) {
                        rollBraced = true;
                        if (ClientPlayNetworking.canSend(KataNet.Act.ID)) ClientPlayNetworking.send(new KataNet.Act(KataNet.BRACE, 0));
                        break;
                    }
                }
            }
            if (ground && !groundWas) {
                thrustUntil = 0;
                if (lastVy >= -1.25) {
                    Vec3d v = p.getVelocity();
                    p.setVelocity(v.x * 0.85, v.y, v.z * 0.85);
                    controlledUntil = clock() + 700_000_000L;
                    if (ClientPlayNetworking.canSend(KataNet.Act.ID)) ClientPlayNetworking.send(new KataNet.Act(KataNet.BRACE, 0)); // a roll is a caught landing
                    // The roll carries on from the angle the body came down at (no snap from the dive).
                    double pitch = Math.toDegrees(Math.atan2(-lastVy, Math.max(1e-3, lastHs)));
                    int code = 80 + MathHelper.clamp((int) Math.round((90 + pitch) / 15), 0, 12);
                    DODGES.put(p.getId(), new React(code, clock()));
                    send(KataNet.DODGE, code, 0);
                }
            }
        }
        lastVy = p.getVelocity().y;
        lastHs = p.getVelocity().horizontalLength();
        groundWas = ground;
    }
    private static int airTicks;
    /** A launch you meant (off a wall, a pounce, a flip): no speed ragdoll for it until then. */
    private static long controlledUntil;

    public static boolean controlled() {
        return clock() < controlledUntil;
    }

    /** A strike is moving you right now (its lunge, a hop, an air strike's steer): ground movement leaves you to it. */
    static boolean drivesMovement() {
        return lungeTicks > 0 || hopping || airPullTicks > 0 || cur != null && cur == Fighting.RUN_THRUST;
    }

    /** A launch you meant from something else (off a chain's swing, say): no speed ragdoll for it for this long. */
    static void launched(float secs) {
        controlledUntil = Math.max(controlledUntil, clock() + (long) (secs * 1e9));
    }
    /** On a wall until then (nanos), facing out along this normal. */
    private static long clingUntil;
    private static Vec3d clingNormal;
    /** Pouncing at someone off a wall: who, until when. */
    private static int pounceAt = -1;
    private static long pounceUntil;
    private static final Map<Integer, Long> STAGGERS = new HashMap<>();
    /** How much guard stamina others have left (it shows: a guard near breaking strains). */
    private static final Map<Integer, Float> POISES = new HashMap<>();
    private static float curCost;
    /** What's broken on whom (Injuries bits: 1 left leg, 2 right leg, 4 left arm, 8 right arm, 16 ribs). */
    private static final Map<Integer, Integer> INJURED = new HashMap<>();

    /** What's broken on someone, as bits (1 left leg, 2 right leg, 4 left arm, 8 right arm, 16 ribs). */
    public static int injuries(int id) {
        int v = INJURED.getOrDefault(id, 0), m = 0;
        for (int i = 0; i < 5; i++) if (((v >> (4 * i)) & 15) != 0) m |= 1 << i;
        return m;
    }

    /** How much a part still hurts, 0 to 1 (it eases as it mends). */
    public static float hurt(int id, int part) {
        return ((INJURED.getOrDefault(id, 0) >> (4 * part)) & 15) / 15f;
    }

    public static int myInjuries() {
        var p = MinecraftClient.getInstance().player;
        return p == null ? 0 : injuries(p.getId());
    }
    /** Someone's guard breath as last heard, 0..1 (1 if nothing heard). */
    /** Their breath as last heard, recovering as the server's does (a second's pause, then four to full). */
    static float poise(int id) {
        Float v = POISES.get(id);
        Long at = POISE_AT.get(id);
        if (v == null || at == null) return 1f;
        if (BREATHED.contains(id)) return v; // exactly as their game has it
        return Math.min(1, v + Math.max(0, secs(at) - 1) / 4f);
    }
    private static final Map<Integer, Long> POISE_AT = new HashMap<>();
    /** The frame (tick fraction) the striking limb was last placed in. */
    private static float limbTd = 1;
    /** Others flying (as they told the server), so their flight shows exactly, not guessed from movement. */
    private static final java.util.Set<Integer> FLYING = new java.util.HashSet<>();
    private static boolean flyWas;
    private static int flyEvery;
    /** Others': the side their guard is turned to, who their strike goes at, how they're going (Move.Mode | crouch run << 2). */
    private static final Map<Integer, Integer> GUARD_SIDES = new HashMap<>(), AIMS = new HashMap<>(), GAITS = new HashMap<>();
    /** Players whose own breath we hear (BREATH), and those of them out of it. */
    private static final java.util.Set<Integer> BREATHED = new java.util.HashSet<>(), WINDED = new java.util.HashSet<>();
    private static int gaitSent = -1, breathSent = -1, breathWait;
    private static boolean airWas;

    /** Someone else's gait as their game says it (null: not heard). */
    static Integer gaitOf(int id) {
        return GAITS.get(id);
    }

    /** Out of breath (yours, or theirs as their game says). */
    public static boolean windedOf(PlayerEntity p) {
        return mine(p) ? net.pglol.kata.client.Move.winded() : WINDED.contains(p.getId());
    }

    /** What your game tells everyone else every tick it changes: flying, gait, breath, an air move ending early. */
    private static void syncOut(ClientPlayerEntity p) {
        boolean fl = p.getAbilities().flying;
        if (fl != flyWas || (fl && ++flyEvery % 60 == 0)) send(KataNet.FLY, fl ? 1 : 0, 0);
        flyWas = fl;
        int gait = net.pglol.kata.client.Move.mode.ordinal() | (net.pglol.kata.client.Move.crouchRun ? 4 : 0);
        if (gait != gaitSent) {
            gaitSent = gait;
            send(KataNet.GAIT, gait, 0);
        }
        int br = Math.round(net.pglol.kata.client.Move.stamina * 100) | (net.pglol.kata.client.Move.winded() ? 128 : 0);
        if (breathWait > 0) breathWait--;
        if (breathSent < 0 || ((br & 128) != (breathSent & 128)) || (breathWait == 0 && Math.abs((br & 127) - (breathSent & 127)) >= 3)
            || (breathWait == 0 && br != breathSent && ((br & 127) == 100 || (br & 127) == 0))) {
            breathSent = br;
            breathWait = 2; // (at most every other tick)
            send(KataNet.BREATH, br, 0);
        }
        // A cling, wall run or needle over before its time (jumped off, landed, caught something): say so.
        boolean air = clinging() || wallRunning() || needling();
        if (airWas && !air) {
            React d = DODGES.get(p.getId());
            if (d != null && d.packed >= 32 && d.packed < 80) {
                DODGES.remove(p.getId());
                send(KataNet.DODGE, KataNet.AIR_END, 0);
            }
        }
        airWas = air;
    }

    /** Is this player flying: yours exactly, others' as their client said. */
    public static boolean flying(PlayerEntity p) {
        if (mine(p)) return p.getAbilities().flying && !p.isSpectator();
        return FLYING.contains(p.getId()) && !p.isSpectator() && !p.isOnGround();
    }
    /** Each other fighter's style (its number), as the server tells it. */
    private static final Map<Integer, Integer> STYLE_OF = new HashMap<>();
    private static final Map<Integer, Float> STANCE_W = new HashMap<>();

    /** The style this body fights in (its id), or null if unknown. */
    static String styleIdOf(PlayerEntity p) {
        if (mine(p)) return Deck.style().id();
        Integer i = STYLE_OF.get(p.getId());
        return i == null || i < 0 || i >= Fighting.STYLES.length ? null : Fighting.STYLES[i].id();
    }

    /**
     * Squared up in your style, drawn over everything else of the fight (so nothing levels it out): eased in
     * while you're in a fight and not throwing, blocking or reeling, eased out otherwise. Standing, the whole
     * stance; on the move, the upper body's (the legs walk) and the kicker's bounce.
     */
    static void styleLayer(PlayerEntity p, float td, Pose out) {
        boolean busy = mine(p) ? cur != null || charging || guard : (MOVES.containsKey(p.getId()) && secs(MOVES.get(p.getId()).start) < MOVES.get(p.getId()).move.length()) || GUARDS.getOrDefault(p.getId(), false);
        boolean on = engaged(p) && !busy && !staggered(p) && p.isOnGround();
        float w = STANCE_W.getOrDefault(p.getId(), 0f);
        w += ((on ? 1 : 0) - w) * 0.12f;
        STANCE_W.put(p.getId(), w);
        if (STANCE_W.size() > 256) STANCE_W.clear();
        if (w < 0.01f) return;
        String st = styleIdOf(p);
        if (st == null) return;
        Pose want = out.copy();
        boolean mirror = leftStance(p);
        styleStance(st, want, mirror);
        // Keep the turn to the stance's side (bodyTurn, already on the root) and only add how much more or
        // less bladed the style stands than the usual 30 degrees; the head turns back by as much to keep
        // looking at them.
        float sgn = mirror ? -1 : 1, extra = want.get(Bone.ROOT, Pose.YAW) - 30 * sgn;
        if (st.endsWith("senpu")) extra = -0.7f * 30 * sgn; // the horse stance stands square on
        want.set(Bone.ROOT, Pose.YAW, out.get(Bone.ROOT, Pose.YAW) + extra);
        want.set(Bone.HEAD, Pose.YAW, out.get(Bone.HEAD, Pose.YAW) - extra * 0.85f);
        // Moving at all (the legs are the walk's, footwork's or a side step's then, only the arms take the
        // stance): judged by the stride as well as the step, since others' positions arrive in jumps over the
        // network and a slow step can read as standing still between them.
        boolean moving = Math.hypot(p.getX() - p.prevX, p.getZ() - p.prevZ) > 0.008 || p.limbAnimator.getSpeed() > 0.06;
        Bone[] upper = {Bone.ROOT, Bone.CHEST, Bone.HEAD, Bone.RIGHT_ARM, Bone.LEFT_ARM, Bone.RIGHT_FOREARM, Bone.LEFT_FOREARM};
        Bone[] all = {Bone.ROOT, Bone.CHEST, Bone.HEAD, Bone.RIGHT_ARM, Bone.LEFT_ARM, Bone.RIGHT_FOREARM, Bone.LEFT_FOREARM, Bone.RIGHT_LEG, Bone.LEFT_LEG, Bone.RIGHT_SHIN, Bone.LEFT_SHIN};
        for (Bone b : moving ? upper : all)
            out.set(b, MathHelper.lerp(w, out.get(b, Pose.PITCH), want.get(b, Pose.PITCH)), MathHelper.lerp(w, out.get(b, Pose.YAW), want.get(b, Pose.YAW)),
                MathHelper.lerp(w, out.get(b, Pose.ROLL), want.get(b, Pose.ROLL)));
        if (!moving) out.offset[1] += (want.offset[1] - out.offset[1]) * w;
        String base = st.substring(st.indexOf(':') + 1);
        if (base.equals("tenkyaku")) {
            // The kicker never stands flat: up on the balls of the feet, bouncing in rhythm.
            float t = (p.age + td) / 20f;
            out.offset[1] += (Math.abs(MathHelper.sin(t * 5.2f)) * 1.1f - 0.3f) * w;
        }
    }

    private static final Map<Integer, Float> WINDED_W = new HashMap<>();

    /** Out of breath (anyone's, as their game says): bent over a little, the shoulders heaving with each breath. */
    static void breathLayer(PlayerEntity p, float td, Pose out) {
        boolean on = windedOf(p) && p.isOnGround() && Parkour.view(p).mode() == Parkour.Mode.NONE && !(mine(p) ? cur != null : MOVES.containsKey(p.getId()) && secs(MOVES.get(p.getId()).start) < MOVES.get(p.getId()).move.length());
        float w = WINDED_W.getOrDefault(p.getId(), 0f);
        w += ((on ? 1 : 0) - w) * 0.08f;
        WINDED_W.put(p.getId(), w);
        if (WINDED_W.size() > 256) WINDED_W.clear();
        if (w < 0.01f) return;
        float t = (p.age + td) / 20f, heave = MathHelper.sin(t * 5.5f) * 0.5f + 0.5f; // fast, deep breaths
        out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) + (12 + 4 * heave) * w);
        out.set(Bone.HEAD, Pose.PITCH, out.get(Bone.HEAD, Pose.PITCH) + (6 - 3 * heave) * w);
        out.set(Bone.RIGHT_ARM, Pose.PITCH, out.get(Bone.RIGHT_ARM, Pose.PITCH) + 6 * w);
        out.set(Bone.LEFT_ARM, Pose.PITCH, out.get(Bone.LEFT_ARM, Pose.PITCH) + 6 * w);
        out.offset[1] += (0.6f + 0.35f * heave) * w;
    }

    private static boolean staggered(PlayerEntity p) {
        return mine(p) ? staggered() : othersStaggered(p);
    }
    /** Air-string tethers: the one held -> {the one holding, until}. Your own string's hit count. */
    private static final Map<Integer, long[]> TETHERS = new HashMap<>();
    static int combo;
    static long comboAt;
    /** Others charging a heavy (since), hanging in the air from a hit (until), concussed (until). */
    private static final Map<Integer, Long> CHARGES = new HashMap<>(), HANGS = new HashMap<>(), CONCUSSED = new HashMap<>();

    static void remote(int entity, int kind, int a) {
        if (kind == KataNet.HOLD || kind == KataNet.GRIP || kind == KataNet.CLINCH_HIT || kind == KataNet.CLINCH_TRY || kind == KataNet.THROW_AIM) {
            Grip.heard(entity, kind, a);
            return;
        }
        if (kind == KataNet.MEDITATE) {
            Meditate.heard(entity, a);
            return;
        }
        if (kind == KataNet.ANIM) {
            Clips.heard(entity, a);
            return;
        }
        if (kind >= KataNet.SKILL_RANK && kind <= KataNet.SKILL_RESET && kind != KataNet.SKILL_LEARN && kind != KataNet.SKILL_USE) {
            if (kind == KataNet.STYLE_TEACH) Deck.teach(a);
            else SkillsClient.heard(kind, a);
            return;
        }
        if (kind == KataNet.BOW || kind == KataNet.BOW_ASK) {
            Bow.heard(entity, kind, a);
            return;
        }
        if (kind == KataNet.EMBED) {
            var me = MinecraftClient.getInstance().player;
            if (me != null && entity == me.getId()) Parkour.embed();
            return;
        }
        if (kind == KataNet.GRAB) {
            KitClient.grabbed(entity);
            return;
        }
        if (kind == KataNet.AWARE) {
            AwarenessFx.heard(entity, a);
            return;
        }
        if (kind == KataNet.INJURY) {
            if (a == 0) INJURED.remove(entity);
            else INJURED.put(entity, a);
            if (INJURED.size() > 256) INJURED.clear();
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        // An air string's tether (entity: the one held, a: the one holding them): everyone sees the link.
        if (kind == KataNet.TETHER) {
            TETHERS.put(entity, new long[] {a, clock() + Fighting.FLOAT_TICKS * 50_000_000L});
            // Everyone sees the one taken up hang helpless (only them, not who's hitting them).
            HANGS.put(entity, clock() + Fighting.FLOAT_TICKS * 50_000_000L);
            if (mc.player != null && a == mc.player.getId()) {
                combo = clock() - comboAt < 1_200_000_000L ? combo + 1 : 1;
                comboAt = clock();
            }
            if (TETHERS.size() > 64) TETHERS.clear();
            return;
        }
        if (kind == KataNet.FREEZE) {
            // A freeze frame: this body held still a beat; a big one (a string's last blow, a body bowling
            // others over) catches time for anyone close enough to be in it.
            freeze(entity, (a & 0xFF) * 0.05f);
            if ((a & 256) != 0 && mc.player != null && mc.world != null) {
                Entity fe = mc.world.getEntityById(entity);
                if (fe != null && fe.squaredDistanceTo(mc.player) < 14 * 14) {
                    slowDown();
                    ImpactFrames.jolt(0, -1.2f, 0.5f);
                }
            }
            if (mc.player != null && entity == mc.player.getId()) slowDown();
            return;
        }
        if (kind == KataNet.CLASH) {
            clashSeen(mc, entity, a);
            return;
        }
        // Seen by everyone: afterimages for parries, evasions and dodges.
        if (mc.world != null) {
            if (kind == KataNet.EVADED) {
                Afterimages.evade(entity);
                Contact.evaded(entity, a);
                if (mc.player != null && entity == mc.player.getId()) {
                    slowDown(); // you slipped it: time stretches
                    net.pglol.kata.client.Move.stamina = Math.min(1, net.pglol.kata.client.Move.stamina + 0.18f); // and a clean dodge puts breath back
                    dodgeStreak = 0; // and isn't spam
                }
            } else if (kind == KataNet.WHIFFED) {
                if (mc.player != null && entity == mc.player.getId()) slowDown(); // yours went through nothing
                return;
            } else if (kind == KataNet.STAGGER || kind == KataNet.GUARD_BROKEN || kind == KataNet.CONCUSS) Afterimages.stun(entity);
            else if (kind == KataNet.PARRY) {
                Afterimages.parry(entity);
                Contact.parried(entity, a >>> 2, (a & 3) == 2);
            } else if (kind == KataNet.PARRIED) {
                if (mc.player != null && entity == mc.player.getId()) followAt = 0; // your launcher was met
                Entity pe = mc.world.getEntityById(entity);
                Vec3d back = pe == null ? Vec3d.ZERO : Vec3d.fromPolar(0, pe.getYaw()).multiply(-0.8);
                Afterimages.parried(entity, back);
            } else if (kind == KataNet.DODGE && a < 16) Afterimages.dodge(entity);
        }
        if (kind == KataNet.HIT) {
            impact(mc, entity, a);
            // A heavy landing (half charged or more): an impact frame for anyone close enough to see it.
            int tier = (a >> 9) & 3;
            if (tier > 0 && mc.world != null && mc.player != null) {
                Entity he = mc.world.getEntityById(entity);
                if (he != null && he.squaredDistanceTo(mc.player) < 24 * 24) {
                    Vec3d at = he.getEyePos().add(0, -0.3, 0);
                    // You took it, you landed it, or you're just nearby.
                    int who = entity == mc.player.getId() ? ImpactFrames.VICTIM
                        : entity == lastStruck && clock() - lastStruckAt < 800_000_000L ? ImpactFrames.ATTACKER : ImpactFrames.NEARBY;
                    ImpactFrames.hit(at, tier == 1 ? 0.55f : 1.0f, who);
                    // A burst where it landed, for anyone looking.
                    for (int i = 0; i < 8; i++) mc.world.addParticle(net.minecraft.particle.ParticleTypes.CRIT, at.x, at.y, at.z,
                        (mc.world.random.nextDouble() - 0.5) * 0.8, mc.world.random.nextDouble() * 0.4, (mc.world.random.nextDouble() - 0.5) * 0.8);
                }
            }
            React shown = HITS.get(entity);
            boolean already = entity == lastStruck && shown != null && clock() - shown.at() < 600_000_000L && clock() - predictedAt < 800_000_000L;
            if (!already) HITS.put(entity, new React(a, clock()));
            if (HITS.size() > 256) HITS.clear();
            return;
        }
        if (kind == KataNet.BLOCKED) {
            BLOCKS.put(entity, new React(a & 0x3F, clock()));
            // The two limbs meet (see Contact): the block onto the strike, the strike stopped on it, both
            // bodies held a beat on the impact.
            Contact.blocked(entity, a);
            // Predicted as a hit, it wasn't one: the reaction's taken back (the guard took it).
            if (entity == lastStruck) HITS.remove(entity);
            if (mc.player != null && (a >>> 6) == mc.player.getId()) followAt = 0; // your launcher was blocked: you stay down
            Physique.blocked(entity, (a & 1) != 0, false);
            int by = a >>> 6;
            if (by > 0) {
                freeze(by, 0.07f);
                if (mc.player != null && by == mc.player.getId()) Physique.bounced(by, lastRight, lastLeg);
                else Physique.bounced(by, true, false);
            }
            if (BLOCKS.size() > 256) BLOCKS.clear();
            return;
        }
        if (mc.player != null && entity == mc.player.getId()) {
            switch (kind) {
                case KataNet.GUARD_HIT -> {
                    jolt = 0.22f;
                    joltSide = a;
                    // The hit pushes the stance the other way: struck on the right, you're turned to the left.
                    boolean top = Fighting.top(stance);
                    stanceTo(a > 0 ? (top ? Fighting.TL : Fighting.BL) : (top ? Fighting.TR : Fighting.BR));
                }
                case KataNet.FLINCH -> {
                    // Hit: the strike you were throwing is gone and you can't throw for a moment. Guard or
                    // parry to get out of their string.
                    flinchUntil = Math.max(flinchUntil, clock() + a * 50_000_000L);
                    cur = null;
                    chain = 0;
                    pendingLight = pressing = charging = false;
                    pendingHeavy = -1;
                }
                case KataNet.POISE -> net.pglol.kata.client.Move.stamina = Math.min(net.pglol.kata.client.Move.stamina, a / 100f); // blocking costs the same breath running does
                case KataNet.GUARD_BROKEN -> {
                    jolt = 0.22f;
                    Hud.pop("GUARD BROKEN", 0xFFFF5A4A);
                    brokenUntil = clock() + 700_000_000L;
                }
                case KataNet.STAGGER -> {
                    // Knocked off balance: whatever you were doing is gone for a moment.
                    staggerUntil = clock() + a * 50_000_000L;
                    cur = null;
                    chain = 0;
                    pendingLight = pressing = charging = false;
                    pendingHeavy = -1;
                }
                case KataNet.PARRY -> {
                    parryAt = clock();
                    parryKind = a & 3;
                    parriedWho = a >> 2; // (who it was against: a counter waits on this)
                    net.pglol.kata.client.Move.stamina = Math.min(1, net.pglol.kata.client.Move.stamina + 0.25f); // a parry gives breath back
                    // Read it and met it: time catches for a breath, the jar of it in the camera, the word for it.
                    slowDown();
                    ImpactFrames.jolt(0, -1.5f, 0.55f);
                    Hud.pop(parriedWho == counterOn ? "COUNTER" : "PARRY", 0xFFFFD27A);
                }
                case KataNet.DODGE -> { }
                case KataNet.DEBUG -> {
                    int code = a & 0xF, v = a >>> 4;
                    String why = switch (code) {
                        case 0 -> "landed (their health now " + (v / 10f) + ")";
                        case 1 -> "refused: too soon after the last packet (" + v + " ticks)";
                        case 2 -> "refused: a new strike before the last had run its course (" + v + " ticks)";
                        case 3 -> "refused: you're still reeling from a hit (" + v + " ticks left)";
                        case 4 -> "no target sent (the touch found nobody)";
                        case 5 -> "refused: the server thinks your guard is up";
                        case 6 -> "refused: no such living target (" + v + ")";
                        case 7 -> "refused: out of reach (" + (v / 100f) + " blocks from your eyes to them)";
                        case 8 -> "hit refused by the game (no damage: invulnerable, or a team rule)";
                        case 9 -> "touched, but they're in creative (creative players can't be hurt; they still react)";
                        case 10 -> "blocked by their guard";
                        case 11 -> "parried";
                        case 12 -> "evaded (they dodged it)";
                        case 13 -> "landed but did no damage (health " + (v / 10f) + ")";
                        case 15 -> "refused: another heavy too soon after the last (" + v + " ticks)";
                        case 14 -> "landed (forced: Minecraft thought they couldn't be hurt right now; health " + (v / 10f) + ")";
                        default -> "code " + code;
                    };
                    say("server: " + why);
                    HitDebug.server(why);
                }
                case KataNet.AIR_HIT -> {
                    // An air hit, given or taken: hang there for the next.
                    long until = clock() + (a & 0xFFFF) * 50_000_000L;
                    // (Only the one who took it hangs helpless; the striker just floats for the next one.)
                    if ((a >> 16 & 1) != 0) HANGS.put(entity, until);
                    if ((a >> 16 & 1) != 0) {
                        // Taken: knocked up and held, helpless (limp in the air) until the string ends;
                        // whatever you were throwing is gone.
                        juggledUntil = until + 150_000_000L;
                        if (charging) send(KataNet.CHARGE, 0, 0);
                        cur = null;
                        charging = pressing = pendingLight = false;
                        pendingHeavy = -1;
                        break;
                    }
                    hangUntil = until;
                    // Given: another air strike is yours.
                    airLanded = true;
                    // Rising with them: the string carries you both up together.
                    if (mc.player != null && !mc.player.isOnGround()) {
                        Vec3d v = mc.player.getVelocity();
                        mc.player.setVelocity(v.x, Math.max(v.y, 0.16), v.z);
                    }
                }
                case KataNet.BLOCK_PUSH -> BLOCK_PUSHES.put(entity, new long[] {clock(), a});
                case KataNet.FINISH -> {
                    if (mc.player != null && a != mc.player.getId()) killedAt.put(a, System.nanoTime());
                    // The finishing blow: the world slows on it, the hit lands heavy, and it's named.
                    slowDown();
                    ImpactFrames.jolt(0, -3, 1.2f);
                    Hud.pop("K.O.", 0xFFFF4A3A);
                }
                case KataNet.COMBO -> Hud.pop(a + " HITS", a >= 6 ? 0xFFFF5A4A : a >= 4 ? 0xFFFFC54A : 0xFFFFFFFF);
                case KataNet.COUNTER -> {
                    // Caught them winding up: a counter hit. It reads as one (a word, a harder jolt).
                    Hud.pop("COUNTER", 0xFFFFC54A);
                    ImpactFrames.jolt(0, -2, 0.9f);
                }
                case KataNet.CONCUSS -> {
                    CONCUSSED.put(entity, clock() + a * 50_000_000L);
                    Hud.pop("CONCUSSED", 0xFFFF5A4A);
                }
                case KataNet.KNOCKDOWN -> {
                    cur = null;
                    pendingLight = pressing = charging = false;
                    pendingHeavy = -1;
                    Parkour.knockdown(mc.player, Fighting.unpackVelocity(a));
                }
                default -> { }
            }
            return;
        }
        switch (kind) {
            case KataNet.GUARD -> {
                GUARDS.put(entity, a != 0);
                GUARD_SIDES.put(entity, a != 0 ? (a >> 1) & 3 : 0);
            }
            case KataNet.GUARD_HIT -> JOLTS.put(entity, new React(a, clock()));
            case KataNet.GUARD_BROKEN -> {
                JOLTS.put(entity, new React(0, clock()));
                GUARDS.put(entity, false);
            }
            case KataNet.STAGGER -> {
                STAGGERS.put(entity, clock() + a * 50_000_000L);
                MOVES.remove(entity); // whatever they were throwing is gone
            }
            case KataNet.PARRY -> PARRIES.put(entity, new React(a & 3, clock()));
            case KataNet.DODGE -> {
                if (a == KataNet.AIR_END) {
                    // Off the wall, out of the run or the needle early: drop it now, not when its time runs out.
                    React d = DODGES.get(entity);
                    if (d != null && d.packed >= 32 && d.packed < 80) DODGES.remove(entity);
                } else DODGES.put(entity, new React(a, clock()));
            }
            case KataNet.COVER -> Cover.heard(entity, a);
            case KataNet.AIM_AT -> {
                if (a >= 0) AIMS.put(entity, a);
                else AIMS.remove(entity);
            }
            case KataNet.GAIT -> GAITS.put(entity, a);
            case KataNet.BREATH -> {
                BREATHED.add(entity);
                POISES.put(entity, (a & 127) / 100f);
                POISE_AT.put(entity, clock());
                if ((a & 128) != 0) WINDED.add(entity);
                else WINDED.remove(entity);
            }
            case KataNet.POISE -> {
                if (!BREATHED.contains(entity)) { // (a player's own game's breath is the real one: BREATH)
                    POISES.put(entity, a / 100f);
                    POISE_AT.put(entity, clock());
                }
            }
            case KataNet.KNOCKDOWN -> MOVES.remove(entity);
            case KataNet.WINDUP, KataNet.STRIKE -> {
                // Seen from its start (the wind-up is relayed); the landing of a move already showing
                // doesn't restart it.
                int id = a & 0xFF;
                if (id < Fighting.MOVES.length) {
                    Move m = Fighting.MOVES[id];
                    Act was = MOVES.get(entity);
                    boolean showing = was != null && was.move == m && secs(was.start) < m.length();
                    if (kind == KataNet.WINDUP || !showing) {
                        int st = STANCES.getOrDefault(entity, Fighting.TR);
                        MOVES.put(entity, new Act(m, st, ((a >> 9) & 0x7F) / 100f, clock()));
                        if (m.turns()) {
                            SPIN.put(entity, spinDir(m, (a & 1 << 8) != 0));
                            SPIN_AT.put(entity, spinContact(m, (a & 1 << 8) != 0));
                        }
                    }
                    CHARGES.remove(entity);
                }
                STANCE_AT.put(entity, clock());
            }
            case KataNet.CHARGE -> {
                if (a != 0) CHARGES.put(entity, clock());
                else CHARGES.remove(entity);
                STANCE_AT.put(entity, clock());
            }
            case KataNet.AIR_HIT -> {
                if ((a >> 16 & 1) != 0) HANGS.put(entity, clock() + (a & 0xFFFF) * 50_000_000L);
            }
            case KataNet.STYLE -> STYLE_OF.put(entity, a);
            case KataNet.FLY -> { if (a != 0) FLYING.add(entity); else FLYING.remove(entity); }
            case KataNet.CONCUSS -> CONCUSSED.put(entity, clock() + a * 50_000_000L);
            case KataNet.STANCE -> {
                STANCES.put(entity, MathHelper.clamp(a, 0, 3));
                STANCE_AT.put(entity, clock());
            }
            default -> { }
        }
        if (MOVES.size() > 256) MOVES.clear();
        if (STANCE_AT.size() > 256) STANCE_AT.clear();
        if (JOLTS.size() > 256) JOLTS.clear();
        if (PARRIES.size() > 256) PARRIES.clear();
        if (STAGGERS.size() > 256) STAGGERS.clear();
        if (DODGES.size() > 256) DODGES.clear();
        if (POISES.size() > 256) POISES.clear();
        if (CHARGES.size() > 256) CHARGES.clear();
        if (HANGS.size() > 256) HANGS.clear();
        if (CONCUSSED.size() > 256) CONCUSSED.clear();
    }

    // ---- what the body shows ----

    private static boolean mine(PlayerEntity p) {
        MinecraftClient mc = MinecraftClient.getInstance();
        return mc.player != null && p.getId() == mc.player.getId();
    }

    public static boolean engagedOf(PlayerEntity p) {
        return engaged(p);
    }

    /** Is this player fighting (guard up, a strike going, or squared up to someone)? */
    private static boolean engaged(PlayerEntity p) {
        if (mine(p) && previewing) return true; // the deck's preview: squared up to someone in front
        // Running (really running, not a strike's lunge): out of the stance at once, into the run.
        boolean running = p.isSprinting() && Math.hypot(p.getX() - p.prevX, p.getZ() - p.prevZ) > 0.12;
        if (mine(p)) return guard || cur != null || charging || !running && (target >= 0 || staggered() || (lastEnd != 0 && secs(lastEnd) < 2.5f));
        Act a = MOVES.get(p.getId());
        if (running && !GUARDS.getOrDefault(p.getId(), false) && !(a != null && secs(a.start) < a.move.length())) return false;
        Long at = STANCE_AT.get(p.getId());
        return GUARDS.getOrDefault(p.getId(), false) || (a != null && secs(a.start) < a.move.length()) || (at != null && secs(at) < 2.5f)
            || othersStaggered(p) || (PARRIES.containsKey(p.getId()) && secs(PARRIES.get(p.getId()).at) < 0.5f);
    }

    /** Which limb leaves a trail this frame (joint, heavy), by body: laid down from the pose as it's finally drawn. */
    private static final Map<Integer, int[]> TRAIL = new HashMap<>();

    private static void trail(int id, int joint, boolean heavy) {
        TRAIL.put(id, new int[] {joint, heavy ? 1 : 0});
    }

    /** The trail's point, from the pose as it's drawn (after everything, joins smoothed). */
    static void drawTrail(LivingEntity e, Pose out, float td) {
        int[] t = TRAIL.remove(e.getId());
        if (t == null) return;
        Vector3f[] jj = Ragdoll.joints(out);
        Trails.add(e.getId(), Ragdoll.toWorld(jj[t[0]], e.getLerpedPos(td), MathHelper.lerpAngleDegrees(td, e.prevBodyYaw, e.bodyYaw)), t[1] == 1);
    }

    /** The strike someone's throwing right now, as drawn on this screen, or null. */
    public static Move strikeOf(LivingEntity e) {
        if (e instanceof net.pglol.kata.Dummy d) {
            int id = d.move();
            return id >= 0 && id < Fighting.MOVES.length ? Fighting.MOVES[id] : null;
        }
        if (!(e instanceof PlayerEntity p)) return null;
        if (mine(p)) return cur;
        Act a = MOVES.get(p.getId());
        return a != null && secs(a.start) < a.move.length() ? a.move : null;
    }

    /** Seconds into the strike a body is throwing now (-1: none). */
    public static float strikeTime(LivingEntity e) {
        if (!(e instanceof PlayerEntity p)) return -1;
        if (mine(p)) return cur != null ? secs(curStart) : -1;
        Act a = MOVES.get(p.getId());
        return a != null && secs(a.start) < a.move.length() ? secs(a.start) : -1;
    }

    public static boolean guardUpOf(PlayerEntity p) {
        return guardUp(p);
    }

    private static boolean guardUp(PlayerEntity p) {
        return mine(p) ? guard : GUARDS.getOrDefault(p.getId(), false);
    }

    /**
     * How far the body is turned from facing the opponent (degrees): a fighter's stance with a shoulder
     * forward, or turned right round with the back to them. Eases there, fast during a strike; a
     * spinning strike goes the long way round, its side leading.
     */
    /** Facing an opponent from this stance: how far the body is turned (degrees). */
    private static float stanceTurn(int s) {
        return switch (s) {
            case Fighting.TR -> 30;
            case Fighting.TL -> -30;
            case Fighting.BR -> 145;
            default -> -145;
        };
    }

    /** The deck preview's body turn: its stance, and a spinning move's whole turn the long way round. */
    private static float previewTurn() {
        Move m = previewMove;
        int st = previewStance;
        float from = stanceTurn(st);
        if (m == null || !m.turns()) return from;
        float s = previewFixed >= 0 ? previewFixed : secs(previewStart) % (m.length() + 0.5f);
        if (s > m.length()) return from;
        float to = stanceTurn(Fighting.end(m, st));
        int spin = Fighting.rightLimb(m, st, 0) ? 1 : -1;
        while (spin > 0 && to < from + 60) to += 360;
        while (spin < 0 && to > from - 60) to -= 360;
        float prog = MathHelper.clamp(s / m.contact(), 0, 1);
        float e = prog < 0.5f ? 4 * prog * prog * prog : 1 - (float) Math.pow(-2 * prog + 2, 3) / 2;
        return from + (to - from) * e;
    }

    public static float bodyTurn(PlayerEntity p, float dt) {
        if (mine(p) && previewing) return previewTurn();
        float want = 0;
        if (engaged(p)) {
            int s = mine(p) ? stance : STANCES.getOrDefault(p.getId(), Fighting.TR);
            want = switch (s) {
                case Fighting.TR -> 30;
                case Fighting.TL -> -30;
                case Fighting.BR -> 145;
                default -> -145;
            };
        }
        float c = TURN.getOrDefault(p.getId(), 0f);
        boolean busy = mine(p) ? cur != null : MOVES.containsKey(p.getId()) && secs(MOVES.get(p.getId()).start) < MOVES.get(p.getId()).move.length();
        int spin = SPIN.getOrDefault(p.getId(), 0);
        if (busy && spin != 0) {
            // A spinning strike: a full, smooth turn the long way round (its side leading), arriving
            // exactly as it lands, not a snap.
            float from = SPIN_FROM.computeIfAbsent(p.getId(), k -> TURN.getOrDefault(p.getId(), 0f));
            float to = want;
            while (spin > 0 && to < from + 60) to += 360;
            while (spin < 0 && to > from - 60) to -= 360;
            Move m;
            float s;
            if (mine(p)) {
                m = cur;
                s = cur != null ? secs(curStart) : 0;
            } else {
                Act a = MOVES.get(p.getId());
                m = a != null ? a.move : null;
                s = a != null ? secs(a.start) : 0;
            }
            Float at = SPIN_AT.get(p.getId());
            if (m != null && at != null && !Float.isNaN(at)) {
                // A spinning kick: the body turns until the leg's line is on them as it lands (the kick
                // goes out of the turn, not after it), then carries on round while the leg comes back.
                float ac = from + spin * 90;
                ac = ac + spin * MathHelper.floorMod(spin * (at - ac), 360f); // the next time round it's on them, at least a quarter turn in
                while (spin > 0 && to < ac + 25) to += 360;
                while (spin < 0 && to > ac - 25) to -= 360;
                float cT = Math.max(0.05f, m.contact()), T = Math.max(cT + 0.1f, m.length() * 0.8f);
                if (s <= cT) {
                    float x = MathHelper.clamp(s / cT, 0, 1);
                    c = from + (ac - from) * x * x; // winding up into it, fastest as it lands
                } else {
                    float y = MathHelper.clamp((s - cT) / (T - cT), 0, 1);
                    // On through, easing out; as fast at the start as it came in (no hitch at contact).
                    float n = Math.abs(to - ac) < 1 ? 1 : MathHelper.clamp(2 * (ac - from) / cT * (T - cT) / (to - ac), 1, 3);
                    c = ac + (to - ac) * (1 - (float) Math.pow(1 - y, n));
                }
                TURN.put(p.getId(), c);
                return c;
            }
            float prog = m == null ? 1 : MathHelper.clamp(s / m.contact(), 0, 1);
            float e = prog < 0.5f ? 4 * prog * prog * prog : 1 - (float) Math.pow(-2 * prog + 2, 3) / 2;
            c = from + (to - from) * e;
            TURN.put(p.getId(), c);
            return c;
        } else {
            SPIN.remove(p.getId());
            SPIN_FROM.remove(p.getId());
            SPIN_AT.remove(p.getId());
            c = want + MathHelper.wrapDegrees(c - want); // done spinning: the same turn, without the extra lap
        }
        float k = 1 - (float) Math.exp(-dt * (busy ? 18 : 9));
        c += (want - c) * k;
        TURN.put(p.getId(), c);
        if (TURN.size() > 256) TURN.clear();
        return c;
    }

    /**
     * Each style squares up its own way. Taijutsu: side-on, the lead hand out in front and the rear fist
     * chambered at the hip. Tenkyaku (the kicks): hands low and loose, upright, light on the feet.
     * Senpu: open hands wide, palms out, arms rounded. (The base guard otherwise: hands at the chin.)
     */
    /** The style's stance on the side you stand: authored leading for the right-side stances, mirrored for the left. */
    static void styleStance(String style, Pose g, boolean mirror) {
        styleStance(style, g);
        if (style == null || !mirror) return;
        Bone[][] pairs = {{Bone.LEFT_ARM, Bone.RIGHT_ARM}, {Bone.LEFT_FOREARM, Bone.RIGHT_FOREARM}, {Bone.LEFT_LEG, Bone.RIGHT_LEG}, {Bone.LEFT_SHIN, Bone.RIGHT_SHIN}};
        for (Bone[] pr : pairs) {
            float lp = g.get(pr[0], Pose.PITCH), ly = g.get(pr[0], Pose.YAW), lr = g.get(pr[0], Pose.ROLL);
            g.set(pr[0], g.get(pr[1], Pose.PITCH), -g.get(pr[1], Pose.YAW), -g.get(pr[1], Pose.ROLL));
            g.set(pr[1], lp, -ly, -lr);
        }
        for (Bone b : new Bone[] {Bone.ROOT, Bone.CHEST, Bone.HEAD})
            g.set(b, g.get(b, Pose.PITCH), -g.get(b, Pose.YAW), -g.get(b, Pose.ROLL));
    }

    /** Which way someone stands: true for the left-side stances (the style's stance is mirrored for them). */
    static boolean leftStance(PlayerEntity p) {
        int s = mine(p) ? stance : STANCES.getOrDefault(p.getId(), Fighting.TR);
        return !Fighting.rightSide(s);
    }

    static void styleStance(String style, Pose g) {
        if (style == null) return;
        switch (style.substring(style.indexOf(':') + 1)) {
            case "taijutsu" -> {
                // Karate's front stance: deep and side-on, the lead hand out at the line of their chest,
                // the rear fist chambered at the hip ready to drive.
                g.set(Bone.ROOT, 0, 26, 0).set(Bone.CHEST, 4, 6, 0).set(Bone.HEAD, -4, -28, 0);
                g.set(Bone.LEFT_ARM, -78, 14, -4).set(Bone.LEFT_FOREARM, 22, 0, 0);
                g.set(Bone.RIGHT_ARM, 26, -8, 12).set(Bone.RIGHT_FOREARM, 104, 0, 0);
                g.set(Bone.LEFT_LEG, -26, -8, -6).set(Bone.LEFT_SHIN, 30, 0, 0);
                g.set(Bone.RIGHT_LEG, 22, 6, 8).set(Bone.RIGHT_SHIN, 8, 0, 0);
                g.offset[1] = 1.6f;
            }
            case "tenkyaku" -> {
                // The kicker: bladed right round and upright, light on the toes, the hands low and loose by
                // the waist (the legs do the work), the lead knee soft and ready to lift.
                g.set(Bone.ROOT, 0, 38, 0).set(Bone.CHEST, -6, 4, 0).set(Bone.HEAD, -2, -38, 0);
                g.set(Bone.LEFT_ARM, -34, 10, -18).set(Bone.LEFT_FOREARM, 58, 0, 0);
                g.set(Bone.RIGHT_ARM, -12, -8, 16).set(Bone.RIGHT_FOREARM, 82, 0, 0);
                g.set(Bone.LEFT_LEG, -16, 0, -2).set(Bone.LEFT_SHIN, 26, 0, 0);
                g.set(Bone.RIGHT_LEG, 10, 0, 4).set(Bone.RIGHT_SHIN, 12, 0, 0);
                g.offset[1] = -0.4f;
            }
            case "senpu" -> {
                // The whirlwind: low and wide in a horse stance, square on, open palms out wide and
                // rounded, ready to turn either way.
                g.set(Bone.ROOT, 0, 0, 0).set(Bone.CHEST, 8, 0, 0).set(Bone.HEAD, -8, 0, 0);
                g.set(Bone.LEFT_ARM, -62, 18, -38).set(Bone.LEFT_FOREARM, 40, 0, 0);
                g.set(Bone.RIGHT_ARM, -54, -18, 38).set(Bone.RIGHT_FOREARM, 46, 0, 0);
                g.set(Bone.LEFT_LEG, -18, -10, -20).set(Bone.LEFT_SHIN, 34, 0, 0);
                g.set(Bone.RIGHT_LEG, -18, 10, 20).set(Bone.RIGHT_SHIN, 34, 0, 0);
                g.offset[1] = 2.6f;
            }
            default -> { }
        }
    }

    /** Hands loose and low-ish when squared up; a tight high guard when blocking. weight[0]: how much (0..1). */
    public static Pose pose(PlayerEntity p, float[] weight) {
        weight[0] = 0;
        if (!engaged(p)) return null;
        Pose g;
        if (guardUp(p)) {
            // Blocking: forearms up and tight in front of the face, chin down, shoulders rounded.
            g = Presets.GUARD.copy();
            g.set(Bone.RIGHT_ARM, Pose.PITCH, g.get(Bone.RIGHT_ARM, Pose.PITCH) - 14);
            g.set(Bone.LEFT_ARM, Pose.PITCH, g.get(Bone.LEFT_ARM, Pose.PITCH) - 14);
            g.set(Bone.RIGHT_ARM, Pose.YAW, g.get(Bone.RIGHT_ARM, Pose.YAW) - 10);
            g.set(Bone.LEFT_ARM, Pose.YAW, g.get(Bone.LEFT_ARM, Pose.YAW) + 10);
            g.set(Bone.RIGHT_FOREARM, Pose.PITCH, 118);
            g.set(Bone.LEFT_FOREARM, Pose.PITCH, 122);
            g.set(Bone.CHEST, Pose.PITCH, g.get(Bone.CHEST, Pose.PITCH) + 8);
            g.set(Bone.HEAD, Pose.PITCH, g.get(Bone.HEAD, Pose.PITCH) + 8);
        } else {
            // Squared up: a fighter's guard, hands up at the chin, elbows in (a touch looser than blocking).
            g = Presets.GUARD.copy();
            g.set(Bone.RIGHT_ARM, Pose.PITCH, g.get(Bone.RIGHT_ARM, Pose.PITCH) - 10);
            g.set(Bone.LEFT_ARM, Pose.PITCH, g.get(Bone.LEFT_ARM, Pose.PITCH) - 6);
            g.set(Bone.RIGHT_FOREARM, Pose.PITCH, 108);
            g.set(Bone.LEFT_FOREARM, Pose.PITCH, 112);
            // In your own style, on the side you stand. The body's turn to that side is bodyTurn's (on the
            // root), so the style doesn't set it here: only its stance, hands and legs.
            float ry = g.get(Bone.ROOT, Pose.YAW), hy = g.get(Bone.HEAD, Pose.YAW);
            styleStance(styleIdOf(p), g, leftStance(p));
            g.set(Bone.ROOT, Pose.YAW, ry);
            g.set(Bone.HEAD, Pose.YAW, hy);
        }
        if (guardUp(p)) {
            // Turned to a side: the body and guard face that way, the arm on that side higher and out.
            int turned = mine(p) ? guardSide : GUARD_SIDES.getOrDefault(p.getId(), 0);
            if (turned != 0) {
                float sd = turned == 1 ? 1 : -1; // left is +x in the model
                g.set(Bone.CHEST, Pose.YAW, g.get(Bone.CHEST, Pose.YAW) + 14 * sd);
                Bone arm = turned == 1 ? Bone.LEFT_ARM : Bone.RIGHT_ARM;
                g.set(arm, Pose.PITCH, g.get(arm, Pose.PITCH) - 12);
                g.set(arm, Pose.ROLL, g.get(arm, Pose.ROLL) + 14 * sd);
            }
            // The struggle: as the guard's stamina runs low the arms shake, the body sags back and the
            // head drops behind the guard.
            float po = mine(p) ? net.pglol.kata.client.Move.stamina : POISES.getOrDefault(p.getId(), 1f);
            float strain = MathHelper.clamp((0.7f - po) / 0.7f, 0, 1);
            if (strain > 0) {
                float tt = (clock() % 1_000_000_000_000L) / 1e9f;
                float shake = MathHelper.sin(tt * 47) * 2.2f * strain, shake2 = MathHelper.sin(tt * 53 + 1.3f) * 2.2f * strain;
                g.set(Bone.RIGHT_ARM, Pose.PITCH, g.get(Bone.RIGHT_ARM, Pose.PITCH) + shake);
                g.set(Bone.LEFT_ARM, Pose.PITCH, g.get(Bone.LEFT_ARM, Pose.PITCH) + shake2);
                g.set(Bone.RIGHT_FOREARM, Pose.PITCH, g.get(Bone.RIGHT_FOREARM, Pose.PITCH) - shake2);
                g.set(Bone.LEFT_FOREARM, Pose.PITCH, g.get(Bone.LEFT_FOREARM, Pose.PITCH) - shake);
                g.set(Bone.CHEST, Pose.PITCH, g.get(Bone.CHEST, Pose.PITCH) - 8 * strain + MathHelper.sin(tt * 6) * 2 * strain);
                g.set(Bone.HEAD, Pose.PITCH, g.get(Bone.HEAD, Pose.PITCH) + 10 * strain);
            }
        }
        // A strike just blocked: met with the limb that would really take it (see blockShape).
        g = blockShape(g, p);
        // The same reactions on everyone: yours from your own state, others' from what the server sent.
        float jl;
        int jSide;
        boolean stag;
        float ps;
        int pKind;
        if (mine(p)) {
            jl = jolt;
            jSide = joltSide;
            stag = staggered();
            ps = secs(parryAt);
            pKind = parryKind;
        } else {
            React jr = JOLTS.get(p.getId());
            jl = jr == null ? 0 : Math.max(0, 0.22f - secs(jr.at));
            jSide = jr == null ? 0 : jr.packed;
            stag = othersStaggered(p);
            React pr = PARRIES.get(p.getId());
            ps = pr == null ? 9 : secs(pr.at);
            pKind = pr == null ? 0 : pr.packed;
        }
        {
            int joltSide = jSide;
            if (jl > 0) {
                // A blocked hit drives the guard back into the face and turns the body away from its side.
                float j = jl / 0.22f * (1.4f - 0.6f * (mine(p) ? net.pglol.kata.client.Move.stamina : POISES.getOrDefault(p.getId(), 1f))); // harder the less is left
                g.set(Bone.CHEST, Pose.PITCH, g.get(Bone.CHEST, Pose.PITCH) - 14 * j);
                g.set(Bone.CHEST, Pose.YAW, g.get(Bone.CHEST, Pose.YAW) - 16 * j * joltSide);
                g.set(Bone.CHEST, Pose.ROLL, g.get(Bone.CHEST, Pose.ROLL) + 6 * j * joltSide);
                g.set(Bone.RIGHT_FOREARM, Pose.PITCH, g.get(Bone.RIGHT_FOREARM, Pose.PITCH) + 18 * j);
                g.set(Bone.LEFT_FOREARM, Pose.PITCH, g.get(Bone.LEFT_FOREARM, Pose.PITCH) + 18 * j);
                g.set(Bone.HEAD, Pose.PITCH, g.get(Bone.HEAD, Pose.PITCH) - 10 * j);
            }
            if (stag) {
                // Off balance: chest and head thrown back, arms flung open.
                g.set(Bone.CHEST, -16, 0, 0).set(Bone.HEAD, -20, 0, 0);
                g.set(Bone.RIGHT_ARM, -25, 0, 38).set(Bone.LEFT_ARM, -25, 0, -38);
                g.set(Bone.RIGHT_FOREARM, 25, 0, 0).set(Bone.LEFT_FOREARM, 25, 0, 0);
            }
            int parryKind = pKind;
            if (parryKind != 0 && ps < 0.5f) {
                float k = ps < 0.12f ? ps / 0.12f : 1 - ease((ps - 0.12f) / 0.38f);
                if (parryKind == 2) {
                    // The kick caught: both hands down on the foot, then the throw (arms sweeping up).
                    float up = ps > 0.2f ? ease((ps - 0.2f) / 0.2f) : 0;
                    g = Pose.lerp(g, new Pose().set(Bone.RIGHT_ARM, -55 - 70 * up, 10, 0).set(Bone.LEFT_ARM, -55 - 70 * up, -10, 0)
                        .set(Bone.RIGHT_FOREARM, 35, 0, 0).set(Bone.LEFT_FOREARM, 35, 0, 0).set(Bone.CHEST, 18 - 30 * up, 0, 0), k);
                } else {
                    // A punch turned aside: the lead hand slaps it out wide.
                    g = Pose.lerp(g, g.copy().set(Bone.LEFT_ARM, -70, 0, -55).set(Bone.LEFT_FOREARM, 30, 0, 0).set(Bone.CHEST, 4, 18, 0), k);
                }
            }
        }
        weight[0] = 1;
        return g;
    }

    /**
     * The strike (or a heavy's wind-up) on top of the body's springs: first the body drives it (hips and
     * chest turning through, weight shifting, leaning in or back), then the striking limb is solved so
     * the fist or foot travels its path from where it is to where it lands.
     */
    /**
     * The running thrust's legs, drawn over the run: the last strides carry on into it (the stride keeps
     * its beat), the lead foot reaches out and plants as the fist goes out with the back leg driving long
     * behind it, then the body comes up out of it into a stride again.
     */
    static void runLegs(PlayerEntity p, float td, Pose out) {
        float s;
        boolean right;
        if (mine(p)) {
            if (cur != Fighting.RUN_THRUST) return;
            s = secs(curStart);
            right = Fighting.rightLimb(cur, curStance, 0);
        } else {
            Act a = MOVES.get(p.getId());
            if (a == null || a.move() != Fighting.RUN_THRUST || secs(a.start()) >= a.move().length()) return;
            s = secs(a.start());
            right = Fighting.rightLimb(a.move(), a.stance(), 0);
        }
        Move m = Fighting.RUN_THRUST;
        float c = m.contact(), len = m.length();
        Bone lead = right ? Bone.LEFT_LEG : Bone.RIGHT_LEG, back = right ? Bone.RIGHT_LEG : Bone.LEFT_LEG;
        Bone leadS = right ? Bone.LEFT_SHIN : Bone.RIGHT_SHIN, backS = right ? Bone.RIGHT_SHIN : Bone.LEFT_SHIN;
        // Into it (a stride and the plant), held through the hit, then up out of it.
        float in = ease(MathHelper.clamp(s / c, 0, 1));
        float outK = ease(MathHelper.clamp((s - c - 0.08f) / Math.max(0.05f, len - c - 0.08f), 0, 1));
        float w = in * (1 - outK);
        out.set(lead, MathHelper.lerp(w, out.get(lead, Pose.PITCH), -46), out.get(lead, Pose.YAW), out.get(lead, Pose.ROLL));
        out.set(leadS, Pose.PITCH, MathHelper.lerp(w, out.get(leadS, Pose.PITCH), 34));
        out.set(back, MathHelper.lerp(w, out.get(back, Pose.PITCH), 34), out.get(back, Pose.YAW), out.get(back, Pose.ROLL));
        out.set(backS, Pose.PITCH, MathHelper.lerp(w, out.get(backS, Pose.PITCH), 26));
        out.offset[1] -= 0.5f * w; // a touch down into it (the fist's line stays level with the head)
        out.gait = false;
    }

    static void apply(PlayerEntity p, float td, Pose out) {
        StrikeGlow.clear(p.getId());
        Move m;
        int st;
        float s, power;
        float wind = 0;
        if (mine(p) && previewing && previewMove != null) {
            // The deck's preview: the selected move, thrown over and over with a breath between.
            m = previewMove;
            st = previewStance;
            float loop = m.length() + 0.5f;
            s = previewFixed >= 0 ? previewFixed : secs(previewStart) % loop;
            if (s > m.length()) return;
            power = 1;
        } else if (mine(p)) {
            m = cur;
            st = curStance;
            s = cur != null ? secs(curStart) : 0;
            power = curPower;
            if (charging && cur == null) {
                ClientPlayerEntity cp = (ClientPlayerEntity) p;
                m = Deck.pick(row(cp), true, 0);
                st = stance;
                wind = Math.min(1, secs(chargeAt) / Fighting.FULL_CHARGE);
                s = 0;
            }
        } else {
            Act a = MOVES.get(p.getId());
            Long ch = CHARGES.get(p.getId());
            if (ch != null && (a == null || secs(a.start) >= a.move.length())) {
                // Someone else winding up a heavy: we don't know which yet, so it's their back-stance-free
                // heavy from where they stand (the load-up reads the same).
                m = Fighting.MOVES.length > 0 ? heavyFor(STANCES.getOrDefault(p.getId(), Fighting.TR)) : null;
                st = STANCES.getOrDefault(p.getId(), Fighting.TR);
                wind = Math.min(1, secs(ch) / Fighting.FULL_CHARGE);
                s = 0;
                power = 1;
            } else {
                if (a == null || secs(a.start) >= a.move.length()) return;
                m = a.move;
                st = a.stance;
                s = secs(a.start);
                power = a.power;
            }
        }
        if (m == null) return;
        moveS = s;
        moveWind = wind;

        // Which hit of the move is going (a combo throws several), and how far out it is: 0 at the guard,
        // 1 at full extension. Speeding up all the way into contact, a beat held there, then drawn back.
        int hit = m.hits() > 1 && m.interval() > 0 ? Math.min(m.hits() - 1, (int) (s / m.interval())) : 0;
        float u = s - hit * m.interval();
        float end = hit < m.hits() - 1 ? m.interval() : m.length() - hit * m.interval();
        float c = m.contact(), hold = (m.heavy() ? 0.07f : 0.04f) + (m.leg() ? 0.03f : 0); // a kick holds its full extension a beat longer
        float k = Contact.stopK(p.getId(), strikeK(m, u, c, end, hold, hit, wind)); // blocked: stopped where it met the block
        // Into a raised guard: the limb meets it, it doesn't pass into it (whether it lands is the server's
        // to say; what's drawn never goes through an arm).
        if (k > 0.86f && Contact.guardAhead(p)) k = 0.86f;
        // Part by part: the hips lead, the chest follows a beat later, the arm last (the fist arrives
        // after the body has already turned into it), and they settle back in the same order.
        float kHips = strikeK(m, u + 0.24f * c, c, end, hold, hit, wind), kChest = strikeK(m, u + 0.12f * c, c, end, hold, hit, wind);
        boolean right = Fighting.rightLimb(m, st, hit);
        StrikeGlow.set(p.getId(), m.leg() ? (right ? StrikeGlow.RIGHT_LEG : StrikeGlow.LEFT_LEG) : (right ? StrikeGlow.RIGHT_ARM : StrikeGlow.LEFT_ARM), m.heavy(), k, wind, power);
        float out_ = right ? -1 : 1; // the limb's outside (model x: right is negative)
        float mass = m.heavy() ? 0.6f + 0.8f * power : 1;
        float sign = right ? -1 : 1; // a right-side strike turns the chest to the left

        if (wind > 0 && whirlwind(m)) {
            // Gathering the wind: both arms turning slow circles out to the sides, sinking lower as it builds.
            float tt = (System.nanoTime() % 6_283_185_307L) / 1e9f * 6;
            float g = ease(wind);
            out.set(Bone.RIGHT_ARM, Pose.PITCH, out.get(Bone.RIGHT_ARM, Pose.PITCH) * (1 - g) + g * (-50 + 28 * MathHelper.sin(tt)));
            out.set(Bone.LEFT_ARM, Pose.PITCH, out.get(Bone.LEFT_ARM, Pose.PITCH) * (1 - g) + g * (-50 + 28 * MathHelper.sin(tt + MathHelper.PI)));
            out.set(Bone.RIGHT_ARM, Pose.ROLL, out.get(Bone.RIGHT_ARM, Pose.ROLL) * (1 - g) + g * (38 + 12 * MathHelper.cos(tt)));
            out.set(Bone.LEFT_ARM, Pose.ROLL, out.get(Bone.LEFT_ARM, Pose.ROLL) * (1 - g) + g * (-38 - 12 * MathHelper.cos(tt)));
            out.set(Bone.RIGHT_FOREARM, Pose.PITCH, MathHelper.lerp(g, out.get(Bone.RIGHT_FOREARM, Pose.PITCH), 30));
            out.set(Bone.LEFT_FOREARM, Pose.PITCH, MathHelper.lerp(g, out.get(Bone.LEFT_FOREARM, Pose.PITCH), 30));
            out.offset[1] += 2.2f * g;
            out.set(Bone.RIGHT_SHIN, Pose.PITCH, out.get(Bone.RIGHT_SHIN, Pose.PITCH) + 28 * g);
            out.set(Bone.LEFT_SHIN, Pose.PITCH, out.get(Bone.LEFT_SHIN, Pose.PITCH) + 28 * g);
            return;
        }
        // How loaded it is (0..1): the wind-up of a heavy, or the first part of any strike.
        float tell = k < 0 ? -k / 0.4f : 0;
        boolean onTheRun = p.isOnGround() && Math.hypot(p.getX() - p.prevX, p.getZ() - p.prevZ) > 0.17;
        if (tell > 0 && onTheRun && !m.leg()) {
            // Loading it on the run: the legs keep running (nothing drawn over them), the striking shoulder
            // drawn back and the fist cocked by the ribs, the other arm still pumping; it builds as it charges.
            Bone arm = right ? Bone.RIGHT_ARM : Bone.LEFT_ARM, fore = right ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM;
            float g = ease(Math.min(1, tell));
            // (Drawn back at the shoulder, elbow high behind, the fist by the cheek: it goes out level.)
            out.set(arm, MathHelper.lerp(g, out.get(arm, Pose.PITCH), 62), MathHelper.lerp(g, out.get(arm, Pose.YAW), out_ * 12), MathHelper.lerp(g, out.get(arm, Pose.ROLL), -out_ * 22));
            out.set(fore, Pose.PITCH, MathHelper.lerp(g, out.get(fore, Pose.PITCH), 128));
            out.set(Bone.CHEST, Pose.YAW, out.get(Bone.CHEST, Pose.YAW) - sign * 16 * g);
            out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) + 6 * g);
            tell = 0;
        }
        if (tell > 0) {
            // The whole body says which side: weight onto the back foot of that side, the shoulder on the
            // striking side drawn back and dropped, the head tucked; a swinging strike's arm cocked out wide.
            out.set(Bone.CHEST, Pose.ROLL, out.get(Bone.CHEST, Pose.ROLL) + sign * 9 * tell);
            out.set(Bone.ROOT, Pose.ROLL, out.get(Bone.ROOT, Pose.ROLL) + sign * 4 * tell);
            out.set(Bone.HEAD, Pose.PITCH, out.get(Bone.HEAD, Pose.PITCH) + 6 * tell);
            out.offset[0] += -out_ * 1.2f * tell;
            Bone arm = right ? Bone.RIGHT_ARM : Bone.LEFT_ARM;
            if (m.path() == Path.HOOK || m.path() == Path.BACKFIST || m.path() == Path.ELBOW || m.path() == Path.OVERHAND)
                out.set(arm, Pose.ROLL, out.get(arm, Pose.ROLL) - out_ * 28 * tell);
            if (m.leg()) {
                // A kick: leaning away over the standing leg, arms opening for balance.
                out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) - 10 * tell);
                out.set(Bone.RIGHT_ARM, Pose.ROLL, out.get(Bone.RIGHT_ARM, Pose.ROLL) + 14 * tell);
                out.set(Bone.LEFT_ARM, Pose.ROLL, out.get(Bone.LEFT_ARM, Pose.ROLL) - 14 * tell);
            }
        }

        Vec3d pos = p.getLerpedPos(td);
        float bodyYaw = MathHelper.lerpAngleDegrees(td, p.prevBodyYaw, p.bodyYaw);
        // The deck preview aims straight ahead of the body as drawn (as at an opponent in front).
        Vec3d aimW = mine(p) && previewing
            ? pos.add(0, p.getStandingEyeHeight(), 0).add(Vec3d.fromPolar(0, bodyYaw).multiply(m.leg() ? 1.1 : 1.0)).add(0, aimDrop(m), 0)
            : aimPoint(p, td, m);
        Vector3f aim = Animator.toModel(aimW, pos, bodyYaw);

        if (m.leg()) {
            kick(p, out, m, k, right, out_, sign, mass, aim, pos, bodyYaw);
            if (mine(p) && cur != null) limbTd = td;
            return;
        }

        // The body behind a hand strike.
        float twist = (switch (m.path()) {
            case STRAIGHT -> m.lead() ? 12 : 28;
            case HOOK -> 30;
            case UPPER -> 18;
            case OVERHAND, PALM -> 32;
            case SUPERMAN -> 20;
            default -> 0; // spinning strikes: the spin itself turns the body (see bodyTurn)
        }) * mass;
        out.set(Bone.CHEST, Pose.YAW, out.get(Bone.CHEST, Pose.YAW) + sign * twist * kChest);
        out.set(Bone.ROOT, Pose.YAW, out.get(Bone.ROOT, Pose.YAW) + sign * twist * 0.4f * kHips);
        if (m.path() == Path.UPPER) {
            // Dip into the legs, then drive up through them onto the toes, chest rising and leaning back.
            // (A quick dip, then the whole drive up: the legs, hips and chest snap up behind the fist.)
            float dip = k < 0 ? Math.min(1, -k / 0.3f) : k < 0.15f ? 1 : 1 - ease((k - 0.15f) / 0.3f);
            float rise = k > 0.15f ? 1 - (float) Math.pow(1 - Math.min(1, (k - 0.15f) / 0.5f), 3) : 0;
            out.offset[1] += 3.0f * dip * mass - 2.4f * rise * mass;
            out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) + 16 * dip - 18 * rise);
            out.set(Bone.CHEST, Pose.YAW, out.get(Bone.CHEST, Pose.YAW) + sign * 14 * rise * kChest); // the hip turns into it
            out.set(Bone.RIGHT_SHIN, Pose.PITCH, out.get(Bone.RIGHT_SHIN, Pose.PITCH) + 35 * dip);
            out.set(Bone.LEFT_SHIN, Pose.PITCH, out.get(Bone.LEFT_SHIN, Pose.PITCH) + 35 * dip);
            out.set(Bone.RIGHT_LEG, Pose.PITCH, out.get(Bone.RIGHT_LEG, Pose.PITCH) - 18 * dip);
            out.set(Bone.LEFT_LEG, Pose.PITCH, out.get(Bone.LEFT_LEG, Pose.PITCH) - 18 * dip);
        } else if (m.path() == Path.SUPERMAN) {
            // Flying in flat: the body tips forward behind the fist, the legs trailing.
            out.set(Bone.ROOT, Pose.PITCH, out.get(Bone.ROOT, Pose.PITCH) + 45 * Math.max(0, k));
            out.set(Bone.RIGHT_LEG, Pose.PITCH, out.get(Bone.RIGHT_LEG, Pose.PITCH) + 35 * Math.max(0, k));
            out.set(Bone.LEFT_LEG, Pose.PITCH, out.get(Bone.LEFT_LEG, Pose.PITCH) + 45 * Math.max(0, k));
            Bone other = right ? Bone.LEFT_ARM : Bone.RIGHT_ARM;
            out.set(other, Pose.PITCH, out.get(other, Pose.PITCH) + 50 * Math.max(0, k));
        } else {
            out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) + (m.heavy() ? 9 : 5) * k);
            out.offset[2] -= (m.heavy() ? 3.5f * mass : 2f) * k;
            if (m.heavy()) out.offset[1] += 0.9f * Math.abs(k);
        }

        boolean wind_ = whirlwind(m);
        if (wind_) {
            // Senpu-ryu: low and flowing. The body sinks and lunges in behind the strike, the free hand
            // leads open towards them and then snaps back to the hip as the strike lands (pulling them in).
            float kk = Math.max(0, k);
            out.set(Bone.CHEST, Pose.YAW, out.get(Bone.CHEST, Pose.YAW) + sign * twist * 0.35f * kChest);
            out.offset[1] += 1.3f + 0.6f * kk;
            out.offset[2] -= 1.8f * kk;
            out.set(Bone.RIGHT_SHIN, Pose.PITCH, out.get(Bone.RIGHT_SHIN, Pose.PITCH) + 18);
            out.set(Bone.LEFT_SHIN, Pose.PITCH, out.get(Bone.LEFT_SHIN, Pose.PITCH) + 18);
            if (!(m.heavy() && m.path() == Path.PALM)) {
                Bone oArm = right ? Bone.LEFT_ARM : Bone.RIGHT_ARM, oFore = right ? Bone.LEFT_FOREARM : Bone.RIGHT_FOREARM;
                float lead = k < 0 ? 1 : 1 - ease(Math.min(1, kk * 1.4f));
                out.set(oArm, Pose.PITCH, MathHelper.lerp(lead, 25, -72));
                out.set(oArm, Pose.YAW, MathHelper.lerp(lead, 0, out_ * 18));
                out.set(oArm, Pose.ROLL, MathHelper.lerp(lead, -out_ * 12, out_ * 6));
                out.set(oFore, Pose.PITCH, MathHelper.lerp(lead, 95, 12));
            }
        }

        // The fist's path, from where the guard holds it to where it lands.
        Bone arm = right ? Bone.RIGHT_ARM : Bone.LEFT_ARM, fore = right ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM;
        Vector3f shoulder = new Vector3f(right ? -5 : 5, 2, 0);
        Vector3f guardFist = Ragdoll.joints(out)[right ? Ragdoll.RH : Ragdoll.LH];
        // A straight from wherever the hand was (swinging low on the run, hanging loose): it starts up at
        // the cheek, never from under the waist, so it travels level out to them.
        if ((m.path() == Path.STRAIGHT || m.path() == Path.PALM || m.path() == Path.HOOK || m.path() == Path.OVERHAND) && guardFist.y > 3.5f)
            guardFist = new Vector3f(out_ * 4f, 0.5f, -2.5f);
        Vector3f fist;
        if (m.path() == Path.BACKFIST) {
            // The arm swings out wide to its side and the spin carries it round into them, back of the fist first.
            fist = new Vector3f(guardFist).lerp(new Vector3f(out_ * 15.5f, 3, -3), Math.max(0, k));
        } else if (m.path() == Path.ELBOW) {
            // The elbow comes up level and out to the side, the fist tucked at the chest; the spin drives it in.
            fist = new Vector3f(guardFist).lerp(new Vector3f(out_ * 2.5f, 2.5f, -4.5f), Math.max(0, k));
        } else if (m.path() == Path.UPPER && k >= 0) {
            // Down to the hip first, then up through the line.
            Vector3f low = new Vector3f(out_ * 1.5f, 9, -4);
            // Dropped low fast, then driven up hard (fast out of the bottom, arriving with everything in it).
            fist = k < 0.15f ? new Vector3f(guardFist).lerp(low, ease(k / 0.15f))
                : new Vector3f(low).lerp(aim, 1 - (float) Math.pow(1 - (k - 0.15f) / 0.85f, 2.2));
        } else if (k < 0 && wind_) {
            // Senpu: the hand circles up and back beside the head before it comes in.
            float tl = Math.min(1, -k / 0.4f);
            fist = new Vector3f(guardFist).add(out_ * 2.5f * tl, -5.5f * tl, 3.5f * tl);
        } else if (k < 0 && chambered(m)) {
            // A punch's load: the fist drawn back to the ribs on its own side, the elbow out and behind (the
            // shoulder and hip coiled with it), never folded up by the face.
            // (Placed against the chest as it's turned and coiled, so the load sits right whatever the twist.)
            fist = new Vector3f(guardFist).lerp(Animator.armFrame(out).transformPosition(chamber(m, out_)), Math.min(1, -k / 0.45f));
        } else if (k < 0) {
            Vector3f back = new Vector3f(guardFist).sub(aim).normalize().mul(6 * -k); // drawn back, away from them
            fist = new Vector3f(guardFist).add(back);
        } else if (wind_) {
            // Senpu: in on a spiral, never a straight line (each hit of a flurry turning the other way).
            fist = new Vector3f(guardFist).lerp(aim, ease(k));
            float arc = MathHelper.sin(MathHelper.PI * k);
            float turn = hit % 2 == 0 ? 1 : -1;
            fist.add(out_ * 4.5f * arc, -3.5f * arc * turn, 1.5f * arc);
        } else {
            fist = new Vector3f(guardFist).lerp(aim, k);
            float arc = MathHelper.sin(MathHelper.PI * k);
            switch (m.path()) {
                case HOOK -> fist.add(out_ * 6 * arc, -1 * arc, 0);
                case OVERHAND -> fist.add(out_ * 2 * arc, -5 * arc, 0);
                default -> { }
            }
        }
        Matrix4f frame = Animator.armFrame(out).invert();
        Vector3f pole = m.path() == Path.ELBOW || m.path() == Path.HOOK
            ? new Vector3f(out_, -0.15f, 0.25f)                                // elbow up and out to the side
            : m.path() == Path.BACKFIST ? new Vector3f(out_ * 0.3f, 0.2f, 1)   // arm out straight, elbow back
            : new Vector3f(out_ * 0.3f, 1, 0.45f);                             // elbow down, behind the punch
        if (chambered(m)) {
            // Loaded, the elbow out and back behind the body; driving through, down and a little out beneath the
            // fist (the arm extends straight along its line, the elbow never tucked against the ribs).
            float ld = k < 0 ? Math.min(1, -k / 0.45f) : 0;
            Vector3f loaded = m.path() == Path.OVERHAND ? new Vector3f(out_, -0.5f, 0.6f) : new Vector3f(out_, -0.1f, 0.35f);
            pole = new Vector3f(out_ * 0.7f, 0.75f, 0.2f).lerp(loaded, ld);
        }
        Animator.reach(out, arm, fore, shoulder, fist, frame, 1, pole);
        if (mine(p) && wind > 0) HitDebug.charge(m, wind, k, out, right);
        if (wind_ && m.heavy() && m.path() == Path.PALM) {
            // Tempest palm: both palms driven out together, side by side.
            Bone oArm = right ? Bone.LEFT_ARM : Bone.RIGHT_ARM, oFore = right ? Bone.LEFT_FOREARM : Bone.RIGHT_FOREARM;
            Vector3f oShoulder = new Vector3f(right ? 5 : -5, 2, 0);
            Vector3f oGuard = Ragdoll.joints(out)[right ? Ragdoll.LH : Ragdoll.RH];
            Vector3f oFist = k < 0 ? new Vector3f(oGuard).add(-out_ * 2.5f * Math.min(1, -k / 0.4f), -5.5f * Math.min(1, -k / 0.4f), 3.5f * Math.min(1, -k / 0.4f))
                : new Vector3f(oGuard).lerp(new Vector3f(aim).add(-out_ * 3.2f, 1, 0), ease(k));
            Animator.reach(out, oArm, oFore, oShoulder, oFist, frame, 1, new Vector3f(-out_ * 0.3f, 1, 0.45f));
        }
        if (wind_) senpuArms(out, m, k, right, out_);
        if (wind_ && m.from() == Fighting.From.AIR && m.heavy()) {
            // The meteor heel: the leg swung up overhead, then driven straight down like an axe.
            Bone leg = right ? Bone.RIGHT_LEG : Bone.LEFT_LEG, shin = right ? Bone.RIGHT_SHIN : Bone.LEFT_SHIN;
            float kk2 = Math.max(0, k), up = k < 0 ? Math.min(1, -k / 0.4f) : 1 - ease(kk2);
            toward(out, leg, Math.max(Math.min(1, -k / 0.4f), Math.min(1, kk2 * 3)), -165 * up - 10 * (1 - up), 0, 0);
            toward(out, shin, 1, 4, 0, 0);
        }
        if (m.from() == Fighting.From.AIR || m.heavy() || wind_) trail(p.getId(), right ? Ragdoll.RH : Ragdoll.LH, m.heavy());
        if (mine(p) && cur != null) {
            limbPrev = limbNow;
            limbTd = td;
            Vector3f[] jt = Ragdoll.joints(out);
            limbNow = Ragdoll.toWorld(jt[right ? Ragdoll.RH : Ragdoll.LH], pos, bodyYaw);
            limbMidPrev = limbMid;
            limbMid = Ragdoll.toWorld(jt[right ? Ragdoll.RE : Ragdoll.LE], pos, bodyYaw); // the elbow: the forearm hits too
            limbRoot = Ragdoll.toWorld(jt[right ? Ragdoll.RS : Ragdoll.LS], pos, bodyYaw); // the shoulder: the upper arm too
        }
    }

    /**
     * A kick: the knee chambers up, then the foot drives out along the kick's line (straight through,
     * whipping round, low to the leg, back behind you) while the hips turn and the body counter-leans
     * over the standing leg. A dropkick throws both feet, the body laid out behind them.
     */
    private static void kick(PlayerEntity p, Pose out, Move m, float k, boolean right, float out_, float sign, float mass, Vector3f aim, Vec3d pos, float bodyYaw) {
        float kk = Math.max(0, k);
        Bone leg = right ? Bone.RIGHT_LEG : Bone.LEFT_LEG, shin = right ? Bone.RIGHT_SHIN : Bone.LEFT_SHIN;
        Bone standShin = right ? Bone.LEFT_SHIN : Bone.RIGHT_SHIN;
        Vector3f hip = new Vector3f(right ? -1.9f : 1.9f, 12, 0);
        // Kicks go out, not up: the line from the hip is kept low (a roundhouse rises a little, a front or
        // side kick drives nearly level, a low kick goes down), and reaches out at least most of a leg.
        if (!whirlwind(m) && Fighting.flip(m) == 0 && m.path() != Path.KNEE && m.from() != Fighting.From.AIR) aim = flatten(aim, hip, switch (m.path()) {
            case ROUNDHOUSE -> 28f;
            case FRONT_KICK -> 16f;
            case SIDE_KICK -> 14f;
            case BACK_KICK -> 14f;
            case LOW_KICK -> -26f;
            case DROPKICK -> -4f; // both feet driven level into them (a touch down), never up
            default -> 16f;
        });

        // The body: hips turning into it, leaning back over the standing leg (forward for a back kick).
        float hips = m.turns() ? 0 : switch (m.path()) {
            case ROUNDHOUSE -> 45;
            case SIDE_KICK -> 70;
            case LOW_KICK -> 25;
            default -> 8;
        } * mass;
        float lean = switch (m.path()) {
            case BACK_KICK -> 28;
            case KNEE -> 8;
            case DROPKICK -> 0;
            case SIDE_KICK -> -22;
            default -> -14;
        };
        // The hips turn over the standing foot (it stays planted, the body pivoting on it), the chest
        // counter-twisting a little so the turn reads through the whole body.
        float turnBefore = out.get(Bone.ROOT, Pose.YAW);
        out.set(Bone.ROOT, Pose.YAW, turnBefore + sign * hips * kk);
        out.set(Bone.CHEST, Pose.YAW, out.get(Bone.CHEST, Pose.YAW) - sign * hips * 0.35f * kk);
        Vector3f standFoot = new Vector3f(right ? 1.9f : -1.9f, 0, 0);
        Vector3f was = new org.joml.Quaternionf().rotationY((float) Math.toRadians(turnBefore)).transform(new Vector3f(standFoot));
        Vector3f now = new org.joml.Quaternionf().rotationY((float) Math.toRadians(out.get(Bone.ROOT, Pose.YAW))).transform(new Vector3f(standFoot));
        out.offset[0] += was.x - now.x;
        out.offset[2] += was.z - now.z;
        Bone standLeg = right ? Bone.LEFT_LEG : Bone.RIGHT_LEG;
        out.set(standLeg, Pose.YAW, out.get(standLeg, Pose.YAW) - sign * hips * 0.6f * kk); // the foot stays pointing where it was
        out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) + lean * kk);
        if (m.path() == Path.SIDE_KICK) out.set(Bone.CHEST, Pose.ROLL, out.get(Bone.CHEST, Pose.ROLL) - out_ * 18 * kk);
        out.set(standShin, Pose.PITCH, out.get(standShin, Pose.PITCH) + 14 * kk);
        // Hands stay up to guard while the leg works.
        if (m.path() == Path.DROPKICK) {
            // Laid out behind both feet, the hips kept up at their height and carried forward into it (the
            // body turns about the hips, not the feet, so it flies at them instead of falling back).
            out.set(Bone.ROOT, Pose.PITCH, out.get(Bone.ROOT, Pose.PITCH) - 70 * kk);
            float a70 = (float) Math.toRadians(70 * kk);
            out.offset[1] -= 12 * (1 - MathHelper.cos(a70)) + 3 * kk;
            out.offset[2] -= 12 * MathHelper.sin(a70) * 0.9f;
            out.set(Bone.RIGHT_ARM, Pose.ROLL, out.get(Bone.RIGHT_ARM, Pose.ROLL) + 40 * kk);
            out.set(Bone.LEFT_ARM, Pose.ROLL, out.get(Bone.LEFT_ARM, Pose.ROLL) - 40 * kk);
        }

        boolean wind_ = whirlwind(m);
        if (wind_) {
            // Senpu kicks: up on the toes of the standing foot, arms flung out wide like wings, the body
            // corkscrewing in the air; the cyclone kick leaves the ground altogether.
            out.offset[1] -= 1.2f * kk;
            out.set(Bone.RIGHT_ARM, Pose.ROLL, out.get(Bone.RIGHT_ARM, Pose.ROLL) + 48 * kk);
            out.set(Bone.LEFT_ARM, Pose.ROLL, out.get(Bone.LEFT_ARM, Pose.ROLL) - 48 * kk);
            out.set(Bone.RIGHT_ARM, Pose.PITCH, MathHelper.lerp(kk, out.get(Bone.RIGHT_ARM, Pose.PITCH), -18));
            out.set(Bone.LEFT_ARM, Pose.PITCH, MathHelper.lerp(kk, out.get(Bone.LEFT_ARM, Pose.PITCH), -18));
            out.set(Bone.RIGHT_FOREARM, Pose.PITCH, MathHelper.lerp(kk, out.get(Bone.RIGHT_FOREARM, Pose.PITCH), 12));
            out.set(Bone.LEFT_FOREARM, Pose.PITCH, MathHelper.lerp(kk, out.get(Bone.LEFT_FOREARM, Pose.PITCH), 12));
            if (m.from() == Fighting.From.AIR) out.set(Bone.ROOT, Pose.ROLL, out.get(Bone.ROOT, Pose.ROLL) + sign * 28 * MathHelper.sin(MathHelper.PI * kk));
            if (m.heavy() && m.turns()) {
                float hop = MathHelper.sin(MathHelper.PI * kk);
                out.offset[1] -= 6 * hop;
                out.set(standShin, Pose.PITCH, out.get(standShin, Pose.PITCH) + 70 * hop);
                out.set(right ? Bone.LEFT_LEG : Bone.RIGHT_LEG, Pose.PITCH, out.get(right ? Bone.LEFT_LEG : Bone.RIGHT_LEG, Pose.PITCH) - 40 * hop);
                out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) - 14 * hop);
            }
            if (m.path() == Path.SIDE_KICK && m.heavy()) out.set(Bone.CHEST, Pose.ROLL, out.get(Bone.CHEST, Pose.ROLL) - out_ * 20 * kk);
        }

        Matrix4f inv = Ragdoll.rootFrame(out).invert();
        if (m.path() == Path.KNEE) {
            // The knee drives up into them; the foot tucked under.
            out.set(leg, Pose.PITCH, out.get(leg, Pose.PITCH) - 105 * kk);
            out.set(shin, Pose.PITCH, out.get(shin, Pose.PITCH) + 115 * kk);
            out.set(Bone.RIGHT_ARM, Pose.PITCH, out.get(Bone.RIGHT_ARM, Pose.PITCH) - 30 * kk);
            out.set(Bone.LEFT_ARM, Pose.PITCH, out.get(Bone.LEFT_ARM, Pose.PITCH) - 30 * kk);
        } else {
            // Rest, chamber, extension.
            Vector3f rest = new Vector3f(hip.x, 24, 0);
            float chamberY = m.path() == Path.LOW_KICK ? 19 : 16;
            Vector3f chamber = new Vector3f(hip.x + (m.path() == Path.ROUNDHOUSE ? out_ * 3 : 0), chamberY, m.path() == Path.BACK_KICK ? 3 : -3);
            // The foot goes out to the leg's full length along the line to where it's aimed: at contact the
            // leg is straight (a kick that lands bent-kneed has no snap).
            Vector3f toAim = new Vector3f(aim).sub(hip);
            // (11.9 of a 12-pixel leg: straight, with only a hint of give at the knee.)
            Vector3f target = toAim.lengthSquared() < 1e-4f ? clampReach(hip, aim, 11.9f) : new Vector3f(hip).add(toAim.normalize().mul(11.9f));
            Vector3f foot;
            if (m.turns() && spinReach(m, right) != null) {
                // A spinning kick: the leg chambers through the turn and goes out along its own line in the
                // body's frame (straight back for a back kick, wide on its side for a hook), reaching full
                // length just as the turn brings that line onto them (see bodyTurn), then folds back in
                // the same way as the turn carries on. Never swept across at the end.
                Matrix4f body = Ragdoll.rootFrame(out);
                Vector3f reach = spinReach(m, right);
                boolean back = m.path() == Path.BACK_KICK;
                Vector3f restB = body.transformPosition(new Vector3f(rest));
                Vector3f chamberB = body.transformPosition(back ? new Vector3f(hip.x, 16, -4) : new Vector3f(hip.x + out_ * 3, 15, -3));
                Vector3f outB = body.transformPosition(new Vector3f(reach));
                if (kk < 0.45f) foot = restB.lerp(chamberB, ease(kk / 0.45f));
                else foot = chamberB.lerp(outB, ease((kk - 0.45f) / 0.55f));
            } else if (m.turns()) {
                Matrix4f body = Ragdoll.rootFrame(out);
                Vector3f restB = body.transformPosition(new Vector3f(rest));
                Vector3f chamberB = body.transformPosition(new Vector3f(hip.x + out_ * 3, 16, -2));
                foot = kk < 0.4f ? restB.lerp(chamberB, ease(kk / 0.4f)) : chamberB.lerp(target, ease((kk - 0.4f) / 0.6f));
            } else if (wind_ && m.path() == Path.ROUNDHOUSE) {
                // The crescent: the leg swings up wide on its own side, across the front through them in
                // an arc, and on past to the inside.
                Vector3f wideOut = new Vector3f(hip.x + out_ * 9, 13, -4);
                Vector3f over = new Vector3f(target).add(out_ * 1.5f, -4.5f, 0);
                Vector3f past = new Vector3f(target).add(-out_ * 6, 1.5f, 1);
                if (kk < 0.25f) foot = new Vector3f(rest).lerp(wideOut, ease(kk / 0.25f));
                else {
                    float x = (kk - 0.25f) / 0.75f, a = (1 - x) * (1 - x), b = 2 * (1 - x) * x, cq = x * x;
                    foot = new Vector3f(wideOut).mul(a).add(new Vector3f(over).mul(b)).add(new Vector3f(past).mul(cq));
                }
                out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) - 10 * kk);
            } else if (wind_ && m.path() == Path.FRONT_KICK) {
                // The rising crescent: a straight leg swept up high in front, through them and above.
                Vector3f high = new Vector3f(target).add(0, -7, 1);
                foot = kk < 0.75f ? new Vector3f(rest).lerp(target, ease(kk / 0.75f)) : new Vector3f(target).lerp(high, ease((kk - 0.75f) / 0.25f));
                out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) - 22 * kk);
            } else if (kk < 0.4f) foot = new Vector3f(rest).lerp(chamber, ease(kk / 0.4f));
            else {
                float x = (kk - 0.4f) / 0.6f;
                foot = new Vector3f(chamber).lerp(target, x);
                if (m.path() == Path.ROUNDHOUSE) foot.add(out_ * 6 * MathHelper.sin(MathHelper.PI * x), -1.5f * MathHelper.sin(MathHelper.PI * x), 0);
            }
            Vector3f pole = m.turns() && m.path() == Path.BACK_KICK ? new Vector3f(0, 1, 0.3f) // spinning back kick: knee down, heel driving back
                : switch (m.path()) {
                case ROUNDHOUSE -> new Vector3f(out_, -0.2f, -0.4f); // knee turned out to the side
                case SIDE_KICK -> new Vector3f(out_ * 0.25f, -0.45f, -1); // knee the way the chest faces (never in across the body)
                case BACK_KICK -> new Vector3f(0, 0, 1);                       // knee behind
                default -> new Vector3f(out_ * 0.15f, 0, -1);                  // knee forward
            };
            Animator.kickLeg(out, leg, shin, hip, foot, inv, 1, pole);
            if (m.path() == Path.DROPKICK) {
                Bone leg2 = right ? Bone.LEFT_LEG : Bone.RIGHT_LEG, shin2 = right ? Bone.LEFT_SHIN : Bone.RIGHT_SHIN;
                Vector3f hip2 = new Vector3f(-hip.x, 12, 0);
                Vector3f foot2 = new Vector3f(foot).add(-hip.x * 2, 0, 0);
                Animator.kickLeg(out, leg2, shin2, hip2, foot2, inv, 1, new Vector3f(-out_ * 0.15f, 0, -1));
            }
        }
        if (wind_) senpuLegs(out, m, kk, right, out_);
        if (Fighting.hop(m) > 0 && !p.isOnGround()) flyTuck(out, m, kk, right);
        if (Fighting.flip(m) != 0 && moveWind <= 0) flyFlip(out, m, moveS, right);
        if (m.from() == Fighting.From.AIR || m.heavy() || wind_) {
            Vector3f[] jj = Ragdoll.joints(out);
            trail(p.getId(), m.path() == Path.KNEE ? (right ? Ragdoll.RK : Ragdoll.LK) : (right ? Ragdoll.RF : Ragdoll.LF), m.heavy());
        }
        if (mine(p) && cur != null) {
            limbPrev = limbNow;
            Vector3f[] j = Ragdoll.joints(out);
            limbNow = Ragdoll.toWorld(m.path() == Path.KNEE ? j[right ? Ragdoll.RK : Ragdoll.LK] : j[right ? Ragdoll.RF : Ragdoll.LF], pos, bodyYaw);
            limbMidPrev = limbMid;
            limbMid = Ragdoll.toWorld(m.path() == Path.KNEE ? j[right ? Ragdoll.RHIP : Ragdoll.LHIP] : j[right ? Ragdoll.RK : Ragdoll.LK], pos, bodyYaw); // the shin (the thigh for a knee)
            limbRoot = Ragdoll.toWorld(j[right ? Ragdoll.RHIP : Ragdoll.LHIP], pos, bodyYaw); // the hip: the thigh too
        }
    }

    /** Blend a bone's three angles towards (pitch, yaw, roll) by w. */
    private static void toward(Pose out, Bone b, float w, float pitch, float yaw, float roll) {
        Fluid.toward(out, b, w, pitch, yaw, roll); // as one rotation (see Fluid)
    }

    /**
     * Senpu-ryu's arms, set joint by joint (not reached for), so each strike has its exact shape: a palm
     * loads high beside the head and thrusts out straight and level, a backfist is flung out to the side
     * and the spin whips it round, the elbow folds tight and leads, the tempest palm drives both out.
     * Outward roll is -out_ (right arm +, left arm -).
     */
    private static void senpuArms(Pose out, Move m, float k, boolean right, float out_) {
        Bone arm = right ? Bone.RIGHT_ARM : Bone.LEFT_ARM, fore = right ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM;
        Bone oArm = right ? Bone.LEFT_ARM : Bone.RIGHT_ARM, oFore = right ? Bone.LEFT_FOREARM : Bone.RIGHT_FOREARM;
        float load = k < 0 ? Math.min(1, -k / 0.4f) : 0, kk = Math.max(0, k), hit = ease(kk), outR = -out_;
        if (m.from() == Fighting.From.AIR && m.heavy()) {
            // The meteor heel is the legs' (see senpuLegs); the arms fling up and out above it.
            toward(out, Bone.RIGHT_ARM, Math.max(load, hit), -150, 0, 30);
            toward(out, Bone.LEFT_ARM, Math.max(load, hit), -150, 0, -30);
            return;
        }
        switch (m.path()) {
            case PALM -> {
                // Loaded: the hand up and back by the ear, palm turned out; thrown: the arm straight and level.
                toward(out, arm, load, -150, 0, outR * 22);
                toward(out, fore, load, 75, 0, 0);
                toward(out, arm, hit, -92, -outR * 6, outR * 4);
                toward(out, fore, hit, 3, 0, 0);
                if (m.heavy()) {
                    // Tempest palm: both hands, side by side.
                    toward(out, oArm, load, -150, 0, -outR * 22);
                    toward(out, oFore, load, 75, 0, 0);
                    toward(out, oArm, hit, -92, outR * 6, -outR * 4);
                    toward(out, oFore, hit, 3, 0, 0);
                }
            }
            case BACKFIST -> {
                // Out to the side at shoulder height, straight; the turn of the body carries it round.
                toward(out, arm, load, -40, 0, outR * 30);
                toward(out, arm, hit, -88, 0, outR * 78);
                toward(out, fore, hit, 6, 0, 0);
                toward(out, oArm, hit, -30, 0, -outR * 10);
                toward(out, oFore, hit, 100, 0, 0);
            }
            case ELBOW -> {
                // Folded tight, raised level, the elbow point leading the spin.
                toward(out, arm, hit, -92, 0, outR * 35);
                toward(out, fore, hit, 140, 0, 0);
            }
            default -> { }
        }
    }

    /**
     * Senpu-ryu's legs, set joint by joint: crescents are straight legs that rise and sweep across in an
     * arc (outside in; the reverse crescent inside out), the rising crescent a straight leg swung up high
     * in front, the reaping sweep a low straight leg scything across, the meteor heel raised high and
     * driven down. Outward roll is -out_ (right leg +, left leg -).
     */
    private static void senpuLegs(Pose out, Move m, float kk, boolean right, float out_) {
        Bone leg = right ? Bone.RIGHT_LEG : Bone.LEFT_LEG, shin = right ? Bone.RIGHT_SHIN : Bone.LEFT_SHIN;
        float outR = -out_;
        float w = Math.min(1, kk * 3.5f); // into the authored shape fast, out of it as the move draws back
        switch (m.path()) {
            case ROUNDHOUSE -> {
                boolean reverse = m.from() == Fighting.From.BACK && !m.heavy() ? false : m.id().endsWith("reverse_crescent");
                float rise = ease(Math.min(1, kk / 0.3f));
                float sweep = ease(MathHelper.clamp((kk - 0.25f) / 0.75f, 0, 1));
                float from = reverse ? -22 : 52, to = reverse ? 55 : -24;
                toward(out, leg, w, -112 * rise, 0, outR * MathHelper.lerp(sweep, from, to));
                toward(out, shin, w, 6, 0, 0);
            }
            case FRONT_KICK -> {
                // Up through them and on above head height, straight-legged; the body leaning back under it.
                float up = kk < 0.75f ? ease(kk / 0.75f) * 0.86f : 0.86f + 0.14f * ease((kk - 0.75f) / 0.25f);
                toward(out, leg, w, -150 * up, 0, outR * 8);
                toward(out, shin, w, 4, 0, 0);
            }
            case LOW_KICK -> {
                float sweep = ease(MathHelper.clamp((kk - 0.2f) / 0.8f, 0, 1));
                toward(out, leg, w, -38, 0, outR * MathHelper.lerp(sweep, 45, -30));
                toward(out, shin, w, 5, 0, 0);
                out.offset[1] += 3 * w;
                Bone standShin = right ? Bone.LEFT_SHIN : Bone.RIGHT_SHIN;
                out.set(standShin, Pose.PITCH, out.get(standShin, Pose.PITCH) + 40 * w);
            }
            default -> { }
        }
    }

    /**
     * Tenkyaku-ryu's flying kicks, off the floor: the leg it isn't kicking with folds up tight under the
     * body (knee high, heel to the seat) and the body lays back a little behind the kick, the arms out
     * for balance, so the fighter hangs in the air on the kick instead of standing on nothing.
     */
    private static void flyTuck(Pose out, Move m, float kk, boolean right) {
        float w = Math.min(1, Math.max(0, kk) * 3 + 0.35f);
        Bone sLeg = right ? Bone.LEFT_LEG : Bone.RIGHT_LEG, sShin = right ? Bone.LEFT_SHIN : Bone.RIGHT_SHIN;
        boolean scissor = m.hits() > 1 && m.alternate();
        if (!scissor) {
            toward(out, sLeg, w, -68, 0, 0);
            toward(out, sShin, w, 118, 0, 0);
        }
        out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) - 8 * w);
        out.set(Bone.RIGHT_ARM, Pose.ROLL, out.get(Bone.RIGHT_ARM, Pose.ROLL) + 22 * w);
        out.set(Bone.LEFT_ARM, Pose.ROLL, out.get(Bone.LEFT_ARM, Pose.ROLL) - 22 * w);
        out.offset[1] -= 1.5f * w; // drawn up off its feet
    }

    /** The move being drawn right now: seconds in, and how charged its wind-up (for kick's flips). */
    private static float moveS, moveWind;

    /**
     * The whole body turning over through a kick, about the waist:
     *  - back: a moonsault. Laid back and over, so the kicking foot sweeps up through them and over the
     *    top (a flash kick), coming round to land on the feet.
     *  - front: a somersault, heel coming down over the top onto them.
     *  - corkscrew: a butterfly twist, the body laid out flat and spun round through the turn.
     * Over 85% of the move, slow at the ends, fast through the middle where the kick lands.
     */
    private static void flyFlip(Pose out, Move m, float s, boolean right) {
        float L = Math.max(0.1f, m.length()), u = MathHelper.clamp(s / L, 0, 1), c = MathHelper.clamp(m.contact() / L, 0.2f, 0.8f);
        Bone leg = right ? Bone.RIGHT_LEG : Bone.LEFT_LEG, shin = right ? Bone.RIGHT_SHIN : Bone.LEFT_SHIN;
        Bone sLeg = right ? Bone.LEFT_LEG : Bone.RIGHT_LEG, sShin = right ? Bone.LEFT_SHIN : Bone.RIGHT_SHIN;
        float side = right ? 1 : -1; // a leg's outward roll (right +)
        float air = MathHelper.clamp(Math.min(u / 0.12f, (1 - u) / 0.15f), 0, 1); // off the ground through the middle
        out.set(Bone.RIGHT_ARM, Pose.ROLL, out.get(Bone.RIGHT_ARM, Pose.ROLL) + 40 * air);
        out.set(Bone.LEFT_ARM, Pose.ROLL, out.get(Bone.LEFT_ARM, Pose.ROLL) - 40 * air);
        switch (Fighting.flip(m)) {
            case 1 -> {
                // The moonsault: laid back and over; the kicking leg goes up straight and sweeps up through
                // them as the body turns over (the flash kick), folds to land, the other tucked throughout.
                float legP, shinP;
                if (u < 0.12f) {
                    legP = -20 * (u / 0.12f);
                    shinP = 10;
                } else if (u < c) {
                    legP = MathHelper.lerp(ease((u - 0.12f) / (c - 0.12f)), -20, -155);
                    shinP = 4;
                } else if (u < c + 0.1f) {
                    legP = -155;
                    shinP = 4;
                } else if (u < 0.85f) {
                    float k = ease((u - c - 0.1f) / Math.max(0.05f, 0.75f - c));
                    legP = MathHelper.lerp(k, -155, -60);
                    shinP = MathHelper.lerp(k, 4, 80);
                } else {
                    float k = ease((u - 0.85f) / 0.15f);
                    legP = MathHelper.lerp(k, -60, 0);
                    shinP = MathHelper.lerp(k, 80, 5);
                }
                toward(out, leg, 1, legP, 0, side * 6);
                toward(out, shin, 1, shinP, 0, 0);
                toward(out, sLeg, air, -70, 0, -side * 8);
                toward(out, sShin, air, 112, 0, 0);
                out.offset[1] -= 6 * air;
                tipAboutWaist(out, new Vector3f(1, 0, 0), -360 * ease(MathHelper.clamp((u - 0.1f) / 0.78f, 0, 1)));
            }
            case 2 -> {
                // The somersault heel: over forwards tucked tight, coming out of it with the kicking leg up
                // straight overhead, and the heel chopped down onto them.
                float flipEnd = Math.max(0.3f, c - 0.14f);
                float rot = 360 * ease(MathHelper.clamp((u - 0.06f) / (flipEnd - 0.06f), 0, 1));
                float tuck = MathHelper.clamp(Math.min((u - 0.04f) / 0.1f, (flipEnd - u) / 0.08f), 0, 1);
                float legP, shinP;
                if (u < flipEnd - 0.08f) {
                    legP = -85 * tuck;
                    shinP = 118 * tuck;
                } else if (u < c - 0.04f) {
                    float k = ease((u - (flipEnd - 0.08f)) / Math.max(0.04f, c - 0.04f - (flipEnd - 0.08f)));
                    legP = MathHelper.lerp(k, -85, -168);
                    shinP = MathHelper.lerp(k, 118, 3);
                } else if (u < c + 0.04f) {
                    float k = ease((u - (c - 0.04f)) / 0.08f);
                    legP = MathHelper.lerp(k, -168, -40); // the chop
                    shinP = 3;
                } else {
                    float k = ease((u - c - 0.04f) / Math.max(0.05f, 1 - c - 0.04f));
                    legP = MathHelper.lerp(k, -40, 0);
                    shinP = MathHelper.lerp(k, 3, 5);
                }
                toward(out, leg, 1, legP, 0, side * 4);
                toward(out, shin, 1, shinP, 0, 0);
                toward(out, sLeg, tuck, -90, 0, 0);
                toward(out, sShin, tuck, 120, 0, 0);
                out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) + 28 * tuck);
                out.offset[1] -= 7 * tuck;
                tipAboutWaist(out, new Vector3f(1, 0, 0), rot);
            }
            case 3 -> {
                // The butterfly twist: laid out flat on its side through the spin, the kicking leg straight
                // out and round, the other trailing.
                float mid = MathHelper.sin(MathHelper.PI * u);
                float ext = MathHelper.clamp(1 - Math.abs(u - c) / 0.25f, 0, 1);
                // Both legs kept straight through the turn (a bent knee spun round reads as a broken one).
                toward(out, leg, 1, MathHelper.lerp(ext, -35, -85), 0, side * (18 + 22 * ext));
                toward(out, shin, 1, 4, 0, 0);
                toward(out, sLeg, mid, 12, 0, -side * 22);
                toward(out, sShin, mid, 6, 0, 0);
                out.set(Bone.RIGHT_ARM, Pose.ROLL, out.get(Bone.RIGHT_ARM, Pose.ROLL) + 15 * mid);
                out.set(Bone.LEFT_ARM, Pose.ROLL, out.get(Bone.LEFT_ARM, Pose.ROLL) - 15 * mid);
                out.offset[1] -= 5 * mid;
                tipAboutWaist(out, new Vector3f(0, 0, 1), side * 75 * mid);
            }
            default -> { }
        }
    }

    /** The kick's aim (model space: y down, -z ahead) kept at most maxUp degrees above level from the hip, and out at least 8 pixels. */
    private static Vector3f flatten(Vector3f aim, Vector3f hip, float maxUp) {
        float dx = aim.x - hip.x, dz = aim.z - hip.z, up = hip.y - aim.y;
        float h = (float) Math.sqrt(dx * dx + dz * dz);
        if (h < 1e-3f) {
            dx = 0;
            dz = -1;
            h = 1;
        }
        float nx = dx / h, nz = dz / h;
        float hh = Math.max(h, 10f); // out at least most of a leg (the height stays on the body, the reach goes out)
        float el = (float) Math.toDegrees(Math.atan2(up, hh));
        if (maxUp < 0) el = Math.min(el, maxUp); // a low kick: down at least that much
        else el = Math.min(el, maxUp);
        float nu = (float) Math.tan(Math.toRadians(el)) * hh;
        return new Vector3f(hip.x + nx * hh, hip.y - nu, hip.z + nz * hh);
    }

    /** A Senpu-ryu move (it has its own way of moving: see apply and kick). */
    static boolean whirlwind(Move m) {
        return m != null && m.id().startsWith("senpu:");
    }

    private static Vector3f clampReach(Vector3f root, Vector3f at, float reach) {
        Vector3f d = new Vector3f(at).sub(root);
        if (d.length() > reach) d.normalize().mul(reach);
        return d.add(root);
    }

    /**
     * The body taking a hit, from where it landed, what kind of strike and which side it came from:
     * an uppercut snaps the head back to look at the sky, a straight knocks it back, a hook or a kick to
     * the head whips it away from the side it came from; a body shot folds you; a low kick buckles that
     * knee. Heavies hit harder. Fast in, eased out. Added on top of everything else.
     */
    /**
     * How far out a strike is at time u into its hit (0 at the guard, 1 at full extension, negative while
     * loading). A charging heavy holds a load; a spin turns steadily into contact; a hand strike loads for
     * its first 45% and snaps through; otherwise it speeds into contact, holds a beat, and draws back.
     */
    /** Straight-line hand strikes, loaded from a chamber at the ribs (not hooks, elbows, backfists or uppercuts). */
    private static boolean chambered(Move m) {
        return !m.leg() && !whirlwind(m) && (m.path() == Path.STRAIGHT || m.path() == Path.PALM || m.path() == Path.SUPERMAN || m.path() == Path.OVERHAND);
    }

    /**
     * Where the fist loads to, against the chest (model pixels, y down, forward -z): the upper arm out
     * to the side from the shoulder, a touch low and back, and the forearm bent forward from the elbow, the
     * fist out ahead of it at chest height (cocked, ready to drive). An overhand cocks higher, by the ear.
     */
    private static Vector3f chamber(Move m, float out_) {
        return m.path() == Path.OVERHAND ? new Vector3f(out_ * 7.5f, -2f, 1.5f) : new Vector3f(out_ * 7f, 3.8f, -5f);
    }

    private static float strikeK(Move m, float u, float c, float end, float hold, int hit, float wind) {
        if (wind > 0) return -0.45f * ease(wind); // charging: the full load, held
        if (m.turns() && u < c) return MathHelper.clamp(u / c, 0, 1);
        if (u < c && !m.leg() && hit == 0) {
            // Speed ramp: a readable wind-up, a beat planted at the end of it (the weight set), then the
            // power let go, accelerating all the way into contact.
            float x = Math.max(0, u / c), load = 0.42f, plant = 0.54f;
            if (x < load) return -0.45f * ease(x / load);
            if (x < plant) return -0.45f;
            float y = (x - plant) / (1 - plant);
            return -0.45f + 1.45f * (float) Math.pow(y, 2.2);
        }
        if (u < c) {
            // Kicks and follow-up hits: slow out of the chamber, fast through the target.
            float x = Math.max(0, u / c);
            return (float) Math.pow(x, 2.3);
        }
        if (u < c + hold) return 1;
        return 1 - ease(Math.min(1, (u - c - hold) / Math.max(0.04f, end - c - hold)));
    }

    /** The heavy someone would throw from this stance with the starter deck (for showing their wind-up). */
    private static Move heavyFor(int stance) {
        Fighting.Style s = Fighting.STYLES[0];
        int[] row = s.starter()[Math.max(0, Math.min(3, stance))];
        return s.move(row[Fighting.HEAVY_SLOT]);
    }

    /** Is the local player hanging in the air from an air hit (gravity eased off)? */
    public static boolean hanging() {
        return clock() < hangUntil || heldByMeId() >= 0;
    }

    /** The one you're holding in an air string right now (tethered to you), or null. */
    static Entity heldByMe(ClientPlayerEntity p) {
        int id = heldByMeId();
        return id < 0 || p.getWorld() == null ? null : p.getWorld().getEntityById(id);
    }

    private static int heldByMeId() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return -1;
        long now = clock();
        for (var en : TETHERS.entrySet()) if (en.getValue()[0] == mc.player.getId() && now < en.getValue()[1]) return en.getKey();
        return -1;
    }

    /** Concussed: slow and unsteady. */
    static boolean concussed(LivingEntity e) {
        Long u = CONCUSSED.get(e.getId());
        return u != null && clock() < u;
    }

    private static void say(String s) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null) mc.player.sendMessage(net.minecraft.text.Text.literal("[kata] " + s), false);
    }

    static boolean hitRecently(LivingEntity e) {
        React r = HITS.get(e.getId());
        return r != null && secs(r.at) < 1.5f;
    }

    /** Heavies met on the guard: who, when, how hard (percent). */
    private static final Map<Integer, long[]> BLOCK_PUSHES = new HashMap<>();

    public static void react(LivingEntity e, Pose out) {
        // A heavy met on the guard: the whole body driven back behind the arms (braced, the back foot sliding,
        // the chest knocked back), then back into the stance.
        long[] bp = BLOCK_PUSHES.get(e.getId());
        if (bp != null) {
            float s = secs(bp[0]), dur = 0.5f;
            if (s > dur) BLOCK_PUSHES.remove(e.getId());
            else {
                float w = (s < 0.06f ? s / 0.06f : 1 - ease((s - 0.06f) / (dur - 0.06f))) * (bp[1] / 100f);
                add(out, Bone.CHEST, Pose.PITCH, -14 * w);
                add(out, Bone.HEAD, Pose.PITCH, -8 * w);
                add(out, Bone.ROOT, Pose.PITCH, -6 * w);
                out.offset[2] += 2.2f * w;
                out.offset[1] += 1.0f * w;
                add(out, Bone.RIGHT_LEG, Pose.PITCH, 14 * w);
                add(out, Bone.LEFT_LEG, Pose.PITCH, -10 * w);
                add(out, Bone.RIGHT_SHIN, Pose.PITCH, 16 * w);
                add(out, Bone.LEFT_SHIN, Pose.PITCH, 14 * w);
            }
            if (BLOCK_PUSHES.size() > 64) BLOCK_PUSHES.clear();
        }
        // On a chain, bars or a rope: that's the body's pose; a flip or a dodge from before the catch isn't.
        boolean holding = e instanceof PlayerEntity pl && Rigging.of(pl) != Rigging.Mode.NONE;
        if (holding) DODGES.remove(e.getId());
        else dodgePose(e, out);
        if (!holding) suspendedPose(e, out);
        dazedPose(e, out);
        React r = HITS.get(e.getId());
        if (r == null) return;
        boolean heavy = (r.packed & 1 << 8) != 0;
        float dur = heavy ? 0.55f : 0.38f, s = secs(r.at);
        if (s > dur) return;
        float w = s < 0.05f ? s / 0.05f : 1 - ease((s - 0.05f) / (dur - 0.05f));
        w *= heavy ? 1.5f : 1;
        Fighting.Part part = Fighting.Part.values()[(r.packed & 3) % Fighting.Part.values().length];
        Path path = Path.values()[Math.min(Path.values().length - 1, (r.packed >> 2) & 0x1F)];
        float side = (r.packed & 1 << 7) != 0 ? 1 : -1; // it came from their right (+1) or left
        // The whole body takes it, not only where it landed: a blow from the side shoves the hips and shoulders
        // over, away from it, the far foot taking the weight; a straight one rocks them back; an uppercut up.
        boolean across = path == Path.HOOK || path == Path.ROUNDHOUSE || path == Path.ELBOW || path == Path.BACKFIST || path == Path.LOW_KICK || path == Path.OVERHAND;
        if (across) {
            out.offset[0] += 1.6f * side * w;                    // (model +x is their left: hit from the right goes left)
            add(out, Bone.ROOT, Pose.ROLL, -5 * side * w);
            add(out, Bone.CHEST, Pose.ROLL, -9 * side * w);
            Bone far = side > 0 ? Bone.LEFT_LEG : Bone.RIGHT_LEG, farShin = side > 0 ? Bone.LEFT_SHIN : Bone.RIGHT_SHIN;
            add(out, far, Pose.ROLL, -6 * side * w);           // the far leg braces out under the shove
            add(out, farShin, Pose.PITCH, 10 * w);
        } else if (path == Path.UPPER) {
            out.offset[1] -= 0.8f * w;                           // up onto the toes
            add(out, Bone.ROOT, Pose.PITCH, -5 * w);
        } else {
            out.offset[2] += 1.0f * w;                           // rocked back
            add(out, Bone.ROOT, Pose.PITCH, -4 * w);
        }
        switch (part) {
            case HEAD -> {
                if (path == Path.UPPER) {
                    add(out, Bone.HEAD, Pose.PITCH, -45 * w);
                    add(out, Bone.CHEST, Pose.PITCH, -14 * w);
                    out.offset[2] += 1 * w;
                } else if (path == Path.STRAIGHT || path == Path.PALM || path == Path.SUPERMAN || path == Path.OVERHAND || path == Path.KNEE || path == Path.FRONT_KICK) {
                    add(out, Bone.HEAD, Pose.PITCH, -24 * w);
                    add(out, Bone.CHEST, Pose.PITCH, -10 * w);
                    out.offset[2] += 1.5f * w;
                } else {
                    add(out, Bone.HEAD, Pose.YAW, -40 * side * w);
                    add(out, Bone.HEAD, Pose.ROLL, 15 * side * w);
                    add(out, Bone.CHEST, Pose.YAW, -12 * side * w);
                    add(out, Bone.CHEST, Pose.ROLL, 6 * side * w);
                }
            }
            case TORSO -> {
                add(out, Bone.CHEST, Pose.PITCH, 24 * w);
                add(out, Bone.HEAD, Pose.PITCH, 10 * w);
                add(out, Bone.CHEST, Pose.YAW, -8 * side * w);
                add(out, Bone.RIGHT_FOREARM, Pose.PITCH, 25 * w);
                add(out, Bone.LEFT_FOREARM, Pose.PITCH, 25 * w);
                out.offset[2] += 1.5f * w;
                out.offset[1] += 0.8f * w;
            }
            case LEG -> {
                Bone leg = side > 0 ? Bone.RIGHT_LEG : Bone.LEFT_LEG, shin = side > 0 ? Bone.RIGHT_SHIN : Bone.LEFT_SHIN;
                add(out, leg, Pose.PITCH, 12 * w);
                add(out, shin, Pose.PITCH, 45 * w);
                add(out, Bone.CHEST, Pose.ROLL, 8 * side * w);
                out.offset[1] += 1.6f * w;
            }
            default -> {
                Bone arm = side > 0 ? Bone.RIGHT_ARM : Bone.LEFT_ARM;
                add(out, arm, Pose.PITCH, 25 * w);
                add(out, Bone.CHEST, Pose.YAW, -8 * side * w);
            }
        }
    }

    /**
     * A dodge, an avoid or a flip as the body shows it. Step back: leaning away, low. Duck: knees deep,
     * folded under. Slip: the head and shoulders out to the side, feet nearly still. Hop: knees tucked
     * up. Flip: a whole turn about the waist whichever way it was thrown, tucked tight, opening to land.
     */
    /** Turn the whole body by `deg` about a flat model axis, about the waist (not the feet). */
    /** The body tipped about the waist (for other layers: a grapple's drag). */
    static void tip(Pose out, Vector3f axis, float deg) {
        tipAboutWaist(out, axis, deg);
    }

    private static void tipAboutWaist(Pose out, Vector3f axis, float deg) {
        if (axis.lengthSquared() < 1e-6f) return;
        org.joml.Quaternionf tip = new org.joml.Quaternionf().rotationAxis((float) Math.toRadians(deg), new Vector3f(axis).normalize());
        org.joml.Quaternionf was = new org.joml.Quaternionf().rotationZYX(out.rad(Bone.ROOT, Pose.ROLL), out.rad(Bone.ROOT, Pose.YAW), out.rad(Bone.ROOT, Pose.PITCH));
        org.joml.Quaternionf now = new org.joml.Quaternionf(tip).mul(was);
        Vector3f waist = new Vector3f(0, -12, 0);
        Vector3f a = was.transform(new Vector3f(waist)), b = now.transform(new Vector3f(waist));
        out.offset[0] += a.x - b.x;
        out.offset[1] += a.y - b.y;
        out.offset[2] += a.z - b.z;
        Vector3f eul = new org.joml.Matrix3f().set(now).getEulerAnglesZYX(new Vector3f());
        out.set(Bone.ROOT, (float) Math.toDegrees(eul.x), (float) Math.toDegrees(eul.y), (float) Math.toDegrees(eul.z));
        out.headFollow = 1; // the head goes over with it
    }

    /**
     * The needle: the body laid along the line it's actually travelling (tipping over from rising to
     * diving through the arc), arched through the back with the legs trailing, arms reaching ahead; as
     * the ground comes up it starts to tuck for the roll.
     */
    private static void needle(LivingEntity e, int bucket, float s, Pose out) {
        if (s > 1.6f || (e.isOnGround() && s > 0.15f)) return;
        // Caught a ledge (or anything parkour) on the way: that takes over, the needle's done.
        if (e instanceof PlayerEntity pe && Parkour.view(pe).mode() != Parkour.Mode.NONE) return;
        float w = Math.min(1, s / 0.1f);
        // Where it's heading now (others' bodies: from how they moved this tick).
        double vx = e.getX() - e.prevX, vy = e.getY() - e.prevY, vz = e.getZ() - e.prevZ;
        if (e instanceof ClientPlayerEntity cp) {
            Vec3d v = cp.getVelocity();
            vx = v.x;
            vy = v.y;
            vz = v.z;
        }
        double hs = Math.hypot(vx, vz);
        float launch = bucket * 15 - 90;
        float pitch = hs + Math.abs(vy) < 0.05 ? launch : (float) Math.toDegrees(Math.atan2(-vy, Math.max(1e-3, hs)));
        // Eased in from the launch angle over the first moment, then the arc itself.
        float k = Math.min(1, s / 0.25f);
        float lean = 90 + MathHelper.lerp(k, launch, pitch);
        // The ground coming up: begin to tuck.
        float near = 0;
        var wd = e.getWorld();
        for (int d = 1; d <= 3; d++) {
            var b2 = net.minecraft.util.math.BlockPos.ofFloored(e.getX() + vx * d, e.getY() - d * 0.8, e.getZ() + vz * d);
            if (!wd.getBlockState(b2).getCollisionShape(wd, b2).isEmpty()) {
                near = 1 - (d - 1) / 3f;
                break;
            }
        }
        float tuck = vy < 0 ? near : 0;
        out.set(Bone.RIGHT_ARM, Pose.PITCH, MathHelper.lerp(w, out.get(Bone.RIGHT_ARM, Pose.PITCH), MathHelper.lerp(tuck, -168, -70)));
        out.set(Bone.LEFT_ARM, Pose.PITCH, MathHelper.lerp(w, out.get(Bone.LEFT_ARM, Pose.PITCH), MathHelper.lerp(tuck, -168, -70)));
        out.set(Bone.RIGHT_ARM, Pose.ROLL, MathHelper.lerp(w, out.get(Bone.RIGHT_ARM, Pose.ROLL), -6));
        out.set(Bone.LEFT_ARM, Pose.ROLL, MathHelper.lerp(w, out.get(Bone.LEFT_ARM, Pose.ROLL), 6));
        out.set(Bone.RIGHT_FOREARM, Pose.PITCH, MathHelper.lerp(w, out.get(Bone.RIGHT_FOREARM, Pose.PITCH), 4 + 50 * tuck));
        out.set(Bone.LEFT_FOREARM, Pose.PITCH, MathHelper.lerp(w, out.get(Bone.LEFT_FOREARM, Pose.PITCH), 4 + 50 * tuck));
        // Arched: back bowed, legs swept back behind, a little apart and bent; tucking draws them up.
        toward(out, Bone.RIGHT_LEG, w, MathHelper.lerp(tuck, 22, -90), out.get(Bone.RIGHT_LEG, Pose.YAW), 3);
        toward(out, Bone.LEFT_LEG, w, MathHelper.lerp(tuck, 14, -90), out.get(Bone.LEFT_LEG, Pose.YAW), -3);
        out.set(Bone.RIGHT_SHIN, Pose.PITCH, MathHelper.lerp(w, out.get(Bone.RIGHT_SHIN, Pose.PITCH), MathHelper.lerp(tuck, 24, 120)));
        out.set(Bone.LEFT_SHIN, Pose.PITCH, MathHelper.lerp(w, out.get(Bone.LEFT_SHIN, Pose.PITCH), MathHelper.lerp(tuck, 34, 120)));
        out.set(Bone.CHEST, Pose.PITCH, MathHelper.lerp(w, out.get(Bone.CHEST, Pose.PITCH), MathHelper.lerp(tuck, -16, 35)));
        out.set(Bone.HEAD, Pose.PITCH, MathHelper.lerp(w, out.get(Bone.HEAD, Pose.PITCH), -Math.min(55, lean * 0.55f) * (1 - tuck)));
        tipAboutWaist(out, new Vector3f(1, 0, 0), lean * w);
    }

    /** Running along a wall: leaning off it, legs pumping, arms driving. */
    private static void wallRun(LivingEntity e, int idx, float s, Pose out) {
        if (s > 1.6f || (e.isOnGround() && s > 0.1f)) return;
        if (e instanceof PlayerEntity pe && Parkour.view(pe).mode() != Parkour.Mode.NONE) return;
        double ang = idx * Math.PI / 8;
        float nx = (float) Math.cos(ang), nz = (float) Math.sin(ang);
        double yaw = Math.toRadians(e.bodyYaw);
        float fx = (float) -Math.sin(yaw), fz = (float) Math.cos(yaw), lx = (float) Math.cos(yaw), lz = (float) Math.sin(yaw);
        float wx = -(nx * lx + nz * lz), wz = (nx * fx + nz * fz);
        float w = Math.min(1, s / 0.1f);
        float cyc = MathHelper.sin(s * 15);
        out.set(Bone.RIGHT_LEG, Pose.PITCH, -55 * cyc * w - 15 * w);
        out.set(Bone.LEFT_LEG, Pose.PITCH, 55 * cyc * w - 15 * w);
        out.set(Bone.RIGHT_SHIN, Pose.PITCH, (40 + 50 * Math.max(0, cyc)) * w);
        out.set(Bone.LEFT_SHIN, Pose.PITCH, (40 + 50 * Math.max(0, -cyc)) * w);
        out.set(Bone.RIGHT_ARM, Pose.PITCH, 50 * cyc * w);
        out.set(Bone.LEFT_ARM, Pose.PITCH, -50 * cyc * w);
        out.set(Bone.RIGHT_FOREARM, Pose.PITCH, 70 * w);
        out.set(Bone.LEFT_FOREARM, Pose.PITCH, 70 * w);
        // The hand nearest the wall trails along it.
        Bone near = wx > 0 ? Bone.LEFT_ARM : Bone.RIGHT_ARM;
        add(out, near, Pose.ROLL, (wx > 0 ? -1 : 1) * 40 * w);
        add(out, Bone.CHEST, Pose.PITCH, 14 * w);
        // Leaning off the wall, feet on it.
        tipAboutWaist(out, new Vector3f(wz, 0, -wx), 30 * w);
    }

    /** The roll out of a landing: a forward roll carried on from the angle the body came down at, tucked tight, lifted over the ground. */
    private static void roll(LivingEntity e, float s, float from, Pose out) {
        float dur = 0.5f + 0.15f * (1 - from / 180f);
        if (s > dur) return;
        float u = s / dur;
        float tuck = MathHelper.sin(MathHelper.PI * Math.min(1, u * 1.1f + 0.15f * (from / 180f)));
        add(out, Bone.RIGHT_LEG, Pose.PITCH, -110 * tuck);
        add(out, Bone.LEFT_LEG, Pose.PITCH, -110 * tuck);
        add(out, Bone.RIGHT_SHIN, Pose.PITCH, 130 * tuck);
        add(out, Bone.LEFT_SHIN, Pose.PITCH, 130 * tuck);
        add(out, Bone.RIGHT_ARM, Pose.PITCH, -70 * tuck);
        add(out, Bone.LEFT_ARM, Pose.PITCH, -70 * tuck);
        add(out, Bone.CHEST, Pose.PITCH, 40 * tuck);
        add(out, Bone.HEAD, Pose.PITCH, 30 * tuck);
        out.offset[1] -= 9 * tuck; // lifted through the roll so the body turns over the ground, not into it
        float start = Math.min(from, 200);
        tipAboutWaist(out, new Vector3f(1, 0, 0), start + (360 - start) * ease(u));
    }

    /** Mid flip, cling, wall run, needle or roll (anyone): the body belongs to that move, not a limp. */
    static boolean wallBound(LivingEntity e) {
        React d = DODGES.get(e.getId());
        return d != null && d.packed >= 16 && secs(d.at) < 1.4f;
    }

    /** A dodge or flip shown on anyone's body (dummies and NPCs use this too). */
    static void dodgeShape(LivingEntity e, Pose out) {
        dodgePose(e, out);
    }

    private static void dodgePose(LivingEntity e, Pose out) {
        React d = DODGES.get(e.getId());
        if (d == null) return;
        float s = secs(d.at);
        if (d.packed >= 80) {
            roll(e, s, (d.packed - 80) * 15, out);
            return;
        }
        if (d.packed >= 64) {
            needle(e, d.packed - 64, s, out);
            return;
        }
        if (d.packed >= 48) {
            wallRun(e, d.packed - 48, s, out);
            return;
        }
        if (d.packed >= 32) {
            // On a wall: tipped out from it with the feet on it, crouched deep, a hand back on it.
            if (s > 1.6f) return;
            double ang = (d.packed - 32) * Math.PI / 8; // the wall's outward normal, in the world
            float nx = (float) Math.cos(ang), nz = (float) Math.sin(ang);
            double yaw = Math.toRadians(e.bodyYaw);
            float fx = (float) -Math.sin(yaw), fz = (float) Math.cos(yaw), lx = (float) Math.cos(yaw), lz = (float) Math.sin(yaw);
            // Towards the wall, in the model (left +x, forward -z).
            float wx = -(nx * lx + nz * lz), wz = (nx * fx + nz * fz);
            float ln = (float) Math.sqrt(wx * wx + wz * wz);
            if (ln < 1e-4f) return;
            wx /= ln;
            wz /= ln;
            float w = Math.min(1, s / 0.08f);
            add(out, Bone.RIGHT_LEG, Pose.PITCH, -70 * w);
            add(out, Bone.LEFT_LEG, Pose.PITCH, -55 * w);
            add(out, Bone.RIGHT_SHIN, Pose.PITCH, 110 * w);
            add(out, Bone.LEFT_SHIN, Pose.PITCH, 95 * w);
            add(out, Bone.CHEST, Pose.PITCH, 22 * w);
            add(out, Bone.HEAD, Pose.PITCH, -20 * w);
            Bone hand = wx > 0 ? Bone.LEFT_ARM : Bone.RIGHT_ARM;
            add(out, hand, Pose.PITCH, -40 * w);
            add(out, hand, Pose.ROLL, (wx > 0 ? -1 : 1) * 60 * w);
            // Tip the whole body away from the wall so the feet are on it (about the waist).
            Vector3f axis = new Vector3f(wz, 0, -wx); // tipping the head away from the wall
            org.joml.Quaternionf tip = new org.joml.Quaternionf().rotationAxis((float) Math.toRadians(62 * w), axis.normalize());
            org.joml.Quaternionf was = new org.joml.Quaternionf().rotationZYX(out.rad(Bone.ROOT, Pose.ROLL), out.rad(Bone.ROOT, Pose.YAW), out.rad(Bone.ROOT, Pose.PITCH));
            org.joml.Quaternionf now = new org.joml.Quaternionf(tip).mul(was);
            Vector3f waist = new Vector3f(0, -12, 0);
            Vector3f a = was.transform(new Vector3f(waist)), b = now.transform(new Vector3f(waist));
            out.offset[0] += a.x - b.x + wx * 3 * w;
            out.offset[1] += a.y - b.y;
            out.offset[2] += a.z - b.z + wz * 3 * w;
            Vector3f eul = new org.joml.Matrix3f().set(now).getEulerAnglesZYX(new Vector3f());
            out.set(Bone.ROOT, (float) Math.toDegrees(eul.x), (float) Math.toDegrees(eul.y), (float) Math.toDegrees(eul.z));
            return;
        }
        if (d.packed >= 16) {
            if (s > FLIP_TIME) return;
            float u = s / FLIP_TIME;
            float turn = ease(u) * (float) (Math.PI * 2);
            // Tucked through the middle of the turn, open at both ends.
            float tuck = MathHelper.sin(MathHelper.PI * Math.min(1, u * 1.15f));
            add(out, Bone.RIGHT_LEG, Pose.PITCH, -95 * tuck);
            add(out, Bone.LEFT_LEG, Pose.PITCH, -95 * tuck);
            add(out, Bone.RIGHT_SHIN, Pose.PITCH, 120 * tuck);
            add(out, Bone.LEFT_SHIN, Pose.PITCH, 120 * tuck);
            add(out, Bone.RIGHT_ARM, Pose.PITCH, -50 * tuck);
            add(out, Bone.LEFT_ARM, Pose.PITCH, -50 * tuck);
            add(out, Bone.CHEST, Pose.PITCH, 25 * tuck);
            // The direction, in the model: forward is -z, left is +x. The turn tips the head that way.
            double ang = (d.packed - 16) * Math.PI / 8;
            float dx = (float) Math.sin(ang), dz = (float) -Math.cos(ang);
            Vector3f axis = new Vector3f(-dz, 0, dx);
            if (axis.lengthSquared() < 1e-6f) return;
            axis.normalize();
            // In the model y is down, so "tipping the head forward" is a positive turn about this axis.
            org.joml.Quaternionf flip = new org.joml.Quaternionf().rotationAxis(turn, axis);
            org.joml.Quaternionf was = new org.joml.Quaternionf().rotationZYX(out.rad(Bone.ROOT, Pose.ROLL), out.rad(Bone.ROOT, Pose.YAW), out.rad(Bone.ROOT, Pose.PITCH));
            org.joml.Quaternionf now = new org.joml.Quaternionf(flip).mul(was);
            // About the waist, not the feet: keep the waist where it was.
            Vector3f waist = new Vector3f(0, -12, 0);
            Vector3f a = was.transform(new Vector3f(waist)), b = now.transform(new Vector3f(waist));
            out.offset[0] += a.x - b.x;
            out.offset[1] += a.y - b.y;
            out.offset[2] += a.z - b.z;
            Vector3f eul = new org.joml.Matrix3f().set(now).getEulerAnglesZYX(new Vector3f());
            out.set(Bone.ROOT, (float) Math.toDegrees(eul.x), (float) Math.toDegrees(eul.y), (float) Math.toDegrees(eul.z));
            return;
        }
        // What's seen outlasts what's played (the recovery's short): eased into over 90 ms, held a beat,
        // and eased back out over a third of a second, so a slip reads as a body moving, not a pop.
        float dur = 0.46f;
        if (s > dur) return;
        float w = s < 0.09f ? ease(s / 0.09f) : s < 0.14f ? 1 : 1 - ease((s - 0.14f) / (dur - 0.14f));
        float knees = 1;
        switch (d.packed) {
            case 1 -> { // duck: down and folded under it
                add(out, Bone.CHEST, Pose.PITCH, 34 * w);
                add(out, Bone.HEAD, Pose.PITCH, -16 * w);
                knees = 2.1f;
            }
            case 2, 3 -> { // slip: head and shoulders out of the line, feet nearly still
                float sd = d.packed == 2 ? 1 : -1;
                add(out, Bone.CHEST, Pose.ROLL, 20 * sd * w);
                add(out, Bone.CHEST, Pose.YAW, 12 * sd * w);
                add(out, Bone.HEAD, Pose.ROLL, 10 * sd * w);
                add(out, Bone.ROOT, Pose.ROLL, 5 * sd * w);
                out.offset[0] += 1.6f * sd * w;
                knees = 0.8f;
            }
            case 4 -> { // hop: knees tucked up under it
                add(out, Bone.RIGHT_LEG, Pose.PITCH, -40 * w);
                add(out, Bone.LEFT_LEG, Pose.PITCH, -40 * w);
                add(out, Bone.RIGHT_SHIN, Pose.PITCH, 70 * w);
                add(out, Bone.LEFT_SHIN, Pose.PITCH, 70 * w);
                knees = 0;
            }
            default -> { // step back: leaning away from it
                add(out, Bone.CHEST, Pose.PITCH, -14 * w);
                add(out, Bone.HEAD, Pose.PITCH, 8 * w);
            }
        }
        if (knees > 0) {
            add(out, Bone.RIGHT_LEG, Pose.PITCH, -12 * w * knees);
            add(out, Bone.LEFT_LEG, Pose.PITCH, -12 * w * knees);
            add(out, Bone.RIGHT_SHIN, Pose.PITCH, 26 * w * knees);
            add(out, Bone.LEFT_SHIN, Pose.PITCH, 26 * w * knees);
            out.offset[1] += 1.8f * w * knees;
        }
    }

    /** Juggled: hanging in the air from the hits, limbs thrown loose, the body tipped back and turning slowly. */
    private static void suspendedPose(LivingEntity e, Pose out) {
        Long u = HANGS.get(e.getId());
        if (u == null || e.isOnGround()) return;
        float left = (u - clock()) / 1e9f;
        if (left <= -0.15f) return;
        // Only for whoever took the hit (the attacker is busy striking).
        if (e instanceof PlayerEntity pl && mine(pl) && cur != null) return;
        if (!(e instanceof PlayerEntity pl2 && mine(pl2)) && MOVES.containsKey(e.getId()) && secs(MOVES.get(e.getId()).start) < MOVES.get(e.getId()).move.length()) return;
        float w = MathHelper.clamp(left / 0.15f + 1, 0, 1);
        float tt = (clock() % 1_000_000_000_000L) / 1e9f;
        // Helpless: laid back in the air, head thrown back, arms flung loose and trailing, legs hanging
        // slack (each blow on top of this knocks it about: see Physique).
        if (e instanceof PlayerEntity pl3 && mine(pl3)) {
            // (No guard, no strike of your own shows through it.)
            for (Bone b : new Bone[] {Bone.RIGHT_ARM, Bone.LEFT_ARM, Bone.RIGHT_FOREARM, Bone.LEFT_FOREARM}) toward(out, b, w, 0, 0, 0);
        }
        add(out, Bone.ROOT, Pose.PITCH, -34 * w);
        add(out, Bone.CHEST, Pose.PITCH, -16 * w);
        add(out, Bone.HEAD, Pose.PITCH, -28 * w);
        add(out, Bone.RIGHT_ARM, Pose.PITCH, (-75 + 14 * MathHelper.sin(tt * 7)) * w);
        add(out, Bone.LEFT_ARM, Pose.PITCH, (-68 + 14 * MathHelper.sin(tt * 6 + 1)) * w);
        add(out, Bone.RIGHT_ARM, Pose.ROLL, 48 * w);
        add(out, Bone.LEFT_ARM, Pose.ROLL, -48 * w);
        add(out, Bone.RIGHT_FOREARM, Pose.PITCH, 25 * w);
        add(out, Bone.LEFT_FOREARM, Pose.PITCH, 30 * w);
        add(out, Bone.RIGHT_LEG, Pose.PITCH, (-24 + 6 * MathHelper.sin(tt * 5)) * w);
        add(out, Bone.LEFT_LEG, Pose.PITCH, (14 + 6 * MathHelper.sin(tt * 5 + 2)) * w);
        add(out, Bone.RIGHT_SHIN, Pose.PITCH, 55 * w);
        add(out, Bone.LEFT_SHIN, Pose.PITCH, 40 * w);
    }

    /** Concussed: the head lolls round, the body sways, the arms hang heavy. */
    private static void dazedPose(LivingEntity e, Pose out) {
        Long u = CONCUSSED.get(e.getId());
        if (u == null) return;
        float left = (u - clock()) / 1e9f;
        if (left <= 0) return;
        float w = Math.min(1, left / 0.5f);
        float tt = (clock() % 1_000_000_000_000L) / 1e9f;
        add(out, Bone.HEAD, Pose.ROLL, 14 * MathHelper.sin(tt * 2.6f) * w);
        add(out, Bone.HEAD, Pose.PITCH, (10 + 8 * MathHelper.cos(tt * 2.6f)) * w);
        add(out, Bone.CHEST, Pose.ROLL, 6 * MathHelper.sin(tt * 1.7f) * w);
        add(out, Bone.CHEST, Pose.PITCH, 8 * w);
        add(out, Bone.RIGHT_ARM, Pose.PITCH, 10 * w);
        add(out, Bone.LEFT_ARM, Pose.PITCH, 10 * w);
        out.offset[0] += 0.8f * MathHelper.sin(tt * 1.7f) * w;
    }

    /** The tether of an air string: a line of sparks from the one holding to the one held, flickering. */
    private static void tethers(MinecraftClient mc) {
        if (mc.world == null || TETHERS.isEmpty()) return;
        long now = clock();
        for (var it = TETHERS.entrySet().iterator(); it.hasNext(); ) {
            var en = it.next();
            if (now > en.getValue()[1]) {
                it.remove();
                continue;
            }
            // (No line drawn between them: the string reads from the bodies themselves.)
        }
    }

    /** Stars round a concussed head (every few ticks). */
    private static void stars(MinecraftClient mc) {
        if (mc.world == null || CONCUSSED.isEmpty()) return;
        long now = clock();
        for (var en : CONCUSSED.entrySet()) {
            if (now > en.getValue()) continue;
            Entity e = mc.world.getEntityById(en.getKey());
            if (e == null) continue;
            double a = (now / 1e9) * 5;
            for (int i = 0; i < 3; i++) {
                double ang = a + i * Math.PI * 2 / 3;
                mc.world.addParticle(net.minecraft.particle.ParticleTypes.CRIT, e.getX() + Math.cos(ang) * 0.35, e.getEyeY() + 0.35, e.getZ() + Math.sin(ang) * 0.35, 0, 0.01, 0);
            }
        }
    }

    private static void add(Pose p, Bone b, int axis, float deg) {
        p.set(b, axis, p.get(b, axis) + deg);
    }

    /**
     * Where a strike is aimed: on the locked opponent, the point where its line first meets their body
     * (a guard's forearm, say), so the fist or foot lands on it and stops there. Otherwise straight out.
     */
    private static Vec3d aimPoint(PlayerEntity p, float td, Move m) {
        MinecraftClient mc = MinecraftClient.getInstance();
        Entity t = mine(p) ? targetEntity(mc) : null;
        if (t == null && mine(p)) t = softTarget(p, m); // whoever's in front: the limb goes at them
        if (!mine(p) && AIMS.containsKey(p.getId()) && mc.world != null) {
            // Theirs: at whoever their game threw it at (as the server passed on), while they're close.
            Entity at = mc.world.getEntityById(AIMS.get(p.getId()));
            if (at != null && at.isAlive() && at.squaredDistanceTo(p) < 6 * 6) t = at;
        }
        Vec3d eye = p.getCameraPosVec(td);
        if (t != null) {
            Vec3d want = wanted(p, td, m, t);
            Hitbox.Hit h = Hitbox.trace(t, td, origin(p, td, m), want, Fighting.REACH);
            Vec3d at = h != null ? h.point() : want;
            Vec3d from = origin(p, td, m);
            Vec3d d = at.subtract(from);
            // A real technique goes straight, with the body behind it: the line never swings out more than
            // a few degrees from where you face (someone off to the side is missed, not reached for).
            d = straighten(d, p.getYaw(td), m);
            at = from.add(d);
            double max = m.leg() ? 1.3 : 1.2;
            return d.length() > max ? from.add(d.normalize().multiply(max)) : at; // past full reach the limb just points at it
        }
        Vec3d look = Vec3d.fromPolar(0, p.getYaw(td));
        return eye.add(look.multiply(m.leg() ? 1.1 : 1.0)).add(0, aimDrop(m), 0);
    }

    /** The strike's line turned back to within a few degrees of the facing (its height kept). */
    private static Vec3d straighten(Vec3d d, float yaw, Move m) {
        double hl = Math.hypot(d.x, d.z);
        if (hl < 1e-3) return d;
        float limit = m.path() == Path.HOOK || m.path() == Path.ROUNDHOUSE || m.path() == Path.BACKFIST ? 14 : 8;
        float want = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        float diff = MathHelper.clamp(MathHelper.wrapDegrees(want - yaw), -limit, limit);
        Vec3d f = Vec3d.fromPolar(0, yaw + diff);
        return new Vec3d(f.x * hl, d.y, f.z * hl);
    }

    /** How far below the eyes a strike aims when there's no one to aim at (blocks). */
    private static double aimDrop(Move m) {
        if (m == Fighting.RUN_THRUST) return -0.05; // the running thrust: straight out, level with the head
        return switch (m.path()) {
            case PALM -> -0.45;
            case FRONT_KICK, SIDE_KICK, BACK_KICK, DROPKICK -> -0.95;
            case KNEE -> -0.75;
            case LOW_KICK -> -1.25;
            case ROUNDHOUSE -> -0.6;
            default -> -0.2;
        };
    }

    private static float ease(float x) {
        x = MathHelper.clamp(x, 0, 1);
        return x * x * (3 - 2 * x);
    }

    /**
     * Footwork: locked on, a top stance walks in faster and backs off slower (a back stance the other
     * way round). Guarding, winding up a heavy or reeling slows you down.
     */
    public static float speedScale(PlayerEntity p) {
        if (!mine(p)) return 1;
        ClientPlayerEntity c = (ClientPlayerEntity) p;
        float f = c.input.movementForward;
        float s = 1;
        if (target >= 0) {
            if (f > 0.1f) s = Fighting.top(stance) ? 1.15f : 0.85f;
            else if (f < -0.1f) s = Fighting.top(stance) ? 0.85f : 1.15f;
        }
        if (guard) s *= 0.75f;
        if (charging) s *= 0.8f;
        if (staggered()) s *= 0.5f;
        if (concussed(p)) s *= 0.55f;
        // Reeling from a hit: rooted where you stand for its moment, so the next one in the string finds you.
        if (flinching()) s *= 0.35f;
        if (Grip.holding()) s *= 0.8f; // carrying someone (dragging, you can still run)
        if (Grip.held()) s = 0; // held: you go where you're taken
        return s;
    }

    static void send(int kind, int a, int b) {
        if (ClientPlayNetworking.canSend(KataNet.Fight.ID)) ClientPlayNetworking.send(new KataNet.Fight(kind, a, b));
    }
}
