package net.pglol.katamod;

import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.pglol.kata.Dummy;
import net.pglol.kata.Fighting;
import net.pglol.kata.KataEntities;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Bouts on a mat: the Budokan's, and any event area marked out (see Arenas). The first one on a mat
 * chooses the bout on a setup card: the kind, who against (a challenger or bots), best of how many,
 * how long, and how good the bots are.
 *  - Shobu Sanbon (official): points, first to three, the referee calling fouls (below).
 *  - Ippon Shobu (sudden death): official rules, the first clean score wins.
 *  - Kenka (knockout): a free fight, first knocked out loses; out of the mat is only a reset.
 *  - Takedown: a free fight, the first to put the other down three times wins.
 *  - Oyama no Taisho (king of the hill): the rest line up at the mat's side; the king defends it against
 *    each in turn, first out of the mat (or knocked out) loses; a win is a point and the winner holds the
 *    mat. Most points when the time's up wins.
 *  - Gauntlet: bot after bot, each better than the last, until you're beaten; how many you got through.
 * Best of 3 or 5: each bout is a round; the first to take the majority wins the match.
 *
 * Every bout opens with the bow (rei). Nobody else walks on the mat while it's on (they're eased off
 * it). Fighters are walked to their marks, never snapped there.
 *
 * Scoring (official, as in real kumite, for clean strikes that land; a blocked one scores nothing):
 * Yuko (1) a punch, palm or elbow; Waza-ari (2) a kick to the body; Ippon (3) a kick to the head or a
 * strike that puts them down. Fouls: striking the legs or joints, the back of the head, after "Yame",
 * leaving the mat (jogai). Penalties: chukoku, keikoku and hansoku-chui (each a point to the other),
 * hansoku (disqualified).
 */
public final class Tournament {
    private Tournament() {}

    static final int WAIT_TICKS = 200, SETUP_TICKS = 40 * 20, LINE_WAIT = 10 * 20;

    enum Phase { IDLE, SETUP, WAITING, LINEUP, READY, FIGHT, BREAK, DONE }

    private static final List<Bout> BOUTS = new ArrayList<>();

    static void areasChanged() {
        List<Bout> keep = new ArrayList<>();
        for (Arenas.Area a : Arenas.all()) {
            Bout b = null;
            for (Bout o : BOUTS) if (o.area.name().equals(a.name()) && o.area.equals(a)) b = o;
            if (b == null) {
                for (Bout o : BOUTS) if (o.area.name().equals(a.name())) o.cleanup();
                b = new Bout(a);
            }
            keep.add(b);
        }
        for (Bout o : BOUTS) if (!keep.contains(o)) o.cleanup();
        BOUTS.clear();
        BOUTS.addAll(keep);
    }

    static void register() {
        if (BOUTS.isEmpty()) areasChanged();
        ServerTickEvents.END_SERVER_TICK.register(s -> {
            if (BOUTS.isEmpty()) areasChanged();
            for (Bout b : new ArrayList<>(BOUTS)) b.tick(s);
        });
        ServerPlayNetworking.registerGlobalReceiver(BoutNet.Choose.ID, (payload, ctx) -> {
            for (Bout b : BOUTS) b.chosen(ctx.player(), payload);
        });
        Fighting.LANDED.add(Tournament::landed);
        Fighting.spare = Tournament::fighting;
        ServerLivingEntityEvents.ALLOW_DEATH.register((e, src, amount) -> {
            Bout b = boutOf(e);
            if (b == null) return true;
            e.setHealth(1);
            Bout.Fighter f = b.of(e);
            if (b.mode == BoutNet.BRAWL) b.brawlOut(e, "is knocked out");
            else if (f != null && (b.phase == Phase.FIGHT || b.phase == Phase.BREAK)) b.knockedOut(f);
            return false;
        });
        // A brawl's teams: no hurting your own side.
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((victim, src, amount) -> {
            Bout b = boutOf(victim);
            return b == null || b.mode != BoutNet.BRAWL || !(src.getAttacker() instanceof LivingEntity a) || !b.sameTeam(a, victim);
        });
        CommandRegistrationCallback.EVENT.register((d, reg, env) -> d.register(CommandManager.literal("tapout").executes(c -> {
            ServerPlayerEntity p = c.getSource().getPlayerOrThrow();
            Bout b = boutOf(p);
            Bout.Fighter f = b == null ? null : b.of(p);
            if (f == null || b.phase == Phase.DONE) {
                c.getSource().sendFeedback(() -> Text.literal("You're not in a bout."), false);
                return 0;
            }
            b.finish(b.other(f), "Kiken", f.name() + " taps out.");
            return 1;
        })));
    }

    static Bout boutOf(LivingEntity e) {
        for (Bout b : BOUTS) if (b.fighting(e)) return b;
        return null;
    }

    static boolean fighting(LivingEntity e) {
        return boutOf(e) != null;
    }

    static void landed(LivingEntity by, LivingEntity t, Fighting.Move m, Fighting.Part part, float power, boolean down) {
        Bout b = boutOf(by);
        if (b != null && b == boutOf(t)) b.landed(by, t, m, part, power, down);
    }

    static String nameOf(LivingEntity e) {
        return e instanceof ServerPlayerEntity ? e.getName().getString() : e.hasCustomName() ? e.getCustomName().getString() : "the bot";
    }

    /** One mat's bouts. */
    static final class Bout {
        final Arenas.Area area;
        final double cx, cz;
        final int y;
        final boolean alongX;
        final Vec3d akaMark, aoMark;
        final float akaYaw, aoYaw;

        Bout(Arenas.Area a) {
            area = a;
            cx = (a.x0() + a.x1() + 1) / 2.0;
            cz = (a.z0() + a.z1() + 1) / 2.0;
            y = a.y();
            alongX = a.x1() - a.x0() >= a.z1() - a.z0();
            double off = MathHelper.clamp((alongX ? a.x1() - a.x0() : a.z1() - a.z0()) / 4.0, 2, 3.5);
            akaMark = alongX ? new Vec3d(cx - off, y, cz) : new Vec3d(cx, y, cz - off);
            aoMark = alongX ? new Vec3d(cx + off, y, cz) : new Vec3d(cx, y, cz + off);
            akaYaw = alongX ? -90 : 0;
            aoYaw = alongX ? 90 : 180;
        }

        // ---- the settings, chosen on the card

        int mode = BoutNet.OFFICIAL, bestOf = 1, boutTicks = 3 * 60 * 20, level = 1;
        boolean bots;

        // ---- state

        static final class Fighter {
            final LivingEntity e;
            final boolean bot;
            final String side;
            int score, fouls, still, rounds, downs;
            /** Ticks off the mat on their feet; the health they had going into a break (held there: no healing in it). */
            int offTicks;
            float hpHold = -1;
            boolean bowed;

            Fighter(LivingEntity e, boolean bot, String side) {
                this.e = e;
                this.bot = bot;
                this.side = side;
            }

            String name() {
                return bot ? nameOf(e) : e.getName().getString();
            }
        }

