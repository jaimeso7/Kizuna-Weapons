package net.pglol.katamod.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.gui.screen.option.OptionsScreen;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.client.KataBrand;
import net.pglol.kata.client.PixelFont;
import net.pglol.kata.client.Ui;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Starting Kata: night over the hills, the dojo under the moon, lanterns lit. The view closes in on its
 * doors, they slide open, the light comes through, and there's the name. Under it, signing in and
 * reaching the server (the connecting and joining screens are this same scene, so it never cuts away).
 * Skip it with any key or click. Back here after leaving (or failing to reach the server): the name, and
 * Enter the dojo, Options, Quit game. Kata is played on its server only.
 */
public final class KataBoot extends Screen {
    private static boolean introSeen;
    /** When the current reaching-the-server began (for the connecting screens' scene). */
    static long connectAt;

    private final boolean intro;
    private final String problem;
    private long openedAt;
    private boolean connectSent;
    private final float[] hover = new float[4];

    private KataBoot(boolean intro, String problem) {
        super(Text.literal("Kata"));
        this.intro = intro;
        this.problem = problem;
    }

    /** What the title screen becomes: the intro the first time, the menu after. */
    public static Screen title(String problem) {
        // The intro until it has actually played (Minecraft opens its title screen more than once while
        // it starts: each gets the same intro, still waiting to begin).
        if (problem == null && !introSeen) {
            if (pending == null) pending = new KataBoot(true, null);
            return pending;
        }
        return new KataBoot(false, problem);
    }

    private static KataBoot pending;

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    // The intro waits until the game is done with its own start-up work (frames coming steadily), so it
    // plays smoothly from its first frame instead of stuttering through the last of the loading.
    private long lastFrame, waitSince;
    private int steady;

    private void warm() {
        if (openedAt != 0) return;
        long now = System.nanoTime();
        if (client != null && client.getOverlay() != null) {
            steady = 0;
            lastFrame = now;
            return;
        }
        if (waitSince == 0) waitSince = now;
        float dt = lastFrame == 0 ? 1 : (now - lastFrame) / 1e9f;
        lastFrame = now;
        steady = dt < 1 / 40f ? steady + 1 : 0;
        if (steady >= 40 || (now - waitSince) / 1e9f > 8) {
            openedAt = now;
            if (intro) {
                introSeen = true;
                pending = null;
            }
        }
    }

    private float secs() {
        return openedAt == 0 ? 0 : (System.nanoTime() - openedAt) / 1e9f + skip;
    }

    private float skip;

    static final float PAN = 1.8f, ZOOM_END = 4.0f, DOORS = 3.5f, FLASH = 4.1f, TITLE = 4.6f, CONNECT = 5.6f;

    static String address() {
        for (Path p : new Path[] {
            net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("kata").resolve("address.txt"),
            net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("kizuna").resolve("address.txt")}) {
            try {
                if (Files.exists(p)) {
                    String v = Files.readString(p).trim();
                    if (!v.isEmpty()) return v;
                }
            } catch (Exception ignored) {
            }
        }
        return "25.52.234.232:25566";
    }

    private void connect() {
        if (connectSent || client == null) return;
        connectSent = true;
        connectAt = System.nanoTime();
        String addr = address();
        ConnectScreen.connect(this, client, ServerAddress.parse(addr), new ServerInfo("Kata", addr, ServerInfo.ServerType.OTHER), false, null);
    }

