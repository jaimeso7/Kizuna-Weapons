package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.Util;
import net.minecraft.util.math.MathHelper;

/**
 * What the game is called and how it looks while it loads. Kata Core alone: "Kata Core+", plain and dark.
 * The Kata server's mod makes it the full game: "Kata", in the interface's own ink, paper, gold and
 * vermilion, with the dojo's emblem. Also the window's title and icon.
 */
public final class KataBrand {
    private KataBrand() {}

    /** Set by the server's mod: the whole game is Kata. */
    public static boolean full;

    public static final int INK = 0xFF0F1012, INK2 = 0xFF17130F, PAPER = 0xFFF2ECE0, DIM = 0xFF8E887C, GOLD = 0xFFE0A64A, AKA = 0xFFC8342B;

    public static String windowTitle() {
        return full ? "Kata" : "Kata Core+";
    }

    private static int a(int col, float k) {
        return Ui.alpha(col & 0xFFFFFF, MathHelper.clamp(k, 0, 1) * ((col >>> 24) / 255f));
    }

    private static final String[] TIPS = {
        "LACING THE GLOVES", "SWEEPING THE MAT", "TYING THE BELT", "WARMING UP", "STRETCHING", "LIGHTING THE LANTERNS",
    };

    /**
     * The loading screen, over Minecraft's own (the same progress and the same fade, Kata's look): a, how
     * much of it shows; progress 0..1.
     */
    public static void splash(DrawContext c, float a, float progress) {
        Ui.batch(c, () -> splashIn(c, a, progress));
    }

    private static void splashIn(DrawContext c, float a, float progress) {
        int w = c.getScaledWindowWidth(), h = c.getScaledWindowHeight();
        if (a <= 0.001f) return;
        float t = Util.getMeasuringTimeMs() / 1000f;
        // The ground: ink, a little warmer towards the floor.
        c.fillGradient(0, 0, w, h, a(INK, a), a(INK2, a));
        float cx = w / 2f, cy = h / 2f - 10;
        if (full) {
            // The dojo's light: a soft vermilion band across the middle, brush-ended, breathing slowly.
            float breathe = 0.85f + 0.15f * MathHelper.sin(t * 1.4f);
            int bandH = Math.max(28, h / 9);
            for (int i = 0; i < 24; i++) {
                float k = 1 - Math.abs(i - 11.5f) / 12f;
                int x0 = (int) (w * i / 24f), x1 = (int) (w * (i + 1) / 24f) + 1;
                c.fill(x0, (int) (cy - bandH / 2f), x1, (int) (cy + bandH / 2f), a(AKA, a * 0.28f * k * k * breathe));
            }
            c.fill(0, (int) (cy + bandH / 2f), w, (int) (cy + bandH / 2f) + 1, a(GOLD, a * 0.25f));
            // Turning slowly behind the name: the emblem, four diamonds round a fifth.
            emblem(c, cx, cy, Math.min(w, h) * 0.32f, t * 0.9f, a(GOLD, a * 0.07f));
            // Embers rising.
            for (int i = 0; i < 26; i++) {
                float seed = i * 12.9898f;
                float sx = (MathHelper.sin(seed) * 0.5f + 0.5f) * w;
                float life = (t * (0.05f + 0.04f * ((i * 7) % 5) / 5f) + i * 0.137f) % 1f;
                float sy = h - life * h * 1.1f;
                float k = MathHelper.sin(life * MathHelper.PI);
                int sz = 1 + (i % 3 == 0 ? 1 : 0);
                c.fill((int) (sx + MathHelper.sin(t + i) * 8), (int) sy, (int) (sx + MathHelper.sin(t + i) * 8) + sz, (int) sy + sz, a(i % 4 == 0 ? AKA : GOLD, a * 0.6f * k));
            }
        }
        // The name.
        float px = Math.max(2, Math.min(w / 64f, h / 36f));
        String name = "KATA";
        float nw = PixelFont.width(name, px, 2.2f);
        float ny = cy - 3.5f * px;
        PixelFont.draw(c, name, cx - nw / 2 + px * 0.6f, ny + px * 0.6f, px, 2.2f, a(0xFF000000, a * 0.6f)); // its shadow
        PixelFont.draw(c, name, cx - nw / 2, ny, px, 2.2f, a(PAPER, a));
        if (!full) {
            // Kata Core+: the core alone, a gold tag after the name.
            float tp = px * 0.45f;
            PixelFont.draw(c, "CORE+", cx + nw / 2 + px * 1.5f, ny + 7 * px - 7 * tp, tp, 1.4f, a(GOLD, a));
        } else {
            // A gold rule over and under, with a diamond at its middle.
            float rw = nw * 0.55f;
            c.fill((int) (cx - rw), (int) (ny - 3 * px), (int) (cx + rw), (int) (ny - 3 * px) + 1, a(GOLD, a * 0.7f));
            diamond(c, cx, ny - 3 * px, px * 0.9f, a(GOLD, a));
        }
        // Progress: a fine line, filled in gold, a bright diamond riding its end.
        float bw = Math.min(w * 0.42f, 360), by = ny + 7 * px + Math.max(22, px * 6);
        float bx = cx - bw / 2;
        c.fill((int) bx, (int) by, (int) (bx + bw), (int) by + 1, a(PAPER, a * 0.14f));
        float fx = bx + bw * MathHelper.clamp(progress, 0, 1);
        c.fill((int) bx, (int) by - (full ? 1 : 0), (int) fx, (int) by + 1, a(GOLD, a));
        if (full) diamond(c, fx, by + 0.5f, 3, a(0xFFFFF4DC, a));
        // Under it: what's happening, and how far.
        float sp = Math.max(1, px * 0.32f);
        String what = full ? TIPS[(int) (t / 2.2f) % TIPS.length] : "LOADING";
        PixelFont.draw(c, what, bx, by + 8, sp, 1.6f, a(DIM, a));
        String pct = Math.round(progress * 100) + "%";
        PixelFont.draw(c, pct, bx + bw - PixelFont.width(pct, sp, 1.6f), by + 8, sp, 1.6f, a(full ? GOLD : DIM, a));
    }

