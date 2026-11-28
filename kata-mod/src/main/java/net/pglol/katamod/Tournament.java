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
 * Karate bouts on the Budokan's mat (Shobu Sanbon: first to three points).
 *
 * Step onto the mat. If someone else steps on too, it's the two of you; alone for ten seconds, and a
 * fighter bot comes out to meet you. The referee calls it: "Shobu sanbon, hajime!"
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

    enum Phase { IDLE, WAITING, READY, FIGHT, BREAK, DONE }

    static final class Fighter {
        final LivingEntity e;
        final boolean bot;
        final String side;
        int score, fouls, still;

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
        Fighting.LANDED.add(Tournament::landed);
        Fighting.spare = Tournament::fighting;
        ServerLivingEntityEvents.ALLOW_DEATH.register((e, src, amount) -> {
            if (!fighting(e)) return true;
            e.setHealth(1);
            Fighter f = of(e);
            if (f != null && (phase == Phase.FIGHT || phase == Phase.BREAK)) finish(other(f), "Knockout", e.getName().getString() + " is knocked out.");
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
        int ph = switch (phase) { case IDLE -> 0; case WAITING -> 1; case READY -> 2; case FIGHT -> 3; case BREAK -> 4; case DONE -> 5; };
        int left = aka == null ? 0 : Math.max(0, BOUT_TICKS - (w.getServer().getTicks() - started)) / 20;
        int wait = phase == Phase.WAITING ? Math.max(0, WAIT_TICKS - (w.getServer().getTicks() - waitStart)) / 20 : 0;
        for (ServerPlayerEntity p : w.getPlayers()) {
            if (p.squaredDistanceTo(CX, G + 1, CZ) > 48 * 48) continue;
            if (!net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(p, BoutNet.Bout.ID)) continue;
            if (phase == Phase.WAITING && p != waiting) continue;
            int you = aka != null && aka.e == p ? 1 : ao != null && ao.e == p ? 2 : 0;
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(p, new BoutNet.Bout(ph,
                aka == null ? "" : aka.name(), ao == null ? "" : ao.name(), aka == null ? 0 : aka.score, ao == null ? 0 : ao.score,
                aka == null ? 0 : aka.fouls, ao == null ? 0 : ao.fouls, left, you, seq, cKanji, cRomaji, cSub, cSide, cMinor, wait));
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
            case READY, BREAK -> {
                if (!present(w)) return;
                hold(w);
                if (now >= until) {
                    boolean first = aka.score + ao.score + aka.fouls + ao.fouls == 0 && phase == Phase.READY;
                    phase = Phase.FIGHT;
                    // The bot doesn't fly out on the call: it squares up and reads them first.
                    for (Fighter f : new Fighter[] {aka, ao}) if (f.bot && f.e instanceof Dummy d) d.rest(28 + w.getRandom().nextInt(16));
                    if (first) call(w, "勝負始め", "SHOBU SANBON HAJIME", "First to three points", 0, false);
                    else call(w, "続けて始め", "TSUZUKETE HAJIME", "Carry on", 0, false);
                }
            }
            case FIGHT -> {
                if (!present(w)) return;
                if (now % 10 == 0) scoreboard(w);
                if (now - started > BOUT_TICKS) {
                    Fighter win = aka.score > ao.score ? aka : ao.score > aka.score ? ao : null;
                    if (win == null) draw(w);
                    else finish(win, "Time", "Time is up.");
                    return;
                }
                for (Fighter f : new Fighter[] {aka, ao}) {
                    if (f.bot && f.e instanceof Dummy d && now % 10 == 0) d.engage(other(f).e, 40);
                    // Jogai: off the mat (once they've come down off it).
                    if (!onMat(f.e) && (f.e.isOnGround() || f.e.getY() < G + 0.9)) {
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
                if (now >= until) cleanup();
            }
        }
    }

    private static void lookForFighters(ServerWorld w, int now) {
        if (now % 5 != 0) return;
        List<ServerPlayerEntity> on = w.getPlayers(p -> onMat(p) && p.isAlive() && !p.isSpectator() && !RESTING.contains(p.getUuid()));
        if (on.size() >= 2) {
            begin(w, on.get(0), on.get(1));
            return;
        }
        if (on.size() == 1) {
            ServerPlayerEntity p = on.get(0);
            if (phase != Phase.WAITING || waiting != p) {
                phase = Phase.WAITING;
                waiting = p;
                waitStart = now;
                scoreboard(w);
            } else if (now - waitStart >= WAIT_TICKS) {
                Dummy bot = new Dummy(KataEntities.DUMMY, w);
                bot.refreshPositionAndAngles(AO_MARK.x, AO_MARK.y, AO_MARK.z, 90, 0);
                bot.setCustomName(Text.literal("Kata bot"));
                bot.setHome(BlockPos.ofFloored(AO_MARK));
                w.spawnEntity(bot);
                begin(w, p, bot);
            } else if ((now - waitStart) % 10 == 0) scoreboard(w);
        } else if (phase == Phase.WAITING) {
            phase = Phase.IDLE;
            scoreboard(w); // (the waiting card goes)
            waiting = null;
        }
    }

    /** Any dummy on (or right by) the mat that isn't fighting this bout: a leftover bot, a training dummy. */
    private static void clearMat(ServerWorld w, LivingEntity keep) {
        var box = new net.minecraft.util.math.Box(X0 - 2, G - 1, Z0 - 2, X1 + 3, G + 6, Z1 + 3);
        for (Dummy d : w.getEntitiesByClass(Dummy.class, box, d -> d != keep)) d.discard();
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
        until = started + 40;
        call(w, "礼", "REI", aka.name() + "  vs  " + ao.name(), 0, false);
    }

    /** Both still there, in this world, alive: otherwise the one who stayed wins. */
    private static boolean present(ServerWorld w) {
        for (Fighter f : new Fighter[] {aka, ao}) {
            boolean gone = f.e.isRemoved() || !f.e.isAlive() || f.e.getWorld() != w || (f.e instanceof ServerPlayerEntity p && (p.isDisconnected() || p.isSpectator()));
            if (gone) {
                finish(other(f), "Kiken", f.name() + " left the bout.");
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
        ServerWorld w = aka != null && aka.e.getWorld() instanceof ServerWorld sw ? sw : null;
        aka = ao = null;
        phase = Phase.IDLE;
        if (w != null) scoreboard(w); // (the card goes)
    }
}
