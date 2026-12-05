package net.pglol.kata.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.item.ItemGroup;
import net.minecraft.item.ItemGroups;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.KataNet;
import net.pglol.kata.Kit;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Drag and drop for every slot Kata shows (the storage menu, the body, a container, the crafting grid,
 * Creative+), one set of rules everywhere:
 *  - drag a stack onto another slot to move it there (onto a different item: they swap places)
 *  - click a slot to pick it out (its details, what you can do with it)
 *  - right click takes half to carry: click a slot to put it all down there, right click to put down one
 *  - shift click sends it where it belongs (into an open container, onto the body, between quick slots and storage)
 *  - Q over a slot drops one (Ctrl+Q the stack); dropped outside the panel, it goes on the ground
 *  - Creative+: click an item for the amount on the slider (into storage), drag it onto a slot, shift click a full stack;
 *    a stack dragged back onto the Creative+ list is deleted
 * Every move is the server's to make (Kit): what's shown here moves at once, and the server's answer
 * follows a moment later.
 */
public final class Stash {
    private Stash() {}

    /** The screen showing the slots: what counts as inside it (outside, a drop is thrown), and a slot picked. */
    public interface Host {
        boolean inside(double x, double y);

        void select(int address);
    }

    /** A Creative+ item (not a slot). */
    public static final int CREATIVE = -2;
    private static final int VERMILION = 0xFFD9472B, GOLD = 0xFFE0A64A, PAPER = 0xFFF0E9DC, SOFT = 0xFFA79F8E, FAINT = 0xFF5F5A52;

    private record Cell(int addr, int x, int y, ItemStack item) { }

    private static final List<Cell> CELLS = new ArrayList<>();
    private static final Map<String, Float> ANIM = new HashMap<>();
    private static Host host;
    private static int mouseX, mouseY;
    private static long lastFrame;
    private static float dt = 0.016f;

    // What the mouse is doing: pressed on a slot (maybe about to drag), carrying a stack (dragged, or half
    // taken with a right click), or carrying something out of Creative+.
    private static int down = -1;
    private static ItemStack downItem = ItemStack.EMPTY;
    private static double downX, downY;
    private static boolean dragging;
    private static int held = -1, heldN;
    private static ItemStack heldShow = ItemStack.EMPTY;
    private static boolean carry;
    private static ItemStack creative = ItemStack.EMPTY;

    /** Creative+: how many come out with each click (the slider). */
    static int amount = 1;

    // ---- what's shown: the server's, with a move just made shown done until the server says so ----

    private record Pending(int from, int to, ItemStack fromBefore, ItemStack toBefore, ItemStack fromAfter, ItemStack toAfter, long at) { }

    private static Pending pend;

    /** The stack at an address as it should look now. */
    static ItemStack shown(int addr) {
        var p = MinecraftClient.getInstance().player;
        if (p == null) return ItemStack.EMPTY;
        ItemStack real = KitClient.get(p, addr);
        if (pend != null && System.nanoTime() - pend.at < 600_000_000L) {
            if (addr == pend.from && ItemStack.areEqual(real, pend.fromBefore)) return pend.fromAfter;
            if (addr == pend.to && ItemStack.areEqual(real, pend.toBefore)) return pend.toAfter;
        }
        return real;
    }

    // ---- each frame ----

    public static void frame(Host h, int mx, int my) {
        host = h;
        mouseX = mx;
        mouseY = my;
        CELLS.clear();
        long now = System.nanoTime();
        dt = lastFrame == 0 ? 0.016f : Math.min(0.1f, (now - lastFrame) / 1e9f);
        lastFrame = now;
    }

    private static float hover(String key, boolean on) {
        float v = ANIM.getOrDefault(key, 0f);
        v = MathHelper.clamp(v + (on ? dt * 10 : -dt * 6), 0, 1);
        ANIM.put(key, v);
        if (ANIM.size() > 2048) ANIM.clear();
        return v * v * (3 - 2 * v);
    }

    private static boolean over(int x, int y) {
        return mouseX >= x && mouseX < x + 19 && mouseY >= y && mouseY < y + 19;
    }

