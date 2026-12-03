package net.pglol.kata.client;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.sound.BlockSoundGroup;
import net.minecraft.sound.SoundCategory;
import net.minecraft.util.math.BlockPos;

/**
 * Your footsteps, on your feet: played as each foot comes down in the stride as it's drawn (see
 * Animator), louder and a touch lower running, instead of Minecraft's own count of distance walked
 * (which never lines up with a stride of a different length).
 */
public final class Footsteps {
    private Footsteps() {}

    /** Minecraft's own steps are taken out for you (these replace them). */
    public static boolean own(PlayerEntity p) {
        return p == MinecraftClient.getInstance().player && !p.hasVehicle() && !p.isTouchingWater() && !p.isClimbing();
    }

    static void step(PlayerEntity p, float weight, float run) {
        if (!own(p) || p.isSneaking() && run < 0.1f) return;
        BlockPos at = BlockPos.ofFloored(p.getX(), p.getY() - 0.2, p.getZ());
        BlockState st = p.getWorld().getBlockState(at);
        if (st.isAir()) return;
        BlockSoundGroup g = st.getSoundGroup();
        float vol = g.getVolume() * (0.13f + 0.12f * run) * Math.min(1, weight);
        float pitch = g.getPitch() * (0.95f - 0.06f * run + p.getRandom().nextFloat() * 0.1f);
        p.getWorld().playSound(p.getX(), p.getY(), p.getZ(), g.getStepSound(), SoundCategory.PLAYERS, vol, pitch, false);
    }
}
