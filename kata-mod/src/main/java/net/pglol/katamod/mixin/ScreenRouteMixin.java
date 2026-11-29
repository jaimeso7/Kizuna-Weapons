package net.pglol.katamod.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.DisconnectedScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.MultiplayerScreen;
import net.minecraft.client.gui.screen.world.SelectWorldScreen;
import net.pglol.katamod.client.KataBoot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Kata is played on its server: Minecraft's title screen, server list and world list never show. The
 * first time it's the dojo intro (straight on to the server); after leaving, or if the server couldn't
 * be reached (with why), Kata's own menu.
 */
@Mixin(MinecraftClient.class)
public abstract class ScreenRouteMixin {
    @ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true, require = 0)
    private Screen kata$route(Screen screen) {
        if (screen instanceof TitleScreen || screen instanceof MultiplayerScreen || screen instanceof SelectWorldScreen) return KataBoot.title(null);
        if (screen instanceof DisconnectedScreen d) return KataBoot.title(why(d));
        return screen;
    }

    /** Why the connection ended (read by type: the screen's disconnection info), else its title. */
    private static String why(DisconnectedScreen d) {
        try {
            for (java.lang.reflect.Field f : DisconnectedScreen.class.getDeclaredFields()) {
                f.setAccessible(true);
                Object v = f.get(d);
                if (v instanceof net.minecraft.network.DisconnectionInfo info) return info.reason().getString();
            }
        } catch (Throwable ignored) {
        }
        return d.getTitle().getString();
    }
}
