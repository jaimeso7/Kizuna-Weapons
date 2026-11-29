package net.pglol.katamod.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.client.Ui;
import net.pglol.katamod.BoutNet;

/**
 * The first one on the mat chooses the bout: three cards (the kind of bout) and who against (a challenger,
 * or bots), then Begin. Escape steps aside. The world keeps going behind it.
 */
public final class BoutSetupScreen extends Screen {
    private static final int INK = 0xEE0F1012, PAPER = 0xFFF2ECE0, DIM = 0xFF8E887C, GOLD = 0xFFE0A64A, AKA = 0xFFC8342B;
    private static final String[][] MODES = {
        {"勝負三本", "SHOBU SANBON", "Points. First to three.", "Fouls called."},
        {"喧嘩", "KENKA", "First knocked out loses.", "A free fight."},
        {"お山の大将", "OYAMA NO TAISHO", "King of the hill.", "Hold the mat for three minutes."},
    };
    private int mode = 0, bots = 0;
    private boolean sent;
    private final long openedAt = System.nanoTime();
    private final float[] hover = new float[5];

    public BoutSetupScreen() {
        super(Text.literal("The bout"));
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void renderBackground(DrawContext c, int mx, int my, float d) {
        // The mat stays in view: only a wash at the bottom, where the cards sit.
        c.fillGradient(0, height / 3, width, height, 0x00000000, 0xC0060608);
    }

    private float secs() {
        return (System.nanoTime() - openedAt) / 1e9f;
    }

    private static float ease(float x) {
        x = MathHelper.clamp(x, 0, 1);
        return 1 - (1 - x) * (1 - x) * (1 - x);
    }

    private int cardW() {
        return Math.min(150, (width - 80) / 3);
    }

    private int cardsY() {
        return height / 2 - 30;
    }

    private int cardX(int i) {
        int cw = cardW(), gap = 12, total = cw * 3 + gap * 2;
        return width / 2 - total / 2 + i * (cw + gap);
    }

    private int toggleY() {
        return cardsY() + 86;
    }

    @Override
    public void render(DrawContext c, int mx, int my, float d) {
        renderBackground(c, mx, my, d);
        var tr = textRenderer;
        float in = ease(secs() / 0.4f);
        int cw = cardW(), ch = 74, y0 = cardsY() + (int) (16 * (1 - in));
        // Heading.
        BoutHud.spaced(c, tr, "THE BOUT", width / 2f, y0 - 26, 0.9f, 4, Ui.alpha(GOLD, in));
        c.fill(width / 2 - 30, y0 - 14, width / 2 + 30, y0 - 13, Ui.alpha(GOLD, 0.6f * in));
        for (int i = 0; i < 3; i++) {
            int x = cardX(i);
            float k = ease((secs() - 0.06f * i) / 0.4f);
            boolean over = mx >= x && mx < x + cw && my >= y0 && my < y0 + ch;
            hover[i] += ((over ? 1 : 0) - hover[i]) * 0.25f;
            boolean sel = mode == i;
            int yy = y0 - (int) (3 * hover[i]) + (int) (10 * (1 - k));
            BoutHud.para(c, x, yy, cw, ch, 8, Ui.alpha(sel ? 0x1C1414 : 0x0F1012, 0.92f * k));
            if (sel) {
                BoutHud.para(c, x, yy + ch - 3, cw, 3, 0, Ui.alpha(AKA, k));
                BoutHud.para(c, x, yy, cw, 1, 0, Ui.alpha(GOLD, k));
            }
            String[] m = MODES[i];
            float ks = 1.9f;
            Ui.text(c, tr, m[0], x + cw / 2f - tr.getWidth(m[0]) * ks / 2, yy + 9, ks, Ui.alpha(sel ? PAPER : DIM, k));
            BoutHud.spaced(c, tr, m[1], x + cw / 2f, yy + 32, 0.62f, 2, Ui.alpha(sel ? GOLD : PAPER, k));
            Ui.text(c, tr, m[2], x + cw / 2f - tr.getWidth(m[2]) * 0.6f / 2, yy + 46, 0.6f, Ui.alpha(PAPER, 0.85f * k));
            Ui.text(c, tr, m[3], x + cw / 2f - tr.getWidth(m[3]) * 0.6f / 2, yy + 56, 0.6f, Ui.alpha(DIM, k));
        }
        // Who against.
        String[] who = mode == BoutNet.KOTH ? new String[] {"OTHERS LINE UP", "BOTS LINE UP"} : new String[] {"A CHALLENGER", "A BOT"};
        int ty = toggleY() + (int) (16 * (1 - in)), tw = 120;
        for (int i = 0; i < 2; i++) {
            int x = width / 2 - tw - 4 + i * (tw + 8);
            boolean over = mx >= x && mx < x + tw && my >= ty && my < ty + 16;
            hover[3 + i] += ((over ? 1 : 0) - hover[3 + i]) * 0.25f;
            boolean sel = bots == i;
            c.fill(x, ty, x + tw, ty + 16, Ui.alpha(sel ? 0xE0A64A : 0x0F1012, sel ? 0.95f * in : (0.8f + 0.15f * hover[3 + i]) * in));
            BoutHud.spaced(c, tr, who[i], x + tw / 2f, ty + 5, 0.6f, 2, Ui.alpha(sel ? 0x111111 : PAPER, in));
        }
        // Begin.
        int bw = 140, bx = width / 2 - bw / 2, by = ty + 30;
        boolean overB = mx >= bx && mx < bx + bw && my >= by && my < by + 20;
        float pulse = 0.85f + 0.15f * MathHelper.sin(secs() * 3);
        BoutHud.para(c, bx, by, bw, 20, 6, Ui.alpha(AKA, (overB ? 1 : 0.85f * pulse) * in));
        BoutHud.spaced(c, tr, "BEGIN", width / 2f, by + 6, 0.8f, 4, Ui.alpha(PAPER, in));
        String esc = "ESC  step aside";
        Ui.text(c, tr, esc, width / 2f - tr.getWidth(esc) * 0.55f / 2, by + 28, 0.55f, Ui.alpha(DIM, in));
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        int cw = cardW(), ch = 74, y0 = cardsY();
        for (int i = 0; i < 3; i++) {
            int x = cardX(i);
            if (mx >= x && mx < x + cw && my >= y0 && my < y0 + ch) {
                if (mode == i) choose(); // a second click on the chosen card begins
                mode = i;
                click();
                return true;
            }
        }
        int ty = toggleY(), tw = 120;
        for (int i = 0; i < 2; i++) {
            int x = width / 2 - tw - 4 + i * (tw + 8);
            if (mx >= x && mx < x + tw && my >= ty && my < ty + 16) {
                bots = i;
                click();
                return true;
            }
        }
        int bw = 140, bx = width / 2 - bw / 2, by = ty + 30;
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
        if (ClientPlayNetworking.canSend(BoutNet.Choose.ID)) ClientPlayNetworking.send(new BoutNet.Choose(mode, bots));
        close();
    }

    @Override
    public void close() {
        if (!sent) {
            sent = true;
            if (ClientPlayNetworking.canSend(BoutNet.Choose.ID)) ClientPlayNetworking.send(new BoutNet.Choose(-1, 0));
        }
        super.close();
    }

    /** The server takes the card back (stepped off, too long): gone without answering. */
    void dropped() {
        sent = true;
        super.close();
    }
}
