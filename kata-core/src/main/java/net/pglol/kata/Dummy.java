package net.pglol.kata;

import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.ai.goal.LookAtEntityGoal;
import net.minecraft.entity.attribute.DefaultAttributeContainer;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.damage.DamageTypes;
import net.minecraft.entity.data.DataTracker;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.data.TrackedDataHandlerRegistry;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.PathAwareEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/**
 * A sparring partner, and the template for Kata's NPC fighters.
 *
 * Left alone it stands easy at its spot. Hit it and it fights back, deciding each tick what to do
 * (see decide): close in, keep its spacing, strike (strings of one to three, countering out of a
 * block), guard, or take it to the air (a jump at them, a second jump with a flip near the top,
 * air strikes in reach). A strike coming at it (anticipate) it reads like a person: guards it on the
 * right side, dodges it (back, or aside from a straight line, with the same i-frames a player gets),
 * or misreads it. Its striking limb glows as it comes, like a player's. Leave it be and it walks back
 * to its spot and settles; it never goes down for good, and heals while it rests.
 */
public class Dummy extends PathAwareEntity {
    private static final TrackedData<Boolean> GUARD = DataTracker.registerData(Dummy.class, TrackedDataHandlerRegistry.BOOLEAN);
    /** The move it's throwing (a Fighting.MOVES id, -1 none), when it started (age), and which limb. */
    private static final TrackedData<Integer> MOVE = DataTracker.registerData(Dummy.class, TrackedDataHandlerRegistry.INTEGER);
    private static final TrackedData<Integer> MOVE_AT = DataTracker.registerData(Dummy.class, TrackedDataHandlerRegistry.INTEGER);
    /** Knocked down (ticks left), staggered (ticks left), and the last block/parry (age, kind). */
    private static final TrackedData<Integer> DOWN = DataTracker.registerData(Dummy.class, TrackedDataHandlerRegistry.INTEGER);
    /** Stuck stunned against a wall it was knocked into (ticks left), and which way the wall is. */
    private static final TrackedData<Integer> SPLAT = DataTracker.registerData(Dummy.class, TrackedDataHandlerRegistry.INTEGER);
    private static final TrackedData<Integer> SPLAT_DIR = DataTracker.registerData(Dummy.class, TrackedDataHandlerRegistry.INTEGER);
    private static final TrackedData<Integer> STAGGER = DataTracker.registerData(Dummy.class, TrackedDataHandlerRegistry.INTEGER);
    private static final TrackedData<Integer> REACT_AT = DataTracker.registerData(Dummy.class, TrackedDataHandlerRegistry.INTEGER);
    private static final TrackedData<Integer> REACT = DataTracker.registerData(Dummy.class, TrackedDataHandlerRegistry.INTEGER);
    /** How it's blocking: 0 a plain high guard, 1 meeting it with the right arm, 2 the left arm, 3 a knee checking a kick. */
    private static final TrackedData<Integer> BLOCK = DataTracker.registerData(Dummy.class, TrackedDataHandlerRegistry.INTEGER);
    /** Who it's fighting (entity id, -1 for no one): every screen aims its strikes at them. */
    private static final TrackedData<Integer> FOE = DataTracker.registerData(Dummy.class, TrackedDataHandlerRegistry.INTEGER);
    /** Counts every time it's knocked about while down (the client puts each one into its ragdoll). */
    private static final TrackedData<Integer> KNOCKS = DataTracker.registerData(Dummy.class, TrackedDataHandlerRegistry.INTEGER);
    /** The last knock's velocity (packed), sent with the knock itself so its body flies with it. */
    private static final TrackedData<Integer> KNOCK_V = DataTracker.registerData(Dummy.class, TrackedDataHandlerRegistry.INTEGER);

    /** Reactions shown on the client: 1 blocked from the right, 2 from the left, 3 parried, 4 caught a kick, 5 guard broken. */
    public static final int BLOCK_R = 1, BLOCK_L = 2, PARRY = 3, CATCH = 4, BROKEN = 5;

    private BlockPos home;
    private LivingEntity foe;

    /** In a fight with someone (even someone too far off for this screen to have loaded). */
    public boolean inFight() {
        return getWorld().isClient ? dataTracker.get(FOE) >= 0 : foe != null;
    }

    /** Who it's fighting, on either side (null for no one). */
    public LivingEntity foe() {
        if (!getWorld().isClient) return foe;
        int id = dataTracker.get(FOE);
        return id >= 0 && getWorld().getEntityById(id) instanceof LivingEntity l ? l : null;
    }
    private int calmAt, guardAt = -999, guardUntil, raiseAt = -1, cooldown = 40, contactAt = -1;
    private Fighting.Move swing;
    private int stuck, string, airCooldown, dodgeAt = -1, dodgeDir;
    /** The lunge behind its strike: how far it still carries it in, over how many ticks. */
    private double lungeLeft;
    private int retreatUntil, circle = 1, reelUntil;
    private int lungeTicks;
    private boolean secondJump;

    public Dummy(EntityType<? extends PathAwareEntity> type, World world) {
        super(type, world);
        setPersistent();
    }

    public static DefaultAttributeContainer.Builder attributes() {
        return MobEntity.createMobAttributes()
            .add(EntityAttributes.GENERIC_MAX_HEALTH, 40)
            .add(EntityAttributes.GENERIC_MOVEMENT_SPEED, 0.3)
            .add(EntityAttributes.GENERIC_FOLLOW_RANGE, 24)
            .add(EntityAttributes.GENERIC_KNOCKBACK_RESISTANCE, 0.3);
    }

    @Override
    protected void initDataTracker(DataTracker.Builder b) {
        super.initDataTracker(b);
        b.add(GUARD, false);
        b.add(MOVE, -1);
        b.add(MOVE_AT, 0);
        b.add(DOWN, 0);
        b.add(SPLAT, 0);
        b.add(SPLAT_DIR, 0);
        b.add(STAGGER, 0);
        b.add(REACT_AT, -999);
        b.add(REACT, 0);
        b.add(KNOCKS, 0);
        b.add(KNOCK_V, Fighting.packVelocity(Vec3d.ZERO));
        b.add(BLOCK, 0);
        b.add(FOE, -1);
    }

    @Override
    protected void initGoals() {
        goalSelector.add(5, new LookAtEntityGoal(this, PlayerEntity.class, 10));
    }

    // ---- what the client shows ----

    public boolean guarding() {
        return dataTracker.get(GUARD);
    }

    public int guardAge() {
        return guarding() ? age - guardAt : 999;
    }

    public int move() {
        return dataTracker.get(MOVE);
    }

    public int moveAge() {
        return getWorld().isClient ? age - cMoveAt : age - dataTracker.get(MOVE_AT);
    }

    // The server's clock isn't this screen's (a body's age starts again from 0 each time this screen
    // loads it: joining, respawning, coming back into range), so on a screen a move's and a reaction's
    // start are taken from when the screen hears of them, not from the server's tick numbers.
    private int cMoveAt, cReactAt = -9999, lastMoveAt = Integer.MIN_VALUE;