    @Override
    public void render(DrawContext c, int mx, int my, float d) {
        warm();
        if (openedAt == 0) {
            // Getting ready: black, the diamond breathing in the middle.
            c.fill(0, 0, width, height, 0xFF000000);
            float s = (System.nanoTime() % 6_283_000_000L) / 1e9f;
            KataBrand.emblem(c, width / 2f, height / 2f, 18, 0, Ui.alpha(0xE0A64A, 0.25f + 0.2f * MathHelper.sin(s * 3)));
            return;
        }
        float t = secs();
        if (intro && t < TITLE + 0.6f) {
            dojo(c, t);
            if (t >= TITLE) titleScene(c, t - TITLE, MathHelper.clamp((t - TITLE) / 0.6f, 0, 1), statuses(t));
        } else {
            float since = intro ? t - TITLE : t;
            titleScene(c, since, MathHelper.clamp(since / 0.5f, 0, 1), intro && !connectSent && t < CONNECT ? statuses(t) : null);
        }
        if (intro && t >= CONNECT && !connectSent) connect();
        if (!intro || connectSent) menu(c, mx, my, t);
        if (intro && t < TITLE) {
            String s = "ANY KEY TO SKIP";
            PixelFont.draw(c, s, width - PixelFont.width(s, 1, 1.5f) - 12, height - 14, 1, 1.5f, Ui.alpha(0xF2ECE0, 0.35f * MathHelper.clamp(t - 1, 0, 1)));
        }
    }

    private String[] statuses(float t) {
        String name = client != null ? client.getSession().getUsername() : "";
        return new String[] {t < CONNECT - 0.2f ? "SIGNED IN  " + name.toUpperCase() : "REACHING THE DOJO"};
    }

    /** The buttons: Replays too when Replay Mod is in (its own button lives on the title screen this replaces). */
    private static String[] labels() {
        return net.pglol.kata.client.Replays.present() ? new String[] {"ENTER THE DOJO", "OPTIONS", "REPLAYS", "QUIT GAME"}
            : new String[] {"ENTER THE DOJO", "OPTIONS", "QUIT GAME"};
    }

