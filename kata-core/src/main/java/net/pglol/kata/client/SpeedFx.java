package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.sound.MovingSoundInstance;
import net.minecraft.client.sound.SoundInstance;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.Util;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RotationAxis;
import net.minecraft.util.math.Vec3d;

/**
 * Speed you can feel: the faster your own body really moves (running flat out, a leap off a roof, a
 * swing let go, a long fall), the more the world rushes past. The view pushes out, wind roars in your
 * ears, streaks fly past the edges of the screen and the air buffets the camera. Walking about, none of it.
 */
public final class SpeedFx {
    private SpeedFx() {}

    /** 0 (still or walking) to 1 (flat out): eased up quickly, down more slowly. */
    private static float rush, rushPrev;
    private static Wind wind;
    private static final boolean STREAKS = false;

    static float rush(float td) {
        return MathHelper.lerp(td, rushPrev, rush);
    }

    public static void tick(MinecraftClient mc) {
        rushPrev = rush;
        var p = mc.player;
        if (p == null || mc.world == null || p.isSpectator() || p.getAbilities().flying || p.hasVehicle()) {
            rush = 0;
            return;
        }
        Vec3d v = p.getVelocity();
        // How fast the body really goes: across mostly, falling counts for a little less.
        double across = Math.hypot(p.getX() - p.prevX, p.getZ() - p.prevZ);
        double down = Math.max(0, p.prevY - p.getY());
        double sp = Math.max(across, Math.hypot(v.x, v.z)) + down * 0.6;
        float want = (float) MathHelper.clamp((sp - 0.24) / 0.5, 0, 1);
        if (p.isTouchingWater() || Parkour.view(p).mode() == Parkour.Mode.RAGDOLL) want *= 0.4f;
        rush += (want - rush) * (want > rush ? 0.08f : 0.1f); // builds over a second or so, never a slam
        if (rush > 0.12f && (wind == null || wind.isDone())) {
            wind = new Wind();
            mc.getSoundManager().play(wind);
        }
    }

    /** The field of view pushed out with the speed. */
    static float fov() {
        return (1 + 0.13f * rush * rush) * (1 + 0.12f * FlightFx.kick);
    }

    /** The air buffeting the camera at speed (yaw, pitch degrees), or null. */
    public static float[] buffet() {
        if (rush < 0.3f) return null;
        double t = Util.getMeasuringTimeMs() * 0.001;
        float a = (rush - 0.3f) * 0.07f; // the faintest tremor, never a shake
        return new float[] {
            (float) (Math.sin(t * 23.1) * 0.6 + Math.sin(t * 37.7) * 0.4) * a,
            (float) (Math.sin(t * 29.3) * 0.6 + Math.cos(t * 43.9) * 0.4) * a
        };
    }

    /** Streaks of air past the edges of the view, thicker and longer the faster you go. */
    public static void render(DrawContext c, RenderTickCounter tick) {
        if (!STREAKS) return; // (off: the speed is felt in the view, the air and the sound, not drawn on)
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.options.hudHidden) return;
        float r = rush(tick.getTickDelta(false));
        if (r < 0.2f) return;
        int w = c.getScaledWindowWidth(), h = c.getScaledWindowHeight();
        float cx = w / 2f, cy = h / 2f;
        float reach = (float) Math.hypot(cx, cy);
        long frame = Util.getMeasuringTimeMs() / 45; // a fresh set of streaks every few frames
        java.util.Random rng = new java.util.Random(frame * 7919L);
        int n = 10 + (int) (r * 26);
        float k = (r - 0.2f) / 0.8f;
        for (int i = 0; i < n; i++) {
            float ang = rng.nextFloat() * 360f;
            float start = reach * (0.62f + rng.nextFloat() * 0.18f);
            float len = reach * (0.12f + 0.3f * k) * (0.5f + rng.nextFloat());
            int alpha = (int) (255 * MathHelper.clamp(k * (0.18f + rng.nextFloat() * 0.25f), 0, 0.5f));
            if (alpha < 4) continue;
            c.getMatrices().push();
            c.getMatrices().translate(cx, cy, 0);
            c.getMatrices().multiply(RotationAxis.POSITIVE_Z.rotationDegrees(ang));
            int thick = rng.nextFloat() < 0.25f ? 2 : 1;
            c.fill((int) start, 0, (int) (start + len), thick, (alpha << 24) | 0xFFFFFF);
            c.getMatrices().pop();
        }
        // The edges of the view close in a touch.
        int va = (int) (70 * k);
        if (va > 2) {
            int band = Math.max(8, (int) (h * 0.08f));
            for (int i = 0; i < band; i++) {
                int a = (int) (va * (1 - i / (float) band));
                int col = (a << 24);
                c.fill(0, i, w, i + 1, col);
                c.fill(0, h - 1 - i, w, h - i, col);
            }
        }
    }

    /** The roar of the air, louder and higher the faster you go. */
    private static final class Wind extends MovingSoundInstance {
        Wind() {
            super(SoundEvents.ITEM_ELYTRA_FLYING, SoundCategory.PLAYERS, SoundInstance.createRandom());
            this.repeat = true;
            this.repeatDelay = 0;
            this.volume = 0.01f;
            this.relative = true;
        }

        @Override
        public void tick() {
            var p = MinecraftClient.getInstance().player;
            if (p == null || p.isRemoved()) {
                setDone();
                return;
            }
            this.x = 0;
            this.y = 0;
            this.z = 0;
            this.volume = Math.max(0.0f, (rush - 0.2f) * (rush - 0.2f) * 0.09f); // barely there: a breath of air past the ears at a flat-out run
            this.pitch = 0.7f + rush * 0.35f;
            if (rush < 0.08f) setDone();
        }

        @Override
        public boolean shouldAlwaysPlay() {
            return true;
        }
    }
}