        Phase phase = Phase.IDLE;
        private int until, started, setupAt, waitStart, kothStart, lineAt, botBowAt, gauntletWins;
        private Fighter aka, ao;
        private VillagerEntity ref;
        private ServerPlayerEntity chooser, waiting;
        private final List<LivingEntity> line = new ArrayList<>();
        private final java.util.Map<LivingEntity, Integer> points = new java.util.LinkedHashMap<>();
        private LivingEntity king;
        private HonorEvent rei;
        private boolean kothOver;
        /** Fought just now: they step off the mat before they can be matched again. */
        private final Set<UUID> resting = new HashSet<>();
        /** Walks to marks in progress: who, from, to, facing (from, to), start tick, ticks. */
        private final List<Object[]> glides = new ArrayList<>();

        boolean fighting(LivingEntity e) {
            if (mode == BoutNet.BRAWL) {
                for (Member m : brawl) if (m.e == e && !m.out) return true;
                return false;
            }
            return (aka != null && aka.e == e) || (ao != null && ao.e == e);
        }

        // ---- the brawl (ransen): teams of players and bots together on the mat

        static final class Member {
            final LivingEntity e;
            final int team;
            final boolean bot;
            boolean out;

            Member(LivingEntity e, int team, boolean bot) {
                this.e = e;
                this.team = team;
                this.bot = bot;
            }
        }

        private final List<Member> brawl = new ArrayList<>();
        /** 0: two teams (bots fill them), 1: everyone on the mat against bots, 2: free for all. */
        private int brawlTeams, gatherUntil;
        private final List<ServerPlayerEntity> gathered = new ArrayList<>();

        boolean sameTeam(LivingEntity a, LivingEntity b) {
            int ta = -1, tb = -2;
            for (Member m : brawl) {
                if (m.e == a) ta = m.team;
                if (m.e == b) tb = m.team;
            }
            return ta == tb;
        }

        private static final String[] TEAM = {"RED", "BLUE"};

        private void brawlTick(ServerWorld w, int now) {
            switch (phase) {
                case LINEUP -> {
                    // Gathering: anyone stepping on in the next few seconds is in it.
                    for (ServerPlayerEntity p : w.getPlayers(p -> onMat(p) && p.isAlive() && !p.isSpectator() && !gathered.contains(p))) gathered.add(p);
                    gathered.removeIf(p -> p.isRemoved() || p.squaredDistanceTo(cx, y, cz) > 24 * 24);
                    if (gathered.isEmpty()) {
                        cleanup();
                        return;
                    }
                    if (now >= gatherUntil) startBrawl(w, now);
                    else if (now % 10 == 0) scoreboard(w);
                }
                case READY -> {
                    if (now >= until) {
                        phase = Phase.FIGHT;
                        call(w, "始め", "HAJIME", brawlTeams == 2 ? "Last one standing" : "Last team standing", 0, false);
                    }
                }
                case FIGHT -> {
                    for (Member m : brawl) {
                        if (m.out) continue;
                        boolean gone = m.e.isRemoved() || !m.e.isAlive() || m.e.getWorld() != w || (m.e instanceof ServerPlayerEntity p && (p.isDisconnected() || p.isSpectator()));
                        if (gone) {
                            m.out = true;
                            continue;
                        }
                        if (!onMat(m.e) && (m.e.isOnGround() || m.e.getY() < y - 0.1)) {
                            brawlOut(m.e, "is off the mat");
                            return;
                        }
                        // The bots go for whoever's nearest on another side.
                        if (m.bot && m.e instanceof Dummy d && now % 10 == 0) {
                            LivingEntity best = null;
                            double bd = 1e9;
                            for (Member o : brawl)
                                if (!o.out && o.team != m.team && o.e.squaredDistanceTo(d) < bd) {
                                    bd = o.e.squaredDistanceTo(d);
                                    best = o.e;
                                }
                            if (best != null) d.engage(best, 40);
                        }
                    }
                    if (now % 10 == 0) scoreboard(w);
                    java.util.Set<Integer> teams = new HashSet<>();
                    for (Member m : brawl) if (!m.out) teams.add(m.team);
                    if (teams.size() <= 1) finishBrawl(w, teams.isEmpty() ? -1 : teams.iterator().next());
                    else if (now - started > boutTicks) finishBrawl(w, -1);
                }
                case DONE -> {
                    if (now >= until) cleanup();
                }
                default -> { }
            }
        }

        private void startBrawl(ServerWorld w, int now) {
            brawl.clear();
            List<ServerPlayerEntity> ps = new ArrayList<>(gathered);
            gathered.clear();
            LivingEntity like = ps.get(0);
            int n = ps.size();
            switch (brawlTeams) {
                case 1 -> {
                    for (ServerPlayerEntity p : ps) brawl.add(new Member(p, 0, false));
                    int bots = MathHelper.clamp(n + 1, 2, 6);
                    for (int i = 0; i < bots; i++) brawl.add(new Member(spawnBot(w, aoMark, like, level), 1, true));
                }
                case 2 -> {
                    for (int i = 0; i < n; i++) brawl.add(new Member(ps.get(i), i, false));
                    for (int i = n; i < Math.max(4, n + 1) && i < 8; i++) brawl.add(new Member(spawnBot(w, aoMark, like, level), i, true));
                }
                default -> {
                    int size = Math.max(2, (n + 1) / 2);
                    int[] count = new int[2];
                    for (int i = 0; i < n; i++) {
                        brawl.add(new Member(ps.get(i), i % 2, false));
                        count[i % 2]++;
                    }
                    for (int t = 0; t < 2; t++)
                        for (int k = count[t]; k < size; k++) brawl.add(new Member(spawnBot(w, t == 0 ? akaMark : aoMark, like, level), t, true));
                }
            }
            for (Member m : brawl) {
                m.e.setHealth(m.e.getMaxHealth());
                if (m.e instanceof Dummy d) d.calm();
            }
            // Out to their places: the two sides at the two ends; a free for all round a ring.
            int[] k = new int[8];
            for (int i = 0; i < brawl.size(); i++) {
                Member m = brawl.get(i);
                Vec3d at;
                float yaw;
                if (brawlTeams == 2) {
                    double a = Math.PI * 2 * i / brawl.size(), rad = Math.min(3.5, Math.min(area.x1() - area.x0(), area.z1() - area.z0()) / 2.0 - 1);
                    at = new Vec3d(cx + Math.cos(a) * rad, y, cz + Math.sin(a) * rad);
                    yaw = (float) Math.toDegrees(Math.atan2(-(cx - at.x), cz - at.z));
                } else {
                    int j = k[m.team]++;
                    Vec3d base = m.team == 0 ? akaMark : aoMark;
                    double spread = (j - 1) * 1.4;
                    at = alongX ? base.add(0, 0, spread) : base.add(spread, 0, 0);
                    yaw = m.team == 0 ? akaYaw : aoYaw;
                }
                place(m.e, at, yaw);
                if (m.e instanceof ServerPlayerEntity p) for (Member o : brawl) if (o.team != m.team) { focus(p, o.e.getId()); break; }
            }
            started = now;
            phase = Phase.READY;
            until = now + 70;
            String what = switch (brawlTeams) {
                case 1 -> n + (n == 1 ? " fighter" : " fighters") + " against " + (brawl.size() - n) + " bots";
                case 2 -> brawl.size() + " in, one comes out";
                default -> "Red against blue, " + brawl.size() / 2 + " a side";
            };
            call(w, "乱戦", "RANSEN", what, 0, false);
        }

