package net.pglol.kata.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.pglol.kata.rig.Bone;

/**
 * An authored animation: keyframes per bone, played over the body for a while (a cast, a draw, a
 * weapon's swing, a taunt). Each bone it names is its own track, so a clip that only moves the right
 * arm leaves the rest of the body to whatever else is posing it (walking, guarding, hanging off a chain).
 *
 * Angles are degrees, pitch/yaw/roll, the same as the pose editor and the frames in kata_core/frames:
 * the rig's own angles on top of standing straight. The body's shift (offset) is model pixels.
 *
 * From JSON ({@code kata/animations/<name>.json} in any mod; its id is {@code <modid>:<name>}):
 * <pre>
 * {
 *   "length": 0.8,            seconds
 *   "loop": false,
 *   "blend_in": 0.08,         seconds to come in over whatever the body was doing (default 0.08)
 *   "blend_out": 0.15,        and to hand back at the end (default 0.15; not for a loop)
 *   "ease": "smooth",         between keys: "smooth" (default) or "linear"
 *   "keys": [
 *     {"t": 0.0,  "right_arm": [-30, 0, 10], "right_forearm": [40, 0, 0]},
 *     {"t": 0.3,  "right_arm": [-95, 0, 0],  "right_forearm": [5, 0, 0], "offset": [0, 0, -1]},
 *     {"t": 0.8,  "right_arm": [-20, 0, 8]}
 *   ]
 * }
 * </pre>
 * Bone names: head, chest, right_arm, right_forearm, left_arm, left_forearm, right_leg, right_shin,
 * left_leg, left_shin, root.
 */
public final class Clip {
    public final String id;
    public final float length, blendIn, blendOut;
    public final boolean loop, linear;
    /** Per bone: rows of {t, pitch, yaw, roll}, in time order. */
    private final Map<Bone, float[][]> tracks;
    /** Rows of {t, x, y, z}, or null. */
    private final float[][] offset;

    public Clip(String id, float length, boolean loop, float blendIn, float blendOut, boolean linear, Map<Bone, float[][]> tracks, float[][] offset) {
        this.id = id;
        this.length = Math.max(0.01f, length);
        this.loop = loop;
        this.blendIn = Math.max(0, blendIn);
        this.blendOut = Math.max(0, blendOut);
        this.linear = linear;
        this.tracks = tracks;
        this.offset = offset;
    }

    public static Clip parse(String id, JsonObject o) {
        float length = o.has("length") ? o.get("length").getAsFloat() : 1;
        Map<Bone, List<float[]>> rows = new EnumMap<>(Bone.class);
        List<float[]> off = new ArrayList<>();
        for (JsonElement e : o.getAsJsonArray("keys")) {
            JsonObject k = e.getAsJsonObject();
            float t = k.has("t") ? k.get("t").getAsFloat() : 0;
            for (Bone b : Bone.values()) {
                String key = b.name().toLowerCase(Locale.ROOT);
                if (!k.has(key)) continue;
                var a = k.getAsJsonArray(key);
                rows.computeIfAbsent(b, x -> new ArrayList<>()).add(new float[] {t, a.get(0).getAsFloat(), a.size() > 1 ? a.get(1).getAsFloat() : 0, a.size() > 2 ? a.get(2).getAsFloat() : 0});
            }
            if (k.has("offset")) {
                var a = k.getAsJsonArray("offset");
                off.add(new float[] {t, a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat()});
            }
        }
        Map<Bone, float[][]> tracks = new EnumMap<>(Bone.class);
        for (var en : rows.entrySet()) {
            en.getValue().sort((x, y) -> Float.compare(x[0], y[0]));
            tracks.put(en.getKey(), en.getValue().toArray(new float[0][]));
        }
        off.sort((x, y) -> Float.compare(x[0], y[0]));
        return new Clip(id, length, o.has("loop") && o.get("loop").getAsBoolean(),
            o.has("blend_in") ? o.get("blend_in").getAsFloat() : 0.08f, o.has("blend_out") ? o.get("blend_out").getAsFloat() : 0.15f,
            o.has("ease") && "linear".equals(o.get("ease").getAsString()), tracks, off.isEmpty() ? null : off.toArray(new float[0][]));
    }

    /** Whether the clip poses this bone. */
    public boolean poses(Bone b) {
        return tracks.containsKey(b);
    }

    public boolean shifts() {
        return offset != null;
    }

    /** Where in the clip time s falls (wrapped for a loop, held at the end otherwise). */
    public float local(float s) {
        return loop ? ((s % length) + length) % length : Math.min(s, length);
    }

    /** How much of it shows at time s: blended in at the start, out at the end. */
    public float weight(float s) {
        if (s < 0 || (!loop && s > length)) return 0;
        float w = blendIn <= 0 ? 1 : Math.min(1, s / blendIn);
        if (!loop && blendOut > 0) w = Math.min(w, (length - s) / blendOut);
        w = Math.max(0, Math.min(1, w));
        return w * w * (3 - 2 * w);
    }

    /** The bone's {pitch, yaw, roll} at time s, or null if the clip doesn't pose it. */
    public float[] at(Bone b, float s) {
        float[][] tr = tracks.get(b);
        return tr == null ? null : sample(tr, local(s));
    }

    /** The body's shift {x, y, z} at time s, or null. */
    public float[] offsetAt(float s) {
        return offset == null ? null : sample(offset, local(s));
    }

    private float[] sample(float[][] tr, float s) {
        if (s <= tr[0][0]) return new float[] {tr[0][1], tr[0][2], tr[0][3]};
        for (int i = 1; i < tr.length; i++) {
            if (s <= tr[i][0]) {
                float[] a = tr[i - 1], b = tr[i];
                float f = b[0] - a[0] < 1e-5f ? 1 : (s - a[0]) / (b[0] - a[0]);
                if (!linear) f = f * f * (3 - 2 * f);
                return new float[] {a[1] + (b[1] - a[1]) * f, a[2] + (b[2] - a[2]) * f, a[3] + (b[3] - a[3]) * f};
            }
        }
        float[] l = tr[tr.length - 1];
        return new float[] {l[1], l[2], l[3]};
    }
}
