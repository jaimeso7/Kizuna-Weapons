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
    private static final List<SkillTree> TREES = new ArrayList<>();
    /** Every ability, in id order (their numbers on the network). */
    private static final List<Ability> ABILITIES = new ArrayList<>();
    private static final Map<String, Integer> ABILITY_INDEX = new java.util.HashMap<>();
    /** Combat mods' settings: whether Kata Core's own schools are taken out, and how each addon style is learned. */
    private static boolean replaceCore;
    private static final Map<String, Boolean> STYLE_FROM_START = new java.util.HashMap<>();
    static final Map<String, AbilityUse> USES = new java.util.HashMap<>();
    static final List<AbilityLearned> LEARNED_HOOKS = new ArrayList<>();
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
        // Skill trees, and every ability on them (numbered in id order, the same on both sides).
        for (Found f : all("skills")) {
            try {
                TREES.add(parseTree(f.mod(), f.mod() + ":" + f.name(), f.json()));
            } catch (Exception e) {
                KataCore.LOG.error("Kata addon {}: bad skill tree {}", f.mod(), f.name(), e);
            }
        }
        reindex();
        for (Found f : each("module.json")) {
            try {
                JsonObject o = f.json();
                List<String> styles = new ArrayList<>();
                if (o.has("styles")) for (var s : o.getAsJsonArray("styles")) styles.add(s.getAsString());
                if (o.has("combat")) {
                    JsonObject c = o.getAsJsonObject("combat");
                    if (c.has("replace_core_styles") && c.get("replace_core_styles").getAsBoolean()) replaceCore = true;
                    boolean start = !c.has("learn") || !"granted".equals(c.get("learn").getAsString());
                    for (String st : styles) STYLE_FROM_START.put(st, start);
                    if (c.has("learn_each")) for (var en : c.getAsJsonObject("learn_each").entrySet())
                        STYLE_FROM_START.put(en.getKey(), !"granted".equals(en.getValue().getAsString()));
                }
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
        Skills.register();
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

    private static SkillTree parseTree(String mod, String id, JsonObject o) {
        List<Ability> abilities = new ArrayList<>();
        int auto = 0;
        if (o.has("abilities")) for (var e : o.getAsJsonArray("abilities")) {
            JsonObject a = e.getAsJsonObject();
            String aid = a.get("id").getAsString();
            if (!aid.contains(":")) aid = mod + ":" + aid;
            List<String> req = new ArrayList<>();
            if (a.has("requires")) for (var r : a.getAsJsonArray("requires")) req.add(r.getAsString());
            abilities.add(new Ability(aid, id, str(a, "name", aid), str(a, "description", ""), str(a, "kind", "active"),
                a.has("max_rank") ? Math.max(1, a.get("max_rank").getAsInt()) : 1, a.has("cost") ? Math.max(0, a.get("cost").getAsInt()) : 1,
                str(a, "learn", "points"), req, a.has("col") ? a.get("col").getAsInt() : auto, a.has("row") ? a.get("row").getAsInt() : 0,
                a.has("cooldown") ? a.get("cooldown").getAsFloat() : 0, str(a, "seal", str(o, "seal", "技")),
                a.has("anim") ? a.get("anim").getAsString() : null, a.has("level") ? a.get("level").getAsInt() : 0));
            auto++;
        }
        return new SkillTree(id, mod, str(o, "name", id), str(o, "category", "power"), str(o, "description", ""),
            o.has("color") ? Integer.parseInt(o.get("color").getAsString().replace("#", ""), 16) : 0xE0A64A, str(o, "seal", "技"), abilities);
    }

    private static String str(JsonObject o, String k, String def) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : def;
    }

    private static void reindex() {
        ABILITIES.clear();
        ABILITY_INDEX.clear();
        for (SkillTree t : TREES) ABILITIES.addAll(t.abilities());
        ABILITIES.sort(Comparator.comparing(Ability::id));
        for (int i = 0; i < ABILITIES.size(); i++) ABILITY_INDEX.put(ABILITIES.get(i).id(), i);
    }

    /** An id written on a tree ("ember") as the full id ("mymod:ember"), from the ability it's written on. */
    static String qualify(String from, String id) {
        if (id.contains(":")) return id;
        int c = from.indexOf(':');
        return (c > 0 ? from.substring(0, c + 1) : "") + id;
    }

    // ---- powers and skills ----

    /** Every skill tree (the Arts tab). */
    public static List<SkillTree> trees() {
        load();
        return Collections.unmodifiableList(TREES);
    }

    /** Add a skill tree from code (do it on both sides, the same way, before anyone joins). */
    public static synchronized void tree(SkillTree t) {
        load();
        TREES.removeIf(x -> x.id().equals(t.id()));
        TREES.add(t);
        reindex();
    }

    public static Ability ability(String id) {
        load();
        Integer i = id == null ? null : ABILITY_INDEX.get(id);
        return i == null ? null : ABILITIES.get(i);
    }

    public static Ability ability(int index) {
        load();
        return index >= 0 && index < ABILITIES.size() ? ABILITIES.get(index) : null;
    }

    public static int abilityIndex(String id) {
        load();
        Integer i = id == null ? null : ABILITY_INDEX.get(id);
        return i == null ? -1 : i;
    }

    /** What an active ability does when it's used (server side). Return false if it couldn't (no cooldown spent). */
    @FunctionalInterface
    public interface AbilityUse {
        boolean use(net.minecraft.server.network.ServerPlayerEntity player, int rank);
    }

    /** Told when a player raises an ability with points (server side). */
    @FunctionalInterface
    public interface AbilityLearned {
        void learned(net.minecraft.server.network.ServerPlayerEntity player, Ability ability, int rank);
    }

    public static void onUse(String abilityId, AbilityUse use) {
        USES.put(abilityId, use);
    }

    public static void onLearned(AbilityLearned l) {
        LEARNED_HOOKS.add(l);
    }

    /** A player's rank in an ability (0: not learned). For passives: check it wherever it applies. */
    public static int rank(net.minecraft.server.network.ServerPlayerEntity p, String abilityId) {
        return Skills.rank(p, abilityId);
    }

    /** Give an ability (or set its rank): for abilities learned through the world (a teacher, a quest, an item). */
    public static void grant(net.minecraft.server.network.ServerPlayerEntity p, String abilityId, int rank) {
        Skills.setRank(p, abilityId, rank);
    }

    public static int points(net.minecraft.server.network.ServerPlayerEntity p) {
        return Skills.points(p);
    }

    /** Skill points to spend on the trees (negative takes them away). */
    public static void givePoints(net.minecraft.server.network.ServerPlayerEntity p, int n) {
        Skills.givePoints(p, n);
    }

    /** A player's level, for abilities that need one ("level" on the ability): set it from your progression. */
    public static int level(net.minecraft.server.network.ServerPlayerEntity p) {
        return Skills.level(p);
    }

    public static void setLevel(net.minecraft.server.network.ServerPlayerEntity p, int level) {
        Skills.setLevel(p, level);
    }

    // ---- fighting styles (combat mods) ----

    /** A combat mod asked for Kata Core's own schools to be taken out (its styles replace them). */
    public static boolean replacesCoreStyles() {
        load();
        return replaceCore;
    }

    /** Whether everyone knows this style from the start (else only once taught: {@link #teach}). */
    public static boolean styleFromStart(String styleId) {
        load();
        return STYLE_FROM_START.getOrDefault(styleId, true);
    }

    /** Teach a player a fighting style (its starter moves with it), from your own system: a teacher, a scroll, a level. */
    public static void teach(net.minecraft.server.network.ServerPlayerEntity p, String styleId) {
        for (int i = 0; i < Fighting.STYLES.length; i++)
            if (Fighting.STYLES[i].id().equals(styleId)) {
                if (net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(p, KataNet.FightOf.ID))
                    net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(p, new KataNet.FightOf(p.getId(), KataNet.STYLE_TEACH, i));
                return;
            }
        KataCore.LOG.warn("Kata: no style {}", styleId);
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