        /** Out of the brawl: knocked out, or off the mat. Players off to the side; bots gone. */
        void brawlOut(LivingEntity e, String why) {
            for (Member m : brawl) {
                if (m.e != e || m.out) continue;
                m.out = true;
                e.setHealth(e.getMaxHealth());
                if (m.bot) {
                    world.spawnParticles(ParticleTypes.CLOUD, e.getX(), e.getY() + 0.9, e.getZ(), 14, 0.3, 0.5, 0.3, 0.02);
                    e.discard();
                } else {
                    int i = 0;
                    for (Member o : brawl) if (o.out && !o.bot) i++;
                    place(e, linePos(i - 1), lineYaw());
                    focus(e, -1);
                }
                call(world, "退場", "OUT", nameOf(e) + " " + why, brawlTeams == 2 ? 3 : m.team == 0 ? 1 : 2, true);
                return;
            }
        }

        private void finishBrawl(ServerWorld w, int team) {
            phase = Phase.DONE;
            until = w.getServer().getTicks() + 90;
            for (Member m : brawl) if (m.e instanceof Dummy d && !m.out) d.calm();
            String who;
            if (team < 0) who = "Time, and nobody's won it";
            else if (brawlTeams == 2) {
                LivingEntity last = null;
                for (Member m : brawl) if (!m.out && m.team == team) last = m.e;
                who = (last == null ? "Someone" : nameOf(last)) + " is the last one standing";
            } else who = (brawlTeams == 1 ? (team == 0 ? "The fighters" : "The bots") : TEAM[team]) + " take it";
            call(w, "勝負あり", "SHOBU ARI", who, team == 0 ? 1 : team == 1 ? 2 : 0, false);
            for (Member m : brawl)
                if (m.e instanceof ServerPlayerEntity sp) {
                    boolean won = m.team == team;
                    Shop.add(sp, area.credits(won ? 45 : 10));
                    Shop.xp(sp, won ? 60 : 25);
                }
            w.playSound(null, cx, y, cz, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundCategory.PLAYERS, 0.8f, 1f);
        }

        Fighter of(Entity e) {
            return aka != null && aka.e == e ? aka : ao != null && ao.e == e ? ao : null;
        }

        Fighter other(Fighter f) {
            return f == aka ? ao : aka;
        }

        boolean onMat(Entity e) {
            double x = e.getX(), z = e.getZ(), ey = e.getY();
            return e.getWorld() == world && x >= area.x0() && x < area.x1() + 1 && z >= area.z0() && z < area.z1() + 1 && ey >= y - 0.5 && ey < y + 4;
        }

        private ServerWorld world;
        private int seq;
        private String cKanji = "", cRomaji = "", cSub = "";
        private int cSide;
        private boolean cMinor;

        private void call(ServerWorld w, String kanji, String romaji, String sub, int side, boolean minor) {
            seq++;
            cKanji = kanji;
            cRomaji = romaji;
            cSub = sub;
            cSide = side;
            cMinor = minor;
            if (ref != null && !minor) {
                w.spawnParticles(ParticleTypes.NOTE, ref.getX(), ref.getY() + 2.3, ref.getZ(), 1, 0, 0, 0, 0);
                ref.swingHand(net.minecraft.util.Hand.MAIN_HAND);
            }
            if (!minor) w.playSound(null, cx, y, cz, SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(), SoundCategory.PLAYERS, 0.9f, romaji.startsWith("YAME") ? 0.8f : 1.2f);
            scoreboard(w);
        }

        private int left(int now) {
            if (mode == BoutNet.KOTH && kothStart > 0) return Math.max(0, boutTicks - (now - kothStart)) / 20;
            return aka == null ? 0 : Math.max(0, boutTicks - (now - started)) / 20;
        }

        private void scoreboard(ServerWorld w) {
            int ph = switch (phase) { case IDLE -> 0; case WAITING -> 1; case READY -> 2; case FIGHT -> 3; case BREAK -> 4; case DONE -> 5; case SETUP -> 6; case LINEUP -> 7; };
            int now = w.getServer().getTicks();
            int wait = phase == Phase.LINEUP && !line.isEmpty() ? Math.max(0, LINE_WAIT - (now - lineAt)) / 20 : 0;
            StringBuilder ln = new StringBuilder();
            for (LivingEntity e : line) {
                if (ln.length() > 0) ln.append(',');
                ln.append(nameOf(e)).append(':').append(points.getOrDefault(e, 0));
            }
            int akaS = aka == null ? 0 : mode == BoutNet.KOTH ? points.getOrDefault(aka.e, 0) : mode == BoutNet.TAKEDOWN ? aka.downs : mode == BoutNet.GAUNTLET ? gauntletWins : aka.score;
            int aoS = ao == null ? 0 : mode == BoutNet.KOTH ? points.getOrDefault(ao.e, 0) : mode == BoutNet.TAKEDOWN ? ao.downs : ao.score;
            String akaN = aka != null ? aka.name() : phase == Phase.LINEUP && king != null ? nameOf(king) : phase == Phase.SETUP && chooser != null ? nameOf(chooser) : "";
            String aoN = ao == null ? "" : ao.name();
            if (mode == BoutNet.BRAWL) {
                // Who's still in, a side each (or, a free for all, how many are left).
                int[] in = new int[2];
                int left = 0;
                for (Member m : brawl) if (!m.out) {
                    left++;
                    if (m.team < 2) in[m.team]++;
                }
                if (phase == Phase.LINEUP) {
                    akaN = "RANSEN";
                    aoN = gathered.size() + " IN";
                    wait = Math.max(0, gatherUntil - now) / 20;
                } else if (brawlTeams == 2) {
                    akaN = "FREE FOR ALL";
                    aoN = left + " LEFT";
                    akaS = aoS = 0;
                } else {
                    akaN = brawlTeams == 1 ? "FIGHTERS" : "RED";
                    aoN = brawlTeams == 1 ? "BOTS" : "BLUE";
                    akaS = in[0];
                    aoS = in[1];
                }
            }
            for (ServerPlayerEntity p : w.getPlayers()) {
                if (p.squaredDistanceTo(cx, y, cz) > 48 * 48) continue;
                if (!ServerPlayNetworking.canSend(p, BoutNet.Bout.ID)) continue;
                int you = aka != null && aka.e == p ? 1 : ao != null && ao.e == p ? 2 : 0;
                ServerPlayNetworking.send(p, new BoutNet.Bout(ph, akaN, aoN, akaS, aoS,
                    aka == null ? 0 : aka.fouls, ao == null ? 0 : ao.fouls, left(now), you, seq, cKanji, cRomaji, cSub, cSide, cMinor, wait,
                    mode, hp(aka), hp(ao), ln.toString(), aka == null ? 0 : aka.rounds, ao == null ? 0 : ao.rounds, bestOf));
            }
        }

        private static int hp(Fighter f) {
            return f == null ? 0 : Math.round(100 * Math.max(0, f.e.getHealth()) / Math.max(1, f.e.getMaxHealth()));
        }

