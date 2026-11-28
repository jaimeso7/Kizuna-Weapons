package net.pglol.katamod.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.pglol.kata.client.MeditationScreen;
import net.pglol.katamod.Shop;

/**
 * The shop seal (商) in the meditation menu: the Kata server's own, added by this mod. Your credits, what
 * they buy, and moving some to another Kizuna game.
 */
public final class ShopTab implements MeditationScreen.Tab {
    private static final int PAPER = 0xFFF0E9DC, SOFT = 0xFFA79F8E, GOLD = 0xFFE0A64A, VERMILION = 0xFFD9472B;
    static long credits;
    static int packSize, packMax = 108;
    private int send = 100;

    static void heard(Shop.WalletOf w) {
        credits = w.credits();
        packSize = w.packSize();
        packMax = w.packMax();
    }

    @Override
    public String seal() {
        return "商";
    }

    @Override
    public String name() {
        return "SHOP";
    }

    @Override
    public void draw(MeditationScreen s, DrawContext c, int x, int y, int w, int h, float a, float dt) {
        s.title(c, x, y, "SHOP", "", a);
        // The balance, big.
        String bal = String.format("%,d", credits);
        s.text(c, bal, x, y + 16, 2f, GOLD, a);
        s.text(c, "CREDITS", x + 4 + bal.length() * 12, y + 24, 0.6f, SOFT, a);
        int yy = y + 46;
        for (Shop.Offer o : Shop.OFFERS) {
            boolean maxed = o.id().equals("pack9") && packSize >= packMax;
            boolean afford = credits >= o.price();
            c.fill(x, yy, x + Math.min(w, 260), yy + 38, ((int) (0x14 * a) << 24) | 0xF0E9DC);
            c.fill(x, yy, x + 2, yy + 38, ((int) (255 * a) << 24) | (VERMILION & 0xFFFFFF));
            s.text(c, o.name(), x + 10, y + 0 + (yy - y) + 6, 0.85f, PAPER, a);
            s.text(c, maxed ? "Your pack is as big as it gets" : o.about() + (o.id().equals("pack9") ? "  (" + packSize + " / " + packMax + ")" : ""), x + 10, yy + 18, 0.55f, SOFT, a);
            int bw = 70;
            if (!maxed) s.button(c, x + Math.min(w, 260) - bw - 6, yy + 10, bw, o.price() + "  ✦", () -> {
                if (afford) ClientPlayNetworking.send(new Shop.ShopAct(0, o.id(), 0));
            }, a * (afford ? 1 : 0.5f), dt);
            yy += 44;
        }
        // Moving credits to another game.
        yy += 8;
        s.title(c, x, yy, "TO ANOTHER GAME", "", a);
        yy += 16;
        int bw = 26;
        s.button(c, x, yy, bw, "-", () -> send = Math.max(10, send - (send > 100 ? 50 : 10)), a, dt);
        s.text(c, String.valueOf(send), x + bw + 8, yy + 5, 0.85f, PAPER, a);
        s.button(c, x + bw + 50, yy, bw, "+", () -> send = (int) Math.min(credits, send + (send >= 100 ? 50 : 10)), a, dt);
        int gx = x + bw * 2 + 60;
        for (String[] g : Shop.GAMES) {
            final String id = g[0];
            s.button(c, gx, yy, 110, "Send to " + g[1], () -> {
                if (credits >= send) ClientPlayNetworking.send(new Shop.ShopAct(1, id, send));
            }, a * (credits >= send ? 1 : 0.5f), dt);
            gx += 116;
        }
    }
}
