package com.example.raijin.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.api.client.KataClientAddon;
import net.pglol.kata.api.client.KataClientApi;
import net.pglol.kata.rig.Bone;

/**
 * Raijin on the client. The abilities' own animations come from resources/kata/animations (played by
 * Kata Core when they're used); this adds what's always there: a body that carries the charge.
 */
public final class RaijinClient implements KataClientAddon {
    @Override
    public void initClient() {
        // A pose layer, every frame, for every body (you and everyone you see). Here, only your own
        // (you know your ranks): with Static skin learned, the fingers of the lead hand stay a little
        // open, the forearm turned out, and now and then a spark jumps between them. Everything else
        // the body is doing carries on underneath (walking, guarding, hanging off a chain), and Kata
        // Core's weight and smoothing apply on top.
        KataClientApi.layer((body, td, out) -> {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (body != mc.player) return;
            int r = KataClientApi.myRank("raijin:static_skin");
            if (r <= 0 || KataClientApi.strikeOf(body) != null) return;
            float t = (body.age + td) / 20f;
            KataClientApi.toward(out, Bone.RIGHT_FOREARM, 0.25f, out.get(Bone.RIGHT_FOREARM, 0) + 8 + 3 * MathHelper.sin(t * 7), 0, 0);
            if (body.getRandom().nextFloat() < 0.02f * r && mc.world != null) {
                double yaw = Math.toRadians(body.bodyYaw);
                double hx = body.getX() - Math.cos(yaw) * 0.4, hz = body.getZ() - Math.sin(yaw) * 0.4;
                mc.world.addParticle(ParticleTypes.ELECTRIC_SPARK, hx, body.getY() + 0.8, hz, 0, 0.02, 0);
            }
        });
    }
}
