package net.pglol.kata.api;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.entity.LivingEntity;
import net.pglol.kata.Fighting;
import net.pglol.kata.KataCore;
import net.pglol.kata.KataNet;

/**
 * The way in for mods built on Kata Core: weapon mods, power mods, more fighting styles, a whole anime
 * fighting game on top. Everything the core does with the body is open to them:
 *
 *  - Fighting styles and their moves: JSON in the addon's jar, {@code kata/styles/index.json} listing
 *    {@code kata/styles/<name>.json} files, the same format as Kata Core's own (kata_core/styles/). They
 *    join the combat deck like the core's own styles.
 *  - Animations: {@code kata/animations/<name>.json} (see {@link Clip}), played by id
 *    ({@code <modid>:<name>}) with {@link #play}, or given to a move with {@code "anim": "<id>"} in its
 *    JSON so the move looks like the clip while hitting like its path.
 *  - The module itself, for the menu's Arts tab: {@code kata/module.json} (see {@link KataModule}).
 *  - Code: an entrypoint {@code "kata"} ({@link KataAddon}) on both sides, {@code "kata_client"}
 *    (net.pglol.kata.api.client.KataClientAddon) on the client: listen for landed strikes
 *    ({@link #onLanded}), add pose layers and knock bodies about (KataClientApi).
 *
 * Both sides must have the same addons (ids are numbered the same way on each, in mod id order).
 * See docs/KATA_ADDONS.md and templates/kata-addon for a working starter.
 */
public final class KataApi {
    private KataApi() {}

    public static final String ENTRYPOINT = "kata", CLIENT_ENTRYPOINT = "kata_client";

    private static final List<KataModule> MODULES = new ArrayList<>();
    private static final Map<String, Clip> CLIPS = new TreeMap<>();
    private static List<String> clipOrder;
    private static boolean loaded;

    /** A file found in some mod's jar. */
    public record Found(String mod, String name, JsonObject json) { }

    // ---- reading addons' data ----

    /** Every mod with Kata data, in mod id order (the same on both sides). Kata Core's own data isn't here. */
    private static List<ModContainer> mods() {
        List<ModContainer> l = new ArrayList<>(FabricLoader.getInstance().getAllMods());
        l.removeIf(m -> m.getMetadata().getId().equals(KataCore.ID));
        l.sort(Comparator.comparing(m -> m.getMetadata().getId()));
        return l;
    }

