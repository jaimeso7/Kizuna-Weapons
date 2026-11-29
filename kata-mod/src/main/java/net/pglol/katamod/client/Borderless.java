package net.pglol.katamod.client;

import net.minecraft.client.MinecraftClient;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWVidMode;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Kata starts borderless windowed: a window without a frame, the size of the screen it's on (alt-tab
 * friendly, unlike true fullscreen). Once, at start. F11 still switches to Minecraft's own fullscreen;
 * "windowed" in config/kata/window.txt leaves the window as it is.
 */
public final class Borderless {
    private Borderless() {}

    private static boolean done;

    static void apply(MinecraftClient mc) {
        if (done || mc.getWindow() == null) return;
        done = true;
        try {
            Path f = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("kata").resolve("window.txt");
            if (Files.exists(f) && Files.readString(f).trim().equalsIgnoreCase("windowed")) return;
            if (MinecraftClient.IS_SYSTEM_MAC || mc.getWindow().isFullscreen()) return;
            long win = mc.getWindow().getHandle();
            // The monitor the window is mostly on (else the main one).
            long mon = GLFW.glfwGetPrimaryMonitor();
            int[] wx = new int[1], wy = new int[1], ww = new int[1], wh = new int[1];
            GLFW.glfwGetWindowPos(win, wx, wy);
            GLFW.glfwGetWindowSize(win, ww, wh);
            var mons = GLFW.glfwGetMonitors();
            if (mons != null) {
                int best = -1;
                for (int i = 0; i < mons.limit(); i++) {
                    long m = mons.get(i);
                    GLFWVidMode v = GLFW.glfwGetVideoMode(m);
                    if (v == null) continue;
                    int[] mx = new int[1], my = new int[1];
                    GLFW.glfwGetMonitorPos(m, mx, my);
                    int ox = Math.max(0, Math.min(wx[0] + ww[0], mx[0] + v.width()) - Math.max(wx[0], mx[0]));
                    int oy = Math.max(0, Math.min(wy[0] + wh[0], my[0] + v.height()) - Math.max(wy[0], my[0]));
                    if (ox * oy > best) {
                        best = ox * oy;
                        mon = m;
                    }
                }
            }
            GLFWVidMode mode = GLFW.glfwGetVideoMode(mon);
            if (mode == null) return;
            int[] mx = new int[1], my = new int[1];
            GLFW.glfwGetMonitorPos(mon, mx, my);
            GLFW.glfwSetWindowAttrib(win, GLFW.GLFW_DECORATED, GLFW.GLFW_FALSE);
            GLFW.glfwSetWindowPos(win, mx[0], my[0]);
            GLFW.glfwSetWindowSize(win, mode.width(), mode.height());
        } catch (Throwable e) {
            System.err.println("[kata] borderless window: " + e);
        }
    }
}
