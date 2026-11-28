package net.pglol.katamod.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.client.MeditationScreen;
import net.pglol.katamod.Shop;

import java.util.ArrayList;
import java.util.List;

/**
 * The shop seal (商) in the meditation menu: the Kata server's own, added by this mod. Four sections:
 * cosmetics (owned, and for sale), the season's battle pass (both tracks, tier by tier), crates (the
 * odds on show, the pity counter, the last roll), and utility (pack room, moving credits to another game).
 */
public final class ShopTab implements MeditationScreen.Tab {
    private static final int PAPER = 0xFFF0E9DC, SOFT = 0xFFA79F8E, FAINT = 0xFF5F5A52, GOLD = 0xFFE0A64A, VERMILION = 0xFFD9472B;
    private static final int[] RARITY = {0xFFB9B3A6, 0xFF4F9BD9, 0xFFA45ED9, 0xFFE0A64A};
    private static final String[] RARITY_NAME = {"COMMON", "RARE", "EPIC", "LEGENDARY"};
    private static final String[] SECTIONS = {"COSMETICS", "BATTLE PASS", "CRATES", "UTILITY"};

    static Shop.WalletOf w = new Shop.WalletOf(0, 0, 0, false, 0, 0, 0, new ArrayList<>(), "", 18, 108);
    private static long rolledAt;
    private int section, send = 100;
    private float passScroll;

    static void heard(Shop.WalletOf now) {
        if (!now.lastRoll().equals(w.lastRoll()) && !now.lastRoll().isEmpty()) rolledAt = System.nanoTime();
        w = now;
    }

    @Override
    public String seal() {
        return "商";
    }

    @Override
    public String name() {
        return "SHOP";
    }

    private static void act(int kind, String target, int amount) {
        ClientPlayNetworking.send(new Shop.ShopAct(kind, target, amount));
    }

    @Override
    public void draw(MeditationScreen s, DrawContext c, int x, int y, int w, int h, float a, float dt) {
        // The balance on the right of the heading; the sections under it.
        String bal = String.format("%,d", ShopTab.w.credits());
        s.title(c, x, y, "SHOP", "", a);
        s.text(c, bal + "  CREDITS", x + w - 6 - bal.length() * 6 - 50, y + 1, 0.75f, GOLD, a);
        if (ShopTab.w.keys() > 0) s.text(c, ShopTab.w.keys() + " KEYS", x + w - 6 - bal.length() * 6 - 100, y + 1, 0.75f, PAPER, a);
        int sx = x;
        for (int i = 0; i < SECTIONS.length; i++) {
            final int k = i;
            int bw = SECTIONS[i].length() * 5 + 16;
            s.button(c, sx, y + 14, bw, (section == i ? "· " : "") + SECTIONS[i], () -> section = k, a * (section == i ? 1 : 0.7f), dt);
            sx += bw + 4;
        }
        int top = y + 40;
        switch (section) {
            case 0 -> cosmetics(s, c, x, top, w, a, dt);
            case 1 -> pass(s, c, x, top, w, y + h - top, a, dt);
            case 2 -> crates(s, c, x, top, w, a, dt);
            default -> utility(s, c, x, top, w, a, dt);
        }
    }

    private void card(DrawContext c, int x, int y, int w, int h, int edge, float a) {
        c.fill(x, y, x + w, y + h, ((int) (0x14 * a) << 24) | 0xF0E9DC);
        c.fill(x, y, x + 2, y + h, ((int) (255 * a) << 24) | (edge & 0xFFFFFF));
    }

    private void cosmetics(MeditationScreen s, DrawContext c, int x, int y, int w, float a, float dt) {
        int cw = Math.min(w, 300), yy = y;
        for (Shop.Cosmetic co : Shop.COSMETICS) {
            boolean owned = ShopTab.w.owned().contains(co.id());
            card(c, x, yy, cw, 24, RARITY[co.rarity()], a);
            s.text(c, co.name(), x + 9, yy + 4, 0.75f, PAPER, a);
            s.text(c, RARITY_NAME[co.rarity()] + "  ·  " + co.slot().toUpperCase(), x + 9, yy + 14, 0.5f, RARITY[co.rarity()], a);
            if (owned) s.text(c, "OWNED", x + cw - 40, yy + 9, 0.6f, GOLD, a);
            else if (co.price() > 0) {
                boolean afford = ShopTab.w.credits() >= co.price();
                s.button(c, x + cw - 66, yy + 3, 60, co.price() + " ✦", () -> {
                    if (afford) act(5, co.id(), 0);
                }, a * (afford ? 1 : 0.45f), dt);
            } else s.text(c, "PASS / CRATE", x + cw - 66, yy + 9, 0.5f, FAINT, a);
            yy += 28;
        }
    }

