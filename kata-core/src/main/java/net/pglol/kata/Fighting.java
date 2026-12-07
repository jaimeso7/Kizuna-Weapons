package net.pglol.kata;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.registry.tag.DamageTypeTags;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Hand to hand: fighting styles, their moves, guarding and stances. The numbers are shared by both
 * sides; the server half (guard state, strikes, blocking) lives here too.
 *
 * Stances are the body's orientation to the opponent, in four quadrants:
 *  - top-right and top-left: chest towards them
 *  - bottom-right and bottom-left: back turned
 * A stance changes when you drag the mouse that way while locked on, and a spinning strike from a
 * back stance turns you round to face them.
 *
 * A style (Taijutsu first) gives each quadrant a three-hit light chain (quick clicks) and a heavy
 * alternative (hold to charge, release to throw).
 * Guarding blocks from every direction; a fully charged heavy breaks it.
 */
public final class Fighting {
    private Fighting() {}

    // Stances.
    public static final int TR = 0, TL = 1, BR = 2, BL = 3;

    public static boolean top(int stance) {
        return stance == TR || stance == TL;
    }

    /** The side a stance leads with: top-right leads with the left hand (orthodox), top-left with the right. */
    public static boolean rightSide(int stance) {
        return stance == TR || stance == BR;
    }

    // ---- moves and styles ----

    /** How a strike travels (and which limb throws it). */
    public enum Path {
        STRAIGHT, HOOK, UPPER, OVERHAND, PALM, BACKFIST, ELBOW, SUPERMAN,
        FRONT_KICK, ROUNDHOUSE, SIDE_KICK, BACK_KICK, LOW_KICK, KNEE, DROPKICK;

        public boolean leg() {
            return ordinal() >= FRONT_KICK.ordinal();
        }
    }

    /** Where a move is thrown from: the top stances, the back stances, or in the air. */
    public enum From { FRONT, BACK, AIR }

    /** A light's place in a chain: openers start it (fast), links carry it, finishers end it (slower, harder). */
    public enum Role { OPENER, LINK, FINISHER }

    /**
     * One move of a style.
     *  - id: style:move, for example "taijutsu:jab"
     *  - lead: thrown with the lead limb (else the rear)
     *  - heavy: a charged heavy (the heavy slot), else a light for the chain
     *  - from: top stances, back stances, or the air
     *  - spin: turns you round as it's thrown (a back stance becomes the top one on the same side)
     *  - contact and length: seconds (from the press for a light, from the release for a heavy)
     *  - damage: in half-hearts, per hit
     *  - push: knockback; lift: how much of it goes up (an uppercut launches)
     *  - hits: how many strikes the move throws, interval apart; alternate: switching limbs each hit
     *  - knockdown: lands hard enough to put them down (for a heavy, only near full charge)
     */
    /**
     * Thrown off a sprint: one committed straight punch, the run carried into it (an entry, not a
     * flurry). Not in any deck: a left click while sprinting on the ground is always this.
     */
    public static final Move RUN_THRUST = new Move("core:run_thrust", "Running thrust", Path.STRAIGHT, false, false, From.FRONT, false,
        0.26f, 0.66f, 4, 0.55f, 0.05f, 1, 0, false, false, Role.OPENER);

    public record Move(String id, String name, Path path, boolean lead, boolean heavy, From from, boolean spin,
                       float contact, float length, float damage, float push, float lift,
                       int hits, float interval, boolean alternate, boolean knockdown, Role role) {
        public boolean turns() {
            return spin;
        }

        public boolean leg() {
            return path.leg();
        }

        /** When hit i (0-based) lands, seconds from the start. */
        public float contactOf(int i) {
            return contact + i * interval;
        }

        /**
         * Can it go in this slot of this row? The heavy slot takes heavies. The chain keeps a flow: slot
         * 1 takes openers (the fastest), slot 2 openers or links, slot 3 links or finishers (slower,
         * harder).
         */
        public boolean fits(int row, int slot) {
            From want = row == AIR ? From.AIR : top(row) ? From.FRONT : From.BACK;
            if (heavy != (slot == HEAVY_SLOT) || from != want) return false;
            if (heavy) return true;
            return switch (slot) {
                case 0 -> role == Role.OPENER;
                case 1 -> role != Role.FINISHER;
                default -> role != Role.OPENER || from != From.FRONT;
            };
        }
    }

    /** A deck has five rows of four slots (three lights, the chain, then the heavy): one row per stance, and the air. */
    public static final int SLOTS = 4, HEAVY_SLOT = 3, AIR = 4, ROWS = 5;

    /**
     * A fighting style: everything it can throw (its move tree, in the order it's listed) and the deck
     * a new fighter starts with (per stance, indexes into the pool; -1 empty).
     */
    public record Style(String id, String name, String blurb, int color, Move[] pool, int[][] starter) {
        public Move move(int i) {
            return i >= 0 && i < pool.length ? pool[i] : null;
        }

        public int index(String moveId) {
            for (int i = 0; i < pool.length; i++) if (pool[i].id().equals(moveId) || pool[i].id().endsWith(":" + moveId)) return i;
            return -1;
        }
    }

    /** Ground kicks that spring the fighter up off the floor, and how hard (vertical speed, blocks a tick). */
    private static final Map<String, Float> HOP = new HashMap<>();
    /** A move's own animation (an addon's clip, see net.pglol.kata.api.Clip), by move id. */
    private static final Map<String, String> ANIM = new HashMap<>();

    /** The animation a move is drawn with instead of its path's (null: its path's). */
    public static String anim(Move m) {
        return m == null ? null : ANIM.get(m.id());
    }

    /** Moves the whole body turns over through: 1 a backflip, 2 a front flip, 3 a corkscrew. */
    private static final Map<String, Integer> FLIP = new HashMap<>();

    public static int flip(Move m) {
        return m == null ? 0 : FLIP.getOrDefault(m.id(), 0);
    }

    /**
     * How far this move carries the body in behind it, against an ordinary strike (1): long lines and
     * flying kicks reach in a long way, tight close-range strikes (hooks, uppercuts, elbows, knees) barely
     * travel; spins carry a little extra. Also how hard it turns you onto them.
     */
    public static float lungeScale(Move m) {
        float k = switch (m.path()) {
            case STRAIGHT, PALM -> 1.05f;
            case HOOK -> 0.7f;
            case UPPER -> 0.6f;
            case OVERHAND -> 0.95f;
            case BACKFIST -> 0.85f;
            case ELBOW -> 0.55f;
            case SUPERMAN -> 1.7f;
            case FRONT_KICK -> 1.1f;
            case ROUNDHOUSE -> 1.0f;
            case SIDE_KICK -> 1.35f;
            case BACK_KICK -> 1.15f;
            case LOW_KICK -> 0.75f;
            case KNEE -> 0.85f;
            case DROPKICK -> 1.55f;
        };
        if (m.turns()) k *= 1.2f;
        if (hop(m) > 0) k *= 1.15f;
        return k;
    }

    /**
     * A style's base: what fighting in it does to the body, whichever moves are in the deck (a deck mixes
     * moves from every style you know; the style is the foundation they're thrown from). 1 is ordinary:
     * speed (how fast you move), power (how hard every strike lands), sturdiness (how well you take a
     * hit), stamina (how fast breath comes back), agility (how cheap a dodge is).
     */
    public record Base(float speed, float power, float sturdiness, float stamina, float agility) {
        public static final Base PLAIN = new Base(1, 1, 1, 1, 1);
    }

    private static final Map<String, Base> BASES = new HashMap<>();

    public static Base base(Style s) {
        return s == null ? Base.PLAIN : BASES.getOrDefault(s.id(), Base.PLAIN);
    }

    private static float f(com.google.gson.JsonObject o, String k) {
        return o.has(k) ? o.get(k).getAsFloat() : 1;
    }

    /** The style each player fights in (as their game says), for the base it gives them. */
    private static final Map<UUID, Integer> STYLE_OF = new HashMap<>();

    static void styleChosen(ServerPlayerEntity p, int i) {
        STYLE_OF.put(p.getUuid(), MathHelper.clamp(i, 0, STYLES.length - 1));
        if (STYLE_OF.size() > 1024) STYLE_OF.clear();
        relayAround(p, KataNet.STYLE, STYLE_OF.get(p.getUuid())); // everyone sees how you fight
    }

    /** The base of whoever this is (dummies and everything else: ordinary). */
    public static Base baseOf(Entity e) {
        if (!(e instanceof ServerPlayerEntity p)) return Base.PLAIN;
        Integer i = STYLE_OF.get(p.getUuid());
        return i == null ? Base.PLAIN : base(STYLES[i]);
    }

    /** How hard this move springs you off the ground (0: it doesn't). */
    public static float hop(Move m) {
        return m == null ? 0 : HOP.getOrDefault(m.id(), 0f);
    }

    /** Every style, loaded from the mod's kata_core/styles/ files (see index.json there). */
    public static final Style[] STYLES;
    /** Every move of every style, numbered in style order (the same on both sides, for the network). */
    public static final Move[] MOVES;

    static {
        java.util.List<Style> styles = new java.util.ArrayList<>();
        try {
            com.google.gson.JsonObject index = json("index.json");
            // (Unless a combat mod replaces them with its own.)
            if (!net.pglol.kata.api.KataApi.replacesCoreStyles())
                for (com.google.gson.JsonElement n : index.getAsJsonArray("styles")) styles.add(loadStyle(json(n.getAsString() + ".json")));
        } catch (Exception e) {
            KataCore.LOG.error("Couldn't load the fighting styles", e);
        }
        // Then every addon's (see net.pglol.kata.api.KataApi), in mod id order.
        try {
            for (com.google.gson.JsonObject o : net.pglol.kata.api.KataApi.addonStyles()) {
                try {
                    styles.add(loadStyle(o));
                } catch (Exception e) {
                    KataCore.LOG.error("Couldn't load an addon's fighting style", e);
                }
            }
        } catch (Throwable t) {
            KataCore.LOG.error("Couldn't look for addon fighting styles", t);
        }
        if (styles.isEmpty()) {
            // A fallback so fists always work: one jab.
            Move jab = new Move("basic:jab", "Jab", Path.STRAIGHT, true, false, From.FRONT, false, 0.08f, 0.25f, 2, 0.2f, 0, 1, 0, false, false, Role.OPENER);
            styles.add(new Style("basic", "Basic", "", 0xD8403E, new Move[] {jab}, new int[][] {{0, -1, -1, -1}, {0, -1, -1, -1}, {-1, -1, -1, -1}, {-1, -1, -1, -1}, {-1, -1, -1, -1}}));
        }
        STYLES = styles.toArray(new Style[0]);
        java.util.List<Move> all = new java.util.ArrayList<>();
        for (Style st : STYLES) all.addAll(java.util.List.of(st.pool()));
        all.add(RUN_THRUST);
        MOVES = all.toArray(new Move[0]);
    }