    /** Would this address take what's being carried (lit up as somewhere it can go)? */
    private static boolean takes(int addr, ItemStack s) {
        if (s.isEmpty()) return false;
        var p = MinecraftClient.getInstance().player;
        if (addr >= Kit.DOLL_BASE && addr < Kit.DOLL_BASE + Kit.DOLL) {
            int d = addr - Kit.DOLL_BASE, f = Kit.fits(p, s);
            return f == d || (f == Kit.WEAPON_1 && d == Kit.WEAPON_2);
        }
        return addr != Kit.RESULT;
    }

    /** A slot: its cell, what's in it, lit when the mouse is on it, picked (sel), or it can take what's carried. */
    public static void cell(DrawContext c, int addr, int x, int y, float a, boolean sel, String tag) {
        CELLS.add(new Cell(addr, x, y, ItemStack.EMPTY));
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        ItemStack s = shown(addr);
        boolean on = over(x, y);
        float hv = hover("c" + addr, on);
        ItemStack carried = held >= 0 ? heldShow : creative;
        boolean target = !carried.isEmpty() && addr != held && takes(addr, carried);
        c.fill(x, y, x + 19, y + 19, Ui.alpha(sel ? 0x3A1810 : 0x000000, (sel ? 0.8f : 0.42f + 0.12f * hv) * a));
        c.fill(x, y, x + 19, y + 1, Ui.alpha(0xF0E9DC, (0.07f + 0.08f * hv) * a));
        c.fill(x, y, x + 1, y + 19, Ui.alpha(0xF0E9DC, 0.04f * a));
        if (target) {
            int g = Ui.alpha(GOLD, (0.25f + 0.45f * hv) * a);
            c.fill(x, y + 18, x + 19, y + 19, g);
            c.fill(x + 18, y, x + 19, y + 19, g);
        }
        if (sel || hv > 0.01f) c.fill(x, y + 18, x + (int) (19 * Math.max(hv, sel ? 1 : 0)), y + 19, Ui.alpha(sel ? VERMILION : 0xF0E9DC, (sel ? 1 : 0.55f * hv) * a));
        if (tag != null && s.isEmpty()) Ui.text(c, tr, tag, x + 10 - Ui.width(tr, tag, 0.42f) / 2, y + 7, 0.42f, Ui.alpha(FAINT, a));
        if (!s.isEmpty() && a > 0.3f) {
            int left = addr == held ? s.getCount() - heldN : s.getCount();
            if (left > 0) {
                c.getMatrices().push();
                float sc = 1 + 0.1f * hv;
                c.getMatrices().translate(x + 9.5f, y + 9.5f - hv, 0);
                c.getMatrices().scale(sc, sc, 1);
                ItemStack show = s.copyWithCount(left);
                c.drawItem(show, -8, -8);
                c.drawItemInSlot(tr, show, -8, -8);
                c.getMatrices().pop();
            }
        }
    }

    /** A Creative+ item to take (not a slot). */
    static void creativeCell(DrawContext c, ItemStack s, int x, int y, float a) {
        CELLS.add(new Cell(CREATIVE, x, y, s));
        boolean on = over(x, y);
        float hv = hover("cr" + x + "," + y, on);
        c.fill(x, y, x + 19, y + 19, Ui.alpha(0x000000, (0.3f + 0.15f * hv) * a));
        if (hv > 0.01f) c.fill(x, y + 18, x + (int) (19 * hv), y + 19, Ui.alpha(GOLD, 0.8f * hv * a));
        if (a > 0.3f) {
            c.getMatrices().push();
            c.getMatrices().translate(x + 9.5f, y + 9.5f - hv, 0);
            float sc = 1 + 0.1f * hv;
            c.getMatrices().scale(sc, sc, 1);
            c.drawItem(s, -8, -8);
            c.getMatrices().pop();
        }
    }

