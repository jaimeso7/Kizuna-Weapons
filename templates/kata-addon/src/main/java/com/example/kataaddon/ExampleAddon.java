package com.example.kataaddon;

import net.minecraft.util.math.Vec3d;
import net.pglol.kata.api.KataAddon;
import net.pglol.kata.api.KataApi;

/**
 * Both sides. Styles, animations, skill trees and the module load from resources/kata/ on their own;
 * here is what they do.
 */
public final class ExampleAddon implements KataAddon {
    @Override
    public void init() {
        // Every strike that lands, on the server: the rising flame sets them alight.
        KataApi.onLanded((by, target, move, part, power, down) -> {
            if (move.id().equals("ember:rising_flame")) target.setOnFireFor(2);
        });
        // An active ability, used with its slot's key (the server checks the cooldown and that it's learned).
        KataApi.onUse("example_addon:ember", (player, rank) -> {
            var look = player.getRotationVec(1);
            var box = player.getBoundingBox().stretch(look.multiply(4)).expand(0.5);
            for (var e : player.getWorld().getOtherEntities(player, box)) if (e instanceof net.minecraft.entity.LivingEntity l) l.setOnFireFor(1 + rank);
            return true; // used: its cooldown starts
        });
        KataApi.onUse("example_addon:flare_step", (player, rank) -> {
            Vec3d look = player.getRotationVec(1).multiply(1, 0, 1).normalize();
            player.addVelocity(look.x * 1.1, 0.25, look.z * 1.1);
            player.velocityModified = true;
            return true;
        });
        // Passives are just ranks you check where they apply.
        //   int r = KataApi.rank(player, "example_addon:hot_blood");
        // Your progression: points and levels, from whatever you like (kills, quests, time trained).
        //   KataApi.givePoints(player, 1);  KataApi.setLevel(player, 5);
        // Abilities learned out in the world ("learn": "granted"): a teacher, a scroll, a quest.
        //   KataApi.grant(player, "example_addon:phoenix", 1);
        // A combat mod's styles set to "granted": teach them the same way.
        //   KataApi.teach(player, "ember");
    }
}
