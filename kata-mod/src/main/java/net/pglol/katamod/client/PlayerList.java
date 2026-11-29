package net.pglol.katamod.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.PlayerSkinDrawer;
import net.minecraft.client.network.PlayerListEntry;
import net.pglol.kata.client.KataBrand;
import net.pglol.kata.client.PixelFont;
import net.pglol.kata.client.Ui;

import java.util.ArrayList;
import java.util.List;

/**
 * Who's here (Tab), in Kata's own look: an ink sheet under the top of the screen, the server's name and
 * how many are on, then everyone: their face, their name, a mark for your party (vermilion) and friends
 * (gold), and their connection as four small bars. Two columns when it's busy. It slides down as it opens.
 */
public final class PlayerList {
    private PlayerList() {}

    private static long openedAt;
    private static boolean wasOpen;

    public static void render(DrawContext c, int width) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.getNetworkHandler() == null) return;
        long now = System.nanoTime();
        if (!wasOpen) openedAt = now;
        wasOpen = true;
        float u = Math.min(1, (now - openedAt) / 1e9f / 0.22f);
        final float in = 1 - (1 - u) * (1 - u) * (1 - u);
        TextRenderer tr = mc.textRenderer;
        List<PlayerListEntry> all = new ArrayList<>(mc.getNetworkHandler().getListedPlayerListEntries());
        all.sort((a, b) -> a.getProfile().getName().compareToIgnoreCase(b.getProfile().getName()));
        int n = all.size(), cols = n > 12 ? 2 : 1, rows = (n + cols - 1) / cols;
        int colW = 150, w = cols * colW + 16, rowH = 12;
        int h = 30 + rows * rowH + 8;
        int x = width / 2 - w / 2, y = 8 + (int) (-12 * (1 - in)) + net.pglol.kata.client.Hud.topBar();
        Ui.batch(c, () -> {
            c.fill(x, y, x + w, y + h, Ui.alpha(0x0F1012, 0.88f * in));
            c.fill(x, y, x + w, y + 1, Ui.alpha(0xE0A64A, 0.7f * in));
            c.fill(x, y + h - 2, x + w, y + h, Ui.alpha(0xC8342B, 0.85f * in));
            KataBrand.emblem(c, x + 12, y + 12, 14, 0, Ui.alpha(0xE0A64A, in));
            PixelFont.draw(c, "KATA", x + 24, y + 9, 1, 1.6f, Ui.alpha(0xF2ECE0, in));
            String count = n + (n == 1 ? " FIGHTER" : " FIGHTERS");
            PixelFont.draw(c, count, x + w - 10 - PixelFont.width(count, 1, 1.6f), y + 9, 1, 1.6f, Ui.alpha(0x8E887C, in));
            c.fill(x + 8, y + 22, x + w - 8, y + 23, Ui.alpha(0xF2ECE0, 0.1f * in));
        });
        String me = mc.getSession().getUsername();
        for (int i = 0; i < n; i++) {
            PlayerListEntry e = all.get(i);
            int col = i / rows, row = i % rows;
            int rx = x + 8 + col * colW, ry = y + 27 + row * rowH;
            String name = e.getProfile().getName();
            boolean you = name.equalsIgnoreCase(me), party = SocialPanel.inParty(name), friend = SocialPanel.isFriend(name);
            if (you) c.fill(rx - 2, ry - 1, rx + colW - 6, ry + rowH - 1, Ui.alpha(0xF2ECE0, 0.06f * in));
            PlayerSkinDrawer.draw(c, e.getSkinTextures(), rx, ry, 8);
            int tag = party ? 0xC8342B : friend ? 0xE0A64A : 0;
            if (tag != 0) c.fill(rx + 10, ry, rx + 11, ry + 8, Ui.alpha(tag, in));
            Ui.text(c, tr, name, rx + 14, ry + 0.5f, 0.8f, Ui.alpha(you ? 0xF2ECE0 : 0xD9D3C7, in));
            // Connection: four bars, fewer and redder the worse it is.
            int lat = e.getLatency(), bars = lat < 0 ? 0 : lat < 80 ? 4 : lat < 160 ? 3 : lat < 300 ? 2 : 1;
            int bcol = bars >= 3 ? 0xE0A64A : bars == 2 ? 0xD98A3A : 0xC8342B;
            for (int b = 0; b < 4; b++) {
                int bx = rx + colW - 22 + b * 3, bh = 2 + b * 2;
                c.fill(bx, ry + 8 - bh, bx + 2, ry + 8, Ui.alpha(b < bars ? bcol : 0x3A3630, in));
            }
        }
    }

    public static void closed() {
        wasOpen = false;
    }
}
