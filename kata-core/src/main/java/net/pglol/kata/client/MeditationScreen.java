package net.pglol.kata.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.item.ArmorItem;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.PotionItem;
import net.minecraft.item.tooltip.TooltipType;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.Fighting;
import net.pglol.kata.KataNet;
import net.pglol.kata.Kit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The meditation menu: Kata's own pause menu (Esc opens it on System, E on Equipment). The world keeps
 * running and the fighter settles into meditation where they stand, the camera easing a little aside.
 *
 * Ink and seal: four hanko seals along the top of an ink panel (装 equipment, 蔵 storage, 型 the combat
 * deck, 心 the system), the chosen one stamped in vermilion with a brush stroke gliding under it. The
 * panel wipes open from its slanted edge, the seals drop in one by one, rows and cards stagger in; each
 * thing under the mouse lifts and lights; a new tab slides in from the side it's on; closing plays it
 * all back out. Over the world, top left: the fighter's sheet (state, style, health, protection, weight,
 * mobility). Moving, jumping or a click out on the world ends it.
 */
public class MeditationScreen extends Screen {
    public static final int EQUIPMENT = 0, INVENTORY = 1, DECK = 2, SYSTEM = 3;

    private static final int VERMILION = 0xFFD9472B, GOLD = 0xFFE0A64A, PAPER = 0xFFF0E9DC, SOFT = 0xFFA79F8E, FAINT = 0xFF5F5A52;
    private static final int INK = 0xF0111214, INK2 = 0xFF17181B, LINE = 0x26F0E9DC;
    private static final String[] SEALS = {"装", "蔵", "型", "心"}, NAMES = {"EQUIPMENT", "STORAGE", "COMBAT DECK", "SYSTEM"};

    private static int lastTab = EQUIPMENT;
    private int tab, prevTab;
    private int selDoll = -1, selSlot = -1;
    private final List<Hot> hots = new ArrayList<>();
    private final Map<String, Float> anim = new HashMap<>();
    private long openedAt, tabAt, closingAt, lastFrame;
    private float barX = Float.NaN;
    private int mouseX, mouseY;

    private record Hot(int x, int y, int w, int h, Runnable run) { }

    public MeditationScreen() {
        this(lastTab == SYSTEM ? EQUIPMENT : lastTab);
    }

    public MeditationScreen(int tab) {
        super(Text.literal("Meditation"));
        this.tab = this.prevTab = tab;
    }

    // ---- open and close ----

    @Override
    protected void init() {
        if (openedAt == 0) openedAt = tabAt = System.nanoTime();
        // Opened, or back from Options or Controls: meditating again.
        if (!Meditate.local && client != null && client.player != null) {
            Meditate.open(client.player);
            Fight.send(KataNet.MEDITATE, 1, 0);
        }
    }

    @Override
    public void removed() {
        Meditate.close(MinecraftClient.getInstance().player);
        Fight.send(KataNet.MEDITATE, 0, 0);
        lastTab = tab;
    }

    /** Plays the menu back out, then closes. */
    @Override
    public void close() {
        if (closingAt == 0) closingAt = System.nanoTime();
    }

