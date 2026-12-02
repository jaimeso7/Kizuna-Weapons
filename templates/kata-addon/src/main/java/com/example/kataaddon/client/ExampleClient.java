package com.example.kataaddon.client;

import net.minecraft.item.Items;
import net.pglol.kata.api.client.KataClientAddon;
import net.pglol.kata.api.client.KataClientApi;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;

/** The client: a pose layer over every body (players and bots). */
public final class ExampleClient implements KataClientAddon {
    @Override
    public void initClient() {
        // Holding a blaze rod: carried low and back like a short staff, the elbow soft. Only the right arm
        // is touched; everything else (walking, guarding, hanging off a chain) carries on, and the body's
        // weight and smoothing still apply on top.
        KataClientApi.layer((body, td, out) -> {
            if (!body.getMainHandStack().isOf(Items.BLAZE_ROD)) return;
            if (KataClientApi.strikeOf(body) != null) return; // a strike has the arm
            KataClientApi.toward(out, Bone.RIGHT_ARM, 0.8f, 20, 0, 12);
            KataClientApi.toward(out, Bone.RIGHT_FOREARM, 0.8f, 35, 0, 0);
        });
    }

    /** Knock a body back on its own weight (a power's blast, say): the chest thrown back, the head after it. */
    static void blast(int entity) {
        KataClientApi.knock(entity, Bone.CHEST, Pose.PITCH, -18);
        KataClientApi.shove(entity, 0, 0, 2.5f);
    }
}