        // ---- setting it up

        private void setup(ServerPlayerEntity p, int now) {
            phase = Phase.SETUP;
            chooser = p;
            setupAt = now;
            if (ServerPlayNetworking.canSend(p, BoutNet.Setup.ID)) ServerPlayNetworking.send(p, new BoutNet.Setup(true, area.botsOnly()));
            else chosen(p, new BoutNet.Choose(BoutNet.OFFICIAL, 1, 1, 3, 1));
        }

        private void closeSetup() {
            if (chooser != null && ServerPlayNetworking.canSend(chooser, BoutNet.Setup.ID)) ServerPlayNetworking.send(chooser, new BoutNet.Setup(false, false));
        }

        void chosen(ServerPlayerEntity p, BoutNet.Choose c) {
            if (phase != Phase.SETUP || p != chooser) return;
            ServerWorld w = (ServerWorld) p.getWorld();
            int now = w.getServer().getTicks();
            int m = c.mode();
            if (m < 0 || m > BoutNet.BRAWL || !onMat(p)) {
                resting.add(p.getUuid());
                chooser = null;
                phase = Phase.IDLE;
                scoreboard(w);
                return;
            }
            mode = m;
            bots = c.bots() == 1 || area.botsOnly() || m == BoutNet.GAUNTLET;
            bestOf = m == BoutNet.KOTH || m == BoutNet.GAUNTLET || m == BoutNet.BRAWL ? 1 : c.rounds() == 5 ? 5 : c.rounds() == 3 ? 3 : 1;
            boutTicks = MathHelper.clamp(c.minutes(), 1, 5) * 60 * 20;
            level = MathHelper.clamp(c.level(), 0, 3);
            chooser = null;
            gauntletWins = 0;
            if (mode == BoutNet.BRAWL) {
                brawlTeams = MathHelper.clamp(c.bots(), 0, 2);
                gathered.clear();
                gathered.add(p);
                gatherUntil = now + 160;
                phase = Phase.LINEUP;
                call(w, "乱戦", "RANSEN", "Step onto the mat to join in", 0, true);
                return;
            }
            if (mode == BoutNet.KOTH) {
                line.clear();
                points.clear();
                king = p;
                points.put(p, 0);
                kothStart = 0;
                phase = Phase.LINEUP;
                lineAt = now;
                if (bots) for (int i = 0; i < 3; i++) joinLine(w, spawnBot(w, linePos(i), p, level + (i == 2 ? 1 : 0)), now);
                call(w, "お山の大将", "OYAMA NO TAISHO", bots ? "The line is formed" : "Step onto the mat to join the line", 0, true);
                return;
            }
            if (bots) {
                begin(w, p, spawnBot(w, aoMark, p, mode == BoutNet.GAUNTLET ? 0 : level));
                return;
            }
            phase = Phase.WAITING;
            waiting = p;
            waitStart = now;
            scoreboard(w);
        }

        private static final String[] LEVEL = {"Kata bot (shodan)", "Kata bot", "Kata bot (expert)", "Kata bot (master)"};

        private Dummy spawnBot(ServerWorld w, Vec3d at, LivingEntity like, int lvl) {
            Dummy bot = new Dummy(KataEntities.DUMMY, w);
            bot.refreshPositionAndAngles(at.x, at.y, at.z, aoYaw, 0);
            bot.setCustomName(Text.literal(LEVEL[MathHelper.clamp(lvl, 0, 3)]));
            bot.setHome(BlockPos.ofFloored(at));
            bot.respawn = false; // the bout's: gone with the bout
            bot.skill = MathHelper.clamp(lvl, 0, 3);
            // Points bouts: it can't be put down; everything else, a real fighter with your health.
            boolean fighter = mode != BoutNet.OFFICIAL && mode != BoutNet.SUDDEN;
            bot.mortal = fighter;
            if (fighter) {
                var hp = bot.getAttributeInstance(net.minecraft.entity.attribute.EntityAttributes.GENERIC_MAX_HEALTH);
                if (hp != null) hp.setBaseValue(like.getMaxHealth());
                bot.setHealth(like.getMaxHealth());
            }
            w.spawnEntity(bot);
            return bot;
        }

        /** Where the line stands: along one side of the mat, just off it. */
        private Vec3d linePos(int i) {
            return alongX ? new Vec3d(cx - 4 + i * 1.6, y, area.z0() - 1.2) : new Vec3d(area.x0() - 1.2, y, cz - 4 + i * 1.6);
        }

        private float lineYaw() {
            return alongX ? 0 : -90;
        }

        private void joinLine(ServerWorld w, LivingEntity e, int now) {
            if (line.contains(e) || e == king) return;
            if (line.isEmpty()) lineAt = now;
            line.add(e);
            points.putIfAbsent(e, 0);
            place(e, linePos(line.size() - 1), lineYaw());
            scoreboard(w);
        }

        private void standLine() {
            for (int i = 0; i < line.size(); i++) {
                LivingEntity e = line.get(i);
                if (e instanceof Dummy d) {
                    d.calm();
                    Vec3d at = linePos(i);
                    // Walked there (it's off the mat, in the crowd's view: no curtain for a bot finding its place).
                    if (d.squaredDistanceTo(at) > 0.5 && !gliding(d)) {
                        if (d.squaredDistanceTo(at) > 64) snap(d, at, lineYaw());
                        else d.setHome(BlockPos.ofFloored(at)); // it walks back to its spot by itself
                    } else if (d.squaredDistanceTo(at) <= 0.5) d.setYaw(lineYaw());
                }
            }
        }

        // ---- the tick