    private void closeNow() {
        super.close();
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    private float since(long t) {
        return (System.nanoTime() - t) / 1e9f;
    }

    /** How far the menu is open (0..1): in over 0.5 s, out over 0.2 s. */
    private float open() {
        if (closingAt != 0) return 1 - MathHelper.clamp(since(closingAt) / 0.2f, 0, 1);
        return MathHelper.clamp(since(openedAt) / 0.5f, 0, 1);
    }

    private static float ease(float x) {
        x = MathHelper.clamp(x, 0, 1);
        return 1 - (1 - x) * (1 - x) * (1 - x);
    }

    /** Ease out with a little overshoot (things that drop in and settle). */
    private static float back(float x) {
        x = MathHelper.clamp(x, 0, 1);
        float s = 1.7f;
        return 1 + (s + 1) * (float) Math.pow(x - 1, 3) + s * (float) Math.pow(x - 1, 2);
    }

    /** The staggered entrance of item i of a group that starts at start seconds. */
    private float stagger(float start, int i, float each) {
        if (closingAt != 0) return open();
        return ease((since(openedAt) - start - i * each) / 0.28f);
    }

    /** A smoothed hover value for this key (0..1), rising fast and falling slower. */
    private float hover(String key, boolean on, float dt) {
        float v = anim.getOrDefault(key, 0f);
        v = MathHelper.clamp(v + (on ? dt * 9 : -dt * 5), 0, 1);
        anim.put(key, v);
        return v * v * (3 - 2 * v);
    }

    private boolean over(int x, int y, int w, int h) {
        return mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h && closingAt == 0;
    }

    private void tabTo(int t) {
        if (t == tab) return;
        prevTab = tab;
        tab = t;
        tabAt = System.nanoTime();
        selDoll = selSlot = -1;
    }

    // ---- input ----

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        var o = MinecraftClient.getInstance().options;
        if (o.forwardKey.matchesKey(key, scan) || o.backKey.matchesKey(key, scan) || o.leftKey.matchesKey(key, scan) || o.rightKey.matchesKey(key, scan)
            || o.jumpKey.matchesKey(key, scan) || o.inventoryKey.matchesKey(key, scan)) {
            close();
            return true;
        }
        // 1-4 jump between the seals.
        if (key >= 49 && key <= 52) {
            tabTo(key - 49);
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (closingAt != 0) return true;
        for (Hot h : hots) {
            if (mx >= h.x && mx < h.x + h.w && my >= h.y && my < h.y + h.h) {
                h.run.run();
                MinecraftClient.getInstance().getSoundManager().play(net.minecraft.client.sound.PositionedSoundInstance.master(
                    net.minecraft.sound.SoundEvents.BLOCK_BAMBOO_WOOD_BUTTON_CLICK_ON, 1.4f, 0.5f));
                return true;
            }
        }
        // A click out on the world (where the fighter sits): that's an attack, and it ends the meditation.
        if (mx < panelX() - 30 && button == 0) {
            close();
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    // ---- layout ----

    private int panelX() {
        return (int) (width * 0.5f);
    }

    private int panelW() {
        return width - panelX() - 14;
    }

    // ---- drawing ----

    @Override
    public void renderBackground(DrawContext c, int mx, int my, float delta) {
        // The world stays live and clear where the fighter is; ink rises behind the panel from its
        // slanted edge.
        float o = ease(open());
        int from = (int) (width * 0.36f), steps = 36;
        for (int i = 0; i < steps; i++) {
            int x0 = from + (width - from) * i / steps, x1 = from + (width - from) * (i + 1) / steps;
            float k = (i + 0.5f) / steps;
            c.fill(x0, 0, x1, height, ((int) (0xC0 * k * k * o) << 24) | 0x0A0B0D);
        }
        c.fillGradient(0, 0, width, 44, Ui.alpha(0x000000, 0.45f * o), 0);
        c.fillGradient(0, height - 44, width, height, 0, Ui.alpha(0x000000, 0.55f * o));
    }

    @Override
    public void render(DrawContext c, int mx, int my, float delta) {
        long now = System.nanoTime();
        float dt = lastFrame == 0 ? 0.016f : Math.min(0.1f, (now - lastFrame) / 1e9f);
        lastFrame = now;
        mouseX = mx;
        mouseY = my;
        if (closingAt != 0 && since(closingAt) > 0.2f) {
            closeNow();
            return;
        }
        super.render(c, mx, my, delta);
        hots.clear();
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return;
        float o = open();
        sheet(c, mc, o);
        int px = panelX(), pw = panelW(), top = 30, ph = height - 62;
        // The panel: wiped open across from its slanted left edge.
        float wipe = ease(closingAt != 0 ? o : (since(openedAt) - 0.05f) / 0.4f);
        int shown = (int) (pw * wipe);
        if (shown > 4) {
            slanted(c, px + pw - shown, top, shown, ph, 14, INK);
            c.fill(px + pw - shown + 14, top, px + pw, top + 1, Ui.alpha(0xF0E9DC, 0.18f));
            // The enso, faint behind everything, turning slowly.
            enso(c, px + pw * 0.62f, top + ph * 0.58f, Math.min(pw, ph) * 0.34f, Ui.alpha(0xF0E9DC, 0.04f * wipe), since(openedAt));
        }
        seals(c, mc, px + 22, top + 10, pw - 34, dt);
        // The tab's content: slid in from the side it's on, fading up.
        float tk = ease(since(tabAt) / 0.25f);
        float dir = tab > prevTab ? 1 : tab < prevTab ? -1 : 0;
        int cx = px + 26, cy = top + 56, cw = pw - 40;
        c.enableScissor(px + 10, top + 46, px + pw, top + ph);
        c.getMatrices().push();
        c.getMatrices().translate(dir * 18 * (1 - tk) + (1 - wipe) * 30, 0, 0);
        float alpha = tk * wipe;
        switch (tab) {
            case EQUIPMENT -> equipment(c, mc, cx, cy, cw, ph - 70, alpha, dt);
            case INVENTORY -> inventory(c, mc, cx, cy, cw, ph - 70, alpha, dt);
            case DECK -> deck(c, mc, cx, cy, cw, alpha, dt);
            default -> system(c, mc, cx, cy, cw, alpha, dt);
        }
        c.getMatrices().pop();
        c.disableScissor();
        // The hint along the bottom.
        String hint = "MOVE TO RISE      ESC TO CLOSE      1-4 SEALS";
        spaced(c, hint, width / 2f, height - 18, 0.55f, 1.5f, Ui.alpha(SOFT, 0.6f * o));
    }

    // ---- the sheet, top left over the world ----

    private void sheet(DrawContext c, MinecraftClient mc, float o) {
        var p = mc.player;
        float k = stagger(0.1f, 0, 0);
        int x = (int) (20 - 16 * (1 - k)), y = 22;
        int a = (int) (255 * k * o);
        if (a < 8) return;
        float fa = k * o;
        // The seal of the state, and the title.
        int st = Meditate.state(p.getId());
        boolean calm = st == 2;
        c.fill(x, y, x + 22, y + 22, Ui.alpha(calm ? VERMILION : 0x2A2B2F, fa));
        Ui.text(c, textRenderer, "瞑", x + 3, y + 3, 1.5f, Ui.alpha(PAPER, fa));
        Ui.text(c, textRenderer, "MEDITATION", x + 30, y + 2, 1f, Ui.alpha(PAPER, fa));
        float pulse = calm ? 1 : 0.5f + 0.5f * MathHelper.sin(since(openedAt) * 5);
        Ui.text(c, textRenderer, calm ? "UNTOUCHABLE" : "SETTLING", x + 30, y + 13, 0.6f, Ui.alpha(calm ? GOLD : SOFT, fa * (calm ? 1 : 0.5f + 0.5f * pulse)));
        int yy = y + 34;
        c.fill(x, yy - 4, x + 140, yy - 3, Ui.alpha(0xF0E9DC, 0.18f * fa));
        row(c, x, yy, "STYLE", Deck.style().name(), fa, 0xFF000000 | Deck.style().color());
        row(c, x, yy += 12, "HEALTH", String.format("%.0f / %.0f", p.getHealth(), p.getMaxHealth()), fa, PAPER);
        float blunt = p.getArmor(), cut = (float) p.getAttributeValue(EntityAttributes.GENERIC_ARMOR_TOUGHNESS);
        float wt = weight(mc);
        row(c, x, yy += 12, "BLUNT", String.format("%.1f", blunt), fa, PAPER);
        row(c, x, yy += 12, "CUT", String.format("%.1f", cut), fa, PAPER);
        row(c, x, yy += 12, "WEIGHT", String.format("%.1f", wt), fa, PAPER);
        int mob = mobility(wt);
        row(c, x, yy += 12, "MOBILITY", String.valueOf(mob), fa, PAPER);
        // Mobility as a bar under it.
        c.fill(x, yy + 10, x + 140, yy + 11, Ui.alpha(0xF0E9DC, 0.12f * fa));
        c.fill(x, yy + 10, x + (int) (140 * mob / 100f * k), yy + 11, Ui.alpha(GOLD, fa));
    }

    private void row(DrawContext c, int x, int y, String k, String v, float a, int col) {
        Ui.text(c, textRenderer, k, x, y, 0.6f, Ui.alpha(SOFT, a));
        Ui.text(c, textRenderer, v, x + 140 - Ui.width(textRenderer, v, 0.75f), y - 1, 0.75f, Ui.alpha(col, a));
    }

    static float weightOf(ItemStack s) {
        if (s.isEmpty()) return 0;
        if (s.getItem() instanceof ArmorItem a) return a.getProtection() * 0.6f + a.getToughness() * 1.2f + 0.8f;
        return 1.2f;
    }

    private static float weight(MinecraftClient mc) {
        float w = 0;
        for (int d = 0; d < Kit.DOLL; d++) w += weightOf(KitClient.doll(mc.player, d));
        return w;
    }

    static int mobility(float weight) {
        return Math.max(40, Math.round(100 - weight * 2.5f));
    }

    // ---- the seals ----

    private void seals(DrawContext c, MinecraftClient mc, int x, int y, int w, float dt) {
        int n = SEALS.length, gap = Math.min(70, w / n);
        float want = x + tab * gap + 13;
        barX = Float.isNaN(barX) ? want : barX + (want - barX) * Math.min(1, dt * 14);
        for (int i = 0; i < n; i++) {
            int sx = x + i * gap;
            float in = back(stagger(0.15f, i, 0.06f));
            int sy = (int) (y - 14 * (1 - in));
            boolean sel = tab == i, on = over(sx - 2, y - 2, 30, 34);
            float hv = hover("seal" + i, on, dt);
            float lift = 2 * hv;
            float a = MathHelper.clamp(in, 0, 1) * open();
            int s = 26;
            int bx = sx, by = (int) (sy - lift);
            if (sel) {
                c.fill(bx, by, bx + s, by + s, Ui.alpha(VERMILION, a));
                c.fill(bx + 2, by + 2, bx + s - 2, by + s - 2, Ui.alpha(0xB83A22, a));
                c.fill(bx + 3, by + 3, bx + s - 3, by + s - 3, Ui.alpha(VERMILION, a));
            } else {
                int edge = Ui.alpha(hv > 0.01f ? 0xF0E9DC : 0x8C857A, a * (0.45f + 0.55f * hv));
                c.fill(bx, by, bx + s, by + 1, edge);
                c.fill(bx, by + s - 1, bx + s, by + s, edge);
                c.fill(bx, by, bx + 1, by + s, edge);
                c.fill(bx + s - 1, by, bx + s, by + s, edge);
                if (hv > 0.01f) c.fill(bx + 1, by + 1, bx + s - 1, by + s - 1, Ui.alpha(0xF0E9DC, 0.06f * hv * a));
            }
            Ui.text(c, textRenderer, SEALS[i], bx + 5, by + 5, 2f, Ui.alpha(sel ? PAPER : hv > 0.01f ? PAPER : SOFT, a));
            spaced(c, NAMES[i], bx + s / 2f, by + s + 4, 0.45f, 1f, Ui.alpha(sel ? PAPER : SOFT, a * (sel ? 1 : 0.5f + 0.5f * hv)));
            final int t = i;
            hots.add(new Hot(sx - 2, y - 2, 30, 34, () -> tabTo(t)));
        }
        // The brush stroke under the chosen seal, gliding between them.
        float a = open();
        float bw = 30;
        slanted(c, barX - bw / 2 - 2, y + 40, bw + 4, 2, 2, Ui.alpha(VERMILION, a));
    }

    // ---- equipment ----

    private void equipment(DrawContext c, MinecraftClient mc, int x, int y, int w, int h, float a, float dt) {
        var p = mc.player;
        int listW = Math.min(170, (int) (w * 0.48f)), rowH = 20;
        title(c, x, y, "THE BODY", "what's worn, and where", a);
        int ly = y + 22;
        for (int d = 0; d < Kit.DOLL; d++) {
            int ry = ly + d * rowH;
            float in = stagger(0.3f, d, 0.025f) * a;
            ItemStack s = KitClient.doll(p, d);
            boolean sel = selDoll == d, on = over(x, ry, listW, rowH);
            float hv = hover("doll" + d, on || sel, dt);
            int shift = (int) (3 * hv + 10 * (1 - in));
            if (hv > 0.01f) c.fill(x, ry, x + (int) (listW * hv), ry + rowH - 2, Ui.alpha(sel ? 0xD9472B : 0xF0E9DC, (sel ? 0.22f : 0.06f) * in));
            if (sel) c.fill(x, ry, x + 2, ry + rowH - 2, Ui.alpha(VERMILION, in));
            c.fill(x + 6 + shift, ry + 1, x + 23 + shift, ry + 18, Ui.alpha(0x000000, 0.35f * in));
            if (!s.isEmpty() && in > 0.5f) c.drawItem(s, x + 7 + shift, ry + 2);
            Ui.text(c, textRenderer, Kit.DOLL_NAMES[d].toUpperCase(), x + 29 + shift, ry + 3, 0.5f, Ui.alpha(SOFT, in));
            Ui.text(c, textRenderer, s.isEmpty() ? "—" : s.getName().getString(), x + 29 + shift, ry + 10, 0.75f, Ui.alpha(s.isEmpty() ? FAINT : PAPER, in));
            final int dd = d;
            hots.add(new Hot(x, ry, listW, rowH, () -> selDoll = dd));
        }
        // On the right: the chosen slot, what's in it, and what in storage could go there.
        int dx = x + listW + 14, dw = w - listW - 14;
        c.fill(dx - 7, ly, dx - 6, ly + Kit.DOLL * rowH, Ui.alpha(0xF0E9DC, 0.1f * a));
        if (selDoll < 0) {
            Ui.text(c, textRenderer, "Pick a place on the body.", dx, ly + 2, 0.7f, Ui.alpha(FAINT, a));
            return;
        }
        ItemStack worn = KitClient.doll(p, selDoll);
        int by = details(c, mc, worn, dx, ly, dw, a, Kit.DOLL_NAMES[selDoll] + ": nothing worn.");
        if (!worn.isEmpty()) {
            final int d = selDoll;
            by = button(c, dx, by + 4, Math.min(dw, 120), "Take off", () -> KitClient.send(Kit.UNEQUIP, d, 0), a, dt) + 4;
        }
        Ui.text(c, textRenderer, "FROM STORAGE", dx, by + 6, 0.5f, Ui.alpha(SOFT, a));
        int n = 0;
        var inv = p.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getStack(i);
            int f = Kit.fits(p, s);
            if (s.isEmpty() || i == Kit.HAND || f != selDoll && !(selDoll == Kit.WEAPON_2 && f == Kit.WEAPON_1)) continue;
            int cols = Math.max(1, dw / 21);
            int cx = dx + (n % cols) * 21, cy = by + 14 + (n / cols) * 21;
            if (cy + 20 > y + h) break;
            final int slot = i;
            cell(c, "eq" + i, cx, cy, s, false, a, dt, () -> KitClient.send(Kit.EQUIP, 0, slot));
            n++;
        }
        if (n == 0) Ui.text(c, textRenderer, "Nothing that fits.", dx, by + 16, 0.65f, Ui.alpha(FAINT, a));
    }

    // ---- storage ----

    private void inventory(DrawContext c, MinecraftClient mc, int x, int y, int w, int h, float a, float dt) {
        var inv = mc.player.getInventory();
        int gridW = Math.min(8 * 21, (int) (w * 0.56f));
        title(c, x, y, "QUICK USE", "keys 1, 2, 3", a);
        for (int q = 0; q < 3; q++) {
            int cx = x + q * 24, cy = y + 20;
            final int s = q;
            cell(c, "q" + q, cx, cy, inv.getStack(q), selSlot == q, a * stagger(0.3f, q, 0.04f), dt, () -> selSlot = s);
            Ui.text(c, textRenderer, String.valueOf(q + 1), cx + 2, cy + 2, 0.5f, Ui.alpha(GOLD, a));
        }
        title(c, x, y + 48, "STORAGE", "everything carried", a);
        int cols = Math.max(4, gridW / 21), n = 0;
        for (int i = 3; i < 36; i++) {
            if (i == Kit.HAND) continue;
            int cx = x + (n % cols) * 21, cy = y + 68 + (n / cols) * 21;
            final int s = i;
            cell(c, "s" + i, cx, cy, inv.getStack(i), selSlot == i, a * stagger(0.35f, n, 0.012f), dt, () -> selSlot = s);
            n++;
        }
        int dx = x + gridW + 14, dw = w - gridW - 14;
        c.fill(dx - 7, y, dx - 6, y + h - 10, Ui.alpha(0xF0E9DC, 0.1f * a));
        ItemStack s = selSlot >= 0 ? inv.getStack(selSlot) : ItemStack.EMPTY;
        int by = details(c, mc, s, dx, y, dw, a, "Pick something to look at it.");
        if (s.isEmpty() || dw < 70) return;
        final int slot = selSlot;
        var food = s.get(DataComponentTypes.FOOD);
        int bw = Math.min(dw, 130);
        by += 4;
        if (food != null || s.getItem() instanceof PotionItem) by = button(c, dx, by, bw, food != null ? "Eat" : "Drink", () -> KitClient.send(Kit.USE, 0, slot), a, dt);
        if (s.getItem() instanceof BlockItem) by = button(c, dx, by, bw, "Ready to place", () -> {
            KitClient.send(Kit.READY, 0, slot);
            close();
        }, a, dt);
        if (Kit.fits(mc.player, s) >= 0) by = button(c, dx, by, bw, "Equip", () -> KitClient.send(Kit.EQUIP, 0, slot), a, dt);
        if (slot > 2) {
            int qw = (bw - 8) / 3;
            for (int q = 0; q < 3; q++) {
                final int qq = q;
                button(c, dx + q * (qw + 4), by, qw, "Quick " + (q + 1), () -> KitClient.send(Kit.QUICK, qq, slot), a, dt);
            }
            by += 22;
        }
        button(c, dx, by, bw, "Drop", () -> KitClient.send(Kit.DROP, 0, slot), a, dt);
    }

    private void cell(DrawContext c, String key, int x, int y, ItemStack s, boolean sel, float a, float dt, Runnable run) {
        boolean on = over(x, y, 19, 19);
        float hv = hover(key, on, dt);
        c.fill(x, y, x + 19, y + 19, Ui.alpha(sel ? 0xD9472B : 0x000000, sel ? 0.3f * a : (0.32f + 0.1f * hv) * a));
        if (hv > 0.01f || sel) {
            int col = Ui.alpha(sel ? VERMILION : 0xF0E9DC, (sel ? 1 : 0.5f * hv) * a);
            c.fill(x, y + 18, x + (int) (19 * Math.max(hv, sel ? 1 : 0)), y + 19, col);
        }
        if (!s.isEmpty() && a > 0.4f) {
            c.getMatrices().push();
            float sc = 1 + 0.12f * hv;
            c.getMatrices().translate(x + 9.5f, y + 9.5f - hv, 0);
            c.getMatrices().scale(sc, sc, 1);
            c.drawItem(s, -8, -8);
            c.drawItemInSlot(textRenderer, s, -8, -8);
            c.getMatrices().pop();
        }
        hots.add(new Hot(x, y, 19, 19, run));
    }

    /** An item's details: icon, name, protection, weight, what it does, its lore. Returns the y under it. */
    private int details(DrawContext c, MinecraftClient mc, ItemStack s, int x, int y, int w, float a, String empty) {
        if (s.isEmpty()) {
            Ui.text(c, textRenderer, empty, x, y + 2, 0.7f, Ui.alpha(FAINT, a));
            return y + 14;
        }
        var p = mc.player;
        c.fill(x, y, x + 22, y + 22, Ui.alpha(0x000000, 0.35f * a));
        c.drawItem(s, x + 3, y + 3);
        String name = s.getName().getString();
        while (name.length() > 3 && Ui.width(textRenderer, name, 0.85f) > w - 30) name = name.substring(0, name.length() - 1);
        Ui.text(c, textRenderer, name, x + 28, y + 3, 0.85f, Ui.alpha(PAPER, a));
        Ui.text(c, textRenderer, (s.getCount() > 1 ? "x" + s.getCount() + "   " : "") + s.getRarity().name().toLowerCase(), x + 28, y + 13, 0.55f, Ui.alpha(SOFT, a));
        int yy = y + 30;
        if (s.getItem() instanceof ArmorItem ai) {
            yy = stat(c, x, yy, w, "BLUNT", String.valueOf(ai.getProtection()), a);
            yy = stat(c, x, yy, w, "CUT", String.format("%.1f", ai.getToughness()), a);
        }
        if (Kit.fits(p, s) >= 0) {
            float wt = weightOf(s);
            yy = stat(c, x, yy, w, "WEIGHT", String.format("%.1f", wt), a);
            yy = stat(c, x, yy, w, "MOBILITY", "-" + Math.round(wt * 2.5f), a);
        }
        var food = s.get(DataComponentTypes.FOOD);
        if (food != null) yy = stat(c, x, yy, w, "RESTORES", food.nutrition() + " health", a);
        yy += 3;
        List<Text> lines = s.getTooltip(Item.TooltipContext.create(mc.world), p, TooltipType.BASIC);
        int shown = 0;
        for (int i = 1; i < lines.size() && shown < 5; i++) {
            for (var l : textRenderer.wrapLines(lines.get(i), (int) (w / 0.65f))) {
                if (shown++ >= 5) break;
                c.getMatrices().push();
                c.getMatrices().translate(x, yy, 0);
                c.getMatrices().scale(0.65f, 0.65f, 1);
                c.drawText(textRenderer, l, 0, 0, Ui.alpha(SOFT, a), false);
                c.getMatrices().pop();
                yy += 8;
            }
        }
        return yy + 2;
    }

    private int stat(DrawContext c, int x, int y, int w, String k, String v, float a) {
        Ui.text(c, textRenderer, k, x, y, 0.5f, Ui.alpha(SOFT, a));
        Ui.text(c, textRenderer, v, x + w - Ui.width(textRenderer, v, 0.7f), y - 1, 0.7f, Ui.alpha(PAPER, a));
        c.fill(x, y + 7, x + w, y + 8, Ui.alpha(0xF0E9DC, 0.06f * a));
        return y + 11;
    }

    // ---- the combat deck ----

    private void deck(DrawContext c, MinecraftClient mc, int x, int y, int w, float a, float dt) {
        var st = Deck.style();
        int col = 0xFF000000 | st.color();
        title(c, x, y, st.name().toUpperCase(), "the style you fight in", a);
        c.fill(x, y + 17, x + 30, y + 18, Ui.alpha(col, a));
        String[] rows = {"FRONT RIGHT", "FRONT LEFT", "BACK RIGHT", "BACK LEFT", "AIR"};
        int yy = y + 26;
        for (int q = 0; q < 5; q++) {
            float in = stagger(0.3f, q, 0.05f) * a;
            int rx = (int) (x + 10 * (1 - in));
            Ui.text(c, textRenderer, rows[q], rx, yy, 0.5f, Ui.alpha(SOFT, in));
            int mx = rx;
            for (int i = 0; i < Fighting.SLOTS; i++) {
                int id = Deck.slot(q, i);
                if (id < 0) continue;
                Fighting.Move m = Deck.move(id);
                String nm = m.name();
                float nw = Ui.width(textRenderer, nm, 0.65f) + 10;
                if (mx + nw > x + w) break;
                boolean on = over(mx, yy + 7, (int) nw, 12);
                float hv = hover("mv" + q + i, on, dt);
                int fill = i == Fighting.HEAVY_SLOT ? 0xD9A55B : 0xF0E9DC;
                c.fill(mx, yy + 7, mx + (int) nw - 3, yy + 19, Ui.alpha(fill, (0.07f + 0.12f * hv) * in));
                if (i == Fighting.HEAVY_SLOT) c.fill(mx, yy + 7, mx + 1, yy + 19, Ui.alpha(GOLD, in));
                Ui.text(c, textRenderer, nm, mx + 4, yy + 10, 0.65f, Ui.alpha(PAPER, in));
                mx += (int) nw;
            }
            yy += 26;
        }
        button(c, x, yy + 4, Math.min(w, 180), "Edit the combat deck", () -> MinecraftClient.getInstance().setScreen(new DeckScreen()), a, dt);
    }

    // ---- the system ----

    private void system(DrawContext c, MinecraftClient mc, int x, int y, int w, float a, float dt) {
        title(c, x, y, "SYSTEM", "the game itself", a);
        int bw = Math.min(w, 200), yy = y + 24;
        int i = 0;
        yy = sysButton(c, x, yy, bw, "Return", "back to the fight", this::close, a, dt, i++);
        yy = sysButton(c, x, yy, bw, "Options", "video, sound, everything", () -> mc.setScreen(new net.minecraft.client.gui.screen.option.OptionsScreen(this, mc.options)), a, dt, i++);
        yy = sysButton(c, x, yy, bw, "Controls", "keys and the mouse", () -> mc.setScreen(new net.minecraft.client.gui.screen.option.KeybindsScreen(this, mc.options)), a, dt, i++);
        yy = sysButton(c, x, yy, bw, "Camera", "the shoulder camera", () -> mc.setScreen(new KataCamScreen(this)), a, dt, i++);
        if (mc.getNetworkHandler() != null)
            yy = sysButton(c, x, yy, bw, "Advancements", "what you've done", () -> mc.setScreen(new net.minecraft.client.gui.screen.advancement.AdvancementsScreen(mc.getNetworkHandler().getAdvancementHandler())), a, dt, i++);
        if (mc.isIntegratedServerRunning() && mc.getServer() != null && !mc.getServer().isRemote())
            yy = sysButton(c, x, yy, bw, "Open to LAN", "let others on your network in", () -> mc.setScreen(new net.minecraft.client.gui.screen.OpenToLanScreen(this)), a, dt, i++);
        yy += 8;
        sysButton(c, x, yy, bw, mc.isInSingleplayer() ? "Save and quit" : "Disconnect", mc.isInSingleplayer() ? "to the title screen" : "leave the server", this::disconnect, a, dt, i);
    }

    private int sysButton(DrawContext c, int x, int y, int w, String label, String sub, Runnable run, float a, float dt, int i) {
        float in = stagger(0.3f, i, 0.045f) * a;
        int h = 24;
        boolean on = over(x, y, w, h);
        float hv = hover("sys" + label, on, dt);
        int sx = (int) (x + 12 * (1 - in));
        c.fill(sx, y, sx + w, y + h - 3, Ui.alpha(0xF0E9DC, (0.04f + 0.04f * hv) * in));
        c.fill(sx, y, sx + (int) (w * hv), y + h - 3, Ui.alpha(0xD9472B, 0.22f * hv * in));
        c.fill(sx, y, sx + 2, y + h - 3, Ui.alpha(hv > 0.01f ? VERMILION : 0x5F5A52, in));
        Ui.text(c, textRenderer, label, sx + 10 + 4 * hv, y + 4, 0.85f, Ui.alpha(PAPER, in));
        Ui.text(c, textRenderer, sub, sx + 10 + 4 * hv, y + 13, 0.5f, Ui.alpha(SOFT, in));
        Ui.text(c, textRenderer, "›", sx + w - 12 - 4 * (1 - hv), y + 6, 1f, Ui.alpha(PAPER, hv * in));
        hots.add(new Hot(sx, y, w, h - 3, run));
        return y + h;
    }

    /** Leaving the world, as Minecraft's own menu does it. */
    private void disconnect() {
        MinecraftClient mc = MinecraftClient.getInstance();
        boolean single = mc.isInSingleplayer();
        if (mc.world != null) mc.world.disconnect();
        if (single) mc.disconnect(new net.minecraft.client.gui.screen.MessageScreen(Text.translatable("menu.savingLevel")));
        else mc.disconnect();
        net.minecraft.client.gui.screen.TitleScreen title = new net.minecraft.client.gui.screen.TitleScreen();
        mc.setScreen(single ? title : new net.minecraft.client.gui.screen.multiplayer.MultiplayerScreen(title));
    }

    // ---- shared pieces ----

    private void title(DrawContext c, int x, int y, String t, String sub, float a) {
        Ui.text(c, textRenderer, t, x, y, 0.85f, Ui.alpha(PAPER, a));
        Ui.text(c, textRenderer, sub, x + Ui.width(textRenderer, t, 0.85f) + 8, y + 2, 0.55f, Ui.alpha(FAINT, a));
    }

    /** An ink button: the fill sweeps in from the left under the mouse, the label eases right. Returns the y under it. */
    private int button(DrawContext c, int x, int y, int w, String label, Runnable run, float a, float dt) {
        int h = 18;
        boolean on = over(x, y, w, h);
        float hv = hover("b" + label + x, on, dt);
        c.fill(x, y, x + w, y + h, Ui.alpha(0xF0E9DC, (0.06f + 0.03f * hv) * a));
        c.fill(x, y, x + (int) (w * hv), y + h, Ui.alpha(0xD9472B, 0.3f * hv * a));
        c.fill(x, y + h - 1, x + w, y + h, Ui.alpha(VERMILION, (0.35f + 0.65f * hv) * a));
        Ui.text(c, textRenderer, label, x + 7 + 3 * hv, y + 5, 0.75f, Ui.alpha(PAPER, a));
        hots.add(new Hot(x, y, w, h, run));
        return y + h + 4;
    }

    /** A panel with its left edge slanted (the top further right by slant). */
    private static void slanted(DrawContext c, float x, float y, float w, float h, float slant, int col) {
        Ui.tri(c, x + slant, y, x, y + h, x + w, y + h, col);
        Ui.tri(c, x + slant, y, x + w, y + h, x + w, y, col);
    }

    /** The brush circle: a ring thick on one side and thinning to a gap, turning slowly. */
    private static void enso(DrawContext c, float cx, float cy, float r, int col, float t) {
        int seg = 64;
        float start = t * 0.05f;
        for (int i = 0; i < seg - 6; i++) {
            float a0 = start + (float) (Math.PI * 2 * i / seg), a1 = start + (float) (Math.PI * 2 * (i + 1) / seg);
            float th = r * (0.03f + 0.09f * MathHelper.sin(MathHelper.PI * i / (seg - 6)));
            float ox0 = MathHelper.cos(a0), oy0 = MathHelper.sin(a0), ox1 = MathHelper.cos(a1), oy1 = MathHelper.sin(a1);
            Ui.tri(c, cx + ox0 * (r - th), cy + oy0 * (r - th), cx + ox0 * r, cy + oy0 * r, cx + ox1 * r, cy + oy1 * r, col);
            Ui.tri(c, cx + ox0 * (r - th), cy + oy0 * (r - th), cx + ox1 * r, cy + oy1 * r, cx + ox1 * (r - th), cy + oy1 * (r - th), col);
        }
    }

    private void spaced(DrawContext c, String s, float cx, float y, float scale, float gap, int col) {
        float total = textRenderer.getWidth(s) * scale + gap * Math.max(0, s.length() - 1);
        float x = cx - total / 2;
        for (int i = 0; i < s.length(); i++) {
            String ch = String.valueOf(s.charAt(i));
            Ui.text(c, textRenderer, ch, x, y, scale, col);
            x += textRenderer.getWidth(ch) * scale + gap;
        }
    }
}
