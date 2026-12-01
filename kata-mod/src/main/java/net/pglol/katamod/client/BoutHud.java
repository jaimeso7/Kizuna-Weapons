package net.pglol.katamod.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.client.Ui;
import net.pglol.katamod.BoutNet;

/**
 * The tournament scorecard, for the two on the mat and everyone in the stands: a slanted vermilion plate
 * for aka and an indigo one for ao either side of the clock, each with its score, three point pips and
 * its penalties; a score punches up and flashes its plate. The referee's calls sweep across the middle
 * of the screen on a brush band in the scorer's colour: the call in kanji, its name under it.
 */
public final class BoutHud {
    private BoutHud() {}

    private static final int AKA = 0xFFC8342B, AKA_DARK = 0xFF6E1914, AO = 0xFF2F4FC2, AO_DARK = 0xFF16245E, GOLD = 0xFFE0A64A;
    private static final int INK = 0xEE0F1012, PAPER = 0xFFF2ECE0, DIM = 0xFF8E887C;

    private static BoutNet.Bout bout;
    private static long heardAt, shownAt, callAt, akaFlash, aoFlash;
    private static int lastSeq = -1, lastAka, lastAo;
    private static boolean shown;

    static void heard(BoutNet.Bout b) {
        long now = System.nanoTime();
        if (b.phase() != 0 && (bout == null || bout.phase() == 0)) shownAt = now;
        if (bout != null && b.phase() != 0) {
            if (b.akaScore() > lastAka) akaFlash = now;
            if (b.aoScore() > lastAo) aoFlash = now;
        }
        if (b.seq() != lastSeq && !b.romaji().isEmpty() && b.phase() >= 2) callAt = now;
        lastSeq = b.seq();
        lastAka = b.akaScore();
        lastAo = b.aoScore();
        bout = b;
        heardAt = now;
    }

    private static float secs(long since) {
        return (System.nanoTime() - since) / 1e9f;
    }

    private static float ease(float x) {
        x = MathHelper.clamp(x, 0, 1);
        return 1 - (1 - x) * (1 - x) * (1 - x);
    }

