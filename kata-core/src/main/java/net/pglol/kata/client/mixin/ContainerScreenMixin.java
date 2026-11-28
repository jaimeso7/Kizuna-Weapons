package net.pglol.kata.client.mixin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.Generic3x3ContainerScreen;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.HopperScreen;
import net.minecraft.client.gui.screen.ingame.ShulkerBoxScreen;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.text.Text;
import net.pglol.kata.client.ContainerLook;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Chests, barrels, ender chests, shulker boxes, dispensers, droppers and hoppers in Kata's look, laid out
 * like the storage menu: the container on the left, your storage on the right (quick slots under it; the
 * hands aren't storage), so things drag across from one to the other. Ink panels and dark cells instead
 * of Minecraft's grey box. Creative keeps Minecraft's own.
 */
@Mixin(HandledScreen.class)
public abstract class ContainerScreenMixin<T extends ScreenHandler> extends Screen {
    @Shadow protected int backgroundWidth, backgroundHeight, titleX, titleY, playerInventoryTitleX, playerInventoryTitleY, x, y;
    @Shadow @Final protected T handler;

    protected ContainerScreenMixin(Text title) {
        super(title);
    }

    private boolean kata$ours() {
        Object s = this;
        boolean kind = s instanceof GenericContainerScreen || s instanceof ShulkerBoxScreen || s instanceof Generic3x3ContainerScreen || s instanceof HopperScreen;
        return kind && net.pglol.kata.client.KitClient.kata(net.minecraft.client.MinecraftClient.getInstance().player);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void kata$layout(CallbackInfo ci) {
        if (!kata$ours()) return;
        int box = 0;
        for (Slot s : handler.slots) if (!(s.inventory instanceof PlayerInventory)) box++;
        int cols = ((Object) this) instanceof Generic3x3ContainerScreen ? 3 : box == 5 ? 5 : 9;
        int rows = Math.max(1, (box + cols - 1) / cols);
        int pad = 10, gap = 26, cell = 20, storeCols = 8;
        int leftW = cols * cell, rightW = storeCols * cell;
        int storeRows = (32 + storeCols - 1) / storeCols;
        int leftH = 18 + rows * cell, rightH = 18 + storeRows * cell + 30;
        backgroundWidth = pad * 2 + leftW + gap + rightW;
        backgroundHeight = pad * 2 + Math.max(leftH, rightH);
        x = (width - backgroundWidth) / 2;
        y = (height - backgroundHeight) / 2;
        titleX = playerInventoryTitleX = -10000; // our own headings (see ContainerLook)
        int n = 0;
        for (Slot s : handler.slots) {
            SlotAccessor a = (SlotAccessor) s;
            if (!(s.inventory instanceof PlayerInventory)) {
                a.kata$setX(pad + (n % cols) * cell + 2);
                a.kata$setY(pad + 18 + (n / cols) * cell + 2);
                n++;
            }
        }
        int sx = pad + leftW + gap, k = 0;
        for (Slot s : handler.slots) {
            if (!(s.inventory instanceof PlayerInventory)) continue;
            SlotAccessor a = (SlotAccessor) s;
            int i = s.getIndex();
            if (i == 8 || i >= 36) {
                a.kata$setX(-10000); // the hands (and armour, if any) aren't storage
                a.kata$setY(-10000);
            } else if (i < 3) {
                a.kata$setX(sx + i * (cell + 4) + 2);
                a.kata$setY(pad + 18 + storeRows * cell + 14 + 2);
            } else {
                a.kata$setX(sx + (k % storeCols) * cell + 2);
                a.kata$setY(pad + 18 + (k / storeCols) * cell + 2);
                k++;
            }
        }
        ContainerLook.layout(x, y, backgroundWidth, backgroundHeight, pad, leftW, rows * cell, sx, rightW, storeRows * cell);
    }

    @Inject(method = "renderBackground", at = @At("HEAD"), cancellable = true, require = 0)
    private void kata$look(DrawContext c, int mx, int my, float delta, CallbackInfo ci) {
        if (!kata$ours()) return;
        ContainerLook.draw(c, getTitle(), handler);
        ci.cancel();
    }
}