    private void pass(MeditationScreen s, DrawContext c, int x, int y, int w, int h, float a, float dt) {
        int xp = ShopTab.w.xp(), tier = Math.min(Shop.TIERS, xp / Shop.TIER_XP);
        s.text(c, Shop.SEASON.toUpperCase(), x, y, 0.75f, PAPER, a);
        s.text(c, "TIER " + tier + " / " + Shop.TIERS, x, y + 11, 0.6f, GOLD, a);
        // The bar to the next tier.
        int bw = Math.min(w, 300);
        float k = tier >= Shop.TIERS ? 1 : (xp % Shop.TIER_XP) / (float) Shop.TIER_XP;
        c.fill(x, y + 21, x + bw, y + 23, ((int) (0x22 * a) << 24) | 0xF0E9DC);
        c.fill(x, y + 21, x + (int) (bw * k), y + 23, ((int) (255 * a) << 24) | (GOLD & 0xFFFFFF));
        if (!ShopTab.w.premium()) {
            boolean afford = ShopTab.w.credits() >= Shop.PREMIUM_PRICE;
            s.button(c, x + bw - 130, y, 130, "Premium track  " + Shop.PREMIUM_PRICE + " ✦", () -> {
                if (afford) act(2, "", 0);
            }, a * (afford ? 1 : 0.45f), dt);
        } else s.text(c, "PREMIUM", x + bw - 46, y + 3, 0.7f, VERMILION, a);
        // The tiers, scrolling sideways with the tier you're on in view.
        int tw = 46, top = y + 30, n = Math.max(1, (w - 4) / (tw + 3));
        float want = MathHelper.clamp(tier - n / 2f, 0, Shop.TIERS - n);
        passScroll += (want - passScroll) * Math.min(1, dt * 6);
        for (int i = 0; i < n && i + (int) passScroll < Shop.TIERS; i++) {
            int t = i + (int) passScroll + 1, tx = x + i * (tw + 3);
            boolean reached = tier >= t;
            s.text(c, String.valueOf(t), tx + 2, top, 0.5f, reached ? GOLD : FAINT, a);
            for (int row = 0; row < 2; row++) {
                boolean prem = row == 1;
                int ty = top + 8 + row * 40;
                long bit = 1L << t;
                boolean claimed = ((prem ? ShopTab.w.premClaimed() : ShopTab.w.freeClaimed()) & bit) != 0;
                boolean can = reached && !claimed && (!prem || ShopTab.w.premium());
                c.fill(tx, ty, tx + tw, ty + 36, ((int) ((can ? 0x30 : 0x12) * a) << 24) | (can ? 0xD9472B : 0xF0E9DC));
                if (prem) c.fill(tx, ty, tx + tw, ty + 1, ((int) (255 * a) << 24) | (VERMILION & 0xFFFFFF));
                String r = Shop.reward(t, prem);
                String label = r.startsWith("credits:") ? r.substring(8) + " ✦" : r.equals("key") ? "KEY" : r.startsWith("cosmetic:") ? nameOf(r.substring(9)) : r;
                for (String part : wrap(label, 8)) {
                    s.text(c, part, tx + 3, ty + 5 + (label.length() > 8 ? 0 : 6), 0.5f, claimed ? FAINT : PAPER, a);
                    ty += 7;
                }
                if (claimed) s.text(c, "✓", tx + tw - 9, top + 8 + row * 40 + 26, 0.7f, GOLD, a);
                final int tt = t;
                if (can) s.button(c, tx + 2, top + 8 + row * 40 + 24, tw - 4, "Claim", () -> act(3, prem ? "premium" : "free", tt), a, dt);
            }
        }
    }

    private static String nameOf(String id) {
        Shop.Cosmetic c = Shop.cosmetic(id);
        return c == null ? id : c.name();
    }

