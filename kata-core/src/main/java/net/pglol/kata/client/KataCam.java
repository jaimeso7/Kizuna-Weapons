package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.Perspective;
import net.minecraft.util.Util;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

/**
 * The third-person camera (it replaces Minecraft's): over one shoulder, so you and whoever you're
 * fighting are both in view. Up in third person (behind) and whenever you're locked on; the swap key
 * moves it to the other shoulder. It rides a critically damped spring (it never snaps), trails your
 * speed a little, pulls in off walls instead of clipping, and looks at exactly what you're aiming at
 * so the middle of the screen is where your strike goes. (The same camera as the AoT mod's.)
 */
public final class KataCam {
    private KataCam() {}

    public record Cam(double x, double y, double z, float yaw, float pitch) { }

    /** The player's settings (the Camera screen), kept in config/kizuna/kata_camera.json. */
    public static final class Settings {
        public boolean thirdPerson = true, onLockOn = true;
        public float distance = 3.2f, side = 0.75f, height = 0.2f;
        /** 0 snappy .. 1 floaty. */
        public float smoothing = 0.45f;
        /** How far it trails your speed (0 none .. 1 a lot). */
        public float lag = 0.45f;
    }

    public static Settings cfg = new Settings();
    private static boolean loaded;

    private static java.nio.file.Path file() {
        return net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("kizuna").resolve("kata_camera.json");
    }

    static void load() {
        if (loaded) return;
        loaded = true;
        try {
            if (java.nio.file.Files.exists(file())) {
                Settings s = new com.google.gson.Gson().fromJson(java.nio.file.Files.readString(file()), Settings.class);
                if (s != null) cfg = s;
            }
        } catch (Exception ignored) { }
    }

    public static void save() {
        try {
            java.nio.file.Files.createDirectories(file().getParent());
            java.nio.file.Files.writeString(file(), new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(cfg));
        } catch (Exception ignored) { }
    }

    private static float sideNow = 1, sideWant = 1, weight;

    /** Which side of the fighter the camera sits (1: over the right shoulder, so they're on the left of the screen). */
    static float shoulderSign() {
        float s = cfg.side * sideNow;
        return s < 0 ? -1 : 1;
    }
    private static Vec3d offset, offsetVel = Vec3d.ZERO, velNow;
    private static double aimDist;
    private static long lastFrame;

    private static boolean want(MinecraftClient mc) {
        if (mc.player == null || mc.player.isSpectator() || mc.player.isSleeping()) return false;
        load();
        Perspective per = mc.options.getPerspective();
        if (per == Perspective.THIRD_PERSON_FRONT) return false;
        return (cfg.thirdPerson && per == Perspective.THIRD_PERSON_BACK) || (cfg.onLockOn && Fight.locked());
    }

    public static boolean active() {
        return weight > 0.001f;
    }

    static void tick(MinecraftClient mc) {
        if (KataClient.shoulderKey == null) return;
        while (KataClient.shoulderKey.wasPressed()) if (active()) sideWant = -sideWant;
    }

    /** This frame's camera, or null to leave Minecraft's. */
    /** The camera this frame: the shoulder camera, or the meditation framing over it while the menu's open. */
    private static float eyeNow = Float.NaN;
    /** How far back the camera's eased for momentum (blocks), and its lean off a wall. */
    static float zoomNow;
    private static Vec3d leanNow = Vec3d.ZERO;
    private static double camLen = Double.NaN;
    /** Holding on: the eye the view rides (smoothed), and how far the camera has dipped under what's held. */
    private static Vec3d calmEye;
    private static double dodgeNow;

    public static Cam camera(float td) {
        long now = Util.getMeasuringTimeMs();
        float dt = lastFrame == 0 ? 0.016f : MathHelper.clamp((now - lastFrame) / 1000f, 0.001f, 0.1f);
        lastFrame = now;
        momentum(MinecraftClient.getInstance().player, dt);
        return Meditate.camera(shoulder(td, dt), td, dt);
    }