        void tick(MinecraftServer server) {
            ServerWorld w = Arenas.world(server, area);
            if (w == null) return;
            world = w;
            int now = server.getTicks();
            glide(now);
            resting.removeIf(id -> {
                ServerPlayerEntity p = server.getPlayerManager().getPlayer(id);
                return p == null || !onMat(p);
            });
            if (phase == Phase.IDLE && now % 100 == 0) {
                var box = new net.minecraft.util.math.Box(area.x0() - 2, y - 2, area.z0() - 2, area.x1() + 3, y + 5, area.z1() + 3);
                for (Dummy d : w.getEntitiesByClass(Dummy.class, box, d -> d.hasCustomName() && d.getCustomName().getString().startsWith("Kata bot") && !d.respawn)) d.discard();
                for (VillagerEntity v : w.getEntitiesByClass(VillagerEntity.class, box.expand(2), v -> v != ref && v.hasCustomName() && "Referee".equals(v.getCustomName().getString()))) v.discard();
            }
            if (phase == Phase.READY || phase == Phase.FIGHT || phase == Phase.BREAK) keepOff(w);
            if (mode == BoutNet.BRAWL && phase != Phase.IDLE && phase != Phase.SETUP) {
                brawlTick(w, now);
                return;
            }
            switch (phase) {
                case IDLE, WAITING -> lookForFighters(w, now);
                case SETUP -> {
                    if (chooser == null || chooser.isRemoved() || !onMat(chooser) || now - setupAt > SETUP_TICKS) {
                        closeSetup();
                        if (chooser != null) resting.add(chooser.getUuid());
                        chooser = null;
                        phase = Phase.IDLE;
                        scoreboard(w);
                    } else if (now % 20 == 0) scoreboard(w);
                }
                case LINEUP -> lineup(w, now);
                case READY, BREAK -> {
                    if (!present(w)) return;
                    hold();
                    // A break is a pause, not a rest: nobody comes out of it with more than they went in with.
                    if (phase == Phase.BREAK)
                        for (Fighter f : new Fighter[] {aka, ao}) if (f.hpHold > 0 && f.e.getHealth() > f.hpHold) f.e.setHealth(f.hpHold);
                    if (mode == BoutNet.KOTH) standLine();
                    if (phase == Phase.READY && rei != null) {
                        for (Fighter f : new Fighter[] {aka, ao}) {
                            if (!f.bot || rei.bowed(f.e)) continue;
                            Fighter o = other(f);
                            if (botBowAt == 0 && rei.bowed(o.e)) botBowAt = now + 12;
                            if ((botBowAt != 0 && now >= botBowAt) || now >= until - 45) net.pglol.kata.Courtesy.bow(f.e);
                        }
                    }
                    if (now >= until) {
                        if (rei != null) {
                            rei.close();
                            rei = null;
                        }
                        boolean first = aka.score + ao.score + aka.fouls + ao.fouls + aka.downs + ao.downs == 0 && phase == Phase.READY;
                        phase = Phase.FIGHT;
                        for (Fighter f : new Fighter[] {aka, ao}) {
                            f.hpHold = -1;
                            f.offTicks = 0;
                            if (f.bot && f.e instanceof Dummy d) d.rest(Math.max(8, 28 - 6 * level) + w.getRandom().nextInt(16));
                        }
                        if (!first) call(w, "続けて始め", "TSUZUKETE HAJIME", "Carry on", 0, false);
                        else call(w, startKanji(), startCall(), startSub(), 0, false);
                    }
                }
                case FIGHT -> fight(w, now);
                case DONE -> {
                    if (mode == BoutNet.KOTH) standLine();
                    if (now >= until) {
                        if (mode == BoutNet.KOTH && kothStart > 0 && !kothOver) nextRound(w, now);
                        else if (nextMatchRound(w)) { }
                        else cleanup();
                    }
                }
            }
        }

        private String startKanji() {
            return switch (mode) {
                case BoutNet.OFFICIAL -> "勝負始め";
                case BoutNet.SUDDEN -> "一本勝負";
                default -> "始め";
            };
        }

        private String startCall() {
            String r = bestOf > 1 ? " · ROUND " + (aka.rounds + ao.rounds + 1) : "";
            return switch (mode) {
                case BoutNet.OFFICIAL -> "SHOBU SANBON HAJIME" + r;
                case BoutNet.SUDDEN -> "IPPON SHOBU HAJIME" + r;
                case BoutNet.GAUNTLET -> "HAJIME · BOUT " + (gauntletWins + 1);
                default -> "HAJIME" + r;
            };
        }

        private String startSub() {
            return switch (mode) {
                case BoutNet.OFFICIAL -> "First to three points";
                case BoutNet.SUDDEN -> "The first clean score wins";
                case BoutNet.KNOCKOUT -> "First knocked out loses";
                case BoutNet.TAKEDOWN -> "Put them down three times";
                case BoutNet.GAUNTLET -> "As long as you can last";
                default -> "Out of the mat loses";
            };
        }

        private void fight(ServerWorld w, int now) {
            if (!present(w)) return;
            if (now % 10 == 0) scoreboard(w);
            if (mode == BoutNet.KOTH) {
                standLine();
                if (kothTimeUp(w, now)) return;
                for (Fighter f : new Fighter[] {aka, ao}) {
                    if (f.bot && f.e instanceof Dummy d && now % 10 == 0) d.engage(other(f).e, 40);
                    if (!onMat(f.e) && (f.e.isOnGround() || f.e.getY() < y - 0.1)) {
                        round(w, other(f), f, nameOf(f.e) + " is off the mat.");
                        return;
                    }
                }
                return;
            }
            if (mode != BoutNet.GAUNTLET && now - started > boutTicks) {
                Fighter win;
                if (mode == BoutNet.KNOCKOUT) win = hp(aka) > hp(ao) ? aka : hp(ao) > hp(aka) ? ao : null;
                else if (mode == BoutNet.TAKEDOWN) win = aka.downs > ao.downs ? aka : ao.downs > aka.downs ? ao : null;
                else win = aka.score > ao.score ? aka : ao.score > aka.score ? ao : null;
                if (win == null) draw(w);
                else finish(win, "Time", mode == BoutNet.KNOCKOUT ? nameOf(win.e) + " has more left." : "Time is up.");
                return;
            }
            for (Fighter f : new Fighter[] {aka, ao}) {
                if (f.bot && f.e instanceof Dummy d && now % 10 == 0) d.engage(other(f).e, 40);
                // Off the mat: never while they're flying or down (thrown, knocked, slammed: the fight goes on
                // and they get up where they landed). On their feet off it: a bot walks itself back on; a free
                // fight only resets if someone stays off (6 s); points bouts call jogai after a second off.
                boolean down = !f.e.isOnGround() || (f.e instanceof Dummy dd && dd.down() > 0) || net.pglol.kata.Fighting.lying(f.e, 40, 20);
                if (!onMat(f.e) && !down) f.offTicks++;
                else if (onMat(f.e)) f.offTicks = 0;
                boolean points = mode == BoutNet.OFFICIAL || mode == BoutNet.SUDDEN;
                if (f.offTicks > (points ? 20 : 120)) {
                    f.offTicks = 0;
                    if (!points) {
                        breakAndReset(w, 40);
                        call(w, "場外", "JOGAI", "Back to the marks", 3, true);
                        return;
                    }
                    foul(w, f, "Jogai", "out of the mat");
                    if (phase == Phase.FIGHT) breakAndReset(w, 50);
                    return;
                }
                if (f.offTicks > 0 && f.offTicks % 40 == 0 && f.e instanceof ServerPlayerEntity sp)
                    sp.sendMessage(Text.literal("Back onto the mat"), true);
                if (f.e instanceof ServerPlayerEntity p && p.isSneaking() && p.getVelocity().horizontalLengthSquared() < 0.002) {
                    if (++f.still >= 60) {
                        finish(other(f), "Kiken", f.name() + " taps out.");
                        return;
                    }
                } else f.still = 0;
            }
        }

        /** Anyone not in the bout is eased off the mat while it's on (the line waits beside it). */
        private void keepOff(ServerWorld w) {
            for (ServerPlayerEntity p : w.getPlayers(p -> onMat(p) && !fighting(p) && !p.isSpectator() && !p.isCreative())) {
                Vec3d to = p.getPos().subtract(cx, p.getY(), cz).multiply(1, 0, 1);
                Vec3d out = to.lengthSquared() < 1e-3 ? new Vec3d(1, 0, 0) : to.normalize();
                p.setVelocity(out.x * 0.35, Math.max(p.getVelocity().y, 0.05), out.z * 0.35);
                p.velocityModified = true;
                if (w.getServer().getTicks() % 40 == 0) p.sendMessage(Text.literal("A bout is on: off the mat."), true);
            }
        }

