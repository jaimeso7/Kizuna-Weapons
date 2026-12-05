package net.pglol.kata;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleFactory;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleRegistry;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
import net.minecraft.world.GameRules;

/** A fighter's health: more than vanilla's 20 so a good fight lasts a minute or two.
 *  /gamerule kataHealth <n> sets it (60 by default; 20 is vanilla). */
public final class Vitality {
    private Vitality() {}

    private static final Identifier ID = Identifier.of(KataCore.ID, "vitality");

    public static final GameRules.Key<GameRules.IntRule> HEALTH =
        GameRuleRegistry.register("kataHealth", GameRules.Category.PLAYER, GameRuleFactory.createIntRule(60, 1, 1024));

    public static void register() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTicks() % 20 != 0) return;
            int hp = server.getGameRules().getInt(HEALTH);
            for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) apply(p, hp);
        });
        net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents.AFTER_RESPAWN.register((old, p, alive) -> {
            apply(p, p.getServer().getGameRules().getInt(HEALTH));
            if (!alive) p.setHealth(p.getMaxHealth()); // back with a full body
        });
    }

    static void apply(ServerPlayerEntity p, int hp) {
        var inst = p.getAttributeInstance(EntityAttributes.GENERIC_MAX_HEALTH);
        if (inst == null) return;
        double extra = hp - 20;
        var had = inst.getModifier(ID);
        if (had != null && had.value() == extra) return;
        float frac = p.getHealth() / Math.max(1, p.getMaxHealth());
        inst.removeModifier(ID);
        if (extra != 0) inst.addPersistentModifier(new EntityAttributeModifier(ID, extra, EntityAttributeModifier.Operation.ADD_VALUE));
        // Same share of health as before the change (a fresh player starts full).
        if (!p.isDead()) p.setHealth(Math.max(1, frac * p.getMaxHealth()));
    }
}
