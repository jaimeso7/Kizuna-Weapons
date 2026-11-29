package net.pglol.katamod;

import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.pglol.kata.Courtesy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A moment that asks for courtesy (a bout's start, a story scene): everyone in it is asked to bow (the
 * prompt shows), and if they all do, honour is shown: each of them glows briefly and gains honour (a mark
 * of character, no advantage). Tagged by what it's for. The bow itself is Kata Core's (anyone can bow
 * any time); asking for it and what it's worth are the server's.
 */
public final class HonorEvent {
    public final String tag;
    final List<LivingEntity> who;
    final Set<LivingEntity> bowed = new HashSet<>();
    private final Runnable onHonour;
    private boolean closed;

    private static final List<HonorEvent> OPEN = new ArrayList<>();

    private HonorEvent(String tag, List<LivingEntity> who, Runnable onHonour) {
        this.tag = tag;
        this.who = who;
        this.onHonour = onHonour;
    }

    static void register() {
        Courtesy.BOWED.add(e -> {
            for (HonorEvent ev : new ArrayList<>(OPEN)) ev.heard(e);
        });
    }

    /** Ask these for a bow; onHonour runs if they all give it (before the event is closed). */
    public static HonorEvent open(String tag, Runnable onHonour, LivingEntity... who) {
        HonorEvent ev = new HonorEvent(tag, new ArrayList<>(List.of(who)), onHonour);
        for (LivingEntity e : who) if (e instanceof ServerPlayerEntity p) Courtesy.ask(p, true);
        OPEN.add(ev);
        return ev;
    }

    public boolean bowed(LivingEntity e) {
        return bowed.contains(e);
    }

    public boolean honoured() {
        return closed && bowed.size() >= who.size();
    }

    private void heard(LivingEntity e) {
        if (closed || !who.contains(e) || !bowed.add(e)) return;
        if (e instanceof ServerPlayerEntity p) Courtesy.ask(p, false);
        if (bowed.size() < who.size()) return;
        // All of them: honour shown.
        for (LivingEntity l : who) {
            l.addStatusEffect(new StatusEffectInstance(StatusEffects.GLOWING, 50, 0, false, false));
            if (l instanceof ServerPlayerEntity sp) Shop.honor(sp, 1);
        }
        LivingEntity a = who.get(0);
        a.getWorld().playSound(null, a.getX(), a.getY(), a.getZ(), SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME, SoundCategory.PLAYERS, 1.0f, 0.9f);
        closed = true;
        OPEN.remove(this);
        if (onHonour != null) onHonour.run();
    }

    /** Over (the moment's passed): the prompts go. */
    public void close() {
        if (closed) return;
        closed = true;
        OPEN.remove(this);
        for (LivingEntity e : who) if (e instanceof ServerPlayerEntity p) Courtesy.ask(p, false);
    }
}
