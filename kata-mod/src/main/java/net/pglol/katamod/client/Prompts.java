package net.pglol.katamod.client;

import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.pglol.kata.client.KataBrand;
import net.pglol.kata.client.PixelFont;
import net.pglol.kata.client.Ui;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

/**
 * A friend request or a party invite: a small box at the top right, over the game and over any menu,
 * with its two buttons (Accept, Decline). Playing, Y and N answer it; in a menu, click. One at a time.
 */
public final class Prompts {
    private Prompts() {}

    record Prompt(boolean party, String name, long at) { }

    private static final Deque<Prompt> QUEUE = new ArrayDeque<>();
    private static final Set<String> ANSWERED = new HashSet<>();
    private static KeyBinding yes, no;
    private static int[] bAccept, bDecline;
    private static long shownAt;

    static void init() {
        yes = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.kata.accept", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_Y, "category.kata"));
        no = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.kata.decline", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_N, "category.kata"));
        ScreenEvents.AFTER_INIT.register((client, screen, w, h) -> {
            ScreenEvents.afterRender(screen).register((s, c, mx, my, td) -> render(c, mx, my, true));
            ScreenMouseEvents.allowMouseClick(screen).register((s, mx, my, button) -> !click(mx, my));
        });
    }

    /** A new request or invite (from the launcher's word, see SocialPanel). */
    static void ask(boolean party, String name) {
        String k = (party ? "p:" : "f:") + name.toLowerCase();
        if (ANSWERED.contains(k)) return;
        for (Prompt p : QUEUE) if (p.party == party && p.name.equalsIgnoreCase(name)) return;
        QUEUE.add(new Prompt(party, name, System.nanoTime()));
        if (QUEUE.size() == 1) shownAt = System.nanoTime();
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null) mc.player.playSound(net.minecraft.sound.SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME, 0.8f, 1.3f);
    }

    /** It's gone on its own (accepted elsewhere, the invite ran out). */
    static void drop(boolean party, String name) {
        QUEUE.removeIf(p -> p.party == party && p.name.equalsIgnoreCase(name));
    }

    private static void answer(boolean accept) {
        Prompt p = QUEUE.poll();
        if (p == null) return;
        shownAt = System.nanoTime();
        ANSWERED.add((p.party ? "p:" : "f:") + p.name.toLowerCase());
        if (p.party) SocialPanel.act(accept ? "accept" : "decline", "from", p.name);
        else if (accept) SocialPanel.act("add", "name", p.name);
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null) mc.player.playSound(net.minecraft.sound.SoundEvents.UI_BUTTON_CLICK.value(), 0.5f, accept ? 1.3f : 0.9f);
    }

    static void tick(MinecraftClient mc) {
        // A friend request waits until answered; a party invite runs out after two minutes.
        QUEUE.removeIf(p -> p.party && (System.nanoTime() - p.at) / 1e9f > 120);
        while (yes.wasPressed()) if (mc.currentScreen == null) answer(true);
        while (no.wasPressed()) if (mc.currentScreen == null) answer(false);
    }

    static void hud(DrawContext c) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.currentScreen != null || mc.options.hudHidden) return;
        render(c, -1, -1, false);
    }

    private static void render(DrawContext c, int mx, int my, boolean menu) {
        Prompt p = QUEUE.peek();
        bAccept = bDecline = null;
        if (p == null) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        var tr = mc.textRenderer;
        float in = Math.min(1, (System.nanoTime() - shownAt) / 1e9f / 0.25f);
        in = 1 - (1 - in) * (1 - in) * (1 - in);
        int w = 196, h = 48, x = c.getScaledWindowWidth() - w - 10 + (int) (24 * (1 - in)), y = 34;
        float a = in;
        c.getMatrices().push();
        c.getMatrices().translate(0, 0, 400); // over everything else on the screen
        c.fill(x, y, x + w, y + h, Ui.alpha(0x0F1012, 0.94f * a));
        c.fill(x, y, x + 2, y + h, Ui.alpha(0xC8342B, a));
        c.fill(x + 2, y, x + w, y + 1, Ui.alpha(0xE0A64A, 0.5f * a));
        KataBrand.emblem(c, x + 13, y + 13, 12, 0, Ui.alpha(0xE0A64A, a));
        PixelFont.draw(c, p.party ? "PARTY INVITE" : "FRIEND REQUEST", x + 24, y + 6, 1, 1.5f, Ui.alpha(0xE0A64A, a));
        Ui.text(c, tr, p.name, x + 24, y + 14, 0.85f, Ui.alpha(0xF2ECE0, a));
        int bw = (w - 30) / 2, by = y + h - 17;
        bAccept = new int[] {x + 10, by, bw, 12};
        bDecline = new int[] {x + 20 + bw, by, bw, 12};
        button(c, bAccept, menu ? "ACCEPT" : "ACCEPT  Y", true, mx, my, a);
        button(c, bDecline, menu ? "DECLINE" : "DECLINE  N", false, mx, my, a);
        if (QUEUE.size() > 1) {
            String more = "+" + (QUEUE.size() - 1);
            PixelFont.draw(c, more, x + w - 8 - PixelFont.width(more, 1, 1.5f), y + 6, 1, 1.5f, Ui.alpha(0x8E887C, a));
        }
        c.getMatrices().pop();
    }

    private static void button(DrawContext c, int[] b, String label, boolean primary, int mx, int my, float a) {
        boolean over = mx >= b[0] && mx < b[0] + b[2] && my >= b[1] && my < b[1] + b[3];
        c.fill(b[0], b[1], b[0] + b[2], b[1] + b[3], Ui.alpha(primary ? 0xC8342B : 0x2A2723, (over ? 1f : 0.8f) * a));
        if (over) c.fill(b[0], b[1] + b[3] - 1, b[0] + b[2], b[1] + b[3], Ui.alpha(0xE0A64A, a));
        PixelFont.centered(c, label, b[0] + b[2] / 2f, b[1] + 3, 1, 1.4f, Ui.alpha(0xF2ECE0, a));
    }

    /** A click in a menu: on the box's buttons, it's theirs (and goes no further). */
    private static boolean click(double mx, double my) {
        if (QUEUE.isEmpty()) return false;
        if (bAccept != null && in(bAccept, mx, my)) {
            answer(true);
            return true;
        }
        if (bDecline != null && in(bDecline, mx, my)) {
            answer(false);
            return true;
        }
        return false;
    }

    private static boolean in(int[] b, double mx, double my) {
        return mx >= b[0] && mx < b[0] + b[2] && my >= b[1] && my < b[1] + b[3];
    }
}