    /** Last, over everything: what's being carried, at the mouse, and the name of what's under it. */
    public static void overlay(DrawContext c) {
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        ItemStack carried = held >= 0 ? heldShow.copyWithCount(Math.max(1, heldN)) : creative;
        if (!carried.isEmpty()) {
            c.getMatrices().push();
            c.getMatrices().translate(0, 0, 400);
            c.drawItem(carried, mouseX - 8, mouseY - 8);
            c.drawItemInSlot(tr, carried, mouseX - 8, mouseY - 8);
            c.getMatrices().pop();
            return;
        }
        Cell h = at(mouseX, mouseY);
        if (h == null || down >= 0 && dragging) return;
        ItemStack s = h.addr == CREATIVE ? h.item : shown(h.addr);
        if (!s.isEmpty()) {
            c.getMatrices().push();
            c.getMatrices().translate(0, 0, 400);
            c.drawItemTooltip(tr, s, mouseX, mouseY);
            c.getMatrices().pop();
        }
    }

    /** Mark where a scrolled list's cells start; after it's drawn, those outside its view are dropped (not clickable). */
    public static int mark() {
        return CELLS.size();
    }

    public static void clip(int mark, int y0, int y1) {
        for (int i = CELLS.size() - 1; i >= mark; i--) {
            Cell c = CELLS.get(i);
            if (c.y + 19 <= y0 || c.y >= y1) CELLS.remove(i);
        }
    }

    public static boolean carrying() {
        return held >= 0 || !creative.isEmpty();
    }

    private static Cell at(double x, double y) {
        for (int i = CELLS.size() - 1; i >= 0; i--) {
            Cell c = CELLS.get(i);
            if (x >= c.x && x < c.x + 19 && y >= c.y && y < c.y + 19) return c;
        }
        return null;
    }

    private static void clear() {
        held = -1;
        heldN = 0;
        heldShow = ItemStack.EMPTY;
        carry = false;
        creative = ItemStack.EMPTY;
        down = -1;
        downItem = ItemStack.EMPTY;
        dragging = false;
    }

    /** Let go of anything carried (the screen closing, a tab changing). */
    public static void reset() {
        clear();
    }

    // ---- what it asks the server for ----

    private static void move(int from, int to, int n) {
        if (from == to || from < 0 || to < 0) return;
        ItemStack src = shown(from), dst = shown(to);
        if (src.isEmpty()) return;
        n = Math.max(1, Math.min(n, src.getCount()));
        // Shown done at once (the same rules as the server's), until the server's answer comes in.
        ItemStack fa = src, ta = dst;
        if (from != Kit.RESULT) {
            if (dst.isEmpty() || ItemStack.areItemsAndComponentsEqual(dst, src)) {
                int cap = to >= Kit.DOLL_BASE && to < Kit.DOLL_BASE + Kit.DOLL ? 1 : src.getMaxCount();
                int k = Math.min(n, cap - dst.getCount());
                if (k > 0 && takes(to, src)) {
                    fa = src.getCount() - k > 0 ? src.copyWithCount(src.getCount() - k) : ItemStack.EMPTY;
                    ta = dst.isEmpty() ? src.copyWithCount(k) : dst.copyWithCount(dst.getCount() + k);
                }
            } else if (n == src.getCount() && takes(to, src)) {
                fa = dst;
                ta = src;
            }
            var p = MinecraftClient.getInstance().player;
            pend = new Pending(from, to, KitClient.get(p, from).copy(), KitClient.get(p, to).copy(), fa, ta, System.nanoTime());
        }
        KitClient.send(Kit.MOVE, (n & 0xFF) | (to << 8), from);
        click(1.0f);
    }

    private static void give(ItemStack s, int to) {
        if (s.isEmpty() || !ClientPlayNetworking.canSend(KataNet.Give.ID)) return;
        ClientPlayNetworking.send(new KataNet.Give(s.copy(), to));
        click(1.25f);
    }

    private static void click(float pitch) {
        MinecraftClient.getInstance().getSoundManager().play(net.minecraft.client.sound.PositionedSoundInstance.master(
            net.minecraft.sound.SoundEvents.ITEM_BUNDLE_INSERT, pitch, 0.35f));
    }

    private static boolean creativeMode() {
        var p = MinecraftClient.getInstance().player;
        return p != null && p.isCreative();
    }

    // ---- the mouse and keys (the screen passes them on; true = taken) ----