    private static com.google.gson.JsonObject json(String name) throws java.io.IOException {
        try (var in = Fighting.class.getResourceAsStream("/kata_core/styles/" + name)) {
            if (in == null) throw new java.io.FileNotFoundException(name);
            return com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static Style loadStyle(com.google.gson.JsonObject o) {
        String sid = o.get("id").getAsString();
        java.util.List<Move> pool = new java.util.ArrayList<>();
        for (com.google.gson.JsonElement e : o.getAsJsonArray("moves")) {
            com.google.gson.JsonObject m = e.getAsJsonObject();
            String from = m.has("from") ? m.get("from").getAsString() : "front";
            // The tempo of a fight: everything a beat slower than written, so it can be seen and felt
            // (lights most, heavies a little less, air strings least so juggles still connect).
            boolean heavyM = "heavy".equals(m.get("kind").getAsString()), airM = "air".equals(from);
            float tempo = airM ? 1.2f : heavyM ? 1.25f : 1.35f;
            if (m.has("anim")) ANIM.put(sid + ":" + m.get("id").getAsString(), m.get("anim").getAsString());
            if (m.has("hop")) HOP.put(sid + ":" + m.get("id").getAsString(), m.get("hop").getAsFloat());
            if (m.has("flip")) FLIP.put(sid + ":" + m.get("id").getAsString(), switch (m.get("flip").getAsString()) { case "front" -> 2; case "corkscrew" -> 3; default -> 1; });
            pool.add(new Move(sid + ":" + m.get("id").getAsString(), m.get("name").getAsString(),
                Path.valueOf(m.get("path").getAsString().toUpperCase(java.util.Locale.ROOT)),
                "lead".equals(m.get("hand").getAsString()), "heavy".equals(m.get("kind").getAsString()),
                From.valueOf(from.toUpperCase(java.util.Locale.ROOT)), m.has("spin") && m.get("spin").getAsBoolean(),
                m.get("contact").getAsFloat() * tempo, m.get("length").getAsFloat() * tempo, m.get("damage").getAsFloat(), m.get("push").getAsFloat(),
                m.has("lift") ? m.get("lift").getAsFloat() : 0,
                m.has("hits") ? m.get("hits").getAsInt() : 1, m.has("interval") ? m.get("interval").getAsFloat() * tempo : 0,
                m.has("alternate") && m.get("alternate").getAsBoolean(), m.has("knockdown") && m.get("knockdown").getAsBoolean(),
                Role.valueOf((m.has("role") ? m.get("role").getAsString() : "link").toUpperCase(java.util.Locale.ROOT))));
        }
        if (o.has("base")) {
            var b = o.getAsJsonObject("base");
            BASES.put(sid, new Base(f(b, "speed"), f(b, "power"), f(b, "sturdiness"), f(b, "stamina"), f(b, "agility")));
        }
        Style partial = new Style(sid, o.get("name").getAsString(), o.has("blurb") ? o.get("blurb").getAsString() : "",
            o.has("color") ? Integer.parseInt(o.get("color").getAsString().replace("#", ""), 16) : 0xD8403E, pool.toArray(new Move[0]), null);
        String[] quads = {"top_right", "top_left", "back_right", "back_left", "air"};
        int[][] starter = new int[ROWS][SLOTS];
        com.google.gson.JsonObject st = o.getAsJsonObject("starter");
        for (int q = 0; q < ROWS; q++) {
            java.util.Arrays.fill(starter[q], -1);
            if (!st.has(quads[q])) continue;
            var arr = st.getAsJsonArray(quads[q]);
            for (int i = 0; i < SLOTS && i < arr.size(); i++) if (!arr.get(i).isJsonNull()) starter[q][i] = partial.index(arr.get(i).getAsString());
        }
        return new Style(sid, partial.name(), partial.blurb(), partial.color(), partial.pool(), starter);
    }

    public static Style style(String id) {
        for (Style s : STYLES) if (s.id().equals(id)) return s;
        return STYLES[0];
    }

    /** A move by its id ("taijutsu:jab", or just "jab"), or null. */
    public static Move byId(String id) {
        if (id == null) return null;
        for (Move m : MOVES) if (m.id().equals(id)) return m;
        for (Move m : MOVES) if (m.id().endsWith(":" + id)) return m;
        return null;
    }

    /** The style a move belongs to. */
    public static Style styleOf(Move m) {
        if (m == null) return STYLES[0];
        String sid = m.id().contains(":") ? m.id().substring(0, m.id().indexOf(':')) : "";
        for (Style s : STYLES) if (s.id().equals(sid)) return s;
        return STYLES[0];
    }

    public static int id(Move m) {
        for (int i = 0; i < MOVES.length; i++) if (MOVES[i] == m) return i;
        return -1;
    }

    // ---- body parts (where a strike lands) ----

    /** What a strike can land on, and how much of its damage gets through there. */
    public enum Part {
        HEAD(1.25f), TORSO(1f), ARM(0.45f), LEG(0.7f);

        public final float share;

        Part(float share) {
            this.share = share;
        }
    }

    /** The limb (hand or foot) hit i of a move is thrown with from a stance: true = right. */
    public static boolean rightLimb(Move m, int stance, int hit) {
        boolean right;
        if (m.from() == From.BACK) right = rightSide(stance); // turned away: the limb on the side you're turned
        else {
            boolean leadRight = !rightSide(stance); // top-right is orthodox (left lead)
            right = m.lead() == leadRight;
        }
        return m.alternate() && (hit & 1) == 1 ? !right : right;
    }

    /** Where a move leaves you. */
    public static int end(Move m, int stance) {
        if (m.turns() && !top(stance)) return stance == BR ? TR : TL;
        return stance;
    }

    /** Reach from the eyes (blocks). */
    /** How far a punch reaches (from the eyes); kicks reach a little further (KICK_EXTRA). */
    public static final double REACH = 2.55, KICK_EXTRA = 0.45; // a touch longer: the limb's tip counts
    /** A heavy held this long (seconds) is fully charged: full power, and it breaks guard. */
    public static final float FULL_CHARGE = 0.35f;
    /** Pressed longer than this, a click becomes a charged heavy. */
    public static final float HEAVY_AFTER = 0.12f;

    // ---- server ----

    private static final Map<UUID, Boolean> GUARD = new HashMap<>();
    private static final Map<UUID, Integer> STANCE = new HashMap<>();
    private static final Map<UUID, Integer> GUARD_AT = new HashMap<>();
    private static final Map<UUID, Integer> LAST = new HashMap<>(), LAST_HEAVY = new HashMap<>();
    /** Guard stamina (0..1) as of a tick; it comes back on its own a second after the last hit taken. */
    private static final Map<UUID, Float> POISE = new HashMap<>();
    private static final Map<UUID, Integer> POISE_AT = new HashMap<>();
    /** The side a guard was raised towards (0 none, 1 left, 2 right), for parries; when a dodge began. */
    private static final Map<UUID, Integer> PARRY_SIDE = new HashMap<>(), DODGE_AT = new HashMap<>();
    /** Hit and not yet able to throw back (server tick it ends): the attacker's string carries on unless blocked or parried. */
    private static final Map<UUID, Integer> FLINCH_UNTIL = new HashMap<>();
    /** The side the guard is held towards now (0 square, 1 left, 2 right); what kind of dodge or avoid. */
    private static final Map<UUID, Integer> GUARD_SIDE = new HashMap<>(), DODGE_KIND = new HashMap<>();
    /** The last new strike: its move and when (for the spacing between strikes). */
    private static final Map<UUID, Integer> LAST_ID = new HashMap<>(), LAST_START = new HashMap<>(), LAST_HITS = new HashMap<>();
    /** Where the strike being dealt lands. */
    private static Part strikingPart;
    /** A dodge's invulnerable start (ticks): strikes pass through. */
    public static final int DODGE_IFRAMES = 7;
    /**
     * Every strike's damage, scaled: fights should last (exchanges, reads, comebacks), not be over in
     * a few hits. One number for any pack built on Kata Core to tune its combat by.
     */
    public static float DAMAGE_SCALE = 0.6f;
    /** The limb of the strike being dealt (true right, null unknown): it comes in on the other side of them. */
    private static Boolean strikeRight;
    /** The side of the victim the striker's screen saw its limb come in on (1 their right, -1 left, 0 not said). */
    private static int strikeSide;
    /** While a strike is being dealt: it breaks guard; what it is (for the defender's parry). */
    private static boolean breaking, chip;
    private static Move striking;

    /** A guard raised this recently (ticks) when a hit arrives, facing it, is a perfect block: a parry. */
    public static final int PERFECT = 5;

    public static boolean guarding(Entity e) {
        // Held up in someone's air string: helpless, no guard (whatever was up when they were launched).
        if (e instanceof LivingEntity l && juggled(l)) return false;
        if (e instanceof Dummy d) return d.guarding();
        return e instanceof ServerPlayerEntity p && GUARD.getOrDefault(p.getUuid(), false);
    }

    private static int guardAge(Entity e) {
        if (e instanceof Dummy d) return d.guardAge();
        if (!(e instanceof ServerPlayerEntity p)) return 999;
        Integer at = GUARD_AT.get(p.getUuid());
        return at == null ? 999 : p.getServer().getTicks() - at;
    }

    static void register() {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(Fighting::tick);
        // Someone coming into view gets the fighter's state as it is now (guard, stance), not only changes.
        net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents.START_TRACKING.register((e, viewer) -> {
            if (!(e instanceof ServerPlayerEntity p) || !ServerPlayNetworking.canSend(viewer, KataNet.FightOf.ID)) return;
            ServerPlayNetworking.send(viewer, new KataNet.FightOf(p.getId(), KataNet.GUARD, guardPacked(p)));
            Integer sty = STYLE_OF.get(p.getUuid());
            if (sty != null) ServerPlayNetworking.send(viewer, new KataNet.FightOf(p.getId(), KataNet.STYLE, sty));
            Map<Integer, Integer> last = LASTING.get(p.getUuid());
            if (last != null) last.forEach((k, v) -> ServerPlayNetworking.send(viewer, new KataNet.FightOf(p.getId(), k, v)));
            Integer st = STANCE.get(p.getUuid());
            if (st != null) ServerPlayNetworking.send(viewer, new KataNet.FightOf(p.getId(), KataNet.STANCE, st));
            int[] md = KataNet.MODES.get(p.getUuid()); // down, hanging...: as they are now
            if (md != null && md[0] != 0 && ServerPlayNetworking.canSend(viewer, KataNet.ActOf.ID))
                ServerPlayNetworking.send(viewer, new KataNet.ActOf(p.getId(), md[0], md[1]));
        });
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((victim, source, amount) -> {
            boolean ok = allow(victim, source, amount);
            if (!ok) kataRefused = true; // dodged, parried or blocked: Kata's own refusal
            return ok;
        });
    }

    /** Set when Kata itself turns a hit away (so a refused player hit isn't then forced through). */
    private static boolean kataRefused;
    /** Why Kata turned the last hit away (10 blocked, 11 parried, 12 evaded), for the report. */
    private static int refusal;
    /** Whether the last strike dealt damage; whether Minecraft thought the victim couldn't be hurt (and it was forced). */
    private static boolean dealt, invulnerableNote;

    private static boolean allow(LivingEntity victim, net.minecraft.entity.damage.DamageSource source, float amount) {
            if (chip) return true;
            // Dodging, in its first moments: the strike goes through nothing.
            if (striking != null && evades(victim, striking, strikingPart)) {
                evaded(victim, source.getAttacker());
                refusal = 12;
                return false;
            }
            // A counter read off this attacker's wind-up (the sense): it still has to be met on the side it comes in
            // on (judged below, with the guard).
            Entity cb = source.getAttacker();
            boolean counterRead = cb != null && striking != null && countered(victim, cb);
            if (!guarding(victim)) return true;
            Entity by = source.getAttacker();
            if (by == null || source.isIn(DamageTypeTags.BYPASSES_SHIELD)) return true;
            var w = victim.getWorld();
            Vec3d to = by.getPos().subtract(victim.getPos());
            double len = Math.max(1e-3, Math.hypot(to.x, to.z));
            // A full heavy smashes the guard open and lands.
            if (breaking) {
                breakGuard(victim);
                w.playSound(null, victim.getX(), victim.getY(), victim.getZ(), SoundEvents.ITEM_SHIELD_BREAK, SoundCategory.PLAYERS, 0.9f, 1.1f);
                return true;
            }
            double rx = -Math.cos(Math.toRadians(victim.getYaw())), rz = -Math.sin(Math.toRadians(victim.getYaw()));
            // The side it comes in on (1 their right, -1 their left): a right-hand (or right-leg) strike
            // comes in on their left; otherwise judged by where the attacker stands.
            // (Someone well round to one side, it's that side whatever they threw it with.)
            double sideOn = (to.x * rx + to.z * rz) / len;
            // Where the limb really came in, as the striker's screen drew it touching them, decides it;
            // without that, from well round a side it's that side, else the limb's side.
            int side = strikeSide != 0 ? strikeSide : Math.abs(sideOn) > 0.5 || strikeRight == null ? (sideOn >= 0 ? 1 : -1) : strikeRight ? -1 : 1;
            // The parry: the guard raised right as it arrives, towards the side it comes from. Towards
            // the wrong side, the guard is out of place and the hit lands clean.
            // The counter: only if the guard (or the parry reached for) is on the side it actually comes in on.
            if (counterRead && victim instanceof ServerPlayerEntity) {
                int want = side > 0 ? 2 : 1, gs = PARRY_SIDE.getOrDefault(victim.getUuid(), 0);
                if (gs == 0) gs = GUARD_SIDE.getOrDefault(victim.getUuid(), 0);
                if (gs == want) {
                    parry(victim, by, striking);
                    refusal = 11;
                    return false;
                }
            }
            boolean window = guardAge(victim) <= PERFECT;
            if (victim instanceof Dummy dv) {
                if (window && w.random.nextFloat() < 0.2f + 0.12f * dv.skill) {
                    parry(victim, by, striking);
                    refusal = 11;
                    return false;
                }
            } else if (window && striking != null) {
                int want = side > 0 ? 2 : 1, ps = PARRY_SIDE.getOrDefault(victim.getUuid(), 0);
                if (ps == want) {
                    parry(victim, by, striking);
                    refusal = 11;
                    return false;
                }
                if (ps != 0) {
                    stagger(victim, 8); // caught reaching the wrong way
                    return true;
                }
            }
            // The guard faces forward: from behind or well round the side, it lands, unless the guard is
            // turned to that side (then it covers round to just behind that shoulder).
            Vec3d face = Vec3d.fromPolar(0, victim.getYaw());
            double ahead = (to.x * face.x + to.z * face.z) / len, across = (to.x * rx + to.z * rz) / len;
            int turnedTo = victim instanceof ServerPlayerEntity ? GUARD_SIDE.getOrDefault(victim.getUuid(), 0) : 0;
            boolean covered = ahead >= 0.34 || ahead > -0.35 && (turnedTo == 2 && across > 0 || turnedTo == 1 && across < 0);
            if (!covered) return true;
            // The guard is held to one side: a strike coming in on the other side gets round it and lands
            // (whatever it is); on its side, it's blocked. A square guard (no side) stops straight strikes
            // and takes half of swinging ones (hooks, roundhouses, backfists, elbows, spins).
            boolean halfIn = false;
            if (victim instanceof ServerPlayerEntity) {
                int gs = GUARD_SIDE.getOrDefault(victim.getUuid(), 0), want = side > 0 ? 2 : 1;
                if (gs != 0 && gs != want) return true;
                halfIn = gs == 0 && striking != null && curved(striking);
            }
            // A block, paid for in stamina by how hard the hit was. Not enough left and the guard
            // breaks: stunned, and the hit lands.
            float cost = amount * 0.05f + (striking != null && striking.heavy() ? 0.15f : 0);
            float po = poise(victim);
            if (cost > po) {
                setPoise(victim, 0);
                breakGuard(victim);
                stagger(victim, 20);
                w.playSound(null, victim.getX(), victim.getY(), victim.getZ(), SoundEvents.ITEM_SHIELD_BREAK, SoundCategory.PLAYERS, 0.9f, 1.1f);
                return true;
            }
            setPoise(victim, po - cost);
            w.playSound(null, victim.getX(), victim.getY(), victim.getZ(), SoundEvents.ITEM_SHIELD_BLOCK, SoundCategory.PLAYERS, 0.8f, 1.2f + w.random.nextFloat() * 0.2f);
            tell(victim, KataNet.GUARD_HIT, side);
            // Everyone sees the block, and with what it was met (a punch pushed aside, a kick caught...): the side,
            // and the strike's path.
            relayAround(victim, KataNet.BLOCKED, (side > 0 ? 1 : 0) | (striking != null ? (striking.path().ordinal() + 1) << 1 : 0) | by.getId() << 6);
            if (victim instanceof Dummy d) d.blocked(side);
            // The guard gives ground: a heavy met on it drives them back along its line (they're shoved, and
            // their screen shows it: braced, sliding back).
            boolean heavyIn = striking != null && striking.heavy();
            Vec3d back = striking != null && by != null ? drive(striking, new Vec3d(-to.x / len, 0, -to.z / len), strikeRight == null || strikeRight) : new Vec3d(-to.x / len, 0, -to.z / len);
            shove(victim, back, (heavyIn ? 0.42 : 0.1) + amount * 0.012);
            if (heavyIn) relayAround(victim, KataNet.BLOCK_PUSH, Math.round(MathHelper.clamp(amount / 10f, 0.3f, 1f) * 100));
            refusal = 10;
            if (halfIn) {
                chip = true;
                try {
                    victim.timeUntilRegen = 0;
                    victim.damage(source, amount * 0.5f);
                } finally {
                    chip = false;
                }
            }
            return false;
    }

    /** A perfect block: a punch is turned aside and the attacker staggers; a kick is caught and they're thrown. */
    private static void parry(net.minecraft.entity.LivingEntity victim, Entity by, Move m) {
        // A riposte is theirs: the next strike in the moment after it lands as a counter.
        if (victim.getServer() != null) RIPOSTE.put(victim.getUuid(), victim.getServer().getTicks() + 14);
        var w = victim.getWorld();
        w.playSound(null, victim.getX(), victim.getY(), victim.getZ(), SoundEvents.ITEM_SHIELD_BLOCK, SoundCategory.PLAYERS, 1f, 1.7f);
        boolean kick = m != null && m.leg();
        // (With who it was against, from bit 2: each screen meets the two limbs, see Contact.)
        tell(victim, KataNet.PARRY, (kick ? 2 : 1) | by.getId() << 2);
        tell(by, KataNet.PARRIED, (kick ? 2 : 1) | victim.getId() << 2);
        // Seen and heard: a bright clash between them and a ringing clang.
        if (w instanceof net.minecraft.server.world.ServerWorld sw) {
            Vec3d mid = victim.getEyePos().add(by.getEyePos()).multiply(0.5).add(0, -0.3, 0);
            sw.spawnParticles(net.minecraft.particle.ParticleTypes.ENCHANTED_HIT, mid.x, mid.y, mid.z, 18, 0.15, 0.15, 0.15, 0.4);
            sw.spawnParticles(net.minecraft.particle.ParticleTypes.CRIT, mid.x, mid.y, mid.z, 10, 0.1, 0.1, 0.1, 0.3);
        }
        w.playSound(null, victim.getX(), victim.getY(), victim.getZ(), SoundEvents.BLOCK_ANVIL_LAND, SoundCategory.PLAYERS, 0.35f, 1.9f);
        if (victim instanceof Dummy d) d.parried(kick);
        if (kick) {
            // Caught the foot: thrown back the way it came, off their feet.
            Vec3d away = by.getPos().subtract(victim.getPos()).multiply(1, 0, 1);
            away = away.lengthSquared() < 1e-4 ? Vec3d.fromPolar(0, victim.getYaw()) : away.normalize();
            knockdown(by, away.multiply(0.35).add(0, 0.24, 0));
        } else stagger(by, 18); // long enough that the counter is sure to land
        setPoise(victim, Math.min(1, poise(victim) + 0.25f));
    }

    /** Guard stamina now: what was left at the last hit, coming back after a second's breather. */
    static float poise(Entity e) {
        Float v = POISE.get(e.getUuid());
        Integer at = POISE_AT.get(e.getUuid());
        if (v == null || at == null || e.getServer() == null) return 1;
        return Math.min(1, v + Math.max(0, e.getServer().getTicks() - at - 20) / 80f);
    }

    static void setPoise(Entity e, float v) {
        if (e.getServer() == null) return;
        POISE.put(e.getUuid(), Math.max(0, v));
        POISE_AT.put(e.getUuid(), e.getServer().getTicks());
        if (POISE.size() > 2048) {
            POISE.clear();
            POISE_AT.clear();
        }
        relayAround(e, KataNet.POISE, Math.round(Math.max(0, v) * 100)); // they see it in your body (strain)
    }

    // ---- clashes: two strikes thrown at each other in the same instant meet, and neither lands ----

    private static final Map<UUID, Integer> CLASHED = new HashMap<>();

    /** They were throwing at you too, facing you, their strike a breath from landing when yours did. */
    private static boolean clashes(LivingEntity by, LivingEntity t, Move m) {
        if (m.from() == From.AIR || juggled(t) || guarding(t) || t.getServer() == null) return false;
        int left;
        if (t instanceof Dummy d) {
            int id = d.move();
            if (id < 0 || id >= MOVES.length || MOVES[id].from() == From.AIR) return false;
            left = Math.round(MOVES[id].contact() * 20) - d.moveAge();
        } else if (t instanceof ServerPlayerEntity tp) {
            Integer u = WINDING.get(tp.getUuid());
            if (u == null) return false;
            left = u - 2 - t.getServer().getTicks();
        } else return false;
        if (left < -1 || left > 3) return false; // (only strikes meeting together, not one that's barely started)
        Vec3d to = by.getPos().subtract(t.getPos()).multiply(1, 0, 1);
        if (to.lengthSquared() < 1e-6) return false;
        return Vec3d.fromPolar(0, t.getYaw()).dotProduct(to.normalize()) > 0.45;
    }

    /** The two strikes meet: both turned back, both bodies thrown apart a step, both a beat to recover. */
    private static void clash(LivingEntity by, LivingEntity t, Move m) {
        int now = t.getServer().getTicks();
        WINDING.remove(t.getUuid());
        CLASHED.put(t.getUuid(), now + 8);
        CLASHED.put(by.getUuid(), now + 4);
        if (CLASHED.size() > 1024) CLASHED.clear();
        Vec3d to = t.getPos().subtract(by.getPos()).multiply(1, 0, 1);
        Vec3d dir = to.lengthSquared() < 1e-6 ? Vec3d.fromPolar(0, by.getYaw()) : to.normalize();
        double shove = m.heavy() ? 0.5 : 0.34;
        t.addVelocity(dir.x * shove, 0.08, dir.z * shove);
        by.addVelocity(-dir.x * shove, 0.08, -dir.z * shove);
        t.velocityModified = true;
        by.velocityModified = true;
        flinch(t, 9);
        flinch(by, 7);
        setPoise(t, poise(t) - 0.08f);
        setPoise(by, poise(by) - 0.08f);
        relayAround(by, KataNet.CLASH, t.getId());
        t.getWorld().playSound(null, t.getX(), t.getY() + 1.2, t.getZ(), net.minecraft.sound.SoundEvents.ITEM_SHIELD_BLOCK, net.minecraft.sound.SoundCategory.PLAYERS, 1.0f, 0.55f);
    }

    /** Just clashed: what they were throwing is gone (it doesn't land a moment later). */
    private static boolean clashed(LivingEntity e) {
        Integer u = CLASHED.get(e.getUuid());
        return u != null && e.getServer() != null && e.getServer().getTicks() <= u;
    }

    static void flinch(LivingEntity e, int ticks) {
        if (e instanceof Dummy d) d.flinch(ticks);
        else if (e instanceof ServerPlayerEntity p) {
            int until = p.getServer().getTicks() + ticks;
            FLINCH_UNTIL.merge(p.getUuid(), until, Math::max);
            if (FLINCH_UNTIL.size() > 1024) FLINCH_UNTIL.clear();
            if (ServerPlayNetworking.canSend(p, KataNet.FightOf.ID)) ServerPlayNetworking.send(p, new KataNet.FightOf(p.getId(), KataNet.FLINCH, ticks));
        }
    }

    // ---- air combat ----

    private static final net.minecraft.util.Identifier FLOAT_ID = net.minecraft.util.Identifier.of(KataCore.ID, "juggle");
    /** Who's being held up in the air (gravity lightened) until when (server tick). */
    private static final Map<UUID, Integer> FLOAT_UNTIL = new HashMap<>();
    private static final Map<UUID, net.minecraft.entity.LivingEntity> FLOATING = new HashMap<>();
    /** Who's holding them in an air string (they're kept in front of that fighter). */
    private static final Map<UUID, LivingEntity> TETHER = new HashMap<>();
    /** Smashed towards the ground: concussed when they hit it (or after a moment). */
    private static final Map<UUID, Integer> SMASHED = new HashMap<>();
    private static final Map<UUID, net.minecraft.entity.LivingEntity> SMASHING = new HashMap<>();
    /** How long one air hit holds them up (ticks): enough for the next. */
    public static final int FLOAT_TICKS = 16;

    /**
     * An air hit. On the ground, it lifts them off it; already up, it pops them up a touch and holds them
     * there (light gravity) for the next hit. The attacker hangs with them (their game does that).
     */
    static void juggle(LivingEntity by, LivingEntity t, Vec3d look) {
        Vec3d flat = new Vec3d(look.x, 0, look.z);
        if (flat.lengthSquared() > 1e-4) flat = flat.normalize();
        // Sent on by the blow: along the line it came in, harder the faster the striker was coming (their
        // momentum goes into the body), lifted a little (off the ground, more); then hanging light in the
        // air, slowing, for the striker to chase down with the next one. Not pinned to a spot in front of them.
        Vec3d mom = by.getPos().subtract(by.prevX, by.prevY, by.prevZ);
        double along = Math.max(0, mom.dotProduct(flat));
        double push = 0.2 + Math.min(0.35, along * 0.6);
        double rise = t.isOnGround() ? 0.32 : 0.07 + Math.max(0, mom.y) * 0.4;
        // (Kept near the striker's height: a body far above or below them is brought back to it a little.)
        double dy = (by.getY() + 0.05) - t.getY();
        t.setVelocity(flat.x * push, MathHelper.clamp(rise + dy * 0.15, -0.15, 0.55), flat.z * push);
        t.velocityModified = true;
        hold(t, FLOAT_TICKS);
        t.fallDistance = 0;
        by.fallDistance = 0; // (the striker hangs with them: no fall taken from the string itself)
        // Tethered: while the string goes on, they stay right in front of the one hitting them.
        TETHER.put(t.getUuid(), by);
        relayAround(t, KataNet.TETHER, by.getId());
        tell(by, KataNet.AIR_HIT, FLOAT_TICKS);
        tell(t, KataNet.AIR_HIT, FLOAT_TICKS | 1 << 16); // (marked: this one took it, and hangs helpless)
    }

    /**
     * The way a strike's force goes into the body it lands on: a straight drives straight back, a hook (or a
     * roundhouse, a horizontal elbow) sweeps across from the side it was thrown from (a right hook carries
     * them to the striker's left), a backfist the other way, an overhand down and across, an uppercut up
     * and back. Flat, unit length (the lift is added by the blow itself).
     */
    static Vec3d drive(Move m, Vec3d look, boolean rightLimb) {
        Vec3d f = new Vec3d(look.x, 0, look.z);
        if (f.lengthSquared() < 1e-6) return look;
        f = f.normalize();
        Vec3d left = new Vec3d(f.z, 0, -f.x);
        double across = switch (m.path()) {
            case HOOK -> 0.8;
            case ROUNDHOUSE -> 0.75;
            case ELBOW -> 0.6;
            case LOW_KICK -> 0.55;
            case OVERHAND -> 0.35;
            case BACKFIST -> -0.6;
            default -> 0;
        };
        // A spinning strike comes round the other way (the body turned through it).
        if (m.turns()) across = -across;
        double side = (rightLimb ? 1 : -1) * across;
        return f.multiply(Math.sqrt(Math.max(0.15, 1 - side * side))).add(left.multiply(side)).normalize();
    }

    /** The air string's kick-off (its last strike): out of the string and away. */
    private static boolean kickingOff;

    /**
     * Caught in a hold: whatever the last blows still owed this body (a push waiting out its hit-stop, an air
     * string's float) is dropped, and it stops where it's caught; the hold moves it from here.
     */
    static void settle(LivingEntity t) {
        AFTER_STOP.removeIf(l -> l.e() == t);
        release(t);
        t.setVelocity(0, Math.min(0, t.getVelocity().y), 0);
        t.velocityModified = true;
    }

    /** A launcher landed: this strike's the launcher (see strike). */
    private static boolean launching;

    /**
     * The launcher: sent up off their feet (a couple of blocks, rising slowly in the light air), held there
     * helpless, tethered to the one who launched them, for them to jump up after and string.
     */
    static void launch(LivingEntity by, LivingEntity t, Vec3d look) {
        Vec3d flat = new Vec3d(look.x, 0, look.z);
        if (flat.lengthSquared() > 1e-4) flat = flat.normalize();
        // Popped up hard off their feet (real weight behind it, the body snapping up), then, near the top of the
        // pop, held light in the air for the one who sent them to jump up after.
        t.setVelocity(flat.x * 0.12, 0.62, flat.z * 0.12);
        t.velocityModified = true;
        t.fallDistance = 0;
        if (t.getServer() != null) AFTER_STOP.add(new Later(t, t.getServer().getTicks() + 5, () -> {
            if (!t.isAlive()) return;
            Vec3d v = t.getVelocity();
            t.setVelocity(v.x * 0.5, Math.min(v.y, 0.12), v.z * 0.5);
            t.velocityModified = true;
            hold(t, FLOAT_TICKS + 12);
        }));
        // (Helpless from the moment it lands: the tether below marks them held in the string.)
        TETHER.put(t.getUuid(), by);
        relayAround(t, KataNet.TETHER, by.getId());
        tell(by, KataNet.AIR_HIT, FLOAT_TICKS + 14);
        tell(t, KataNet.AIR_HIT, (FLOAT_TICKS + 14) | 1 << 16);
    }

    private static void hold(LivingEntity t, int ticks) {
        var g = t.getAttributeInstance(net.minecraft.entity.attribute.EntityAttributes.GENERIC_GRAVITY);
        if (g != null && g.getModifier(FLOAT_ID) == null)
            g.addTemporaryModifier(new net.minecraft.entity.attribute.EntityAttributeModifier(FLOAT_ID, -0.82, net.minecraft.entity.attribute.EntityAttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
        if (t.getServer() == null) return;
        FLOAT_UNTIL.put(t.getUuid(), t.getServer().getTicks() + ticks);
        FLOATING.put(t.getUuid(), t);
    }

    private static void release(LivingEntity t) {
        TETHER.remove(t.getUuid());
        var g = t.getAttributeInstance(net.minecraft.entity.attribute.EntityAttributes.GENERIC_GRAVITY);
        if (g != null) g.removeModifier(FLOAT_ID);
        FLOAT_UNTIL.remove(t.getUuid());
        FLOATING.remove(t.getUuid());
    }

    /** The held air strike: down they go, hard, and they're concussed when they hit the ground. */
    static void smash(LivingEntity by, LivingEntity t, Vec3d look) {
        release(t);
        Vec3d flat = new Vec3d(look.x, 0, look.z);
        if (flat.lengthSquared() > 1e-4) flat = flat.normalize();
        t.setVelocity(flat.x * 0.06, -1.5, flat.z * 0.06);
        t.velocityModified = true;
        if (t.getServer() == null) return;
        SMASHED.put(t.getUuid(), t.getServer().getTicks());
        SMASHING.put(t.getUuid(), t);
        flinch(t, 30);
    }

    /**
     * The smasher hits the ground: a shockwave whether or not the smash landed on anyone. A ring of dust
     * and sparks for everyone, a deep thud, and anyone close (not the smasher) is shoved out from it.
     */
    static void smashLand(ServerPlayerEntity p) {
        var w = p.getWorld();
        if (w instanceof net.minecraft.server.world.ServerWorld sw) {
            for (int i = 0; i < 28; i++) {
                double a = i * Math.PI * 2 / 28;
                sw.spawnParticles(net.minecraft.particle.ParticleTypes.POOF, p.getX() + Math.cos(a) * 0.6, p.getY() + 0.1, p.getZ() + Math.sin(a) * 0.6, 0, Math.cos(a), 0.02, Math.sin(a), 0.32);
            }
            sw.spawnParticles(net.minecraft.particle.ParticleTypes.CRIT, p.getX(), p.getY() + 0.2, p.getZ(), 14, 0.5, 0.05, 0.5, 0.25);
        }
        w.playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.ENTITY_GENERIC_EXPLODE.value(), SoundCategory.PLAYERS, 0.35f, 1.7f);
        for (LivingEntity e : w.getEntitiesByClass(LivingEntity.class, p.getBoundingBox().expand(2.5, 1, 2.5), x -> x != p && x.isAlive())) {
            Vec3d out = e.getPos().subtract(p.getPos()).multiply(1, 0, 1);
            if (out.lengthSquared() < 1e-4) continue;
            out = out.normalize();
            e.setVelocity(e.getVelocity().add(out.x * 0.35, 0.18, out.z * 0.35));
            e.velocityModified = true;
        }
    }

    /** Who's dazed from a concussion, until when (server tick). */
    private static final Map<Integer, Integer> DAZED = new HashMap<>();

    public static boolean dazed(LivingEntity e) {
        Integer u = DAZED.get(e.getId());
        return u != null && e.getServer() != null && e.getServer().getTicks() < u;
    }

    /** Hit the ground from a smash: a burst of dust, a thud, knocked flat, then dazed a while. */
    private static void concuss(LivingEntity t) {
        var w = t.getWorld();
        if (w instanceof net.minecraft.server.world.ServerWorld sw) {
            sw.spawnParticles(net.minecraft.particle.ParticleTypes.POOF, t.getX(), t.getY() + 0.1, t.getZ(), 24, 0.6, 0.05, 0.6, 0.08);
            sw.spawnParticles(net.minecraft.particle.ParticleTypes.CRIT, t.getX(), t.getY() + 0.3, t.getZ(), 12, 0.4, 0.1, 0.4, 0.2);
        }
        w.playSound(null, t.getX(), t.getY(), t.getZ(), SoundEvents.ENTITY_GENERIC_EXPLODE.value(), SoundCategory.PLAYERS, 0.45f, 1.5f);
        t.fallDistance = 0;
        knockdown(t, new Vec3d(0, 0.06, 0));
        int dazed = 60;
        if (t.getServer() != null) DAZED.put(t.getId(), t.getServer().getTicks() + dazed + 30);
        flinch(t, dazed + 30);
        if (t instanceof Dummy d) d.stagger(dazed);
        relayAround(t, KataNet.CONCUSS, dazed);
    }

    /** Every tick: let go of whoever has floated long enough; concuss whoever a smash put into the ground. */
    static void tick(net.minecraft.server.MinecraftServer server) {
        KataCore.moveCheck = false; // never left on past a tick (it only means "checking a move right now")
        int now = server.getTicks();
        // Every few seconds, each fighter's style again (for anyone who's just come into view of them).
        if (now % 80 == 0)
            for (ServerPlayerEntity sp : server.getPlayerManager().getPlayerList()) {
                Integer si = STYLE_OF.get(sp.getUuid());
                if (si != null) relayAround(sp, KataNet.STYLE, si);
            }
        // Knockback held back through a hit-stop, now let go.
        if (!AFTER_STOP.isEmpty()) {
            for (var it = AFTER_STOP.iterator(); it.hasNext(); ) {
                Later l = it.next();
                if (now < l.at()) continue;
                it.remove();
                if (!l.e().isRemoved() && l.e().isAlive()) l.run().run();
            }
        }
        if (!FLOAT_UNTIL.isEmpty()) {
            for (var it = FLOAT_UNTIL.entrySet().iterator(); it.hasNext(); ) {
                var en = it.next();
                LivingEntity e = FLOATING.get(en.getKey());
                if (e == null || e.isRemoved() || now >= en.getValue()) {
                    it.remove();
                    if (e != null) {
                        var g = e.getAttributeInstance(net.minecraft.entity.attribute.EntityAttributes.GENERIC_GRAVITY);
                        if (g != null) g.removeModifier(FLOAT_ID);
                    }
                    FLOATING.remove(en.getKey());
                }
            }
        }
        // Air strings: each one held is kept just in front of whoever's hitting them, at their height,
        // for as long as they float and the hitter is still in the air.
        if (!TETHER.isEmpty()) {
            for (var it = TETHER.entrySet().iterator(); it.hasNext(); ) {
                var en = it.next();
                LivingEntity t = FLOATING.get(en.getKey()), by = en.getValue();
                if (t == null || by == null || t.isRemoved() || by.isRemoved() || !by.isAlive() || (by.isOnGround() && t.isOnGround())) {
                    it.remove();
                    continue;
                }
                // Floating on from the last blow, the air taking its speed off (so the next one can reach
                // them); held near the striker's height, never dragged back to them.
                Vec3d v = t.getVelocity();
                double dy = (by.getY() + 0.05) - t.getY();
                t.setVelocity(v.x * 0.84, MathHelper.clamp(v.y * 0.7 + dy * 0.06, -0.2, 0.3), v.z * 0.84);
                t.velocityModified = true;
                t.fallDistance = 0;
            }
        }
        if (!SMASHED.isEmpty()) {
            for (var it = SMASHED.entrySet().iterator(); it.hasNext(); ) {
                var en = it.next();
                LivingEntity e = SMASHING.get(en.getKey());
                if (e == null || e.isRemoved()) {
                    it.remove();
                    SMASHING.remove(en.getKey());
                    continue;
                }
                int age = now - en.getValue();
                if ((age > 1 && (e.isOnGround() || e.isTouchingWater())) || age > 40) {
                    it.remove();
                    SMASHING.remove(en.getKey());
                    concuss(e);
                }
            }
        }
    }

    /** Strikes that swing round a guard rather than straight through it. */
    static boolean curved(Move m) {
        return m.spin() || switch (m.path()) {
            case HOOK, ROUNDHOUSE, BACKFIST, ELBOW, LOW_KICK -> true;
            default -> false;
        };
    }

    /** Strikes that drive straight in (a slip to the side lets them by). */
    static boolean thrust(Move m) {
        return switch (m.path()) {
            case STRAIGHT, PALM, SUPERMAN, FRONT_KICK, SIDE_KICK, BACK_KICK, KNEE, DROPKICK, OVERHAND -> true;
            default -> false;
        };
    }

    /**
     * Did a dodge or an avoid take them out of this strike? A step back (or a flip): a few invulnerable
     * ticks from anything. A duck: under anything to the head. A slip to the side: past straight
     * thrusts. A hop: over low kicks and anything at the legs. The avoids hold a little longer, but only
     * against what they're for.
     */
    static boolean evades(Entity e, Move m, Part part) {
        if (!(e instanceof LivingEntity p) || p.getServer() == null) return false;
        Integer at = DODGE_AT.get(p.getUuid());
        if (at == null) return false;
        int age = p.getServer().getTicks() - at, kind = DODGE_KIND.getOrDefault(p.getUuid(), 0);
        if (kind >= 32) return false; // clinging to a wall: no dodge in that
        // The dodge reached the server late by the player's ping (and they saw the strike coming late by
        // it too): the window is given back to them, up to five ticks of it.
        int lag = p instanceof ServerPlayerEntity sp ? Math.min(5, Math.round(sp.networkHandler.getLatency() / 50f)) : 0;
        // Any dodge, timed, gets out of anything; the right one for the strike (under a hook, aside from
        // a straight, over a low kick, back from anything) holds a little longer.
        // Kicks come from low and slower: stepped back from, or jumped over (a low or a body one), ducked
        // if they're high; a slip to the side barely helps against a sweeping leg.
        boolean leg = m.leg();
        boolean right = switch (kind) {
            case 0 -> true;
            case 1 -> part == Part.HEAD || m.path() == Path.HOOK || m.path() == Path.BACKFIST || m.path() == Path.OVERHAND;
            case 2, 3 -> leg ? m.path() == Path.FRONT_KICK || m.path() == Path.SIDE_KICK || m.path() == Path.BACK_KICK : thrust(m) || m.path() == Path.HOOK;
            case 4 -> leg ? part != Part.HEAD : part == Part.LEG;
            default -> kind >= 16;
        };
        return age <= DODGE_IFRAMES + lag + (right ? 4 : 0) + (leg && right ? 3 : 0);
    }

    /** Got out of the way: the one who missed spends breath on air, the one who avoided gets some back. */
    private static void evaded(LivingEntity victim, Entity by) {
        setPoise(victim, Math.min(1, poise(victim) + 0.15f));
        if (by != null) setPoise(by, Math.max(0, poise(by) - 0.15f));
        tell(victim, KataNet.EVADED, by != null ? by.getId() : 0); // who it was slipped from (see Contact)
        if (by != null) tell(by, KataNet.WHIFFED, 0); // the one who missed feels it too (the slow-down)
        victim.getWorld().playSound(null, victim.getX(), victim.getY(), victim.getZ(), SoundEvents.ENTITY_PLAYER_ATTACK_NODAMAGE, SoundCategory.PLAYERS, 0.7f, 1.4f);
    }

    static boolean dodging(Entity e) {
        if (!(e instanceof LivingEntity p) || p.getServer() == null) return false;
        Integer at = DODGE_AT.get(p.getUuid());
        return at != null && p.getServer().getTicks() - at <= DODGE_IFRAMES;
    }

    /** Any fighter that isn't a player (an NPC) dodging: the same i-frames and the same show for everyone. */
    static void dodgeOf(LivingEntity e, int dir) {
        if (e.getServer() == null) return;
        DODGE_AT.put(e.getUuid(), e.getServer().getTicks());
        DODGE_KIND.put(e.getUuid(), MathHelper.clamp(dir, 0, 127));
        relayAround(e, KataNet.DODGE, MathHelper.clamp(dir, 0, 127));
    }

    /** A dodge begins (dir: 0 back, 1 forward, 2 left, 3 right): i-frames, and everyone sees it. */
    static void dodge(ServerPlayerEntity p, int dir) {
        if (dir == KataNet.AIR_END) { // an air move over early: only shown, no evasion in it
            relay(p, KataNet.DODGE, KataNet.AIR_END);
            return;
        }
        if (juggled(p)) return;
        DODGE_AT.put(p.getUuid(), p.getServer().getTicks());
        if (DODGE_AT.size() > 1024) DODGE_AT.clear();
        DODGE_KIND.put(p.getUuid(), MathHelper.clamp(dir, 0, 127));
        if (DODGE_KIND.size() > 1024) DODGE_KIND.clear();
        relay(p, KataNet.DODGE, MathHelper.clamp(dir, 0, 127));
    }

    private static void breakGuard(Entity e) {
        if (e instanceof ServerPlayerEntity p) {
            GUARD.put(p.getUuid(), false);
            tell(p, KataNet.GUARD_BROKEN, 0);
            relay(p, KataNet.GUARD, 0); // the guard is down for everyone watching too
        } else if (e instanceof Dummy d) d.guardBroken();
    }

    /** Knocked off their feet (limp) with this velocity (blocks a tick). */
    /**
     * How hard this fighter hits: the multiplier on every push and knockdown. 1 for everyone for now;
     * strength (training, stats, buffs) raises it later, and only that makes hits send people further.
     */
    public static float might(Entity e) {
        return 1;
    }

    /** Pushed back along the ground (dir flat, s blocks a tick): no hop, and their own run mostly cancelled. */
    static void shove(LivingEntity e, Vec3d dir, double s) {
        Vec3d v = e.getVelocity();
        e.setVelocity(v.x * 0.4 + dir.x * s, Math.min(v.y, 0.05), v.z * 0.4 + dir.z * s);
        e.velocityModified = true;
    }

    /** When each body was last knocked down (server ticks): it gets the chance to get back up. */
    private static final Map<Integer, Integer> DOWNED_AT = new HashMap<>();

    /** Knocked down within the last ticks (no knocking them down again, no grabbing them, till they've had a chance to get up). */
    /** Players whose bodies their clients last streamed as ragdolls (lying, or just getting up), by tick. */
    private static final Map<Integer, Integer> RAGGED_AT = new HashMap<>();

    static void ragged(Entity e) {
        if (e.getServer() == null) return;
        RAGGED_AT.put(e.getId(), e.getServer().getTicks());
        if (RAGGED_AT.size() > 1024) RAGGED_AT.clear();
    }

    /** On the ground: knocked down here lately, or their body was a ragdoll in the last {@code ticks}. */
    public static boolean lying(Entity e, int downTicks, int ticks) {
        Integer at = RAGGED_AT.get(e.getId());
        return justDowned(e, downTicks) || (at != null && e.getServer() != null && e.getServer().getTicks() - at < ticks);
    }

    public static boolean justDowned(Entity e, int ticks) {
        Integer at = DOWNED_AT.get(e.getId());
        return at != null && e.getServer() != null && e.getServer().getTicks() - at < ticks;
    }

    public static void knockdown(Entity e, Vec3d v) {
        // Fighters, not cannonballs: never more than a few blocks a second across, nor much up.
        knockdown(e, v, 0.34, 0.3);
    }

    /** As knockdown, with its own limits (a throw sends a body further than a blow does). */
    public static void knockdown(Entity e, Vec3d v, double across, double up) {
        if (e.getServer() != null) DOWNED_AT.put(e.getId(), e.getServer().getTicks());
        if (DOWNED_AT.size() > 1024) DOWNED_AT.clear();
        double hl = Math.hypot(v.x, v.z);
        if (hl > across) v = new Vec3d(v.x * across / hl, v.y, v.z * across / hl);
        v = new Vec3d(v.x, Math.min(v.y, up), v.z);
        if (e instanceof ServerPlayerEntity p) tell(p, KataNet.KNOCKDOWN, packVelocity(v));
        else if (e instanceof Dummy d) d.knockdown(v);
        else {
            e.setVelocity(v);
            e.velocityModified = true;
        }
    }

    /** Staggered: whatever they were throwing is gone and they can't act for a moment (ticks). */
    public static void stagger(Entity e, int ticks) {
        if (e instanceof ServerPlayerEntity p) tell(p, KataNet.STAGGER, ticks);
        else if (e instanceof Dummy d) {
            d.stagger(ticks);
            relayAround(d, KataNet.STAGGER, ticks); // everyone sees it reeling
        }
    }

    public static int packVelocity(Vec3d v) {
        int x = MathHelper.clamp((int) Math.round(v.x * 64) + 128, 0, 255), y = MathHelper.clamp((int) Math.round(v.y * 64) + 128, 0, 255), z = MathHelper.clamp((int) Math.round(v.z * 64) + 128, 0, 255);
        return x << 16 | y << 8 | z;
    }

    public static Vec3d unpackVelocity(int a) {
        return new Vec3d((((a >> 16) & 0xFF) - 128) / 64.0, (((a >> 8) & 0xFF) - 128) / 64.0, ((a & 0xFF) - 128) / 64.0);
    }

    /** What happens to a player's body in a fight goes to them and to everyone who can see them. */
    static void tell(Entity e, int kind, int a) {
        if (e instanceof LivingEntity) relayAround(e, kind, a); // dummies too (everyone sees their parries)
    }

    /** The guard packet: bit 0 up or down, bits 1-2 the side it was raised towards (for a parry). */
    static void guard(ServerPlayerEntity p, int packed) {
        if (juggled(p) && (packed & 1) != 0) return; // no guard up in the air string
        boolean on = (packed & 1) != 0;
        // A parry is only one reached for on purpose (raised while pressing a side), not the guard's
        // resting side.
        if (on && !GUARD.getOrDefault(p.getUuid(), false)) PARRY_SIDE.put(p.getUuid(), (packed & 8) != 0 ? (packed >> 1) & 3 : 0);
        Integer sideWas = GUARD_SIDE.put(p.getUuid(), on ? (packed >> 1) & 3 : 0);
        if (GUARD_SIDE.size() > 1024) GUARD_SIDE.clear();
        if (on && GUARD.getOrDefault(p.getUuid(), false)) {
            // Already up: only which way it's turned changed. Everyone sees the guard turn.
            if (sideWas == null || sideWas != ((packed >> 1) & 3)) relay(p, KataNet.GUARD, guardPacked(p));
            return;
        }
        if (PARRY_SIDE.size() > 1024) PARRY_SIDE.clear();
        guard(p, on);
    }

    static void guard(ServerPlayerEntity p, boolean on) {
        if (on && !GUARD.getOrDefault(p.getUuid(), false)) GUARD_AT.put(p.getUuid(), p.getServer().getTicks());
        GUARD.put(p.getUuid(), on);
        if (GUARD.size() > 1024) {
            GUARD.clear();
            GUARD_AT.clear();
        }
        relay(p, KataNet.GUARD, guardPacked(p));
    }

    /** The guard as everyone sees it: 1 up (| the side it's turned to << 1), 0 down. */
    static int guardPacked(ServerPlayerEntity p) {
        if (!GUARD.getOrDefault(p.getUuid(), false)) return 0;
        return 1 | GUARD_SIDE.getOrDefault(p.getUuid(), 0) << 1;
    }

    static void stance(ServerPlayerEntity p, int stance) {
        STANCE.put(p.getUuid(), MathHelper.clamp(stance, 0, 3));
        if (STANCE.size() > 1024) STANCE.clear();
        relay(p, KataNet.STANCE, MathHelper.clamp(stance, 0, 3));
    }

    /**
     * A strike is on its way (thrown, not landed yet): anyone it's aimed at can see it coming. The
     * training dummies use this to try to get their guard up in time.
     */
    static void windup(ServerPlayerEntity p, int packed, int target) {
        int id = packed & 0xFF;
        if (id >= MOVES.length) return;
        Move m = MOVES[id];
        // Winding up: open to a counter until the strike goes out.
        WINDING.put(p.getUuid(), p.getServer().getTicks() + Math.round(m.contact() * 20) + 2);
        if (WINDING.size() > 1024) WINDING.clear();
        Entity e = target >= 0 ? p.getWorld().getEntityById(target) : null;
        if (!(e instanceof Dummy)) {
            // Whoever's in front, in reach.
            Vec3d look = Vec3d.fromPolar(0, p.getYaw());
            double best = REACH + 1;
            for (Dummy d : p.getWorld().getEntitiesByClass(Dummy.class, p.getBoundingBox().expand(REACH + 1), x -> true)) {
                Vec3d to = d.getPos().subtract(p.getPos());
                double dist = to.length();
                if (dist < best && (to.x * look.x + to.z * look.z) / Math.max(1e-3, dist) > 0.4) {
                    best = dist;
                    e = d;
                }
            }
        }
        if (e instanceof Dummy d) d.anticipate(p, m, Math.round(m.contact() * 20), (packed & 1 << 8) != 0);
        aimAt(p, target >= 0 ? p.getWorld().getEntityById(target) : e);
        // Everyone watching sees it start (the load-up is the tell), not only when it lands.
        relay(p, KataNet.WINDUP, packed);
    }

    /** A heavy being charged (1) or let go of (0): everyone sees the wind-up building. */
    static void charge(ServerPlayerEntity p, int on) {
        if (juggled(p)) return;
        // Charging, and through the swing after it: armoured against light strikes.
        ARMOUR_UNTIL.put(p.getUuid(), on != 0 ? Integer.MAX_VALUE : p.getServer().getTicks() + 14);
        if (ARMOUR_UNTIL.size() > 1024) ARMOUR_UNTIL.clear();
        relay(p, KataNet.CHARGE, on != 0 ? 1 : 0);
    }

    private static final Map<UUID, Integer> ARMOUR_UNTIL = new HashMap<>();

    /** Mid-heavy (charging it or throwing it): lights don't stop it. */
    /** Counters read: the one countering -> {the attacker they read, until (server tick)}. */
    private static final Map<UUID, int[]> COUNTERS = new HashMap<>();

    /**
     * A player read someone winding a strike up at them and pressed to counter it: if that one really is
     * winding up close by, the strike is met (a parry, whichever way it comes) when it arrives, and the
     * counter strike after it is theirs. Costs a little breath.
     */
    static void counterReady(ServerPlayerEntity p, int attacker) {
        Entity a = p.getWorld().getEntityById(attacker);
        if (!(a instanceof LivingEntity la) || la == p || la.squaredDistanceTo(p) > 5.5 * 5.5 || !windingUp(la)) return;
        int now = p.getServer().getTicks();
        COUNTERS.put(p.getUuid(), new int[] {attacker, now + 18});
        if (COUNTERS.size() > 512) COUNTERS.clear();
        setPoise(p, poise(p) - 0.06f);
    }

    private static boolean countered(LivingEntity victim, Entity by) {
        int[] c = COUNTERS.get(victim.getUuid());
        if (c == null || victim.getServer() == null) return false;
        if (victim.getServer().getTicks() > c[1]) {
            COUNTERS.remove(victim.getUuid());
            return false;
        }
        if (c[0] != by.getId()) return false;
        COUNTERS.remove(victim.getUuid());
        return true;
    }

    /** Who just parried, and until when their riposte is open (server tick). */
    private static final Map<UUID, Integer> RIPOSTE = new HashMap<>();

    /** The string each body's in: hits so far, the tick of the last, who's landing them. */
    private static final Map<UUID, int[]> COMBO = new HashMap<>();

    /** Players winding a strike up (heard as its wind-up), until its contact: open to a counter. */
    private static final Map<UUID, Integer> WINDING = new HashMap<>();

    /** In the wind-up of their own strike right now (a player's heard wind-up, a dummy's strike before contact). */
    static boolean windingUp(LivingEntity t) {
        if (t instanceof Dummy d) {
            int id = d.move();
            return id >= 0 && id < MOVES.length && d.moveAge() < Math.round(MOVES[id].contact() * 20);
        }
        if (!(t instanceof ServerPlayerEntity p)) return false;
        Integer u = WINDING.get(p.getUuid());
        return u != null && p.getServer().getTicks() <= u;
    }

    static boolean armoured(LivingEntity t) {
        if (!(t instanceof ServerPlayerEntity p)) return false;
        Integer u = ARMOUR_UNTIL.get(p.getUuid());
        return u != null && p.getServer().getTicks() <= u;
    }

    /**
     * A player's game saw a knocked-down dummy's body come to rest here (packed offset from where the
     * dummy is): it gets up there, not back where it was hit.
     */
    static void dummyRest(ServerPlayerEntity p, int entity, int packed, boolean resting) {
        if (!(p.getWorld().getEntityById(entity) instanceof Dummy d) || d.squaredDistanceTo(p) > 32 * 32) return;
        double dx = ((packed >> 20) << 20 >> 20) / 100.0, dz = (((packed >> 8) & 0xFFF) << 20 >> 20) / 100.0, dy = ((byte) (packed & 0xFF)) / 20.0;
        d.settleAt(d.getPos().add(dx, dy, dz), resting);
    }

    public static int packOffset(double dx, double dy, double dz) {
        int x = MathHelper.clamp((int) Math.round(dx * 100), -2047, 2047) & 0xFFF, z = MathHelper.clamp((int) Math.round(dz * 100), -2047, 2047) & 0xFFF;
        int y = MathHelper.clamp((int) Math.round(dy * 20), -127, 127) & 0xFF;
        return x << 20 | z << 8 | y;
    }

    /**
     * A strike thrown at target (an entity id, or -1 for none in reach). packed:
     *  - move id: bits 0-7
     *  - right limb: bit 8
     *  - heavy power, in percent: bits 9-15
     *  - the body part it lands on: bits 16-17
     * Checked, then landed.
     */
    static void strike(ServerPlayerEntity p, int packed, int target) {
        int id = packed & 0xFF;
        if (id >= MOVES.length || !p.isAlive() || p.isSpectator()) return;
        if (juggled(p)) return; // hanging helpless in someone's air string
        int[] md = KataNet.MODES.get(p.getUuid());
        if (md != null && md[0] == KataNet.SPLATTED) return; // stuck stunned against a wall
        Move m = MOVES[id];
        boolean atPlayer = target >= 0 && p.getWorld().getEntityById(target) instanceof ServerPlayerEntity;
        float power = m.heavy() ? MathHelper.clamp(((packed >> 9) & 0x7F) / 100f, 0.3f, 1f) : 1f;
        int now = p.getServer().getTicks();
        Integer last = LAST.get(p.getUuid());
        // A new strike only once the last has nearly run its course; the later hits of the same move
        // (a flurry, a one-two) come as fast as the move throws them, but never more of them than it has.
        Integer lastId = LAST_ID.get(p.getUuid()), lastStart = LAST_START.get(p.getUuid());
        boolean sameMove = lastId != null && lastId == id && lastStart != null && now - lastStart < Math.round(m.length() * 20) + 2;
        if (sameMove) {
            int n = LAST_HITS.merge(p.getUuid(), 1, Integer::sum);
            if (n > m.hits()) {
                dbg(p, 1, n);
                return;
            }
        } else {
            if (last != null && now - last < 2) {
                dbg(p, 1, now - last); // faster than any string allows
                return;
            }
            // (Both are heard at their contact, not their start: the soonest the next can land is the rest of
            // the last one after its contact plus this one's own wind-up, with room for the network's jitter.
            // Timed from the last one's start, a quick strike straight after a slow one was refused.)
            Move prev = lastId != null && lastId < MOVES.length ? MOVES[lastId] : null;
            int soonest = prev == null ? 0 : Math.round((prev.length() - prev.contactOf(0) + m.contactOf(0) * (m.heavy() ? 0.3f : 1)) * 20 * 0.6f) - 3;
            if (prev != null && lastStart != null && now - lastStart < soonest) {
                dbg(p, 2, now - lastStart);
                return;
            }
            // Heavies can't be chained one into the next: a beat between them (a string of them is spam).
            Integer lh = LAST_HEAVY.get(p.getUuid());
            if (m.heavy() && lh != null && now - lh < 18) { // (the client keeps 25 between their starts; heard at contact, less)
                dbg(p, 15, now - lh);
                return;
            }
            if (m.heavy()) LAST_HEAVY.put(p.getUuid(), now);
            LAST_ID.put(p.getUuid(), id);
            LAST_START.put(p.getUuid(), now);
            LAST_HITS.put(p.getUuid(), 1);
            if (LAST_ID.size() > 1024) {
                LAST_ID.clear();
                LAST_START.clear();
                LAST_HITS.clear();
            }
        }
        if (clashed(p)) {
            dbg(p, 3, 0); // met in a clash: this one never landed
            return;
        }
        LAST.put(p.getUuid(), now);
        WINDING.remove(p.getUuid()); // it's out: no longer winding up
        if (LAST.size() > 1024) LAST.clear();
        // Still reeling from a hit (a little slack for lag): nothing thrown lands.
        Integer fl = FLINCH_UNTIL.get(p.getUuid());
        if (fl != null && now < fl - 2) {
            dbg(p, 3, fl - now);
            return;
        }
        aimAt(p, target >= 0 ? p.getWorld().getEntityById(target) : null);
        relay(p, KataNet.STRIKE, packed);
        Meditation.stop(p); // a strike thrown ends any meditation
        if (target < 0 || guarding(p)) {
            dbg(p, target < 0 ? 4 : 5, 0);
            if (target < 0 && !guarding(p)) Walls.strike(p, m, power); // nobody there: a wall, maybe
            return;
        }
        Entity e = p.getWorld().getEntityById(target);
        if (!(e instanceof LivingEntity t) || !t.isAlive() || t == p) {
            dbg(p, 6, target);
            return;
        }
        // In reach (with some slack for lag) and somewhere in front.
        Vec3d eye = p.getEyePos();
        var b = t.getBoundingBox();
        Vec3d near = new Vec3d(MathHelper.clamp(eye.x, b.minX, b.maxX), MathHelper.clamp(eye.y, b.minY, b.maxY), MathHelper.clamp(eye.z, b.minZ, b.maxZ));
        // A downed dummy's body lies wherever it flew (its box may be elsewhere): judge by distance only.
        boolean lying = t instanceof Dummy dd && dd.down() > 0;
        double extra = m.from() == From.AIR && m.heavy() ? 1.6 : 0; // the smash comes down on whoever's under you
        // A body flying (knocked on through the air, juggled): the striker saw it a few ticks back along its way.
        Vec3d tv = t.getPos().subtract(t.prevX, t.prevY, t.prevZ);
        extra += Math.min(1.5, tv.length() * 3);
        // ...and the striker flying too (the server has them where they were a ping ago, not where they struck from).
        Vec3d pv = p.getPos().subtract(p.prevX, p.prevY, p.prevZ);
        extra += Math.min(1.8, pv.length() * 3);
        if (eye.distanceTo(near) > (lying ? 7 : REACH + (m.leg() ? KICK_EXTRA : 0) + 0.6 + extra)) { // a little slack for lag
            dbg(p, 7, (int) Math.round(eye.distanceTo(near) * 100));
            return;
        }
        Vec3d to = t.getPos().subtract(p.getPos());
        Vec3d look = Vec3d.fromPolar(0, p.getYaw());
        double len = Math.hypot(to.x, to.z);
        // Anywhere a limb really reached them counts (behind too): the touch was judged on the striker's side.
        Part part = Part.values()[Math.min(3, (packed >> 16) & 0x3)];
        strikeRight = (packed & 1 << 8) != 0;
        // The launcher (space held with it, planted): an uppercut or a rising kick that sends them up.
        kickingOff = (packed & 1 << 21) != 0 && m.from() == From.AIR;
        launching = (packed & 1 << 20) != 0 && (m.path() == Path.UPPER || m.path() == Path.FRONT_KICK) && m.from() != From.AIR && p.isOnGround();
        int geo = (packed >> 18) & 3;
        strikeSide = geo == 2 ? 1 : geo == 1 ? -1 : 0;
        try {
            boolean landed = land(p, t, m, power, part, look, p.getDamageSources().playerAttack(p));
            int code = dealt ? (invulnerableNote ? 14 : 0) : t instanceof ServerPlayerEntity vp && vp.isCreative() ? 9 : refusal != 0 ? refusal : landed ? 13 : 8;
            dbg(p, code, Math.round(t.getHealth() * 10));

        } finally {
            strikeRight = null;
            strikeSide = 0;
            launching = false;
            kickingOff = false;
        }
    }

    /** Players who asked to see why their strikes land or don't (/kdebug). */
    private static final java.util.Set<UUID> DEBUG = new java.util.HashSet<>();

    static void debug(ServerPlayerEntity p, boolean on) {
        if (on) DEBUG.add(p.getUuid());
        else DEBUG.remove(p.getUuid());
    }

    /** Tell the striker what became of a strike at a player, whether or not they're debugging. */
    private static void report(ServerPlayerEntity p, int code, int value) {
        if (!DEBUG.contains(p.getUuid()) && ServerPlayNetworking.canSend(p, KataNet.FightOf.ID))
            ServerPlayNetworking.send(p, new KataNet.FightOf(p.getId(), KataNet.DEBUG, code | (Math.max(0, Math.min(0xFFFFFF, value)) << 4)));
    }

    /** Tell a debugging player what became of their strike (a code, and a number for it). */
    private static void dbg(ServerPlayerEntity p, int code, int value) {
        if (DEBUG.contains(p.getUuid()) && ServerPlayNetworking.canSend(p, KataNet.FightOf.ID))
            ServerPlayNetworking.send(p, new KataNet.FightOf(p.getId(), KataNet.DEBUG, code | (Math.max(0, Math.min(0xFFFFFF, value)) << 4)));
    }

    /** A strike landing (from a player or a dummy): damage by part, guard, parry, knockback, launch, knockdown. */
    /** A strike landed with this limb (right or left): the side it comes in on, for the guard, is the limb's. */
    static boolean land(LivingEntity by, LivingEntity t, Move m, float power, Part part, Vec3d look, net.minecraft.entity.damage.DamageSource src, boolean rightLimb) {
        Boolean was = strikeRight;
        strikeRight = rightLimb;
        try {
            return land(by, t, m, power, part, look, src);
        } finally {
            strikeRight = was;
        }
    }

    static boolean land(LivingEntity by, LivingEntity t, Move m, float power, Part part, Vec3d look, net.minecraft.entity.damage.DamageSource src) {
        if (Meditation.untouchable(t)) return false; // settled in meditation: nothing touches them
        // Every blow carries them the way it was travelling when it met them (see drive).
        // (In the air the string keeps them in front of you, driven straight on: no sliding off to a side.)
        if (m.from() != From.AIR) look = drive(m, look, strikeRight == null || strikeRight);
        Meditation.combat(by);
        Meditation.combat(t);
        if (clashes(by, t, m)) {
            clash(by, t, m);
            return false;
        }
        float dmg = DAMAGE_SCALE * m.damage() * (m.heavy() ? 0.5f + 0.5f * power : 1) * part.share * Injuries.strikeScale(by, m.leg())
            * baseOf(by).power() / Math.max(0.5f, baseOf(t).sturdiness()); // the styles they fight in
        // Caught winding up their own strike (stepping into it, the guard open): a counter hit. It lands harder,
        // rocks them longer, and whatever they were throwing is gone.
        Integer rip = RIPOSTE.remove(by.getUuid());
        boolean riposte = rip != null && by.getServer() != null && by.getServer().getTicks() <= rip;
        boolean counter = (windingUp(t) || riposte) && !guarding(t) && !armoured(t);
        // A string: each hit more in it does a little less (to half at most), so a fight is won over many
        // exchanges, not one long string. Strings end after a beat without a hit.
        int now0 = t.getServer() == null ? 0 : t.getServer().getTicks();
        int[] cs = COMBO.get(t.getUuid());
        if (cs == null || now0 - cs[1] > 30 || cs[2] != by.getId()) cs = new int[] {0, now0, by.getId()};
        int inString = cs[0];
        dmg *= Math.max(0.5f, 1 - 0.08f * inString);
        if (counter) {
            dmg *= 1.3f;
            WINDING.remove(t.getUuid());
            if (by instanceof ServerPlayerEntity sp && ServerPlayNetworking.canSend(sp, KataNet.FightOf.ID))
                ServerPlayNetworking.send(sp, new KataNet.FightOf(t.getId(), KataNet.COUNTER, 0));
            afterStop(t, 0, () -> flinch(t, m.heavy() ? 22 : 14));
        }
        // The weight behind it: stepping in (the body moving into them) lands harder, backing off softer;
        // and a fighter out of breath hits softer (no legs, no hips in it).
        {
            Vec3d fl = new Vec3d(look.x, 0, look.z);
            double closing = fl.lengthSquared() < 1e-6 ? 0 : by.getPos().subtract(by.prevX, by.prevY, by.prevZ).dotProduct(fl.normalize());
            dmg *= (float) (1 + MathHelper.clamp(closing * 1.2, -0.15, 0.25));
            dmg *= 0.75f + 0.25f * Math.min(1, poise(by) * 2);
        }
        // A light into someone throwing a heavy: they take it (a little less) and keep going.
        boolean tanked = !m.heavy() && armoured(t);
        if (tanked) dmg *= 0.75f;
        t.timeUntilRegen = 0; // strings land: no invulnerability gap between hits
        breaking = m.heavy() && power >= 0.98f;
        striking = m;
        strikingPart = part;
        boolean hit;
        kataRefused = false;
        refusal = 0;
        invulnerableNote = false;
        try {
            hit = t.damage(src, dmg);
            // A fighter's strike that really touched another player: the game's PvP and team rules
            // don't get a say (they turned every player hit away). Creative and spectators stay untouchable.
            if (!hit && !kataRefused && t instanceof ServerPlayerEntity victim && by instanceof ServerPlayerEntity && !victim.isCreative() && !victim.isSpectator()
                && victim.isAlive() && !guarding(victim)) {
                var key = net.minecraft.registry.RegistryKey.of(net.minecraft.registry.RegistryKeys.DAMAGE_TYPE, net.minecraft.util.Identifier.of(KataCore.ID, "strike"));
                var type = t.getWorld().getRegistryManager().get(net.minecraft.registry.RegistryKeys.DAMAGE_TYPE).getEntry(key);
                net.minecraft.entity.damage.DamageSource own = type.isPresent() ? new net.minecraft.entity.damage.DamageSource(type.get()) : t.getDamageSources().generic();
                t.timeUntilRegen = 0;
                hit = t.damage(own, dmg);
                if (!hit && !kataRefused) {
                    // Still turned away (Minecraft thinks they can't be hurt right now: a teleport, a join,
                    // an invulnerable flag): the touch was real, so the health comes off directly.
                    if (victim.isInvulnerableTo(own)) invulnerableNote = true;
                    float left = victim.getHealth() - dmg;
                    if (left > 0) victim.setHealth(left);
                    else if (spare.test(victim)) victim.setHealth(1); // a bout: knocked out, not killed
                    else {
                        victim.setHealth(0);
                        victim.onDeath(own);
                    }
                    victim.timeUntilRegen = 10;
                    victim.hurtTime = victim.maxHurtTime = 10;
                    t.getWorld().sendEntityDamage(victim, own); // the hurt flash and sound, as for any hit
                    hit = true;
                }
                if (hit) t.setAttacker(by);
            }
        } finally {
            breaking = false;
            striking = null;
            strikingPart = null;
        }
        dealt = hit;
        if (hit) Injuries.struck(t, part, power, m.heavy());
        // The finishing blow (a death, or a bout's knockout): the moment held for both of them (the world slows,
        // K.O.), and a dead body sent the way the blow drove it, as hard as it was thrown.
        boolean finished = hit && (t.isDead() || t.getHealth() <= 0 || (t.getHealth() <= 1.01f && spare.test(t)));
        if (finished) {
            tell(by, KataNet.FINISH, t.getId());
            tell(t, KataNet.FINISH, t.getId());
            if (t.isDead() || t.getHealth() <= 0) {
                Vec3d fl = new Vec3d(look.x, 0, look.z);
                if (fl.lengthSquared() > 1e-6) fl = fl.normalize();
                t.setVelocity(fl.multiply(0.55 + 0.5 * (m.heavy() ? power : 0.4f)).add(0, 0.28 + m.lift() * 0.4, 0));
                t.velocityModified = true;
                t.getWorld().playSound(null, t.getX(), t.getY(), t.getZ(), SoundEvents.ENTITY_PLAYER_ATTACK_CRIT, SoundCategory.PLAYERS, 1f, 0.6f);
                return true;
            }
        }
        // A creative-mode player takes no damage, but still feels the hit (unless it was blocked).
        if (!hit && !(t instanceof net.minecraft.entity.player.PlayerEntity pl && pl.isCreative() && !guarding(t))) return false;
        // Coming in at speed (charging down on them): the run goes into the blow.
        Vec3d flatLook = new Vec3d(look.x, 0, look.z);
        double charge = flatLook.lengthSquared() < 1e-6 ? 0 : Math.max(0, by.getPos().subtract(by.prevX, by.prevY, by.prevZ).dotProduct(flatLook.normalize()));
        boolean downing = m.heavy() ? power >= 0.75f || (charge > 0.2 && power >= 0.35f) : m.knockdown() || (charge > 0.3 && m.push() > 0);
        // Just put down and getting up: not put straight back down (no keeping someone on the floor).
        boolean downs = !tanked && m.from() != From.AIR && downing && !justDowned(t, 70);
        for (Landed l : LANDED) l.landed(by, t, m, part, power, downs);
        // A fight is loud: anyone watching nearby hears the blow (and who threw it).
        if (by instanceof ServerPlayerEntity sp) Awareness.noise(sp, m.heavy() ? 14 : 9, m.heavy() ? 0.6f : 0.35f);
        // The hit's reaction, for everyone to see: where it landed, what kind of strike, from which side.
        Vec3d from = by.getPos().subtract(t.getPos());
        double ty = Math.toRadians(t.getYaw());
        // The side it comes in on: from the limb that threw it (a right hand lands on their left), not
        // from where the striker happened to stand (a straight jab from dead ahead could read either way).
        // (Well round to one side, it's that side: the same rule the guard uses.)
        double fl = Math.max(1e-3, Math.hypot(from.x, from.z)), sideOnR = (from.x * -Math.cos(ty) + from.z * -Math.sin(ty)) / fl;
        boolean fromRight = strikeSide != 0 ? strikeSide > 0 : Math.abs(sideOnR) > 0.5 || strikeRight == null ? sideOnR > 0 : !strikeRight;
        // How charged a heavy was (0 barely, 1 half, 2 well): the impact frame it gets.
        int tier = !m.heavy() ? 0 : power < 0.4f ? 0 : power < 0.8f ? 1 : 2;
        int react = part.ordinal() | m.path().ordinal() << 2 | (fromRight ? 1 << 7 : 0) | (m.heavy() ? 1 << 8 : 0) | tier << 9;
        relayAround(t, KataNet.HIT, react);
        if (tanked) {
            t.getWorld().playSound(null, t.getX(), t.getY(), t.getZ(), SoundEvents.ENTITY_PLAYER_ATTACK_WEAK, SoundCategory.PLAYERS, 0.8f, 0.8f);
            Vec3d tv = t.getVelocity();
            t.setVelocity(tv.x * 0.2, Math.min(tv.y, 0.05), tv.z * 0.2); // Minecraft's own knockback taken back out
            t.velocityModified = true;
            return true; // no flinch, no push: the heavy goes on
        }
        // Hitstun: long enough for the attacker's next strike in the string to arrive first.
        int stop = stopTicks(m, power);
        int stun = Math.round(m.length() * 20 * 0.85f) + (m.heavy() ? 6 : 3) + stop;
        // The longer the string, the less each hit holds them (they come back into it): no endless strings.
        stun = Math.max(stop + 3, Math.round(stun * Math.max(0.55f, 1 - 0.06f * inString)));
        flinch(t, stun);
        // The string counted: the striker sees how many have gone in.
        cs[0] = inString + 1;
        cs[1] = now0;
        COMBO.put(t.getUuid(), cs);
        if (COMBO.size() > 1024) COMBO.clear();
        if (cs[0] >= 3 && by instanceof ServerPlayerEntity sp && ServerPlayNetworking.canSend(sp, KataNet.FightOf.ID))
            ServerPlayNetworking.send(sp, new KataNet.FightOf(t.getId(), KataNet.COMBO, cs[0]));
        if (by instanceof Dummy d) d.hitStop(stop); // its strike holds where it met, as a player's does
        // In the air: hits keep them up there (a juggle); the held one smashes them into the ground.
        // The striker's own momentum (where they really went this tick): a body coming in fast carries the
        // one it hits on with it.
        Vec3d mom = by.getPos().subtract(by.prevX, by.prevY, by.prevZ);
        double momH = Math.hypot(mom.x, mom.z);
        if (launching && t.isOnGround()) {
            launch(by, t, look);
            t.getWorld().playSound(null, t.getX(), t.getY(), t.getZ(), SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK, SoundCategory.PLAYERS, 0.9f, 1.2f);
            return true;
        }
        if (m.from() == From.AIR) {
            if (m.heavy() && m.path() == Path.DROPKICK) {
                // Both feet into them at flying speed: they go the way it was going, off their feet.
                Vec3d along = momH > 0.1 ? new Vec3d(mom.x / momH, 0, mom.z / momH) : new Vec3d(look.x, 0, look.z).normalize();
                double sp = Math.max(0.7, momH * 1.5) * might(by);
                Vec3d kv = along.multiply(sp).add(0, 0.3 + Math.max(0, -mom.y) * 0.2, 0);
                afterStop(t, stop, () -> knockdown(t, kv, 0.6 + sp, 0.5));
            } else if (m.heavy()) smash(by, t, look);
            else if (kickingOff) {
                // The kick-off: out of the string, driven away (a body length or two), down onto the ground there.
                release(t);
                Vec3d away = new Vec3d(look.x, 0, look.z);
                if (away.lengthSquared() > 1e-4) away = away.normalize();
                Vec3d kv = away.multiply(0.95).add(0, 0.22, 0);
                afterStop(t, stop, () -> knockdown(t, kv, 1.1, 0.4));
                // The string's last blow: the moment hangs, for the two of them and everyone watching close.
                relayAround(t, KataNet.FREEZE, 6 | 256);
                relayAround(by, KataNet.FREEZE, 6);
            } else juggle(by, t, look);
            t.getWorld().playSound(by instanceof net.minecraft.entity.player.PlayerEntity bpl ? bpl : null, t.getX(), t.getY(), t.getZ(), SoundEvents.ENTITY_PLAYER_ATTACK_STRONG, SoundCategory.PLAYERS, 0.9f, 1.1f + t.getRandom().nextFloat() * 0.2f);
            return true;
        }
        float shove = m.push() * (m.heavy() ? 0.6f + 0.6f * power : 1) * might(by);
        // Heavies push people back across the ground, harder the longer they were held; only a full hold
        // puts them down.
        boolean down = downing;
        final float sh = shove;
        if (down) {
            // Sent flying: a couple of body lengths from a standing blow, much further off a run.
            // A full heavy launches them: off their feet and flying, limp, the way it drove (a fully held one
            // a good few body lengths).
            double full = m.heavy() ? Math.max(0, (power - 0.7) / 0.3) : 0;
            Vec3d kv = look.multiply(sh * 1.25 + 0.3 + 0.55 * full + charge * 1.4).add(0, 0.3 + 0.2 * full + m.lift() * 0.6 + charge * 0.3, 0);
            afterStop(t, stop, () -> knockdown(t, kv, 0.95 + 0.6 * full + charge * 1.4, 0.75));
        } else {
            // A light hit doesn't push anyone away: it snaps the body (the reaction) and roots them there for
            // the hitstun, so the next strike in the string finds them where they stood. A heavy pushes them
            // back across the ground once the hit-stop lets go, harder the longer it was held. Only
            // knockdowns send anyone flying.
            Vec3d flat = new Vec3d(look.x, 0, look.z);
            double k = m.heavy() ? 0.5 + 0.6 * power : 0.22; // a light: a step back, still in range (the striker follows in)
            float lift0 = m.lift() > 0 ? m.lift() * (m.heavy() ? 0.6f + 0.6f * power : 1) : 0;
            // An uppercut under the chin rocks them up onto their toes (a little air under the heels).
            final float lift = m.path() == Path.UPPER && part == Part.HEAD ? Math.max(lift0, m.heavy() ? 0.2f : 0.12f) : lift0;
            // Coming in at speed, the body takes some of it with the blow (a light carries them a step; a
            // heavy, a good way), on the line the striker was moving.
            double carry = momH > 0.25 ? (momH - 0.15) * (m.heavy() ? 0.7 : 0.3) : 0;
            Vec3d carryDir = momH > 1e-3 ? new Vec3d(mom.x / momH, 0, mom.z / momH) : Vec3d.ZERO;
            afterStop(t, stop, () -> {
                if (flat.lengthSquared() > 1e-4) shove(t, flat.normalize(), sh * k);
                if (carry > 0) shove(t, carryDir, carry);
                if (lift > 0) {
                    t.addVelocity(0, lift, 0);
                    t.velocityModified = true;
                }
            });
        }
        t.getWorld().playSound(by instanceof net.minecraft.entity.player.PlayerEntity bpl ? bpl : null, // (whoever threw it heard it land already)
            t.getX(), t.getY(), t.getZ(),
            m.heavy() || down ? SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK : SoundEvents.ENTITY_PLAYER_ATTACK_STRONG,
            SoundCategory.PLAYERS, 0.9f, ((m.heavy() ? 0.75f : 1f) + t.getRandom().nextFloat() * 0.2f)
                * (part == Part.HEAD ? 1.15f : part == Part.TORSO ? 0.85f : part == Part.LEG ? 0.95f : 1.05f)); // a crack to the head, a thud to the body
        if (part == Part.TORSO && (m.heavy() || down)) // the wind knocked out of them
            t.getWorld().playSound(null, t.getX(), t.getY() + 1, t.getZ(), SoundEvents.ENTITY_PLAYER_HURT, SoundCategory.PLAYERS, 0.35f, 0.7f);
        return true;
    }

    /** Told of every strike that lands on a body (not blocked): who, on whom, what, where, how hard, whether it put them down. */
    public interface Landed {
        void landed(LivingEntity by, LivingEntity t, Move m, Part part, float power, boolean down);
    }

    public static final java.util.List<Landed> LANDED = new java.util.ArrayList<>();
    /** Bodies a finishing strike must not kill (a tournament bout): left on one health instead. */
    public static java.util.function.Predicate<LivingEntity> spare = e -> false;

    /** Something to do once a hit-stop is over (the push of the blow), at a server tick. */
    private record Later(LivingEntity e, int at, Runnable run) { }

    private static final java.util.List<Later> AFTER_STOP = new java.util.ArrayList<>();

    /**
     * The hit-stop (server ticks): both bodies hold where the strike met before anything moves, a beat for
     * a light, longer the more a heavy was held. The same as the clients show (Fight.stopOf).
     */
    static int stopTicks(Move m, float power) {
        return !m.heavy() ? 1 : power >= 0.8f ? 4 : power >= 0.4f ? 3 : 2;
    }

    /** Push the struck one after the hit-stop: held still through it, then the blow carries them. */
    private static void afterStop(LivingEntity t, int ticks, Runnable r) {
        var server = t.getServer();
        if (server == null || ticks <= 0) {
            r.run();
            return;
        }
        Vec3d v = t.getVelocity();
        t.setVelocity(0, Math.min(v.y, 0), 0);
        t.velocityModified = true;
        if (AFTER_STOP.size() > 512) AFTER_STOP.clear();
        AFTER_STOP.add(new Later(t, server.getTicks() + ticks, r));
    }

    /** Tell everyone who can see e (and e itself, if a player) about something that happened to it. */
    public static void relayAround(Entity e, int kind, int value) {
        if (e.getWorld().isClient) return;
        for (ServerPlayerEntity o : PlayerLookup.tracking(e)) {
            if (ServerPlayNetworking.canSend(o, KataNet.FightOf.ID)) ServerPlayNetworking.send(o, new KataNet.FightOf(e.getId(), kind, value));
        }
        if (e instanceof ServerPlayerEntity sp && ServerPlayNetworking.canSend(sp, KataNet.FightOf.ID)) ServerPlayNetworking.send(sp, new KataNet.FightOf(e.getId(), kind, value));
    }

    /** Held up in an air string (lifted, tethered): not a fall. */
    /** Knocked up and held in someone's air string: no strikes, guard, dodge or charge of their own until it ends. */
    public static boolean juggled(LivingEntity e) {
        return FLOAT_UNTIL.containsKey(e.getUuid()) || TETHER.containsKey(e.getUuid());
    }

    static boolean airHeld(UUID id) {
        return FLOAT_UNTIL.containsKey(id) || TETHER.containsKey(id);
    }

    /** Tell everyone watching who this strike goes at (so their limb meets that body on every screen). */
    private static void aimAt(ServerPlayerEntity p, Entity t) {
        boolean ok = t instanceof LivingEntity && t != p && t.isAlive() && t.squaredDistanceTo(p) < 8 * 8;
        relay(p, KataNet.AIM_AT, ok ? t.getId() : -1);
    }

    /** The last of each lasting state a player's game told us (flying, gait, breath), for anyone who starts watching them. */
    private static final Map<java.util.UUID, Map<Integer, Integer>> LASTING = new HashMap<>();

    /** A lasting state of theirs: relayed to everyone watching now, and kept for whoever comes into view later. */
    /** The last of a lasting state this player's game said (0 if none). */
    public static int lasting(ServerPlayerEntity p, int kind) {
        Map<Integer, Integer> m = LASTING.get(p.getUuid());
        return m == null ? 0 : m.getOrDefault(kind, 0);
    }

    static void remember(ServerPlayerEntity p, int kind, int value) {
        LASTING.computeIfAbsent(p.getUuid(), u -> new HashMap<>()).put(kind, value);
        if (LASTING.size() > 1024) LASTING.clear();
        relay(p, kind, value);
    }

    static void relay(ServerPlayerEntity p, int kind, int value) {
        for (ServerPlayerEntity o : PlayerLookup.tracking(p)) {
            if (o != p && ServerPlayNetworking.canSend(o, KataNet.FightOf.ID)) ServerPlayNetworking.send(o, new KataNet.FightOf(p.getId(), kind, value));
        }
    }
}