    @Override
    public void onTrackedDataSet(TrackedData<?> data) {
        super.onTrackedDataSet(data);
        if (!getWorld().isClient) return;
        if (MOVE_AT.equals(data)) {
            int v = dataTracker.get(MOVE_AT), d = v - lastMoveAt;
            // A small step on is the same move held a beat (a hit-stop); anything else is a new one, from now.
            cMoveAt = lastMoveAt != Integer.MIN_VALUE && d > 0 && d <= 5 ? cMoveAt + d : age;
            lastMoveAt = v;
        } else if (REACT_AT.equals(data)) {
            cReactAt = dataTracker.get(REACT_AT) == -999 ? -9999 : age;
        }
    }

    public int down() {
        return dataTracker.get(DOWN);
    }

    public int splatted() {
        return dataTracker.get(SPLAT);
    }

    public boolean splatDown() {
        return dataTracker.get(SPLAT_DIR) == 4;
    }

    public net.minecraft.util.math.Direction splatWall() {
        return net.minecraft.util.math.Direction.fromHorizontal(dataTracker.get(SPLAT_DIR));
    }

    private int knockedAt = -999, splatAt;
    /** Its body (as a player's screen sees it) has come to rest since it went down. */
    private boolean bodyRested = true;

    /** Slammed into the ground and left stuck in it: down, stunned, a while before it can get up. */
    void embed() {
        knockedAt = age;
        dataTracker.set(DOWN, Math.max(down(), 140));
        dataTracker.set(SPLAT, 40);
        dataTracker.set(SPLAT_DIR, 4); // (4: down into the ground)
        splatAt = age;
    }

    /**
     * Its body (flying from a knock or a throw) has met a wall: stuck against it, stunned, back to it. It
     * can be hit there (lights keep it there a beat longer; a knockdown sends it flying again) or grabbed off.
     */
    void splat(net.minecraft.util.math.Direction wall, double speed) {
        if (down() <= 0 || splatted() > 0 || age - knockedAt > 60 || Grapple.busy(this)) return;
        // Still down (its body stays limp, stuck there as it hit; then it drops off and gets up).
        dataTracker.set(DOWN, Math.max(down(), 120));
        dataTracker.set(SPLAT, 30);
        dataTracker.set(SPLAT_DIR, wall.getHorizontal());
        splatAt = age;
        setNoGravity(true);
        setVelocity(Vec3d.ZERO);
        velocityModified = true;
        getNavigation().stop();
        Walls.slam(this, Math.max(0.3, speed));
        if (speed > 0.25) damage(getDamageSources().flyIntoWall(), (float) Math.min(6, speed * 6));
    }

    public int staggered() {
        return dataTracker.get(STAGGER);
    }

    public int blockKind() {
        return dataTracker.get(BLOCK);
    }

    /**
     * Its health really runs down and it can be beaten (every fighter in town). A bout's bot is set
     * up by the bout (respawn off: the bout decides what a knockout means); the rest, put down, come
     * back at their spot a while later.
     */
    public boolean mortal = true;
    /** A sparring partner (/kata spar): gone once it's beaten or left alone. */
    public boolean spar;
    /**
     * A training dummy (/kata dummy): lets a fight go after ten quiet seconds, walks back to its spot and
     * rests. Everyone else is a fighter: it keeps after you until you're down, gone, far off or long out of
     * its sight, and stays where the fight left it.
     */
    public boolean training;
    /** Ticks its foe has been out of its sight. */
    private int unseen;
    public boolean respawn = true;
    /** How good it is: 0 shodan, 1 normal, 2 expert (the town's), 3 master. Reads, reactions, parries, counters. */
    public int skill = 2;
    /** When the one it's fighting last threw heavies at it (to read a string of them). */
    private int heavySeenAt = -999, heavyRun;
    /** Knocked flying again while already down: once per time it's down. */
    private boolean relaunched;

    private static final java.util.List<Object[]> COMING_BACK = new java.util.ArrayList<>();

    @Override
    public void onDeath(DamageSource source) {
        super.onDeath(source);
        if (!getWorld().isClient && respawn && home != null && getWorld() instanceof net.minecraft.server.world.ServerWorld sw)
            COMING_BACK.add(new Object[] {sw, home, getCustomName(), sw.getServer().getTicks() + 600});
        if (Grapple.busy(this)) Grapple.letGo(this);
    }