    public static boolean press(double x, double y, int button) {
        Cell c = at(x, y);
        boolean shift = net.minecraft.client.gui.screen.Screen.hasShiftDown();
        if (held >= 0 && carry) {
            // Carrying half (or the rest): a click puts it all down, a right click one.
            if (c != null && c.addr >= 0) {
                if (button == 1) {
                    move(held, c.addr, 1);
                    if (--heldN <= 0) clear();
                } else {
                    move(held, c.addr, heldN);
                    clear();
                }
            } else if (c != null && c.addr == CREATIVE && creativeMode()) {
                KitClient.send(Kit.TRASH, 0, held);
                clear();
            } else if (c == null && host != null && !host.inside(x, y)) {
                KitClient.send(Kit.DROP, heldN, held);
                clear();
            } else clear();
            return true;
        }
        if (!creative.isEmpty()) {
            if (c != null && c.addr >= 0) give(button == 1 ? creative.copyWithCount(1) : creative, c.addr);
            clear();
            return true;
        }
        if (c == null) return false;
        if (c.addr == CREATIVE) {
            if (shift) give(c.item.copyWithCount(c.item.getMaxCount()), -1);
            else {
                down = CREATIVE;
                downItem = c.item;
                downX = x;
                downY = y;
                dragging = false;
            }
            return true;
        }
        ItemStack s = shown(c.addr);
        if (button == 0 && shift) {
            if (!s.isEmpty()) {
                KitClient.send(Kit.QUICK_MOVE, 0, c.addr);
                click(0.9f);
            }
            return true;
        }
        if (button == 1) {
            if (s.isEmpty() || c.addr == Kit.RESULT) return true;
            held = c.addr;
            heldN = (s.getCount() + 1) / 2;
            heldShow = s.copy();
            carry = true;
            return true;
        }
        if (button == 0) {
            down = c.addr;
            downX = x;
            downY = y;
            dragging = false;
            return true;
        }
        return false;
    }

    public static boolean drag(double x, double y) {
        if (down == -1 || dragging) return down != -1;
        if (Math.abs(x - downX) + Math.abs(y - downY) < 3) return true;
        dragging = true;
        if (down == CREATIVE) creative = downItem.copyWithCount(Math.max(1, Math.min(amount, downItem.getMaxCount())));
        else {
            ItemStack s = shown(down);
            if (!s.isEmpty()) {
                held = down;
                heldN = s.getCount();
                heldShow = s.copy();
                carry = false;
            }
        }
        return true;
    }

    public static boolean release(double x, double y, int button) {
        if (button != 0 || down == -1) return false;
        if (!dragging) {
            // A click: picked out (or out of Creative+, the slider's amount into storage).
            if (down == CREATIVE) give(downItem.copyWithCount(Math.max(1, Math.min(amount, downItem.getMaxCount()))), -1);
            else if (host != null) host.select(down);
            clear();
            return true;
        }
        Cell c = at(x, y);
        if (held >= 0) {
            if (c != null && c.addr >= 0 && c.addr != held) move(held, c.addr, heldN);
            else if (c != null && c.addr == CREATIVE && creativeMode()) KitClient.send(Kit.TRASH, 0, held);
            else if (c == null && host != null && !host.inside(x, y)) KitClient.send(Kit.DROP, heldN, held);
        } else if (!creative.isEmpty() && c != null && c.addr >= 0) give(creative, c.addr);
        clear();
        return true;
    }

    /** Q over a slot drops one (Ctrl+Q the stack); Esc lets go of anything carried. */
    public static boolean key(int key) {
        if (key == GLFW.GLFW_KEY_ESCAPE && carrying()) {
            clear();
            return true;
        }
        if (key == GLFW.GLFW_KEY_Q) {
            Cell c = at(mouseX, mouseY);
            if (c == null || c.addr < 0 || shown(c.addr).isEmpty() || c.addr == Kit.RESULT) return false;
            KitClient.send(Kit.DROP, net.minecraft.client.gui.screen.Screen.hasControlDown() ? 0 : 1, c.addr);
            return true;
        }
        return false;
    }

    // ---- Creative+ ----

    private static int group = -1, groupPage;
    static final StringBuilder search = new StringBuilder();
    static boolean searching;
    private static float crScroll, crScrollWant;
    private static boolean sliderDrag;
    private static int[] sliderArea;
    private static int[] creativeArea;
    private static List<ItemStack> list = new ArrayList<>();
    private static String listKey = "";

