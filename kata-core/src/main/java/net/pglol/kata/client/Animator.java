package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;

/**
 * Every player's body, every frame, moving like a person rather than a puppet.
 *
 * Two parts. First a target pose worked out from how they're moving: a real gait (shorter strides
 * than Minecraft's stick legs, the knee folding through the swing, loading on contact), the hips
 * dropping exactly as far as the planted leg is angled so the feet stay down and the body bobs with
 * each step, the hips swaying over the planted foot, shoulders turning against the hips, leaning into
 * speeding up and back when stopping, banking into turns, side-steps when strafing, a steady head,
 * idle weight shifts and breathing, tucking in the air and sinking into a landing.
 *
 * Then every joint follows its target through a spring, each with its own stiffness and give: the core
 * is firm, arms and head looser, so arms trail the chest, the head settles a beat late, and everything
 * overshoots a little and settles. That's the fluid, alive feel.
 *
 * Worked out on each client for every player it sees, from their movement alone: nothing is sent.
 */
public final class Animator {
    private Animator() {}

    private static final int N = Bone.values().length;

    /** Spring stiffness (per second squared) and damping ratio for each bone. */
    private static final float[] STIFF = new float[N], DAMP = new float[N];

    static {
        set(Bone.ROOT, 120, 0.95f);
        set(Bone.CHEST, 140, 0.8f);
        set(Bone.HEAD, 200, 0.9f);
        set(Bone.RIGHT_ARM, 85, 0.55f);
        set(Bone.LEFT_ARM, 85, 0.55f);
        set(Bone.RIGHT_FOREARM, 70, 0.55f);
        set(Bone.LEFT_FOREARM, 70, 0.55f);
        set(Bone.RIGHT_LEG, 420, 0.85f);
        set(Bone.LEFT_LEG, 420, 0.85f);
        set(Bone.RIGHT_SHIN, 380, 0.8f);
        set(Bone.LEFT_SHIN, 380, 0.8f);
    }

    /** Arms tighten up when running, so they snap and fling instead of floating behind. */
    private static final boolean[] ARM = new boolean[N];

    static {
        for (Bone b : new Bone[] {Bone.RIGHT_ARM, Bone.LEFT_ARM, Bone.RIGHT_FOREARM, Bone.LEFT_FOREARM}) ARM[b.ordinal()] = true;
    }

    private static void set(Bone b, float k, float zeta) {
        STIFF[b.ordinal()] = k;
        DAMP[b.ordinal()] = zeta;
    }

    private static final float ROOT_K = 260, ROOT_Z = 0.7f;
    /** The upper body a guard takes over (the legs keep walking). */
    private static final Bone[] FIGHT_BONES = {Bone.CHEST, Bone.RIGHT_ARM, Bone.LEFT_ARM, Bone.RIGHT_FOREARM, Bone.LEFT_FOREARM};

    private static final class State {
        final float[][] ang = new float[N][3], vel = new float[N][3];
        final float[] off = new float[3], offVel = new float[3];
        final Pose shown = new Pose();
        Pose out = new Pose();
        long last = System.nanoTime();
        boolean wasGround = true, first = true;
        /** The way the body faces a wall it's on, eased round from however it came at it (NaN: not on one). */
        float wallFace = Float.NaN;
        /** Stuck to a wall: how far slumped down it (0 pinned up on it, 1 sat at its foot), and the way it faces. */
        float splatSit, splatFace = Float.NaN;
        double fallSpeed;
        float land, run, fast, crouch, air, gaitW;
        // Hanging: the body as a pendulum under the hands (radians, radians per second).
        float dp, dr, vp, vr, hvR, accR;
        // ...and the legs swinging from the hips a beat behind it (relative to the body).
        float lp, lr, lvp, lvr;
        float sag, sagV;
        boolean wasHang;
        int lastHurt;
        boolean ragdolled;
        /** Where the body faces while standing still (the head looks around on its own). */
        float stillFace = Float.NaN, runFace = Float.NaN, lastSn;
        long movedAt;
        Vec3d carried; // where someone else's limp body was carried to last frame
        long ragdollSince;
        // Hands to a wall right in front: how much, and how far off it is.
        float wallW;
        double wallHit = 0.6;
        final float[] sideW = new float[2];
        final double[] sideHit = {0.5, 0.5};
        // Hand over hand: where each hand is planted, and a hand on its way to a new spot.
        Vec3d[] plant, stepFrom;
        float[] stepT = {-1, -1};
        boolean leadRight;
        /** This jump is backwards (both feet even, hands up); and how much of that is showing. */
        boolean backJump;
        float backW;
        // Movement, from position (works for other players too).
        float fwd, side, accFwd, accSide, lastYaw, yawRate;
        /** Flying (creative): how much it shows, the smoothed velocity, and the body's pitch and bank on springs. */
        float flyW, flyPitch, flyPitchV, flyRoll, flyRollV, flyT;
        /** Up out of a slide into the run: time left of the rise (seconds). */
        float slideOut;
        Vec3d flyV;
        // Follow-through: the chest swings behind the body's changes of speed and turn, the arms behind
        // the chest, the legs (in the air) behind the body. {angle, speed} per axis.
        final float[] chP = new float[2], chR = new float[2], chY = new float[2];
        final float[] armP = new float[2], armR = new float[2], legP = new float[2], legR = new float[2];
        float ftFwd, ftSide, ftVy, ftYaw;
        boolean ftInit;
        long frame = -1;
    }

    private static final Map<Integer, State> STATES = new HashMap<>();
    /** The world frame being drawn (counted at the start of each). */
    static long frame;

    static void newFrame() {
        frame++;
    }

    public static Pose pose(PlayerEntity p, float td) {
        if (Corpses.is(p.getId())) return Corpses.pose(p, td); // a body left by a death: only its ragdoll
        State s = STATES.computeIfAbsent(p.getId(), k -> new State());
        long now = System.nanoTime();
        float dt = MathHelper.clamp((now - s.last) / 1e9f, 0, 0.1f);
        // Posed once a frame: anyone else asking this frame (a strike's reach, a hand's touch, a hitbox)
        // gets the body exactly as it's drawn, and the layers' clocks only move once a frame. (The deck's
        // preview is its own body.)
        boolean previewing = Fight.previewing && p == MinecraftClient.getInstance().player;
        if (!s.first && s.out != null && s.frame == frame && dt < 0.05f && !previewing) return s.out;
        s.frame = frame;
        s.last = now;
        if (STATES.size() > 256) {
            var w = MinecraftClient.getInstance().world;
            STATES.keySet().removeIf(id -> w == null || w.getEntityById(id) == null);
        }
        if (dt <= 0 && !s.first) return s.out;
        if (!s.first && s.out != null && Fight.frozen(p)) return s.out; // the hit-stop: held exactly where the strike met

        // Ragdoll: the body is physics until it has got back up.
        Parkour.View rv = Parkour.view(p);
        boolean local = p == MinecraftClient.getInstance().player;
        Ragdoll live = Ragdoll.of(p);
        // Someone else's body: their game has them up already, but here it finishes getting up (never a
        // snap from lying to standing).
        boolean finishing = !local && s.ragdolled && rv.mode() != Parkour.Mode.RAGDOLL && rv.mode() != Parkour.Mode.SPLAT && live != null && !live.finished();
        if (finishing) live.comeRound = true;
        if (rv.mode() == Parkour.Mode.RAGDOLL || finishing) {
            float by = MathHelper.lerpAngleDegrees(td, p.prevBodyYaw, p.bodyYaw);
            if (!s.ragdolled) {
                s.ragdolled = true;
                s.carried = null;
                s.ragdollSince = System.nanoTime();
                // Someone else's body: it starts still and goes where they go (follow, below).
                // A fight's knockdown gets up quickly; someone else's, if they were just hit.
                Ragdoll.nextCombat = local ? Parkour.takeCombatDown() : Fight.hitRecently(p);
                Ragdoll.start(p, s.out, by, local ? Parkour.impact(p) : Vec3d.ZERO);
            }
            Ragdoll r = Ragdoll.of(p);
            if (r != null && !r.finished()) {
                r.step(p.getWorld(), dt);
                if (!local) {
                    Vec3d at = p.getLerpedPos(td);
                    // Dragged: their body hangs from the holder's hand (the pin): it isn't carried along too.
                    boolean draggedNow = Grip.isDragged(p.getId());
                    if (!draggedNow) r.follow(at, s.carried, dt);
                    s.carried = at;
                    // Lying exactly as it does for them: pulled onto their game's own points.
                    short[] theirs = Ragdoll.heardFor(p.getId());
                    r.followsOwner = true;
                    if (theirs != null && !draggedNow) {
                        r.match(theirs, at, Math.min(1, dt * 12));
                        if (theirs.length > Ragdoll.N * 3 && theirs[Ragdoll.N * 3] >= 0) r.comeRound = true; // theirs is getting up
                    } else if (s.ragdollSince != 0 && System.nanoTime() - s.ragdollSince > 3_000_000_000L) r.followsOwner = false; // nothing heard: its own way
                }
                Pose shown;
                if (!r.resting()) shown = r.pose(p, p.getLerpedPos(td), by, td);
                else {
                    // Getting up from however it landed (pushing up, or sitting up), onto a knee, then up.
                    // It rises the way it lay and turns to where you face as it stands, in one smooth turn.
                    float frame = r.lieYaw + MathHelper.wrapDegrees(by - r.lieYaw) * r.turnShare();
                    Pose limp = r.pose(p, p.getLerpedPos(td), frame, td);
                    float lookP = MathHelper.lerp(td, p.prevPitch, p.getPitch());
                    float lookY = MathHelper.wrapDegrees(MathHelper.lerpAngleDegrees(td, p.prevHeadYaw, p.headYaw) - frame);
                    shown = r.getUpPose(limp, r.getUp, lookP, lookY);
                    Ragdoll.turn(shown, MathHelper.wrapDegrees(frame - by));
                    Vec3d at = p.getLerpedPos(td);
                    Ragdoll.keepAbove(shown, at, by, at.y);
                }
                s.out = shown;
                s.first = true; // the springs pick up from wherever this leaves the body
                return shown;
            }
            if (r != null && r.finished()) Ragdoll.stop(p);
        } else if (s.ragdolled) {
            s.ragdolled = false;
            Ragdoll.stop(p);
            // Nothing from before the fall carries on in the springs.
            for (float[] v : s.vel) java.util.Arrays.fill(v, 0);
            java.util.Arrays.fill(s.offVel, 0);
            s.first = true;
        }

        motion(p, td, s, dt);
        Pose want = target(p, td, s, dt);
        Pose overlay = PoseStore.of(p);
        if (overlay != null) add(want, overlay);
        // Fighting: the guard comes up through the springs like any pose.
        float[] fw = new float[1];
        Pose guard = Fight.pose(p, fw);
        if (guard != null && fw[0] > 0) {
            for (Bone b : FIGHT_BONES) for (int a = 0; a < 3; a++) want.set(b, a, MathHelper.lerp(fw[0], want.get(b, a), guard.get(b, a)));
        }

        if (s.first) {
            s.first = false;
            for (Bone b : Bone.values()) for (int a = 0; a < 3; a++) s.ang[b.ordinal()][a] = want.get(b, a);
            System.arraycopy(want.offset, 0, s.off, 0, 3);
        }
        // Springs, in small steps so stiff ones stay stable.
        int steps = Math.max(1, (int) Math.ceil(dt / (1 / 240f)));
        float h = dt / steps;
        for (int i = 0; i < steps; i++) {
            for (Bone b : Bone.values()) {
                int bi = b.ordinal();
                float k = STIFF[bi] * (ARM[bi] ? 1 + 0.7f * s.run : 1);
                float c = 2 * DAMP[bi] * (ARM[bi] ? 1 + 0.25f * s.run : 1) * (float) Math.sqrt(k);
                for (int a = 0; a < 3; a++) {
                    float acc = k * (want.get(b, a) - s.ang[bi][a]) - c * s.vel[bi][a];
                    s.vel[bi][a] += acc * h;
                    s.ang[bi][a] += s.vel[bi][a] * h;
                }
            }
            float rc = 2 * ROOT_Z * (float) Math.sqrt(ROOT_K);
            for (int a = 0; a < 3; a++) {
                float acc = ROOT_K * (want.offset[a] - s.off[a]) - rc * s.offVel[a];
                s.offVel[a] += acc * h;
                s.off[a] += s.offVel[a] * h;
            }
        }
        for (Bone b : Bone.values()) for (int a = 0; a < 3; a++) s.shown.set(b, a, s.ang[b.ordinal()][a]);
        System.arraycopy(s.off, 0, s.shown.offset, 0, 3);
        s.shown.gait = want.gait;

        // The body faces where they look (Minecraft lets it drift towards the way they walk), so strafing
        // is a side-step and backing off is a backpedal. The head doesn't inherit any of the body's turning
        // (see Rig.neck), so it keeps Minecraft's own look exactly; nothing to undo, nothing to roll.
        Pose sh = s.shown;
        float turn = 0;
        if (want.gait && !(Fight.previewing && p == MinecraftClient.getInstance().player)) { // the deck preview faces where it's drawn
            float body = MathHelper.lerpAngleDegrees(td, p.prevBodyYaw, p.bodyYaw);
            float face = MathHelper.lerpAngleDegrees(td, p.prevHeadYaw, p.headYaw);
            // Standing still and not fighting, looking around turns the head, not the body: the body keeps
            // its facing until the head is turned past what a neck allows, then it's drawn round after it.
            // Moving or fighting, the body faces where you look.
            float mv = (float) Math.sqrt(s.fwd * s.fwd + s.side * s.side);
            long nowN = System.nanoTime();
            if (Float.isNaN(s.stillFace) || mv > 0.4f || Fight.engagedOf(p) || !p.isOnGround()) {
                // A full run: the body goes the way it's running (the keys, not the camera), turning
                // through it as the run carves round; the head still looks where you look.
                double rdx = p.getX() - p.prevX, rdz = p.getZ() - p.prevZ;
                float runK = s.run * (float) MathHelper.clamp((Math.hypot(rdx, rdz) - 0.18) / 0.1, 0, 1) * (Fight.engagedOf(p) ? 0 : 1);
                float runYaw = (float) Math.toDegrees(Math.atan2(-rdx, rdz));
                if (Float.isNaN(s.runFace) || Fight.engagedOf(p)) s.runFace = face;
                // Running: eased round to the way it's going; otherwise back onto the look quickly.
                float wantFace = MathHelper.lerpAngleDegrees(runK, face, runYaw);
                s.runFace += MathHelper.wrapDegrees(wantFace - s.runFace) * Math.min(1, dt * (runK > 0.01f ? 9 : 20));
                s.stillFace = s.runFace;
                s.movedAt = nowN;
            } else {
                // Just stopped: for a second and a half the body still settles round to where you look,
                // easing off; after that it stays put and only the head looks about.
                float since = (nowN - s.movedAt) / 1e9f;
                if (since < 1.5f) {
                    float rate = 8 * (1 - since / 1.5f);
                    s.stillFace += MathHelper.wrapDegrees(face - s.stillFace) * Math.min(1, dt * rate);
                }
            }
            turn = MathHelper.wrapDegrees(s.stillFace - body);
        }
        Pose out = sh.copy();
        out.set(Bone.ROOT, Pose.YAW, sh.get(Bone.ROOT, Pose.YAW) + turn + Fight.bodyTurn(p, dt));

        follow(p, s, dt, out);
        hang(p, td, s, dt, out);
        touch(p, td, s, dt, out);
        Cover.pose(p, td, dt, out); // back to a wall in cover: hands feeling its corner and top
        injured(p, td, out);
        Meditate.pose(p, dt, out);
        KitClient.grabPose(p, out);
        Rigging.pose(p, td, out); // on a chain, bars, a rope
        fly(p, td, s, dt, out); // flying (creative): the body flies the way it really goes
        if (Parkour.view(p).mode() == Parkour.Mode.SPLAT) {
            // Back to the wall it's stuck to (turned round to it from however it flew in).
            float bodyY = MathHelper.lerpAngleDegrees(td, p.prevBodyYaw, p.bodyYaw);
            float wallYaw = Parkour.splatWall(p).asRotation() + 180;
            if (Float.isNaN(s.splatFace)) s.splatFace = bodyY + out.get(Bone.ROOT, Pose.YAW);
            s.splatFace += MathHelper.wrapDegrees(wallYaw - s.splatFace) * Math.min(1, dt * 14);
            out.set(Bone.ROOT, Pose.YAW, MathHelper.wrapDegrees(s.splatFace - bodyY));
        } else {
            s.splatFace = Float.NaN;
            s.splatSit = 0;
        }
        landing(p, out); // a roll or a scramble out of a caught landing
        Rigging.ladder(p, td, out); // on a ladder: hands on the rails, feet on the rungs
        // In the air at an edge ahead: arms up and out for it, a knee coming up, the body stretching.
        float reachK = Parkour.reaching(p, dt);
        if (reachK > 0.01f) {
            // Straight up in front (the angles eased, not the shortest turn: an arm swung back from the run
            // comes forward and up, never round behind).
            out.set(Bone.RIGHT_ARM, MathHelper.lerp(reachK, out.get(Bone.RIGHT_ARM, Pose.PITCH), -165), MathHelper.lerp(reachK, out.get(Bone.RIGHT_ARM, Pose.YAW), 0), MathHelper.lerp(reachK, out.get(Bone.RIGHT_ARM, Pose.ROLL), 10));
            out.set(Bone.LEFT_ARM, MathHelper.lerp(reachK, out.get(Bone.LEFT_ARM, Pose.PITCH), -158), MathHelper.lerp(reachK, out.get(Bone.LEFT_ARM, Pose.YAW), 0), MathHelper.lerp(reachK, out.get(Bone.LEFT_ARM, Pose.ROLL), -12));
            Fluid.toward(out, Bone.RIGHT_FOREARM, reachK, 12, 0, 0);
            Fluid.toward(out, Bone.LEFT_FOREARM, reachK, 16, 0, 0);
            // The hands go for the lip itself (where it really is, as the body closes on it), the
            // leading one a touch ahead.
            Vec3d[] lip = Parkour.marker != null ? Parkour.markerHands : null;
            if (lip != null && lip[0] != null && lip[1] != null) {
                Vec3d at = p.getLerpedPos(td);
                float by = MathHelper.lerpAngleDegrees(td, p.prevBodyYaw, p.bodyYaw);
                Matrix4f fr = armFrame(out).invert();
                reach(out, Bone.RIGHT_ARM, Bone.RIGHT_FOREARM, new Vector3f(-5, 2, 0), toModel(lip[0].add(0, 0.12, 0), at, by), fr, reachK * 0.85f);
                reach(out, Bone.LEFT_ARM, Bone.LEFT_FOREARM, new Vector3f(5, 2, 0), toModel(lip[1].add(0, 0.05, 0), at, by), fr, reachK * 0.75f);
            }
            Fluid.toward(out, Bone.RIGHT_LEG, reachK, -62, 0, 4);
            Fluid.toward(out, Bone.RIGHT_SHIN, reachK, 75, 0, 0);
            Fluid.toward(out, Bone.LEFT_LEG, reachK, 12, 0, -4);
            Fluid.toward(out, Bone.LEFT_SHIN, reachK, 35, 0, 0);
            Fluid.toward(out, Bone.CHEST, reachK, -10, 0, 0);
        }
        // Vaulting: the hand goes down on top of it and stays there as the body passes over, then lifts off.
        Vec3d[] vh = Parkour.vaultHands(p);
        if (vh != null && vh[0] != null && vh[1] != null && Parkour.view(p).side() < Parkour.VAULT_FLIP) {
            Parkour.View vv = Parkour.view(p);
            float vk = vv.progress();
            int kind = vv.side();
            // A dive lands both hands a beat in; one hand goes down at once; stepping up, a quick touch.
            float in = kind == Parkour.VAULT_KONG ? MathHelper.clamp((vk - 0.18f) / 0.12f, 0, 1) : MathHelper.clamp(vk / 0.12f, 0, 1);
            float outK = kind == Parkour.VAULT_STEP ? MathHelper.clamp((vk - 0.32f) / 0.12f, 0, 1) : MathHelper.clamp((vk - (kind == Parkour.VAULT_KONG ? 0.55f : 0.5f)) / 0.15f, 0, 1);
            float plant = in * (1 - outK);
            if (plant > 0.01f) {
                Vec3d at = p.getLerpedPos(td);
                float by = MathHelper.lerpAngleDegrees(td, p.prevBodyYaw, p.bodyYaw);
                Matrix4f vf = armFrame(out).invert();
                if (kind != Parkour.VAULT_LEFT)
                    reach(out, Bone.RIGHT_ARM, Bone.RIGHT_FOREARM, new Vector3f(-5, 2, 0), toModel(vh[0], at, by), vf, plant);
                if (kind == Parkour.VAULT_LEFT || kind == Parkour.VAULT_KONG)
                    reach(out, Bone.LEFT_ARM, Bone.LEFT_FOREARM, new Vector3f(5, 2, 0), toModel(vh[1], at, by), vf, plant);
            }
        }
        // A strike lands on top of the springs: the body drives it, the fist travels its path.
        Fight.apply(p, td, out);
        Fight.styleLayer(p, td, out);
        Fight.breathLayer(p, td, out); // out of breath: it shows // squared up in your style (over the fight's own guard)
        Fight.runLegs(p, td, out); // the running thrust: the stride carried into the plant and the drive
        Rigging.repin(p, td, out); // holding on: the hands stay on the chain through a kick
        Clips.pose(p, out); // authored animations: a move's own, or one an addon plays
        net.pglol.kata.api.client.KataClientApi.runLayers(p, td, out); // addons' layers (a weapon held, a power)
        Fight.react(p, out); // a hit landing: the body reacts to where and how it was struck
        Contact.track(p, td, out); // guard up: the arm out to what's coming in
        Contact.apply(p, td, out); // a block: the blocking limb onto the strike, where it really is
        Contact.deflect(p, out); // its own strike met: pushed off its line
        Contact.slip(p, td, out); // a slip: off the line of what's coming
        Grip.pose(p, out); // a grapple over everything
        Bow.pose(p, out);
        // Last: nothing jumps from one frame to the next (not for a frame export, whose frames are posed
        // out of time: those show the raw shape, snaps and all, for reviewing the moves themselves).
        // (The deck's preview is drawn from the same player as the body in the world, in the same frame:
        // it keeps its own track, so neither drags the other.)
        boolean preview = Fight.previewing && p == MinecraftClient.getInstance().player;
        // The body's weight: sway, blows, contact (see Physique).
        if (!preview && Fight.previewFixed < 0) Physique.apply(p, td, out);
        // The feet on the real ground under them (a step, a kerb, a ledge's edge): last on the legs, so it
        // stays out of everything that owns them.
        if (!preview) ground(p, td, dt, out, Parkour.view(p).mode() == Parkour.Mode.NONE && Rigging.of(p) == Rigging.Mode.NONE && !Fight.kicking(p));
        if (Fight.previewFixed < 0) Fluid.settle(preview ? ~p.getId() : p.getId(), out);
        if (!preview) Rigging.pinHands(p, td, out); // hands on a chain stay exactly on it, whatever's drawn over them
        if (!preview) Contact.record(p, out, td); // where its limbs are, for anything that has to meet them
        if (!preview && Rigging.trace) Rigging.traceFrame(p, td, out);
        if (!preview) Fight.drawTrail(p, out, td);
        if (!(Fight.previewing && p == MinecraftClient.getInstance().player)) Afterimages.record(p, out, td);
        s.out = out;
        return out;
    }

