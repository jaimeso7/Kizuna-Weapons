package net.pglol.kata.api;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.WorldSavePath;
import net.pglol.kata.KataCore;
import net.pglol.kata.KataNet;

/**
 * Each player's powers and skills, on the server: their skill points, the rank of each ability, the
 * actives in their four slots, their level (for abilities that need one), and cooldowns. Saved with the
 * world ({@code kata_skills/<uuid>.json}) and sent to the player whenever it changes. Addons use it
 * through KataApi (points, grant, rank, level, onUse).
 */
public final class Skills {
    private Skills() {}

    public static final int SLOTS = 4;

    static final class State {
        int points, level;
        Map<String, Integer> ranks = new HashMap<>();
        String[] slots = new String[SLOTS];
        transient Map<String, Long> ready = new HashMap<>();
    }

    private static final Map<UUID, State> STATES = new HashMap<>();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** Players just joined, and the tick to send them their skills on (once their game is listening). */
    private static final Map<UUID, Integer> TO_SYNC = new HashMap<>();

    static void register() {
        ServerPlayConnectionEvents.JOIN.register((h, sender, server) -> {
            STATES.remove(h.player.getUuid());
            TO_SYNC.put(h.player.getUuid(), server.getTicks() + 20);
        });
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (TO_SYNC.isEmpty()) return;
            TO_SYNC.entrySet().removeIf(en -> {
                if (server.getTicks() < en.getValue()) return false;
                ServerPlayerEntity p = server.getPlayerManager().getPlayer(en.getKey());
                if (p != null) sync(p);
                return true;
            });
        });
        ServerPlayConnectionEvents.DISCONNECT.register((h, server) -> STATES.remove(h.player.getUuid()));
    }

    private static Path file(ServerPlayerEntity p) {
        return p.getServer().getSavePath(WorldSavePath.ROOT).resolve("kata_skills").resolve(p.getUuid() + ".json");
    }

    static State of(ServerPlayerEntity p) {
        State s = STATES.get(p.getUuid());
        if (s != null) return s;
        s = new State();
        try {
            Path f = file(p);
            if (Files.exists(f)) {
                State got = GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), State.class);
                if (got != null) {
                    s = got;
                    if (s.ranks == null) s.ranks = new HashMap<>();
                    if (s.slots == null || s.slots.length != SLOTS) s.slots = new String[SLOTS];
                    s.ready = new HashMap<>();
                }
            }
        } catch (Exception e) {
            KataCore.LOG.error("Couldn't read {}'s skills", p.getName().getString(), e);
        }
        STATES.put(p.getUuid(), s);
        return s;
    }

    private static void save(ServerPlayerEntity p, State s) {
        try {
            Path f = file(p);
            Files.createDirectories(f.getParent());
            Files.writeString(f, GSON.toJson(s), StandardCharsets.UTF_8);
        } catch (Exception e) {
            KataCore.LOG.error("Couldn't save {}'s skills", p.getName().getString(), e);
        }
    }

    private static void tell(ServerPlayerEntity p, int kind, int a) {
        if (ServerPlayNetworking.canSend(p, KataNet.FightOf.ID)) ServerPlayNetworking.send(p, new KataNet.FightOf(p.getId(), kind, a));
    }

    /** Everything, to the player (on joining). */
    static void sync(ServerPlayerEntity p) {
        State s = of(p);
        tell(p, KataNet.SKILL_RESET, 0);
        tell(p, KataNet.SKILL_POINTS, s.points);
        tell(p, KataNet.SKILL_LEVEL, s.level);
        for (var en : s.ranks.entrySet()) {
            int i = KataApi.abilityIndex(en.getKey());
            if (i >= 0 && en.getValue() > 0) tell(p, KataNet.SKILL_RANK, i << 8 | Math.min(255, en.getValue()));
        }
        for (int k = 0; k < SLOTS; k++) {
            int i = KataApi.abilityIndex(s.slots[k]);
            tell(p, KataNet.SKILL_SLOT, k << 16 | (i + 1));
        }
    }

    // ---- for addons (through KataApi) ----

    static int points(ServerPlayerEntity p) {
        return of(p).points;
    }

    static void givePoints(ServerPlayerEntity p, int n) {
        State s = of(p);
        s.points = Math.max(0, s.points + n);
        save(p, s);
        tell(p, KataNet.SKILL_POINTS, s.points);
    }

    static int level(ServerPlayerEntity p) {
        return of(p).level;
    }

    static void setLevel(ServerPlayerEntity p, int level) {
        State s = of(p);
        s.level = Math.max(0, level);
        save(p, s);
        tell(p, KataNet.SKILL_LEVEL, s.level);
    }

    static int rank(ServerPlayerEntity p, String id) {
        return of(p).ranks.getOrDefault(id, 0);
    }

    static void setRank(ServerPlayerEntity p, String id, int rank) {
        Ability a = KataApi.ability(id);
        if (a == null) return;
        State s = of(p);
        int r = Math.max(0, Math.min(a.maxRank(), rank));
        if (r == 0) s.ranks.remove(id);
        else s.ranks.put(id, r);
        if (r == 0) for (int k = 0; k < SLOTS; k++) if (id.equals(s.slots[k])) s.slots[k] = null;
        save(p, s);
        tell(p, KataNet.SKILL_RANK, KataApi.abilityIndex(id) << 8 | r);
    }

    /** Whether everything an ability needs is there (what it requires, the level). */
    static boolean ready(ServerPlayerEntity p, Ability a) {
        State s = of(p);
        if (s.level < a.level()) return false;
        for (String req : a.requires()) {
            String rid = req;
            int need = 1;
            int at = req.lastIndexOf('@');
            if (at > 0) {
                rid = req.substring(0, at);
                try {
                    need = Integer.parseInt(req.substring(at + 1));
                } catch (NumberFormatException ignored) {
                }
            }
            if (s.ranks.getOrDefault(KataApi.qualify(a.id(), rid), 0) < need) return false;
        }
        return true;
    }

    // ---- from the player ----

    /** Spend points on the next rank of an ability (one learned with points). */
    public static void learn(ServerPlayerEntity p, int index) {
        Ability a = KataApi.ability(index);
        if (a == null || !a.byPoints()) return;
        State s = of(p);
        int r = s.ranks.getOrDefault(a.id(), 0);
        if (r >= a.maxRank() || s.points < a.cost() || !ready(p, a)) return;
        s.points -= a.cost();
        s.ranks.put(a.id(), r + 1);
        save(p, s);
        tell(p, KataNet.SKILL_POINTS, s.points);
        tell(p, KataNet.SKILL_RANK, index << 8 | (r + 1));
        for (KataApi.AbilityLearned l : KataApi.LEARNED_HOOKS) l.learned(p, a, r + 1);
    }

    /** Put an active you've learned in a slot (index -1: empty it). */
    public static void slot(ServerPlayerEntity p, int slot, int index) {
        if (slot < 0 || slot >= SLOTS) return;
        State s = of(p);
        Ability a = index < 0 ? null : KataApi.ability(index);
        if (a != null && (!a.active() || s.ranks.getOrDefault(a.id(), 0) <= 0)) return;
        if (a != null) for (int k = 0; k < SLOTS; k++) if (a.id().equals(s.slots[k])) {
            s.slots[k] = null;
            tell(p, KataNet.SKILL_SLOT, k << 16);
        }
        s.slots[slot] = a == null ? null : a.id();
        save(p, s);
        tell(p, KataNet.SKILL_SLOT, slot << 16 | (a == null ? 0 : index + 1));
    }

    /** The key for a slot was pressed: the ability in it, if it's ready. */
    public static void use(ServerPlayerEntity p, int slot) {
        if (slot < 0 || slot >= SLOTS || p.isSpectator() || p.isDead()) return;
        State s = of(p);
        String id = s.slots[slot];
        Ability a = KataApi.ability(id);
        if (a == null) return;
        int r = s.ranks.getOrDefault(id, 0);
        if (r <= 0) return;
        long now = p.getServer().getTicks();
        Long ready = s.ready.get(id);
        if (ready != null && now < ready) return;
        KataApi.AbilityUse h = KataApi.USES.get(id);
        boolean used = h == null || h.use(p, r);
        if (!used) return;
        if (a.anim() != null) KataApi.play(p, a.anim());
        int cd = Math.round(a.cooldown() * 20);
        if (cd > 0) {
            s.ready.put(id, now + cd);
            tell(p, KataNet.SKILL_COOL, slot << 16 | Math.min(0xFFFF, cd));
        }
    }
}
