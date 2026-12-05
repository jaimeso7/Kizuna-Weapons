package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.Kit;

import java.util.ArrayList;
import java.util.List;

/**
 * A chest, barrel, ender chest, shulker box, dispenser, dropper or hopper, opened with the kit: what's
 * in it on the left, your storage on the right (quick slots on top), the same drag and drop as the
 * storage menu (see Stash). A click on anything sends it across (into the container, or out into your
 * storage); Take all, Store all, Store matching (only what it already holds some of) and Sort for each
 * side. The container stays the server's: Minecraft's own screen handler is kept open underneath and
 * every move goes through the server.
 */
public class StashScreen extends Screen implements Stash.Host {
    private static final int VERMILION = 0xFFD9472B, GOLD = 0xFFE0A64A, PAPER = 0xFFF0E9DC, SOFT = 0xFFA79F8E, INK = 0xF0111214;

    private final ScreenHandler handler;
    private final int cols;
    private long openedAt, lastFrame;
    private int mouseX, mouseY;
    private float scroll, scrollWant;
    private final List<int[]> buttons = new ArrayList<>();
    private final List<Runnable> actions = new ArrayList<>();
    private final java.util.Map<String, Float> anim = new java.util.HashMap<>();
    // The two panels (x, y, w, h), for what counts as inside.
    private int lx, ly, lw, lh, rx, ry, rw, rh;

    public StashScreen(ScreenHandler handler, Text title, int cols) {
        super(title);
        this.handler = handler;
        this.cols = cols;
    }

