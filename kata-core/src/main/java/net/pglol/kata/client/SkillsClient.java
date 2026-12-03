package net.pglol.kata.client;

import java.util.HashMap;
import java.util.Map;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.pglol.kata.KataNet;
import net.pglol.kata.api.Ability;
import net.pglol.kata.api.KataApi;
import net.pglol.kata.api.Skills;
import org.lwjgl.glfw.GLFW;

/**
 * Your powers and skills as the server keeps them (see net.pglol.kata.api.Skills): points, ranks, the four
 * ability slots and their cooldowns, the keys that use them, and the slots on the HUD.
 */
public final class SkillsClient {
    private SkillsClient() {}

    static int points, level;
    private static final Map<String, Integer> RANKS = new HashMap<>();
    static final String[] SLOTS = new String[Skills.SLOTS];
    /** When each slot is ready again (nanos) and how long its cooldown was (seconds). */
    private static final long[] READY = new long[Skills.SLOTS];
    private static final float[] COOL = new float[Skills.SLOTS];
    static final KeyBinding[] KEYS = new KeyBinding[Skills.SLOTS];

    static void register() {
        // (Not V: that's the bow; not X: the draw; not G, F or R: grab, interact, lock on.)
        int[] keys = {GLFW.GLFW_KEY_Z, GLFW.GLFW_KEY_C, GLFW.GLFW_KEY_B, GLFW.GLFW_KEY_H};
        for (int i = 0; i < Skills.SLOTS; i++)
            KEYS[i] = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.kata_core.skill_" + (i + 1), InputUtil.Type.KEYSYM, keys[i], "category.kata_core"));
    }

    static void tick(MinecraftClient mc) {
        for (int i = 0; i < Skills.SLOTS; i++)
            while (KEYS[i].wasPressed()) if (mc.currentScreen == null && SLOTS[i] != null && System.nanoTime() >= READY[i]) Fight.send(KataNet.SKILL_USE, i, 0);
    }

    /** From the server (only ever about you). */
    static void heard(int kind, int a) {
        switch (kind) {
            case KataNet.SKILL_RESET -> {
                RANKS.clear();
                java.util.Arrays.fill(SLOTS, null);
                points = level = 0;
            }
            case KataNet.SKILL_POINTS -> points = a;
            case KataNet.SKILL_LEVEL -> level = a;
            case KataNet.SKILL_RANK -> {
                Ability ab = KataApi.ability(a >> 8);
                if (ab != null) {
                    if ((a & 0xFF) == 0) RANKS.remove(ab.id());
                    else RANKS.put(ab.id(), a & 0xFF);
                }
            }
            case KataNet.SKILL_SLOT -> {
                int slot = a >> 16, i = (a & 0xFFFF) - 1;
                if (slot >= 0 && slot < Skills.SLOTS) {
                    Ability ab = KataApi.ability(i);
                    SLOTS[slot] = ab == null ? null : ab.id();
                }
            }
            case KataNet.SKILL_COOL -> {
                int slot = a >> 16, ticks = a & 0xFFFF;
                if (slot >= 0 && slot < Skills.SLOTS) {
                    COOL[slot] = ticks / 20f;
                    READY[slot] = System.nanoTime() + ticks * 50_000_000L;
                }
            }
            default -> { }
        }
    }

    public static int points() {
        return points;
    }

    public static int rank(String id) {
        return RANKS.getOrDefault(id, 0);
    }

    /** Whether what an ability needs is there (what it requires, the level). */
    static boolean ready(Ability a) {
        if (level < a.level()) return false;
        for (String req : a.requires()) {
            String rid = req;
            int need = 1, at = req.lastIndexOf('@');
            if (at > 0) {
                rid = req.substring(0, at);
                try {
                    need = Integer.parseInt(req.substring(at + 1));
                } catch (NumberFormatException ignored) {
                }
            }
            if (!rid.contains(":")) rid = a.id().substring(0, a.id().indexOf(':') + 1) + rid;
            if (rank(rid) < need) return false;
        }
        return true;
    }

    static int slotOf(String id) {
        for (int i = 0; i < Skills.SLOTS; i++) if (id.equals(SLOTS[i])) return i;
        return -1;
    }

    /** The cooldown left on a slot, 0..1. */
    static float cooling(int slot) {
        long left = READY[slot] - System.nanoTime();
        return left <= 0 || COOL[slot] <= 0 ? 0 : Math.min(1, left / 1e9f / COOL[slot]);
    }

    /** The ability slots, above the hotbar to the right (only once something's in one). */
    static void hud(DrawContext c, float td) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.options.hudHidden) return;
        boolean any = false;
        for (String s : SLOTS) any |= s != null;
        if (!any) return;
        int sw = mc.getWindow().getScaledWidth(), sh = mc.getWindow().getScaledHeight();
        int size = 18, x0 = sw / 2 + 100, y = sh - 22;
        for (int i = 0; i < Skills.SLOTS; i++) {
            int x = x0 + i * (size + 3);
            Ability a = KataApi.ability(SLOTS[i]);
            c.fill(x, y, x + size, y + size, 0xB0101114);
            if (a != null) {
                net.pglol.kata.api.SkillTree t = tree(a);
                int col = 0xFF000000 | (t == null ? 0xE0A64A : t.color());
                c.fill(x + 1, y + 1, x + size - 1, y + size - 1, Ui.alpha(col, 0.55f));
                String seal = a.seal().isEmpty() ? "?" : a.seal().substring(0, 1);
                Ui.text(c, mc.textRenderer, seal, x + size / 2f - Ui.width(mc.textRenderer, seal, 0.9f) / 2, y + 5, 0.9f, 0xFFF0E9DC);
                float cd = cooling(i);
                if (cd > 0) c.fill(x, y + (int) (size * (1 - cd)), x + size, y + size, 0xA0000000);
            }
            String key = KEYS[i].getBoundKeyLocalizedText().getString();
            if (key.length() > 2) key = key.substring(0, 2);
            Ui.text(c, mc.textRenderer, key, x + 1, y - 6, 0.5f, 0xFFA79F8E);
        }
    }

    static net.pglol.kata.api.SkillTree tree(Ability a) {
        for (var t : KataApi.trees()) if (t.id().equals(a.tree())) return t;
        return null;
    }
}
