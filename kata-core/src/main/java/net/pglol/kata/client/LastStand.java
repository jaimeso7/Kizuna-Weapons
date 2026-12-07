package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.MathHelper;

/**
 * Low on life: you feel it. Under a quarter of your health your heart is heard (a double thump, faster the
 * lower you are) and the edges of the screen close in dark red on each beat, then ease off between them.
 */
public final class LastStand {
    private LastStand() {}

    private static long nextBeat;
    private static long beatAt, second;
    private static float secondVol;

    /** How close to the end (0 fine .. 1 nearly gone). */
    private static float danger(MinecraftClient mc) {
        if (mc.player == null || !mc.player.isAlive() || mc.player.isCreative() || mc.player.isSpectator()) return 0;
        float f = mc.player.getHealth() / Math.max(1, mc.player.getMaxHealth());
        return MathHelper.clamp((0.25f - f) / 0.2f, 0, 1);
    }

    static void tick(MinecraftClient mc) {
        float d = danger(mc);
        if (d <= 0 || mc.world == null) {
            nextBeat = 0;
            return;
        }
        long now = System.nanoTime();
        if (nextBeat == 0) nextBeat = now;
        if (second != 0 && now >= second) { // (the second, softer half of the beat)
            second = 0;
            mc.world.playSound(mc.player.getX(), mc.player.getY(), mc.player.getZ(), SoundEvents.BLOCK_NOTE_BLOCK_BASEDRUM.value(), SoundCategory.PLAYERS, secondVol, 0.45f, false);
        }
        if (now >= nextBeat) {
            beatAt = now;
            float bpm = 72 + 70 * d;
            nextBeat = now + (long) (60e9 / bpm);
            float vol = 0.35f + 0.45f * d;
            var p = mc.player;
            mc.world.playSound(p.getX(), p.getY(), p.getZ(), SoundEvents.BLOCK_NOTE_BLOCK_BASEDRUM.value(), SoundCategory.PLAYERS, vol, 0.5f, false);
            second = now + 150_000_000L;
            secondVol = vol * 0.6f;
        }
    }

    static void hud(DrawContext c) {
        MinecraftClient mc = MinecraftClient.getInstance();
        float d = danger(mc);
        if (d <= 0) return;
        float since = (System.nanoTime() - beatAt) / 1e9f;
        float pulse = (float) Math.exp(-since * 5);
        float strength = 0.25f + 0.45f * d + 0.3f * pulse * (0.5f + 0.5f * d);
        int w = c.getScaledWindowWidth(), h = c.getScaledWindowHeight();
        int rings = 14;
        float depth = Math.min(w, h) * (0.08f + 0.1f * d + 0.04f * pulse);
        for (int i = 0; i < rings; i++) {
            float t = i / (float) rings;
            int inset = (int) (depth * t);
            int band = Math.max(1, (int) (depth / rings) + 1);
            int a = (int) (MathHelper.clamp(strength * (1 - t) * (1 - t), 0, 1) * 170);
            if (a <= 0) continue;
            int col = a << 24 | 0x3A0006;
            c.fill(inset, inset, w - inset, inset + band, col);
            c.fill(inset, h - inset - band, w - inset, h - inset, col);
            c.fill(inset, inset + band, inset + band, h - inset - band, col);
            c.fill(w - inset - band, inset + band, w - inset, h - inset - band, col);
        }
    }
}
