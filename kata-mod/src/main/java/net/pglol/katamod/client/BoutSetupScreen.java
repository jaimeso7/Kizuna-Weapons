package net.pglol.katamod.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.client.Ui;
import net.pglol.katamod.BoutNet;

/**
 * The first one on the mat chooses the bout: six cards (the kind of bout), then the settings under
 * them (who against, best of, the time, the bots' level), then Begin. Escape steps aside. The world
 * keeps going behind it.
 */
public final class BoutSetupScreen extends Screen {
    private static final int PAPER = 0xFFF2ECE0, DIM = 0xFF8E887C, GOLD = 0xFFE0A64A, AKA = 0xFFC8342B;
    private static final String[][] MODES = {
        {"勝負三本", "SHOBU SANBON", "Points. First to three.", "Fouls called."},
        {"一本勝負", "IPPON SHOBU", "Sudden death.", "First clean score wins."},
        {"喧嘩", "KENKA", "First knocked out loses.", "A free fight."},
        {"倒し", "TAKEDOWN", "Put them down three times.", "A free fight."},
        {"お山の大将", "OYAMA NO TAISHO", "King of the hill.", "Hold the mat."},
        {"百人組手", "GAUNTLET", "Bot after bot.", "How long can you last?"},
        {"乱戦", "RANSEN", "Teams: players and bots.", "Last side standing."},
    };
    /** The cards, in order, as the server's mode numbers. */
    private static final int[] MODE_OF = {BoutNet.OFFICIAL, BoutNet.SUDDEN, BoutNet.KNOCKOUT, BoutNet.TAKEDOWN, BoutNet.KOTH, BoutNet.GAUNTLET, BoutNet.BRAWL};
    private static final int[] ROUNDS = {1, 3, 5}, MINUTES = {1, 2, 3, 5};
    private static final String[] LEVELS = {"SHODAN", "NORMAL", "EXPERT", "MASTER"};

    private final boolean botsOnly;
    private int card = 0, bots = 0, rounds = 0, minutes = 2, level = 1;
    private boolean sent;
    private final long openedAt = System.nanoTime();
    private final float[] hover = new float[8];