    private static List<ItemGroup> groups() {
        var mc = MinecraftClient.getInstance();
        List<ItemGroup> l = new ArrayList<>();
        if (mc.player == null || mc.world == null) return l;
        ItemGroups.updateDisplayContext(mc.player.networkHandler.getEnabledFeatures(), false, mc.world.getRegistryManager());
        for (ItemGroup g : ItemGroups.getGroupsToDisplay()) if (g.getType() == ItemGroup.Type.CATEGORY && !g.getDisplayStacks().isEmpty()) l.add(g);
        return l;
    }

    private static List<ItemStack> items(List<ItemGroup> gs) {
        String key = group + "|" + search;
        if (key.equals(listKey) && !list.isEmpty()) return list;
        listKey = key;
        List<ItemStack> out = new ArrayList<>();
        String q = search.toString().toLowerCase(java.util.Locale.ROOT).trim();
        java.util.Collection<ItemStack> src = !q.isEmpty() || group < 0 || group >= gs.size() ? ItemGroups.getSearchGroup().getDisplayStacks() : gs.get(group).getDisplayStacks();
        for (ItemStack s : src) {
            if (!q.isEmpty() && !s.getName().getString().toLowerCase(java.util.Locale.ROOT).contains(q)
                && !net.minecraft.registry.Registries.ITEM.getId(s.getItem()).getPath().contains(q.replace(' ', '_'))) continue;
            out.add(s);
        }
        list = out;
        return out;
    }