    @Override
    protected void init() {
        if (openedAt == 0) openedAt = System.nanoTime();
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void close() {
        if (client != null && client.player != null) client.player.closeHandledScreen(); // tells the server, and closes this
        else super.close();
    }

    @Override
    public void removed() {
        Stash.reset();
        // Replaced by another screen without closing: the server still has the container open for us.
        if (client != null && client.player != null && client.player.currentScreenHandler == handler) {
            if (client.getNetworkHandler() != null)
                client.getNetworkHandler().sendPacket(new net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket(handler.syncId));
            client.player.currentScreenHandler = client.player.playerScreenHandler;
        }
    }

    @Override
    public void tick() {
        // The container went (broken, out of reach, the server closed it): so does this.
        if (client != null && client.player != null && client.player.currentScreenHandler != handler) super.close();
    }

    @Override
    public boolean inside(double x, double y) {
        return (x >= lx - 4 && x < lx + lw + 4 && y >= ly - 4 && y < ly + lh + 4) || (x >= rx - 4 && x < rx + rw + 4 && y >= ry - 4 && y < ry + rh + 4);
    }

    @Override
    public void select(int address) {
        // A click sends it across.
        KitClient.send(Kit.QUICK_MOVE, 0, address);
    }

    private float hover(String key, boolean on, float dt) {
        float v = anim.getOrDefault(key, 0f);
        v = MathHelper.clamp(v + (on ? dt * 9 : -dt * 5), 0, 1);
        anim.put(key, v);
        return v * v * (3 - 2 * v);
    }

    private static float ease(float x) {
        x = MathHelper.clamp(x, 0, 1);
        return 1 - (1 - x) * (1 - x) * (1 - x);
    }

    @Override
    public void renderBackground(DrawContext c, int mx, int my, float delta) {
        float k = ease((System.nanoTime() - openedAt) / 1e9f / 0.3f);
        c.fill(0, 0, width, height, Ui.alpha(0x0A0B0D, 0.6f * k));
        c.fillGradient(0, 0, width, 40, Ui.alpha(0x000000, 0.4f * k), 0);
        c.fillGradient(0, height - 40, width, height, 0, Ui.alpha(0x000000, 0.5f * k));
    }

    @Override
    public void render(DrawContext c, int mx, int my, float delta) {
        super.render(c, mx, my, delta);
        long now = System.nanoTime();
        float dt = lastFrame == 0 ? 0.016f : Math.min(0.1f, (now - lastFrame) / 1e9f);
        lastFrame = now;
        mouseX = mx;
        mouseY = my;
        buttons.clear();
        actions.clear();
        Stash.frame(this, mx, my);
        var p = client.player;
        if (p == null) return;
        float a = ease((now - openedAt) / 1e9f / 0.3f);
        int lift = (int) (10 * (1 - a));
        int box = KitClient.box(p).size();
        int rows = Math.max(1, (box + cols - 1) / cols);
        int sCols = 8;
        // Sizes: the container's grid; storage as many rows as fit, scrolling for the rest.
        lw = Math.max(cols * 21, 150) + 20;
        lh = 34 + rows * 21 + 30;
        rw = sCols * 21 + 28;
        int storeRowsMax = Math.max(3, (height - 120) / 21);
        List<Integer> slots = new ArrayList<>();
        for (int i = 3; i < 36; i++) if (i != Kit.HAND) slots.add(i);
        for (int i = 0; i < KitClient.packSize; i++) slots.add(Kit.PACK_BASE + i);
        int sRows = (slots.size() + sCols - 1) / sCols, shownRows = Math.min(sRows, storeRowsMax);
        rh = 34 + 23 + 16 + shownRows * 21 + 30;
        int gap = 18, total = lw + gap + rw;
        lx = (width - total) / 2;
        rx = lx + lw + gap;
        ly = ry = Math.max(20, (height - Math.max(lh, rh)) / 2) + lift;
        panel(c, lx, ly, lw, lh, a);
        panel(c, rx, ry, rw, rh, a);
        // The container.
        String t = getTitle().getString().toUpperCase(java.util.Locale.ROOT);
        Ui.text(c, textRenderer, t, lx + 12, ly + 10, 0.85f, Ui.alpha(PAPER, a));
        c.fill(lx + 12, ly + 20, lx + 38, ly + 21, Ui.alpha(VERMILION, a));
        int used = 0;
        for (int i = 0; i < box; i++) if (!KitClient.get(p, Kit.BOX_BASE + i).isEmpty()) used++;
        String cnt = used + " / " + box;
        Ui.text(c, textRenderer, cnt, lx + lw - 12 - Ui.width(textRenderer, cnt, 0.55f), ly + 12, 0.55f, Ui.alpha(SOFT, a));
        int gx = lx + 10 + (lw - 20 - cols * 21) / 2;
        for (int i = 0; i < box; i++) Stash.cell(c, Kit.BOX_BASE + i, gx + (i % cols) * 21, ly + 30 + (i / cols) * 21, a, false, null);
        int by = ly + 30 + rows * 21 + 8, bx = lx + 12;
        bx = button(c, bx, by, "Take all", () -> KitClient.send(Kit.TAKE_ALL, 0, 0), a, dt);
        bx = button(c, bx, by, "Store all", () -> KitClient.send(Kit.STORE_ALL, 0, 0), a, dt);
        bx = button(c, bx, by, "Store matching", () -> KitClient.send(Kit.STORE_ALL, 1, 0), a, dt);
        if (box > 5) button(c, bx, by, "Sort", () -> KitClient.send(Kit.SORT, 1, 0), a, dt);
        // Your side: the quick slots, then storage.
        Ui.text(c, textRenderer, "STORAGE", rx + 12, ry + 10, 0.85f, Ui.alpha(PAPER, a));
        c.fill(rx + 12, ry + 20, rx + 38, ry + 21, Ui.alpha(VERMILION, a));
        int sUsed = 0;
        for (int sl : slots) if (!KitClient.get(p, sl).isEmpty()) sUsed++;
        String sc = sUsed + " / " + slots.size();
        Ui.text(c, textRenderer, sc, rx + rw - 12 - Ui.width(textRenderer, sc, 0.55f), ry + 12, 0.55f, Ui.alpha(SOFT, a));
        int qy = ry + 30;
        for (int q = 0; q < 3; q++) {
            Stash.cell(c, q, rx + 12 + q * 23, qy, a, false, null);
            Ui.text(c, textRenderer, String.valueOf(q + 1), rx + 14 + q * 23, qy + 2, 0.5f, Ui.alpha(GOLD, a));
        }
        Ui.text(c, textRenderer, "QUICK USE", rx + 12 + 3 * 23 + 4, qy + 7, 0.5f, Ui.alpha(SOFT, a));
        int gy = qy + 23 + 12, viewH = shownRows * 21, contentH = sRows * 21;
        float max = Math.max(0, contentH - viewH);
        scrollWant = MathHelper.clamp(scrollWant, 0, max);
        scroll += (scrollWant - scroll) * Math.min(1, dt * 14);
        c.enableScissor(rx + 10, gy - 1, rx + 12 + sCols * 21, gy + viewH);
        int mark = Stash.mark();
        for (int n = 0; n < slots.size(); n++) {
            int cx = rx + 12 + (n % sCols) * 21, cy = (int) (gy + (n / sCols) * 21 - scroll);
            if (cy + 21 < gy || cy > gy + viewH) continue;
            Stash.cell(c, slots.get(n), cx, cy, a, false, null);
        }
        Stash.clip(mark, gy, gy + viewH);
        c.disableScissor();
        if (max > 0) {
            int sx = rx + 12 + sCols * 21 + 4, bh = Math.max(12, (int) (viewH * viewH / (float) contentH));
            int sy = gy + (int) ((viewH - bh) * (scroll / max));
            c.fill(sx, gy, sx + 1, gy + viewH, Ui.alpha(0xF0E9DC, 0.08f * a));
            c.fill(sx - 1, sy, sx + 2, sy + bh, Ui.alpha(VERMILION, 0.8f * a));
        }
        button(c, rx + 12, gy + viewH + 8, "Sort", () -> KitClient.send(Kit.SORT, 0, 0), a, dt);
        String hint = "Click: send across  ·  Drag: move  ·  Right click: half";
        Ui.text(c, textRenderer, hint, width / 2f - Ui.width(textRenderer, hint, 0.55f) / 2, Math.max(ly + lh, ry + rh) + 10, 0.55f, Ui.alpha(SOFT, 0.7f * a));
        Stash.overlay(c);
    }

    private void panel(DrawContext c, int x, int y, int w, int h, float a) {
        Ui.tri(c, x + 10, y, x, y + h, x + w, y + h, Ui.alpha(INK, 0.95f * a));
        Ui.tri(c, x + 10, y, x + w, y + h, x + w, y, Ui.alpha(INK, 0.95f * a));
        c.fill(x + 10, y, x + w, y + 1, Ui.alpha(0xF0E9DC, 0.18f * a));
    }

    /** A small ink button; returns the x after it. */
    private int button(DrawContext c, int x, int y, String label, Runnable run, float a, float dt) {
        int w = (int) Ui.width(textRenderer, label, 0.6f) + 12, h = 14;
        boolean on = mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h && !Stash.carrying();
        float hv = hover(label + x, on, dt);
        c.fill(x, y, x + w, y + h, Ui.alpha(0xF0E9DC, (0.06f + 0.04f * hv) * a));
        c.fill(x, y, x + (int) (w * hv), y + h, Ui.alpha(0xD9472B, 0.3f * hv * a));
        c.fill(x, y + h - 1, x + w, y + h, Ui.alpha(VERMILION, (0.35f + 0.65f * hv) * a));
        Ui.text(c, textRenderer, label, x + 6 + 2 * hv, y + 4, 0.6f, Ui.alpha(PAPER, a));
        buttons.add(new int[] {x, y, w, h});
        actions.add(run);
        return x + w + 4;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (Stash.press(mx, my, button)) return true;
        if (button == 0) {
            for (int i = 0; i < buttons.size(); i++) {
                int[] b = buttons.get(i);
                if (mx >= b[0] && mx < b[0] + b[2] && my >= b[1] && my < b[1] + b[3]) {
                    actions.get(i).run();
                    MinecraftClient.getInstance().getSoundManager().play(net.minecraft.client.sound.PositionedSoundInstance.master(
                        net.minecraft.sound.SoundEvents.BLOCK_BAMBOO_WOOD_BUTTON_CLICK_ON, 1.4f, 0.5f));
                    return true;
                }
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (Stash.drag(mx, my)) return true;
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (Stash.release(mx, my, button)) return true;
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double h, double v) {
        scrollWant = Math.max(0, scrollWant - (float) v * 21);
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (Stash.key(key)) return true;
        if (client != null && client.options.inventoryKey.matchesKey(key, scan)) {
            close();
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }
}