    /**
     * How fast they're going forward and sideways relative to where they look, from the game's own
     * movement ticks (steady, unlike frame-to-frame positions), and how that's changing; how fast they turn.
     */
    /**
     * The chain of follow-through that hanging has, for all movement: the body changes speed or turns,
     * the chest is carried along a beat late and swings past before settling, the arms hang off the
     * chest and trail it, and off the ground the legs trail the body. Each link is a damped swing driven
     * by how fast the one before it is moving, so the motion runs down the body instead of all of it
     * moving at once.
     */
    /**
     * Broken bones, seen: a broken leg barely swings and stays stiff at the knee while the body lurches
     * down onto the good one each step, a broken arm is held in across the stomach (the other hand
     * cradling it, standing), cracked ribs hunch the chest. Strikes still go over the top of this.
     */
    /** How much of the limp shows, per body (eased: 1 walking about, 0 hanging, climbing, on a wall, flying). */
    private static final java.util.Map<Integer, Float> LIMP_K = new java.util.HashMap<>();

    /**
     * Caught landings that move (see Parkour.land): drawn over the springs, since the roll turns the body
     * right over (springs on angles would take it round the long way).
     *  - The roll: down onto the lead shoulder, over in a tight ball, and up onto the feet running, all
     *    in one turn.
     *  - The scramble: the hands go down first, a couple of strides on all fours low to the ground, and the
     *    body comes up through a crouch into the run.
     */
    private static void landing(PlayerEntity p, Pose out) {
        Parkour.View v = Parkour.view(p);
        if (v.mode() != Parkour.Mode.LAND) return;
        int kind = Parkour.landKind(v.side()), way = Parkour.landWay(v.side());
        if (kind == Parkour.LAND_CAUGHT) return;
        float k = v.progress();
        // In and out of whatever the body was doing (the run carries on after).
        float w = Math.min(1, k / 0.08f) * (1 - smooth(MathHelper.clamp((k - 0.88f) / 0.12f, 0, 1)));
        if (w <= 0) return;
        if (kind == Parkour.LAND_SPIDER) {
            spiderCatch(out, k, w, way, v.rough(), (v.side() & Parkour.SPIDER_HOLD) != 0, (v.side() & Parkour.SPIDER_BURST) != 0, v.secs());
            return;
        }
        // Rolls and scrambles go the way the body was going: sideways, it turns into it (and back out to
        // where it faced as it comes up); backwards, a back roll, or a scramble sat back on the hands.
        float side = way == Parkour.WAY_LEFT ? -1 : way == Parkour.WAY_RIGHT ? 1 : 0;
        if (side != 0) {
            float turnIn = smooth(MathHelper.clamp(k / 0.14f, 0, 1)) * (1 - smooth(MathHelper.clamp((k - 0.78f) / 0.2f, 0, 1)));
            out.set(Bone.ROOT, Pose.YAW, out.get(Bone.ROOT, Pose.YAW) + 90 * side * turnIn);
        }
        boolean back = way == Parkour.WAY_BACK;
        if (kind == Parkour.LAND_ROLL) {
            // A tight ball: knees to the chest, chin tucked, arms wrapped in, so it rolls on its back and
            // shoulders, round, not a stiff body turned over.
            float ball = MathHelper.sin(MathHelper.PI * MathHelper.clamp(k * 1.12f, 0, 1));
            Fluid.toward(out, Bone.RIGHT_LEG, w, -128 * ball - 12, 0, 8);
            Fluid.toward(out, Bone.LEFT_LEG, w, -118 * ball - 22 * (1 - ball), 0, -8);
            Fluid.toward(out, Bone.RIGHT_SHIN, w, 138 * ball + 18, 0, 0);
            Fluid.toward(out, Bone.LEFT_SHIN, w, 132 * ball + 36 * (1 - ball), 0, 0);
            // The arms: reaching down to take the ground first (behind, going back), then tucked in, then out to come up.
            float reach = 1 - smooth(MathHelper.clamp(k / 0.22f, 0, 1));
            float armR = back ? 40 * reach : -100 * reach, armL = back ? 34 * reach : -86 * reach;
            Fluid.toward(out, Bone.RIGHT_ARM, w, armR - 70 * ball * (1 - reach), 0, 18);
            Fluid.toward(out, Bone.LEFT_ARM, w, armL - 66 * ball * (1 - reach), 0, -22);
            Fluid.toward(out, Bone.RIGHT_FOREARM, w, 24 + 86 * ball, 0, 0);
            Fluid.toward(out, Bone.LEFT_FOREARM, w, 24 + 86 * ball, 0, 0);
            Fluid.toward(out, Bone.CHEST, w, 62 * ball, 0, 10 * ball);
            Fluid.toward(out, Bone.HEAD, w, 48 * ball, 0, 0);
            // Over the shoulder: the turn's axis runs diagonally across the back (shoulder to the other
            // hip), forwards or, going back, the other way round. Always finished (only the shape fades).
            float turn = 360 * smooth(MathHelper.clamp((k - 0.04f) / 0.8f, 0, 1));
            Vector3f axis = new Quaternionf().rotationY((float) Math.toRadians(out.get(Bone.ROOT, Pose.YAW))).transform(new Vector3f(1, 0, back ? 0.42f : -0.42f).normalize());
            Fight.tip(out, axis, back ? -turn : turn);
            hug(out, w); // rolling over the ground on the round of the back: never into it
            return;
        }
        // The scramble.
        float down = smooth(MathHelper.clamp(k / 0.12f, 0, 1)), up = smooth(MathHelper.clamp((k - 0.55f) / 0.4f, 0, 1));
        float low = down * (1 - up);
        float ph = MathHelper.clamp((k - 0.1f) / 0.5f, 0, 1) * MathHelper.PI * 4; // two strides on all fours
        float s = MathHelper.sin(ph) * low;
        if (back) {
            // Sat back: hands down behind, heels digging in, scooting back with the speed, then up off the hands.
            Fluid.toward(out, Bone.RIGHT_ARM, w, MathHelper.lerp(low, -20, 38 + 12 * s), 0, 16);
            Fluid.toward(out, Bone.LEFT_ARM, w, MathHelper.lerp(low, -20, 38 - 12 * s), 0, -16);
            Fluid.toward(out, Bone.RIGHT_FOREARM, w, 10, 0, 0);
            Fluid.toward(out, Bone.LEFT_FOREARM, w, 10, 0, 0);
            Fluid.toward(out, Bone.RIGHT_LEG, w, MathHelper.lerp(low, -30, -88 - 14 * s), 0, 8);
            Fluid.toward(out, Bone.LEFT_LEG, w, MathHelper.lerp(low, -10, -80 + 14 * s), 0, -8);
            Fluid.toward(out, Bone.RIGHT_SHIN, w, MathHelper.lerp(low, 35, 96 + 10 * s), 0, 0);
            Fluid.toward(out, Bone.LEFT_SHIN, w, MathHelper.lerp(low, 25, 90 - 10 * s), 0, 0);
            Fluid.toward(out, Bone.CHEST, w, 30 * low, 0, 3 * s);
            Fluid.toward(out, Bone.HEAD, w, 26 * low, 0, 0);
            Fight.tip(out, new Quaternionf().rotationY((float) Math.toRadians(out.get(Bone.ROOT, Pose.YAW))).transform(new Vector3f(1, 0, 0)), -34 * low * w);
            hug(out, w);
            float plant = low * w;
            if (plant > 0.02f) {
                Matrix4f inv = armFrame(out).invert();
                Quaternionf yr = new Quaternionf().rotationY((float) Math.toRadians(out.get(Bone.ROOT, Pose.YAW)));
                for (int sd = 0; sd < 2; sd++) {
                    Vector3f hand = yr.transform(new Vector3f(sd == 0 ? -5.5f : 5.5f, 0, 7 + 1.5f * MathHelper.cos(ph + sd * MathHelper.PI))).add(0, Rig.FEET_Y - 0.5f, 0);
                    reach(out, sd == 0 ? Bone.RIGHT_ARM : Bone.LEFT_ARM, sd == 0 ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM,
                        sd == 0 ? new Vector3f(-5, 2, 0) : new Vector3f(5, 2, 0), hand, inv, plant, new Vector3f(sd == 0 ? -1 : 1, 0, -0.4f));
                }
            }
            return;
        }
        Fluid.toward(out, Bone.RIGHT_ARM, w, MathHelper.lerp(low, -40, -95 + 30 * s), 0, 10);
        Fluid.toward(out, Bone.LEFT_ARM, w, MathHelper.lerp(low, -25, -95 - 30 * s), 0, -10);
        Fluid.toward(out, Bone.RIGHT_FOREARM, w, 15 + 15 * low, 0, 0);
        Fluid.toward(out, Bone.LEFT_FOREARM, w, 15 + 15 * low, 0, 0);
        Fluid.toward(out, Bone.RIGHT_LEG, w, MathHelper.lerp(low, -30, -70 - 25 * s), 0, 5);
        Fluid.toward(out, Bone.LEFT_LEG, w, MathHelper.lerp(low, 10, -70 + 25 * s), 0, -5);
        Fluid.toward(out, Bone.RIGHT_SHIN, w, MathHelper.lerp(low, 35, 105 + 15 * s), 0, 0);
        Fluid.toward(out, Bone.LEFT_SHIN, w, MathHelper.lerp(low, 25, 105 - 15 * s), 0, 0);
        Fluid.toward(out, Bone.CHEST, w, 18 * low + 10 * up * (1 - up), 0, 4 * s);
        Fluid.toward(out, Bone.HEAD, w, -30 * low, 0, 0);
        Fight.tip(out, new Quaternionf().rotationY((float) Math.toRadians(out.get(Bone.ROOT, Pose.YAW))).transform(new Vector3f(1, 0, 0)), (58 * low + 14 * up * (1 - k)) * w);
        hug(out, w); // hands and feet on the ground, never through it
        // The hands on the ground (each in turn planted under the shoulder and pushed back past it as the
        // body goes over, then picked up and put down ahead), letting go as the body comes up, the arms
        // flung loose into the run.
        float plant = low * w;
        if (plant > 0.02f) {
            Matrix4f inv = armFrame(out).invert();
            float yaw = out.get(Bone.ROOT, Pose.YAW);
            Quaternionf yr = new Quaternionf().rotationY((float) Math.toRadians(yaw));
            for (int sd = 0; sd < 2; sd++) {
                float ph2 = ph + (sd == 0 ? 0 : MathHelper.PI);
                float fwdZ = -9 - 5 * MathHelper.cos(ph2); // ahead of the shoulders, sliding back while planted
                float lift = 3.5f * Math.max(0, MathHelper.sin(ph2));
                Vector3f hand = yr.transform(new Vector3f(sd == 0 ? -4.5f : 4.5f, 0, fwdZ)).add(0, Rig.FEET_Y - 0.5f - lift, 0);
                reach(out, sd == 0 ? Bone.RIGHT_ARM : Bone.LEFT_ARM, sd == 0 ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM,
                    sd == 0 ? new Vector3f(-5, 2, 0) : new Vector3f(5, 2, 0), hand, inv, plant, new Vector3f(sd == 0 ? -1 : 1, 0, 0.6f));
            }
        }
        if (up > 0.01f && up < 0.99f) {
            float fl = MathHelper.sin(up * MathHelper.PI) * w;
            add(out, Bone.RIGHT_ARM, Pose.PITCH, 35 * fl);
            add(out, Bone.LEFT_ARM, Pose.PITCH, -25 * fl);
            add(out, Bone.RIGHT_ARM, Pose.ROLL, 22 * fl);
            add(out, Bone.LEFT_ARM, Pose.ROLL, -26 * fl);
        }
    }

