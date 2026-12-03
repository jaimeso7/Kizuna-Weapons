package net.pglol.kata.client;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.GameMenuScreen;

/**
 * Replay Mod, from our own menus. It puts its buttons on Minecraft's title screen and pause menu,
 * which our menus replace, so these open what it needs: its replay viewer (from the title screen) and
 * Minecraft's pause menu with its recording buttons on it (start, pause, stop).
 */
public final class Replays {
    private Replays() {}

    public static boolean present() {
        return FabricLoader.getInstance().isModLoaded("replaymod");
    }

    /** Replay Mod's viewer: saved replays, to watch, edit and render. */
    public static void openViewer() {
        try {
            Class<?> rr = Class.forName("com.replaymod.replay.ReplayModReplay");
            Object mod = rr.getField("instance").get(null);
            Class<?> viewer = Class.forName("com.replaymod.replay.gui.screen.GuiReplayViewer");
            Object screen = viewer.getConstructor(rr).newInstance(mod);
            viewer.getMethod("display").invoke(screen);
        } catch (Throwable t) {
            net.pglol.kata.KataCore.LOG.warn("Couldn't open Replay Mod's viewer", t);
        }
    }

    /** In game: Minecraft's own pause menu, where Replay Mod has its recording buttons. */
    public static void recordingMenu() {
        // (A subclass: nothing that replaces the pause menu with our own catches it.)
        MinecraftClient.getInstance().setScreen(new GameMenuScreen(true) { });
    }
}