    /**
     * Creative+: the categories along the top, a search line, the items, and the amount slider (1 by
     * default) with quick picks; a stack dragged back here is deleted.
     */
    static void creative(DrawContext c, int x, int y, int w, int h, float a, Runnable focusSearch) {
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;
        List<ItemGroup> gs = groups();
        // The categories: an icon each (every mod's own tabs too), lit when chosen; two rows at most, and
        // past that in pages, turned with the arrows at the end of the second row.
        int perRow = Math.max(4, w / 19), total = gs.size() + 1;
        boolean paged = total > perRow * 2;
        int perPage = paged ? perRow * 2 - 2 : perRow * 2;
        int pages = Math.max(1, (total + perPage - 1) / perPage);
        groupPage = MathHelper.clamp(groupPage, 0, pages - 1);
        int gx = x, gy = y, shownN = 0;
        for (int n = groupPage * perPage; n < Math.min(total, (groupPage + 1) * perPage); n++) {
            int i = n - 1;
            if (shownN == perRow) {
                gx = x;
                gy += 19;
            }
            shownN++;
            boolean sel = group == i && search.isEmpty();
            boolean on = mouseX >= gx && mouseX < gx + 17 && mouseY >= gy && mouseY < gy + 17;
            float hv = hover("g" + i, on);
            c.fill(gx, gy, gx + 17, gy + 17, Ui.alpha(sel ? 0xD9472B : 0x000000, (sel ? 0.55f : 0.3f + 0.15f * hv) * a));
            if (i < 0) Ui.text(c, tr, "ALL", gx + 2, gy + 6, 0.5f, Ui.alpha(PAPER, a));
            else {
                c.getMatrices().push();
                c.getMatrices().translate(gx + 0.5f, gy + 0.5f, 0);
                c.drawItem(gs.get(i).getIcon(), 0, 0);
                c.getMatrices().pop();
            }
            if (on && !carrying()) tip = i < 0 ? "Everything" : gs.get(i).getDisplayName().getString();
            clicks.add(new int[] {gx, gy, 17, 17, 100 + i});
            gx += 19;
        }
        if (paged) {
            // The page arrows, and where you are.
            int ay0 = y + 19, ax = x + (perRow - 2) * 19;
            for (int d = -1; d <= 1; d += 2) {
                int bx0 = ax + (d < 0 ? 0 : 19);
                boolean can = d < 0 ? groupPage > 0 : groupPage < pages - 1;
                boolean on = can && mouseX >= bx0 && mouseX < bx0 + 17 && mouseY >= ay0 && mouseY < ay0 + 17;
                float hv = hover("gp" + d, on);
                c.fill(bx0, ay0, bx0 + 17, ay0 + 17, Ui.alpha(0x000000, (0.3f + 0.2f * hv) * a));
                Ui.text(c, tr, d < 0 ? "<" : ">", bx0 + 6, ay0 + 5, 0.75f, Ui.alpha(can ? PAPER : FAINT, a));
                if (can) clicks.add(new int[] {bx0, ay0, 17, 17, d < 0 ? 2 : 3});
            }
            String pg = (groupPage + 1) + "/" + pages;
            Ui.text(c, tr, pg, x + w - Ui.width(tr, pg, 0.5f), y - 8, 0.5f, Ui.alpha(SOFT, a));
            gy = y + 19;
        }
        int sy = gy + 22;
        // The search line.
        boolean son = mouseX >= x && mouseX < x + w && mouseY >= sy && mouseY < sy + 13;
        c.fill(x, sy, x + w, sy + 13, Ui.alpha(0x000000, (searching ? 0.55f : 0.35f) * a));
        c.fill(x, sy + 12, x + w, sy + 13, Ui.alpha(searching ? VERMILION : 0xF0E9DC, (searching ? 1 : son ? 0.4f : 0.15f) * a));
        String shownQ = search.length() == 0 && !searching ? "Search items" : search + (searching && (System.currentTimeMillis() / 500) % 2 == 0 ? "_" : "");
        Ui.text(c, tr, shownQ, x + 4, sy + 3, 0.65f, Ui.alpha(search.length() == 0 && !searching ? FAINT : PAPER, a));
        clicks.add(new int[] {x, sy, w, 13, 1});
        // The amount slider (1..64) and quick picks.
        int ay = sy + 18;
        Ui.text(c, tr, "AMOUNT", x, ay + 2, 0.5f, Ui.alpha(SOFT, a));
        String n = "x" + amount;
        Ui.text(c, tr, n, x + w - Ui.width(tr, n, 0.75f), ay + 1, 0.75f, Ui.alpha(GOLD, a));
        int bx = x + 34, bw = w - 34 - 26, by = ay + 4;
        sliderArea = new int[] {bx, by - 4, bw, 10};
        c.fill(bx, by, bx + bw, by + 2, Ui.alpha(0xF0E9DC, 0.15f * a));
        float k = (amount - 1) / 63f;
        c.fill(bx, by, bx + (int) (bw * k), by + 2, Ui.alpha(VERMILION, a));
        int kx = bx + (int) (bw * k);
        boolean kon = sliderDrag || (mouseX >= kx - 4 && mouseX <= kx + 4 && mouseY >= by - 4 && mouseY <= by + 6);
        float khv = hover("knob", kon);
        c.fill(kx - 2 - (int) khv, by - 3 - (int) khv, kx + 2 + (int) khv, by + 5 + (int) khv, Ui.alpha(PAPER, a));
        int qy = ay + 12, qx = x;
        for (int q : new int[] {1, 8, 16, 32, 64}) {
            String s = String.valueOf(q);
            int qw = (int) Ui.width(tr, s, 0.6f) + 8;
            boolean qon = mouseX >= qx && mouseX < qx + qw && mouseY >= qy && mouseY < qy + 11;
            c.fill(qx, qy, qx + qw, qy + 11, Ui.alpha(amount == q ? 0xD9472B : 0xF0E9DC, (amount == q ? 0.5f : qon ? 0.14f : 0.06f) * a));
            Ui.text(c, tr, s, qx + 4, qy + 3, 0.6f, Ui.alpha(PAPER, a));
            clicks.add(new int[] {qx, qy, qw, 11, 1000 + q});
            qx += qw + 3;
        }
        // The items.
        int iy = qy + 16, cols = Math.max(1, w / 20), viewH = y + h - iy;
        List<ItemStack> its = items(gs);
        int rows = (its.size() + cols - 1) / cols;
        float max = Math.max(0, rows * 20 - viewH);
        crScrollWant = MathHelper.clamp(crScrollWant, 0, max);
        crScroll += (crScrollWant - crScroll) * Math.min(1, dt * 14);
        creativeArea = new int[] {x, iy, w, viewH};
        c.enableScissor(x, iy, x + w, iy + viewH);
        int first = Math.max(0, (int) (crScroll / 20) * cols);
        for (int i = first; i < its.size(); i++) {
            int cx = x + (i % cols) * 20, cy = (int) (iy + (i / cols) * 20 - crScroll);
            if (cy > iy + viewH) break;
            if (cy + 20 < iy) continue;
            creativeCell(c, its.get(i), cx, cy, a);
        }
        c.disableScissor();
        // (Cells scrolled out of view aren't there to click.)
        CELLS.removeIf(cl -> cl.addr == CREATIVE && (cl.y + 19 <= iy || cl.y >= iy + viewH));
        if (its.isEmpty()) Ui.text(c, tr, "Nothing matches", x, iy + 4, 0.6f, Ui.alpha(FAINT, a));
        if (held >= 0) Ui.text(c, tr, "DROP HERE TO DELETE", x + w - Ui.width(tr, "DROP HERE TO DELETE", 0.5f), qy + 3, 0.5f, Ui.alpha(VERMILION, a));
        searchFocus = focusSearch;
    }

