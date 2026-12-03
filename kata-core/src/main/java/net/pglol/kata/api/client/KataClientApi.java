package net.pglol.kata.api.client;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.entity.LivingEntity;
import net.pglol.kata.client.Clips;
import net.pglol.kata.client.Fight;
import net.pglol.kata.client.Fluid;
import net.pglol.kata.client.Physique;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;

/**
 * Kata Core's body, open to addons on the client. See net.pglol.kata.api.KataApi for the data side.
 */
public final class KataClientApi {
    private KataClientApi() {}

    private static final List<PoseLayer> LAYERS = new ArrayList<>();

    /** Add a pose layer (see {@link PoseLayer}). */
    public static void layer(PoseLayer l) {
        LAYERS.add(l);
    }

    /** Kata Core runs the layers (players and bots alike). */
    public static void runLayers(LivingEntity e, float td, Pose out) {
        for (PoseLayer l : LAYERS) {
            try {
                l.pose(e, td, out);
            } catch (Throwable t) {
                // One addon's bad frame never takes the body down with it.
            }
        }
    }

    /** Play an animation on a body, here only (for something only this player sees). Server: KataApi.play. */
    public static void play(LivingEntity e, String clip) {
        Clips.start(e.getId(), clip);
    }

    public static void stop(LivingEntity e) {
        Clips.stop(e.getId());
    }

    /** A bone part way (w, 0..1) to a shape, as one rotation, the short way round. */
    public static void toward(Pose out, Bone b, float w, float pitch, float yaw, float roll) {
        Fluid.toward(out, b, w, pitch, yaw, roll);
    }

    /**
     * Knock a part of a body: it swings off its pose by about this much (degrees) and comes back on its own
     * spring, the parts hanging off it following. For a power's blast, a weapon's weight, a recoil.
     */
    public static void knock(int entity, Bone b, int axis, float degrees) {
        Physique.knock(entity, b, axis, degrees);
    }

    /** The whole body shoved (model pixels: x left, y down, z back) and coming back. */
    public static void shove(int entity, float x, float y, float z) {
        Physique.shove(entity, x, y, z);
    }

    /** Your own rank in an ability (0: not learned), as the server last said. */
    public static int myRank(String abilityId) {
        return net.pglol.kata.client.SkillsClient.rank(abilityId);
    }

    /** Your skill points and level, as the server last said. */
    public static int myPoints() {
        return net.pglol.kata.client.SkillsClient.points();
    }

    /** The strike a body is throwing now, or null. */
    public static net.pglol.kata.Fighting.Move strikeOf(LivingEntity e) {
        return Fight.strikeOf(e);
    }

    /** Seconds into the strike a body is throwing now, or -1. */
    public static float strikeTime(LivingEntity e) {
        return Fight.strikeTime(e);
    }
}