    /** How far back the view eases for the move you're in (and, first person, how much wider it opens). */
    private static void momentum(net.minecraft.client.network.ClientPlayerEntity p, float dt) {
        // Momentum: the camera eases back (and leans off a wall you run along) the faster and bigger the move.
        float zoomWant = 0;
        Vec3d leanWant = Vec3d.ZERO;
        if (p == null) return;
        var pm = Parkour.view(p).mode();
        float rollWant = 0;
        if (Fight.wallRunning()) {
            zoomWant = 0.7f;
            leanWant = Fight.runWall().multiply(0.3);
            // The view tilts away from the wall you run along (which side it's on, as you face).
            float yr = p.getYaw() * MathHelper.RADIANS_PER_DEGREE;
            Vec3d right = new Vec3d(-MathHelper.cos(yr), 0, -MathHelper.sin(yr));
            rollWant = (float) (-Fight.runWall().dotProduct(right)) * 9f;
        } else if (Fight.clinging() || Fight.needling()) zoomWant = 1.1f;
        else if (pm == Parkour.Mode.VAULT) zoomWant = 0.8f;
        else if (pm == Parkour.Mode.SLIDE) zoomWant = 0.45f;
        else if (!p.isOnGround() && Move.mode == Move.Mode.RUN && p.getVelocity().horizontalLength() > 0.25) zoomWant = 0.8f;
        zoomNow += (zoomWant - zoomNow) * (1 - (float) Math.exp(-dt * (zoomWant > zoomNow ? 3.5f : 2f)));
        leanNow = leanNow.lerp(leanWant, 1 - Math.exp(-dt * 3));
        rollNow += (rollWant - rollNow) * (1 - (float) Math.exp(-dt * 4));
    }

    /** The camera's tilt (degrees), running along a wall. */
    private static float rollNow;

    public static float roll() {
        return rollNow;
    }

