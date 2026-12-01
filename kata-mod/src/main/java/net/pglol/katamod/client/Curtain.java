package net.pglol.katamod.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.client.Ui;

/**
 * Transitions on screen, for anything that moves people while they're not looking (between rounds,
 * a teleport, into a cinematic):
 *  - 0 a fade: to black, held a beat, back
 *  - 1 shoji doors: two paper screens in dark frames slide shut from the sides, meet, and part again
 *  - 2 a veil: a soft dimming, for people watching from outside, so a jump in place isn't jarring
 * The middle of it is when the world moves behind it (the server times it that way).
 */
public final class Curtain {
    private Curtain() {}

    private static int kind = -1;
    private static long start;
    private static float secs;

    public static void play(int k, int ticks) {
        kind = k;
        start = System.nanoTime();
        secs = Math.max(0.3f, ticks / 20f);
    }

    /** How shut it is (0 open, 1 shut): in over the first third, held, out over the last third. */
    private static float shut(float u) {
        float x = u < 0.36f ? u / 0.36f : u < 0.62f ? 1 : 1 - (u - 0.62f) / 0.38f;
        x = MathHelper.clamp(x, 0, 1);
        return x * x * (3 - 2 * x);
    }

    public static void hud(DrawContext c) {
        if (kind < 0) return;
        float u = (System.nanoTime() - start) / 1e9f / secs;
        if (u >= 1) {
            kind = -1;
            return;
        }
        int w = c.getScaledWindowWidth(), h = c.getScaledWindowHeight();
        float k = shut(u);
        switch (kind) {
            case 0 -> c.fill(0, 0, w, h, Ui.alpha(0x07070A, k));
            case 2 -> c.fill(0, 0, w, h, Ui.alpha(0x07070A, 0.42f * k));
            default -> doors(c, w, h, k);
        }
    }

    /** Two shoji screens: dark wooden frames, a lattice (kumiko) over warm paper, meeting in the middle. */
    private static void doors(DrawContext c, int w, int h, float k) {
        int half = (w + 1) / 2;
        int reach = (int) (half * k);
        for (int side = 0; side < 2; side++) {
            int x0 = side == 0 ? reach - half : w - reach, x1 = x0 + half;
            c.fill(x0, 0, x1, h, 0xFFE9DFC8); // the paper
            // A warm light through it, brighter in the middle.
            c.fillGradient(x0, 0, x1, h / 2, 0x00000000, 0x22F2C46E);
            c.fillGradient(x0, h / 2, x1, h, 0x22F2C46E, 0x00000000);
            int frame = Math.max(3, w / 160), bar = Math.max(1, w / 420);
            int col = 0xFF2A1E16;
            // The lattice: a grid of thin bars, the cells taller than wide.
            int cols = 4, rows = 7;
            for (int i = 1; i < cols; i++) {
                int x = x0 + (half * i) / cols;
                c.fill(x - bar, 0, x + bar, h, col);
            }
            for (int j = 1; j < rows; j++) {
                int y = (h * j) / rows;
                c.fill(x0, y - bar, x1, y + bar, col);
            }
            // The frame round it, heavier; a recessed handle near the meeting edge.
            c.fill(x0, 0, x1, frame, col);
            c.fill(x0, h - frame, x1, h, col);
            c.fill(x0, 0, x0 + frame, h, col);
            c.fill(x1 - frame, 0, x1, h, col);
            int hx = side == 0 ? x1 - frame * 4 : x0 + frame * 3;
            c.fill(hx, h / 2 - frame * 2, hx + frame, h / 2 + frame * 2, 0xFF120C08);
        }
        // Shut: a sliver of shadow where they meet.
        if (k > 0.98f) c.fill(w / 2 - 1, 0, w / 2 + 1, h, 0xFF120C08);
    }
}