        // ---- king of the hill

        private void lineup(ServerWorld w, int now) {
            if (king == null || king.isRemoved() || !king.isAlive() || (king instanceof ServerPlayerEntity kp && kp.isDisconnected())) {
                endKoth(w, "The king left.");
                return;
            }
            for (ServerPlayerEntity p : w.getPlayers(p -> onMat(p) && p != king && p.isAlive() && !p.isSpectator() && !line.contains(p))) joinLine(w, p, now);
            line.removeIf(e -> e.isRemoved() || !e.isAlive() || e.squaredDistanceTo(cx, y, cz) > 20 * 20);
            standLine();
            if (kothStart > 0 && kothTimeUp(w, now)) return;
            if (line.isEmpty()) {
                if (now % 20 == 0) scoreboard(w);
                return;
            }
            int wait = bots && kothStart == 0 ? 60 : kothStart == 0 ? LINE_WAIT : 30;
            if (now - lineAt >= wait) {
                if (kothStart == 0) kothStart = now;
                LivingEntity next = line.remove(0);
                begin(w, king, next);
            } else if (now % 10 == 0) scoreboard(w);
        }

        private boolean kothTimeUp(ServerWorld w, int now) {
            if (kothStart == 0 || now - kothStart < boutTicks) return false;
            LivingEntity best = null;
            int top = -1;
            boolean tie = false;
            for (var en : points.entrySet()) {
                if (en.getValue() > top) {
                    top = en.getValue();
                    best = en.getKey();
                    tie = false;
                } else if (en.getValue() == top) tie = true;
            }
            if (best == null || tie) endKoth(w, "Time: level at the top.");
            else {
                final LivingEntity champion = best;
                endKoth(w, nameOf(champion) + " holds the hill with " + top + (top == 1 ? " point." : " points."));
                if (champion instanceof ServerPlayerEntity sp) {
                    Shop.add(sp, area.credits(60));
                    Shop.xp(sp, 80);
                }
            }
            return true;
        }

        private void endKoth(ServerWorld w, String why) {
            kothOver = true;
            phase = Phase.DONE;
            until = w.getServer().getTicks() + 100;
            for (LivingEntity e : points.keySet()) if (e instanceof ServerPlayerEntity sp) Shop.add(sp, area.credits(10 + 6 * points.getOrDefault(e, 0)));
            call(w, "勝負あり", "SHOBU ARI", why, 0, false);
            w.playSound(null, cx, y, cz, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundCategory.PLAYERS, 0.8f, 1f);
        }

        private void round(ServerWorld w, Fighter win, Fighter lose, String why) {
            points.merge(win.e, 1, Integer::sum);
            king = win.e;
            lose.e.setHealth(lose.e.getMaxHealth());
            win.e.setHealth(win.e.getMaxHealth());
            if (!lose.e.isRemoved() && lose.e.isAlive() && lose.e.squaredDistanceTo(cx, y, cz) < 20 * 20) {
                line.add(lose.e);
                place(lose.e, linePos(line.size() - 1), lineYaw());
            }
            // The king lets go of the one who's out (the next one's who they'll lock on to).
            focus(win.e, -1);
            phase = Phase.DONE;
            kothOver = false;
            until = w.getServer().getTicks() + 50;
            hold();
            call(w, "勝ち", (win == aka ? "AKA" : "AO") + " NO KACHI", why + " A point to " + nameOf(win.e), win == aka ? 1 : 2, false);
        }

        private void nextRound(ServerWorld w, int now) {
            aka = ao = null;
            phase = Phase.LINEUP;
            lineAt = now;
            if (king != null) place(king, akaMark, akaYaw);
            scoreboard(w);
        }

        void knockedOut(Fighter f) {
            ServerWorld w = (ServerWorld) f.e.getWorld();
            if (mode == BoutNet.KOTH) round(w, other(f), f, nameOf(f.e) + " is knocked out.");
            else finish(other(f), "Knockout", f.name() + " is knocked out.");
        }

        private void lookForFighters(ServerWorld w, int now) {
            if (now % 5 != 0) return;
            List<ServerPlayerEntity> on = w.getPlayers(p -> onMat(p) && p.isAlive() && !p.isSpectator() && !resting.contains(p.getUuid()));
            if (phase == Phase.IDLE) {
                if (!on.isEmpty()) setup(on.get(0), now);
                return;
            }
            if (waiting == null || !onMat(waiting) || waiting.isRemoved()) {
                phase = Phase.IDLE;
                scoreboard(w);
                waiting = null;
                return;
            }
            for (ServerPlayerEntity p : on) {
                if (p == waiting) continue;
                begin(w, waiting, p);
                return;
            }
            if ((now - waitStart) % 20 == 0) scoreboard(w);
        }

        private void clearMat(ServerWorld w, LivingEntity keep) {
            var box = new net.minecraft.util.math.Box(area.x0() - 2, y - 2, area.z0() - 2, area.x1() + 3, y + 5, area.z1() + 3);
            for (Dummy d : w.getEntitiesByClass(Dummy.class, box, d -> d != keep && !points.containsKey(d) && !d.respawn)) d.discard();
        }

        private void begin(ServerWorld w, LivingEntity a, LivingEntity b) {
            clearMat(w, b instanceof Dummy ? b : null);
            int ar = aka != null && aka.e == a ? aka.rounds : 0, br = ao != null && ao.e == b ? ao.rounds : 0;
            aka = new Fighter(a, a instanceof Dummy, "AKA");
            ao = new Fighter(b, b instanceof Dummy, "AO");
            aka.rounds = ar;
            ao.rounds = br;
            waiting = null;
            if (area.referee() && (ref == null || ref.isRemoved())) {
                ref = EntityType.VILLAGER.create(w);
                if (ref != null) {
                    Vec3d rp = alongX ? new Vec3d(cx, y, area.z1() + 1.5) : new Vec3d(area.x1() + 1.5, y, cz);
                    ref.refreshPositionAndAngles(rp.x, rp.y, rp.z, alongX ? 180 : 90, 0);
                    ref.setAiDisabled(true);
                    ref.setInvulnerable(true);
                    ref.setSilent(true);
                    ref.setCustomName(Text.literal("Referee"));
                    ref.setCustomNameVisible(true);
                    w.spawnEntity(ref);
                }
            }
            for (Fighter f : new Fighter[] {aka, ao}) f.e.setHealth(f.e.getMaxHealth());
            started = w.getServer().getTicks();
            reset();
            // Each locks on to the other (a king off the last round lets go of the one before).
            focus(a, b.getId());
            focus(b, a.getId());
            phase = Phase.READY;
            until = started + 110;
            botBowAt = 0;
            if (rei != null) rei.close();
            rei = HonorEvent.open("bout", () -> {
                call(w, "礼", "REI", "Honour shown", 0, true);
                until = Math.min(until, w.getServer().getTicks() + 30);
            }, aka.e, ao.e);
            call(w, "礼", "REI", aka.name() + "  vs  " + ao.name(), 0, false);
        }