    private void menu(DrawContext c, int mx, int my, float t) {
        float a = MathHelper.clamp((intro ? t - CONNECT - 0.4f : t - 0.3f) / 0.5f, 0, 1);
        if (a <= 0) return;
        String[] labels = labels();
        int bw = 170, y = (int) (height * 0.66f);
        for (int i = 0; i < labels.length; i++) {
            int bh = i == 0 ? 22 : 16, x = width / 2 - bw / 2;
            boolean over = mx >= x && mx < x + bw && my >= y && my < y + bh;
            hover[i] += ((over ? 1 : 0) - hover[i]) * 0.25f;
            float k = MathHelper.clamp(a * 1.4f - i * 0.15f, 0, 1);
            if (i == 0) BoutHud.para(c, x - 4 * hover[i], y, bw + 8 * hover[i], bh, 8, Ui.alpha(0xC8342B, (0.85f + 0.15f * hover[i]) * k));
            else {
                c.fill(x, y, x + bw, y + bh, Ui.alpha(0x0F1012, (0.75f + 0.2f * hover[i]) * k));
                c.fill(x, y + bh - 1, x + (int) (bw * hover[i]), y + bh, Ui.alpha(0xE0A64A, k));
            }
            float ps = i == 0 ? 1.4f : 1.0f;
            PixelFont.centered(c, labels[i], width / 2f, y + bh / 2f - 3.5f * ps, ps, 1.6f, Ui.alpha(0xF2ECE0, k));
            y += bh + 6;
        }
        if (problem != null && !problem.isEmpty()) {
            TextRenderer tr = textRenderer;
            String p = problem.length() > 90 ? problem.substring(0, 90) + "…" : problem;
            Ui.text(c, tr, p, width / 2f - tr.getWidth(p) * 0.7f / 2, height * 0.66f - 16, 0.7f, Ui.alpha(0xE36B5A, a));
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        float t = secs();
        if (intro && t < TITLE) {
            skip += TITLE - t; // straight to the name
            return true;
        }
        if (intro && !connectSent) return true;
        int bw = 170, y = (int) (height * 0.66f);
        String[] labels = labels();
        for (int i = 0; i < labels.length; i++) {
            int bh = i == 0 ? 22 : 16, x = width / 2 - bw / 2;
            if (mx >= x && mx < x + bw && my >= y && my < y + bh) {
                if (client != null && client.player == null) client.getSoundManager().play(net.minecraft.client.sound.PositionedSoundInstance.master(net.minecraft.sound.SoundEvents.UI_BUTTON_CLICK, 1.2f));
                if (i == 0) {
                    connectSent = false;
                    connect();
                } else if (labels[i].equals("OPTIONS")) client.setScreen(new OptionsScreen(this, client.options));
                else if (labels[i].equals("REPLAYS")) net.pglol.kata.client.Replays.openViewer();
                else client.scheduleStop();
                return true;
            }
            y += bh + 6;
        }
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        float t = secs();
        if (intro && t < TITLE) {
            skip += TITLE - t;
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    // ---- the scenes ----

    private static float ease(float x) {
        x = MathHelper.clamp(x, 0, 1);
        return x < 0.5f ? 4 * x * x * x : 1 - (float) Math.pow(-2 * x + 2, 3) / 2;
    }

    private static int a(int rgb, float k) {
        return Ui.alpha(rgb, MathHelper.clamp(k, 0, 1));
    }

    /** The night: sky, moon, stars, hills, drifting petals (screen space). */
    /** lift: how far below its place the ground still is (looking up at the sky, it's off the bottom). */
    private static void night(DrawContext c, int w, int h, float t, float par, float lift) {
        // The sky is far: it moves half as much as the ground as the view comes down.
        float sl = lift * 0.5f;
        c.fillGradient(0, 0, w, h, 0xFF040509, 0xFF1A1410);
        // Stars (more of them up high).
        for (int i = 0; i < 150; i++) {
            float sx = ((i * 73.13f) % 1f + (MathHelper.sin(i * 1.7f) * 0.5f + 0.5f)) % 1f * w;
            float sy = ((i * 0.618f) % 1f) * h * 1.1f - h * 0.5f + sl;
            if (sy < -2 || sy > h) continue;
            float tw = 0.35f + 0.65f * (0.5f + 0.5f * MathHelper.sin(t * (1.3f + (i % 5) * 0.4f) + i));
            c.fill((int) sx, (int) sy, (int) sx + 1, (int) sy + 1, a(0xF2ECE0, 0.55f * tw));
        }
        // The moon, with a haze round it.
        float mx = w * 0.76f - par * 6, my = h * 0.2f + sl, mr = Math.min(w, h) * 0.055f;
        for (int k = 6; k >= 1; k--) disc(c, mx, my, mr * (1 + k * 0.45f), a(0xF2E6C8, 0.025f));
        disc(c, mx, my, mr, 0xFFF2EAD6);
        disc(c, mx + mr * 0.25f, my - mr * 0.15f, mr * 0.2f, a(0xD8CDB2, 0.6f));
        // Two ridges of hills, the near one darker.
        ridge(c, w, h, h * 0.62f + lift * 0.8f, 22, 0.9f, par * 10, 0xFF14131A);
        ridge(c, w, h, h * 0.7f + lift, 14, 1.7f, par * 22, 0xFF0D0C10);
    }

    private static void disc(DrawContext c, float x, float y, float r, int col) {
        for (int dy = (int) -r; dy <= (int) r; dy++) {
            float half = (float) Math.sqrt(Math.max(0, r * r - dy * dy));
            c.fill((int) (x - half), (int) (y + dy), (int) (x + half), (int) (y + dy) + 1, col);
        }
    }

    private static void ridge(DrawContext c, int w, int h, float base, float amp, float freq, float shift, int col) {
        int step = Math.max(4, w / 80);
        for (int x = 0; x < w; x += step) {
            float u = (x + shift) / w;
            float top = base - amp * (MathHelper.sin(u * 6.28f * freq) * 0.6f + MathHelper.sin(u * 6.28f * freq * 2.3f + 1.2f) * 0.4f) - amp;
            c.fill(x, (int) top, x + step, h, col);
        }
    }

    private static void petals(DrawContext c, int w, int h, float t, float k) {
        for (int i = 0; i < 22; i++) {
            float life = (t * (0.06f + (i % 4) * 0.015f) + i * 0.173f) % 1f;
            float x = w * (1.05f - life * 1.2f) + MathHelper.sin(t * 1.3f + i) * 20;
            float y = h * ((i * 0.37f) % 1f) * 0.9f + life * h * 0.35f;
            int s = i % 3 == 0 ? 3 : 2;
            c.fill((int) x, (int) y, (int) x + s, (int) y + s - 1, a(0xE8A6B4, 0.75f * k));
        }
    }

    /** The dojo, closing in on its doors, which slide open on the light. */
    private void dojo(DrawContext c, float t) {
        Ui.batch(c, () -> dojoIn(c, t));
    }

    private void dojoIn(DrawContext c, float t) {
        int w = width, h = height;
        float fade = MathHelper.clamp(t / 0.6f, 0, 1);
        float z0 = Math.min(w / 560f, h / 330f), zk = ease((t - PAN) / (ZOOM_END - PAN));
        float zoom = z0 * (0.85f + 5.2f * zk * zk);
        // First the sky (the moon and the stars), the view tilting down from it to the dojo below.
        float pan = 1 - ease(t / PAN);
        var m = c.getMatrices();
        night(c, w, h, t, zk, pan * h * 0.9f);
        // The scene, scaled about the doors.
        m.push();
        m.translate(w / 2f, h * 0.6f + pan * h * 0.9f, 0);
        m.scale(zoom, zoom, 1);
        float fy = MathHelper.lerp(zk, -20, 4);
        m.translate(0, -fy, 0);
        float open = ease((t - DOORS) / 0.8f);
        building(c, t, open);
        m.pop();
        petals(c, w, h, t, 1);
        // The light through the doors, filling everything, then giving way to the name.
        float flash = MathHelper.clamp((t - FLASH) / 0.5f, 0, 1);
        if (flash > 0) c.fill(0, 0, w, h, a(0xFFF1D8, flash * flash));
        if (fade < 1) c.fill(0, 0, w, h, a(0x000000, 1 - fade));
    }

    /** The building (design units: about 400 across, the floor at y 40). */
    private static void building(DrawContext c, float t, float open) {
        // Courtyard stones and the steps.
        c.fill(-400, 50, 400, 400, 0xFF15130F);
        for (int i = -10; i <= 10; i++) c.fill(i * 40 - 1, 50, i * 40, 400, 0xFF1C1914);
        c.fill(-120, 44, 120, 50, 0xFF2E2A25);
        c.fill(-100, 40, 100, 44, 0xFF37322C);
        // Light spilling onto the ground from the doors.
        float spill = 0.25f + 0.75f * open;
        Ui.tri(c, -60, 40, -130, 120, 130, 120, a(0xF0C67A, 0.18f * spill));
        Ui.tri(c, -60, 40, 130, 120, 60, 40, a(0xF0C67A, 0.18f * spill));
        // The platform and the walls.
        c.fill(-175, 32, 175, 40, 0xFF2A2622);
        c.fill(-155, -38, 155, 32, 0xFF2B1D16);
        // Side windows, lit from inside.
        for (int s = -1; s <= 1; s += 2) {
            int x0 = s < 0 ? -140 : 72, x1 = s < 0 ? -72 : 140;
            c.fill(x0, -26, x1, 12, a(0xE9D3A6, 0.75f));
            for (int gx = x0; gx <= x1; gx += 11) c.fill(gx, -26, gx + 1, 12, 0xFF3A271C);
            for (int gy = -26; gy <= 12; gy += 9) c.fill(x0, gy, x1, gy + 1, 0xFF3A271C);
        }
        // The opening: the light inside.
        c.fill(-60, -34, 60, 32, 0xFFFFF1D8);
        c.fill(-60, -34, 60, 32, a(0xF0B860, 0.35f * (1 - open)));
        // The doors, sliding apart.
        for (int s = -1; s <= 1; s += 2) {
            float slide = open * 58;
            float x0 = s < 0 ? -60 - slide : 0 + slide, x1 = x0 + 60;
            c.fill((int) x0, -34, (int) x1, 32, 0xFFE6D4AE);
            c.fill((int) x0, -34, (int) x1, 32, a(0xF0B860, 0.25f));
            for (float gx = x0; gx <= x1; gx += 12) c.fill((int) gx, -34, (int) gx + 1, 32, 0xFF3A271C);
            for (int gy = -34; gy <= 32; gy += 11) c.fill((int) x0, gy, (int) x1, gy + 1, 0xFF3A271C);
            c.fill((int) x0, -34, (int) x0 + 2, 32, 0xFF24170F);
            c.fill((int) x1 - 2, -34, (int) x1, 32, 0xFF24170F);
        }
        // Pillars.
        for (int x : new int[] {-155, -66, 62, 151}) c.fill(x, -40, x + 4, 34, 0xFF180F0B);
        // The beam and the roof: a wide sweep with its ends turned up, a ridge above, the emblem in the gable.
        c.fill(-165, -44, 165, -38, 0xFF1A110D);
        int roof = 0xFF1B1A20, edge = 0xFF26242B;
        Ui.tri(c, -190, -44, -110, -96, 110, -96, roof);
        Ui.tri(c, -190, -44, 110, -96, 190, -44, roof);
        Ui.tri(c, -190, -44, -206, -56, -176, -48, edge);
        Ui.tri(c, 190, -44, 206, -56, 176, -48, edge);
        for (int i = -9; i <= 9; i++) {
            float bx = i * 19;
            Ui.tri(c, bx * 0.6f, -96, bx - 1, -44, bx + 1, -44, a(0x000000, 0.25f));
        }
        c.fill(-190, -46, 190, -43, edge);
        // The upper roof.
        Ui.tri(c, -112, -96, -60, -128, 60, -128, roof);
        Ui.tri(c, -112, -96, 60, -128, 112, -96, roof);
        Ui.tri(c, -112, -96, -122, -104, -104, -99, edge);
        Ui.tri(c, 112, -96, 122, -104, 104, -99, edge);
        c.fill(-66, -131, 66, -127, edge);
        // The gable, and the emblem on it.
        Ui.tri(c, -40, -96, 0, -124, 40, -96, 0xFF2B1D16);
        KataBrand.emblem(c, 0, -106, 22, 0, 0xFFE0A64A);
        // The sign over the doors.
        c.fill(-26, -37, 26, -30, 0xFF1A110D);
        c.fill(-24, -36, 24, -31, 0xFF3A271C);
        PixelFont.centered(c, "KATA", 0, -35.2f, 0.55f, 1.4f, 0xFFE0A64A);
        // Lanterns either side: posts and their glow.
        for (int s = -1; s <= 1; s += 2) {
            float lx = s * 215, fl = 0.85f + 0.15f * MathHelper.sin(t * 7 + s) * MathHelper.sin(t * 3.1f);
            c.fill((int) lx - 2, -6, (int) lx + 2, 50, 0xFF2E2A25);
            for (int k = 5; k >= 1; k--) c.fill((int) lx - 6 - k * 5, -22 - k * 5, (int) lx + 6 + k * 5, -2 + k * 5, a(0xF0B860, 0.035f * fl));
            c.fill((int) lx - 7, -22, (int) lx + 7, -4, a(0xF6C66E, fl));
            c.fill((int) lx - 8, -24, (int) lx + 8, -22, 0xFF1A110D);
            c.fill((int) lx - 8, -4, (int) lx + 8, -2, 0xFF1A110D);
        }
        // Sakura either side, behind the lanterns.
        for (int s = -1; s <= 1; s += 2) {
            float tx = s * 300;
            c.fill((int) tx - 4, -40, (int) tx + 4, 50, 0xFF1A110D);
            for (int i = 0; i < 14; i++) {
                float bx = tx + MathHelper.sin(i * 2.1f) * 46, by = -70 + MathHelper.cos(i * 1.3f) * 26;
                float r = 18 + (i % 3) * 6;
                c.fill((int) (bx - r), (int) (by - r * 0.7f), (int) (bx + r), (int) (by + r * 0.7f), a(i % 2 == 0 ? 0xC97A8C : 0xB0647A, 0.85f));
            }
        }
    }

    /**
     * The name, in the interface's colours: ink, a vermilion band, the kanji faint behind, KATA in block
     * letters, gold rules; and under it what's happening (statuses, the last one live), if any.
     */
    static void titleScene(DrawContext c, float t, float alpha, String[] statuses) {
        Ui.batch(c, () -> titleSceneIn(c, t, alpha, statuses));
    }

    private static void titleSceneIn(DrawContext c, float t, float alpha, String[] statuses) {
        MinecraftClient mc = MinecraftClient.getInstance();
        int w = c.getScaledWindowWidth(), h = c.getScaledWindowHeight();
        TextRenderer tr = mc.textRenderer;
        c.fillGradient(0, 0, w, h, a(0x0F1012, alpha), a(0x17130F, alpha));
        float cx = w / 2f, cy = h * 0.4f;
        // The band, brushed in from the left.
        float sweep = ease(t / 0.7f);
        int bandH = Math.max(34, h / 7);
        for (int i = 0; i < 32; i++) {
            float u = i / 32f;
            if (u > sweep) break;
            float k = 1 - Math.abs(i - 15.5f) / 16f;
            c.fill((int) (w * u), (int) (cy - bandH / 2f), (int) (w * (i + 1) / 32f) + 1, (int) (cy + bandH / 2f), a(0xC8342B, alpha * 0.55f * k * k));
        }
        c.fill(0, (int) (cy + bandH / 2f), (int) (w * sweep), (int) (cy + bandH / 2f) + 1, a(0xE0A64A, alpha * 0.35f));
        // The kanji, huge and faint, settling.
        float ks = h / 34f, kk = ease(t / 1.2f);
        String kj = "型";
        Ui.text(c, tr, kj, cx - tr.getWidth(kj) * ks / 2, cy - 4.5f * ks - 6 * (1 - kk), ks, a(0xE0A64A, alpha * 0.07f * kk));
        // The emblem turning slowly behind.
        KataBrand.emblem(c, cx, cy, Math.min(w, h) * 0.5f, 0, a(0xE0A64A, alpha * 0.045f));
        // Embers.
        for (int i = 0; i < 30; i++) {
            float sx = (MathHelper.sin(i * 12.99f) * 0.5f + 0.5f) * w;
            float life = (t * (0.05f + 0.04f * (i % 5) / 5f) + i * 0.137f) % 1f;
            float sy = h - life * h * 1.1f;
            float k = MathHelper.sin(life * MathHelper.PI);
            c.fill((int) (sx + MathHelper.sin(t + i) * 10), (int) sy, (int) (sx + MathHelper.sin(t + i) * 10) + 1 + i % 2, (int) sy + 1 + i % 2, a(i % 4 == 0 ? 0xC8342B : 0xE0A64A, alpha * 0.6f * k));
        }
        // KATA, rising in letter by letter.
        float px = Math.max(3, Math.min(w / 46f, h / 26f));
        String name = "KATA";
        float nw = PixelFont.width(name, px, 2.2f), x = cx - nw / 2, ny = cy - 3.5f * px;
        for (int i = 0; i < name.length(); i++) {
            float k = ease((t - 0.15f - i * 0.09f) / 0.5f);
            String ch = String.valueOf(name.charAt(i));
            float lx = x + i * 7.2f * px;
            PixelFont.draw(c, ch, lx + px * 0.6f, ny + px * 0.6f + 10 * (1 - k), px, 0, a(0x000000, alpha * 0.6f * k));
            PixelFont.draw(c, ch, lx, ny + 10 * (1 - k), px, 0, a(0xF2ECE0, alpha * k));
        }
        float rk = ease((t - 0.5f) / 0.6f);
        float rw = nw * 0.6f * rk;
        c.fill((int) (cx - rw), (int) (ny - 3 * px), (int) (cx + rw), (int) (ny - 3 * px) + 1, a(0xE0A64A, alpha * 0.8f));
        KataBrand.diamond(c, cx, ny - 3 * px + 0.5f, px * 0.8f * rk, a(0xE0A64A, alpha));
        c.fill((int) (cx - rw * 0.5f), (int) (ny + 10 * px), (int) (cx + rw * 0.5f), (int) (ny + 10 * px) + 1, a(0xE0A64A, alpha * 0.4f));
        if (statuses == null || statuses.length == 0) return;
        // What's happening: one line, the newest; a change crossfades (the old one drifting up and out,
        // the new one in), never a list growing.
        String now = statuses[statuses.length - 1];
        long nowN = System.nanoTime();
        if (!now.equals(shownStatus)) {
            oldStatus = shownStatus;
            shownStatus = now;
            statusAt = nowN;
        }
        float ck = ease((nowN - statusAt) / 1e9f / 0.45f);
        float sy = ny + 13 * px;
        if (oldStatus != null && ck < 1) {
            float ow = PixelFont.width(oldStatus, 1, 1.6f);
            PixelFont.draw(c, oldStatus, cx - ow / 2, sy - 6 * ck, 1, 1.6f, a(0x8E887C, alpha * (1 - ck)));
        }
        float sw = PixelFont.width(now, 1, 1.6f);
        PixelFont.draw(c, now, cx - sw / 2, sy + 6 * (1 - ck), 1, 1.6f, a(0xF2ECE0, alpha * ck));
        float pulse = 0.55f + 0.45f * MathHelper.sin(nowN / 1e9f * 4);
        KataBrand.diamond(c, cx - sw / 2 - 8, sy + 3.5f + 6 * (1 - ck), 2.5f, a(0xC8342B, alpha * ck * pulse));
        // A working line under it: a gold shimmer gliding along it.
        float lw = 120, lx = cx - lw / 2, ly = sy + 16;
        float run = (nowN / 1e9f * 0.6f) % 1f;
        c.fill((int) lx, (int) ly, (int) (lx + lw), (int) ly + 1, a(0xF2ECE0, alpha * 0.12f));
        c.fill((int) (lx + lw * Math.max(0, run - 0.3f)), (int) ly, (int) (lx + lw * run), (int) ly + 1, a(0xE0A64A, alpha * 0.9f));
    }

    private static String shownStatus, oldStatus;
    private static long statusAt;

    /** The last frame the joining screen was up (the world fades in from it). */
    static long joiningSeen;

    /** Into the world: the dojo's scene lifting off it, the name last to go. */
    public static void fadeIn(DrawContext c) {
        if (joiningSeen == 0) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.currentScreen instanceof net.minecraft.client.gui.screen.DownloadingTerrainScreen) return;
        float s = (System.nanoTime() - joiningSeen) / 1e9f;
        if (s > 1.6f) {
            joiningSeen = 0;
            return;
        }
        float k = 1 - ease(s / 1.6f);
        float t = connectAt == 0 ? 3 : (System.nanoTime() - connectAt) / 1e9f + 1.6f;
        titleScene(c, t, k, null);
    }

    /** The connecting and joining screens: the same scene, saying how far it's got. */
    public static void reaching(DrawContext c, boolean joining) {
        if (joining) joiningSeen = System.nanoTime();
        MinecraftClient mc = MinecraftClient.getInstance();
        float t = connectAt == 0 ? 2 : (System.nanoTime() - connectAt) / 1e9f + 1.6f;
        String name = mc.getSession().getUsername().toUpperCase();
        String[] s = {joining ? "STEPPING INSIDE" : "REACHING THE DOJO"};
        titleScene(c, t, 1, s);
        String esc = "ESC  CANCEL";
        if (!joining) PixelFont.draw(c, esc, c.getScaledWindowWidth() - PixelFont.width(esc, 1, 1.5f) - 12, c.getScaledWindowHeight() - 14, 1, 1.5f, Ui.alpha(0xF2ECE0, 0.35f));
    }
}
