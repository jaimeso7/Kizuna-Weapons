package net.pglol.kata;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The bow (rei). Anyone can bow (V), any time: a courtesy, seen by everyone around. What it means is up
 * to whatever is going on: an event (a bout, a story scene) can ask for one (the prompt shows) and
 * listen for who bows.
 */
public final class Courtesy {
    private Courtesy() {}

    public interface Bowed {
        void bowed(LivingEntity e);
    }

    /** Told of every bow (players and dummies). */
    public static final List<Bowed> BOWED = new ArrayList<>();
    private static final Map<Integer, Integer> LAST = new HashMap<>();
    /** How long a bow takes (ticks): one at a time. */
    public static final int BOW_TICKS = 32;

    /** Bow (a player pressing V, or a dummy told to). */
    public static void bow(LivingEntity e) {
        if (e.getServer() == null) return;
        int now = e.getServer().getTicks();
        Integer last = LAST.get(e.getId());
        if (last != null && now - last < BOW_TICKS) return;
        LAST.put(e.getId(), now);
        if (LAST.size() > 512) LAST.clear();
        Fighting.relayAround(e, KataNet.BOW, 0);
        for (Bowed b : BOWED) b.bowed(e);
    }

    /** Ask a player for a bow (the prompt shows until it's taken back), or take the ask back. */
    public static void ask(ServerPlayerEntity p, boolean on) {
        if (ServerPlayNetworking.canSend(p, KataNet.FightOf.ID)) ServerPlayNetworking.send(p, new KataNet.FightOf(p.getId(), KataNet.BOW_ASK, on ? 1 : 0));
    }
}
