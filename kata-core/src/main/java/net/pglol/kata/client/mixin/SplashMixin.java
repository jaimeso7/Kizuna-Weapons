package net.pglol.kata.client.mixin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.SplashOverlay;
import net.minecraft.util.Util;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.client.KataBrand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * The loading screen: Minecraft's own runs as ever (it loads, it fades), and Kata's is drawn over it with
 * the same progress and the same fade. Its state is read by type (no names to break between versions).
 */
@Mixin(SplashOverlay.class)
public abstract class SplashMixin {
    private static Field kata$progress, kata$reloading;
    private static Field[] kata$times;
    private static boolean kata$looked;

    private static void kata$look() {
        if (kata$looked) return;
        kata$looked = true;
        java.util.List<Field> longs = new java.util.ArrayList<>();
        for (Field f : SplashOverlay.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            if (f.getType() == float.class && kata$progress == null) kata$progress = f;
            else if (f.getType() == boolean.class && kata$reloading == null) kata$reloading = f;
            else if (f.getType() == long.class) longs.add(f);
        }
        if (longs.size() >= 2) kata$times = new Field[] {longs.get(0), longs.get(1)};
    }

    @Inject(method = "render", at = @At("TAIL"), require = 0)
    private void kata$draw(DrawContext c, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        try {
            kata$look();
            float progress = kata$progress != null ? kata$progress.getFloat(this) : 0;
            boolean reloading = kata$reloading != null && kata$reloading.getBoolean(this);
            long complete = kata$times != null ? kata$times[0].getLong(this) : -1, start = kata$times != null ? kata$times[1].getLong(this) : -1;
            long now = Util.getMeasuringTimeMs();
            float f = complete > -1 ? (now - complete) / 1000f : -1, g = start > -1 ? (now - start) / 500f : -1;
            float a = f >= 1 ? 1 - MathHelper.clamp(f - 1, 0, 1) : reloading ? MathHelper.clamp(g, 0, 1) : 1;
            KataBrand.splash(c, a, f >= 0 ? 1 : progress);
        } catch (Throwable ignored) {
        }
    }
}