    /**
     * The spider catch (stepping off at a walk): dropped into a low, wide crouch, the weight down on one
     * deeply bent leg with the other stretched out to the side, a hand planted on the ground between the
     * feet and the other out behind for balance; it gives with the impact (deeper the higher the drop),
     * holds a breath, and rises. Coming down going sideways the leg goes out the way it was going (it
     * takes the speed); going backwards the planted hand is behind, sat back over it.
     */
    private static void spiderCatch(Pose out, float k, float w, int way, float rough, boolean held, boolean burst, float secs) {
        boolean mirror = way == Parkour.WAY_LEFT; // the stretched leg (and the planted hand) on the left
        boolean back = way == Parkour.WAY_BACK;
        float give = smooth(MathHelper.clamp(k / 0.1f, 0, 1)) - 0.18f * MathHelper.sin(MathHelper.PI * MathHelper.clamp((k - 0.06f) / 0.16f, 0, 1));
        float rise = burst ? smooth(MathHelper.clamp((k - Parkour.SPIDER_SET) / (1 - Parkour.SPIDER_SET), 0, 1)) : smooth(MathHelper.clamp((k - 0.62f) / 0.34f, 0, 1));
        float low = MathHelper.clamp(give, 0, 1.2f) * (1 - rise);
        float deep = 1 + 0.25f * rough;
        Pose c = new Pose();
        // (Built with the right leg out; mirrored for the left.)
        c.set(Bone.ROOT, back ? -6 : 10, mirror ? -14 : 14, 0);
        c.set(Bone.CHEST, back ? 18 : 44 * deep, 0, 0).set(Bone.HEAD, back ? -6 : -38, 0, 0);
        c.set(Bone.LEFT_LEG, -100 * deep, 0, -14).set(Bone.LEFT_SHIN, 138, 0, 0);
        c.set(Bone.RIGHT_LEG, -30, 0, 58).set(Bone.RIGHT_SHIN, 22, 0, 0);
        c.set(Bone.RIGHT_ARM, back ? 44 : -60, 0, 10).set(Bone.RIGHT_FOREARM, 16, 0, 0);
        c.set(Bone.LEFT_ARM, back ? -30 : 42, 0, -58).set(Bone.LEFT_FOREARM, 22, 0, 0);
        if (mirror) c = mirror(c);
        for (Bone b : new Bone[] {Bone.CHEST, Bone.HEAD, Bone.LEFT_LEG, Bone.LEFT_SHIN, Bone.RIGHT_LEG, Bone.RIGHT_SHIN, Bone.RIGHT_ARM, Bone.RIGHT_FOREARM, Bone.LEFT_ARM, Bone.LEFT_FOREARM})
            Fluid.toward(out, b, w * low, c.get(b, Pose.PITCH), c.get(b, Pose.YAW), c.get(b, Pose.ROLL));
        out.set(Bone.ROOT, Pose.PITCH, out.get(Bone.ROOT, Pose.PITCH) + c.get(Bone.ROOT, Pose.PITCH) * w * low);
        out.set(Bone.ROOT, Pose.YAW, out.get(Bone.ROOT, Pose.YAW) + c.get(Bone.ROOT, Pose.YAW) * w * low);
        if (held) {
            // Waiting in it: slow breaths through the back, the head up and watching.
            float br = MathHelper.sin(secs * 2.6f);
            out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) + 2.5f * br * w);
            out.offset[1] += 0.35f * br * w;
        }
        if (burst) {
            // Out of it like a sprinter off the blocks: driven forward off the bent leg, low, into the run.
            float drive = MathHelper.sin(MathHelper.PI * rise) * w;
            out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) + 28 * drive);
            out.set(Bone.ROOT, Pose.PITCH, out.get(Bone.ROOT, Pose.PITCH) + 14 * drive);
            // (The legs are the run's already, underneath: only the lean and the arms drive out of it.)
            out.set(Bone.RIGHT_ARM, Pose.PITCH, out.get(Bone.RIGHT_ARM, Pose.PITCH) + (mirror ? -45 : 35) * drive);
            out.set(Bone.LEFT_ARM, Pose.PITCH, out.get(Bone.LEFT_ARM, Pose.PITCH) + (mirror ? 35 : -45) * drive);
        }
        hug(out, w); // the lowest of it (the bent leg) on the floor
        // Both feet flat on the floor: the stretched leg reaches down to it too (as far as the leg goes),
        // not left hanging where the shape put it.
        float footW = w * (burst ? 1 - rise : 1);
        if (footW > 0.01f) {
            Matrix4f invRoot = Ragdoll.rootFrame(out).invert();
            Vector3f[] jj = Ragdoll.joints(out);
            int[] feet = {Ragdoll.RF, Ragdoll.LF};
            Bone[] legs = {Bone.RIGHT_LEG, Bone.LEFT_LEG}, shins = {Bone.RIGHT_SHIN, Bone.LEFT_SHIN};
            Vector3f[] hips = {new Vector3f(-1.9f, 12, 0), new Vector3f(1.9f, 12, 0)};
            int[] knees = {Ragdoll.RK, Ragdoll.LK};
            for (int i = 0; i < 2; i++) {
                Vector3f target = new Vector3f(jj[feet[i]].x, Rig.FEET_Y - 0.3f, jj[feet[i]].z);
                Vector3f kneeR = invRoot.transformPosition(new Vector3f(jj[knees[i]]));
                Vector3f footR = invRoot.transformPosition(new Vector3f(jj[feet[i]]));
                Vector3f pole = new Vector3f(kneeR).sub(new Vector3f(hips[i]).add(footR).mul(0.5f));
                if (pole.lengthSquared() < 0.04f) pole.set(i == 0 ? -0.6f : 0.6f, 0, -1);
                // Out of reach (the leg stretched too far for the floor): drawn in along the floor until it is.
                Vector3f hipM = Ragdoll.rootFrame(out).transformPosition(new Vector3f(hips[i]));
                Vector3f d = new Vector3f(target).sub(hipM);
                if (d.length() > 11.6f) {
                    float dy = target.y - hipM.y;
                    float flat = (float) Math.sqrt(Math.max(0, 11.6f * 11.6f - dy * dy));
                    Vector3f h = new Vector3f(d.x, 0, d.z);
                    if (h.lengthSquared() > 1e-4f) h.normalize(flat);
                    target.set(hipM.x + h.x, target.y, hipM.z + h.z);
                }
                kickLeg(out, legs[i], shins[i], hips[i], target, invRoot, footW, pole.normalize());
            }
        }
        // The planted hand, flat on the floor: between the feet going forward or sideways, behind going back.
        float plant = w * MathHelper.clamp(low * 1.4f, 0, 1);
        if (plant > 0.02f) {
            Matrix4f inv = armFrame(out).invert();
            Quaternionf yr = new Quaternionf().rotationY((float) Math.toRadians(out.get(Bone.ROOT, Pose.YAW)));
            boolean rightHand = !mirror;
            Vector3f hand = yr.transform(new Vector3f(rightHand ? -1.5f : 1.5f, 0, back ? 6 : -6)).add(0, Rig.FEET_Y - 0.5f, 0);
            reach(out, rightHand ? Bone.RIGHT_ARM : Bone.LEFT_ARM, rightHand ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM,
                rightHand ? new Vector3f(-5, 2, 0) : new Vector3f(5, 2, 0), hand, inv, plant, new Vector3f(rightHand ? -1 : 1, 0, back ? -0.4f : 0.5f));
        }
    }

    /**
     * The body put on the ground: moved up or down so its lowest part (a foot, a knee, a hand, the back,
     * the head) just touches it. For anything that rolls or crawls on the ground.
     */
    private static void hug(Pose out, float w) {
        Vector3f[] j = Ragdoll.joints(out);
        float low = -1e9f;
        for (int i = 0; i < j.length; i++) {
            // How far the body's surface stands out from each joint (the joints run down the middle of the
            // limbs): the round of the back and shoulders, the head, a knee, an elbow; the soles at the feet.
            float r = i == Ragdoll.HEAD ? 4.2f : i == Ragdoll.RF || i == Ragdoll.LF ? 0
                : i == Ragdoll.PELVIS || i == Ragdoll.NECK ? 2.6f : i == Ragdoll.RS || i == Ragdoll.LS || i == Ragdoll.RHIP || i == Ragdoll.LHIP ? 2.2f : 1.8f;
            low = Math.max(low, j[i].y + r);
        }
        // Down the middle of the back too (between the neck and the pelvis), where a roll bears its weight.
        Vector3f mid = new Vector3f(j[Ragdoll.NECK]).lerp(j[Ragdoll.PELVIS], 0.5f);
        low = Math.max(low, mid.y + 2.6f);
        out.offset[1] += (Rig.FEET_Y - low) * w;
    }

    private static void injured(PlayerEntity p, float td, Pose out) {
        int id = p.getId(), m = Fight.injuries(id);
        if (m == 0) {
            LIMP_K.remove(id);
            return;
        }
        // Hanging from a ledge, climbing, on a wall or in the air, every limb belongs to that move (the
        // hands grip, the legs climb): the limp would fight it, so it eases out and the hurt shows another way.
        Parkour.Mode pm = Parkour.view(p).mode();
        boolean free = p.isOnGround() && (pm == Parkour.Mode.NONE || pm == Parkour.Mode.LAND) && !Fight.wallBound(p);
        float k = LIMP_K.getOrDefault(id, free ? 1f : 0f);
        k += ((free ? 1 : 0) - k) * (free ? 0.08f : 0.35f);
        if (LIMP_K.size() > 256) LIMP_K.clear();
        LIMP_K.put(id, k);
        Pose before = out.copy();
        if (k > 0.01f) limp(p, td, out, m);
        if (k < 0.99f) out.keep(before, k);
        // Off the ground with a broken leg: it hangs dead straight, the good one does the climbing.
        if (k < 0.99f && pm != Parkour.Mode.VAULT) {
            float off = 1 - k;
            if ((m & 2) != 0) dangle(out, Bone.RIGHT_LEG, Bone.RIGHT_SHIN, Fight.hurt(id, 1) * off, 1);
            if ((m & 1) != 0) dangle(out, Bone.LEFT_LEG, Bone.LEFT_SHIN, Fight.hurt(id, 0) * off, -1);
            // A broken arm still grips (it has to), but it shakes with the strain.
            float tt = (System.nanoTime() % 6_283_000_000L) / 1e9f;
            if ((m & 8) != 0) add(out, Bone.RIGHT_FOREARM, Pose.PITCH, MathHelper.sin(tt * 41) * 2.5f * Fight.hurt(id, 3) * off);
            if ((m & 4) != 0) add(out, Bone.LEFT_FOREARM, Pose.PITCH, MathHelper.sin(tt * 37 + 1) * 2.5f * Fight.hurt(id, 2) * off);
        }
    }

    /** A broken leg left hanging: straight down under the hip, knee barely bent, a little out to the side. */
    private static void dangle(Pose out, Bone leg, Bone shin, float k, float side) {
        k = Math.min(1, k * 1.3f);
        out.set(leg, Pose.PITCH, MathHelper.lerp(k, out.get(leg, Pose.PITCH), 4));
        out.set(leg, Pose.YAW, MathHelper.lerp(k, out.get(leg, Pose.YAW), 0));
        out.set(leg, Pose.ROLL, MathHelper.lerp(k, out.get(leg, Pose.ROLL), side * 4));
        out.set(shin, Pose.PITCH, MathHelper.lerp(k, out.get(shin, Pose.PITCH), 6));
    }

    private static void limp(PlayerEntity p, float td, Pose out, int m) {
        int id = p.getId();
        float sinkWas = out.offset[1];
        float speed = MathHelper.clamp(p.limbAnimator.getSpeed(td) * 1.6f, 0, 1);
        float phase = p.limbAnimator.getPos(td) * 0.6662f;
        float c = MathHelper.cos(phase), sn = MathHelper.sin(phase);
        float hl = Fight.hurt(id, 0), hr = Fight.hurt(id, 1);
        boolean lBad = (m & 1) != 0, rBad = (m & 2) != 0;
        if (lBad || rBad) {
            // The bad leg barely bends and hardly swings; the good one does the work.
            if (rBad) {
                out.set(Bone.RIGHT_LEG, Pose.PITCH, out.get(Bone.RIGHT_LEG, Pose.PITCH) * (1 - 0.7f * hr) + 6 * hr * speed);
                out.set(Bone.RIGHT_SHIN, Pose.PITCH, out.get(Bone.RIGHT_SHIN, Pose.PITCH) * (1 - 0.8f * hr) + 3);
                out.set(Bone.RIGHT_LEG, Pose.ROLL, out.get(Bone.RIGHT_LEG, Pose.ROLL) + 5 * hr); // swung out round, not lifted
            }
            if (lBad) {
                out.set(Bone.LEFT_LEG, Pose.PITCH, out.get(Bone.LEFT_LEG, Pose.PITCH) * (1 - 0.7f * hl) + 6 * hl * speed);
                out.set(Bone.LEFT_SHIN, Pose.PITCH, out.get(Bone.LEFT_SHIN, Pose.PITCH) * (1 - 0.8f * hl) + 3);
                out.set(Bone.LEFT_LEG, Pose.ROLL, out.get(Bone.LEFT_LEG, Pose.ROLL) - 5 * hl);
            }
            if (lBad != rBad) {
                float h = rBad ? hr : hl, side = rBad ? 1 : -1;
                // Weight on the bad leg (its half of the stride): it hurts, so the body drops hard and fast
                // over it, the head and shoulders jerk, then it's hauled off it onto the good one.
                float onBad = Math.max(0, rBad ? -c : c);
                float stab = onBad * onBad * (3 - 2 * onBad); // sharp
                float jerk = stab * speed * h;
                add(out, Bone.ROOT, Pose.ROLL, side * (2 + 9 * jerk) - side * 3 * (1 - stab) * speed * h);
                out.offset[1] += 3.2f * jerk;
                out.offset[0] += side * 1.2f * jerk;
                add(out, Bone.CHEST, Pose.PITCH, 6 * h + 12 * jerk);
                add(out, Bone.CHEST, Pose.ROLL, -side * 7 * jerk);
                add(out, Bone.HEAD, Pose.PITCH, 9 * jerk);
                add(out, Bone.HEAD, Pose.ROLL, side * 6 * jerk);
                // The hand on that side presses down on the thigh, holding it up, every step.
                Bone arm = rBad ? Bone.RIGHT_ARM : Bone.LEFT_ARM, fore = rBad ? Bone.RIGHT_FOREARM : Bone.LEFT_FOREARM;
                float k = Math.min(1, h * 1.4f);
                // Arm down close to the side, hand on the front of the thigh, pressing harder as the weight comes on.
                out.set(arm, Pose.PITCH, MathHelper.lerp(k, out.get(arm, Pose.PITCH), -9 - 5 * jerk));
                out.set(arm, Pose.YAW, MathHelper.lerp(k, out.get(arm, Pose.YAW), -side * 6));
                out.set(arm, Pose.ROLL, MathHelper.lerp(k, out.get(arm, Pose.ROLL), -side * 9));
                out.set(fore, Pose.PITCH, MathHelper.lerp(k, out.get(fore, Pose.PITCH), 18 + 6 * jerk));
                add(out, Bone.CHEST, Pose.ROLL, side * 3 * k); // shoulder dropped towards the hand
                // The other arm swings out wide for balance.
                Bone other = rBad ? Bone.LEFT_ARM : Bone.RIGHT_ARM;
                add(out, other, Pose.ROLL, -side * 14 * speed * h);
                // Standing: weight off it, the bad foot just touching.
                if (speed < 0.2f) {
                    float st = (1 - speed / 0.2f) * h;
                    add(out, Bone.ROOT, Pose.ROLL, -side * 4 * st);
                    add(out, rBad ? Bone.RIGHT_LEG : Bone.LEFT_LEG, Pose.PITCH, -8 * st);
                    add(out, rBad ? Bone.RIGHT_SHIN : Bone.LEFT_SHIN, Pose.PITCH, 14 * st);
                    add(out, Bone.CHEST, Pose.PITCH, 5 * st * (1 + 0.3f * MathHelper.sin((System.nanoTime() % 6_283_000_000L) / 1e9f * 2.2f)));
                }
            } else {
                float h = Math.max(hl, hr);
                add(out, Bone.CHEST, Pose.PITCH, 12 * h);
                out.offset[1] += 1.5f * h * (1 + sn * sn) * speed;
            }
        }
        // The body sank for the limp: the knees take it (bent just enough that the feet stay on the floor
        // instead of sinking into it), the good leg most, the stiff one a little.
        float sink = Math.max(0, out.offset[1] - sinkWas);
        if (sink > 0.01f && (lBad || rBad)) {
            float bend = (float) Math.toDegrees(2 * Math.acos(1 - Math.min(sink, 6f) / 12f));
            float goodK = lBad && rBad ? 0.8f : 1f, badK = lBad && rBad ? 0.8f : 0.45f;
            float lk = lBad ? badK : goodK, rk = rBad ? badK : goodK;
            out.set(Bone.LEFT_SHIN, Pose.PITCH, out.get(Bone.LEFT_SHIN, Pose.PITCH) + bend * lk);
            out.set(Bone.LEFT_LEG, Pose.PITCH, out.get(Bone.LEFT_LEG, Pose.PITCH) - bend * lk * 0.5f);
            out.set(Bone.RIGHT_SHIN, Pose.PITCH, out.get(Bone.RIGHT_SHIN, Pose.PITCH) + bend * rk);
            out.set(Bone.RIGHT_LEG, Pose.PITCH, out.get(Bone.RIGHT_LEG, Pose.PITCH) - bend * rk * 0.5f);
        }
        float al = Fight.hurt(id, 2), ar = Fight.hurt(id, 3);
        boolean lArm = (m & 4) != 0, rArm = (m & 8) != 0;
        if (rArm) holdArm(out, Bone.RIGHT_ARM, Bone.RIGHT_FOREARM, 1, Math.min(1, ar * 1.5f));
        if (lArm) holdArm(out, Bone.LEFT_ARM, Bone.LEFT_FOREARM, -1, Math.min(1, al * 1.5f));
        // One arm broken and the legs fine: the other hand comes over to cradle it.
        if (rArm != lArm && !lBad && !rBad && speed < 0.4f) {
            Bone arm = rArm ? Bone.LEFT_ARM : Bone.RIGHT_ARM, fore = rArm ? Bone.LEFT_FOREARM : Bone.RIGHT_FOREARM;
            float k = (1 - speed / 0.4f) * Math.min(1, (rArm ? ar : al) * 1.5f), sd = rArm ? -1 : 1;
            out.set(arm, Pose.PITCH, MathHelper.lerp(k, out.get(arm, Pose.PITCH), -38));
            out.set(arm, Pose.YAW, MathHelper.lerp(k, out.get(arm, Pose.YAW), -sd * 30));
            out.set(fore, Pose.PITCH, MathHelper.lerp(k, out.get(fore, Pose.PITCH), 70));
        }
        if ((m & 16) != 0) {
            float h = Fight.hurt(id, 4);
            add(out, Bone.CHEST, Pose.PITCH, 10 * h);
            add(out, Bone.CHEST, Pose.ROLL, 3 * h);
        }
    }

    /** A broken arm held in to the body: upper arm down and forward, forearm folded across the stomach. */
    private static void holdArm(Pose out, Bone arm, Bone fore, float side, float k) {
        out.set(arm, Pose.PITCH, MathHelper.lerp(k, out.get(arm, Pose.PITCH), -22));
        out.set(arm, Pose.YAW, MathHelper.lerp(k, out.get(arm, Pose.YAW), side * 28));
        out.set(arm, Pose.ROLL, MathHelper.lerp(k, out.get(arm, Pose.ROLL), side * 6));
        out.set(fore, Pose.PITCH, MathHelper.lerp(k, out.get(fore, Pose.PITCH), 92));
    }

    private static void follow(PlayerEntity p, State s, float dt, Pose out) {
        if (dt <= 0) return;
        boolean active = Parkour.view(p).mode() == Parkour.Mode.NONE && out.gait;
        float vy = (float) (p.getY() - p.prevY) * 20;
        if (!s.ftInit) {
            s.ftInit = true;
            s.ftFwd = s.fwd;
            s.ftSide = s.side;
            s.ftVy = vy;
            s.ftYaw = s.yawRate;
        }
        float aF = (s.fwd - s.ftFwd) / dt, aS = (s.side - s.ftSide) / dt;
        float aY = (s.yawRate - s.ftYaw) / dt;
        s.ftFwd = s.fwd;
        s.ftSide = s.side;
        s.ftYaw = s.yawRate;
        s.ftVy = vy;
        if (!active) {
            aF = aS = aY = 0;
        }
        aF = MathHelper.clamp(aF, -60, 60);
        aS = MathHelper.clamp(aS, -60, 60);
        aY = MathHelper.clamp(aY, -4000, 4000);
        float air = s.air;
        int steps = Math.max(1, (int) Math.ceil(dt / (1 / 240f)));
        float h = dt / steps;
        for (int i = 0; i < steps; i++) {
            // Chest: speeding up leaves it behind (leans back), stopping throws it forward; a side push
            // tips it the other way; a turn leaves it facing where it was.
            float cp0 = s.chP[1], cr0 = s.chR[1];
            swing(s.chP, 55, 0.45f, -aF * 10, h);
            swing(s.chR, 55, 0.45f, -aS * 8, h);
            swing(s.chY, 70, 0.5f, -aY * 0.35f, h);
            // Arms hang off the chest: they're thrown by its swinging (and by the body's own push).
            float chestAccP = (s.chP[1] - cp0) / h, chestAccR = (s.chR[1] - cr0) / h;
            swing(s.armP, 40, 0.35f, aF * 16 + chestAccP * 0.8f, h);
            swing(s.armR, 40, 0.35f, aS * 13 + chestAccR * 0.6f, h);
            // Legs, off the ground: they hang from the hips and trail the body's push.
            swing(s.legP, 45, 0.3f, aF * 16 * air, h);
            swing(s.legR, 45, 0.3f, aS * 12 * air, h);
        }
        float cp = MathHelper.clamp(s.chP[0], -9, 9), cr = MathHelper.clamp(s.chR[0], -7, 7), cy = MathHelper.clamp(s.chY[0], -14, 14);
        float ap = MathHelper.clamp(s.armP[0], -22, 22), ar = MathHelper.clamp(s.armR[0], -14, 14);
        float lp = MathHelper.clamp(s.legP[0], -25, 25), lr = MathHelper.clamp(s.legR[0], -12, 12);
        out.set(Bone.CHEST, Pose.PITCH, out.get(Bone.CHEST, Pose.PITCH) + cp);
        out.set(Bone.CHEST, Pose.ROLL, out.get(Bone.CHEST, Pose.ROLL) + cr);
        out.set(Bone.CHEST, Pose.YAW, out.get(Bone.CHEST, Pose.YAW) + cy);
        out.set(Bone.RIGHT_ARM, Pose.PITCH, out.get(Bone.RIGHT_ARM, Pose.PITCH) + ap);
        out.set(Bone.LEFT_ARM, Pose.PITCH, out.get(Bone.LEFT_ARM, Pose.PITCH) + ap);
        // Thrown sideways, both arms go the same way: one swings out, the other swings in.
        out.set(Bone.RIGHT_ARM, Pose.ROLL, out.get(Bone.RIGHT_ARM, Pose.ROLL) + ar);
        out.set(Bone.LEFT_ARM, Pose.ROLL, out.get(Bone.LEFT_ARM, Pose.ROLL) + ar);
        // The forearms lag a little more than the upper arms (the elbow gives).
        out.set(Bone.RIGHT_FOREARM, Pose.PITCH, out.get(Bone.RIGHT_FOREARM, Pose.PITCH) + Math.max(0, -ap) * 0.4f);
        out.set(Bone.LEFT_FOREARM, Pose.PITCH, out.get(Bone.LEFT_FOREARM, Pose.PITCH) + Math.max(0, -ap) * 0.4f);
        out.set(Bone.RIGHT_LEG, Pose.PITCH, out.get(Bone.RIGHT_LEG, Pose.PITCH) + lp);
        out.set(Bone.LEFT_LEG, Pose.PITCH, out.get(Bone.LEFT_LEG, Pose.PITCH) + lp);
        out.set(Bone.RIGHT_LEG, Pose.ROLL, out.get(Bone.RIGHT_LEG, Pose.ROLL) + lr);
        out.set(Bone.LEFT_LEG, Pose.ROLL, out.get(Bone.LEFT_LEG, Pose.ROLL) + lr);
        // Knees give a little as the legs swing.
        float knee = Math.abs(lp) * 0.35f;
        out.set(Bone.RIGHT_SHIN, Pose.PITCH, out.get(Bone.RIGHT_SHIN, Pose.PITCH) + knee);
        out.set(Bone.LEFT_SHIN, Pose.PITCH, out.get(Bone.LEFT_SHIN, Pose.PITCH) + knee);
    }

    /** One damped swing (x = {angle, speed}) at stiffness k and damping zeta, pushed by force. */
    private static void swing(float[] x, float k, float zeta, float force, float h) {
        float c = 2 * zeta * (float) Math.sqrt(k);
        x[1] += (force - k * x[0] - c * x[1]) * h;
        x[0] += x[1] * h;
    }

    private static void motion(PlayerEntity p, float td, State s, float dt) {
        float face = MathHelper.lerpAngleDegrees(td, p.prevHeadYaw, p.headYaw);
        double vx = (p.getX() - p.prevX) * 20, vz = (p.getZ() - p.prevZ) * 20;
        double r = Math.toRadians(face);
        double fx = -Math.sin(r), fz = Math.cos(r);
        float fwd = (float) (vx * fx + vz * fz), side = (float) (vx * fz - vz * fx);
        float k = 1 - (float) Math.exp(-dt / 0.12f);
        float nf = s.fwd + (fwd - s.fwd) * k, ns = s.side + (side - s.side) * k;
        float ka = 1 - (float) Math.exp(-dt / 0.25f);
        if (dt > 0) {
            s.accFwd += ((nf - s.fwd) / dt - s.accFwd) * ka;
            s.accSide += ((ns - s.side) / dt - s.accSide) * ka;
        }
        s.fwd = nf;
        s.side = ns;
        float yr = MathHelper.wrapDegrees(p.headYaw - p.prevHeadYaw) * 20;
        s.yawRate += (yr - s.yawRate) * (1 - (float) Math.exp(-dt / 0.2f));
        s.lastYaw = face;
    }

    private static Pose target(PlayerEntity p, float td, State s, float dt) {
        Pose o = new Pose();
        float t = (p.age + td) / 20f;
        // (On stairs and steps the game has you in the air for a moment between them: a step or less above
        // the ground and not jumping still walks, it isn't the jump pose.)
        boolean ground = p.isOnGround() || (p.getVelocity().y > -0.5 && p.getVelocity().y < 0.25 && !p.isClimbing()
            && !p.getWorld().isSpaceEmpty(p, p.getBoundingBox().offset(0, -0.6, 0)) && Parkour.view(p).mode() == Parkour.Mode.NONE);
        boolean special = p.hasVehicle() || p.isFallFlying() || p.isSwimming() || (p.isInSwimmingPose() && !net.pglol.kata.KataNet.sliding(p)) || p.getAbilities().flying;
        o.gait = !special;

        float limb = p.limbAnimator.getPos(td);
        float speed = MathHelper.clamp(p.limbAnimator.getSpeed(td), 0, 1.2f);
        s.gaitW = approach(s.gaitW, special ? 0 : Math.min(1, speed), dt * 6);
        // In the air the stride stops and the jump pose takes over (quick in, so it reads on take-off).
        boolean airborne = !(ground || special || p.isTouchingWater());
        s.air = approach(s.air, airborne ? 1 : 0, dt * (airborne ? 12 : 9));
        // Each jump leads with the other leg (holding jump alternates legs instead of repeating one).
        if (airborne && s.wasGround && p.getVelocity().y > 0) {
            s.leadRight = !s.leadRight;
            s.backJump = s.fwd < -1.0f;
        }
        // A backwards hop: even feet and hands up straight away (no waiting for the fall to react).
        s.backW = approach(s.backW, airborne && s.backJump ? 1 : 0, dt * (airborne ? 30 : 9));
        float w = s.gaitW * (1 - s.air);
        // Fast walk (double-tap forward) and run (holding sprint) look different: see Move.
        float mvNow = (float) Math.sqrt(s.fwd * s.fwd + s.side * s.side);
        Move.Mode md = Move.of(p, mvNow);
        s.run = approach(s.run, md == Move.Mode.RUN && ground ? 1 : 0, dt * 4);
        s.fast = approach(s.fast, md == Move.Mode.FAST && ground ? 1 : 0, dt * 4);
        s.crouch = approach(s.crouch, p.isInSneakingPose() ? 1 : 0, dt * 7);

        // Landing: the body sinks into it and comes back up, deeper after a long fall.
        double vy = p.getVelocity().y;
        if (!ground) s.fallSpeed = Math.max(s.fallSpeed, -vy);
        if (p.isTouchingWater()) s.fallSpeed = 0; // water takes the fall: no landing squash on the bottom
        if (ground && !s.wasGround) {
            float hard = (float) MathHelper.clamp((s.fallSpeed - 0.2) / 0.9, 0, 1);
            s.land = Math.max(s.land, 0.3f + 0.7f * hard);
            s.fallSpeed = 0;
        }
        s.wasGround = ground;
        s.land = Math.max(0, s.land - dt * 2.4f);
        float land = s.land * (2 - s.land);

        float run = s.run, fast = s.fast;
        // How much of the motion is sideways or backwards (strafing, backpedalling).
        float mv = (float) Math.sqrt(s.fwd * s.fwd + s.side * s.side);
        float sideK = mv > 0.3f ? MathHelper.clamp(Math.abs(s.side) / mv, 0, 1) * Math.signum(s.side) : 0;
        float backK = mv > 0.3f ? MathHelper.clamp(-s.fwd / mv, 0, 1) : 0;

        // ---- Gait ----
        float phase = limb * 0.6662f;
        float c = MathHelper.cos(phase), sn = MathHelper.sin(phase);
        // Your footsteps: each time a foot comes down in the stride as drawn (heel strike, the leg at the
        // front of its swing), not Minecraft's own count of distance.
        if (p == MinecraftClient.getInstance().player && ground && !special) {
            float stepW = s.gaitW * (1 - s.air);
            if (stepW > 0.25f && s.lastSn != 0 && Math.signum(sn) != Math.signum(s.lastSn)) Footsteps.step(p, stepW, s.run);
            s.lastSn = sn == 0 ? 1e-4f : sn;
        }
        // Rough: no two steps quite the same when pushing it (a little more or less on each one).
        float rough = 1 + 0.16f * jitter(MathHelper.floor(phase / MathHelper.PI)) * (fast + run);
        float stride = (30 + 12 * fast + 24 * run) * rough * (1 - 0.92f * Math.abs(sideK)) * (1 - 0.35f * backK);
        // Legs: Minecraft's swing is taken out (gait), ours put in: right leg forward when c < 0.
        float rHip = c * stride * w, lHip = -c * stride * w;
        o.set(Bone.RIGHT_LEG, Pose.PITCH, rHip);
        o.set(Bone.LEFT_LEG, Pose.PITCH, lHip);
        // Side-steps, step and close: the leg on the side they're going lifts at the knee and reaches out
        // while the other stays planted and the body travels over it; then that one picks up and closes
        // in. A planted foot slides back under the hip (the body moving over it), a lifted one swings
        // ahead. The feet stay a little apart and never cross.
        float sideAbs = Math.abs(sideK) * w, dir = Math.signum(sideK);
        float cyc = (float) (phase / (Math.PI * 2)) % 1f;
        if (cyc < 0) cyc += 1;
        boolean rightLeads = sideK > 0;
        float uLead = cyc, uTrail = (cyc + 0.5f) % 1f;
        float reach = 11 * sideAbs;
        float[] lead = sideStep(uLead, reach), trail = sideStep(uTrail, reach);
        float spread = 5 * sideAbs; // a fighter's base, feet apart
        float rRoll = dir * (rightLeads ? lead[0] : trail[0]) + spread;
        float lRoll = dir * (rightLeads ? trail[0] : lead[0]) - spread;
        o.set(Bone.RIGHT_LEG, Pose.ROLL, rRoll);
        o.set(Bone.LEFT_LEG, Pose.ROLL, lRoll);
        float rLift = rightLeads ? lead[1] : trail[1], lLift = rightLeads ? trail[1] : lead[1];
        // The lifting leg comes up a little in front (knee forward), as a foot picked up does.
        o.set(Bone.RIGHT_LEG, Pose.PITCH, o.get(Bone.RIGHT_LEG, Pose.PITCH) - 14 * rLift * sideAbs);
        o.set(Bone.LEFT_LEG, Pose.PITCH, o.get(Bone.LEFT_LEG, Pose.PITCH) - 14 * lLift * sideAbs);
        // Knees: fold through the swing (more running), give a little on contact.
        float swingFold = 32 + 26 * fast + 64 * run;
        float rKnee = w * (Math.max(0, sn) * swingFold + (1 - Math.abs(sn)) * 9);
        float lKnee = w * (Math.max(0, -sn) * swingFold + (1 - Math.abs(sn)) * 9);
        // Side-stepping: knees soft in the fighting base, and the stepping one folds to pick the foot up.
        rKnee = MathHelper.lerp(sideAbs, rKnee, 12 + 30 * rLift);
        lKnee = MathHelper.lerp(sideAbs, lKnee, 12 + 30 * lLift);
        // Arms. Walking and fast walking: a free swing opposite the legs, loose and wide when pushing it,
        // shoulders thrown into it. Running: the anime run, both arms swept straight back behind, loose
        // at the elbow, bouncing with each stride, a bit out from the body (delinquent, not textbook).
        float armAmp = (34 + 24 * fast) * rough * (1 - 0.6f * Math.abs(sideK));
        float rSwing = -c * armAmp * w, lSwing = c * armAmp * w;
        float back = 68 * rough;
        o.set(Bone.RIGHT_ARM, Pose.PITCH, MathHelper.lerp(run, rSwing, w * (back + c * 20 + Math.abs(sn) * 6)));
        o.set(Bone.LEFT_ARM, Pose.PITCH, MathHelper.lerp(run, lSwing, w * (back - c * 20 + Math.abs(sn) * 6)));
        // Running, the swept-back arms flap loose with each stride (out and in, a beat behind it).
        o.set(Bone.RIGHT_ARM, Pose.ROLL, 5 + w * (2 + 9 * fast + 17 * run + run * 9 * MathHelper.sin(phase + 0.9f)));
        o.set(Bone.LEFT_ARM, Pose.ROLL, -5 - w * (2 + 9 * fast + 17 * run - run * 9 * MathHelper.sin(phase + 0.9f)));
        // The arms answer the body: flung out of turns, dragged behind a strafe, thrown back harder as
        // you set off. Both swing the same way (same roll as the body's lean, so the hands trail it).
        float swingOut = w * (MathHelper.clamp(s.yawRate * 0.025f, -8, 8) + sideK * 7) * (0.5f + 0.5f * (fast + run));
        add(o, Bone.RIGHT_ARM, Pose.ROLL, swingOut);
        add(o, Bone.LEFT_ARM, Pose.ROLL, swingOut);
        float kick = run * w * MathHelper.clamp(s.accFwd * 0.8f, -5, 8);
        add(o, Bone.RIGHT_ARM, Pose.PITCH, kick);
        add(o, Bone.LEFT_ARM, Pose.PITCH, kick);
        // Swept back, the arms turn so the palms face up and back.
        o.set(Bone.RIGHT_ARM, Pose.YAW, w * run * 12);
        o.set(Bone.LEFT_ARM, Pose.YAW, -w * run * 12);
        float rElbow = w * (6 + 12 * fast + Math.max(0, c) * (24 + 6 * fast));
        float lElbow = w * (6 + 12 * fast + Math.max(0, -c) * (24 + 6 * fast));
        float loose = w * (12 + 14 * Math.abs(MathHelper.sin(phase + 0.6f)));
        o.set(Bone.RIGHT_FOREARM, Pose.PITCH, MathHelper.lerp(run, rElbow, loose));
        o.set(Bone.LEFT_FOREARM, Pose.PITCH, MathHelper.lerp(run, lElbow, loose));

        // The body: drops as far as the planted leg is angled (feet stay down), bobbing twice a stride;
        // sways over the planted foot; shoulders turn against the hips.
        float planted = (float) Math.toRadians(Math.abs(c) * stride * w);
        float drop = 12 * (1 - MathHelper.cos(planted)) + w * (0.4f + 0.6f * fast + 0.9f * run) * (1 - Math.abs(sn) * 0.5f);
        o.offset[1] = drop;
        o.offset[0] = w * sn * (0.3f + 0.35f * fast + 0.7f * run);
        o.offset[1] += w * run * 1.4f * Math.abs(c); // up off each stride, down onto the next
        o.set(Bone.ROOT, Pose.ROLL, -w * sn * (0.8f + 1.8f * fast + 2.6f * run));
        o.set(Bone.CHEST, Pose.YAW, w * c * (6 + 10 * fast + 17 * run) * rough);
        o.set(Bone.CHEST, Pose.ROLL, w * sn * (1.2f + 2.8f * fast + 4.5f * run));
        o.set(Bone.HEAD, Pose.ROLL, -w * sn * run * 3);
        // Pushing forward: shoulders hunched over it.
        o.set(Bone.CHEST, Pose.PITCH, w * (5 * fast + 16 * run));

        // Side-stepping is the whole body: the hips carried over the planted foot and on to the next, the
        // body dipping as the feet close, leaning into the way it's going (the shoulders kept nearer
        // level than the hips), the chest turned a little into it, the lead arm out for balance.
        if (sideAbs > 0.01f) {
            float sc = MathHelper.sin(cyc * MathHelper.PI * 2);
            o.offset[0] += dir * sideAbs * (1.1f + 1.3f * sc);
            o.offset[1] += sideAbs * (1.2f + 1.0f * Math.abs(MathHelper.cos(cyc * MathHelper.PI * 2)));
            add(o, Bone.ROOT, Pose.ROLL, dir * sideAbs * (3 + 2.5f * sc));
            add(o, Bone.CHEST, Pose.ROLL, -dir * sideAbs * (2 + 1.5f * sc));
            add(o, Bone.CHEST, Pose.YAW, -dir * sideAbs * 11);
            add(o, Bone.CHEST, Pose.PITCH, sideAbs * 6);
            Bone leadArm = dir > 0 ? Bone.LEFT_ARM : Bone.RIGHT_ARM;
            add(o, leadArm, Pose.ROLL, dir * sideAbs * 14);
            add(o, leadArm, Pose.PITCH, -sideAbs * 12);
        }
        // Momentum: lean with speed and into speeding up, back when stopping or backpedalling; bank into turns.
        float lean = w * (1.5f + 5 * fast + 17 * run) - backK * w * 5 + MathHelper.clamp(s.accFwd * 0.7f, -5, 5);
        o.set(Bone.ROOT, Pose.PITCH, lean);
        // Strafing leans into the way they're going (more as they set off), turning banks into the turn.
        float bank = MathHelper.clamp(s.yawRate * 0.012f * w, -6, 6) + sideK * w * 5 + MathHelper.clamp(s.accSide * 0.4f, -3, 3);
        add(o, Bone.ROOT, Pose.ROLL, bank);

        // Idle: weight shifting from foot to foot, breathing that lifts the shoulders.
        float idle = 1 - w;
        float shift = MathHelper.sin(t * 0.55f);
        float breathe = MathHelper.sin(t * 1.7f);
        o.offset[0] += idle * shift * 0.5f;
        add(o, Bone.ROOT, Pose.ROLL, -idle * shift * 1.2f);
        add(o, Bone.CHEST, Pose.PITCH, breathe * 1.4f - idle * 1.5f);
        add(o, Bone.RIGHT_ARM, Pose.ROLL, idle * (3 + breathe));
        add(o, Bone.LEFT_ARM, Pose.ROLL, -idle * (3 + breathe));
        add(o, Bone.RIGHT_FOREARM, Pose.PITCH, idle * (10 + breathe * 2));
        add(o, Bone.LEFT_FOREARM, Pose.PITCH, idle * (10 + breathe * 2));
        rKnee += idle * (5 + Math.max(0, shift) * 6);
        lKnee += idle * (5 + Math.max(0, -shift) * 6);

        // Crouch (sneaking): the Crouch pose, hips lowered so the feet stay down.
        if (s.crouch > 0) {
            for (Bone b : Bone.values()) {
                if (b == Bone.RIGHT_SHIN || b == Bone.LEFT_SHIN) continue;
                for (int ax = 0; ax < 3; ax++) add(o, b, ax, Presets.CROUCH.get(b, ax) * s.crouch);
            }
            rKnee += Presets.CROUCH.get(Bone.RIGHT_SHIN, Pose.PITCH) * s.crouch;
            lKnee += Presets.CROUCH.get(Bone.LEFT_SHIN, Pose.PITCH) * s.crouch;
            o.offset[1] += Presets.CROUCH_DROP * s.crouch;
        }

        // In the air: one leg out. The leg that was forward at take-off drives up, knee high; the other
        // trails behind; the opposite arm reaches forward. Coming down, the legs gather under the body
        // and the arms open for balance, ready for the landing.
        float rising = (float) MathHelper.clamp(vy / 0.42, -1, 1);
        float up = Math.max(0, rising), down = Math.max(0, -rising), mid = 1 - up - down;
        float ai = s.air;
        float leadHip = -55 * up - 42 * mid - 24 * down, leadKnee = 88 * up + 70 * mid + 38 * down;
        float trailHip = 30 * up + 18 * mid + 4 * down, trailKnee = 32 * up + 34 * mid + 26 * down;
        Bone leadLeg = s.leadRight ? Bone.RIGHT_LEG : Bone.LEFT_LEG, trailLeg = s.leadRight ? Bone.LEFT_LEG : Bone.RIGHT_LEG;
        float bw = s.backW, one = ai * (1 - bw), even = ai * bw;
        add(o, leadLeg, Pose.PITCH, one * leadHip);
        add(o, trailLeg, Pose.PITCH, one * trailHip);
        if (s.leadRight) {
            rKnee += one * leadKnee;
            lKnee += one * trailKnee;
        } else {
            lKnee += one * leadKnee;
            rKnee += one * trailKnee;
        }
        // Backwards: both legs tucked the same, a shoulder's width apart.
        float evenHip = -30 * up - 22 * mid - 12 * down, evenKnee = 55 * up + 46 * mid + 30 * down;
        add(o, Bone.RIGHT_LEG, Pose.PITCH, even * evenHip);
        add(o, Bone.LEFT_LEG, Pose.PITCH, even * evenHip);
        add(o, Bone.RIGHT_LEG, Pose.ROLL, even * 5);
        add(o, Bone.LEFT_LEG, Pose.ROLL, -even * 5);
        rKnee += even * evenKnee;
        lKnee += even * evenKnee;
        Bone fwdArm = s.leadRight ? Bone.LEFT_ARM : Bone.RIGHT_ARM, backArm = s.leadRight ? Bone.RIGHT_ARM : Bone.LEFT_ARM;
        add(o, fwdArm, Pose.PITCH, one * (-48 * up - 34 * mid - 18 * down));
        add(o, backArm, Pose.PITCH, one * (32 * up + 20 * mid - 8 * down));
        add(o, Bone.RIGHT_ARM, Pose.ROLL, one * (8 + 20 * down));
        add(o, Bone.LEFT_ARM, Pose.ROLL, -one * (8 + 20 * down));
        // ...and the hands come up forward together for balance (reaching out in front, the way you do
        // stepping back), from the moment the feet leave.
        add(o, Bone.RIGHT_ARM, Pose.PITCH, even * -78);
        add(o, Bone.LEFT_ARM, Pose.PITCH, even * -78);
        add(o, Bone.RIGHT_ARM, Pose.YAW, even * 8);
        add(o, Bone.LEFT_ARM, Pose.YAW, -even * 8);
        add(o, Bone.RIGHT_FOREARM, Pose.PITCH, even * 18);
        add(o, Bone.LEFT_FOREARM, Pose.PITCH, even * 18);
        add(o, Bone.RIGHT_FOREARM, Pose.PITCH, ai * 28);
        add(o, Bone.LEFT_FOREARM, Pose.PITCH, ai * 28);
        add(o, Bone.CHEST, Pose.PITCH, ai * (9 * up + 4 * mid - 2 * down));

        // Falling fast: the body reacts. Arms flung out and windmilling, legs cycling for footing that
        // isn't there.
        float fear = s.air * MathHelper.clamp((float) (-vy - 0.55) / 0.6f, 0, 1);
        if (fear > 0.01f) {
            float w1 = MathHelper.sin(t * 9.5f), w2 = MathHelper.sin(t * 7.3f + 1.3f);
            Pose flail = new Pose();
            flail.set(Bone.HEAD, -15, 0, 0);
            flail.set(Bone.CHEST, -8 + 6 * w2, 6 * w1, 0);
            flail.set(Bone.RIGHT_ARM, -110 + 55 * w1, 0, 62 + 15 * w2).set(Bone.RIGHT_FOREARM, 25 + 15 * w2, 0, 0);
            flail.set(Bone.LEFT_ARM, -110 - 55 * w1, 0, -62 + 15 * w2).set(Bone.LEFT_FOREARM, 25 - 15 * w2, 0, 0);
            flail.set(Bone.RIGHT_LEG, -40 + 32 * w2, 0, 8).set(Bone.RIGHT_SHIN, 70 - 30 * w2, 0, 0);
            flail.set(Bone.LEFT_LEG, -40 - 32 * w2, 0, -8).set(Bone.LEFT_SHIN, 70 + 30 * w2, 0, 0);
            for (Bone b : Bone.values()) {
                if (b == Bone.ROOT) continue;
                for (int ax = 0; ax < 3; ax++) o.set(b, ax, MathHelper.lerp(fear * 0.85f, o.get(b, ax), flail.get(b, ax)));
            }
            rKnee = MathHelper.lerp(fear * 0.85f, rKnee, flail.get(Bone.RIGHT_SHIN, Pose.PITCH));
            lKnee = MathHelper.lerp(fear * 0.85f, lKnee, flail.get(Bone.LEFT_SHIN, Pose.PITCH));
        }

        // Landing: sink, with the legs bending just enough to keep the feet down (simple leg IK).
        float sink = land * 4.5f;
        o.offset[1] += sink;
        float a = (float) Math.toDegrees(Math.acos(MathHelper.clamp(1 - sink / 12f, -1, 1)));
        add(o, Bone.RIGHT_LEG, Pose.PITCH, -a);
        add(o, Bone.LEFT_LEG, Pose.PITCH, -a);
        rKnee += 2 * a;
        lKnee += 2 * a;
        add(o, Bone.CHEST, Pose.PITCH, land * 22);
        add(o, Bone.RIGHT_ARM, Pose.PITCH, -land * 18);
        add(o, Bone.LEFT_ARM, Pose.PITCH, -land * 18);
        add(o, Bone.RIGHT_ARM, Pose.ROLL, land * 12);
        add(o, Bone.LEFT_ARM, Pose.ROLL, -land * 12);

        o.set(Bone.RIGHT_SHIN, Pose.PITCH, rKnee);
        o.set(Bone.LEFT_SHIN, Pose.PITCH, lKnee);

        // Parkour takes the body over (the springs carry it in and out smoothly).
        Parkour.View pv = Parkour.view(p);
        // Up out of a slide: a short, clean rise into the stride (no lurch forward, no arms flung out from
        // the run's speed-up catching the body still low).
        if (pv.mode() == Parkour.Mode.SLIDE) s.slideOut = SLIDE_OUT;
        else if (s.slideOut > 0) s.slideOut = Math.max(0, s.slideOut - dt);
        if (pv.mode() == Parkour.Mode.NONE && s.slideOut > 0 && ground) {
            s.accFwd *= 0.2f;
            s.accSide *= 0.2f;
            float k = 1 - s.slideOut / SLIDE_OUT;
            Pose drive = new Pose();
            drive.set(Bone.CHEST, 14, 0, 0).set(Bone.HEAD, -8, 0, 0);
            drive.set(Bone.RIGHT_ARM, -34, 0, 7).set(Bone.RIGHT_FOREARM, 72, 0, 0);
            drive.set(Bone.LEFT_ARM, 22, 0, -7).set(Bone.LEFT_FOREARM, 58, 0, 0);
            drive.set(Bone.RIGHT_LEG, -24, 0, 2).set(Bone.RIGHT_SHIN, 30, 0, 0);
            drive.set(Bone.LEFT_LEG, 12, 0, -2).set(Bone.LEFT_SHIN, 24, 0, 0);
            Pose rise = Pose.lerp(slidePose(0.6f), drive, ease(Math.min(1, k / 0.45f)));
            Pose mixed = Pose.lerp(o, rise, 1 - ease(MathHelper.clamp((k - 0.35f) / 0.65f, 0, 1)));
            mixed.gait = o.gait;
            return mixed;
        }
        if (pv.mode() != Parkour.Mode.NONE) {
            Pose stand = new Pose();
            float k = pv.progress();
            Pose want;
            float weight = 1;
            switch (pv.mode()) {
                case VAULT -> {
                    int vk = pv.side();
                    if (vk == Parkour.VAULT_FLIP) {
                        want = flipVault(k);
                    } else if (vk == Parkour.VAULT_LEAP || vk == Parkour.VAULT_LEAP_L) {
                        want = strideLeap(k);
                        if (vk == Parkour.VAULT_LEAP_L) want = mirror(want);
                    } else if (vk == Parkour.VAULT_KONG) {
                        // A dive over on both hands: arms out ahead, hands down on the top, knees tucked
                        // through between them, then opened out to land running.
                        Pose dive = new Pose();
                        dive.set(Bone.ROOT, 18, 0, 0).set(Bone.CHEST, 22, 0, 0).set(Bone.HEAD, -18, 0, 0);
                        dive.set(Bone.RIGHT_ARM, -150, 0, 8).set(Bone.LEFT_ARM, -150, 0, -8);
                        dive.set(Bone.RIGHT_FOREARM, 8, 0, 0).set(Bone.LEFT_FOREARM, 8, 0, 0);
                        dive.set(Bone.RIGHT_LEG, 24, 0, 4).set(Bone.LEFT_LEG, 30, 0, -4);
                        dive.set(Bone.RIGHT_SHIN, 30, 0, 0).set(Bone.LEFT_SHIN, 40, 0, 0);
                        Pose tuck = new Pose();
                        tuck.set(Bone.ROOT, 24, 0, 0).set(Bone.CHEST, 30, 0, 0).set(Bone.HEAD, -12, 0, 0);
                        tuck.set(Bone.RIGHT_ARM, -70, 0, 10).set(Bone.LEFT_ARM, -70, 0, -10);
                        tuck.set(Bone.RIGHT_LEG, -110, 0, 6).set(Bone.LEFT_LEG, -104, 0, -6);
                        tuck.set(Bone.RIGHT_SHIN, 120, 0, 0).set(Bone.LEFT_SHIN, 126, 0, 0);
                        want = k < 0.28f ? Pose.lerp(new Pose(), dive, ease(k / 0.28f))
                            : k < 0.6f ? Pose.lerp(dive, tuck, ease((k - 0.28f) / 0.32f))
                            : Pose.lerp(tuck, vaultOpen(), ease(Math.min(1, (k - 0.6f) / 0.32f)));
                    } else if (vk == Parkour.VAULT_STEP) {
                        // Up onto it running: a hand down on the edge, the lead foot up onto the top and
                        // driving off it, the other coming through into the next stride.
                        Pose step = new Pose();
                        step.set(Bone.CHEST, 24, 0, 0).set(Bone.HEAD, -8, 0, 0);
                        step.set(Bone.RIGHT_ARM, -55, 0, 12).set(Bone.LEFT_ARM, 30, 0, -14);
                        step.set(Bone.LEFT_LEG, -92, 0, -4).set(Bone.LEFT_SHIN, 104, 0, 0);
                        step.set(Bone.RIGHT_LEG, 22, 0, 4).set(Bone.RIGHT_SHIN, 46, 0, 0);
                        Pose drive = new Pose();
                        drive.set(Bone.CHEST, 14, 0, 0);
                        drive.set(Bone.RIGHT_ARM, -40, 0, 8).set(Bone.LEFT_ARM, 25, 0, -8);
                        drive.set(Bone.LEFT_LEG, 18, 0, -3).set(Bone.LEFT_SHIN, 16, 0, 0);
                        drive.set(Bone.RIGHT_LEG, -70, 0, 3).set(Bone.RIGHT_SHIN, 80, 0, 0);
                        want = k < 0.35f ? Pose.lerp(new Pose(), step, ease(k / 0.35f))
                            : Pose.lerp(step, drive, ease(Math.min(1, (k - 0.35f) / 0.45f)));
                    } else {
                        // Over on one hand: the hand goes down on it, the legs swing through over it to
                        // the side, open to land. (Right or left hand, turn about.)
                        Pose swing = Presets.VAULT.copy();
                        swing.set(Bone.RIGHT_LEG, Pose.PITCH, -72);
                        swing.set(Bone.LEFT_LEG, Pose.PITCH, -58);
                        swing.set(Bone.RIGHT_SHIN, Pose.PITCH, 28);
                        swing.set(Bone.LEFT_SHIN, Pose.PITCH, 40);
                        swing.set(Bone.ROOT, Pose.PITCH, -8);
                        swing.set(Bone.CHEST, Pose.PITCH, 6);
                        if (k < 0.3f) want = Pose.lerp(new Pose(), Presets.VAULT, ease(k / 0.3f));
                        else if (k < 0.68f) want = Pose.lerp(Presets.VAULT, swing, ease((k - 0.3f) / 0.38f));
                        else want = Pose.lerp(swing, vaultOpen(), ease(Math.min(1, (k - 0.68f) / 0.32f)));
                        if (vk == Parkour.VAULT_LEFT) want = mirror(want);
                    }
                    weight = k > 0.88f ? MathHelper.clamp((1.05f - k) / 0.17f, 0, 1) : 1;
                    if (vk < Parkour.VAULT_FLIP)
                        want.offset[1] += (vk == Parkour.VAULT_STEP ? 1.0f : Parkour.vaultRail(p) ? 0f : 2.2f) * MathHelper.sin(MathHelper.PI * Math.min(1, k / 0.9f)); // carried a little lower over it
                }
                case SPLAT -> {
                    // Slammed flat against it, back to it: arched into it, arms thrown out against it, the
                    // head lolling; then the body slumps down it until it's sat at its foot, dazed.
                    s.splatSit += ((p.isOnGround() ? 1 : 0) - s.splatSit) * Math.min(1, dt * 3);
                    want = splatShape(pv.secs(), smooth(s.splatSit));
                }
                case SLIDE -> {
                    float in = smooth(Math.min(1, pv.secs() / 0.15f));
                    want = Pose.lerp(new Pose(), slidePose(pv.secs()), in);
                }
                case HANG, CORNER -> want = Presets.HANG;
                case RUNUP -> want = Presets.runUp(pv.phase());
                case HOP -> {
                    // Wind up (coil, leaning away from the leap), then stretch out for the next lip.
                    // Sideways: the leading hand reaches out for the far lip, the other trails lower until
                    // the first has caught. Upwards: stretch out tall, arms high, legs long beneath.
                    if (pv.side() == 3) {
                        // Off a roof in a slide: still down in it as the body whips round, then the arms
                        // reach up into the catch.
                        // Off a roof in a slide: up out of it at once as the body turns (no lying back
                        // through the turn), the arms already going up for the edge; the hands then close on
                        // their places on it (see Parkour.hands) and hold there.
                        // (Held up off the wall through the spin: tipped a touch back, not leant into it.)
                        Pose spin = Presets.REACH.copy();
                        spin.set(Bone.ROOT, -12, 0, 0).set(Bone.CHEST, -14, 0, 0);
                        want = k < 0.3f ? Pose.lerp(slidePose(0.6f), spin, ease(k / 0.3f)) : Pose.lerp(spin, Presets.REACH, ease(MathHelper.clamp((k - 0.75f) / 0.25f, 0, 1)));
                        break;
                    }
                    float wind = Parkour.hopWindShare();
                    Pose coil = Presets.coil(-pv.side());
                    Pose fly = pv.side() != 0 ? Presets.sideReach(pv.side()) : Presets.REACH;
                    want = k < wind ? Pose.lerp(Presets.HANG, coil, ease(k / wind)) : Pose.lerp(coil, fly, ease(Math.min(1, (k - wind) / 0.35f)));
                    // Sinking onto straight-ish arms before the spring (the hands stay on the lip).
                    if (k < wind) want.offset[1] += 2.5f * ease(k / wind);
                }
                case LAND -> {
                    // A caught landing: in hard, wobbling (more the rougher it was), then easing back up.
                    float r = pv.rough();
                    float sway = MathHelper.sin(pv.secs() * (11 + 6 * r)) * (0.4f + r) * (1 - k);
                    want = Presets.caught(r, sway);
                    weight = k < 0.12f ? k / 0.12f : 1 - MathHelper.clamp((k - 0.55f) / 0.45f, 0, 1);
                    if (Parkour.landKind(pv.side()) != Parkour.LAND_CAUGHT) weight = 0; // a roll, a scramble or the spider catch: drawn over the springs (see landing)
                }
                case FACEPLANT -> {
                    // Down on the face, a bounce, lie there a beat, push up onto a knee and stand.
                    if (k < 0.18f) want = Pose.lerp(new Pose(), Presets.SPLAT, ease(k / 0.18f));
                    else if (k < 0.55f) {
                        want = Presets.SPLAT.copy();
                        float b = MathHelper.sin(MathHelper.PI * MathHelper.clamp((k - 0.18f) / 0.12f, 0, 1)) * 6;
                        want.set(Bone.ROOT, Pose.PITCH, want.get(Bone.ROOT, Pose.PITCH) - b);
                    } else if (k < 0.8f) want = Pose.lerp(Presets.SPLAT, Presets.KNEEL, ease((k - 0.55f) / 0.25f));
                    else want = Pose.lerp(Presets.KNEEL, new Pose(), ease((k - 0.8f) / 0.2f));
                }
                case PULL -> want = pv.side() == Parkour.OVER ? overWall(k, stand, Parkour.overDrop(p)) : pullUp(pv.side(), k, stand);
                case MANTLE -> want = pv.side() == Parkour.OVER ? overWall(Math.min(1, 0.3f + k * 0.7f), stand, Parkour.overDrop(p))
                    : k < 0.5f ? Pose.lerp(Presets.PULL, Presets.KNEE, k / 0.5f) : Pose.lerp(Presets.KNEE, stand, (k - 0.5f) / 0.5f);
                default -> want = k < 0.5f ? Pose.lerp(Presets.PULL, Presets.KNEE, k / 0.5f) : Pose.lerp(Presets.KNEE, stand, (k - 0.5f) / 0.5f);
            }
            Pose mixed = Pose.lerp(o, want, MathHelper.clamp(weight, 0, 1));
            mixed.gait = o.gait;
            return mixed;
        }
        return o;
    }

    /**
     * Slammed flat against a wall, back to it: arched into it, arms thrown out against it, the head
     * lolling; slumped (sit 0..1) down it until it's sat at its foot, dazed. (Players and dummies alike.)
     */
    static Pose splatShape(float secs, float sit) {
        float slam = 1 - MathHelper.clamp(secs / 0.25f, 0, 1);
        Pose pin = new Pose();
        pin.set(Bone.CHEST, -8 - 10 * slam, 0, 0).set(Bone.HEAD, 24 - 18 * slam, 8, 6);
        pin.set(Bone.RIGHT_ARM, 14, 0, 58 + 14 * slam).set(Bone.LEFT_ARM, 10, 0, -62 - 14 * slam);
        pin.set(Bone.RIGHT_FOREARM, 24, 0, 0).set(Bone.LEFT_FOREARM, 30, 0, 0);
        pin.set(Bone.RIGHT_LEG, 6, 0, 6).set(Bone.LEFT_LEG, -4, 0, -8);
        pin.set(Bone.RIGHT_SHIN, 14, 0, 0).set(Bone.LEFT_SHIN, 22, 0, 0);
        Pose slump = new Pose();
        slump.set(Bone.CHEST, 18, 0, 0).set(Bone.HEAD, 34, 12, 8);
        slump.set(Bone.RIGHT_ARM, -8, 0, 26).set(Bone.LEFT_ARM, -12, 0, -22);
        slump.set(Bone.RIGHT_FOREARM, 28, 0, 0).set(Bone.LEFT_FOREARM, 34, 0, 0);
        slump.set(Bone.RIGHT_LEG, -82, 6, 14).set(Bone.LEFT_LEG, -74, -6, -12);
        slump.set(Bone.RIGHT_SHIN, 64, 0, 0).set(Bone.LEFT_SHIN, 82, 0, 0);
        slump.offset[1] = 8.5f;
        Pose want = Pose.lerp(pin, slump, sit);
        want.offset[2] += 1.6f; // pressed back into it
        // A dazed sway (it's the head that's gone).
        want.set(Bone.HEAD, Pose.ROLL, want.get(Bone.HEAD, Pose.ROLL) + 6 * MathHelper.sin(secs * 3.1f));
        want.set(Bone.CHEST, Pose.ROLL, 3 * MathHelper.sin(secs * 2.3f + 1));
        return want;
    }

    /**
     * A run slide: down on the hip, the lead leg out straight along the ground, the other folded under, a
     * hand trailing on the floor and the other up for balance, a little shudder from the ground going by.
     */
    static Pose slidePose(float secs) {
        Pose sl = new Pose();
        // (Leant back far enough that the folded leg rides clear of the ground: its knee forward and up,
        // the foot tucked in under the other thigh, not dug in.)
        sl.set(Bone.ROOT, -50, 0, -8);
        sl.set(Bone.CHEST, 30, 0, 4).set(Bone.HEAD, 26, 0, 0);
        sl.set(Bone.RIGHT_LEG, -40, 2, 4).set(Bone.RIGHT_SHIN, 4, 0, 0);
        sl.set(Bone.LEFT_LEG, -62, 0, -22).set(Bone.LEFT_SHIN, 96, 0, 0);
        sl.set(Bone.RIGHT_ARM, -68, 0, 26).set(Bone.RIGHT_FOREARM, 26, 0, 0);
        sl.set(Bone.LEFT_ARM, 34, 0, -40).set(Bone.LEFT_FOREARM, 8, 0, 0);
        sl.offset[1] = 4f; // down low
        float sh = MathHelper.sin(secs * 38) * 1.5f * (1 - Math.min(1, secs / 1.2f));
        sl.set(Bone.LEFT_ARM, Pose.ROLL, sl.get(Bone.LEFT_ARM, Pose.ROLL) + sh);
        sl.set(Bone.HEAD, Pose.ROLL, sh * 0.6f);
        return sl;
    }

    /** Landing out of a vault: legs opening to take it, arms out. */
    /**
     * The flip vault: a step up onto the box's near edge, the lead knee driving up and the arms swinging up
     * and through, then over forwards round the waist, the lead leg out long and the other tucked under,
     * and opened out to land running.
     */
    private static Pose flipVault(float k) {
        Pose step = new Pose();
        step.set(Bone.CHEST, 18, 0, 0).set(Bone.HEAD, -6, 0, 0);
        step.set(Bone.RIGHT_ARM, 40, 0, 10).set(Bone.LEFT_ARM, 36, 0, -10);           // arms back, loading
        step.set(Bone.RIGHT_LEG, -88, 0, 3).set(Bone.RIGHT_SHIN, 96, 0, 0);            // the lead knee up
        step.set(Bone.LEFT_LEG, 20, 0, -3).set(Bone.LEFT_SHIN, 36, 0, 0);
        Pose air = new Pose();
        air.set(Bone.CHEST, 26, 0, 0).set(Bone.HEAD, -14, 0, 0);
        air.set(Bone.RIGHT_ARM, -132, 0, 22).set(Bone.LEFT_ARM, -128, 0, -22);         // swung up and through
        air.set(Bone.RIGHT_FOREARM, 30, 0, 0).set(Bone.LEFT_FOREARM, 30, 0, 0);
        air.set(Bone.RIGHT_LEG, -38, 0, 7).set(Bone.RIGHT_SHIN, 8, 0, 0);              // the lead leg out long
        air.set(Bone.LEFT_LEG, -104, 0, -6).set(Bone.LEFT_SHIN, 118, 0, 0);            // the other tucked
        Pose want;
        if (k < 0.18f) want = Pose.lerp(new Pose(), step, ease(k / 0.18f));
        else if (k < 0.34f) want = Pose.lerp(step, air, ease((k - 0.18f) / 0.16f));
        else if (k < 0.78f) want = air.copy();
        else want = Pose.lerp(air, vaultOpen(), ease(Math.min(1, (k - 0.78f) / 0.2f)));
        // Over forwards round the waist, starting off the step, all the way round by the landing.
        float turn = ease(MathHelper.clamp((k - 0.14f) / 0.68f, 0, 1));
        if (turn > 0 && turn < 1) Fight.tipAboutWaist(want, new Vector3f(1, 0, 0), 360 * turn);
        return want;
    }

    /**
     * The stride leap over a gap: off the last stride, the lead leg reaching far out ahead, the trail leg
     * stretched back behind, the arms swinging opposite (the far arm forward), held through the flight,
     * and the lead foot set down to run on.
     */
    private static Pose strideLeap(float k) {
        Pose leap = new Pose();
        leap.set(Bone.ROOT, 8, 0, 0).set(Bone.CHEST, 14, 4, 0).set(Bone.HEAD, -8, 0, 0);
        leap.set(Bone.RIGHT_LEG, -78, 0, 4).set(Bone.RIGHT_SHIN, 24, 0, 0);            // lead leg out
        leap.set(Bone.LEFT_LEG, 52, 0, -4).set(Bone.LEFT_SHIN, 62, 0, 0);              // trail leg back
        leap.set(Bone.LEFT_ARM, -70, 0, -12).set(Bone.LEFT_FOREARM, 34, 0, 0);         // the other arm forward
        leap.set(Bone.RIGHT_ARM, 46, 0, 14).set(Bone.RIGHT_FOREARM, 22, 0, 0);
        Pose reach = leap.copy();                                                       // reaching for the landing
        reach.set(Bone.RIGHT_LEG, -52, 0, 4).set(Bone.RIGHT_SHIN, 30, 0, 0);
        reach.set(Bone.LEFT_LEG, 18, 0, -4).set(Bone.LEFT_SHIN, 70, 0, 0);
        if (k < 0.2f) return Pose.lerp(new Pose(), leap, ease(k / 0.2f));
        if (k < 0.6f) return leap;
        if (k < 0.85f) return Pose.lerp(leap, reach, ease((k - 0.6f) / 0.25f));
        return Pose.lerp(reach, new Pose(), ease((k - 0.85f) / 0.15f));
    }

    private static Pose vaultOpen() {
        Pose open = new Pose();
        open.set(Bone.RIGHT_LEG, Pose.PITCH, -24);
        open.set(Bone.LEFT_LEG, Pose.PITCH, -12);
        open.set(Bone.RIGHT_SHIN, Pose.PITCH, 30);
        open.set(Bone.LEFT_SHIN, Pose.PITCH, 22);
        open.set(Bone.RIGHT_ARM, Pose.PITCH, -35);
        open.set(Bone.LEFT_ARM, Pose.PITCH, -20);
        open.set(Bone.CHEST, Pose.PITCH, 10);
        return open;
    }

    /** The same shape the other way round (left for right). */
    static Pose mirror(Pose p) {
        Pose m = new Pose();
        for (Bone b : Bone.values()) {
            Bone o = switch (b) {
                case RIGHT_ARM -> Bone.LEFT_ARM;
                case LEFT_ARM -> Bone.RIGHT_ARM;
                case RIGHT_FOREARM -> Bone.LEFT_FOREARM;
                case LEFT_FOREARM -> Bone.RIGHT_FOREARM;
                case RIGHT_LEG -> Bone.LEFT_LEG;
                case LEFT_LEG -> Bone.RIGHT_LEG;
                case RIGHT_SHIN -> Bone.LEFT_SHIN;
                case LEFT_SHIN -> Bone.RIGHT_SHIN;
                default -> b;
            };
            m.set(o, p.get(b, Pose.PITCH), -p.get(b, Pose.YAW), -p.get(b, Pose.ROLL));
        }
        m.offset[0] = -p.offset[0];
        m.offset[1] = p.offset[1];
        m.offset[2] = p.offset[2];
        m.gait = p.gait;
        return m;
    }

    /**
     * Up onto a ledge from hanging, the way the catch left you:
     *  - 0: the pull. Chest to the lip, a knee up onto it, stood up.
     *  - 1 / -1 (caught on one hand, still swinging that way): the swing carried on up, the leg on that
     *    side swung up and hooked over the top, the body rolled up over it after the heel.
     *  - 2 (straight up off a fresh catch): a pop. The legs kick and tuck, the hips come up over the
     *    hands in one go and it lands crouched on top.
     */
    /**
     * Over a wall (k along Parkour's over path: up to 0.42, across to 0.76, down after): pulled up, the
     * weight pressed onto the hands on its top and a knee onto it; turned side-on, the lead leg swings over
     * and reaches down the far side while the trailing leg hooks over after it; the lead foot finds the
     * floor behind and the body comes down onto it and stands. drop: how far under its blocking height the
     * wall's top really is (the body sits down onto what's seen of it as it goes over).
     */
    private static Pose overWall(float k, Pose stand, float drop) {
        Pose press = new Pose();
        press.set(Bone.ROOT, 6, 0, 0).set(Bone.CHEST, 46, 0, 0).set(Bone.HEAD, 6, 0, 0);
        press.set(Bone.RIGHT_ARM, -28, 0, 16).set(Bone.RIGHT_FOREARM, 34, 0, 0).set(Bone.LEFT_ARM, -28, 0, -16).set(Bone.LEFT_FOREARM, 34, 0, 0);
        press.set(Bone.RIGHT_LEG, -104, 0, 10).set(Bone.RIGHT_SHIN, 118, 0, 0).set(Bone.LEFT_LEG, 8, 0, -4).set(Bone.LEFT_SHIN, 30, 0, 0);
        Pose straddle = new Pose();
        straddle.set(Bone.ROOT, 4, 34, -8).set(Bone.CHEST, 26, -10, 0).set(Bone.HEAD, 0, -24, 0);
        straddle.set(Bone.RIGHT_ARM, -22, 0, 22).set(Bone.RIGHT_FOREARM, 26, 0, 0).set(Bone.LEFT_ARM, -30, 0, -18).set(Bone.LEFT_FOREARM, 30, 0, 0);
        straddle.set(Bone.RIGHT_LEG, -58, 0, 28).set(Bone.RIGHT_SHIN, 22, 0, 0).set(Bone.LEFT_LEG, -92, 0, -30).set(Bone.LEFT_SHIN, 116, 0, 0);
        Pose step = new Pose();
        step.set(Bone.ROOT, 2, 18, -3).set(Bone.CHEST, 14, -6, 0).set(Bone.HEAD, -4, -14, 0);
        step.set(Bone.RIGHT_ARM, -12, 0, 18).set(Bone.RIGHT_FOREARM, 20, 0, 0).set(Bone.LEFT_ARM, -18, 0, -14).set(Bone.LEFT_FOREARM, 22, 0, 0);
        step.set(Bone.RIGHT_LEG, 12, 0, 8).set(Bone.RIGHT_SHIN, 8, 0, 0).set(Bone.LEFT_LEG, -70, 0, -22).set(Bone.LEFT_SHIN, 88, 0, 0);
        Pose w = k < 0.3f ? Pose.lerp(Presets.HANG, Presets.PULL, ease(k / 0.3f))
            : k < 0.45f ? Pose.lerp(Presets.PULL, press, ease((k - 0.3f) / 0.15f))
            : k < 0.62f ? Pose.lerp(press, straddle, ease((k - 0.45f) / 0.17f))
            : k < 0.8f ? Pose.lerp(straddle, step, ease((k - 0.62f) / 0.18f))
            : Pose.lerp(step, stand, ease((k - 0.8f) / 0.2f));
        // Seated down onto the top that's really seen while crossing it (the body moves over its blocking height).
        float seat = MathHelper.sin(MathHelper.PI * MathHelper.clamp((k - 0.4f) / 0.4f, 0, 1));
        w.offset[1] += drop * 16 * seat;
        return w;
    }

    private static Pose pullUp(int how, float k, Pose stand) {
        if (how == 1 || how == -1) {
            // Built for the right side; the left is its mirror.
            Pose swing = new Pose();
            swing.set(Bone.ROOT, 0, 0, -16).set(Bone.CHEST, 14, 0, 0);
            swing.set(Bone.RIGHT_LEG, -55, 0, 50).set(Bone.RIGHT_SHIN, 40, 0, 0);
            swing.set(Bone.LEFT_LEG, -18, 0, 22).set(Bone.LEFT_SHIN, 24, 0, 0);
            Pose hook = new Pose();
            hook.set(Bone.ROOT, 14, 0, -26).set(Bone.CHEST, 34, 0, 0).set(Bone.HEAD, 12, 0, 0);
            hook.set(Bone.RIGHT_LEG, -118, 0, 44).set(Bone.RIGHT_SHIN, 122, 0, 0);
            hook.set(Bone.LEFT_LEG, 12, 0, 6).set(Bone.LEFT_SHIN, 18, 0, 0);
            Pose knee = Presets.KNEE.copy();
            Pose w = k < 0.3f ? Pose.lerp(Presets.HANG, swing, ease(k / 0.3f))
                : k < 0.58f ? Pose.lerp(swing, hook, ease((k - 0.3f) / 0.28f))
                : k < 0.82f ? Pose.lerp(hook, knee, ease((k - 0.58f) / 0.24f))
                : Pose.lerp(knee, stand, ease((k - 0.82f) / 0.18f));
            return how < 0 ? mirror(w) : w;
        }
        if (how == 2) {
            Pose kick = new Pose();
            kick.set(Bone.CHEST, 18, 0, 0).set(Bone.HEAD, -6, 0, 0);
            kick.set(Bone.RIGHT_LEG, 20, 0, 3).set(Bone.LEFT_LEG, 26, 0, -3);
            kick.set(Bone.RIGHT_SHIN, 70, 0, 0).set(Bone.LEFT_SHIN, 64, 0, 0);
            Pose over = new Pose();
            over.set(Bone.ROOT, 10, 0, 0).set(Bone.CHEST, 50, 0, 0).set(Bone.HEAD, 10, 0, 0);
            over.set(Bone.RIGHT_LEG, -104, 0, 8).set(Bone.LEFT_LEG, -98, 0, -8);
            over.set(Bone.RIGHT_SHIN, 124, 0, 0).set(Bone.LEFT_SHIN, 120, 0, 0);
            over.set(Bone.RIGHT_ARM, -20, 0, 18).set(Bone.LEFT_ARM, -20, 0, -18);
            return k < 0.25f ? Pose.lerp(Presets.HANG, kick, ease(k / 0.25f))
                : k < 0.62f ? Pose.lerp(kick, over, ease((k - 0.25f) / 0.37f))
                : Pose.lerp(over, stand, ease((k - 0.62f) / 0.38f));
        }
        return k < 0.45f ? Pose.lerp(Presets.HANG, Presets.PULL, k / 0.45f)
            : k < 0.8f ? Pose.lerp(Presets.PULL, Presets.KNEE, (k - 0.45f) / 0.35f)
            : Pose.lerp(Presets.KNEE, stand, (k - 0.8f) / 0.2f);
    }

    // ---- Hanging: a real dangle, hands planted ----

    /** Where the hands hold from, in model pixels (between the hands, overhead), and the feet. */
    private static final Vector3f GRIP = new Vector3f(0, -10, -3), FEET = new Vector3f(0, Rig.FEET_Y, 0);
    /** Upper arm (shoulder to elbow) and forearm (elbow to the grip in the hand), model pixels. */
    private static final float UPPER = 4f, FORE = 6.5f;

    /**
     * While hanging the body is a pendulum under the hands: it swings in from the catch and bounces off
     * the wall, trails behind when you shuffle, and gets knocked swinging by hits. The legs hang a beat
     * behind the body. Then each arm is solved (shoulder and elbow) so the hand lands exactly on its
     * spot on the ledge, whatever the body is doing.
     */
    private static void hang(PlayerEntity p, float td, State s, float dt, Pose out) {
        Parkour.Mode mode = Parkour.view(p).mode();
        boolean hanging = mode == Parkour.Mode.HANG || mode == Parkour.Mode.CORNER;
        float body = MathHelper.lerpAngleDegrees(td, p.prevBodyYaw, p.bodyYaw);
        if (Parkour.onWall(p)) {
            // Face the wall, not the camera: turned round to it from however the body came at it (caught
            // from the side, the body comes round as it swings in), and smoothly round corners.
            if (Float.isNaN(s.wallFace)) s.wallFace = body + s.shown.get(Bone.ROOT, Pose.YAW);
            s.wallFace += MathHelper.wrapDegrees(Parkour.hangYaw(p) - s.wallFace) * Math.min(1, dt * 8);
            out.set(Bone.ROOT, Pose.YAW, s.shown.get(Bone.ROOT, Pose.YAW) + MathHelper.wrapDegrees(s.wallFace - body));
        } else s.wallFace = Float.NaN;
        if (hanging) {
            double yaw = Math.toRadians(Parkour.hangYaw(p));
            double rx = -Math.cos(yaw), rz = -Math.sin(yaw); // the wall's right, as you face it
            double vR = ((p.getX() - p.prevX) * rx + (p.getZ() - p.prevZ) * rz) * 20;
            if (dt > 0) s.accR += ((float) ((vR - s.hvR) / dt) - s.accR) * Math.min(1, dt * 12);
            s.hvR = (float) vR;
            if (!s.wasHang && mode == Parkour.Mode.HANG) {
                // The catch: the legs carry on in towards the wall (and on sideways after a leap), and
                // the body sags onto the arms before they take it.
                s.dp = 0;
                s.vp = -1.1f;
                float swing = Parkour.view(p).side() * (p == MinecraftClient.getInstance().player ? Parkour.catchSwing : 2.2f);
                // Caught on the move: already swinging on past the hand the instant it closes (not a beat later).
                s.vr = swing;
                s.dr = swing * 0.06f;
                s.lr = swing * 0.05f;
                s.lvr = swing * 0.8f;
                s.lp = s.lr = s.lvp = s.lvr = 0;
                s.sagV = 34;
            }
            if (p.hurtTime > s.lastHurt) {
                // Hit: knocked swinging away from where it came from.
                float a = (float) Math.toRadians(p.getDamageTiltYaw());
                s.vp += 2.4f * MathHelper.cos(a);
                s.vr += 2.4f * MathHelper.sin(a);
            }
            // Body: a pendulum from the hands (about half critically damped: a swing or two, then still).
            // Legs: a shorter pendulum from the hips, pushed by the body's swing, so they follow it.
            int steps = Math.max(1, (int) Math.ceil(dt / (1 / 240f)));
            float h = dt / steps, w2 = 16f, c = 4.2f, lw2 = 30f, lc = 6.5f, len = 1.9f;
            float drive = MathHelper.clamp(s.accR, -25, 25) / len;
            for (int i = 0; i < steps; i++) {
                float ap = -w2 * MathHelper.sin(s.dp) - c * s.vp;
                float ar = -w2 * MathHelper.sin(s.dr) - c * s.vr - drive;
                s.vp += ap * h;
                s.vr += ar * h;
                s.dp += s.vp * h;
                s.dr += s.vr * h;
                // The wall: feet can't swing through it; they bump off it.
                if (s.dp < -0.04f) {
                    s.dp = -0.04f;
                    if (s.vp < 0) s.vp = -s.vp * 0.3f;
                }
                s.dp = MathHelper.clamp(s.dp, -0.04f, 0.9f);
                s.dr = MathHelper.clamp(s.dr, -0.9f, 0.9f);
                s.lvp += (-lw2 * s.lp - lc * s.lvp - ap * 0.8f) * h;
                s.lvr += (-lw2 * s.lr - lc * s.lvr - ar * 0.8f) * h;
                s.lp = MathHelper.clamp(s.lp + s.lvp * h, -0.6f, 0.6f);
                s.lr = MathHelper.clamp(s.lr + s.lvr * h, -0.6f, 0.6f);
                s.sagV += (-70 * s.sag - 11 * s.sagV) * h;
                s.sag = MathHelper.clamp(s.sag + s.sagV * h, -1, 3);
            }
        } else {
            float k = (float) Math.exp(-dt * 10);
            s.dp *= k;
            s.dr *= k;
            s.lp *= k;
            s.lr *= k;
            s.sag *= k;
            s.sagV = 0;
            s.vp = s.vr = s.lvp = s.lvr = 0;
            s.accR = 0;
        }
        s.wasHang = hanging;
        s.lastHurt = p.hurtTime;
        out.offset[1] += s.sag;
        if (Math.abs(s.dp) + Math.abs(s.dr) + Math.abs(s.lp) + Math.abs(s.lr) > 1e-4f) {
            // Swing the body about the grip (keep the grip where it was).
            float pitch0 = out.get(Bone.ROOT, Pose.PITCH), roll0 = out.get(Bone.ROOT, Pose.ROLL), yaw0 = out.get(Bone.ROOT, Pose.YAW);
            float pitch1 = pitch0 + (float) Math.toDegrees(s.dp), roll1 = roll0 + (float) Math.toDegrees(s.dr);
            Vector3f arm = new Vector3f(GRIP).sub(FEET);
            Vector3f a0 = rot(roll0, yaw0, pitch0).transform(new Vector3f(arm));
            Vector3f a1 = rot(roll1, yaw0, pitch1).transform(new Vector3f(arm));
            out.set(Bone.ROOT, Pose.PITCH, pitch1);
            out.set(Bone.ROOT, Pose.ROLL, roll1);
            out.offset[0] += a0.x - a1.x;
            out.offset[1] += a0.y - a1.y;
            out.offset[2] += a0.z - a1.z;
            // The legs follow the body a beat late; the knees give a little as they swing.
            float lp = (float) Math.toDegrees(s.lp), lr = (float) Math.toDegrees(s.lr);
            for (Bone b : new Bone[] {Bone.RIGHT_LEG, Bone.LEFT_LEG}) {
                out.set(b, Pose.PITCH, out.get(b, Pose.PITCH) + lp);
                out.set(b, Pose.ROLL, out.get(b, Pose.ROLL) + lr);
            }
            float give = Math.min(25, Math.abs(lp) * 0.6f);
            out.set(Bone.RIGHT_SHIN, Pose.PITCH, out.get(Bone.RIGHT_SHIN, Pose.PITCH) + give);
            out.set(Bone.LEFT_SHIN, Pose.PITCH, out.get(Bone.LEFT_SHIN, Pose.PITCH) + give);
        }
        float weight = Parkour.handWeight(p);
        Vec3d[] ideal = weight > 0 ? Parkour.hands(p, td) : null;
        if (ideal == null) {
            s.plant = null;
            return;
        }
        Vec3d[] hands = Parkour.exactHands(p) ? ideal : step(s, ideal, dt);
        Vec3d pos = p.getLerpedPos(td);
        Matrix4f frame = armFrame(out).invert();
        reach(out, Bone.RIGHT_ARM, Bone.RIGHT_FOREARM, new Vector3f(-5, 2, 0), toModel(hands[0], pos, body), frame, weight);
        reach(out, Bone.LEFT_ARM, Bone.LEFT_FOREARM, new Vector3f(5, 2, 0), toModel(hands[1], pos, body), frame, weight);
    }

    /**
     * Hand over hand: a hand stays planted until its spot has moved on a bit, then reaches over to the new
     * spot in a quick little arc. One hand at a time, the one that's furthest behind first.
     */
    private static Vec3d[] step(State s, Vec3d[] ideal, float dt) {
        if (s.plant == null) {
            s.plant = new Vec3d[] {ideal[0], ideal[1]};
            s.stepFrom = new Vec3d[2];
            s.stepT[0] = s.stepT[1] = -1;
        }
        Vec3d[] shown = new Vec3d[2];
        boolean busy = s.stepT[0] >= 0 || s.stepT[1] >= 0;
        if (!busy) {
            int far = s.plant[0].squaredDistanceTo(ideal[0]) >= s.plant[1].squaredDistanceTo(ideal[1]) ? 0 : 1;
            if (s.plant[far].squaredDistanceTo(ideal[far]) > 0.15 * 0.15) {
                s.stepFrom[far] = s.plant[far];
                s.stepT[far] = 0;
            }
        }
        for (int i = 0; i < 2; i++) {
            if (s.stepT[i] >= 0) {
                s.stepT[i] += dt / 0.13f;
                float k = Math.min(1, s.stepT[i]);
                float e = k * k * (3 - 2 * k);
                Vec3d v = s.stepFrom[i].lerp(ideal[i], e);
                shown[i] = v.add(0, 0.07 * MathHelper.sin(MathHelper.PI * k), 0);
                if (k >= 1) {
                    s.plant[i] = ideal[i];
                    s.stepT[i] = -1;
                }
            } else {
                // A planted hand stays put on the edge (only drifting if the spot itself jumps far away).
                if (s.plant[i].squaredDistanceTo(ideal[i]) > 0.6 * 0.6) s.plant[i] = ideal[i];
                shown[i] = s.plant[i];
            }
        }
        return shown;
    }

    private static Quaternionf rot(float rollDeg, float yawDeg, float pitchDeg) {
        return new Quaternionf().rotationZYX((float) Math.toRadians(rollDeg), (float) Math.toRadians(yawDeg), (float) Math.toRadians(pitchDeg));
    }

    /** A point in the world, in this player's model pixels (undoing the renderer's turn, flip and scale). */
    static Vector3f toModel(Vec3d w, Vec3d pos, float bodyYaw) {
        Vector3f v = new Vector3f((float) (w.x - pos.x), (float) (w.y - pos.y), (float) (w.z - pos.z));
        new Quaternionf().rotationY((float) Math.toRadians(-(180 - bodyYaw))).transform(v);
        v.x = -v.x;
        v.y = -v.y;
        v.div(0.9375f);
        v.y += 1.501f;
        return v.mul(16);
    }

    /** The arms' parent frame: the body's offset, lean and chest bend (as Rig applies them), in pixels. */
    static Matrix4f armFrame(Pose p) {
        Matrix4f m = new Matrix4f().translate(p.offset[0], p.offset[1], p.offset[2]);
        m.translate(0, Rig.FEET_Y, 0).rotate(rot(p.get(Bone.ROOT, Pose.ROLL), p.get(Bone.ROOT, Pose.YAW), p.get(Bone.ROOT, Pose.PITCH))).translate(0, -Rig.FEET_Y, 0);
        m.translate(0, Rig.WAIST_Y, 0).rotate(rot(p.get(Bone.CHEST, Pose.ROLL), p.get(Bone.CHEST, Pose.YAW), p.get(Bone.CHEST, Pose.PITCH))).translate(0, -Rig.WAIST_Y, 0);
        return m;
    }

    /**
     * Two-bone IK: the shoulder and elbow angles that put the hand on target. The elbow bend comes from
     * the distance (law of cosines), then the shoulder turns the bent arm onto the target. Out of reach,
     * the arm points straight at it.
     */
    /** As reach, with the elbow pointing towards pole (in the arm's parent frame) instead of hanging down. */
    static void reach(Pose out, Bone arm, Bone fore, Vector3f shoulder, Vector3f target, Matrix4f invFrame, float weight, Vector3f pole) {
        solve(out, arm, fore, shoulder, target, invFrame, weight, UPPER, FORE, -1, (float) Math.toRadians(-90), pole);
    }

    static void reach(Pose out, Bone arm, Bone fore, Vector3f shoulder, Vector3f target, Matrix4f invFrame, float weight) {
        // Elbows hang down and a little back and out, like a relaxed arm's do.
        Vector3f pole = new Vector3f(Math.signum(shoulder.x) * 0.3f, 1, 0.45f);
        solve(out, arm, fore, shoulder, target, invFrame, weight, UPPER, FORE, -1, (float) Math.toRadians(-90), pole);
    }

    /**
     * Two-bone IK without flips: the bend comes from the reach (law of cosines); the limb is then turned
     * from a reference (arms forward, legs down) onto the target by the shortest rotation, so it moves
     * smoothly through every direction instead of jumping where angles wrap. sign: -1 elbows bend
     * forward, +1 knees bend back.
     */
    private static void solve(Pose out, Bone upper, Bone lower, Vector3f root, Vector3f target, Matrix4f inv, float weight, float l1, float l2, float sign, float basePitch, Vector3f pole) {
        Vector3f d = inv.transformPosition(new Vector3f(target)).sub(root);
        float n = d.length();
        if (n < 1e-3f || weight <= 0) return;
        float dist = MathHelper.clamp(n, Math.abs(l1 - l2) + 0.2f, l1 + l2 - 0.05f);
        float cosIn = MathHelper.clamp((l1 * l1 + l2 * l2 - dist * dist) / (2 * l1 * l2), -1, 1);
        float bend = (float) (Math.PI - Math.acos(cosIn));
        Vector3f h = new Vector3f(0, l1 + l2 * MathHelper.cos(bend), sign * l2 * MathHelper.sin(bend));
        Quaternionf base = new Quaternionf().rotationX(basePitch);
        Vector3f hb = base.transform(new Vector3f(h)).normalize();
        Vector3f axis = new Vector3f(d).div(n);
        Quaternionf q = new Quaternionf().rotationTo(hb, axis).mul(base);
        // Then twist the bent limb about the reach line until the elbow (or knee) points the natural
        // way, instead of wherever the shortest turn happened to leave it. Which way the joint points is
        // taken from the limb's own bend direction (defined even with the limb straight, where the
        // joint's position alone says nothing and the twist would flip from frame to frame).
        Vector3f bendRef = base.transform(new Vector3f(0, 0, -sign));
        bendRef.sub(new Vector3f(hb).mul(bendRef.dot(hb)));
        Vector3f ep = q.transform(bendRef);
        ep.sub(new Vector3f(axis).mul(ep.dot(axis)));
        Vector3f pp = new Vector3f(pole).sub(new Vector3f(axis).mul(pole.dot(axis)));
        // A pole along the limb itself (a knee asked to point forward on a leg kicking forward) says
        // nothing either: there the joint is drawn to point up instead, blended in smoothly.
        float pl = pole.length();
        if (pl > 1e-4f) {
            float alone = MathHelper.clamp(1 - pp.length() / (pl * 0.5f), 0, 1);
            if (alone > 0) {
                Vector3f up = new Vector3f(0, -1, 0).sub(new Vector3f(axis).mul(-axis.y));
                if (up.lengthSquared() < 1e-4f) up = new Vector3f(0, 0, -1).sub(new Vector3f(axis).mul(-axis.z));
                pp.add(up.normalize().mul(alone * pl));
            }
        }
        if (ep.lengthSquared() > 1e-6f && pp.lengthSquared() > 1e-4f) {
            float ang = (float) Math.atan2(axis.dot(new Vector3f(ep).cross(pp)), ep.dot(pp));
            q = new Quaternionf().rotationAxis(ang, axis).mul(q);
        }
        Vector3f e = new org.joml.Matrix3f().set(q).getEulerAnglesZYX(new Vector3f());
        float pd = (float) Math.toDegrees(e.x), yd = (float) Math.toDegrees(e.y), rd = (float) Math.toDegrees(e.z), bd = (float) Math.toDegrees(bend);
        // The same turn can be written two ways (pitch+180, 180-yaw, roll+180). Use the one nearer the
        // arm's current angles, and blend the short way round: blending between the two ways would swing
        // the arm through its other side (arms crossing on a fast catch).
        float cp = out.get(upper, Pose.PITCH), cy = out.get(upper, Pose.YAW), cr = out.get(upper, Pose.ROLL);
        float ap = pd + 180, ay = 180 - yd, ar = rd + 180;
        float d1 = Math.abs(MathHelper.wrapDegrees(pd - cp)) + Math.abs(MathHelper.wrapDegrees(yd - cy)) + Math.abs(MathHelper.wrapDegrees(rd - cr));
        float d2 = Math.abs(MathHelper.wrapDegrees(ap - cp)) + Math.abs(MathHelper.wrapDegrees(ay - cy)) + Math.abs(MathHelper.wrapDegrees(ar - cr));
        // Fully driven (weight 1), the angles are always written the one standard way, so whatever is
        // layered on after (an authored shape, a tuck) means the same thing every frame.
        if (weight < 1 && d2 < d1) {
            pd = ap;
            yd = ay;
            rd = ar;
        }
        out.set(upper, cp + MathHelper.wrapDegrees(pd - cp) * weight, cy + MathHelper.wrapDegrees(yd - cy) * weight, cr + MathHelper.wrapDegrees(rd - cr) * weight);
        out.set(lower, MathHelper.lerp(weight, out.get(lower, Pose.PITCH), bd), 0, 0);
    }

    /**
     * Close to a wall in front (walking up to it, or jumping up against it) the hands come up and press
     * flat against it, elbows bending the closer you get. Starts within about a block. Side on to a wall,
     * the arm on that side rests its hand on it and the body keeps clear of it instead of sinking in.
     */
    private static void touch(PlayerEntity p, float td, State s, float dt, Pose out) {
        boolean free = Parkour.view(p).mode() == Parkour.Mode.NONE && !p.isSwimming() && !p.hasVehicle()
            && !p.getAbilities().flying && !p.isSleeping() && !p.isSpectator() && !p.isInSneakingPose()
            && !Cover.covering(p); // (in cover the hands are the cover's: leading along the wall, not pressed to it)
        Vec3d pos = p.getLerpedPos(td);
        float yaw = MathHelper.lerpAngleDegrees(td, p.prevHeadYaw, p.headYaw);
        float body = MathHelper.lerpAngleDegrees(td, p.prevBodyYaw, p.bodyYaw);
        double fx = -Math.sin(Math.toRadians(yaw)), fz = Math.cos(Math.toRadians(yaw));
        double y = pos.y + (p.isOnGround() ? 1.2 : 1.4);
        float k = 1 - (float) Math.exp(-dt * 9);

        // Front.
        // Other bodies count like walls (bumping into someone, the hands come up onto them), except
        // in a fight, when the hands are busy.
        boolean bodies = !Fight.engagedOf(p);
        double hit = free ? near(probe(p, pos.x, pos.z, fx, fz, y, 0.3, 1.2), bodies ? body(p, pos, fx, fz, y, 1.2) : -1) : -1;
        float want = hit < 0 ? 0 : MathHelper.clamp((float) (1.15 - hit) / 0.55f, 0, 1); // reacts a little sooner
        s.wallW += (want - s.wallW) * k;
        if (hit >= 0) s.wallHit = hit;

        // Sides, across the body (its own facing, so the shoulders are where the probe is).
        double bx = -Math.sin(Math.toRadians(body)), bz = Math.cos(Math.toRadians(body));
        double rx = -bz, rz = bx; // the body's right
        double sy = pos.y + 1.3;
        for (int i = 0; i < 2; i++) {
            double sx = i == 0 ? rx : -rx, sz = i == 0 ? rz : -rz;
            double h = free ? near(probe(p, pos.x, pos.z, sx, sz, sy, 0.22, 0.85), bodies ? body(p, pos, sx, sz, sy, 0.85) : -1) : -1;
            float sw = h < 0 ? 0 : MathHelper.clamp((float) (0.85 - h) / 0.36f, 0, 1);
            s.sideW[i] += (sw - s.sideW[i]) * k;
            if (h >= 0) s.sideHit[i] = h;
        }
        if (s.wallW < 0.01f && s.sideW[0] < 0.01f && s.sideW[1] < 0.01f) return;

        // Keep the shoulder (and the arm on it) out of a wall at the side: lean the whole body clear.
        for (int i = 0; i < 2; i++) {
            float w = smooth(s.sideW[i]);
            double push = Math.min(0.05, Math.max(0, 0.36 - s.sideHit[i])) * w; // just off it: hug the wall, don't stand off
            if (push < 1e-4) continue;
            double sx = i == 0 ? rx : -rx, sz = i == 0 ? rz : -rz;
            Vector3f d = toModel(pos.add(-sx * push, 0, -sz * push), pos, body).sub(toModel(pos, pos, body));
            out.offset[0] += d.x;
            out.offset[2] += d.z;
        }
        Matrix4f frame = armFrame(out).invert();
        Vector3f rs = new Vector3f(-5, 2, 0), ls = new Vector3f(5, 2, 0);

        // Both hands on the wall in front, shoulder width apart.
        float fw = smooth(s.wallW);
        if (fw > 0.01f) {
            double frx = -Math.cos(Math.toRadians(yaw)), frz = -Math.sin(Math.toRadians(yaw));
            double d = s.wallHit - 0.03;
            Vec3d base = new Vec3d(pos.x + fx * d, y, pos.z + fz * d);
            reach(out, Bone.RIGHT_ARM, Bone.RIGHT_FOREARM, rs, toModel(base.add(frx * 0.24, 0, frz * 0.24), pos, body), frame, fw);
            reach(out, Bone.LEFT_ARM, Bone.LEFT_FOREARM, ls, toModel(base.add(-frx * 0.24, 0, -frz * 0.24), pos, body), frame, fw);
        }
        // A guiding hand on the wall beside you: out ahead of the shoulder at chest height, fingertips
        // resting on the surface, the elbow easy.
        for (int i = 0; i < 2; i++) {
            float w = smooth(s.sideW[i]) * (1 - 0.6f * fw);
            if (w < 0.01f) continue;
            double sx = i == 0 ? rx : -rx, sz = i == 0 ? rz : -rz;
            double d = Math.max(0.28, s.sideHit[i] - 0.02);
            Vec3d hand = new Vec3d(pos.x + sx * d + bx * 0.42, pos.y + 1.18, pos.z + sz * d + bz * 0.42);
            if (i == 0) reach(out, Bone.RIGHT_ARM, Bone.RIGHT_FOREARM, rs, toModel(hand, pos, body), frame, w);
            else reach(out, Bone.LEFT_ARM, Bone.LEFT_FOREARM, ls, toModel(hand, pos, body), frame, w);
        }
    }

    /** The nearer of two probe results (-1 is none). */
    private static double near(double a, double b) {
        if (a < 0) return b;
        if (b < 0) return a;
        return Math.min(a, b);
    }

    /** How far along (dx, dz) from pos at height y another body's side is (players, dummies), up to max; -1 if none. */
    private static double body(PlayerEntity p, Vec3d pos, double dx, double dz, double y, double max) {
        double best = -1;
        for (net.minecraft.entity.Entity e : p.getWorld().getOtherEntities(p, p.getBoundingBox().expand(max + 0.5))) {
            if (!(e instanceof net.minecraft.entity.LivingEntity l) || !l.isAlive() || e.isSpectator()) continue;
            if (!(e instanceof PlayerEntity) && !(e instanceof net.pglol.kata.Dummy)) continue;
            var b = e.getBoundingBox();
            if (y < b.minY || y > b.maxY) continue;
            // Where the line across the ground enters the box (slab test in x and z).
            double t0 = 0, t1 = max;
            double[] o = {pos.x, pos.z}, d = {dx, dz}, lo = {b.minX, b.minZ}, hi = {b.maxX, b.maxZ};
            boolean miss = false;
            for (int i = 0; i < 2 && !miss; i++) {
                if (Math.abs(d[i]) < 1e-6) {
                    if (o[i] < lo[i] || o[i] > hi[i]) miss = true;
                    continue;
                }
                double a = (lo[i] - o[i]) / d[i], c = (hi[i] - o[i]) / d[i];
                t0 = Math.max(t0, Math.min(a, c));
                t1 = Math.min(t1, Math.max(a, c));
                if (t0 > t1) miss = true;
            }
            if (!miss && (best < 0 || t0 < best)) best = t0;
        }
        return best;
    }

    private static float smooth(float x) {
        x = MathHelper.clamp(x, 0, 1);
        return x * x * (3 - 2 * x);
    }

    /** How far along (dx, dz) from (x, z) at height y the first solid block is, between from and to; -1 if none. */
    private static double probe(PlayerEntity p, double x, double z, double dx, double dz, double y, double from, double to) {
        for (double d = from; d <= to; d += 0.03) {
            double cx = x + dx * d, cz = z + dz * d;
            if (!p.getWorld().isSpaceEmpty(new net.minecraft.util.math.Box(cx - 0.02, y - 0.15, cz - 0.02, cx + 0.02, y + 0.15, cz + 0.02))) return d;
        }
        return -1;
    }

    // ---- the feet on the ground that's really under them ----

    /** Per body: the ground under each foot (smoothed, blocks against the feet), the hips' drop, and how much of it shows. */
    private static final java.util.Map<Integer, float[]> GROUND = new java.util.HashMap<>();
    private static final float PX = 16 / 0.9375f; // model pixels to a block (the model is drawn at 15/16)

    /**
     * Standing or walking on ground that isn't flat (a step, a kerb, a stair, a slab, the edge of a
     * ledge): each foot finds the real surface under it, the hips sink to let the lower foot reach its
     * ground, and the other knee bends to keep its foot on the higher one. On flat ground it does nothing
     * at all (every other layer's legs stay as they were drawn), and the knees keep pointing the way the
     * pose had them. It stays out of anything that owns the legs (a climb, a ladder, a kick, a landing, a
     * ragdoll, flying, swimming, a ride).
     */
    static void ground(net.minecraft.entity.LivingEntity e, float td, float dt, Pose out, boolean free) {
        float[] g = GROUND.computeIfAbsent(e.getId(), k -> new float[4]);
        if (GROUND.size() > 256) GROUND.clear();
        boolean on = free && e.isOnGround() && !e.isClimbing() && !e.isSwimming() && !e.hasVehicle() && !e.isSleeping()
            && Ragdoll.of(e) == null && !(e instanceof PlayerEntity pl && pl.getAbilities().flying);
        // A step taken in one go (up or down stairs): the body shown easing over it, the feet planted on the
        // steps meanwhile (the ground below is judged from where the body is shown).
        float step = e instanceof PlayerEntity pe ? Steps.offset(pe, td) : 0;
        if (Math.abs(step) > 1e-3) out.offset[1] += step * PX;
        g[3] += ((on ? 1 : 0) - g[3]) * Math.min(1, dt * (on ? 8 : 14));
        if (g[3] < 0.01f) {
            g[0] = g[1] = g[2] = 0;
            return;
        }
        Vec3d pos = e.getLerpedPos(td).add(0, -step, 0);
        float by = MathHelper.lerpAngleDegrees(td, e.prevBodyYaw, e.bodyYaw);
        Vector3f[] j = Ragdoll.joints(out);
        int[] feet = {Ragdoll.RF, Ragdoll.LF};
        float[] lift = new float[2];
        float k = 1 - (float) Math.exp(-dt * 22); // (quick: the foot is on it as soon as it's there)
        for (int i = 0; i < 2; i++) {
            Vec3d fw = Ragdoll.toWorld(j[feet[i]], pos, by);
            // The whole sole, not a point under the middle of it: toe, heel and both sides, the foot
            // standing on the highest of them (it reacts the moment any of it is over the step or edge).
            double fx = -Math.sin(Math.toRadians(by)), fz = Math.cos(Math.toRadians(by)), rx = -fz, rz = fx;
            double top = Double.NaN;
            for (double[] o : new double[][] {{0, 0}, {0.16, 0}, {-0.13, 0}, {0.05, 0.09}, {0.05, -0.09}}) {
                double t = groundAt(e.getWorld(), fw.x + fx * o[0] + rx * o[1], fw.z + fz * o[0] + rz * o[1], pos.y + 0.55, pos.y - 0.8);
                if (!Double.isNaN(t) && (Double.isNaN(top) || t > top)) top = t;
            }
            // Nothing under it within reach (the foot out over an edge): it goes down a little for it.
            float want = Double.isNaN(top) ? -0.3f : (float) MathHelper.clamp(top - pos.y, -0.55, 0.55);
            lift[i] = Rig.FEET_Y - j[feet[i]].y - out.offset[1]; // how far the foot is up off the ground in the pose
            // A foot finds its ground when it's put down; swinging through, its toe crossing step edges
            // doesn't jerk it back and forth: it only lifts to clear what's higher ahead.
            boolean planted = lift[i] < 1.6f;
            if (!planted) want = Math.max(want, g[i]);
            g[i] += (want - g[i]) * (want > g[i] ? k : k * 0.6f);
        }
        // The hips go down to let the lower foot stand on its ground (more for a foot carrying weight than one swinging).
        float drop = 0;
        for (int i = 0; i < 2; i++) {
            float planted = MathHelper.clamp(1 - lift[i] / 3f, 0, 1);
            drop = Math.max(drop, -g[i] * (0.45f + 0.55f * planted));
        }
        drop = Math.min(drop, 0.45f);
        g[2] += (drop - g[2]) * k;
        float w = g[3];
        float flat = Math.abs(g[0]) + Math.abs(g[1]) + g[2];
        if (flat < 0.02f) return; // flat ground: nothing to do, nothing touched
        float sink = g[2] * PX * w;
        out.offset[1] += sink;
        Matrix4f inv = Ragdoll.rootFrame(out).invert();
        Vector3f[] hips = {new Vector3f(-1.9f, 12, 0), new Vector3f(1.9f, 12, 0)};
        Bone[] legs = {Bone.RIGHT_LEG, Bone.LEFT_LEG}, shins = {Bone.RIGHT_SHIN, Bone.LEFT_SHIN};
        int[] knees = {Ragdoll.RK, Ragdoll.LK};
        for (int i = 0; i < 2; i++) {
            float lw = w * MathHelper.clamp((Math.abs(g[i]) + g[2]) / 0.06f, 0, 1);
            if (lw < 0.01f) continue;
            // Where the foot goes: as high over its own ground as the pose had it over flat ground.
            Vector3f target = new Vector3f(j[feet[i]]).sub(0, g[i] * PX * w, 0);
            // The knee points where the pose had it pointing (a stance, a side step), in the root's frame.
            Vector3f kneeR = inv.transformPosition(new Vector3f(j[knees[i]]).add(0, sink, 0));
            Vector3f footR = inv.transformPosition(new Vector3f(j[feet[i]]).add(0, sink, 0));
            Vector3f pole = new Vector3f(kneeR).sub(new Vector3f(hips[i]).add(footR).mul(0.5f));
            if (pole.lengthSquared() < 0.04f) pole.set(Math.signum(hips[i].x) * 0.15f, 0, -1);
            solve(out, legs[i], shins[i], hips[i], target, inv, lw, 6, 6, 1, 0, pole.normalize());
        }
    }

    /** The top of what a foot at (x, z) stands on, between top and bottom (blocks); NaN if nothing. */
    private static double groundAt(net.minecraft.world.World w, double x, double z, double top, double bottom) {
        net.minecraft.util.math.BlockPos.Mutable m = new net.minecraft.util.math.BlockPos.Mutable();
        int bx = MathHelper.floor(x), bz = MathHelper.floor(z);
        double fx = x - bx, fz = z - bz;
        for (int yy = MathHelper.floor(top); yy >= MathHelper.floor(bottom); yy--) {
            m.set(bx, yy, bz);
            var st = w.getBlockState(m);
            if (st.isAir()) continue;
            double best = Double.NaN;
            for (net.minecraft.util.math.Box b : st.getCollisionShape(w, m).getBoundingBoxes()) {
                // (A foot is a few pixels wide: a hair of give round the edges of what it stands on.)
                if (fx < b.minX - 0.06 || fx > b.maxX + 0.06 || fz < b.minZ - 0.06 || fz > b.maxZ + 0.06) continue;
                double t = yy + b.maxY;
                if (t <= top + 1e-3 && t >= bottom && (Double.isNaN(best) || t > best)) best = t;
            }
            if (!Double.isNaN(best)) return best;
        }
        return Double.NaN;
    }

    /** Two-bone IK for a leg (thigh and shin, 6 pixels each; the knee bends backwards). */
    /** A leg driven to a target (a kick), the knee pointing towards pole (in the root frame). */
    static void kickLeg(Pose out, Bone leg, Bone shin, Vector3f hip, Vector3f target, Matrix4f invFrame, float weight, Vector3f pole) {
        solve(out, leg, shin, hip, target, invFrame, weight, 6, 6, 1, 0, pole);
    }

    /**
     * One leg's side step at u (0..1 round the cycle): {how far out it is the way they're going (degrees
     * of roll), how lifted (0..1)}. The first half it's lifted and swings from behind to ahead; the
     * second half it's planted and the body carrying on makes it slide back under.
     */
    private static float[] sideStep(float u, float reach) {
        if (u < 0.5f) {
            float k = u / 0.5f;
            float e = k * k * (3 - 2 * k);
            return new float[] {-reach + 2 * reach * e, MathHelper.sin(MathHelper.PI * k)};
        }
        float k = (u - 0.5f) / 0.5f;
        return new float[] {reach - 2 * reach * k, 0};
    }

    static void stride(Pose out, Bone leg, Bone shin, Vector3f hip, Vector3f target, Matrix4f invFrame) {
        solve(out, leg, shin, hip, target, invFrame, 1, 6, 6, 1, 0, new Vector3f(Math.signum(hip.x) * 0.15f, 0, -1));
    }

    /** A steady random number in -1..1 for each step. */
    private static float jitter(int step) {
        int x = step * 0x9E3779B1;
        x ^= x >>> 15;
        x *= 0x85EBCA6B;
        x ^= x >>> 13;
        return ((x & 0xFFFF) / 32767.5f) - 1;
    }

    private static float ease(float x) {
        x = MathHelper.clamp(x, 0, 1);
        return x * x * (3 - 2 * x);
    }

    /**
     * Flying (creative, or any player flying about in it): the body follows where it's really going. Still,
     * it hangs upright in the air, floating, limbs loose. Going forward it tips over into the flight, flat out
     * at speed with one fist driving ahead and the other arm swept back along the body, legs trailing
     * together; it banks into turns and sideways moves, rears back slowing or going backwards, rises
     * upright with the arms down and pulls the knees up dropping. Pitch and bank ride springs (a little
     * overshoot and settle), so a stop, a turn or a burst of speed carries through the body.
     */
    private static void fly(PlayerEntity p, float td, State s, float dt, Pose out) {
        MinecraftClient mc = MinecraftClient.getInstance();
        boolean me = mc.player != null && p.getId() == mc.player.getId();
        boolean flying = Fight.flying(p);
        if (p.isSpectator() || p.isFallFlying() || p.hasVehicle()) flying = false;
        s.flyW = approach(s.flyW, flying ? 1 : 0, dt * (flying ? 4 : 6));
        if (s.flyW < 0.005f) {
            s.flyV = null;
            return;
        }
        Vec3d v = new Vec3d(p.getX() - p.prevX, p.getY() - p.prevY, p.getZ() - p.prevZ);
        if (s.flyV == null) s.flyV = v;
        Vec3d was = s.flyV;
        s.flyV = s.flyV.lerp(v, 1 - Math.exp(-dt * 7));
        Vec3d acc = s.flyV.subtract(was).multiply(1 / Math.max(dt, 1e-3)); // blocks/tick per second
        s.flyT += dt;
        float by = MathHelper.lerpAngleDegrees(td, p.prevBodyYaw, p.bodyYaw);
        Vec3d f = Vec3d.fromPolar(0, by), r = new Vec3d(-f.z, 0, f.x);
        double fw = s.flyV.dotProduct(f), sd = s.flyV.dotProduct(r), up = s.flyV.y;
        double aF = acc.dotProduct(f);
        float go = (float) MathHelper.clamp(fw / 0.6, 0, 1);          // forward, 0..1 (flat out at sprint-flying)
        float back = (float) MathHelper.clamp(-fw / 0.3, 0, 1);       // backing away
        float rise = (float) MathHelper.clamp(up / 0.4, 0, 1), drop = (float) MathHelper.clamp(-up / 0.4, 0, 1);
        float ease = go * go * (3 - 2 * go);
        // Diving: the body follows the line of the flight down, head first (and up, climbing).
        double hsF = Math.max(0.02, fw);
        float path = (float) Math.toDegrees(Math.atan2(-up, hsF)); // 0 level, + down, - up
        // Sinking straight down (not flying on): feet first, and as the ground comes up, ready to land on it.
        float sink = drop * (1 - ease);
        float near = 0;
        if (sink > 0.05f) {
            for (double d = 0; d <= 3; d += 0.25)
                if (!p.getWorld().isSpaceEmpty(p, p.getBoundingBox().offset(0, -d - 0.05, 0))) {
                    near = (float) (1 - d / 3);
                    break;
                }
        }
        // Pitch: over into the flight going forward (along its line up or down), rearing back slowing or
        // backing off; feet first sinking, the hips going back a touch as the ground comes up.
        float pitchT = MathHelper.clamp(84f + path * 0.85f, 0, 165) * ease - 22f * back + 10f * near * sink
            + (float) MathHelper.clamp(aF * 5, -14, 14); // a burst leans in, braking rears up
        rise *= (1 - ease);
        drop = sink;
        // Bank into a turn and into a sideways move.
        float bankT = MathHelper.clamp(-s.yawRate * 0.11f * (0.3f + go), -42, 42) + (float) MathHelper.clamp(-sd / 0.35 * 24, -30, 30);
        // Springs (a touch under-damped: the body carries through a stop or a turn, then settles).
        float k = 55, c = 2 * 0.72f * (float) Math.sqrt(k);
        s.flyPitchV += (k * (pitchT - s.flyPitch) - c * s.flyPitchV) * dt;
        s.flyPitch += s.flyPitchV * dt;
        s.flyRollV += (k * (bankT - s.flyRoll) - c * s.flyRollV) * dt;
        s.flyRoll += s.flyRollV * dt;
        float w = s.flyW;
        float t = s.flyT;
        float hover = 1 - Math.max(go, Math.max(back, Math.max(rise, drop)));
        Pose f2 = new Pose();
        f2.set(Bone.ROOT, s.flyPitch, 0, s.flyRoll);
        // The head holds its look ahead along the flight (up as the body goes flat).
        f2.set(Bone.HEAD, -s.flyPitch * 0.78f, 0, -s.flyRoll * 0.3f);
        f2.set(Bone.CHEST, 4 * hover - 6 * go, 0, 0);
        // Arms: loose and a little out hovering (a slow float in them); at speed one fist out ahead, the
        // other swept back; rising, both down by the sides; dropping, out for balance.
        float sway = MathHelper.sin(t * 1.7f) * 4 * hover;
        float rP = MathHelper.lerp(ease, 12 + sway, -172) * (1 - rise * (1 - ease)) + rise * (1 - ease) * 18;
        float lP = MathHelper.lerp(ease, 10 - sway, 26) * (1 - rise * (1 - ease)) + rise * (1 - ease) * 22;
        float out1 = 16 * hover + 24 * drop + 6 * rise;
        rP -= 25 * near * drop;
        lP -= 25 * near * drop;
        f2.set(Bone.RIGHT_ARM, rP - 8 * drop, 0, out1 + 3 * ease);
        f2.set(Bone.LEFT_ARM, lP - 8 * drop, 0, -out1 - 10 * ease);
        f2.set(Bone.RIGHT_FOREARM, MathHelper.lerp(ease, 22, 4), 0, 0);
        f2.set(Bone.LEFT_FOREARM, MathHelper.lerp(ease, 24, 12), 0, 0);
        // Legs: hanging loose and a touch apart hovering (one a little bent, drifting); trailing straight
        // and together at speed (a flutter in them); knees up dropping; forward backing away.
        float drift = MathHelper.sin(t * 1.3f + 1) * 5 * hover;
        float flutter = MathHelper.sin(t * 9f) * 2.5f * ease;
        // (Sinking: legs long beneath, a little apart; bending to take the ground as it comes up.)
        float land = near * drop;
        f2.set(Bone.RIGHT_LEG, -6 * hover + drift + 4 * ease + flutter - 4 * drop - 30 * land - 30 * back, 0, 5 * hover + 2 * ease + 6 * drop);
        f2.set(Bone.LEFT_LEG, -14 * hover - drift + 8 * ease - flutter - 8 * drop - 36 * land - 22 * back, 0, -5 * hover - 2 * ease - 6 * drop);
        f2.set(Bone.RIGHT_SHIN, 10 * hover + 6 * ease + 8 * drop + 50 * land + 20 * back, 0, 0);
        f2.set(Bone.LEFT_SHIN, 26 * hover + 14 * ease + 12 * drop + 58 * land + 28 * back, 0, 0);
        for (Bone b : new Bone[] {Bone.ROOT, Bone.HEAD, Bone.CHEST, Bone.RIGHT_ARM, Bone.LEFT_ARM, Bone.RIGHT_FOREARM, Bone.LEFT_FOREARM,
                Bone.RIGHT_LEG, Bone.LEFT_LEG, Bone.RIGHT_SHIN, Bone.LEFT_SHIN})
            out.set(b, MathHelper.lerp(w, out.get(b, Pose.PITCH), f2.get(b, Pose.PITCH)), MathHelper.lerp(w, out.get(b, Pose.YAW), f2.get(b, Pose.YAW)),
                MathHelper.lerp(w, out.get(b, Pose.ROLL), f2.get(b, Pose.ROLL)));
        // Floating: a slow rise and fall hovering.
        out.offset[1] += MathHelper.sin(t * 1.6f) * 0.9f * hover * w;
        out.gait = false;
    }

    private static final float SLIDE_OUT = 0.34f;

    private static float approach(float v, float target, float step) {
        return v < target ? Math.min(target, v + step) : Math.max(target, v - step);
    }

    private static void add(Pose p, Bone b, int axis, float deg) {
        p.set(b, axis, p.get(b, axis) + deg);
    }

    private static void add(Pose into, Pose from) {
        for (Bone b : Bone.values()) for (int a = 0; a < 3; a++) add(into, b, a, from.get(b, a));
        for (int k = 0; k < 3; k++) into.offset[k] += from.offset[k];
    }
}
