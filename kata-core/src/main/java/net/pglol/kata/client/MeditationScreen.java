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
public class MeditationScreen extends Screen implements Stash.Host {
    public static final int EQUIPMENT = 0, INVENTORY = 1, DECK = 2, ARTS = 3, SYSTEM = 4;

    private static final int VERMILION = 0xFFD9472B, GOLD = 0xFFE0A64A, PAPER = 0xFFF0E9DC, SOFT = 0xFFA79F8E, FAINT = 0xFF5F5A52;
    private static final int INK = 0xF0111214, INK2 = 0xFF17181B, LINE = 0x26F0E9DC;
    private static final String[] SEALS = {"装", "蔵", "型", "術", "心"}, NAMES = {"EQUIPMENT", "STORAGE", "COMBAT DECK", "ARTS", "SYSTEM"};

    /**
     * A tab a game mod adds (the Kata server's shop, say): its seal, its name, and what it draws. Kata
     * Core alone has none; anyone running it without the server's mod gets the menu without them.
     */
    public interface Tab {
        String seal();

        String name();

        void draw(MeditationScreen s, DrawContext c, int x, int y, int w, int h, float a, float dt);
    }

    private static final List<Tab> EXTRA = new ArrayList<>();

    public static void addTab(Tab t) {
        EXTRA.add(t);
    }

    /** What a game mod shows beside the System tab's buttons (the Kata server's friends and party). */
    public static Tab systemSide;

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

    /** Going into Options, Controls and the like from here: still meditating while they're open. */
    private boolean keep;

    private void child(Screen s) {
        keep = true;
        MinecraftClient.getInstance().setScreen(s);
    }

    @Override
    public void removed() {
        lastTab = tab;
        Stash.reset();
        Stash.searching = false;
        if (keep) {
            keep = false;
            return;
        }
        Meditate.close(MinecraftClient.getInstance().player);
        Fight.send(KataNet.MEDITATE, 0, 0);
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

    // ---- drag and drop (see Stash) ----

    @Override
    public boolean inside(double x, double y) {
        return x >= panelX();
    }

    @Override
    public void select(int address) {
        if (address >= Kit.DOLL_BASE && address < Kit.DOLL_BASE + Kit.DOLL) selDoll = address - Kit.DOLL_BASE;
        else if (tab == EQUIPMENT && address >= 0 && address < Kit.DOLL_BASE) KitClient.send(Kit.EQUIP, 0, address); // from storage: put it on
        else selSlot = address;
    }

    private boolean stashTab() {
        return tab == INVENTORY || tab == EQUIPMENT;
    }

    @Override
    public boolean charTyped(char ch, int mods) {
        if (tab == INVENTORY && Stash.searchChar(ch)) return true;
        return super.charTyped(ch, mods);
    }

    private void tabTo(int t) {
        if (t == tab) return;
        Stash.reset();
        Stash.searching = false;
        prevTab = tab;
        tab = t;
        tabAt = System.nanoTime();
        selDoll = selSlot = -1;
    }

    // ---- input ----

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (tab == INVENTORY && Stash.searchKey(key)) return true; // typing a search: every key is the search's
        if (stashTab() && Stash.key(key)) return true;
        var o = MinecraftClient.getInstance().options;
        if (o.forwardKey.matchesKey(key, scan) || o.backKey.matchesKey(key, scan) || o.leftKey.matchesKey(key, scan) || o.rightKey.matchesKey(key, scan)
            || o.jumpKey.matchesKey(key, scan) || o.inventoryKey.matchesKey(key, scan)) {
            close();
            return true;
        }
        // The number keys jump between the seals.
        if (key >= 49 && key < 49 + shownTabs().size()) {
            tabTo(shownTabs().get(key - 49));
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (closingAt != 0) return true;
        if (tab == INVENTORY && pane == PANE_CREATIVE && !Stash.carrying() && Stash.creativePress(mx, my, button)) return true;
        if (stashTab() && Stash.press(mx, my, button)) return true;
        if (tab == INVENTORY && barArea != null && button == 0 && mx >= barArea[0] - 2 && mx < barArea[0] + barArea[2] + 2 && my >= barArea[1] && my < barArea[1] + barArea[3]) {
            barDrag = true;
            dragBar(my);
            return true;
        }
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
        Stash.frame(this, mx, my);
        Stash.creativeFrame();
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
            case DECK -> deck(c, mc, cx, cy, cw, ph - 70, alpha, dt);
            case ARTS -> arts(c, mc, cx, cy, cw, ph - 70, alpha, dt);
            case SYSTEM -> system(c, mc, cx, cy, cw, ph - 70, alpha, dt);
            default -> {
                int i = tab - SEALS.length;
                if (i >= 0 && i < EXTRA.size()) EXTRA.get(i).draw(this, c, cx, cy, cw, ph - 70, alpha, dt);
            }
        }
        c.getMatrices().pop();
        c.disableScissor();
        if (stashTab()) {
            Stash.overlay(c);
            Stash.creativeTip(c);
        }
    }

    // ---- the sheet, top left over the world ----

    private void sheet(DrawContext c, MinecraftClient mc, float o) {
        var p = mc.player;
        float k = stagger(0.1f, 0, 0);
        float fa = k * o;
        if (fa < 0.03f) return;
        // A light card, in from the edge towards the middle of the left.
        int x = (int) (width * 0.08f - 14 * (1 - k)), y = (int) (height * 0.14f), cw = 168, ch = 122;
        int paper = 0xE8E2D4, ink = 0xFF1B1A1C, inkSoft = 0xFF6A6459;
        slantedCard(c, x - 12, y - 10, cw + 24, ch + 18, Ui.alpha(paper, 0.86f * fa));
        c.fill(x - 12 + 6, y - 10, x - 12 + 46, y - 9, Ui.alpha(VERMILION, fa));
        // The seal of the state, and the title.
        int st = Meditate.state(p.getId());
        boolean calm = st == 2;
        c.fill(x, y, x + 22, y + 22, Ui.alpha(calm ? VERMILION : 0x8C857A, fa));
        Ui.text(c, textRenderer, "瞑", x + 3, y + 3, 1.5f, Ui.alpha(PAPER, fa));
        Ui.text(c, textRenderer, "MEDITATION", x + 30, y + 2, 1f, Ui.alpha(ink, fa));
        float pulse = calm ? 1 : 0.5f + 0.5f * MathHelper.sin(since(openedAt) * 5);
        Ui.text(c, textRenderer, calm ? "UNTOUCHABLE" : "SETTLING", x + 30, y + 13, 0.6f, Ui.alpha(calm ? VERMILION : inkSoft, fa * (calm ? 1 : 0.5f + 0.5f * pulse)));
        int yy = y + 34;
        c.fill(x, yy - 4, x + cw - 24, yy - 3, Ui.alpha(0x1B1A1C, 0.15f * fa));
        row(c, x, yy, cw - 24, "STYLE", Deck.style().name(), fa, Ui.darker(0xFF000000 | Deck.style().color(), 0.75f), inkSoft);
        row(c, x, yy += 12, cw - 24, "HEALTH", String.format("%.0f / %.0f", p.getHealth(), p.getMaxHealth()), fa, ink, inkSoft);
        float blunt = p.getArmor(), cut = (float) p.getAttributeValue(EntityAttributes.GENERIC_ARMOR_TOUGHNESS);
        float wt = weight(mc);
        row(c, x, yy += 12, cw - 24, "BLUNT", String.format("%.1f", blunt), fa, ink, inkSoft);
        row(c, x, yy += 12, cw - 24, "CUT", String.format("%.1f", cut), fa, ink, inkSoft);
        row(c, x, yy += 12, cw - 24, "WEIGHT", String.format("%.1f", wt), fa, ink, inkSoft);
        int mob = mobility(wt);
        row(c, x, yy += 12, cw - 24, "MOBILITY", String.valueOf(mob), fa, ink, inkSoft);
        c.fill(x, yy + 10, x + cw - 24, yy + 11, Ui.alpha(0x1B1A1C, 0.12f * fa));
        c.fill(x, yy + 10, x + (int) ((cw - 24) * mob / 100f * k), yy + 11, Ui.alpha(VERMILION, fa));
    }