    /** A diamond (rhombus) at (x, y), radius r. */
    public static void diamond(DrawContext c, float x, float y, float r, int col) {
        Ui.tri(c, x, y - r, x - r, y, x + r, y, col);
        Ui.tri(c, x - r, y, x, y + r, x + r, y, col);
    }

    /**
     * Kata's emblem: the stance diamond (four folded blades, the small ones between), size s across, one
     * blade lit; ang (radians) turns which one, clockwise, a quarter at a time. col's alpha is how much shows.
     */
    public static void emblem(DrawContext c, float x, float y, float s, float ang, int col) {
        int[] clockwise = {0, 2, 3, 1}; // TR, BR, BL, TL (the diamond's quadrant order)
        int step = Math.floorMod((int) Math.floor(ang / MathHelper.HALF_PI), 4);
        Ui.diamond(c, x, y, s * 0.5f, clockwise[step], -1, (col >>> 24) / 255f, GOLD);
    }

    // ---- the window ----

    private static boolean iconSet;

    /** The window's icon (Kata's emblem), once the window exists. */
    static void icon(MinecraftClient mc) {
        if (iconSet || mc.getWindow() == null) return;
        iconSet = true;
        int[] sizes = {16, 32, 48, 128};
        java.util.List<net.minecraft.client.texture.NativeImage> imgs = new java.util.ArrayList<>();
        try {
            for (int s : sizes) {
                var in = KataBrand.class.getResourceAsStream("/assets/kata_core/icon/icon_" + s + ".png");
                if (in == null) continue;
                try (in) {
                    imgs.add(net.minecraft.client.texture.NativeImage.read(in));
                }
            }
            if (imgs.isEmpty() || MinecraftClient.IS_SYSTEM_MAC) return;
            try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
                org.lwjgl.glfw.GLFWImage.Buffer buf = org.lwjgl.glfw.GLFWImage.malloc(imgs.size(), stack);
                java.util.List<java.nio.ByteBuffer> keep = new java.util.ArrayList<>();
                for (int i = 0; i < imgs.size(); i++) {
                    var img = imgs.get(i);
                    java.nio.ByteBuffer px = org.lwjgl.system.MemoryUtil.memAlloc(img.getWidth() * img.getHeight() * 4);
                    keep.add(px);
                    for (int y = 0; y < img.getHeight(); y++)
                        for (int x = 0; x < img.getWidth(); x++) {
                            int abgr = img.getColor(x, y);
                            px.put((byte) (abgr & 0xFF)).put((byte) (abgr >> 8 & 0xFF)).put((byte) (abgr >> 16 & 0xFF)).put((byte) (abgr >>> 24));
                        }
                    px.flip();
                    buf.position(i);
                    buf.width(img.getWidth());
                    buf.height(img.getHeight());
                    buf.pixels(px);
                }
                buf.position(0);
                org.lwjgl.glfw.GLFW.glfwSetWindowIcon(mc.getWindow().getHandle(), buf);
                for (java.nio.ByteBuffer b : keep) org.lwjgl.system.MemoryUtil.memFree(b);
            }
        } catch (Throwable e) {
            System.err.println("[kata] window icon: " + e);
        } finally {
            for (var img : imgs) img.close();
        }
    }
}