    private static List<String> wrap(String s, int n) {
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : s.split(" ")) {
            if (line.length() + word.length() > n && line.length() > 0) {
                out.add(line.toString());
                line.setLength(0);
            }
            if (line.length() > 0) line.append(' ');
            line.append(word);
        }
        if (line.length() > 0) out.add(line.toString());
        return out.size() > 3 ? out.subList(0, 3) : out;
    }

    private void crates(MeditationScreen s, DrawContext c, int x, int y, int w, float a, float dt) {
        int cw = Math.min(w, 300);
        card(c, x, y, cw, 46, GOLD, a);
        s.text(c, "DOJO CRATE", x + 9, y + 5, 0.85f, PAPER, a);
        s.text(c, "A legendary within " + (Shop.PITY - ShopTab.w.pity()) + " more opens", x + 9, y + 17, 0.5f, SOFT, a);
        boolean key = ShopTab.w.keys() > 0, afford = ShopTab.w.credits() >= Shop.CRATE_PRICE;
        s.button(c, x + 9, y + 26, 86, "Open with a key", () -> {
            if (key) act(4, "key", 0);
        }, a * (key ? 1 : 0.45f), dt);
        s.button(c, x + 100, y + 26, 86, Shop.CRATE_PRICE + " ✦", () -> {
            if (afford) act(4, "credits", 0);
        }, a * (afford ? 1 : 0.45f), dt);
        // The last roll, flashing in.
        float since = (System.nanoTime() - rolledAt) / 1e9f;
        if (!ShopTab.w.lastRoll().isEmpty()) {
            float k = MathHelper.clamp(since / 0.3f, 0, 1);
            s.text(c, "YOU GOT", x + cw - 120, y + 8, 0.5f, SOFT, a);
            s.text(c, ShopTab.w.lastRoll(), x + cw - 120, y + 18, 0.7f + 0.3f * (1 - k), GOLD, a * k);
        }
        // The odds, on show.
        int yy = y + 54;
        s.text(c, "ODDS", x, yy, 0.55f, SOFT, a);
        int total = 0;
        for (String[] e : Shop.CRATE) total += Integer.parseInt(e[1]);
        for (String[] e : Shop.CRATE) {
            yy += 10;
            int rar = e[0].startsWith("rarity:") ? Integer.parseInt(e[0].substring(7)) : -1;
            s.text(c, e[2], x, yy, 0.6f, rar >= 0 ? RARITY[rar] : PAPER, a);
            String pct = String.format("%.1f%%", 100f * Integer.parseInt(e[1]) / total);
            s.text(c, pct, x + cw - 30, yy, 0.6f, PAPER, a);
        }
    }

    private void utility(MeditationScreen s, DrawContext c, int x, int y, int w, float a, float dt) {
        int cw = Math.min(w, 300), yy = y;
        for (Shop.Offer o : Shop.OFFERS) {
            boolean maxed = o.id().equals("pack9") && ShopTab.w.packSize() >= ShopTab.w.packMax();
            boolean afford = ShopTab.w.credits() >= o.price();
            card(c, x, yy, cw, 30, VERMILION, a);
            s.text(c, o.name(), x + 9, yy + 5, 0.8f, PAPER, a);
            s.text(c, maxed ? "As big as it gets" : ShopTab.w.packSize() + " / " + ShopTab.w.packMax() + " pack slots", x + 9, yy + 17, 0.5f, SOFT, a);
            if (!maxed) s.button(c, x + cw - 66, yy + 6, 60, o.price() + " ✦", () -> {
                if (afford) act(0, o.id(), 0);
            }, a * (afford ? 1 : 0.45f), dt);
            yy += 36;
        }
        yy += 6;
        s.title(c, x, yy, "TO ANOTHER GAME", "", a);
        yy += 16;
        int bw = 26;
        long have = ShopTab.w.credits();
        s.button(c, x, yy, bw, "-", () -> send = Math.max(10, send - (send > 100 ? 50 : 10)), a, dt);
        s.text(c, String.valueOf(send), x + bw + 8, yy + 5, 0.85f, PAPER, a);
        s.button(c, x + bw + 50, yy, bw, "+", () -> send = (int) Math.max(10, Math.min(have, send + (send >= 100 ? 50 : 10))), a, dt);
        int gx = x + bw * 2 + 60;
        for (String[] g : Shop.GAMES) {
            final String id = g[0];
            s.button(c, gx, yy, 110, "Send to " + g[1], () -> {
                if (have >= send) act(1, id, send);
            }, a * (have >= send ? 1 : 0.45f), dt);
            gx += 116;
        }
    }
}
