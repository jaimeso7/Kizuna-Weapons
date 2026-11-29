package net.pglol.katamod.mixin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.hud.PlayerListHud;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.ScoreboardObjective;
import net.pglol.katamod.client.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The player list (Tab) is Kata's (PlayerList). */
@Mixin(PlayerListHud.class)
public abstract class PlayerListMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0)
    private void kata$render(DrawContext c, int width, Scoreboard scoreboard, ScoreboardObjective objective, CallbackInfo ci) {
        PlayerList.render(c, width);
        ci.cancel();
    }

    @Inject(method = "setVisible", at = @At("HEAD"), require = 0)
    private void kata$visible(boolean visible, CallbackInfo ci) {
        if (!visible) PlayerList.closed();
    }
}
