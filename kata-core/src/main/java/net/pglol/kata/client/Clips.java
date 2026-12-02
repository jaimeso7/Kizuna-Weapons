package net.pglol.kata.client;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.entity.LivingEntity;
import net.pglol.kata.Fighting;
import net.pglol.kata.api.Clip;
import net.pglol.kata.api.KataApi;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;

/**
 * Authored animations (see Clip) on bodies: a move's own clip while it's thrown, and any clip an addon
 * plays (KataApi.play on the server, KataClientApi.play here). Each bone the clip poses is turned to it
 * as one rotation, blended in and out, so it lays over the walk, the guard or a chain like any layer.
 */
public final class Clips {
    private Clips() {}

    private record Playing(Clip clip, long start) { }

    private static final Map<Integer, Playing> PLAYING = new HashMap<>();

    public static void start(int entity, String id) {
        Clip c = KataApi.clip(id);
        if (c != null) start(entity, c);
    }

    static void start(int entity, Clip c) {
        PLAYING.put(entity, new Playing(c, System.nanoTime()));
        if (PLAYING.size() > 256) PLAYING.clear();
    }

    public static void stop(int entity) {
        PLAYING.remove(entity);
    }

    /** From the server: animation number i on that body (-1: stop). */
    static void heard(int entity, int i) {
        if (i < 0) {
            stop(entity);
            return;
        }
        Clip c = KataApi.clip(i);
        if (c != null) start(entity, c);
    }

    /** Over the body: the move's own clip, then anything playing on it. */
    static void pose(LivingEntity e, Pose out) {
        Fighting.Move m = Fight.strikeOf(e);
        if (m != null) {
            Clip mc = KataApi.clip(Fighting.anim(m));
            if (mc != null) lay(mc, Fight.strikeTime(e), out);
        }
        Playing p = PLAYING.get(e.getId());
        if (p == null) return;
        float s = (System.nanoTime() - p.start()) / 1e9f;
        if (!p.clip().loop && s > p.clip().length) {
            PLAYING.remove(e.getId());
            return;
        }
        lay(p.clip(), s, out);
    }

    private static void lay(Clip c, float s, Pose out) {
        if (s < 0) return;
        float w = c.weight(s);
        if (w <= 0) return;
        for (Bone b : Bone.values()) {
            float[] a = c.at(b, s);
            if (a != null) Fluid.toward(out, b, w, a[0], a[1], a[2]);
        }
        float[] o = c.offsetAt(s);
        if (o != null) for (int i = 0; i < 3; i++) out.offset[i] += (o[i] - out.offset[i]) * w;
    }
}