    private static Cam shoulder(float td, float dt) {
        MinecraftClient mc = MinecraftClient.getInstance();
        weight = MathHelper.clamp(weight + (want(mc) ? dt : -dt) / 0.32f, 0, 1);
        if (weight <= 0.001f || mc.player == null || mc.world == null) {
            offset = null;
            return null;
        }
        var p = mc.player;
        // The eye's height eased (crouching, sliding, crawling, getting up: the view drops and rises
        // smoothly, never in a step). A slide keeps it a little higher than a crawl.
        float eyeWant = Parkour.view(p).mode() == Parkour.Mode.SLIDE ? 0.95f : Cover.low() ? 1.05f + 0.45f * Cover.rise() : p.getStandingEyeHeight();
        if (Float.isNaN(eyeNow)) eyeNow = eyeWant;
        eyeNow += (eyeWant - eyeNow) * (1 - (float) Math.exp(-dt * 7));
        Vec3d eye = p.getLerpedPos(td).add(0, eyeNow - Steps.offset(p, td), 0); // (eased over each step, not popped up it)
        // Holding on (a chain, bars, a rope): the view rides a calm average of the body, not every sway of
        // it back and forth under the hands.
        boolean holding = Rigging.active();
        // (Only hanging, where the body swings under the hands: on the move along it, running on it, the
        // view stays with you.)
        if (Rigging.of(p) == Rigging.Mode.HANG) {
            if (calmEye == null) calmEye = eye;
            calmEye = calmEye.lerp(eye, 1 - Math.exp(-dt * 4));
            Vec3d lag = calmEye.subtract(eye);
            if (lag.length() > 0.35) calmEye = eye.add(lag.normalize().multiply(0.35)); // trailing a little, never left behind
            eye = calmEye;
        } else calmEye = null;
        float yaw = p.getYaw(td), pitch = p.getPitch(td);
        Vec3d fwd = Vec3d.fromPolar(pitch, yaw);
        float yr = yaw * MathHelper.RADIANS_PER_DEGREE;
        Vec3d right = new Vec3d(-MathHelper.cos(yr), 0, -MathHelper.sin(yr));
        Vec3d up = right.crossProduct(fwd).normalize();
        // Running along a wall on the camera's side: it pans over to the other shoulder (where the view is
        // open) for the run, and back after.
        float sideEff = sideWant;
        if (Fight.wallRunning() && right.multiply(cfg.side * sideWant).dotProduct(Fight.runWall().multiply(-1)) > 0.3) sideEff = -sideWant;
        // In cover: over the shoulder on the side the wall opens to (where there's something to see).
        float cs = Cover.cameraSide(right);
        if (cs != 0) sideEff = cs * Math.signum(cfg.side == 0 ? 1 : cfg.side);
        sideNow += (sideEff - sideNow) * (1 - (float) Math.exp(-dt * (sideEff != sideWant || Math.abs(sideNow - sideWant) > 0.05f ? 4 : 10)));
        Vec3d want = up.multiply(cfg.height).add(right.multiply(cfg.side * sideNow)).subtract(fwd.multiply(cfg.distance + zoomNow)).add(leanNow)
            .add(Cover.cameraLean(right)); // peeking round an end: the view leans out with you
        // Trailing your speed (smoothed, so a knock or a boost doesn't jerk the view).
        Vec3d vel = p.getVelocity();
        velNow = velNow == null ? vel : velNow.lerp(vel, 1 - Math.exp(-dt * 8));
        Vec3d trail = velNow.multiply(-cfg.lag * 2.2);
        if (trail.length() > 1.4) trail = trail.normalize().multiply(1.4);
        want = want.add(trail);
        if (offset == null) {
            offset = want;
            offsetVel = Vec3d.ZERO;
        }
        float omega = MathHelper.lerp(cfg.smoothing, 28f, 7f);
        int steps = Math.max(1, (int) Math.ceil(dt * omega / 0.25f));
        float h = dt / steps;
        for (int i = 0; i < steps; i++) {
            Vec3d acc = offset.subtract(want).multiply(-omega * omega).subtract(offsetVel.multiply(2 * omega));
            offsetVel = offsetVel.add(acc.multiply(h));
            offset = offset.add(offsetVel.multiply(h));
        }
        Vec3d off = offset.subtract(want);
        if (off.lengthSquared() > 4) {
            offset = want.add(off.normalize().multiply(2));
            offsetVel = offsetVel.multiply(0.3);
        }
        if (!Double.isFinite(offset.x) || !Double.isFinite(offset.y) || !Double.isFinite(offset.z)) {
            offset = want;
            offsetVel = Vec3d.ZERO;
        }
        // Off walls (and chains, bars, anything thin): pull in along the line from your head to the camera,
        // far enough that nothing is ever inside the view; in at once (no clipping), back out gently.
        Vec3d pivot = eye.add(up.multiply(Math.max(0, cfg.height) * 0.5));
        Vec3d target = eye.add(offset);
        // Hanging under a chain looking down, the camera behind and above would have the chain between it
        // and you: it dips under it instead (eased) rather than being pulled into your head.
        double dodgeWant = 0;
        if (holding) {
            for (double drop = 0; drop <= 1.6; drop += 0.2) {
                Vec3d t2 = target.add(0, -drop, 0);
                var h2 = mc.world.raycast(new RaycastContext(pivot, t2, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, p));
                if (h2.getType() == HitResult.Type.MISS) {
                    dodgeWant = drop;
                    break;
                }
            }
        }
        dodgeNow += (dodgeWant - dodgeNow) * (1 - Math.exp(-dt * 5));
        target = target.add(0, -dodgeNow, 0);
        Vec3d d = target.subtract(pivot);
        double len = Math.max(0.01, d.length());
        double ok = len;
        var hit = mc.world.raycast(new RaycastContext(pivot, target, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, p));
        if (hit.getType() != HitResult.Type.MISS) ok = Math.max(0.2, hit.getPos().distanceTo(pivot) - 0.3);
        // Nothing within a hand of the lens either (a chain passing right by it).
        for (int i = 0; i < 8; i++) {
            Vec3d c = pivot.add(d.multiply(ok / len));
            if (mc.world.isSpaceEmpty(new net.minecraft.util.math.Box(c.x - 0.18, c.y - 0.18, c.z - 0.18, c.x + 0.18, c.y + 0.18, c.z + 0.18))) break;
            ok = Math.max(0.2, ok - 0.25);
        }
        camLen = Double.isNaN(camLen) || ok < camLen ? ok : camLen + (ok - camLen) * (1 - Math.exp(-dt * 4));
        target = pivot.add(d.multiply(camLen / len));
        float k = weight * weight * (3 - 2 * weight);
        Vec3d pos = eye.lerp(target, k);
        // Looking at exactly what you're aiming at (only the depth eases).
        var aimHit = p.raycast(64, td, false);
        double hitDist = aimHit.getType() == HitResult.Type.MISS ? 64 : aimHit.getPos().distanceTo(eye);
        if (mc.crosshairTarget instanceof net.minecraft.util.hit.EntityHitResult eh) hitDist = Math.min(hitDist, eh.getPos().distanceTo(eye));
        aimDist = aimDist <= 0 ? hitDist : aimDist + (hitDist - aimDist) * (1 - (float) Math.exp(-dt * (hitDist < aimDist ? 14 : 5)));
        Vec3d aim = eye.add(fwd.multiply(Math.max(3, aimDist)));
        Vec3d to = aim.subtract(pos);
        float camYaw = yaw, camPitch = pitch;
        if (to.lengthSquared() > 4) {
            double hz = Math.sqrt(to.x * to.x + to.z * to.z);
            camYaw = MathHelper.lerpAngleDegrees(k, yaw, (float) (MathHelper.atan2(to.z, to.x) * MathHelper.DEGREES_PER_RADIAN) - 90f);
            camPitch = MathHelper.lerp(k, pitch, (float) -(MathHelper.atan2(to.y, hz) * MathHelper.DEGREES_PER_RADIAN));
        }
        return new Cam(pos.x, pos.y, pos.z, camYaw, camPitch);
    }
}
