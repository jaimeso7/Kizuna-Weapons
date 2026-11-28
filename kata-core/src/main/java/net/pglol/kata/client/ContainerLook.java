package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.text.Text;

/** Kata's look for Minecraft's container screens (see ContainerScreenMixin): the storage menu's ink and cells. */
public final class ContainerLook {
    private ContainerLook() {}

    private static final int VERMILION = 0xFFD9472B, GOLD = 0xFFE0A64A, PAPER = 0xFFF0E9DC, SOFT = 0xFFA79F8E, INK = 0xF0111214;
    private static int x, y, w, h, pad, leftW, leftH, rightX, rightW, rightH;
    private static long openedAt;

    public static void layout(int x0, int y0, int w0, int h0, int p, int lw, int lh, int rx, int rw, int rh) {
        x = x0;
        y = y0;
        w = w0;
        h = h0;
        pad = p;
        leftW = lw;
        leftH = lh;
        rightX = rx;
        rightW = rw;
        rightH = rh;
        openedAt = System.nanoTime();
    }

    public static void draw(DrawContext c, Text title, ScreenHandler handler) {
        MinecraftClient mc = MinecraftClient.getInstance();
        int sw = c.getScaledWindowWidth(), sh = c.getScaledWindowHeight();
        float k = Math.min(1, (System.nanoTime() - openedAt) / 1e9f / 0.25f);
        k = 1 - (1 - k) * (1 - k) * (1 - k);
        // The world dimmed behind, then two ink panels side by side.
        c.fill(0, 0, sw, sh, Ui.alpha(0x0A0B0D, 0.55f * k));
        int lift = 0; // the slots don't move, so neither do their cells
        panel(c, x + pad - 6, y + pad - 6 + lift, leftW + 12, 18 + leftH + 10, k);
        panel(c, x + rightX - 6, y + pad - 6 + lift, rightW + 12, 18 + rightH + 40, k);
        Ui.text(c, mc.textRenderer, title.getString().toUpperCase(), x + pad, y + pad + lift, 0.85f, Ui.alpha(PAPER, k));
        c.fill(x + pad, y + pad + 10 + lift, x + pad + 26, y + pad + 11 + lift, Ui.alpha(VERMILION, k));
        Ui.text(c, mc.textRenderer, "STORAGE", x + rightX, y + pad + lift, 0.85f, Ui.alpha(PAPER, k));
        c.fill(x + rightX, y + pad + 10 + lift, x + rightX + 26, y + pad + 11 + lift, Ui.alpha(VERMILION, k));
        Ui.text(c, mc.textRenderer, "QUICK USE", x + rightX, y + pad + 18 + rightH + 4 + lift, 0.55f, Ui.alpha(SOFT, k));
        // The cells, where the slots are.
        for (Slot s : handler.slots) {
            if (s.x < -1000) continue;
            int cx = x + s.x - 2, cy = y + s.y - 2 + lift;
            c.fill(cx, cy, cx + 20, cy + 20, Ui.alpha(0x000000, 0.38f * k));
            if (s.inventory instanceof PlayerInventory && s.getIndex() < 3) {
                Ui.text(c, mc.textRenderer, String.valueOf(s.getIndex() + 1), cx + 2, cy + 2, 0.5f, Ui.alpha(GOLD, k));
            }
        }
    }

    private static void panel(DrawContext c, int x, int y, int w, int h, float k) {
        Ui.tri(c, x + 10, y, x, y + h, x + w, y + h, Ui.alpha(INK, 0.94f * k));
        Ui.tri(c, x + 10, y, x + w, y + h, x + w, y, Ui.alpha(INK, 0.94f * k));
        c.fill(x + 10, y, x + w, y + 1, Ui.alpha(0xF0E9DC, 0.18f * k));
    }
}