    /** Every server tick: the beaten ones come back at their spots (30 seconds on). */
    public static void comeBack(net.minecraft.server.MinecraftServer server) {
        if (COMING_BACK.isEmpty()) return;
        int now = server.getTicks();
        for (var it = COMING_BACK.iterator(); it.hasNext(); ) {
            Object[] c = it.next();
            if (now < (int) c[3]) continue;
            it.remove();
            var sw = (net.minecraft.server.world.ServerWorld) c[0];
            BlockPos at = (BlockPos) c[1];
            Dummy d = new Dummy(KataEntities.DUMMY, sw);
            d.refreshPositionAndAngles(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
            d.setHome(at);
            if (c[2] instanceof net.minecraft.text.Text name) d.setCustomName(name);
            sw.spawnEntity(d);
        }
    }

    public int knocks() {
        return dataTracker.get(KNOCKS);
    }

    public Vec3d knockVelocity() {
        return Fighting.unpackVelocity(dataTracker.get(KNOCK_V));
    }

    public int reaction() {
        return dataTracker.get(REACT);
    }

    public int reactionAge() {
        return getWorld().isClient ? age - cReactAt : age - dataTracker.get(REACT_AT);
    }

    public boolean fighting() {
        return foe != null || move() >= 0 || guarding();
    }

    // ---- being hit ----

    @Override
    public boolean damage(DamageSource source, float amount) {
        if (source.isOf(DamageTypes.GENERIC_KILL) || source.isOf(DamageTypes.OUT_OF_WORLD)) return super.damage(source, amount);
        if (!getWorld().isClient && source.getAttacker() instanceof LivingEntity l && l != this) {
            provoke(l);
            taken += amount;
            if (down() > 0 && !relaunched) {
                // Hit while it's down: knocked flying again, and it stays down longer (once: it isn't kept
                // on the floor by being hit over and over).
                relaunched = true;
                Vec3d away = getPos().subtract(l.getPos()).multiply(1, 0, 1);
                away = away.lengthSquared() < 1e-4 ? Vec3d.ZERO : away.normalize();
                setVelocity(getVelocity().add(away.multiply(0.25 + amount * 0.05)).add(0, 0.2, 0));
                velocityModified = true;
                dataTracker.set(KNOCK_V, Fighting.packVelocity(getVelocity()));
                dataTracker.set(DOWN, Math.max(down(), 40));
                dataTracker.set(KNOCKS, dataTracker.get(KNOCKS) + 1);
            }
        }
        // Never knocked out: a hit that would finish it resets it instead.
        if (mortal) return super.damage(source, amount); // a real fighter: it can be beaten
        if (amount >= getHealth() - 0.5f) setHealth(getMaxHealth());
        return super.damage(source, Math.min(amount, getMaxHealth() - 1));
    }

    /** Fight this one (a tournament bout): set on them, and stays set for as long as it's told to again within ticks. */
    public void engage(LivingEntity by, int ticks) {
        provoke(by);
        foughtAt = age;
        calmAt = age + ticks;
    }

    /** Kept down (a grapple's drag): limp for at least this long. */
    public void keepDown(int ticks) {
        dataTracker.set(DOWN, Math.max(down(), ticks));
    }

    /** Leave off whoever it's fighting (a referee's "yame"). */
    public void calm() {
        dealt = taken = 0;
        foe = null;
        dataTracker.set(FOE, -1);
        cancelSwing();
        getNavigation().stop();
    }

    /** Where it walks back to when it's done fighting. */
    public void setHome(BlockPos p) {
        home = p;
    }

    private void provoke(LivingEntity by) {
        foughtAt = age;
        foe = by;
        dataTracker.set(FOE, by.getId());
        calmAt = age + 200; // ten seconds of nothing and it lets it go
    }

    /** A strike is coming (a player's wind-up): try to get the guard up in time, like a person would. */
    void anticipate(LivingEntity by, Fighting.Move m, int contactTicks, boolean rightLimb) {
        provoke(by);
        sawStrike(m, contactTicks);
        if (down() > 0 || staggered() > 0 || move() >= 0) return;
        evadeOrGuard(by, m, rightLimb);
    }

    /** Meet it where it's coming: a kick checked with the knee; a hand strike with the arm on that side (their right comes in on its left). */
    private void blockSide(LivingEntity by, Fighting.Move m, boolean rightLimb) {
        boolean lowKick = m.leg() && m.path() != Fighting.Path.FRONT_KICK && m.path() != Fighting.Path.SIDE_KICK && m.path() != Fighting.Path.BACK_KICK && m.path() != Fighting.Path.DROPKICK;
        if (lowKick) dataTracker.set(BLOCK, 3);
        else if (m.leg()) dataTracker.set(BLOCK, 0);
        else {
            double ay = Math.toRadians(by.getYaw());
            Vec3d hand = by.getPos().add(-Math.cos(ay) * (rightLimb ? 0.35 : -0.35), 0, -Math.sin(ay) * (rightLimb ? 0.35 : -0.35));
            double my = Math.toRadians(bodyYaw);
            Vec3d to = hand.subtract(getPos());
            boolean onRight = to.x * -Math.cos(my) + to.z * -Math.sin(my) > 0;
            dataTracker.set(BLOCK, onRight ? 1 : 2);
        }
    }

    /** Where its knocked-down body came to rest (seen on a player's screen): it gets up there. */
    void settleAt(Vec3d at, boolean resting) {
        if (down() <= 0 || getPos().squaredDistanceTo(at) > 12 * 12) return;
        // Never through a wall: where its body is said to be, but no further than the first thing in the way.
        Vec3d from = getPos().add(0, 0.6, 0), to = at.add(0, 0.6, 0);
        var hit = getWorld().raycast(new net.minecraft.world.RaycastContext(from, to, net.minecraft.world.RaycastContext.ShapeType.COLLIDER, net.minecraft.world.RaycastContext.FluidHandling.NONE, this));
        if (hit.getType() == net.minecraft.util.hit.HitResult.Type.BLOCK && to.squaredDistanceTo(from) > 1e-4) {
            Vec3d back = hit.getPos().subtract(to.subtract(from).normalize().multiply(0.35));
            at = new Vec3d(back.x, at.y, back.z);
        }
        // Stand where the body lies (lifted out of the floor it's lying on, if need be).
        for (double up = 0; up <= 1.5; up += 0.1) {
            Vec3d spot = at.add(0, up, 0);
            if (getWorld().isSpaceEmpty(this, getBoundingBox().offset(spot.subtract(getPos())))) {
                refreshPositionAndAngles(spot.x, spot.y, spot.z, getYaw(), getPitch());
                setVelocity(Vec3d.ZERO);
                break;
            }
        }
        getNavigation().stop();
        // While it's flying the dummy goes with its body; at rest, getting up takes a moment, then it's back on its feet.
        if (resting) bodyRested = true;
        if (resting && grounded()) dataTracker.set(DOWN, Math.min(down(), 24));
    }

    /** Something under it (on the ground, or within a hand's breadth of it). */
    private boolean grounded() {
        return isOnGround() || !getWorld().isSpaceEmpty(this, getBoundingBox().offset(0, -0.15, 0));
    }

    void blocked(int side) {
        react(side > 0 ? BLOCK_R : BLOCK_L);
        foeStrikeEnd = Math.min(foeStrikeEnd, age + 2); // they're recovering now: a counter's window
        guardUntil = Math.max(guardUntil, age + 10);
        // The better it is, the sooner it hits back off a block.
        if (skill >= 2) cooldown = Math.min(cooldown, 4 - skill);
    }

    void parried(boolean kick) {
        react(kick ? CATCH : PARRY);
        // It parried you: straight back in with the riposte (the counter's open for it too).
        cooldown = Math.min(cooldown, 2);
        phase(Phase.EXCHANGE);
        strikeReadyAt = age + 1;
        string = Math.max(string, 1);
    }

    void guardBroken() {
        setGuard(false);
        react(BROKEN);
        stagger(12);
    }

    void stagger(int ticks) {
        dataTracker.set(STAGGER, ticks);
        cancelSwing();
        setGuard(false);
        raiseAt = -1;
    }

    /** Hit: whatever it was throwing is gone, and it can't throw again for a moment (it can still guard). */
    /** Its strike just landed: held where it met for the hit-stop (the swing and the string wait with it). */
    void hitStop(int ticks) {
        if (swing == null) return;
        dataTracker.set(MOVE_AT, dataTracker.get(MOVE_AT) + ticks);
        cooldown += ticks;
        lungeLeft = 0;
        setVelocity(0, getVelocity().y, 0);
        velocityModified = true;
    }

    void flinch(int ticks) {
        hurtAt = age; // rattled: it reads what comes next worse for a moment
        // Reeling: it goes where the hit sent it (its own feet don't cancel the push), a player's way.
        reelUntil = age + Math.min(ticks, 10);
        lungeTicks = 0;
        cancelSwing();
        cooldown = Math.max(cooldown, ticks);
        string = 0;
    }

    void knockdown(Vec3d v) {
        knockedAt = age;
        bodyRested = false;
        if (splatted() > 0) setNoGravity(false);
        dataTracker.set(SPLAT, 0); // off the wall it was stuck to, flying again
        setVelocity(v);
        velocityModified = true;
        dataTracker.set(KNOCK_V, Fighting.packVelocity(v));
        if (down() > 0) dataTracker.set(KNOCKS, dataTracker.get(KNOCKS) + 1); // already down (held, dragged): flung again
        dataTracker.set(DOWN, 200); // down until its body is seen to come to rest (then it gets up), ten seconds at most
        cancelSwing();
        setGuard(false);
        raiseAt = -1;
        getNavigation().stop();
    }

    private void react(int kind) {
        dataTracker.set(REACT, kind);
        dataTracker.set(REACT_AT, age);
    }

    private void setGuard(boolean on) {
        if (on && !guarding()) guardAt = age;
        dataTracker.set(GUARD, on);
    }

    private void cancelSwing() {
        swing = null;
        contactAt = -1;
        dataTracker.set(MOVE, -1);
    }

    // ---- thinking ----

    @Override
    public void tick() {
        super.tick();
        if (getWorld().isClient) return;
        if (home == null) home = getBlockPos();
        if (down() > 0) dataTracker.set(DOWN, down() - 1);
        else relaunched = false;
        // Never up again while still in the air, nor before the body's been seen to come to rest (it may have
        // flown on further than this entity, off a roof, down a slope): the get-up waits for the body.
        // (Nobody watching to say so: up after twelve seconds anyway.)
        if (down() > 0 && down() < 24 && (!grounded() && !isTouchingWater() || !bodyRested && age - knockedAt < 240)) dataTracker.set(DOWN, 24);
        if (staggered() > 0) dataTracker.set(STAGGER, staggered() - 1);
        if (splatted() > 0) {
            // Stuck to the wall: sliding slowly down it; a blow keeps it there a beat longer.
            int left = splatted() - 1;
            if (hurtTime == maxHurtTime && hurtTime > 0 && age - splatAt < 60) left = Math.max(left, 12);
            if (Grapple.busy(this)) left = 0; // grabbed off it
            dataTracker.set(SPLAT, left);
            setVelocity(Vec3d.ZERO);
            fallDistance = 0;
            if (left <= 0) setNoGravity(false); // off it: down it goes
            velocityModified = true;
        }
        boolean busy = down() > 0 || splatted() > 0 || staggered() > 0 || Fighting.juggled(this);
        if (Fighting.juggled(this) && guarding()) setGuard(false); // helpless in the air

        // The guard: up when it decided to raise it, down again a moment after nothing more comes.
        if (raiseAt >= 0 && age >= raiseAt && !busy && move() < 0) {
            raiseAt = -1;
            setGuard(true);
            guardUntil = age + 10 + random.nextInt(6);
        }
        if (guarding() && (age > guardUntil || busy)) setGuard(false);
        if (dodgeAt >= 0 && age >= dodgeAt) {
            dodgeAt = -1;
            if (!busy && swing == null) dodgeNow();
        }
        if (airCooldown > 0) airCooldown--;

        // Its own strike: carried in behind it through the startup, then contact, then done.
        if (swing != null && lungeTicks > 0 && foe != null && isOnGround() && !busy) {
            Vec3d to = foe.getPos().subtract(getPos()).multiply(1, 0, 1);
            double dist = to.length();
            if (dist < (swing.leg() ? 1.4 : 1.1)) lungeLeft = 0; // there
            // Front-loaded: a burst in, tailing off into the strike.
            double step = lungeLeft * 2.0 / (lungeTicks + 1);
            lungeLeft -= step;
            lungeTicks--;
            if (dist > 1e-3) {
                Vec3d v = getVelocity();
                setVelocity(v.x * 0.25 + to.x / dist * step, v.y, v.z * 0.25 + to.z / dist * step);
                velocityModified = true;
            }
        } else if (swing == null) lungeTicks = 0;
        if (swing != null) {
            if (age == contactAt && foe != null && !busy) hit(foe, swing);
            // The hit can end the swing (parried, staggered, knocked down by a counter): check again.
            if (swing != null && moveAge() >= Math.round(swing.length() * 20)) cancelSwing();
        }

        // Calm: let it go after a while, or if they're gone or far off.
        if (foe != null) unseen = canSee(foe) ? 0 : unseen + 1;
        boolean letGo = training ? age > calmAt || foe != null && foe.squaredDistanceTo(this) > 20 * 20
            : foe != null && (foe.squaredDistanceTo(this) > 40 * 40 || unseen > 600);
        if (foe != null && (!foe.isAlive() || foe.isSpectator() || Meditation.untouchable(foe) || letGo
            || (foe instanceof PlayerEntity pl && pl.isCreative() && age > calmAt - 100))) {
            foe = null;
            dealt = taken = 0; // (a new fight starts even)
            dataTracker.set(FOE, -1);
        }

        if (busy) return;
        holdOn();
        if (Grapple.busy(this)) getNavigation().stop(); // caught in a hold (or holding one): it goes where it's taken
        else if (foe != null) fight(foe);
        else {
            if (spar && age - foughtAt > 200) {
                discard(); // the spar's over for it
                return;
            }
            setSprinting(false);
            runFacing = Float.NaN;
            // A training dummy: back to its spot, then stands easy and rests. A fighter stays where it is.
            if (!training) home = getBlockPos();
            if (home != null && home.getSquaredDistance(getPos()) > 2.5) {
                if (age % 20 == 0) getNavigation().startMovingTo(home.getX() + 0.5, home.getY(), home.getZ() + 0.5, 0.8);
            } else getNavigation().stop();
            // Rests only once it's been out of any fight a while (a bout's break, a referee's call is no rest).
            if (age % 20 == 0 && hurtTime == 0 && getHealth() < getMaxHealth() && age - foughtAt > (training ? 300 : 1200)) heal(training ? 4 : 1);
        }
    }

    // ---- the mind (follows docs/NPC_FIGHTER_ONTOLOGY.md term for term) ----

    /** Range bands (ontology 2). */
    private enum Band { CLINCH, POCKET, FRINGE, OUTSIDE, GONE }

    /** Phases (ontology 3). */
    private enum Phase { CHASE, NEUTRAL, ENTER, EXCHANGE, EXIT, PRESS, RECOVER }

    private static final double CLINCH_R = 1.2, POCKET_R = 2.4, FRINGE_R = 4.5, OUTSIDE_R = 14;
    /** Movement speeds, blocks a tick (ontology 6). */
    private static final double WALK = 0.13, RUN = 0.27, DASH = 0.38, BACKSTEP = 0.115, CIRCLE = 0.11; // (backing off facing them is slow, as for a player)

    private Phase phase = Phase.NEUTRAL;
    private int phaseAt, beatAt, lastDist100 = -1;
    /** The last read (ontology 1): taken on a beat, acted on until the next. */
    private double rDist, rClosing;
    private boolean rFoeGuard, rFoeWhiffed, rFoeDown, rFoeAbove, rHurt;
    private int rPack;
    private float rFoeBreath, rOwnBreath;
    /** The foe's last strike seen coming (age it was seen, when it ends), and whether it touched us. */
    private int foeStrikeAt = -999, foeStrikeEnd = -999, hurtAt = -999, guardHolds;
    /** Footwork in neutral: which way round, in or out of the edge of their reach. */
    private int bounce = 1, strikeReadyAt, jumpReadyAt, prevFoeStrikeAt = -999;
    /** The ground speed its feet were last asked for, and the way it faces while running (NaN: at the foe). */
    private Vec3d lastLegs = Vec3d.ZERO;
    /** How hard its heavy was held (lights go at 1). */
    private float swingPower = 1;
    /** This fight's damage dealt and taken (it adapts to how it's going); reset when it calms down. */
    private float dealt, taken;
    /** When it last fought (it only rests a while after). */
    private int foughtAt = -9999;
    private float runFacing = Float.NaN;

    private static Band band(double d) {
        return d < CLINCH_R ? Band.CLINCH : d < POCKET_R ? Band.POCKET : d < FRINGE_R ? Band.FRINGE : d < OUTSIDE_R ? Band.OUTSIDE : Band.GONE;
    }

    private void phase(Phase p) {
        if (phase == p) return;
        phase = p;
        phaseAt = age;
    }

    private int inPhase() {
        return age - phaseAt;
    }

    /** Ontology 4: a beat, shorter the more skilled it is. */
    private int beat() {
        return 9 - skill - random.nextInt(2);
    }

    /** Ontology 1: what it knows of the fight, read now. */
    private void read(LivingEntity foe) {
        double d = Math.sqrt(squaredDistanceTo(foe.getX(), getY(), foe.getZ()));
        rClosing = lastDist100 < 0 ? 0 : (lastDist100 / 100.0 - d) / Math.max(1, beat());
        lastDist100 = (int) Math.round(d * 100);
        rDist = d;
        rFoeGuard = Fighting.guarding(foe);
        rFoeBreath = Fighting.poise(foe);
        rOwnBreath = Fighting.poise(this);
        rFoeDown = Fighting.lying(foe, 40, 20) || foe instanceof Dummy fd && fd.down() > 0;
        rFoeAbove = foe.getY() - getY() > 1.3;
        rFoeWhiffed = age >= foeStrikeEnd - 1 && age <= foeStrikeEnd + 6 && hurtAt < foeStrikeAt;
        rHurt = hurtAt > age - beat() - 1;
        rPack = pack(foe);
    }

    private void fight(LivingEntity foe) {
        foughtAt = age;
        face(foe);
        if (age < reelUntil || Grapple.busy(this) || Fighting.juggled(this)) {
            getNavigation().stop(); // reeling, caught in a hold, or knocked up in an air string: it goes where it's sent
            return;
        }
        if (hurtTime == maxHurtTime - 1) {
            hurtAt = age;
            if (phase == Phase.ENTER) phase(Phase.EXIT); // its entry was stuffed
        }
        // Ontology 4: decisions on the beat only; the body carries out the last one in between.
        if (age >= beatAt) {
            beatAt = age + beat();
            read(foe);
            decide(foe);
        }
        act(foe);
    }

    /** Ontology 3 and 5: which phase now, from the last read. */
    private void decide(LivingEntity foe) {
        Band b = band(rDist);
        if (swing != null) return; // mid-strike: the strike finishes first
        if (!isOnGround()) return;
        if (b == Band.GONE || b == Band.OUTSIDE && phase != Phase.RECOVER) {
            phase(Phase.CHASE);
            return;
        }
        // Low on breath: out of it until it's back (but a gift of an opening is still taken).
        if (rOwnBreath < 0.25f && phase != Phase.RECOVER) {
            phase(Phase.RECOVER);
            return;
        }
        if (phase == Phase.RECOVER) {
            if (rOwnBreath > 0.55f) phase(Phase.NEUTRAL);
            else if (!rFoeWhiffed) return;
        }
        boolean opening = rFoeWhiffed || rFoeBreath < 0.25f || rFoeDown && b != Band.OUTSIDE;
        switch (phase) {
            case CHASE -> {
                if (b == Band.FRINGE || b == Band.POCKET || b == Band.CLINCH) phase(Phase.NEUTRAL);
            }
            case NEUTRAL -> {
                if (opening && b != Band.OUTSIDE) {
                    phase(Phase.ENTER);
                    break;
                }
                // Several on one: they take turns (one goes in at a time, the rest hold the ring and wait their
                // moment), the way a crowd really fights one person. One on one: it fights, it doesn't circle.
                int pack = rPack;
                if (pack > 0 && attackerOf(foe) != getId() && attackerOf(foe) >= 0) break;
                if (inPhase() < (pack > 0 ? 14 : 4)) break; // commitment
                // Initiative: something has to happen, less eagerly into a raised guard.
                float will = (pack > 0 ? 0.22f : 0.42f) + 0.08f * skill - (rFoeGuard ? 0.08f : 0) + (rClosing < -0.04 ? 0.15f : 0);
                if (random.nextFloat() < will) {
                    phase(Phase.ENTER);
                    claim(foe, 50);
                    // Now and then from out at the edge, it comes in through the air: a leap in, the strike thrown
                    // on the way down (one to read and meet, or to step out from under).
                    if (skill >= 1 && rDist > 2.8 && rDist < 5 && isOnGround() && random.nextFloat() < 0.12f + 0.05f * skill) {
                        Vec3d in = new Vec3d(foe.getX() - getX(), 0, foe.getZ() - getZ()).normalize();
                        setVelocity(in.x * 0.42, 0.44, in.z * 0.42);
                        velocityModified = true;
                        airCooldown = 4;
                    }
                }
                else if (random.nextFloat() < 0.2f) circle = -circle;
            }
            case ENTER -> {
                if (b == Band.POCKET || b == Band.CLINCH) {
                    phase(Phase.EXCHANGE);
                    strikeReadyAt = age + (opening ? 0 : 1 + random.nextInt(Math.max(1, 5 - skill))); // a breath of hesitation
                    string = 1 + random.nextInt(2 + Math.min(1, skill));
                    guardHolds = 0;
                } else if (inPhase() > 30) phase(Phase.NEUTRAL); // they kept away: reset
            }
            case EXCHANGE -> {
                if (string <= 0 || guardHolds >= 2 || b == Band.FRINGE || b == Band.OUTSIDE) {
                    phase(rFoeDown || rFoeBreath < 0.25f ? Phase.PRESS : Phase.EXIT);
                    circle = random.nextBoolean() ? 1 : -1;
                }
            }
            case EXIT -> {
                if (b != Band.POCKET && b != Band.CLINCH && inPhase() > 6) phase(Phase.NEUTRAL);
                else if (opening && inPhase() > 4) phase(Phase.ENTER);
            }
            case PRESS -> {
                if (!opening && inPhase() > 12) phase(Phase.EXIT);
                else if (!rFoeDown && (b == Band.POCKET || b == Band.CLINCH) && cooldown <= 0) {
                    phase(Phase.EXCHANGE);
                    strikeReadyAt = age;
                    string = 1 + random.nextInt(2);
                }
            }
            default -> { }
        }
        // Jumped at from above, or they've gone up on something: after them, a player's way.
        if (rFoeAbove && rDist < 3 && age >= jumpReadyAt && skill >= 1 && foe.getY() - getY() < 4 && random.nextFloat() < 0.5f) {
            jumpAt(foe);
        }
    }

    // ---- turns, when several fight one ----

    /** Who's going in on each foe right now (foe id -> {dummy id, until age-free server tick}). */
    private static final java.util.Map<Integer, int[]> TURN = new java.util.HashMap<>();

    /** How many other fighters (NPCs) are on this same foe close by. */
    private int pack(LivingEntity foe) {
        int n = 0;
        for (Dummy d : getWorld().getEntitiesByClass(Dummy.class, getBoundingBox().expand(10), d -> d != this && d.foe == foe && d.isAlive())) n++;
        return n;
    }

    /** The one whose turn it is on this foe (-1 none). */
    private int attackerOf(LivingEntity foe) {
        int[] t = TURN.get(foe.getId());
        if (t == null || getServer() == null || getServer().getTicks() > t[1]) return -1;
        return t[0];
    }

    private void claim(LivingEntity foe, int ticks) {
        if (getServer() == null) return;
        if (TURN.size() > 256) TURN.clear();
        TURN.put(foe.getId(), new int[] {getId(), getServer().getTicks() + ticks});
    }

    /** Each tick: the body carries out the phase (ontology 3 and 6). */
    private void act(LivingEntity foe) {
        double d = Math.sqrt(squaredDistanceTo(foe.getX(), getY(), foe.getZ()));
        Vec3d to = new Vec3d(foe.getX() - getX(), 0, foe.getZ() - getZ());
        Vec3d in = to.lengthSquared() > 1e-4 ? to.normalize() : Vec3d.fromPolar(0, getYaw());
        Vec3d side = new Vec3d(-in.z, 0, in.x).multiply(circle);
        if (cooldown > 0) cooldown--;
        if (!isOnGround()) {
            if (swing == null && d < 2.6 && airCooldown <= 0) attack(foe, d, true);
            legs(Vec3d.ZERO, 0, false);
            return;
        }
        if (swing != null) {
            legs(Vec3d.ZERO, 0, false); // planted while it throws (the lunge carries it)
            return;
        }
        getNavigation().stop();
        switch (phase) {
            case CHASE -> {
                if (d > OUTSIDE_R || !canSee(foe)) {
                    // Out of sight or far: a path to them, at a run.
                    if (age % 10 == 0) getNavigation().startMovingTo(foe, 2.1); // a run's pace along the path
                    setSprinting(true);
                    Vec3d pv = getVelocity();
                    runFacing = pv.horizontalLengthSquared() > 0.004 ? (float) Math.toDegrees(Math.atan2(-pv.x, pv.z)) : Float.NaN;
                } else legs(in, d > FRINGE_R ? RUN : WALK + 0.05, true);
            }
            case NEUTRAL, RECOVER -> {
                // In and out of the edge of their reach, round them.
                // One on one it stays close, just outside reach; in a crowd the ones waiting hold a wider ring.
                double want = phase == Phase.RECOVER ? 4.2 : (rPack > 0 && attackerOf(foe) != getId() ? 3.8 : 2.6) + 0.3 * bounce;
                if (age % (14 + random.nextInt(6)) == 0) bounce = -bounce;
                double radial = MathHelper.clamp((d - want) * 0.6, -1, 1);
                Vec3d dir = in.multiply(radial).add(side.multiply(0.8));
                legs(dir, phase == Phase.RECOVER ? CIRCLE + 0.02 : CIRCLE, false);
            }
            case ENTER -> {
                // A committed step in: a burst, then walking on in.
                legs(in, inPhase() < 2 ? DASH : WALK + 0.04, false);
                if (d < 1.9) phase(Phase.EXCHANGE);
            }
            case EXCHANGE, PRESS -> {
                if (d < CLINCH_R) {
                    // Chest to chest: grab (now and then), or a half step out.
                    if (cooldown <= 0 && random.nextFloat() < 0.04f + 0.03f * skill && !Grapple.busy(foe) && !Fighting.guarding(foe) && foe.isOnGround()) {
                        Grapple.clinch(this, foe);
                        cooldown = 20;
                        phase(Phase.EXIT);
                        return;
                    }
                    legs(in.negate(), BACKSTEP * 0.6, false);
                } else if (d > 2.2) legs(in, WALK, false);
                else legs(Vec3d.ZERO, 0, false);
                if (phase == Phase.EXCHANGE && age >= strikeReadyAt && cooldown <= 0 && d < 2.6) attack(foe, d, false);
            }
            case EXIT -> legs(in.negate().add(side.multiply(0.7)), BACKSTEP, false);
        }
    }

    /**
     * Its feet (ontology 6): set as a player's input sets them (accelerating, not jumping to speed), with a
     * player's parkour: a one-block step up, a two-block climb, a leap over a drop. In the air: its momentum,
     * a little air control.
     */
    private void legs(Vec3d dir, double speed, boolean chasing) {
        Vec3d v = getVelocity();
        boolean ground = isOnGround();
        setSprinting(speed >= RUN - 1e-3 && dir.lengthSquared() > 1e-4);
        runFacing = Float.NaN;
        if (dir.lengthSquared() < 1e-4 || speed <= 0) {
            lastLegs = lastLegs.multiply(0.4);
            if (ground) {
                setVelocity(v.x * 0.5, v.y, v.z * 0.5);
                velocityModified = true;
            }
            return;
        }
        Vec3d h = dir.normalize().multiply(speed);
        if (!ground) {
            setVelocity(MathHelper.lerp(0.08, v.x, h.x), v.y, MathHelper.lerp(0.08, v.z, h.z));
            velocityModified = true;
            return;
        }
        double vy = v.y;
        Vec3d n = dir.normalize();
        BlockPos feet = getBlockPos();
        BlockPos ahead = BlockPos.ofFloored(getX() + n.x * 0.75, getY() + 0.05, getZ() + n.z * 0.75);
        boolean wall1 = solid(ahead) && blockTop(ahead) > 0.55, open1 = !solid(ahead.up()) && !solid(ahead.up(2)) && !solid(feet.up(2));
        if (wall1 && open1) vy = 0.42; // a step up: a hop onto it
        else if (wall1 && solid(ahead.up()) && !solid(ahead.up(2)) && !solid(ahead.up(3)) && !solid(feet.up(2)) && !solid(feet.up(3)) && chasing) {
            vy = 0.62; // a wall, chest high: up and over it
            h = h.multiply(0.6);
        } else if (speed >= RUN - 1e-3 && !solid(ahead.down()) && !solid(ahead.down(2))) {
            // A drop or a gap: if there's ground beyond (level or a little lower), leap it; else it'll drop.
            for (double far = 2; far <= 3.5; far += 0.5) {
                BlockPos land = BlockPos.ofFloored(getX() + n.x * far, getY() - 0.5, getZ() + n.z * far);
                if (solid(land) || solid(land.down())) {
                    vy = 0.42;
                    h = h.multiply(1.35);
                    break;
                }
            }
        }
        // Accelerating to the speed it wants (a player's ground acceleration), not snapping to it. (From what
        // it was asked for last tick, not the velocity left after the ground's friction, or it never gets
        // past two thirds of it: running at a walk.)
        lastLegs = new Vec3d(MathHelper.lerp(0.6, lastLegs.x, h.x), 0, MathHelper.lerp(0.6, lastLegs.z, h.z));
        setVelocity(lastLegs.x, vy, lastLegs.z);
        velocityModified = true;
        // Running: the body turns the way it's going (a person runs facing where they run).
        if (speed >= RUN - 1e-3) runFacing = (float) Math.toDegrees(Math.atan2(-n.x, n.z));
    }

    private boolean solid(BlockPos p) {
        return !getWorld().getBlockState(p).getCollisionShape(getWorld(), p).isEmpty();
    }

    private double blockTop(BlockPos p) {
        var s = getWorld().getBlockState(p).getCollisionShape(getWorld(), p);
        return s.isEmpty() ? 0 : s.getMax(net.minecraft.util.math.Direction.Axis.Y);
    }

    /** Up after them: a jump at them, a player's height. */
    private void jumpAt(LivingEntity foe) {
        Vec3d to = new Vec3d(foe.getX() - getX(), 0, foe.getZ() - getZ());
        Vec3d in = to.lengthSquared() > 1e-4 ? to.normalize() : Vec3d.ZERO;
        setVelocity(in.x * 0.25, 0.48, in.z * 0.25);
        velocityModified = true;
        jumpReadyAt = age + 40;
        airCooldown = 4;
    }

    /** It saw them throw something (ontology 1: foeStriking), so it knows when that strike is over. */
    private void sawStrike(Fighting.Move m, int contactTicks) {
        prevFoeStrikeAt = foeStrikeAt;
        foeStrikeAt = age;
        foeStrikeEnd = age + Math.max(contactTicks + 2, Math.round(m.length() * 20));
    }

    private void face(LivingEntity foe) {
        getLookControl().lookAt(foe, 40, 40);
        double dx = foe.getX() - getX(), dz = foe.getZ() - getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        if (!Float.isNaN(runFacing)) yaw = runFacing; // running: facing where it runs
        setYaw(MathHelper.stepUnwrappedAngleTowards(getYaw(), yaw, 15));
        bodyYaw = MathHelper.stepUnwrappedAngleTowards(bodyYaw, getYaw(), 15);
        headYaw = getYaw();
    }

    /**
     * A strike (ontology 7): one of a player's moves, at a player's cost. Strings are the phase's, not
     * its own: EXCHANGE decides how many and when.
     */
    private void attack(LivingEntity foe, double d, boolean air) {
        getNavigation().stop();
        if (swing != null || cooldown > 0) return;
        Fighting.Style s = Fighting.style("taijutsu");
        String[] picks;
        if (air) picks = new String[] {"air_jab", "air_hook", "air_knee", "whirl_kick"};
        // A heavy now and then: more into a guard that's holding (to break it), when they're hurt or winded (to
        // finish), and at the end of a string; less when it's low on breath itself. Charged a while (the tell).
        else if (Fighting.poise(this) > 0.35f && random.nextFloat() < 0.14f + 0.12f * guardHolds + (rFoeBreath < 0.35f ? 0.2f : 0) + (string <= 1 ? 0.08f : 0))
            picks = d > 1.9 ? new String[] {"push_kick", "side_kick", "driving_palm"} : new String[] {"overhand", "rising_upper", "driving_palm", "spinning_hook_kick", "spinning_elbow"};
        else if (guardHolds >= 1 && skill >= 1) picks = new String[] {"low_kick", "front_kick", "uppercut"}; // round the guard
        else if (d > 1.9) picks = new String[] {"straight", "front_kick", "roundhouse", "jab"}; // long ones from the edge
        else picks = new String[] {"jab", "jab", "straight", "one_two", "lead_hook", "rear_hook", "uppercut", "low_kick"};
        Fighting.Move m = s.move(s.index(picks[random.nextInt(picks.length)]));
        if (m == null) return;
        swing = m;
        Fighting.setPoise(this, Fighting.poise(this) - (m.heavy() ? 0.14f : m.from() == Fighting.From.AIR ? 0.04f : 0.05f));
        if (!air && isOnGround()) {
            double stop = m.leg() ? 1.45 : 1.15, max = (m.heavy() ? 1.6 : 0.9) * Fighting.lungeScale(m);
            lungeLeft = MathHelper.clamp(d - stop, 0, max);
            lungeTicks = Math.max(2, Math.round(m.contactOf(0) * 20 * 0.7f));
        }
        // A heavy goes with more or less behind it (its own long wind-up is the tell); now and then a full one.
        int hold = 0;
        swingPower = m.heavy() ? (random.nextFloat() < 0.2f + 0.05f * skill ? 0.85f : 0.45f + random.nextFloat() * 0.3f) : 1;
        dataTracker.set(MOVE, Fighting.id(m));
        dataTracker.set(MOVE_AT, age);
        contactAt = age + Math.max(1, Math.round(m.contact() * 20));
        if (air) airCooldown = 12;
        else string--;
        // The next strike of the string follows this one closely; then the phase moves on.
        cooldown = hold + Math.round(m.length() * 20) + (string > 0 ? 1 + random.nextInt(2) : 4);
    }

    /** Not before then: it holds off (a referee's hajime, a breather). */
    public void rest(int ticks) {
        cooldown = Math.max(cooldown, ticks);
        phase(Phase.NEUTRAL);
        beatAt = age + ticks / 2;
    }

    /**
     * A strike is coming at it: guard it, or dodge it (back out of its reach, or aside from a straight
     * line), or misread it and do nothing, like a person would. Reaction time 100 to 400 ms.
     */
    private void evadeOrGuard(LivingEntity by, Fighting.Move m, boolean rightLimb) {
        // A string of heavies is read: the second and on are seen coming (and got out of the way of).
        if (m.heavy()) {
            heavyRun = age - heavySeenAt < 70 ? heavyRun + 1 : 1;
            heavySeenAt = age;
        }
        boolean spam = m.heavy() && heavyRun >= 2;
        float roll = random.nextFloat();
        // How well it reads what's coming: better the more skilled; worse just after being hit (rattled, a string
        // gets through), worse low on breath, worse against a string you keep going. A person, not a wall.
        float read = 0.5f + 0.08f * skill;
        // Adapting to the fight like a person does: well ahead, it gets a touch careless; well behind, it
        // sharpens up. Every fight stays a fight.
        float lead = (dealt - taken) / Math.max(12f, dealt + taken);
        read *= MathHelper.clamp(1 - 0.35f * lead, 0.82f, 1.15f);
        if (age - hurtAt < 14) read *= 0.45f;
        if (Fighting.poise(this) < 0.3f) read *= 0.7f;
        if (age - prevFoeStrikeAt < 12) read *= 0.8f; // strikes coming one on another
        if (!spam && roll > read) return; // didn't read it
        if (spam) roll *= 0.5f;
        // Kicks (flying ones most) are got out of the way of more often than blocked: a step back out of
        // their reach or aside, never a jump.
        float dodge = (m.leg() ? (Fighting.hop(m) > 0 ? 0.55f : 0.4f) : 0.28f) * (0.8f + 0.15f * skill) + (spam ? 0.25f : 0);
        if (roll < dodge && isOnGround() && down() <= 0) {
            dodgeAt = age + Math.max(1, 3 - skill) + random.nextInt(Math.max(1, 5 - skill));
            boolean straight = m.path() == Fighting.Path.STRAIGHT || m.path() == Fighting.Path.PALM || m.path() == Fighting.Path.FRONT_KICK || m.path() == Fighting.Path.SIDE_KICK;
            dodgeDir = straight && random.nextBoolean() ? (random.nextBoolean() ? 2 : 3) : 0;
            return;
        }
        raiseAt = age + Math.max(1, 3 - skill) + random.nextInt(Math.max(2, 8 - 2 * skill));
        // Now and then it reads the wrong side (and the strike comes in round the guard).
        blockSide(by, m, random.nextFloat() < 0.18f - 0.04f * skill ? !rightLimb : rightLimb);
    }

    /**
     * Holding someone, it works the hold as a player would: digs to the side to wear them down, takes
     * them into a drag once they're worn, slams them once, then throws them.
     */
    private void holdOn() {
        int phase = Grapple.phaseOf(this);
        if (phase == 0) return;
        int t = Grapple.heldFor(this);
        if (phase == Grapple.CHOKE) {
            if (Grapple.gripOf(this) < Grapple.SUBMIT) Grapple.clinch(this, foe);
            else if (t > 8 && age % 12 == 0) Grapple.hit(this, random.nextInt(2));
            else if (t > 140) Grapple.throwThem(this, 0, 0); // it's not giving: shoved off
        } else if (phase == Grapple.DRAG) {
            if (Grapple.slamsOf(this) == 0 && t > 14) Grapple.hit(this, 0);
            else if (Grapple.slamsOf(this) > 0 && t > 46) {
                setYaw(getYaw() + (random.nextFloat() - 0.5f) * 60); // flung off to one side or the other
                Grapple.throwThem(this, 0, 55 + random.nextInt(40));
            }
        }
    }

    private void dodgeNow() {
        Fighting.setPoise(this, Fighting.poise(this) - 0.08f); // (a dodge costs breath too)
        LivingEntity f = foe;
        Vec3d fwd = f != null ? f.getPos().subtract(getPos()).multiply(1, 0, 1) : Vec3d.fromPolar(0, getYaw());
        fwd = fwd.lengthSquared() > 1e-4 ? fwd.normalize() : Vec3d.ZERO;
        Vec3d left = new Vec3d(fwd.z, 0, -fwd.x);
        Vec3d push = switch (dodgeDir) {
            case 2 -> left.multiply(0.42);
            case 3 -> left.multiply(-0.42);
            default -> fwd.multiply(-0.5);
        };
        setVelocity(push.x, 0.02, push.z); // a step, on its feet (not a hop)
        velocityModified = true;
        Fighting.dodgeOf(this, dodgeDir);
        // A counter after it, but one you can see coming and get out of (sooner the better it is).
        cooldown = Math.max(cooldown, 14 - 2 * skill);
    }

    private void hit(LivingEntity foe, Fighting.Move m) {
        // Only if the limb really reaches them: from the shoulder (a punch) or the hip (a kick) to the
        // nearest part of their body, no further than an arm or a leg, and in front of it.
        Vec3d fwd = Vec3d.fromPolar(0, getYaw());
        Vec3d from = getPos().add(0, m.leg() ? 0.8 : 1.4, 0).add(fwd.multiply(0.1));
        var b = foe.getBoundingBox();
        Vec3d near = new Vec3d(MathHelper.clamp(from.x, b.minX, b.maxX), MathHelper.clamp(from.y, b.minY, b.maxY), MathHelper.clamp(from.z, b.minZ, b.maxZ));
        Vec3d to = near.subtract(from);
        double limb = m.leg() ? 1.38 : 1.05; // a touch past the drawn limb: a strike that visibly meets counts
        if (to.length() > limb) return;
        Vec3d flat = new Vec3d(to.x, 0, to.z);
        if (flat.lengthSquared() > 0.04 && flat.normalize().dotProduct(fwd) < 0.2) return;
        // Struck where its aim was: the head for hooks, straights and high kicks, the body for the rest,
        // the legs for a low kick.
        Fighting.Part part = m.path() == Fighting.Path.LOW_KICK ? Fighting.Part.LEG
            : m.path() == Fighting.Path.FRONT_KICK || m.path() == Fighting.Path.KNEE ? Fighting.Part.TORSO
            : random.nextFloat() < 0.6f ? Fighting.Part.HEAD : Fighting.Part.TORSO;
        Vec3d look = foe.getPos().subtract(getPos()).multiply(1, 0, 1);
        look = look.lengthSquared() > 1e-4 ? look.normalize() : Vec3d.fromPolar(0, getYaw());
        // Their guard held it: the exchange learns (ontology 3: two held and it gets out, or goes round it).
        if (Fighting.guarding(foe)) guardHolds++;
        // The limb it's drawn throwing (as every screen draws it): that's the side it comes in on.
        float before = foe.getHealth();
        Fighting.land(this, foe, m, swingPower, part, look, strikeSource(), Fighting.rightLimb(m, Fighting.TR, 0));
        dealt += Math.max(0, before - foe.getHealth());
    }

    /** Its own kind of damage: a fighter's strike, the same on every difficulty (mob attacks do nothing on Peaceful). */
    private net.minecraft.entity.damage.DamageSource strikeSource() {
        var key = net.minecraft.registry.RegistryKey.of(net.minecraft.registry.RegistryKeys.DAMAGE_TYPE, net.minecraft.util.Identifier.of(KataCore.ID, "strike"));
        var type = getWorld().getRegistryManager().get(net.minecraft.registry.RegistryKeys.DAMAGE_TYPE).getEntry(key);
        return type.isPresent() ? new net.minecraft.entity.damage.DamageSource(type.get(), this) : getDamageSources().mobAttack(this);
    }

    @Override
    public boolean canImmediatelyDespawn(double distance) {
        return false;
    }

    @Override
    public void writeCustomDataToNbt(NbtCompound nbt) {
        super.writeCustomDataToNbt(nbt);
        if (home != null) nbt.putLong("Home", home.asLong());
        nbt.putBoolean("Mortal", mortal);
        nbt.putBoolean("Respawn", respawn);
        nbt.putInt("Skill", skill);
        nbt.putBoolean("Training", training);
    }

    @Override
    public void readCustomDataFromNbt(NbtCompound nbt) {
        super.readCustomDataFromNbt(nbt);
        if (nbt.contains("Home")) home = BlockPos.fromLong(nbt.getLong("Home"));
        if (nbt.contains("Mortal")) mortal = nbt.getBoolean("Mortal");
        if (nbt.contains("Respawn")) respawn = nbt.getBoolean("Respawn");
        if (nbt.contains("Skill")) skill = nbt.getInt("Skill");
        // (Saved before fighters and dummies were told apart: the ones named as dummies stay dummies.)
        training = nbt.contains("Training") ? nbt.getBoolean("Training") : hasCustomName() && getCustomName().getString().contains("dummy");
    }
}