        private static void focus(LivingEntity e, int on) {
            if (e instanceof ServerPlayerEntity p && ServerPlayNetworking.canSend(p, BoutNet.Focus.ID)) ServerPlayNetworking.send(p, new BoutNet.Focus(on));
        }

        private boolean present(ServerWorld w) {
            for (Fighter f : new Fighter[] {aka, ao}) {
                boolean gone = f.e.isRemoved() || !f.e.isAlive() || f.e.getWorld() != w || (f.e instanceof ServerPlayerEntity p && (p.isDisconnected() || p.isSpectator()));
                if (gone) {
                    if (mode == BoutNet.KOTH) {
                        points.remove(f.e);
                        if (f.e == king) king = other(f).e;
                        round(w, other(f), f, nameOf(f.e) + " left.");
                        line.remove(f.e);
                    } else {
                        bestOf = 1; // the match is over: whoever stayed has it
                        finish(other(f), "Kiken", f.name() + " left the bout.");
                    }
                    return false;
                }
            }
            return true;
        }

        private void hold() {
            for (Fighter f : new Fighter[] {aka, ao}) if (f != null && f.bot && f.e instanceof Dummy d) d.calm();
        }

        private void reset() {
            place(aka.e, akaMark, akaYaw);
            place(ao.e, aoMark, aoYaw);
        }

        // ---- moving people to their marks: walked there, never snapped

        private boolean gliding(LivingEntity e) {
            for (Object[] g : glides) if (g[0] == e) return true;
            return false;
        }

        /** Ticks a transition lasts (the move happens at its middle, behind it). */
        static final int CURTAIN = 26;
        private int curtainMid = -1;

        /**
         * Someone to their mark: never snapped there in view. The ones moved see shoji doors slide shut
         * (fighters) or a fade (the line), are moved while it's closed, and it opens on them in place;
         * anyone watching nearby gets a soft veil over the moment, and a puff where they went from and to.
         */
        private void place(LivingEntity e, Vec3d at, float yaw) {
            glides.removeIf(g -> g[0] == e);
            int now = world.getServer().getTicks();
            if (e.getWorld() != world) {
                snap(e, at, yaw);
                return;
            }
            if (curtainMid < now) {
                curtainMid = now + CURTAIN / 2;
                for (ServerPlayerEntity v : world.getPlayers(v -> v.squaredDistanceTo(cx, y, cz) < 40 * 40))
                    if (v != e && !fighting(v) && !line.contains(v)) curtain(v, 2);
            }
            if (e instanceof ServerPlayerEntity p) curtain(p, fighting(p) || p == king ? 1 : 0);
            glides.add(new Object[] {e, at, yaw});
        }

        private static void curtain(ServerPlayerEntity p, int kind) {
            if (ServerPlayNetworking.canSend(p, BoutNet.Curtain.ID)) ServerPlayNetworking.send(p, new BoutNet.Curtain(kind, CURTAIN));
        }

        /** The middle of a transition: everyone waiting to move is moved, behind it. */
        private void glide(int now) {
            if (glides.isEmpty() || now < curtainMid) return;
            for (Object[] g : glides) {
                LivingEntity e = (LivingEntity) g[0];
                if (e.isRemoved()) continue;
                Vec3d to = (Vec3d) g[1];
                world.spawnParticles(ParticleTypes.CLOUD, e.getX(), e.getY() + 0.9, e.getZ(), 10, 0.25, 0.45, 0.25, 0.01);
                snap(e, to, (float) g[2]);
                world.spawnParticles(ParticleTypes.CLOUD, to.x, to.y + 0.9, to.z, 10, 0.25, 0.45, 0.25, 0.01);
            }
            glides.clear();
        }

        private static void snap(LivingEntity e, Vec3d at, float yaw) {
            if (e instanceof ServerPlayerEntity p) p.networkHandler.requestTeleport(at.x, at.y, at.z, yaw, p.getPitch());
            else {
                e.refreshPositionAndAngles(at.x, at.y, at.z, yaw, 0);
                e.setHeadYaw(yaw);
                e.setBodyYaw(yaw);
            }
            e.setVelocity(Vec3d.ZERO);
            e.velocityModified = true;
            e.fallDistance = 0;
        }

        private void breakAndReset(ServerWorld w, int ticks) {
            for (Fighter f : new Fighter[] {aka, ao}) if (f != null) f.hpHold = f.e.getHealth(); // no healing in the break
            phase = Phase.BREAK;
            until = w.getServer().getTicks() + ticks;
            hold();
            reset();
        }

        // ---- judging

        void landed(LivingEntity by, LivingEntity t, Fighting.Move m, Fighting.Part part, float power, boolean down) {
            if (mode == BoutNet.BRAWL) {
                if (phase == Phase.FIGHT && t.getHealth() <= 1.01f) brawlOut(t, "is knocked out");
                return;
            }
            Fighter a = of(by), b = of(t);
            if (a == null || b == null || a == b || !(by.getWorld() instanceof ServerWorld w)) return;
            if (mode != BoutNet.OFFICIAL && mode != BoutNet.SUDDEN) {
                if (phase != Phase.FIGHT) return;
                if (mode == BoutNet.TAKEDOWN && down) {
                    a.downs++;
                    if (a.downs >= 3) {
                        finish(a, "Takedown", a.name() + " put them down three times.");
                        return;
                    }
                    breakAndReset(w, 50);
                    call(w, "倒し", "TAOSHI · " + a.downs, a.name() + " puts " + b.name() + " down", a == aka ? 1 : 2, false);
                    return;
                }
                if (t.getHealth() <= 1.01f) knockedOut(b);
                return;
            }
            if (phase == Phase.BREAK) {
                foul(w, a, "Foul", "striking after yame");
                return;
            }
            if (phase != Phase.FIGHT) return;
            boolean kick = m.leg();
            Vec3d face = Vec3d.fromPolar(0, t.getYaw()), to = by.getPos().subtract(t.getPos()).multiply(1, 0, 1);
            boolean behind = to.lengthSquared() > 1e-4 && to.normalize().dotProduct(face) < -0.35;
            boolean sweep = m.path() == Fighting.Path.LOW_KICK && down;
            if (part == Fighting.Part.LEG && kick && m.path() != Fighting.Path.LOW_KICK) part = Fighting.Part.TORSO;
            if (part == Fighting.Part.LEG && !sweep) {
                foul(w, a, "Foul", "striking the legs");
                return;
            }
            if (part == Fighting.Part.HEAD && behind) {
                foul(w, a, "Foul", "striking the back of the head");
                return;
            }
            if (part == Fighting.Part.ARM || sweep) {
                call(w, sweep ? "足払い" : "受け", sweep ? "ASHI BARAI" : "UKE", sweep ? "A sweep: no score" : "Taken on the arms: no score", a == aka ? 1 : 2, true);
                return;
            }
            int pts;
            String call, kanji;
            if (down || (kick && part == Fighting.Part.HEAD)) {
                pts = 3;
                call = "Ippon";
                kanji = "一本";
            } else if (kick) {
                pts = 2;
                call = "Waza-ari";
                kanji = "技あり";
            } else {
                pts = 1;
                call = "Yuko";
                kanji = "有効";
            }
            a.score += pts;
            if (mode == BoutNet.SUDDEN) {
                finish(a, call, a.name() + " scores first: " + call.toLowerCase() + ".");
                return;
            }
            if (t.getHealth() <= t.getMaxHealth() * 0.15f && !(t instanceof Dummy)) {
                finish(a, "Knockout", b.name() + " can't go on.");
                return;
            }
            if (a.score >= 3) {
                finish(a, call, a.name() + " (" + a.side.toLowerCase() + ") " + call.toLowerCase() + ": " + a.score + " points.");
                return;
            }
            breakAndReset(w, 50);
            call(w, kanji, call.toUpperCase(), "Yame. " + a.name() + " scores " + pts, a == aka ? 1 : 2, false);
        }