    private void row(DrawContext c, int x, int y, int w, String k, String v, float a, int col, int keyCol) {
        Ui.text(c, textRenderer, k, x, y, 0.6f, Ui.alpha(keyCol, a));
        Ui.text(c, textRenderer, v, x + w - Ui.width(textRenderer, v, 0.75f), y - 1, 0.75f, Ui.alpha(col, a));
    }

    /** A card with its right edge slanted. */
    private static void slantedCard(DrawContext c, float x, float y, float w, float h, int col) {
        Ui.tri(c, x, y, x, y + h, x + w - 10, y + h, col);
        Ui.tri(c, x, y, x + w - 10, y + h, x + w, y, col);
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

    /** The tabs shown, in order: Arts only once some mod has put powers or skills in it. */
    private List<Integer> shownTabs() {
        List<Integer> l = new ArrayList<>();
        boolean arts = !net.pglol.kata.api.KataApi.trees().isEmpty();
        for (int i = 0; i < SEALS.length + EXTRA.size(); i++) if (i != ARTS || arts) l.add(i);
        return l;
    }

    private void seals(DrawContext c, MinecraftClient mc, int x, int y, int w, float dt) {
        List<Integer> shown = shownTabs();
        if (!shown.contains(tab)) tab = EQUIPMENT;
        int n = shown.size(), gap = Math.min(70, w / n);
        float want = x + Math.max(0, shown.indexOf(tab)) * gap + 13;
        barX = Float.isNaN(barX) ? want : barX + (want - barX) * Math.min(1, dt * 14);
        for (int j = 0; j < n; j++) {
            int i = shown.get(j);
            int sx = x + j * gap;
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
            String seal = i < SEALS.length ? SEALS[i] : EXTRA.get(i - SEALS.length).seal(), name = i < SEALS.length ? NAMES[i] : EXTRA.get(i - SEALS.length).name();
            Ui.text(c, textRenderer, seal, bx + 5, by + 5, 2f, Ui.alpha(sel ? PAPER : hv > 0.01f ? PAPER : SOFT, a));
            spaced(c, name, bx + s / 2f, by + s + 4, 0.45f, 1f, Ui.alpha(sel ? PAPER : SOFT, a * (sel ? 1 : 0.5f + 0.5f * hv)));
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
            Stash.cell(c, Kit.DOLL_BASE + d, x + 5 + shift, ry, in, false, null);
            Ui.text(c, textRenderer, Kit.DOLL_NAMES[d].toUpperCase(), x + 29 + shift, ry + 3, 0.5f, Ui.alpha(SOFT, in));
            Ui.text(c, textRenderer, s.isEmpty() ? "—" : s.getName().getString(), x + 29 + shift, ry + 10, 0.75f, Ui.alpha(s.isEmpty() ? FAINT : PAPER, in));
            final int dd = d;
            hots.add(new Hot(x, ry, listW, rowH, () -> selDoll = dd));
        }
        // On the right: the chosen slot, what's in it, and what in storage could go there.
        int dx = x + listW + 14, dw = w - listW - 14;
        c.fill(dx - 7, ly, dx - 6, ly + Kit.DOLL * rowH, Ui.alpha(0xF0E9DC, 0.1f * a));
        if (selDoll < 0) return;
        ItemStack worn = KitClient.doll(p, selDoll);
        int by = details(c, mc, worn, dx, ly, dw, a, "");
        if (!worn.isEmpty()) {
            final int d = selDoll;
            by = button(c, dx, by + 4, Math.min(dw, 120), "Take off", () -> KitClient.send(Kit.UNEQUIP, d, 0), a, dt) + 4;
        }
        Ui.text(c, textRenderer, "FROM STORAGE", dx, by + 6, 0.5f, Ui.alpha(SOFT, a));
        int n = 0;
        var inv = p.getInventory();
        List<Integer> all = new ArrayList<>();
        for (int i = 0; i < 36; i++) all.add(i);
        for (int i = 0; i < KitClient.packSize; i++) all.add(Kit.PACK_BASE + i);
        for (int i : all) {
            ItemStack s = KitClient.get(p, i);
            int f = Kit.fits(p, s);
            if (s.isEmpty() || i == Kit.HAND || f != selDoll && !(selDoll == Kit.WEAPON_2 && f == Kit.WEAPON_1)) continue;
            int cols = Math.max(1, dw / 21);
            int cx = dx + (n % cols) * 21, cy = by + 14 + (n / cols) * 21;
            if (cy + 20 > y + h) break;
            Stash.cell(c, i, cx, cy, a, false, null); // click to put it on, or drag it onto the body
            n++;
        }
    }

    // ---- storage ----

    private float scroll, scrollWant;
    /** The storage scroll bar (x, y, w, h) when there is one, how far it scrolls, and whether it's being dragged. */
    private int[] barArea;
    private float barMax;
    private boolean barDrag;

    private void dragBar(double my) {
        if (barArea == null) return;
        float k = MathHelper.clamp((float) (my - barArea[1]) / Math.max(1, barArea[3]), 0, 1);
        scrollWant = scroll = k * barMax;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (stashTab() && (Stash.creativeDrag(mx) || Stash.drag(mx, my))) return true;
        if (barDrag) {
            dragBar(my);
            return true;
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        barDrag = false;
        Stash.creativeRelease();
        if (stashTab() && Stash.release(mx, my, button)) return true;
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double h, double v) {
        if (tab == INVENTORY) {
            if (pane == PANE_CREATIVE && Stash.creativeScroll(mx, my, v)) return true;
            scrollWant = Math.max(0, scrollWant - (float) v * 21);
            return true;
        }
        if (tab == DECK) {
            deckScrollWant = Math.max(0, deckScrollWant - (float) v * 14);
            return true;
        }
        return super.mouseScrolled(mx, my, h, v);
    }

    /** The storage tab's right side: the picked item, the crafting grid, or (in creative) Creative+. */
    private static final int PANE_ITEM = 0, PANE_CRAFT = 1, PANE_CREATIVE = 2;
    private int pane = -1;

    private void inventory(DrawContext c, MinecraftClient mc, int x, int y, int w, int h, float a, float dt) {
        var p = mc.player;
        int cols = 8, gridW = cols * 21;
        // The quick slots (keys 1, 2, 3), and sorting storage.
        title(c, x, y, "QUICK USE", "", a);
        for (int q = 0; q < 3; q++) {
            int cx = x + q * 23, cy = y + 13;
            Stash.cell(c, q, cx, cy, a * stagger(0.3f, q, 0.04f), selSlot == q, null);
            Ui.text(c, textRenderer, String.valueOf(q + 1), cx + 2, cy + 2, 0.5f, Ui.alpha(GOLD, a));
        }
        int sortX = x + gridW - 44;
        button(c, sortX, y + 13, 44, "Sort", () -> KitClient.send(Kit.SORT, 0, 0), a, dt);
        // Storage: the inventory's slots, then the pack's, then the next row still locked.
        List<Integer> slots = new ArrayList<>();
        for (int i = 3; i < 36; i++) if (i != Kit.HAND) slots.add(i);
        for (int i = 0; i < KitClient.packSize; i++) slots.add(Kit.PACK_BASE + i);
        int used = 0;
        for (int sl : slots) if (!KitClient.get(p, sl).isEmpty()) used++;
        title(c, x, y + 40, "STORAGE", "", a);
        String count = used + " / " + slots.size();
        Ui.text(c, textRenderer, count, x + gridW - Ui.width(textRenderer, count, 0.55f), y + 42, 0.55f, Ui.alpha(SOFT, a));
        int locked = KitClient.packSize < Kit.PACK_MAX ? cols : 0;
        int total = slots.size() + locked, rows = (total + cols - 1) / cols;
        int gy = y + 54, viewH = y + h - 6 - gy, contentH = rows * 21;
        float maxScroll = Math.max(0, contentH - viewH);
        scrollWant = Math.min(scrollWant, maxScroll);
        scroll += (scrollWant - scroll) * Math.min(1, dt * 14);
        c.enableScissor(x - 2, gy - 1, x + cols * 21 + 2, gy + viewH);
        int mark = Stash.mark();
        for (int n = 0; n < total; n++) {
            int cx = x + (n % cols) * 21, cy = (int) (gy + (n / cols) * 21 - scroll);
            if (cy + 21 < gy || cy > gy + viewH) continue;
            if (n < slots.size()) {
                int sl = slots.get(n);
                Stash.cell(c, sl, cx, cy, a * stagger(0.35f, Math.min(n, 40), 0.012f), selSlot == sl, null);
            } else {
                // Locked: more room is bought in the game's shop (when there is one).
                boolean on = over(cx, cy, 19, 19);
                float hv = hover("lock" + n, on, dt);
                c.fill(cx, cy, cx + 19, cy + 19, Ui.alpha(0x000000, 0.18f * a));
                c.fill(cx + 8, cy + 8, cx + 11, cy + 13, Ui.alpha(0x8C857A, (0.5f + 0.5f * hv) * a));
                c.fill(cx + 7, cy + 6, cx + 12, cy + 8, Ui.alpha(0x8C857A, (0.5f + 0.5f * hv) * a));
                if (hasTab("SHOP")) hots.add(new Hot(cx, cy, 19, 19, () -> openTab("SHOP")));
            }
        }
        Stash.clip(mark, gy, gy + viewH);
        c.disableScissor();
        barArea = maxScroll > 0 ? new int[] {x + cols * 21, gy, 6, viewH} : null;
        barMax = maxScroll;
        if (maxScroll > 0) {
            int bx = x + cols * 21 + 3, bh = Math.max(12, (int) (viewH * viewH / (float) contentH));
            int by = gy + (int) ((viewH - bh) * (scroll / maxScroll));
            c.fill(bx, gy, bx + 1, gy + viewH, Ui.alpha(0xF0E9DC, 0.08f * a));
            c.fill(bx - 1, by, bx + 2, by + bh, Ui.alpha(VERMILION, 0.8f * a));
        }
        // The right side, under its own small tabs.
        int dx = x + gridW + 18, dw = w - gridW - 18;
        c.fill(dx - 7, y, dx - 6, y + h - 10, Ui.alpha(0xF0E9DC, 0.1f * a));
        if (dw < 60) return;
        List<Integer> panes = new ArrayList<>();
        panes.add(PANE_ITEM);
        if (KitClient.craftingOn) panes.add(PANE_CRAFT);
        if (p.isCreative()) panes.add(PANE_CREATIVE);
        if (pane < 0 || !panes.contains(pane)) pane = p.isCreative() ? PANE_CREATIVE : PANE_ITEM;
        int tx = dx;
        for (int pn : panes) {
            String nm = pn == PANE_ITEM ? "ITEM" : pn == PANE_CRAFT ? "CRAFT" : "CREATIVE+";
            int tw = (int) Ui.width(textRenderer, nm, 0.6f) + 12;
            boolean sel = pane == pn, on = over(tx, y, tw, 13);
            float hv = hover("pane" + pn, on, dt);
            c.fill(tx, y, tx + tw, y + 13, Ui.alpha(sel ? 0xD9472B : 0xF0E9DC, (sel ? 0.45f : 0.05f + 0.07f * hv) * a));
            c.fill(tx, y + 12, tx + tw, y + 13, Ui.alpha(sel ? VERMILION : 0xF0E9DC, (sel ? 1 : 0.2f) * a));
            Ui.text(c, textRenderer, nm, tx + 6, y + 3, 0.6f, Ui.alpha(sel ? PAPER : SOFT, a));
            final int pp = pn;
            hots.add(new Hot(tx, y, tw, 13, () -> {
                pane = pp;
                Stash.searching = false;
            }));
            tx += tw + 4;
        }
        int py = y + 20, ph = h - 26;
        switch (pane) {
            case PANE_CRAFT -> craftPane(c, mc, dx, py, dw, ph, a, dt);
            case PANE_CREATIVE -> Stash.creative(c, dx, py, dw, ph, a, () -> { });
            default -> itemPane(c, mc, dx, py, dw, ph, a, dt);
        }
    }

    /** The picked item: what it is, and what can be done with it. */
    private void itemPane(DrawContext c, MinecraftClient mc, int dx, int y, int dw, int h, float a, float dt) {
        // In the hands right now (readied to place, a weapon drawn): put it away from here too.
        ItemStack inHand = mc.player.getInventory().getStack(Kit.HAND);
        if (!inHand.isEmpty()) {
            Ui.text(c, textRenderer, "IN YOUR HANDS", dx, y, 0.5f, Ui.alpha(SOFT, a));
            c.drawItem(inHand, dx, y + 9);
            Ui.text(c, textRenderer, inHand.getName().getString(), dx + 20, y + 13, 0.65f, Ui.alpha(PAPER, a));
            button(c, dx + Math.min(dw, 130) - 60, y + 9, 60, "Put away", () -> KitClient.send(Kit.STOW, 0, 0), a, dt);
            y += 34;
        }
        ItemStack s = selSlot >= 0 ? Stash.shown(selSlot) : ItemStack.EMPTY;
        if (s.isEmpty()) {
            Ui.text(c, textRenderer, "Click something to see it.", dx, y + 2, 0.6f, Ui.alpha(FAINT, a));
            Ui.text(c, textRenderer, "Drag to move  ·  right click: half", dx, y + 14, 0.5f, Ui.alpha(FAINT, a));
            Ui.text(c, textRenderer, "Shift click: send it over  ·  Q: drop", dx, y + 23, 0.5f, Ui.alpha(FAINT, a));
            return;
        }
        int by = details(c, mc, s, dx, y, dw, a, "");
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
        if (slot > 2 && slot < Kit.DOLL_BASE) {
            int qw = (bw - 8) / 3;
            for (int q = 0; q < 3; q++) {
                final int qq = q;
                button(c, dx + q * (qw + 4), by, qw, "Quick " + (q + 1), () -> KitClient.send(Kit.QUICK, qq, slot), a, dt);
            }
            by += 22;
        }
        button(c, dx, by, bw, "Drop", () -> KitClient.send(Kit.DROP, 0, slot), a, dt);
    }

    /** The crafting grid: drag things in, take what it makes (drag it where you want it, or shift click for as many as it makes). */
    private void craftPane(DrawContext c, MinecraftClient mc, int dx, int y, int dw, int h, float a, float dt) {
        for (int i = 0; i < 9; i++) Stash.cell(c, Kit.CRAFT_BASE + i, dx + (i % 3) * 21, y + (i / 3) * 21, a, false, null);
        int ax = dx + 3 * 21 + 8, ay = y + 21;
        ItemStack r = KitClient.result;
        float on = r.isEmpty() ? 0.25f : 1;
        // The arrow to what it makes.
        c.fill(ax, ay + 9, ax + 14, ay + 10, Ui.alpha(VERMILION, on * a));
        Ui.tri(c, ax + 14, ay + 6, ax + 14, ay + 13, ax + 19, ay + 9.5f, Ui.alpha(VERMILION, on * a));
        Stash.cell(c, Kit.RESULT, ax + 26, ay, a, false, null);
        int by = y + 3 * 21 + 8, bw = Math.min(dw, 120);
        if (!r.isEmpty()) {
            Ui.text(c, textRenderer, r.getName().getString() + (r.getCount() > 1 ? "  x" + r.getCount() : ""), dx, by, 0.65f, Ui.alpha(PAPER, a));
            by += 12;
            by = button(c, dx, by, bw, "Make one", () -> KitClient.send(Kit.CRAFT, 1 | 0xFFFF << 8, 0), a, dt);
            by = button(c, dx, by, bw, "Make all", () -> KitClient.send(Kit.CRAFT, 2 | 0xFFFF << 8, 0), a, dt);
        } else {
            Ui.text(c, textRenderer, "Drag ingredients into the grid.", dx, by, 0.55f, Ui.alpha(FAINT, a));
            by += 12;
        }
        boolean any = false;
        for (ItemStack g : KitClient.grid) any |= !g.isEmpty();
        if (any) button(c, dx, by, bw, "Clear the grid", () -> KitClient.send(Kit.CRAFT_CLEAR, 0, 0), a, dt);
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
        if (s.isEmpty()) return y + 14;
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

    // ---- the combat deck: edited right here ----

    private int deckRow = -1, deckSlot = -1;
    private float deckScroll, deckScrollWant;
    private static final String[] ROWS = {"FRONT RIGHT", "FRONT LEFT", "BACK RIGHT", "BACK LEFT", "AIR"};

    private Fighting.Move hoverMove;
    private long confirmAt;

    private void deck(DrawContext c, MinecraftClient mc, int x, int y, int w, int h, float a, float dt) {
        var st = Deck.style();
        // The style: the base you fight from (its body), whatever moves the deck mixes in.
        int sx = x;
        for (Fighting.Style s : Deck.known()) {
            String nm = s.name().toUpperCase();
            int sw = (int) Ui.width(textRenderer, nm, 0.65f) + 14;
            boolean sel = s == st, on = over(sx, y, sw, 14);
            float hv = hover("style" + s.id(), on || sel, dt);
            int col = 0xFF000000 | s.color();
            c.fill(sx, y, sx + sw, y + 14, Ui.alpha(sel ? col : 0xF0E9DC, (sel ? 0.85f : 0.05f + 0.08f * hv) * a));
            if (!sel) c.fill(sx, y + 13, sx + (int) (sw * hv), y + 14, Ui.alpha(col, a));
            Ui.text(c, textRenderer, nm, sx + 7, y + 4, 0.65f, Ui.alpha(PAPER, a));
            hots.add(new Hot(sx, y, sw, 14, () -> {
                Deck.show(s);
                deckRow = deckSlot = -1;
            }));
            sx += sw + 4;
        }
        int listW = Math.min(250, (int) (w * 0.6f));
        var base = Fighting.base(st);
        String[] bn = {"SPEED", "POWER", "STURDINESS", "STAMINA", "AGILITY"};
        float[] bv = {base.speed(), base.power(), base.sturdiness(), base.stamina(), base.agility()};
        int bw = (listW - 4 * 6) / 5;
        for (int i = 0; i < 5; i++) {
            int bx = x + i * (bw + 6), by = y + 20;
            float k = MathHelper.clamp((bv[i] - 0.8f) / 0.4f, 0, 1) * stagger(0.3f, i, 0.04f);
            Ui.text(c, textRenderer, bn[i], bx, by, 0.45f, Ui.alpha(SOFT, a));
            c.fill(bx, by + 7, bx + bw, by + 9, Ui.alpha(0xF0E9DC, 0.1f * a));
            c.fill(bx, by + 7, bx + (int) (bw * k), by + 9, Ui.alpha(bv[i] > 1.001f ? GOLD : bv[i] < 0.999f ? 0x8C857A : 0xF0E9DC, a));
        }
        // The rows of the deck: click a slot, then what goes in it.
        int yy = y + 40, lead = 18, slotW = (listW - lead - 6) / 4;
        for (int q = 0; q < Fighting.ROWS; q++) {
            float in = stagger(0.3f, q, 0.05f) * a;
            // Which side of the stance diamond the row is thrown from (the air: the diamond, and up).
            float dcx = x + 7, dcy = yy + 14;
            if (q < 4) Ui.diamond(c, dcx, dcy, 6, q, -1, in);
            else {
                Ui.diamond(c, dcx, dcy + 1, 5, -1, -1, in * 0.6f);
                Ui.tri(c, dcx, dcy - 9, dcx - 3, dcy - 5, dcx + 3, dcy - 5, Ui.alpha(GOLD, in));
            }
            for (int i = 0; i < Fighting.SLOTS; i++) {
                int bx = x + lead + i * (slotW + 2), by = yy + 7;
                int id = Deck.slot(q, i);
                Fighting.Move m = Deck.move(id);
                boolean heavy = i == Fighting.HEAVY_SLOT, sel = deckRow == q && deckSlot == i, on = over(bx, by, slotW, 15);
                if (on && m != null) hoverMove = m;
                float hv = hover("ds" + q + i, on || sel, dt);
                c.fill(bx, by, bx + slotW, by + 15, Ui.alpha(sel ? 0xD9472B : 0xF0E9DC, (sel ? 0.3f : 0.06f + 0.06f * hv) * in));
                if (m != null) c.fill(bx, by, bx + slotW, by + 1, Ui.alpha(0xFF000000 | Fighting.styleOf(m).color(), 0.8f * in));
                c.fill(bx, by + 14, bx + (int) (slotW * Math.max(hv, sel ? 1 : 0)), by + 15, Ui.alpha(heavy ? GOLD : VERMILION, in));
                if (heavy) c.fill(bx, by, bx + 1, by + 15, Ui.alpha(GOLD, in));
                String nm = m == null ? "—" : m.name();
                while (nm.length() > 2 && Ui.width(textRenderer, nm, 0.6f) > slotW - 8) nm = nm.substring(0, nm.length() - 1);
                Ui.text(c, textRenderer, nm, bx + 4, by + 5, 0.6f, Ui.alpha(m == null ? FAINT : PAPER, in));
                final int qq = q, ii = i;
                hots.add(new Hot(bx, by, slotW, 15, () -> {
                    deckRow = qq;
                    deckSlot = ii;
                    deckScrollWant = 0;
                }));
            }
            yy += 26;
        }
        // The style's own deck, back: a second click to be sure.
        boolean sure = confirmAt != 0 && since(confirmAt) < 3;
        button(c, x, yy + 4, Math.min(listW, 150), sure ? "Click again to reset" : "Style Default", () -> {
            if (confirmAt != 0 && since(confirmAt) < 3) {
                Deck.reset();
                deckRow = deckSlot = -1;
                confirmAt = 0;
            } else confirmAt = System.nanoTime();
        }, a, dt);
        // On the right: the move, playing; and what could go in the chosen slot.
        int dx = x + listW + 14, dw = w - listW - 14;
        c.fill(dx - 7, y + 18, dx - 6, y + h - 10, Ui.alpha(0xF0E9DC, 0.1f * a));
        if (dw < 80) return;
        Fighting.Move shown = hoverMove != null ? hoverMove : deckRow >= 0 ? Deck.move(Deck.slot(deckRow, deckSlot)) : Deck.move(Deck.slot(0, 0));
        hoverMove = null;
        int pvH = 104;
        preview(c, mc, shown, dx, y + 18, dw, pvH, a, dt);
        if (deckRow < 0) return;
        int top = y + 18 + pvH + 6;
        Ui.text(c, textRenderer, ROWS[deckRow] + (deckSlot == Fighting.HEAVY_SLOT ? "  ·  HEAVY" : "  ·  " + (deckSlot + 1)), dx, top, 0.55f, Ui.alpha(SOFT, a));
        top += 10;
        // Every move you've learned that fits, from every style you know (a deck mixes them).
        List<Fighting.Move> fit = new ArrayList<>();
        for (Fighting.Style s : Deck.known()) for (Fighting.Move m : Deck.learned(s)) if (m.fits(deckRow, deckSlot)) fit.add(m);
        int view = y + h - 8 - top, ch = 18;
        float max = Math.max(0, (fit.size() + 1) * ch - view);
        deckScrollWant = Math.min(deckScrollWant, max);
        deckScroll += (deckScrollWant - deckScroll) * Math.min(1, dt * 14);
        c.enableScissor(dx - 2, top, dx + dw, top + view);
        int cur = Deck.slot(deckRow, deckSlot);
        for (int n = 0; n <= fit.size(); n++) {
            int ry = (int) (top + n * ch - deckScroll);
            if (ry + ch < top || ry > top + view) continue;
            Fighting.Move m = n < fit.size() ? fit.get(n) : null;
            boolean in = m != null ? Fighting.id(m) == cur : cur < 0, on = over(dx, ry, dw, ch - 2) && mouseY >= top && mouseY < top + view;
            if (on && m != null) hoverMove = m;
            float hv = hover("cand" + n, on, dt);
            c.fill(dx, ry, dx + dw, ry + ch - 2, Ui.alpha(in ? 0xD9472B : 0xF0E9DC, (in ? 0.25f : 0.04f + 0.08f * hv) * a));
            c.fill(dx, ry, dx + (int) (dw * hv), ry + ch - 2, Ui.alpha(0xD9472B, 0.15f * hv * a));
            if (m != null) {
                var ms = Fighting.styleOf(m);
                c.fill(dx, ry, dx + 2, ry + ch - 2, Ui.alpha(0xFF000000 | ms.color(), a));
                Ui.text(c, textRenderer, m.name(), dx + 7 + 3 * hv, ry + 3, 0.7f, Ui.alpha(PAPER, a));
                String info = ms.name() + "  ·  " + (m.hits() > 1 ? m.hits() + " hits  ·  " : "") + String.format("%.1f", m.damage()) + " dmg";
                Ui.text(c, textRenderer, info, dx + 7 + 3 * hv, ry + 11, 0.45f, Ui.alpha(SOFT, a));
            } else Ui.text(c, textRenderer, "Empty", dx + 7 + 3 * hv, ry + 5, 0.7f, Ui.alpha(FAINT, a));
            final int id = m != null ? Fighting.id(m) : -1;
            if (mouseY >= top && mouseY < top + view) hots.add(new Hot(dx, ry, dw, ch - 2, () -> Deck.set(deckRow, deckSlot, id)));
        }
        c.disableScissor();
    }

    // ---- the move preview, and exporting its frames ----

    private static final int CAP_FRAMES = 12, CAP_COLS = 4;
    private int capFrame = -1;
    private net.minecraft.client.texture.NativeImage sheet;
    private final StringBuilder capJson = new StringBuilder();
    private Fighting.Move capMove, lastShown;

    private void preview(DrawContext c, MinecraftClient mc, Fighting.Move m, int x, int y, int w, int h, float a, float dt) {
        c.fill(x, y, x + w, y + h, Ui.alpha(0x000000, 0.25f * a));
        if (m == null || mc.player == null) return;
        if (capFrame >= 0 && capMove != null) m = capMove;
        if (m != lastShown) {
            lastShown = m;
            Fight.previewStart = Fight.clock();
        }
        boolean capturing = capFrame >= 0;
        float capT = capturing ? m.length() * capFrame / (CAP_FRAMES - 1) : -1;
        Fight.previewMove = m;
        Fight.previewStance = deckRow >= 0 && deckRow < 4 ? deckRow : Fight.stance();
        Fight.previewing = true;
        Fight.previewFixed = capT;
        int ph = h - 14;
        try {
            net.minecraft.client.gui.screen.ingame.InventoryScreen.drawEntity(c, x, y, x + w, y + ph, 30, 0.0625f, x + w * 0.5f + 60, y + ph * 0.4f, mc.player);
            if (capturing) capture(c, mc, x, y, w, ph, capT);
        } finally {
            Fight.previewing = false;
            Fight.previewFixed = -1;
        }
        var ms = Fighting.styleOf(m);
        Ui.text(c, textRenderer, m.name(), x + 5, y + h - 11, 0.65f, Ui.alpha(PAPER, a));
        c.fill(x, y + h - 1, x + w, y + h, Ui.alpha(0xFF000000 | ms.color(), a));
        String ex = capturing ? "EXPORTING " + (capFrame + 1) + "/" + CAP_FRAMES : "EXPORT FRAMES";
        float ew = Ui.width(textRenderer, ex, 0.45f);
        boolean on = over((int) (x + w - ew - 8), y + h - 12, (int) ew + 6, 10);
        float hv = hover("export", on, dt);
        Ui.text(c, textRenderer, ex, x + w - ew - 5, y + h - 9, 0.45f, Ui.alpha(hv > 0.05f || capturing ? VERMILION : SOFT, a));
        final Fighting.Move mm = m;
        if (!capturing) hots.add(new Hot((int) (x + w - ew - 8), y + h - 12, (int) ew + 6, 10, () -> {
            capMove = mm;
            capFrame = 0;
            capJson.setLength(0);
        }));
    }

    /** One frame of the preview into the contact sheet, and its pose into the JSON; after the last, both saved to screenshots/kata/. */
    private void capture(DrawContext c, MinecraftClient mc, int x, int y, int w, int h, float time) {
        c.draw();
        double sf = mc.getWindow().getScaleFactor();
        int cx = (int) Math.round(x * sf), cy = (int) Math.round(y * sf), cw = (int) Math.round(w * sf), ch = (int) Math.round(h * sf);
        try (net.minecraft.client.texture.NativeImage shot = net.minecraft.client.util.ScreenshotRecorder.takeScreenshot(mc.getFramebuffer())) {
            int rowsN = (CAP_FRAMES + CAP_COLS - 1) / CAP_COLS;
            if (sheet == null) sheet = new net.minecraft.client.texture.NativeImage(cw * CAP_COLS, ch * rowsN, true);
            int ox = (capFrame % CAP_COLS) * cw, oy = (capFrame / CAP_COLS) * ch;
            for (int j = 0; j < ch; j++) for (int i = 0; i < cw; i++) {
                int sx = cx + i, sy = cy + j;
                if (sx >= 0 && sy >= 0 && sx < shot.getWidth() && sy < shot.getHeight()) sheet.setColor(ox + i, oy + j, shot.getColor(sx, sy));
            }
        } catch (Exception e) {
            capFrame = -1;
            return;
        }
        net.pglol.kata.rig.Pose pose = Animator.pose(mc.player, 1);
        capJson.append(capJson.length() == 0 ? "[\n" : ",\n").append(String.format(java.util.Locale.ROOT, "  {\"frame\": %d, \"time\": %.3f, \"offset\": [%.2f, %.2f, %.2f], \"bones\": {",
            capFrame + 1, time, pose.offset[0], pose.offset[1], pose.offset[2]));
        net.pglol.kata.rig.Bone[] bones = net.pglol.kata.rig.Bone.values();
        for (int b = 0; b < bones.length; b++)
            capJson.append(String.format(java.util.Locale.ROOT, "%s\"%s\": [%.1f, %.1f, %.1f]", b == 0 ? "" : ", ", bones[b].name().toLowerCase(java.util.Locale.ROOT),
                pose.get(bones[b], 0), pose.get(bones[b], 1), pose.get(bones[b], 2)));
        capJson.append("}}");
        capFrame++;
        if (capFrame >= CAP_FRAMES) {
            capFrame = -1;
            try {
                java.nio.file.Path dir = mc.runDirectory.toPath().resolve("screenshots").resolve("kata");
                java.nio.file.Files.createDirectories(dir);
                String name = capMove.id().replace(':', '_') + "_" + new java.text.SimpleDateFormat("MMdd-HHmmss").format(new java.util.Date());
                sheet.writeTo(dir.resolve(name + ".png"));
                capJson.append("\n]\n");
                java.nio.file.Files.writeString(dir.resolve(name + ".json"), "{\"move\": \"" + capMove.id() + "\", \"stance\": " + Math.max(0, deckRow) + ", \"frames\": " + capJson + "}\n");
                Hud.pop("FRAMES SAVED: screenshots/kata", 0xFFEDE5D3);
            } catch (Exception e) {
                Hud.pop("COULDN'T SAVE FRAMES", 0xFFFF5A4A);
            } finally {
                sheet.close();
                sheet = null;
            }
        }
    }

    // ---- the system ----

    private void system(DrawContext c, MinecraftClient mc, int x, int y, int w, int h, float a, float dt) {
        // The buttons, and beside them (or under them, if there isn't room) what a game mod adds there.
        int bw = systemSide == null ? Math.min(w, 200) : Math.min(200, Math.max(110, (int) (w * 0.42f)));
        int sideX = x + bw + 16;
        boolean beside = systemSide != null && x + w - sideX >= 130;
        if (beside) systemSide.draw(this, c, sideX, y, x + w - sideX, h, a, dt);
        title(c, x, y, "SYSTEM", "the game itself", a);
        int yy = y + 24;
        int i = 0;
        yy = sysButton(c, x, yy, bw, "Return", "back to the fight", this::close, a, dt, i++);
        yy = sysButton(c, x, yy, bw, "Options", "", () -> child(new net.minecraft.client.gui.screen.option.OptionsScreen(this, mc.options)), a, dt, i++);
        yy = sysButton(c, x, yy, bw, "Controls", "", () -> child(new net.minecraft.client.gui.screen.option.KeybindsScreen(this, mc.options)), a, dt, i++);
        yy = sysButton(c, x, yy, bw, "Camera", "", () -> child(new KataCamScreen(this)), a, dt, i++);
        if (mc.player.isCreative())
            yy = sysButton(c, x, yy, bw, KitClient.builder ? "Creative: building" : "Creative: the kit",
                KitClient.builder ? "Minecraft's hotbar and inventory" : "Kata's storage, Creative+ in it", () -> {
                    KitClient.setBuilder(!KitClient.builder);
                    if (KitClient.builder) close(); // (this menu is the kit's)
                }, a, dt, i++);
        if (Replays.present()) yy = sysButton(c, x, yy, bw, "Recording", "", Replays::recordingMenu, a, dt, i++);
        if (mc.getNetworkHandler() != null)
            yy = sysButton(c, x, yy, bw, "Advancements", "", () -> child(new net.minecraft.client.gui.screen.advancement.AdvancementsScreen(mc.getNetworkHandler().getAdvancementHandler(), this)), a, dt, i++);
        if (mc.isIntegratedServerRunning() && mc.getServer() != null && !mc.getServer().isRemote())
            yy = sysButton(c, x, yy, bw, "Open to LAN", "", () -> child(new net.minecraft.client.gui.screen.OpenToLanScreen(this)), a, dt, i++);
        yy += 8;
        yy = sysButton(c, x, yy, bw, "Quit game", "", this::disconnect, a, dt, i);
        if (systemSide != null && !beside) systemSide.draw(this, c, x, yy + 14, w, y + h - yy - 14, a, dt);
    }

    /**
     * Arts: powers and skills, from the mods built on Kata Core (nothing of the core's own fighting: that's
     * the Combat Deck). Down the left, the categories and their trees; in the middle the chosen tree, roots at
     * the top growing down, each node lit as it's learned; on the right, the chosen ability: what it does,
     * its rank, what it needs, learning it, and putting an active one in an ability slot.
     */
    private String artsTree, artsSel;

    private void arts(DrawContext c, MinecraftClient mc, int x, int y, int w, int h, float a, float dt) {
        title(c, x, y, "ARTS", "", a);
        String pts = SkillsClient.points + " POINTS" + (SkillsClient.level > 0 ? "   LEVEL " + SkillsClient.level : "");
        Ui.text(c, textRenderer, pts, x + w - Ui.width(textRenderer, pts, 0.6f), y + 3, 0.6f, Ui.alpha(GOLD, a));
        var trees = net.pglol.kata.api.KataApi.trees();
        if (trees.isEmpty()) {
            return; // (the tab isn't shown without any)
        }
        net.pglol.kata.api.SkillTree tree = null;
        for (var t : trees) if (t.id().equals(artsTree)) tree = t;
        if (tree == null) {
            tree = trees.get(0);
            artsTree = tree.id();
        }
        // The categories and their trees.
        java.util.Map<String, java.util.List<net.pglol.kata.api.SkillTree>> cats = new java.util.LinkedHashMap<>();
        for (var t : trees) cats.computeIfAbsent(t.category().toUpperCase(java.util.Locale.ROOT), k -> new java.util.ArrayList<>()).add(t);
        int lw = w < 420 ? 76 : 96, ly = y + 22, i = 0;
        for (var en : cats.entrySet()) {
            Ui.text(c, textRenderer, en.getKey(), x, ly, 0.5f, Ui.alpha(FAINT, a));
            ly += 9;
            for (var t : en.getValue()) {
                boolean sel = t.id().equals(artsTree), on = over(x, ly, lw, 14);
                float hv = hover("tree" + t.id(), on || sel, dt), in = stagger(0.1f, i++, 0.04f) * a;
                int col = 0xFF000000 | t.color();
                c.fill(x, ly, x + lw, ly + 14, Ui.alpha(sel ? col : 0xF0E9DC, (sel ? 0.75f : 0.04f + 0.06f * hv) * in));
                Ui.text(c, textRenderer, t.seal().isEmpty() ? "" : t.seal().substring(0, 1), x + 4, ly + 3, 0.8f, Ui.alpha(sel ? PAPER : col, in));
                Ui.text(c, textRenderer, textRenderer.trimToWidth(t.name(), (int) ((lw - 20) / 0.62f)), x + 16, ly + 4, 0.62f, Ui.alpha(PAPER, in));
                var tt = t;
                hots.add(new Hot(x, ly, lw, 14, () -> {
                    artsTree = tt.id();
                    artsSel = null;
                }));
                ly += 16;
            }
            ly += 4;
        }
        // The chosen ability (or the tree's first).
        net.pglol.kata.api.Ability sel = net.pglol.kata.api.KataApi.ability(artsSel);
        if (sel == null || !sel.tree().equals(tree.id())) sel = tree.abilities().isEmpty() ? null : tree.abilities().get(0);
        int pw = MathHelper.clamp((int) (w * 0.36f), 110, 160); // the chosen one, always beside the tree
        int gx = x + lw + 14, gw = w - lw - 14 - (pw > 0 ? pw + 12 : 0), gy = y + 22;
        int tcol = 0xFF000000 | tree.color();
        Ui.text(c, textRenderer, tree.name().toUpperCase(java.util.Locale.ROOT), gx, gy, 0.7f, Ui.alpha(tcol, a));
        if (!tree.description().isEmpty())
            Ui.text(c, textRenderer, textRenderer.trimToWidth(tree.description(), (int) (gw / 0.55f)), gx, gy + 10, 0.55f, Ui.alpha(SOFT, a));
        // The tree: lines from what each needs, then the nodes over them.
        int node = 24, cw = Math.max(30, Math.min(46, (gw - 28) / 3)), rh = 40, ox = gx + 4, oy = gy + 26;
        java.util.Map<String, int[]> at = new java.util.HashMap<>();
        for (var ab : tree.abilities()) at.put(ab.id(), new int[] {ox + ab.col() * cw, oy + ab.row() * rh});
        for (var ab : tree.abilities()) {
            int[] p1 = at.get(ab.id());
            for (String req : ab.requires()) {
                String rid = req.contains("@") ? req.substring(0, req.lastIndexOf('@')) : req;
                if (!rid.contains(":")) rid = ab.id().substring(0, ab.id().indexOf(':') + 1) + rid;
                int[] p0 = at.get(rid);
                if (p0 == null) continue;
                boolean lit = SkillsClient.rank(rid) > 0;
                int lc = Ui.alpha(lit ? tcol : 0xF0E9DC, (lit ? 0.8f : 0.15f) * a);
                int x0 = p0[0] + node / 2, y0 = p0[1] + node, x1 = p1[0] + node / 2, y1 = p1[1];
                int my = (y0 + y1) / 2;
                c.fill(x0, y0, x0 + 1, my, lc);
                c.fill(Math.min(x0, x1), my, Math.max(x0, x1) + 1, my + 1, lc);
                c.fill(x1, my, x1 + 1, y1, lc);
            }
        }
        int k = 0;
        for (var ab : tree.abilities()) {
            int[] p0 = at.get(ab.id());
            int nx = p0[0], ny = p0[1];
            if (ny + node > y + h) continue;
            int r = SkillsClient.rank(ab.id());
            boolean ready = SkillsClient.ready(ab), chosen = sel != null && sel.id().equals(ab.id()), on = over(nx, ny, node, node);
            float hv = hover("node" + ab.id(), on || chosen, dt), in = stagger(0.2f, k++, 0.03f) * a;
            int ny2 = ny - (int) (2 * hv);
            if (chosen) c.fill(nx - 2, ny2 - 2, nx + node + 2, ny2 + node + 2, Ui.alpha(GOLD, in));
            c.fill(nx, ny2, nx + node, ny2 + node, Ui.alpha(r > 0 ? tcol : 0x17181B, (r > 0 ? 0.9f : 0.95f) * in));
            if (r == 0) {
                int edge = Ui.alpha(ready ? tcol : 0x5F5A52, (ready ? 0.9f : 0.5f) * in);
                c.fill(nx, ny2, nx + node, ny2 + 1, edge);
                c.fill(nx, ny2 + node - 1, nx + node, ny2 + node, edge);
                c.fill(nx, ny2, nx + 1, ny2 + node, edge);
                c.fill(nx + node - 1, ny2, nx + node, ny2 + node, edge);
            }
            String seal = ab.seal().isEmpty() ? "?" : ab.seal().substring(0, 1);
            Ui.text(c, textRenderer, seal, nx + node / 2f - Ui.width(textRenderer, seal, 1.1f) / 2, ny2 + 7, 1.1f, Ui.alpha(r > 0 || ready ? PAPER : FAINT, in));
            if (!ab.active()) c.fill(nx + node - 5, ny2 + 2, nx + node - 2, ny2 + 5, Ui.alpha(PAPER, 0.5f * in)); // passives: a corner mark
            // Rank pips.
            for (int q = 0; q < ab.maxRank() && ab.maxRank() > 1; q++) {
                int px = nx + node / 2 - ab.maxRank() * 2 + q * 4;
                c.fill(px, ny2 + node + 2, px + 3, ny2 + node + 4, Ui.alpha(q < r ? GOLD : 0x5F5A52, in));
            }
            var abF = ab;
            hots.add(new Hot(nx, ny, node, node, () -> artsSel = abF.id()));
        }
        // The chosen ability.
        if (sel == null || pw == 0) return;
        int px = x + w - pw, py = gy;
        c.fill(px - 6, py - 4, px + pw, y + h, Ui.alpha(0xF0E9DC, 0.04f * a));
        Ui.text(c, textRenderer, sel.name().toUpperCase(java.util.Locale.ROOT), px, py, 0.75f, Ui.alpha(PAPER, a));
        int r = SkillsClient.rank(sel.id());
        String kind = (sel.active() ? "ACTIVE" : "PASSIVE") + (sel.maxRank() > 1 ? "   RANK " + r + "/" + sel.maxRank() : r > 0 ? "   LEARNED" : "")
            + (sel.active() && sel.cooldown() > 0 ? "   " + trimNum(sel.cooldown()) + "s" : "");
        Ui.text(c, textRenderer, kind, px, py + 11, 0.5f, Ui.alpha(GOLD, a));
        int ty = py + 22;
        for (String line : wrap(sel.description(), (int) (pw / 0.6f))) {
            Ui.text(c, textRenderer, line, px, ty, 0.6f, Ui.alpha(SOFT, a));
            ty += 8;
        }
        ty += 4;
        if (!sel.requires().isEmpty() || sel.level() > 0) {
            StringBuilder need = new StringBuilder("NEEDS ");
            boolean first = true;
            for (String req : sel.requires()) {
                String rid = req.contains("@") ? req.substring(0, req.lastIndexOf('@')) : req;
                if (!rid.contains(":")) rid = sel.id().substring(0, sel.id().indexOf(':') + 1) + rid;
                var ra = net.pglol.kata.api.KataApi.ability(rid);
                need.append(first ? "" : ", ").append(ra == null ? rid : ra.name()).append(req.contains("@") ? " " + req.substring(req.lastIndexOf('@') + 1) : "");
                first = false;
            }
            if (sel.level() > 0) need.append(first ? "" : ", ").append("level ").append(sel.level());
            for (String line : wrap(need.toString(), (int) (pw / 0.5f))) {
                Ui.text(c, textRenderer, line, px, ty, 0.5f, Ui.alpha(SkillsClient.ready(sel) ? FAINT : VERMILION, a));
                ty += 7;
            }
            ty += 4;
        }
        var selF = sel;
        if (r < sel.maxRank()) {
            if (sel.byPoints()) {
                boolean can = SkillsClient.ready(sel) && SkillsClient.points >= sel.cost();
                ty = button(c, px, ty, pw, (r == 0 ? "LEARN" : "RAISE") + "  (" + sel.cost() + " pt" + (sel.cost() == 1 ? ")" : "s)"),
                    () -> { if (can) Fight.send(KataNet.SKILL_LEARN, net.pglol.kata.api.KataApi.abilityIndex(selF.id()), 0); }, can ? a : a * 0.45f, dt);
            } else {
                Ui.text(c, textRenderer, "Learned out in the world.", px, ty + 2, 0.55f, Ui.alpha(FAINT, a));
                ty += 14;
            }
        }
        if (sel.active() && r > 0) {
            Ui.text(c, textRenderer, "SLOT", px, ty + 2, 0.5f, Ui.alpha(FAINT, a));
            int in = SkillsClient.slotOf(sel.id());
            for (int q = 0; q < net.pglol.kata.api.Skills.SLOTS; q++) {
                int bx = px + 24 + q * 26, slotQ = q;
                boolean here = in == q, on = over(bx, ty, 22, 14);
                c.fill(bx, ty, bx + 22, ty + 14, Ui.alpha(here ? GOLD : 0xF0E9DC, here ? 0.9f * a : (0.08f + (on ? 0.1f : 0)) * a));
                String key = SkillsClient.KEYS[q].getBoundKeyLocalizedText().getString();
                if (key.length() > 3) key = key.substring(0, 3);
                Ui.text(c, textRenderer, key, bx + 11 - Ui.width(textRenderer, key, 0.6f) / 2, ty + 4, 0.6f, Ui.alpha(here ? 0x111111 : PAPER, a));
                hots.add(new Hot(bx, ty, 22, 14, () -> Fight.send(KataNet.SKILL_SLOT, slotQ, here ? 0 : net.pglol.kata.api.KataApi.abilityIndex(selF.id()) + 1)));
            }
        }
    }

    private static String trimNum(float f) {
        return f == Math.round(f) ? String.valueOf(Math.round(f)) : String.format(java.util.Locale.ROOT, "%.1f", f);
    }

    /** Words broken into lines no wider than w (in unscaled pixels). */
    private java.util.List<String> wrap(String text, int w) {
        java.util.List<String> out = new java.util.ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            String t = line.length() == 0 ? word : line + " " + word;
            if (textRenderer.getWidth(t) > w && line.length() > 0) {
                out.add(line.toString());
                line = new StringBuilder(word);
            } else line = new StringBuilder(t);
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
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
        Ui.text(c, textRenderer, label, sx + 10 + 4 * hv, y + 7, 0.85f, Ui.alpha(PAPER, in));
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
        // Kata is played on its server only: leaving it is leaving the game.
        mc.scheduleStop();
    }

    // ---- shared pieces ----

    /** A heading (no subtext: the heading says it). */
    public void title(DrawContext c, int x, int y, String t, String sub, float a) {
        Ui.text(c, textRenderer, t, x, y, 0.85f, Ui.alpha(PAPER, a));
    }

    /** Text for a tab a game mod adds. */
    public void text(DrawContext c, String s, float x, float y, float scale, int col, float a) {
        Ui.text(c, textRenderer, s, x, y, scale, Ui.alpha(col, a));
    }

    /** Open a tab by its name (a game mod's: "SHOP"); false if there's none. */
    public boolean openTab(String name) {
        for (int i = 0; i < EXTRA.size(); i++) if (EXTRA.get(i).name().equals(name)) {
            tabTo(SEALS.length + i);
            return true;
        }
        return false;
    }

    public static boolean hasTab(String name) {
        for (Tab t : EXTRA) if (t.name().equals(name)) return true;
        return false;
    }

    /** For a game mod's panel: whether the mouse is over a box, an eased hover amount, a click area. */
    public boolean mouseOver(int x, int y, int w, int h) {
        return over(x, y, w, h);
    }

    public float hoverOf(String key, boolean on, float dt) {
        return hover(key, on, dt);
    }

    public void clickable(int x, int y, int w, int h, Runnable run) {
        hots.add(new Hot(x, y, w, h, run));
    }

    /** An ink button: the fill sweeps in from the left under the mouse, the label eases right. Returns the y under it. */
    public int button(DrawContext c, int x, int y, int w, String label, Runnable run, float a, float dt) {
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
