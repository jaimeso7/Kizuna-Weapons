package net.pglol.kata.client.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.Generic3x3ContainerScreen;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.HopperScreen;
import net.minecraft.client.gui.screen.ingame.ShulkerBoxScreen;
import net.pglol.kata.client.KitClient;
import net.pglol.kata.client.StashScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Chests, barrels, ender chests, shulker boxes, dispensers, droppers and hoppers open in Kata's own
 * container screen (StashScreen) for anyone playing with the kit; Minecraft's screen handler stays open
 * under it (the server's container). Building in creative with Minecraft's controls keeps Minecraft's
 * screens.
 */
@Mixin(MinecraftClient.class)
public abstract class ContainerScreenMixin {
    @ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true)
    private Screen kata$stash(Screen screen) {
        if (!(screen instanceof HandledScreen<?> hs)) return screen;
        boolean kind = screen instanceof GenericContainerScreen || screen instanceof ShulkerBoxScreen || screen instanceof Generic3x3ContainerScreen || screen instanceof HopperScreen;
        if (!kind || !KitClient.kata(((MinecraftClient) (Object) this).player)) return screen;
        int cols = screen instanceof Generic3x3ContainerScreen ? 3 : screen instanceof HopperScreen ? 5 : 9;
        return new StashScreen(hs.getScreenHandler(), screen.getTitle(), cols);
    }
}