    private static final List<int[]> clicks = new ArrayList<>();
    private static String tip;
    private static Runnable searchFocus;

    /** Before a frame that may draw Creative+. */
    static void creativeFrame() {
        clicks.clear();
        tip = null;
        sliderArea = null;
        creativeArea = null;
    }

    /** The category name under the mouse. */
    static void creativeTip(DrawContext c) {
        if (tip == null) return;
        var tr = MinecraftClient.getInstance().textRenderer;
        c.getMatrices().push();
        c.getMatrices().translate(0, 0, 400);
        c.drawTooltip(tr, net.minecraft.text.Text.literal(tip), mouseX, mouseY);
        c.getMatrices().pop();
    }

    private static void slide(double mx) {
        if (sliderArea == null) return;
        float k = MathHelper.clamp((float) (mx - sliderArea[0]) / Math.max(1, sliderArea[2]), 0, 1);
        amount = 1 + Math.round(k * 63);
    }

    /** Creative+'s own clicks (categories, search, slider, quick picks); true if taken. */
    static boolean creativePress(double mx, double my, int button) {
        if (sliderArea != null && mx >= sliderArea[0] - 4 && mx <= sliderArea[0] + sliderArea[2] + 4 && my >= sliderArea[1] && my < sliderArea[1] + sliderArea[3]) {
            sliderDrag = true;
            slide(mx);
            return true;
        }
        for (int[] r : clicks) {
            if (mx < r[0] || mx >= r[0] + r[2] || my < r[1] || my >= r[1] + r[3]) continue;
            if (r[4] == 2 || r[4] == 3) groupPage += r[4] == 2 ? -1 : 1;
            else if (r[4] == 1) {
                searching = true;
                if (searchFocus != null) searchFocus.run();
            } else if (r[4] >= 1000) amount = r[4] - 1000;
            else {
                group = r[4] - 100;
                search.setLength(0);
                searching = false;
                crScroll = crScrollWant = 0;
            }
            click(1.4f);
            return true;
        }
        if (searching) searching = false;
        return false;
    }

    static boolean creativeDrag(double mx) {
        if (!sliderDrag) return false;
        slide(mx);
        return true;
    }

    static void creativeRelease() {
        sliderDrag = false;
    }

    static boolean creativeScroll(double mx, double my, double v) {
        if (creativeArea == null || mx < creativeArea[0] || mx >= creativeArea[0] + creativeArea[2] || my < creativeArea[1] || my >= creativeArea[1] + creativeArea[3]) return false;
        crScrollWant = Math.max(0, crScrollWant - (float) v * 20);
        return true;
    }

    /** Typing into the search line (true if it took the key). */
    static boolean searchKey(int key) {
        if (!searching) return false;
        if (key == GLFW.GLFW_KEY_BACKSPACE) {
            if (search.length() > 0) search.setLength(search.length() - 1);
            crScroll = crScrollWant = 0;
        } else if (key == GLFW.GLFW_KEY_ESCAPE || key == GLFW.GLFW_KEY_ENTER) searching = false;
        return true; // (every other key is typing, not the menu's)
    }

    static boolean searchChar(char ch) {
        if (!searching || ch < 32 || search.length() >= 40) return searching;
        search.append(ch);
        crScroll = crScrollWant = 0;
        return true;
    }
}
