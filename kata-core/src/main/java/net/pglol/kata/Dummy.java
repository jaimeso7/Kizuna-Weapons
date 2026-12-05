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
        calmAt = age + ticks;
    }

    /** Kept down (a grapple's drag): limp for at least this long. */
    public void keepDown(int ticks) {
        dataTracker.set(DOWN, Math.max(down(), ticks));
    }

    /** Leave off whoever it's fighting (a referee's "yame"). */
    public void calm() {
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
        foe = by;
        dataTracker.set(FOE, by.getId());
        calmAt = age + 200; // ten seconds of nothing and it lets it go
    }

    /** A strike is coming (a player's wind-up): try to get the guard up in time, like a person would. */
    void anticipate(LivingEntity by, Fighting.Move m, int contactTicks, boolean rightLimb) {
        provoke(by);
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
        if (resting && grounded()) dataTracker.set(DOWN, Math.min(down(), 24));
    }

    /** Something under it (on the ground, or within a hand's breadth of it). */
    private boolean grounded() {
        return isOnGround() || !getWorld().isSpaceEmpty(this, getBoundingBox().offset(0, -0.15, 0));
    }

    void blocked(int side) {
        react(side > 0 ? BLOCK_R : BLOCK_L);
        guardUntil = Math.max(guardUntil, age + 10);
        // The better it is, the sooner it hits back off a block.
        if (skill >= 2) cooldown = Math.min(cooldown, 4 - skill);
    }

    void parried(boolean kick) {
        react(kick ? CATCH : PARRY);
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
        // Reeling: it goes where the hit sent it (its own feet don't cancel the push), a player's way.
        reelUntil = age + Math.min(ticks, 10);
        lungeTicks = 0;
        cancelSwing();
        cooldown = Math.max(cooldown, ticks);
        string = 0;
    }

    void knockdown(Vec3d v) {
        knockedAt = age;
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
        // Never up again while still in the air: the body has to come down first.
        if (down() > 0 && down() < 24 && !grounded() && !isTouchingWater()) dataTracker.set(DOWN, 24);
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
        if (isOnGround() && airCooldown > 0) airCooldown--;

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
        if (foe != null && (!foe.isAlive() || foe.isSpectator() || Meditation.untouchable(foe) || age > calmAt || foe.squaredDistanceTo(this) > 20 * 20
            || (foe instanceof PlayerEntity pl && pl.isCreative() && age > calmAt - 100))) {
            foe = null;
            dataTracker.set(FOE, -1);
        }

        if (busy) return;
        holdOn();
        if (Grapple.busy(this)) getNavigation().stop(); // caught in a hold (or holding one): it goes where it's taken
        else if (foe != null) fight(foe);
        else {
            // Back to its spot, then stands easy and rests.
            if (home != null && home.getSquaredDistance(getPos()) > 2.5) {
                if (age % 20 == 0) getNavigation().startMovingTo(home.getX() + 0.5, home.getY(), home.getZ() + 0.5, 0.8);
            } else getNavigation().stop();
            if (age % 20 == 0 && hurtTime == 0 && getHealth() < getMaxHealth()) heal(4);
        }
    }

    // ---- the brain: each tick it reads the fight and picks one thing to do ----

    /** What it means to do right now. */
    private enum Intent { CLOSE, SPACE, ATTACK, GUARD, AERIAL, GRAB }

    private void fight(LivingEntity foe) {
        double d = Math.sqrt(squaredDistanceTo(foe));
        face(foe);
        if (age < reelUntil || Grapple.busy(this) || Fighting.juggled(this)) {
            getNavigation().stop(); // reeling, caught in a hold, or knocked up in an air string: it goes where it's sent
            return;
        }
        Intent intent = decide(foe, d);
        switch (intent) {
            case CLOSE -> close(foe, d);
            case SPACE -> space(foe, d);
            case ATTACK -> attack(foe, d, false);
            case AERIAL -> aerial(foe, d);
            case GUARD -> getNavigation().stop();
            case GRAB -> {
                getNavigation().stop();
                Grapple.clinch(this, foe);
                cooldown = 20;
            }
        }
    }

    /**
     * Read the fight. Mid-strike or guarding: keep at it. Them up in the air within reach, or itself
     * already up: take it to the air. Out of range: close in. Too close: give itself room. In range
     * and ready: strike.
     */
    private Intent decide(LivingEntity foe, double d) {
        if (swing != null) return isOnGround() ? Intent.SPACE : Intent.AERIAL; // throwing something: feet planted (or still in the air)
        if (guarding()) return Intent.GUARD;
        // Up in the air (knocked there): strikes from where it is. It never jumps after anyone (it steps,
        // dodges and grabs instead).
        if (!isOnGround()) return Intent.AERIAL;
        if (d < 1.7 && cooldown <= 1 && random.nextFloat() < 0.05f + 0.035f * skill && !Grapple.busy(foe) && !Fighting.guarding(foe) && foe.isOnGround())
            return Intent.GRAB;
        if (age < retreatUntil && d < 2.6) return Intent.SPACE; // giving ground after its string
        if (d > 1.7) return d < 2.3 && cooldown <= 1 ? Intent.ATTACK : Intent.CLOSE;
        if (d < 1.2) return Intent.SPACE;
        return Intent.ATTACK;
    }

    private void face(LivingEntity foe) {
        getLookControl().lookAt(foe, 40, 40);
        double dx = foe.getX() - getX(), dz = foe.getZ() - getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        setYaw(MathHelper.stepUnwrappedAngleTowards(getYaw(), yaw, 15));
        bodyYaw = MathHelper.stepUnwrappedAngleTowards(bodyYaw, getYaw(), 15);
        headYaw = getYaw();
    }

    /** Close the distance: walk in (run when far); no path (they're up on something): straight at them, hopping what's in the way. */
    private void close(LivingEntity foe, double d) {
        if (age % 5 == 0) getNavigation().startMovingTo(foe, d > 5 ? 1.15 : 0.9);
        if (getNavigation().isIdle() && d > 3.2) {
            getMoveControl().moveTo(foe.getX(), foe.getY(), foe.getZ(), d > 5 ? 1.15 : 0.9);
            stuck = horizontalCollision ? stuck + 1 : 0;
            if (stuck > 8 && isOnGround()) {
                getJumpControl().setActive();
                stuck = 0;
            }
        }
        cooldown--;
    }

    /** Hold its ground (planted while striking), easing back off if it's chest to chest. */
    private void space(LivingEntity foe, double d) {
        getNavigation().stop();
        stuck = 0;
        if (swing == null && isOnGround()) {
            Vec3d away = getPos().subtract(foe.getPos()).multiply(1, 0, 1);
            away = away.lengthSquared() > 1e-4 ? away.normalize() : Vec3d.fromPolar(0, getYaw() + 180);
            Vec3d side = new Vec3d(-away.z, 0, away.x).multiply(circle);
            Vec3d v = getVelocity();
            if (d < 1.2) {
                // Chest to chest: out of it, firmly.
                setVelocity(v.x * 0.5 + away.x * 0.16, v.y, v.z * 0.5 + away.z * 0.16);
                velocityModified = true;
            } else if (age < retreatUntil && d < 2.6) {
                // Giving ground: back off and round, light on its feet.
                setVelocity(v.x * 0.6 + away.x * 0.09 + side.x * 0.05, v.y, v.z * 0.6 + away.z * 0.09 + side.z * 0.05);
                velocityModified = true;
            }
        }
        cooldown--;
    }

    /**
     * Its turn: strings of one to three strikes; out of a block it counters (dropping the guard to hit
     * back); just out of reach it steps in as it throws. In the air, air strikes.
     */
    private void attack(LivingEntity foe, double d, boolean air) {
        getNavigation().stop();
        if (swing != null || --cooldown > 0) return;
        Fighting.Style s = Fighting.style("taijutsu");
        String[] picks = air ? new String[] {"air_jab", "air_hook", "air_knee", "whirl_kick"}
            : new String[] {"jab", "jab", "straight", "straight", "one_two", "lead_hook", "rear_hook", "front_kick", "roundhouse", "low_kick", "uppercut"};
        Fighting.Move m = s.move(s.index(picks[random.nextInt(picks.length)]));
        if (m == null) return;
        swing = m;
        // Strikes cost it breath as they cost a player (everyone sees it go down on its bar).
        Fighting.setPoise(this, Fighting.poise(this) - (m.heavy() ? 0.14f : m.from() == Fighting.From.AIR ? 0.04f : 0.05f));
        // The lunge: carried in behind the strike through its startup, to just in front of them (never
        // into them), as a player's strike carries the player.
        if (!air && isOnGround()) {
            double stop = m.leg() ? 1.45 : 1.15, max = (m.heavy() ? 1.6 : 0.9) * Fighting.lungeScale(m);
            lungeLeft = MathHelper.clamp(d - stop, 0, max);
            lungeTicks = Math.max(2, Math.round(m.contactOf(0) * 20 * 0.7f));
        }
        dataTracker.set(MOVE, Fighting.id(m));
        dataTracker.set(MOVE_AT, age);
        contactAt = age + Math.max(1, Math.round(m.contact() * 20));
        if (string <= 0) string = 1 + random.nextInt(3);
        string--;
        // The next strike of the string right after this one; a breather after the last.
        cooldown = Math.round(m.length() * 20) + (string > 0 ? 1 : 6 + random.nextInt(12));
        // The string done: it gives ground for a moment (in, out, and in again, like a fight has).
        if (string <= 0) {
            retreatUntil = age + Math.round(m.length() * 20) + 8 + random.nextInt(14);
            circle = random.nextBoolean() ? 1 : -1;
        }
    }

    /** Not before then: it holds off (a referee's hajime, a breather). */
    public void rest(int ticks) {
        cooldown = Math.max(cooldown, ticks);
        retreatUntil = Math.max(retreatUntil, age + ticks / 2);
    }

    /**
     * After them into the air: a jump at them, a second jump near the top of the first if they're still
     * above, and air strikes once they're in reach. Lands, and waits a moment before going up again.
     */
    private void aerial(LivingEntity foe, double d) {
        getNavigation().stop();
        if (isOnGround()) return;
        if (d < 2.4) attack(foe, d, true);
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
        if (!spam && roll > 0.72f + 0.07f * skill) return; // didn't read it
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
        blockSide(by, m, rightLimb);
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
        // The limb it's drawn throwing (as every screen draws it): that's the side it comes in on.
        Fighting.land(this, foe, m, 1, part, look, strikeSource(), Fighting.rightLimb(m, Fighting.TR, 0));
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
    }

    @Override
    public void readCustomDataFromNbt(NbtCompound nbt) {
        super.readCustomDataFromNbt(nbt);
        if (nbt.contains("Home")) home = BlockPos.fromLong(nbt.getLong("Home"));
        if (nbt.contains("Mortal")) mortal = nbt.getBoolean("Mortal");
        if (nbt.contains("Respawn")) respawn = nbt.getBoolean("Respawn");
        if (nbt.contains("Skill")) skill = nbt.getInt("Skill");
    }
}