        private void foul(ServerWorld w, Fighter f, String what, String why) {
            f.fouls++;
            Fighter o = other(f);
            String pen, pk;
            switch (f.fouls) {
                case 1 -> {
                    pen = "CHUKOKU";
                    pk = "忠告";
                }
                case 2 -> {
                    pen = "KEIKOKU";
                    pk = "警告";
                    o.score++;
                }
                case 3 -> {
                    pen = "HANSOKU-CHUI";
                    pk = "反則注意";
                    o.score++;
                }
                default -> {
                    finish(o, "Hansoku", f.name() + " is disqualified (" + why + ").");
                    return;
                }
            }
            if (o.score >= 3 || (mode == BoutNet.SUDDEN && o.score > 0)) {
                finish(o, "Shobu ari", f.name() + " fouled out of it.");
                return;
            }
            breakAndReset(w, 50);
            call(w, what.equals("Jogai") ? "場外" : pk, (what.equals("Jogai") ? "JOGAI · " : "") + pen, f.name() + ": " + why + (f.fouls >= 2 ? ". A point to " + o.name() : ""), 3, false);
        }

        /** The match is still on (best of 3 or 5, or the gauntlet's next bot): the next round, true. */
        private boolean nextMatchRound(ServerWorld w) {
            if (aka == null || ao == null || matchOver) return false;
            if (mode == BoutNet.GAUNTLET) {
                if (lastWinner != aka) return false; // beaten: that's the run
                gauntletWins++;
                LivingEntity you = aka.e;
                ao.e.discard();
                Dummy next = spawnBot(w, aoMark, you, Math.min(3, gauntletWins / 2));
                ((LivingEntity) you).setHealth(Math.min(you.getMaxHealth(), you.getHealth() + you.getMaxHealth() * 0.35f)); // a breather, not a full heal
                Fighter keepA = aka;
                aka = keepA;
                ao = new Fighter(next, true, "AO");
                started = w.getServer().getTicks();
                reset();
                focus(you, next.getId());
                phase = Phase.READY;
                until = started + 60;
                call(w, "次", "TSUGI · BOUT " + (gauntletWins + 1), gauntletWins + " down. The next one's better.", 1, false);
                return true;
            }
            int need = bestOf / 2 + 1;
            if (bestOf <= 1 || aka.rounds >= need || ao.rounds >= need) return false;
            // The next round: fresh, back to the marks.
            for (Fighter f : new Fighter[] {aka, ao}) {
                f.score = f.fouls = f.downs = f.still = 0;
                f.e.setHealth(f.e.getMaxHealth());
            }
            started = w.getServer().getTicks();
            reset();
            phase = Phase.READY;
            until = started + 70;
            call(w, "第" + (aka.rounds + ao.rounds + 1) + "戦", "ROUND " + (aka.rounds + ao.rounds + 1), aka.rounds + " - " + ao.rounds, 0, false);
            return true;
        }

        private boolean matchOver;
        private Fighter lastWinner;

        void finish(Fighter win, String how, String why) {
            if (win == null || phase == Phase.DONE) return;
            ServerWorld w = (ServerWorld) win.e.getWorld();
            phase = Phase.DONE;
            until = w.getServer().getTicks() + 80;
            hold();
            lastWinner = win;
            win.rounds++;
            int need = bestOf / 2 + 1;
            boolean match = mode == BoutNet.GAUNTLET ? win != aka : bestOf <= 1 || win.rounds >= need;
            matchOver = match;
            if (!match) {
                until = w.getServer().getTicks() + 60;
                String r = mode == BoutNet.GAUNTLET ? "Bout " + (gauntletWins + 1) + " to " + win.name() : "Round to " + win.name() + " (" + aka.rounds + " - " + ao.rounds + ")";
                call(w, "勝ち", (win == aka ? "AKA" : "AO") + " NO KACHI", how + ": " + why + " " + r, win == aka ? 1 : 2, false);
                return;
            }
            String tail = mode == BoutNet.GAUNTLET ? " Through " + gauntletWins + (gauntletWins == 1 ? " bot." : " bots.") : bestOf > 1 ? " Match " + aka.rounds + " - " + ao.rounds + "." : "";
            call(w, "勝負あり", "SHOBU ARI · " + (win == aka ? "AKA" : "AO") + " NO KACHI", how + ": " + why + tail, win == aka ? 1 : 2, false);
            for (Fighter f : new Fighter[] {aka, ao}) if (f.e instanceof ServerPlayerEntity sp) {
                int base = mode == BoutNet.GAUNTLET ? 15 * gauntletWins : (f == win ? 40 : 10) * (bestOf > 1 ? 2 : 1);
                Shop.add(sp, area.credits(base));
                Shop.xp(sp, f == win ? 60 : 25);
            }
            w.playSound(null, cx, y, cz, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundCategory.PLAYERS, 0.8f, 1f);
        }

        private void draw(ServerWorld w) {
            phase = Phase.DONE;
            matchOver = true;
            until = w.getServer().getTicks() + 80;
            hold();
            call(w, "引き分け", "HIKIWAKE", "Time, and level: a draw", 0, false);
        }

        void cleanup() {
            if (rei != null) {
                rei.close();
                rei = null;
            }
            for (LivingEntity e : new ArrayList<>(points.keySet())) {
                if (e instanceof Dummy) e.discard();
                else if (e instanceof ServerPlayerEntity) {
                    e.setHealth(e.getMaxHealth());
                    resting.add(e.getUuid());
                }
            }
            for (Member m : brawl) {
                if (m.bot) m.e.discard();
                else if (!m.e.isRemoved()) {
                    m.e.setHealth(m.e.getMaxHealth());
                    resting.add(m.e.getUuid());
                    focus(m.e, -1);
                }
            }
            brawl.clear();
            gathered.clear();
            line.clear();
            points.clear();
            glides.clear();
            king = null;
            kothStart = 0;
            kothOver = false;
            matchOver = false;
            lastWinner = null;
            gauntletWins = 0;
            mode = BoutNet.OFFICIAL;
            ServerWorld w = world;
            for (Fighter f : new Fighter[] {aka, ao}) {
                if (f == null) continue;
                if (f.bot) f.e.discard();
                else {
                    f.e.setHealth(f.e.getMaxHealth());
                    resting.add(f.e.getUuid());
                    focus(f.e, -1);
                }
            }
            if (ref != null) ref.discard();
            ref = null;
            aka = ao = null;
            phase = Phase.IDLE;
            if (w != null) scoreboard(w);
        }
    }
}
