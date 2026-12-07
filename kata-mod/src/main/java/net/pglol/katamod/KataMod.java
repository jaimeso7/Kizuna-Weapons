package net.pglol.katamod;

import net.fabricmc.api.ModInitializer;
import net.pglol.kata.KataCore;

/**
 * Kata: the Kata server's own game, on top of Kata Core. Kata Core is the body, movement and combat
 * any Kizuna game can use; this is the one server's world and look: Kizuna town (built, watched and
 * managed here, with its commands), and the Kata interface.
 */
public final class KataMod implements ModInitializer {
    public static final String ID = "kata";

    @Override
    public void onInitialize() {
        Town.register();
        BoutNet.register();
        Shop.register();
        Tournament.register();
        Arenas.register();
        Tutorial.register();
        HonorEvent.register();
        // No monsters in Kata's world: it isn't that kind of game (and it means you needn't play on
        // peaceful, where you can't be hurt). Anything hostile is gone the moment it appears; one that's
        // named or tagged "kata_keep" (placed on purpose) stays.
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents.ENTITY_LOAD.register((e, world) -> {
            if (e instanceof net.minecraft.entity.mob.Monster && !e.hasCustomName() && !e.getCommandTags().contains("kata_keep")) e.discard();
        });
        KataCore.LOG.info("Kata ready");
    }
}