    static void render(DrawContext c) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (bout == null || mc.options.hudHidden || mc.player == null) return;
        if (bout.phase() == 0 || secs(heardAt) > 3) return;
        TextRenderer tr = mc.textRenderer;
        int w = c.getScaledWindowWidth(), h = c.getScaledWindowHeight(), cx = w / 2;
        float in = ease(secs(shownAt) / 0.45f);
        if (bout.phase() == 1 || bout.phase() == 6) {
            waiting(c, tr, cx, (int) (-30 + 40 * in) + net.pglol.kata.client.Hud.topBar());
            return;
        }
        if (bout.phase() == 7) {
            lineup(c, tr, cx, (int) (-30 + 40 * in) + net.pglol.kata.client.Hud.topBar());
            callout(c, tr, w, h);
            return;
        }
        // Below the lock-on letterbox bar when it's closed.
        int y = (int) (-40 + 48 * in) + net.pglol.kata.client.Hud.topBar();
        card(c, tr, cx, y);
        callout(c, tr, w, h);
    }

    private static void waiting(DrawContext c, TextRenderer tr, int cx, int y) {
        String a = "ON THE MAT", b = bout.phase() == 6 ? bout.aka() + " is choosing the bout"
            : bout.waitSecs() > 0 ? "Waiting for an opponent  ·  a bot steps up in " + bout.waitSecs() : "Waiting for a challenger  ·  step onto the mat";
        int bw = Math.max(spacedWidth(tr, a, 0.7f, 2), (int) (tr.getWidth(b) * 0.75f)) + 28;
        para(c, cx - bw / 2f, y, bw, 24, 8, INK);
        spaced(c, tr, a, cx, y + 5, 0.7f, 2, GOLD);
        Ui.text(c, tr, b, cx - tr.getWidth(b) * 0.75f / 2, y + 14, 0.75f, PAPER);
    }

    private static String modeName(int m) {
        return switch (m) {
            case BoutNet.KNOCKOUT -> "KENKA";
            case BoutNet.KOTH -> "OYAMA NO TAISHO";
            case BoutNet.SUDDEN -> "IPPON SHOBU";
            case BoutNet.TAKEDOWN -> "TAKEDOWN";
            case BoutNet.GAUNTLET -> "GAUNTLET";
            default -> "SHOBU SANBON";
        };
    }

    /** King of the hill between rounds: the king, the line, and when the next one steps in. */
    private static void lineup(DrawContext c, TextRenderer tr, int cx, int y) {
        String a = "OYAMA NO TAISHO";
        String b = bout.line().isEmpty() ? "Step onto the mat to join the line" : bout.waitSecs() > 0 ? "Next round in " + bout.waitSecs() : "Next round";
        int bw = Math.max(200, (int) (tr.getWidth(b) * 0.75f) + 28);
        para(c, cx - bw / 2f, y, bw, 24, 8, INK);
        spaced(c, tr, a, cx, y + 5, 0.7f, 2, GOLD);
        Ui.text(c, tr, b, cx - tr.getWidth(b) * 0.75f / 2, y + 14, 0.75f, PAPER);
        kingAndLine(c, tr, cx, y + 30, bout.aka(), bout.akaScore());
    }

    /** The king (crowned) and the line under, each with their points. */
    private static void kingAndLine(DrawContext c, TextRenderer tr, int cx, int y, String kingName, int kingPts) {
        java.util.List<String> parts = new java.util.ArrayList<>();
        if (!kingName.isEmpty()) parts.add("\u2605 " + kingName.toUpperCase() + "  " + kingPts);
        if (!bout.line().isEmpty()) for (String s : bout.line().split(",")) {
            int i = s.lastIndexOf(':');
            parts.add((i > 0 ? s.substring(0, i) : s).toUpperCase() + "  " + (i > 0 ? s.substring(i + 1) : "0"));
        }
        if (parts.isEmpty()) return;
        float sc = 0.6f;
        int total = 0;
        for (String p : parts) total += (int) (tr.getWidth(p) * sc) + 14;
        float x = cx - total / 2f;
        for (int i = 0; i < parts.size(); i++) {
            String p = parts.get(i);
            int pw = (int) (tr.getWidth(p) * sc) + 8;
            c.fill((int) x, y, (int) x + pw, y + 10, i == 0 && !kingName.isEmpty() ? Ui.alpha(GOLD, 0.85f) : INK);
            Ui.text(c, tr, p, x + 4, y + 2, sc, i == 0 && !kingName.isEmpty() ? 0xFF111111 : PAPER);
            x += pw + 6;
        }
    }

    /** The card: aka's plate, the clock, ao's plate. */
    private static void card(DrawContext c, TextRenderer tr, int cx, int y) {
        int ph = 28, clockW = 58, plateW = 132;
        // The clock.
        para(c, cx - clockW / 2f, y, clockW, ph, 6, INK);
        c.fill(cx - clockW / 2 + 6, y, cx + clockW / 2 - 6, y + 1, GOLD);
        String time = bout.left() / 60 + ":" + String.format("%02d", bout.left() % 60);
        spaced(c, tr, modeName(bout.mode()), cx, y + 4, 0.45f, 1, DIM);
        float ts = 1.35f;
        boolean low = bout.left() <= 15 && bout.phase() == 3;
        Ui.text(c, tr, time, cx - tr.getWidth(time) * ts / 2, y + 12, ts, low && (System.currentTimeMillis() / 400) % 2 == 0 ? AKA : PAPER);
        plate(c, tr, cx - clockW / 2f - 2, y, plateW, ph, true, bout.aka(), bout.akaScore(), bout.akaFouls(), bout.you() == 1, akaFlash);
        plate(c, tr, cx + clockW / 2f + 2, y, plateW, ph, false, bout.ao(), bout.aoScore(), bout.aoFouls(), bout.you() == 2, aoFlash);
        if (bout.bestOf() > 1) {
            // The match: a pip for each round won, either side of the clock.
            int need = bout.bestOf() / 2 + 1;
            for (int i = 0; i < need; i++) {
                diamond(c, cx - clockW / 2f - 8 - i * 7, y + ph + (bout.mode() == BoutNet.OFFICIAL || bout.mode() == BoutNet.SUDDEN ? 6 : 12), 2.5f, i < bout.akaRounds() ? GOLD : Ui.alpha(PAPER, 0.25f));
                diamond(c, cx + clockW / 2f + 8 + i * 7, y + ph + (bout.mode() == BoutNet.OFFICIAL || bout.mode() == BoutNet.SUDDEN ? 6 : 12), 2.5f, i < bout.aoRounds() ? GOLD : Ui.alpha(PAPER, 0.25f));
            }
        }
        if (bout.mode() == BoutNet.KNOCKOUT || bout.mode() == BoutNet.TAKEDOWN || bout.mode() == BoutNet.GAUNTLET) {
            // Health, both sides, draining in from the clock.
            hpBar(c, cx - clockW / 2f - 2, y + ph + 3, plateW, true, bout.akaHp());
            hpBar(c, cx + clockW / 2f + 2, y + ph + 3, plateW, false, bout.aoHp());
        }
        if (bout.mode() == BoutNet.KOTH && !bout.line().isEmpty()) kingAndLine(c, tr, cx, y + ph + 14, "", 0);
    }

    private static final java.util.Map<Boolean, Float> HP_SHOWN = new java.util.HashMap<>();

    private static void hpBar(DrawContext c, float inner, int y, int bw, boolean left, int hp) {
        float k = MathHelper.clamp(hp / 100f, 0, 1);
        float was = HP_SHOWN.getOrDefault(left, k);
        was += (k - was) * 0.06f; // the lost part trails off
        if (was < k) was = k;
        HP_SHOWN.put(left, was);
        int col = left ? AKA : AO;
        float x0 = left ? inner - bw : inner;
        c.fill((int) x0, y, (int) (x0 + bw), y + 6, 0xCC0B0B0D);
        // From the outer end in: what's left sits against the far edge, draining towards it.
        if (left) {
            c.fill((int) (inner - bw * was), y + 1, (int) inner, y + 5, Ui.alpha(0xFFFFFF, 0.5f));
            c.fill((int) (inner - bw * k), y + 1, (int) inner, y + 5, col);
        } else {
            c.fill((int) inner, y + 1, (int) (inner + bw * was), y + 5, Ui.alpha(0xFFFFFF, 0.5f));
            c.fill((int) inner, y + 1, (int) (inner + bw * k), y + 5, col);
        }
    }

    /** One side's plate, slanting away from the clock: name, pips, penalties, and the score at the inner end. */
    private static void plate(DrawContext c, TextRenderer tr, float inner, int y, int pw, int ph, boolean left, String name, int score, int fouls, boolean you, long flashAt) {
        int col = left ? AKA : AO, dark = left ? AKA_DARK : AO_DARK;
        float x0 = left ? inner - pw : inner;
        para(c, x0, y, pw, ph, left ? 8 : -8, dark);
        // The bright band, fading out towards the far end.
        int steps = 10;
        for (int i = 0; i < steps; i++) {
            float k = 1 - i / (float) steps;
            float bx = left ? inner - 30 - (pw - 30) * (i + 1) / (float) steps : inner + 30 + (pw - 30) * i / (float) steps;
            para(c, bx, y, (pw - 30) / (float) steps + 0.5f, ph, left ? 8 : -8, Ui.alpha(col, 0.25f + 0.65f * k));
        }
        // The score box at the inner end, punching up when it changes.
        float fk = Math.max(0, 1 - secs(flashAt) / 0.6f);
        float bx = left ? inner - 30 : inner;
        c.fill((int) bx, y, (int) bx + 30, y + ph, 0xFF0B0B0D);
        c.fill((int) bx, y + ph - 2, (int) bx + 30, y + ph, col);
        if (fk > 0) c.fill((int) bx, y, (int) bx + 30, y + ph, Ui.alpha(0xFFFFFF, 0.55f * fk));
        String s = String.valueOf(score);
        float ss = 2f + 0.8f * fk * fk;
        Ui.text(c, tr, s, bx + 15 - tr.getWidth(s) * ss / 2, y + ph / 2f - 4 * ss + 1, ss, PAPER);
        if (fk > 0) para(c, x0, y, pw - 30, ph, left ? 8 : -8, Ui.alpha(0xFFFFFF, 0.3f * fk));
        // Name, side, pips, penalties.
        String side = left ? "AKA" : "AO";
        String nm = name.toUpperCase();
        while (nm.length() > 3 && tr.getWidth(nm) * 0.7f > pw - 60) nm = nm.substring(0, nm.length() - 1);
        float tx = left ? x0 + 14 : inner + 36;
        Ui.text(c, tr, side, tx, y + 4, 0.5f, Ui.alpha(PAPER, 0.7f));
        Ui.text(c, tr, nm, tx, y + 10, 0.7f, PAPER);
        if (bout.mode() == BoutNet.OFFICIAL) for (int i = 0; i < 3; i++) {
            float px = tx + 3 + i * 9, py = y + 22;
            diamond(c, px, py, 3, score > i ? PAPER : Ui.alpha(PAPER, 0.22f));
        }
        for (int i = 0; i < Math.min(4, fouls); i++) {
            float px = tx + 34 + i * 5;
            c.fill((int) px, y + 19, (int) px + 3, y + 25, GOLD);
        }
        if (you) spaced(c, tr, "YOU", left ? x0 + pw / 2f : inner + pw / 2f, y + ph + 3, 0.5f, 2, col);
    }

    /** The referee's call: big kanji over a brush band, its name under, sweeping in and fading. */
    private static void callout(DrawContext c, TextRenderer tr, int w, int h) {
        if (bout.romaji().isEmpty()) return;
        float t = secs(callAt), life = bout.minor() ? 1.3f : 2.4f;
        if (t > life) return;
        float a = t < 0.12f ? t / 0.12f : t > life - 0.4f ? (life - t) / 0.4f : 1;
        int col = switch (bout.side()) { case 1 -> AKA; case 2 -> AO; case 3 -> GOLD; default -> 0xFF1A1A1D; };
        if (bout.minor()) {
            int y = 46 + net.pglol.kata.client.Hud.topBar();
            float x = bout.side() == 1 ? w / 2f - 140 : w / 2f + 140;
            spaced(c, tr, bout.romaji(), x, y, 0.75f, 2, Ui.alpha(col, a));
            Ui.text(c, tr, bout.sub(), x - tr.getWidth(bout.sub()) * 0.6f / 2, y + 9, 0.6f, Ui.alpha(PAPER, a * 0.9f));
            return;
        }
        int cy = (int) (h * 0.3f);
        // The band: swept across from the left, with a bright leading edge.
        float sweep = ease(t / 0.22f);
        float bw = w * 0.62f * sweep, bx = w / 2f - w * 0.31f;
        para(c, bx, cy - 22, bw, 44, 14, Ui.alpha(col, 0.82f * a));
        para(c, bx, cy + 22, bw, 2, 0, Ui.alpha(0xFFFFFF, 0.5f * a));
        if (sweep < 1) c.fill((int) (bx + bw - 3), cy - 22, (int) (bx + bw), cy + 22, Ui.alpha(0xFFFFFF, 0.9f * a));
        // The kanji: in from the right a touch, settling.
        float k = ease((t - 0.08f) / 0.3f);
        float ks = 3.2f + 0.6f * (1 - k);
        String kj = bout.kanji();
        float kx = w / 2f - tr.getWidth(kj) * ks / 2 + 26 * (1 - k);
        Ui.text(c, tr, kj, kx + 1.5f, cy - 15 + 1.5f, ks, Ui.alpha(0x000000, 0.5f * a * k));
        Ui.text(c, tr, kj, kx, cy - 15, ks, Ui.alpha(PAPER, a * k));
        // Its name under, letterspaced, and the line under that.
        float r = ease((t - 0.2f) / 0.3f);
        spaced(c, tr, bout.romaji(), w / 2f, cy + 28, 0.8f, 3, Ui.alpha(PAPER, a * r));
        if (!bout.sub().isEmpty()) Ui.text(c, tr, bout.sub(), w / 2f - tr.getWidth(bout.sub()) * 0.7f / 2, cy + 39, 0.7f, Ui.alpha(DIM, a * r));
    }

    // ---- drawing ----

    /** A parallelogram, slant pixels across at the top (positive leans right). */
    static void para(DrawContext c, float x, float y, float w, float h, float slant, int col) {
        float tl, tr, bl, br;
        if (slant >= 0) {
            tl = x + slant;
            tr = x + w;
            bl = x;
            br = x + w - slant;
        } else {
            tl = x;
            tr = x + w + slant;
            bl = x - slant;
            br = x + w;
        }
        Ui.tri(c, tl, y, bl, y + h, br, y + h, col);
        Ui.tri(c, tl, y, br, y + h, tr, y, col);
    }

    private static void diamond(DrawContext c, float x, float y, float r, int col) {
        Ui.tri(c, x, y - r, x - r, y, x + r, y, col);
        Ui.tri(c, x - r, y, x, y + r, x + r, y, col);
    }

    private static int spacedWidth(TextRenderer tr, String s, float scale, float gap) {
        return (int) (tr.getWidth(s) * scale + gap * Math.max(0, s.length() - 1));
    }

    /** Letterspaced text, centred on cx. */
    static void spaced(DrawContext c, TextRenderer tr, String s, float cx, float y, float scale, float gap, int col) {
        float x = cx - spacedWidth(tr, s, scale, gap) / 2f;
        for (int i = 0; i < s.length(); i++) {
            String ch = String.valueOf(s.charAt(i));
            Ui.text(c, tr, ch, x, y, scale, col);
            x += tr.getWidth(ch) * scale + gap;
        }
    }
}
