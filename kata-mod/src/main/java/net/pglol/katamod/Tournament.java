package net.pglol.katamod;

import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.network.packet.s2c.play.SubtitleS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleFadeS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleS2CPacket;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.pglol.kata.Dummy;
import net.pglol.kata.Fighting;
import net.pglol.kata.KataEntities;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Bouts on the Budokan's mat. The first one on it chooses the bout (a setup card), and who against:
 *  - Shobu Sanbon (official): points, first to three, the referee calling fouls (below).
 *  - Kenka (knockout): a free fight, first knocked out loses; out of the mat is only a reset. A bot here
 *    is a real fighter, with your health.
 *  - Oyama no Taisho (king of the hill): the rest line up at the mat's side; the king defends it against
 *    each in turn, first out of the mat (or knocked out) loses; a win is a point and the winner holds the
 *    mat. Three minutes: most points wins.
 * Against a challenger (whoever steps on next, or lines up), or bots. Every bout opens with the bow (rei):
 * both bow, and honour is shown.
 *
 * Shobu Sanbon: the referee calls it: "Shobu sanbon, hajime!"
 *
 * Scoring, as in a real kumite, for clean, controlled strikes that land (a blocked one scores nothing):
 *  - Yuko (1): a punch, palm or elbow to the head or body
 *  - Waza-ari (2): a kick to the body
 *  - Ippon (3): a kick to the head, or a strike that puts them down
 * Each point: "Yame!", both back to their marks, "Tsuzukete hajime!".
 *
 * Fouls (the referee watches for them; a foul scores nothing):
 *  - striking the legs or joints (a sweep that takes them down is legal, and scores nothing itself)
 *  - striking the back of the head
 *  - striking after "Yame"
 *  - jogai: leaving the mat (and it's reset)
 * Penalties: a warning (chukoku), then keikoku and hansoku-chui (each gives the other a point), then
 * hansoku: disqualified.
 *
 * It ends at three points, a knockout (nobody dies on the mat: a finishing blow leaves them on their
 * feet's last breath, and the bout is theirs who threw it), a tap-out (hold crouch still for three
 * seconds, or /tapout), a disqualification, someone leaving, or three minutes (most points; level is a
 * draw, hikiwake).
 */
public final class Tournament {
    private Tournament() {}

    static final int CX = Town.lx(1) + 43, CZ = Town.lz(2) + 43, G = Town.G;
    /** The mat, inclusive blocks (the red-bordered blue square inside the wooden rim). */
    static final int X0 = CX - 6, X1 = CX + 5, Z0 = CZ - 6, Z1 = CZ + 5;
    static final Vec3d AKA_MARK = new Vec3d(CX - 3, G + 1, CZ), AO_MARK = new Vec3d(CX + 3, G + 1, CZ);
    static final int BOUT_TICKS = 3 * 60 * 20, WAIT_TICKS = 200;

    enum Phase { IDLE, SETUP, WAITING, LINEUP, READY, FIGHT, BREAK, DONE }

    static int mode = BoutNet.OFFICIAL;
    private static boolean bots;
    private static ServerPlayerEntity chooser;
    private static int setupAt;
    static final int SETUP_TICKS = 30 * 20, KOTH_TICKS = 3 * 60 * 20, LINE_WAIT = 10 * 20;
    // King of the hill: the line (next first), everyone's points, when the three minutes started.
    private static final List<LivingEntity> LINE = new java.util.ArrayList<>();
    private static final java.util.Map<LivingEntity, Integer> POINTS = new java.util.LinkedHashMap<>();
    private static int kothStart, lineAt;
    private static LivingEntity king;
    private static HonorEvent rei;
    private static int botBowAt;

    static final class Fighter {
        final LivingEntity e;
        final boolean bot;
        final String side;
        int score, fouls, still;
        boolean bowed;

        Fighter(LivingEntity e, boolean bot, String side) {
            this.e = e;
            this.bot = bot;
            this.side = side;
        }

        String name() {
            return bot ? "the bot" : e.getName().getString();
        }
    }

    private static Phase phase = Phase.IDLE;
    private static int until, started;
    private static Fighter aka, ao;
    private static VillagerEntity ref;
    private static ServerPlayerEntity waiting;
    private static int waitStart;
    /** Fought just now: they step off the mat before they can be matched again. */
    private static final Set<UUID> RESTING = new HashSet<>();

    static void register() {
        ServerTickEvents.END_SERVER_TICK.register(Tournament::tick);
        net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.registerGlobalReceiver(BoutNet.Choose.ID, (payload, ctx) -> chosen(ctx.player(), payload.mode(), payload.bots()));
        Fighting.LANDED.add(Tournament::landed);
        Fighting.spare = Tournament::fighting;
        ServerLivingEntityEvents.ALLOW_DEATH.register((e, src, amount) -> {
            if (!fighting(e)) return true;
            e.setHealth(1);
            Fighter f = of(e);
            if (f != null && (phase == Phase.FIGHT || phase == Phase.BREAK)) knockedOut(f);
            return false;
        });
        CommandRegistrationCallback.EVENT.register((d, reg, env) -> d.register(CommandManager.literal("tapout").executes(c -> {
            ServerPlayerEntity p = c.getSource().getPlayerOrThrow();
            Fighter f = of(p);
            if (f == null || phase == Phase.DONE) {
                c.getSource().sendFeedback(() -> Text.literal("You're not in a bout."), false);
                return 0;
            }
            finish(other(f), "Kiken", f.name() + " taps out.");
            return 1;
        })));
    }

    static boolean fighting(LivingEntity e) {
        return (aka != null && aka.e == e) || (ao != null && ao.e == e);
    }

    private static Fighter of(Entity e) {
        return aka != null && aka.e == e ? aka : ao != null && ao.e == e ? ao : null;
    }

    private static Fighter other(Fighter f) {
        return f == aka ? ao : aka;
    }

    static boolean onMat(Entity e) {
        double x = e.getX(), z = e.getZ(), y = e.getY();
        return x >= X0 && x < X1 + 1 && z >= Z0 && z < Z1 + 1 && y >= G + 0.5 && y < G + 5;
    }

    private static ServerWorld world(MinecraftServer s) {
        return s.getWorld(Town.WORLD);
    }

    // ---- the referee's voice: the scorecard and its calls, for everyone near the mat ----

    private static int seq;
    private static String cKanji = "", cRomaji = "", cSub = "";
    private static int cSide;
    private static boolean cMinor;

    /** A call: kanji and romaji big on the scorecard, a line under; side 1 aka, 2 ao, 3 a foul, 0 the referee's. */
    private static void call(ServerWorld w, String kanji, String romaji, String sub, int side, boolean minor) {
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
        if (!minor) w.playSound(null, CX, G + 1, CZ, SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(), SoundCategory.PLAYERS, 0.9f, romaji.startsWith("YAME") ? 0.8f : 1.2f);
        scoreboard(w);
    }

    private static void scoreboard(ServerWorld w) {
        int ph = switch (phase) { case IDLE -> 0; case WAITING -> 1; case READY -> 2; case FIGHT -> 3; case BREAK -> 4; case DONE -> 5; case SETUP -> 6; case LINEUP -> 7; };
        int now = w.getServer().getTicks();
        int left = mode == BoutNet.KOTH && kothStart > 0 ? Math.max(0, KOTH_TICKS - (now - kothStart)) / 20
            : aka == null ? 0 : Math.max(0, BOUT_TICKS - (now - started)) / 20;
        int wait = phase == Phase.LINEUP && !LINE.isEmpty() ? Math.max(0, LINE_WAIT - (now - lineAt)) / 20 : 0;
        StringBuilder line = new StringBuilder();
        for (LivingEntity e : LINE) {
            if (line.length() > 0) line.append(',');
            line.append(nameOf(e)).append(':').append(POINTS.getOrDefault(e, 0));
        }
        int akaS = aka == null ? 0 : mode == BoutNet.KOTH ? POINTS.getOrDefault(aka.e, 0) : aka.score;
        int aoS = ao == null ? 0 : mode == BoutNet.KOTH ? POINTS.getOrDefault(ao.e, 0) : ao.score;
        String akaN = aka != null ? aka.name() : phase == Phase.LINEUP && king != null ? nameOf(king) : phase == Phase.SETUP && chooser != null ? nameOf(chooser) : "";
        for (ServerPlayerEntity p : w.getPlayers()) {
            if (p.squaredDistanceTo(CX, G + 1, CZ) > 48 * 48) continue;
            if (!net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(p, BoutNet.Bout.ID)) continue;
            int you = aka != null && aka.e == p ? 1 : ao != null && ao.e == p ? 2 : 0;
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(p, new BoutNet.Bout(ph,
                akaN, ao == null ? "" : ao.name(), akaS, aoS,
                aka == null ? 0 : aka.fouls, ao == null ? 0 : ao.fouls, left, you, seq, cKanji, cRomaji, cSub, cSide, cMinor, wait,
                mode, hp(aka), hp(ao), line.toString()));
        }
    }

    private static int hp(Fighter f) {
        return f == null ? 0 : Math.round(100 * Math.max(0, f.e.getHealth()) / Math.max(1, f.e.getMaxHealth()));
    }

    static String nameOf(LivingEntity e) {
        return e instanceof ServerPlayerEntity ? e.getName().getString() : e.hasCustomName() ? e.getCustomName().getString() : "the bot";
    }

    // ---- setting the bout up ----

    private static void setup(ServerPlayerEntity p, int now) {
        phase = Phase.SETUP;
        chooser = p;
        setupAt = now;
        if (net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(p, BoutNet.Setup.ID))
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(p, new BoutNet.Setup(true));
        else chosen(p, BoutNet.OFFICIAL, 1); // no card to show: the official bout, against a bot
    }

    private static void closeSetup() {
        if (chooser != null && net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(chooser, BoutNet.Setup.ID))
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(chooser, new BoutNet.Setup(false));
    }

    /** The card's answer: the bout and the opponent (or -1: stepping aside). */
    static void chosen(ServerPlayerEntity p, int m, int withBots) {
        if (phase != Phase.SETUP || p != chooser) return;
        ServerWorld w = (ServerWorld) p.getWorld();
        int now = w.getServer().getTicks();
        if (m < 0 || m > 2 || !onMat(p)) {
            RESTING.add(p.getUuid()); // off the mat before it asks again
            chooser = null;
            phase = Phase.IDLE;
            scoreboard(w);
            return;
        }
        mode = m;
        bots = withBots == 1;
        chooser = null;
        if (mode == BoutNet.KOTH) {
            LINE.clear();
            POINTS.clear();
            king = p;
            POINTS.put(p, 0);
            kothStart = 0;
            phase = Phase.LINEUP;
            lineAt = now;
            if (bots) for (int i = 0; i < 3; i++) joinLine(w, spawnBot(w, linePos(i), true, p), now);
            call(w, "お山の大将", "OYAMA NO TAISHO", bots ? "The line is formed" : "Step onto the mat to join the line", 0, true);
            return;
        }
        if (bots) {
            begin(w, p, spawnBot(w, AO_MARK, mode == BoutNet.KNOCKOUT, p));
            return;
        }
        phase = Phase.WAITING;
        waiting = p;
        waitStart = now;
        scoreboard(w);
    }

    private static Dummy spawnBot(ServerWorld w, Vec3d at, boolean fighter, LivingEntity like) {
        Dummy bot = new Dummy(KataEntities.DUMMY, w);
        bot.refreshPositionAndAngles(at.x, at.y, at.z, 90, 0);
        bot.setCustomName(Text.literal("Kata bot"));
        bot.setHome(BlockPos.ofFloored(at));
        bot.respawn = false; // the bout's: gone with the bout
        bot.mortal = fighter; // a points bout's bot can't be put down
        if (fighter) {
            // A real fighter: your health, and it can be put down.
            bot.mortal = true;
            var hp = bot.getAttributeInstance(net.minecraft.entity.attribute.EntityAttributes.GENERIC_MAX_HEALTH);
            if (hp != null) hp.setBaseValue(like.getMaxHealth());
            bot.setHealth(like.getMaxHealth());
        }
        w.spawnEntity(bot);
        return bot;
    }

    /** Where the line stands: along the mat's north edge, just off it, first nearest the middle. */
    private static Vec3d linePos(int i) {
        return new Vec3d(CX + 0.5 - 4 + i * 1.6, G + 1, Z0 - 1.2);
    }

    private static void joinLine(ServerWorld w, LivingEntity e, int now) {
        if (LINE.contains(e) || e == king) return;
        if (LINE.isEmpty()) lineAt = now;
        LINE.add(e);
        POINTS.putIfAbsent(e, 0);
        place(e, linePos(LINE.size() - 1), 180);
        scoreboard(w);
    }

    private static void standLine() {
        for (int i = 0; i < LINE.size(); i++) {
            LivingEntity e = LINE.get(i);
            if (e instanceof Dummy d) {
                d.calm();
                Vec3d at = linePos(i);
                if (d.squaredDistanceTo(at) > 0.5) place(d, at, 180);
            }
        }
    }

    // ---- the bout ----

    static void tick(MinecraftServer server) {
        ServerWorld w = world(server);
        if (w == null) return;
        int now = server.getTicks();
        RESTING.removeIf(id -> {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(id);
            return p == null || !onMat(p);
        });
        if (phase == Phase.IDLE && now % 100 == 0) {
            var box = new net.minecraft.util.math.Box(X0 - 2, G - 1, Z0 - 2, X1 + 3, G + 6, Z1 + 3);
            for (Dummy d : w.getEntitiesByClass(Dummy.class, box, d -> d.hasCustomName() && "Kata bot".equals(d.getCustomName().getString()))) d.discard();
            for (VillagerEntity v : w.getEntitiesByClass(VillagerEntity.class, box.expand(2), v -> v != ref && v.hasCustomName() && "Referee".equals(v.getCustomName().getString()))) v.discard();
        }
        switch (phase) {
            case IDLE, WAITING -> lookForFighters(w, now);
            case SETUP -> {
                // Off the mat (or too long choosing): it's off.
                if (chooser == null || chooser.isRemoved() || !onMat(chooser) || now - setupAt > SETUP_TICKS) {
                    closeSetup();
                    if (chooser != null) RESTING.add(chooser.getUuid());
                    chooser = null;
                    phase = Phase.IDLE;
                    scoreboard(w);
                } else if (now % 20 == 0) scoreboard(w);
            }
            case LINEUP -> lineup(w, now);
            case READY, BREAK -> {
                if (!present(w)) return;
                hold(w);
                if (mode == BoutNet.KOTH) standLine();
                // The bow: a bot returns it (a moment after yours, or in its own time).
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
                    boolean first = aka.score + ao.score + aka.fouls + ao.fouls == 0 && phase == Phase.READY;
                    phase = Phase.FIGHT;
                    // The bot doesn't fly out on the call: it squares up and reads them first.
                    for (Fighter f : new Fighter[] {aka, ao}) if (f.bot && f.e instanceof Dummy d) d.rest(28 + w.getRandom().nextInt(16));
                    if (!first) call(w, "続けて始め", "TSUZUKETE HAJIME", "Carry on", 0, false);
                    else if (mode == BoutNet.OFFICIAL) call(w, "勝負始め", "SHOBU SANBON HAJIME", "First to three points", 0, false);
                    else if (mode == BoutNet.KNOCKOUT) call(w, "始め", "HAJIME", "First knocked out loses", 0, false);
                    else call(w, "始め", "HAJIME", "Out of the mat loses", 0, false);
                }
            }
            case FIGHT -> {
                if (!present(w)) return;
                if (now % 10 == 0) scoreboard(w);
                if (mode == BoutNet.KOTH) {
                    standLine();
                    if (kothTimeUp(w, now)) return;
                    for (Fighter f : new Fighter[] {aka, ao}) {
                        if (f.bot && f.e instanceof Dummy d && now % 10 == 0) d.engage(other(f).e, 40);
                        // Out of the mat: the round lost.
                        if (!onMat(f.e) && (f.e.isOnGround() || f.e.getY() < G + 0.9)) {
                            round(w, other(f), f, nameOf(f.e) + " is off the mat.");
                            return;
                        }
                    }
                    return;
                }
                if (now - started > BOUT_TICKS) {
                    if (mode == BoutNet.KNOCKOUT) {
                        // Time, nobody down: whoever's taken less.
                        Fighter win = hp(aka) > hp(ao) ? aka : hp(ao) > hp(aka) ? ao : null;
                        if (win == null) draw(w);
                        else finish(win, "Time", nameOf(win.e) + " has more left.");
                        return;
                    }
                    Fighter win = aka.score > ao.score ? aka : ao.score > aka.score ? ao : null;
                    if (win == null) draw(w);
                    else finish(win, "Time", "Time is up.");
                    return;
                }
                for (Fighter f : new Fighter[] {aka, ao}) {
                    if (f.bot && f.e instanceof Dummy d && now % 10 == 0) d.engage(other(f).e, 40);
                    // Jogai: off the mat (once they've come down off it).
                    if (!onMat(f.e) && (f.e.isOnGround() || f.e.getY() < G + 0.9)) {
                        if (mode == BoutNet.KNOCKOUT) {
                            // A free fight: out of the mat is only a reset.
                            breakAndReset(w, 40);
                            call(w, "場外", "JOGAI", "Back to the marks", 3, true);
                            return;
                        }
                        foul(w, f, "Jogai", "out of the mat");
                        if (phase == Phase.FIGHT) breakAndReset(w, 50);
                        return;
                    }
                    // A tap-out: holding crouch, still, for three seconds.
                    if (f.e instanceof ServerPlayerEntity p && p.isSneaking() && p.getVelocity().horizontalLengthSquared() < 0.002) {
                        if (++f.still >= 60) {
                            finish(other(f), "Kiken", f.name() + " taps out.");
                            return;
                        }
                    } else f.still = 0;
                }
            }
            case DONE -> {
                if (mode == BoutNet.KOTH) standLine();
                if (now >= until) {
                    // King of the hill carries on between rounds until the time's up.
                    if (mode == BoutNet.KOTH && kothStart > 0 && !kothOver) nextRound(w, now);
                    else cleanup();
                }
            }
        }
    }

    private static boolean kothOver;

    /** King of the hill, before a round: the line forming (people stepping on join it), then the next round. */
    private static void lineup(ServerWorld w, int now) {
        if (king == null || king.isRemoved() || !king.isAlive() || (king instanceof ServerPlayerEntity kp && kp.isDisconnected())) {
            endKoth(w, "The king left.");
            return;
        }
        // Anyone else stepping on the mat joins the line.
        for (ServerPlayerEntity p : w.getPlayers(p -> onMat(p) && p != king && p.isAlive() && !p.isSpectator() && !LINE.contains(p))) joinLine(w, p, now);
        // People wandering off leave it.
        LINE.removeIf(e -> e.isRemoved() || !e.isAlive() || e.squaredDistanceTo(CX, G + 1, CZ) > 20 * 20);
        standLine();
        if (kothStart > 0 && kothTimeUp(w, now)) return;
        if (LINE.isEmpty()) {
            if (now % 20 == 0) scoreboard(w);
            return;
        }
        int wait = bots && kothStart == 0 ? 60 : kothStart == 0 ? LINE_WAIT : 30;
        if (now - lineAt >= wait) {
            if (kothStart == 0) kothStart = now;
            LivingEntity next = LINE.remove(0);
            begin(w, king, next);
        } else if (now % 10 == 0) scoreboard(w);
    }

    private static boolean kothTimeUp(ServerWorld w, int now) {
        if (kothStart == 0 || now - kothStart < KOTH_TICKS) return false;
        LivingEntity best = null;
        int top = -1;
        boolean tie = false;
        for (var en : POINTS.entrySet()) {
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
                Shop.add(sp, 60);
                Shop.xp(sp, 80);
            }
        }
        return true;
    }

    private static void endKoth(ServerWorld w, String why) {
        kothOver = true;
        phase = Phase.DONE;
        until = w.getServer().getTicks() + 100;
        for (LivingEntity e : POINTS.keySet()) if (e instanceof ServerPlayerEntity sp) Shop.add(sp, 10 + 6 * POINTS.getOrDefault(e, 0));
        call(w, "勝負あり", "SHOBU ARI", why, 0, false);
        w.playSound(null, CX, G + 1, CZ, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundCategory.PLAYERS, 0.8f, 1f);
    }

    /** A king of the hill round over: a point to the winner, who holds the mat; the loser to the back of the line. */
    private static void round(ServerWorld w, Fighter win, Fighter lose, String why) {
        POINTS.merge(win.e, 1, Integer::sum);
        king = win.e;
        lose.e.setHealth(lose.e.getMaxHealth());
        win.e.setHealth(win.e.getMaxHealth());
        if (!lose.e.isRemoved() && lose.e.isAlive() && lose.e.squaredDistanceTo(CX, G + 1, CZ) < 20 * 20) {
            LINE.add(lose.e);
            place(lose.e, linePos(LINE.size() - 1), 180);
        }
        phase = Phase.DONE;
        kothOver = false;
        until = w.getServer().getTicks() + 50;
        hold(w);
        call(w, "勝ち", (win == aka ? "AKA" : "AO") + " NO KACHI", why + " A point to " + nameOf(win.e), win == aka ? 1 : 2, false);
    }

    private static void nextRound(ServerWorld w, int now) {
        aka = ao = null;
        phase = Phase.LINEUP;
        lineAt = now;
        if (king != null) place(king, AKA_MARK, -90);
        scoreboard(w);
    }

    private static void knockedOut(Fighter f) {
        ServerWorld w = (ServerWorld) f.e.getWorld();
        if (mode == BoutNet.KOTH) round(w, other(f), f, nameOf(f.e) + " is knocked out.");
        else finish(other(f), "Knockout", f.name() + " is knocked out.");
    }

    private static void lookForFighters(ServerWorld w, int now) {
        if (now % 5 != 0) return;
        List<ServerPlayerEntity> on = w.getPlayers(p -> onMat(p) && p.isAlive() && !p.isSpectator() && !RESTING.contains(p.getUuid()));
        if (phase == Phase.IDLE) {
            // The first one on chooses the bout.
            if (!on.isEmpty()) setup(on.get(0), now);
            return;
        }
        // Waiting on a challenger: whoever else steps on.
        if (waiting == null || !onMat(waiting) || waiting.isRemoved()) {
            phase = Phase.IDLE;
            scoreboard(w); // (the waiting card goes)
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

    /** Any dummy on (or right by) the mat that isn't fighting this bout: a leftover bot, a training dummy. */
    private static void clearMat(ServerWorld w, LivingEntity keep) {
        var box = new net.minecraft.util.math.Box(X0 - 2, G - 1, Z0 - 2, X1 + 3, G + 6, Z1 + 3);
        for (Dummy d : w.getEntitiesByClass(Dummy.class, box, d -> d != keep && !POINTS.containsKey(d))) d.discard(); // (the line stays)
    }

    private static void begin(ServerWorld w, LivingEntity a, LivingEntity b) {
        clearMat(w, b instanceof Dummy ? b : null);
        aka = new Fighter(a, a instanceof Dummy, "AKA");
        ao = new Fighter(b, b instanceof Dummy, "AO");
        waiting = null;
        if (ref == null || ref.isRemoved()) {
            ref = EntityType.VILLAGER.create(w);
            if (ref != null) {
                ref.refreshPositionAndAngles(CX + 0.5, G + 1, Z1 + 1.5, 180, 0);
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
        reset(w);
        phase = Phase.READY;
        // Rei: a moment for the bow (both bowing shows honour, and the bout starts sooner).
        until = started + 110;
        botBowAt = 0;
        if (rei != null) rei.close();
        rei = HonorEvent.open("bout", () -> {
            call(w, "礼", "REI", "Honour shown", 0, true);
            until = Math.min(until, w.getServer().getTicks() + 30);
        }, aka.e, ao.e);
        call(w, "礼", "REI", aka.name() + "  vs  " + ao.name(), 0, false);
    }

    /** Both still there, in this world, alive: otherwise the one who stayed wins. */
    private static boolean present(ServerWorld w) {
        for (Fighter f : new Fighter[] {aka, ao}) {
            boolean gone = f.e.isRemoved() || !f.e.isAlive() || f.e.getWorld() != w || (f.e instanceof ServerPlayerEntity p && (p.isDisconnected() || p.isSpectator()));
            if (gone) {
                if (mode == BoutNet.KOTH) {
                    POINTS.remove(f.e);
                    if (f.e == king) king = other(f).e;
                    round(w, other(f), f, nameOf(f.e) + " left.");
                    LINE.remove(f.e);
                } else finish(other(f), "Kiken", f.name() + " left the bout.");
                return false;
            }
        }
        return true;
    }

    /** Between calls: both stay at their marks, and the bot holds off. */
    private static void hold(ServerWorld w) {
        for (Fighter f : new Fighter[] {aka, ao}) if (f.bot && f.e instanceof Dummy d) d.calm();
    }

    private static void reset(ServerWorld w) {
        place(aka.e, AKA_MARK, -90);
        place(ao.e, AO_MARK, 90);
    }

    private static void place(LivingEntity e, Vec3d at, float yaw) {
        if (e instanceof ServerPlayerEntity p) p.teleport((ServerWorld) p.getWorld(), at.x, at.y, at.z, yaw, 0);
        else {
            e.refreshPositionAndAngles(at.x, at.y, at.z, yaw, 0);
            e.setHeadYaw(yaw);
            e.setBodyYaw(yaw);
        }
        e.setVelocity(Vec3d.ZERO);
        e.velocityModified = true;
    }

    private static void breakAndReset(ServerWorld w, int ticks) {
        phase = Phase.BREAK;
        until = w.getServer().getTicks() + ticks;
        hold(w);
        reset(w);
    }

    /** A strike landed (Kata's own hook): the referee judges it. */
    static void landed(LivingEntity by, LivingEntity t, Fighting.Move m, Fighting.Part part, float power, boolean down) {
        Fighter a = of(by), b = of(t);
        if (a == null || b == null || a == b || !(by.getWorld() instanceof ServerWorld w)) return;
        if (mode != BoutNet.OFFICIAL) {
            // Free fighting: no fouls, no points; down to their last breath is a knockout.
            if (phase == Phase.FIGHT && t.getHealth() <= 1.01f) knockedOut(b);
            return;
        }
        if (phase == Phase.BREAK) {
            foul(w, a, "Foul", "striking after yame");
            return;
        }
        if (phase != Phase.FIGHT) return;
        boolean kick = m.leg();
        // From behind: the attacker is behind the one struck.
        Vec3d face = Vec3d.fromPolar(0, t.getYaw()), to = by.getPos().subtract(t.getPos()).multiply(1, 0, 1);
        boolean behind = to.lengthSquared() > 1e-4 && to.normalize().dotProduct(face) < -0.35;
        boolean sweep = m.path() == Fighting.Path.LOW_KICK && down;
        // A body kick that clips the thigh on its way in is judged as the body kick it was: only a strike
        // aimed at the legs (a low kick that doesn't sweep) is the foul.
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
            // Caught on the arms, or a sweep: it landed, but it doesn't score (the referee says so).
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
        // Out on their feet: a knockout.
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

    private static void foul(ServerWorld w, Fighter f, String what, String why) {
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
        if (o.score >= 3) {
            finish(o, "Shobu ari", f.name() + " fouled out of it.");
            return;
        }
        breakAndReset(w, 50);
        call(w, what.equals("Jogai") ? "場外" : pk, (what.equals("Jogai") ? "JOGAI · " : "") + pen, f.name() + ": " + why + (f.fouls >= 2 ? ". A point to " + o.name() : ""), 3, false);
    }

    private static void finish(Fighter win, String how, String why) {
        if (win == null || phase == Phase.DONE) return;
        ServerWorld w = (ServerWorld) win.e.getWorld();
        phase = Phase.DONE;
        until = w.getServer().getTicks() + 80;
        hold(w);
        call(w, "勝負あり", "SHOBU ARI · " + (win == aka ? "AKA" : "AO") + " NO KACHI", how + ": " + why, win == aka ? 1 : 2, false);
        // Credits for the bout: more for the win.
        for (Fighter f : new Fighter[] {aka, ao}) if (f.e instanceof ServerPlayerEntity sp) {
            Shop.add(sp, f == win ? 40 : 10);
            Shop.xp(sp, f == win ? 60 : 25); // and the season pass
        }
        w.playSound(null, CX, G + 1, CZ, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundCategory.PLAYERS, 0.8f, 1f);
    }

    private static void draw(ServerWorld w) {
        phase = Phase.DONE;
        until = w.getServer().getTicks() + 80;
        hold(w);
        call(w, "引き分け", "HIKIWAKE", "Time, and level: a draw", 0, false);
    }

    private static void cleanup() {
        if (rei != null) {
            rei.close();
            rei = null;
        }
        for (LivingEntity e : new java.util.ArrayList<>(POINTS.keySet())) {
            if (e instanceof Dummy) e.discard();
            else if (e instanceof ServerPlayerEntity) {
                e.setHealth(e.getMaxHealth());
                RESTING.add(e.getUuid());
            }
        }
        LINE.clear();
        POINTS.clear();
        king = null;
        kothStart = 0;
        kothOver = false;
        mode = BoutNet.OFFICIAL;
        for (Fighter f : new Fighter[] {aka, ao}) {
            if (f == null) continue;
            if (f.bot) f.e.discard();
            else {
                f.e.setHealth(f.e.getMaxHealth());
                RESTING.add(f.e.getUuid());
            }
        }
        if (ref != null) ref.discard();
        ref = null;
        ServerWorld w = aka != null && aka.e.getWorld() instanceof ServerWorld sw ? sw : ref != null && ref.getWorld() instanceof ServerWorld rw ? rw : null;
        aka = ao = null;
        phase = Phase.IDLE;
        if (w != null) scoreboard(w); // (the card goes)
    }
}