    public BoutSetupScreen(boolean botsOnly) {
        super(Text.literal("The bout"));
        this.botsOnly = botsOnly;
        if (botsOnly) bots = 1;
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void renderBackground(DrawContext c, int mx, int my, float d) {
        c.fillGradient(0, height / 4, width, height, 0x00000000, 0xC8060608);
    }

    private float secs() {
        return (System.nanoTime() - openedAt) / 1e9f;
    }

    private static float ease(float x) {
        x = MathHelper.clamp(x, 0, 1);
        return 1 - (1 - x) * (1 - x) * (1 - x);
    }

    private int mode() {
        return MODE_OF[card];
    }

    private int cardW() {
        return Math.min(120, (width - 60) / 4);
    }

    private static final int CH = 62, GAP = 8;

    private int cardsY() {
        return height / 2 - 92;
    }

    private int cardX(int i) {
        int cw = cardW(), total = cw * 4 + GAP * 3;
        return width / 2 - total / 2 + (i % 4) * (cw + GAP);
    }

    private int cardY(int i) {
        return cardsY() + (i / 4) * (CH + GAP);
    }

    /** The settings rows: label, options, which is chosen, whether it applies to this bout. */
    private String[][] rowOptions() {
        String[] who = mode() == BoutNet.BRAWL ? new String[] {"TWO TEAMS", "CO-OP VS BOTS", "FREE FOR ALL"}
            : mode() == BoutNet.KOTH ? new String[] {"OTHERS LINE UP", "BOTS LINE UP"} : new String[] {"A CHALLENGER", "A BOT"};
        return new String[][] {who, {"BEST OF 1", "BEST OF 3", "BEST OF 5"}, {"1 MIN", "2 MIN", "3 MIN", "5 MIN"}, LEVELS};
    }

    private boolean rowOn(int r) {
        int m = mode();
        return switch (r) {
            case 0 -> (!botsOnly || m == BoutNet.BRAWL) && m != BoutNet.GAUNTLET;
            case 1 -> m != BoutNet.KOTH && m != BoutNet.GAUNTLET && m != BoutNet.BRAWL;
            case 2 -> m != BoutNet.GAUNTLET;
            default -> bots >= 1 || botsOnly || m == BoutNet.GAUNTLET || m == BoutNet.BRAWL;
        };
    }

    private int rowSel(int r) {
        return switch (r) {
            case 0 -> mode() != BoutNet.BRAWL && bots > 1 ? 1 : bots;
            case 1 -> rounds;
            case 2 -> minutes;
            default -> level;
        };
    }

    private void rowSet(int r, int v) {
        switch (r) {
            case 0 -> bots = v;
            case 1 -> rounds = v;
            case 2 -> minutes = v;
            default -> level = v;
        }
    }

    private int rowsY() {
        return cardY(4) + CH + 14;
    }

    private static final int ROW_H = 15, ROW_GAP = 5, OPT_W = 74;

    private int optX(int r, int i) {
        int n = rowOptions()[r].length, total = n * OPT_W + (n - 1) * 4;
        return width / 2 - total / 2 + i * (OPT_W + 4);
    }

    private int rowY(int r) {
        return rowsY() + r * (ROW_H + ROW_GAP);
    }

    private int beginY() {
        return rowY(3) + ROW_H + 12;
    }

    @Override
    public void render(DrawContext c, int mx, int my, float d) {
        renderBackground(c, mx, my, d);
        var tr = textRenderer;
        float in = ease(secs() / 0.4f);
        int cw = cardW(), drop = (int) (14 * (1 - in));
        int hy = cardsY() - 24 + drop;
        BoutHud.spaced(c, tr, botsOnly ? "TRAINING" : "THE BOUT", width / 2f, hy, 0.9f, 4, Ui.alpha(GOLD, in));
        c.fill(width / 2 - 30, hy + 11, width / 2 + 30, hy + 12, Ui.alpha(GOLD, 0.6f * in));
        for (int i = 0; i < MODES.length; i++) {
            int x = cardX(i);
            float k = ease((secs() - 0.04f * i) / 0.4f);
            int y0 = cardY(i) + drop;
            boolean over = mx >= x && mx < x + cw && my >= y0 && my < y0 + CH;
            hover[i] += ((over ? 1 : 0) - hover[i]) * 0.25f;
            boolean sel = card == i;
            int yy = y0 - (int) (3 * hover[i]) + (int) (8 * (1 - k));
            BoutHud.para(c, x, yy, cw, CH, 7, Ui.alpha(sel ? 0x1C1414 : 0x0F1012, 0.92f * k));
            if (sel) {
                BoutHud.para(c, x, yy + CH - 3, cw, 3, 0, Ui.alpha(AKA, k));
                BoutHud.para(c, x, yy, cw, 1, 0, Ui.alpha(GOLD, k));
            }
            String[] m = MODES[i];
            float ks = 1.6f;
            Ui.text(c, tr, m[0], x + cw / 2f - tr.getWidth(m[0]) * ks / 2, yy + 7, ks, Ui.alpha(sel ? PAPER : DIM, k));
            BoutHud.spaced(c, tr, m[1], x + cw / 2f, yy + 27, 0.58f, 2, Ui.alpha(sel ? GOLD : PAPER, k));
            Ui.text(c, tr, m[2], x + cw / 2f - tr.getWidth(m[2]) * 0.56f / 2, yy + 39, 0.56f, Ui.alpha(PAPER, 0.85f * k));
            Ui.text(c, tr, m[3], x + cw / 2f - tr.getWidth(m[3]) * 0.56f / 2, yy + 48, 0.56f, Ui.alpha(DIM, k));
        }
        // The settings.
        String[][] opts = rowOptions();
        for (int r = 0; r < opts.length; r++) {
            boolean on = rowOn(r);
            int ry = rowY(r) + drop;
            for (int i = 0; i < opts[r].length; i++) {
                int x = optX(r, i);
                boolean over = on && mx >= x && mx < x + OPT_W && my >= ry && my < ry + ROW_H;
                boolean sel = rowSel(r) == i;
                float a = on ? in : 0.3f * in;
                c.fill(x, ry, x + OPT_W, ry + ROW_H, Ui.alpha(sel ? 0xE0A64A : 0x0F1012, sel ? 0.95f * a : (0.78f + (over ? 0.15f : 0)) * a));
                BoutHud.spaced(c, tr, opts[r][i], x + OPT_W / 2f, ry + 5, 0.52f, 1, Ui.alpha(sel ? 0x111111 : PAPER, a));
            }
        }
        // Begin.
        int bw = 140, bx = width / 2 - bw / 2, by = beginY() + drop;
        boolean overB = mx >= bx && mx < bx + bw && my >= by && my < by + 20;
        float pulse = 0.85f + 0.15f * MathHelper.sin(secs() * 3);
        BoutHud.para(c, bx, by, bw, 20, 6, Ui.alpha(AKA, (overB ? 1 : 0.85f * pulse) * in));
        BoutHud.spaced(c, tr, "BEGIN", width / 2f, by + 6, 0.8f, 4, Ui.alpha(PAPER, in));
        String esc = "ESC  step aside";
        Ui.text(c, tr, esc, width / 2f - tr.getWidth(esc) * 0.55f / 2, by + 27, 0.55f, Ui.alpha(DIM, in));
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        int cw = cardW();
        for (int i = 0; i < MODES.length; i++) {
            int x = cardX(i), y0 = cardY(i);
            if (mx >= x && mx < x + cw && my >= y0 && my < y0 + CH) {
                if (card == i) choose(); // a second click on the chosen card begins
                card = i;
                click();
                return true;
            }
        }
        String[][] opts = rowOptions();
        for (int r = 0; r < opts.length; r++) {
            if (!rowOn(r)) continue;
            int ry = rowY(r);
            for (int i = 0; i < opts[r].length; i++) {
                int x = optX(r, i);
                if (mx >= x && mx < x + OPT_W && my >= ry && my < ry + ROW_H) {
                    rowSet(r, i);
                    click();
                    return true;
                }
            }
        }
        int bw = 140, bx = width / 2 - bw / 2, by = beginY();
        if (mx >= bx && mx < bx + bw && my >= by && my < by + 20) {
            choose();
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    private void click() {
        if (client != null && client.player != null) client.player.playSound(net.minecraft.sound.SoundEvents.UI_BUTTON_CLICK.value(), 0.4f, 1.3f);
    }

    private void choose() {
        if (sent) return;
        sent = true;
        if (ClientPlayNetworking.canSend(BoutNet.Choose.ID))
            ClientPlayNetworking.send(new BoutNet.Choose(mode(), mode() == BoutNet.BRAWL ? bots : botsOnly ? 1 : Math.min(1, bots), ROUNDS[rounds], MINUTES[minutes], level));
        close();
    }

    @Override
    public void close() {
        if (!sent) {
            sent = true;
            if (ClientPlayNetworking.canSend(BoutNet.Choose.ID)) ClientPlayNetworking.send(new BoutNet.Choose(-1, 0, 1, 3, 1));
        }
        super.close();
    }

    /** The server takes the card back (stepped off, too long): gone without answering. */
    void dropped() {
        sent = true;
        super.close();
    }
}