    private static JsonObject read(Path p) throws IOException {
        return JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    /** One file from each mod that has it (kata/<path>). */
    public static List<Found> each(String path) {
        List<Found> out = new ArrayList<>();
        for (ModContainer m : mods()) {
            var p = m.findPath("kata/" + path);
            if (p.isEmpty()) continue;
            try {
                out.add(new Found(m.getMetadata().getId(), path, read(p.get())));
            } catch (Exception e) {
                KataCore.LOG.error("Kata addon {}: couldn't read kata/{}", m.getMetadata().getId(), path, e);
            }
        }
        return out;
    }

    /** Every .json file in a folder (kata/<dir>/) of every mod, in name order. */
    public static List<Found> all(String dir) {
        List<Found> out = new ArrayList<>();
        for (ModContainer m : mods()) {
            var p = m.findPath("kata/" + dir);
            if (p.isEmpty() || !Files.isDirectory(p.get())) continue;
            try (Stream<Path> files = Files.list(p.get())) {
                List<Path> sorted = new ArrayList<>(files.filter(f -> f.getFileName().toString().endsWith(".json")).toList());
                sorted.sort(Comparator.comparing(f -> f.getFileName().toString()));
                for (Path f : sorted) {
                    String n = f.getFileName().toString();
                    out.add(new Found(m.getMetadata().getId(), n.substring(0, n.length() - 5), read(f)));
                }
            } catch (Exception e) {
                KataCore.LOG.error("Kata addon {}: couldn't read kata/{}", m.getMetadata().getId(), dir, e);
            }
        }
        return out;
    }

    /** Fighting styles from addons (called while the styles load: see Fighting). */
    public static List<JsonObject> addonStyles() {
        List<JsonObject> out = new ArrayList<>();
        for (ModContainer m : mods()) {
            var idx = m.findPath("kata/styles/index.json");
            if (idx.isEmpty()) continue;
            try {
                for (var n : read(idx.get()).getAsJsonArray("styles")) {
                    var f = m.findPath("kata/styles/" + n.getAsString() + ".json");
                    if (f.isPresent()) out.add(read(f.get()));
                    else KataCore.LOG.warn("Kata addon {}: no kata/styles/{}.json", m.getMetadata().getId(), n.getAsString());
                }
            } catch (Exception e) {
                KataCore.LOG.error("Kata addon {}: couldn't read its styles", m.getMetadata().getId(), e);
            }
        }
        return out;
    }

    private static synchronized void load() {
        if (loaded) return;
        loaded = true;
        for (Found f : all("animations")) {
            try {
                String id = f.mod() + ":" + f.name();
                CLIPS.put(id, Clip.parse(id, f.json()));
            } catch (Exception e) {
                KataCore.LOG.error("Kata addon {}: bad animation {}", f.mod(), f.name(), e);
            }
        }
        for (Found f : each("module.json")) {
            try {
                JsonObject o = f.json();
                List<String> styles = new ArrayList<>();
                if (o.has("styles")) for (var s : o.getAsJsonArray("styles")) styles.add(s.getAsString());
                MODULES.add(new KataModule(f.mod(), o.has("name") ? o.get("name").getAsString() : f.mod(),
                    o.has("kind") ? o.get("kind").getAsString() : "style", o.has("blurb") ? o.get("blurb").getAsString() : "",
                    o.has("color") ? Integer.parseInt(o.get("color").getAsString().replace("#", ""), 16) : 0xE0A64A,
                    o.has("seal") ? o.get("seal").getAsString() : "技", styles));
            } catch (Exception e) {
                KataCore.LOG.error("Kata addon {}: bad kata/module.json", f.mod(), e);
            }
        }
    }

    /** Called once by Kata Core when it starts: loads addons' data, then their code. */
    public static void init() {
        load();
        for (var c : FabricLoader.getInstance().getEntrypointContainers(ENTRYPOINT, KataAddon.class)) {
            try {
                c.getEntrypoint().init();
            } catch (Throwable t) {
                KataCore.LOG.error("Kata addon {} failed to start", c.getProvider().getMetadata().getId(), t);
            }
        }
        if (!MODULES.isEmpty() || !CLIPS.isEmpty())
            KataCore.LOG.info("Kata addons: {} module(s), {} animation(s)", MODULES.size(), CLIPS.size());
    }

    // ---- modules ----

    /** Every addon module (for the Arts tab). */
    public static List<KataModule> modules() {
        load();
        return Collections.unmodifiableList(MODULES);
    }

    /** Declare a module from code (instead of kata/module.json). */
    public static void module(KataModule m) {
        load();
        MODULES.removeIf(x -> x.id().equals(m.id()));
        MODULES.add(m);
    }

    // ---- animations ----

    /** Add an animation from code (do it on both sides, the same way). */
    public static synchronized void clip(Clip c) {
        load();
        CLIPS.put(c.id, c);
        clipOrder = null;
    }

    public static Clip clip(String id) {
        load();
        return id == null ? null : CLIPS.get(id);
    }

    /** Animations by number (for the network): in id order. */
    public static synchronized int clipIndex(String id) {
        load();
        if (clipOrder == null) clipOrder = new ArrayList<>(CLIPS.keySet());
        return clipOrder.indexOf(id);
    }

    public static synchronized Clip clip(int index) {
        load();
        if (clipOrder == null) clipOrder = new ArrayList<>(CLIPS.keySet());
        return index >= 0 && index < clipOrder.size() ? CLIPS.get(clipOrder.get(index)) : null;
    }

    /**
     * Play an animation on a body, seen by everyone near it (server side). Clips from moves play by
     * themselves; this is for anything else (a power charging, a weapon drawn, a taunt).
     */
    public static void play(LivingEntity e, String clip) {
        int i = clipIndex(clip);
        if (i < 0) {
            KataCore.LOG.warn("Kata: no animation {}", clip);
            return;
        }
        Fighting.relayAround(e, KataNet.ANIM, i);
    }

    /** Stop whatever animation is playing on a body (server side). */
    public static void stop(LivingEntity e) {
        Fighting.relayAround(e, KataNet.ANIM, -1);
    }

    // ---- combat ----

    /** Told of every strike that lands (not blocked), on the server: who, on whom, which move, where, how hard. */
    public static void onLanded(Fighting.Landed l) {
        Fighting.LANDED.add(l);
    }
}
