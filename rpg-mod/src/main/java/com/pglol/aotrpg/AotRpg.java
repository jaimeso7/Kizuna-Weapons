package com.pglol.aotrpg;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.util.Hand;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.entity.Entity;
import net.minecraft.util.ActionResult;
import net.minecraft.entity.LivingEntity;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Attack on Titan RPG: character creation, levels, stats, skills and stamina. */
public final class AotRpg implements ModInitializer {
    public static final String MOD_ID = "aot_rpg";
    public static final Logger LOG = LoggerFactory.getLogger("AoT RPG");

    public static final ProfileStore PROFILES = new ProfileStore();
    public static final Places PLACES = new Places();
    public static final Scheduler SCHEDULER = new Scheduler();
    public static final Progression PROGRESSION = new Progression();
    public static final CharacterCreation CREATION = new CharacterCreation();
    public static final Nametags NAMETAGS = new Nametags();
    public static final Stamina STAMINA = new Stamina();
    public static final Parties PARTIES = new Parties();
    public static final Story STORY = new Story();
    public static final Satchel SATCHEL = new Satchel();
    public static final Cooking COOKING = new Cooking();
    public static final Fishing FISHING = new Fishing();
    public static final DeathCare DEATH = new DeathCare();
    public static final Quests QUESTS = new Quests();
    public static final TitanGuard GUARD = new TitanGuard();
    public static final QuickHeal HEAL = new QuickHeal();
    public static final Cosmetics COSMETICS = new Cosmetics();
    public static final WorldCare CARE = new WorldCare();
    public static final Loadout LOADOUT = new Loadout();
    public static final Characters CHARACTERS = new Characters();
    public static final Wallet WALLET = new Wallet();
    public static final Gear GEAR = new Gear();
    public static final Combat COMBAT = new Combat();
    public static final TitanLevels TITAN_LEVELS = new TitanLevels();
    public static final Market MARKET = new Market();
    public static final Roles ROLES = new Roles();
    public static final Homes HOMES = new Homes();
    public static final Forge FORGE = new Forge();
    public static final GameModes MODES = new GameModes();
    public static final Exchange EXCHANGE = new Exchange();
    public static final Factions FACTIONS = new Factions();
    public static final FactionWar WAR = new FactionWar();
    public static final Duels DUELS = new Duels();
    public static final Loot LOOT = new Loot();
    public static final Stats STATS = new Stats();
    public static final Regiments REGIMENTS = new Regiments();
    public static final Raids RAID_BOSSES = new Raids();
    public static final TitanActivity ACTIVITY = new TitanActivity();
    public static final Estate ESTATE = new Estate();
    public static final Recovery RECOVERY = new Recovery();
    public static final BladeCare BLADES = new BladeCare();
    public static final Downed DOWNED = new Downed();
    public static final Waves WAVES = new Waves();
    public static final Grab GRAB = new Grab();
    public static final OdmBoost ODM = new OdmBoost();
    public static final Townsfolk FOLK = new Townsfolk();
    public static final CaveCarver CAVES = new CaveCarver();
    public static final Store STORE = new Store();
    public static final Inbox INBOX = new Inbox();
    public static final Alerts ALERTS = new Alerts();
    public static final Dreams DREAMS = new Dreams();
    public static final TownRepair TOWN_REPAIR = new TownRepair();
    public static final Residents RESIDENTS = new Residents();
    public static final Dialogue DIALOGUE = new Dialogue();
    public static final Vendors VENDORS = new Vendors();
    public static final Bounties BOUNTIES = new Bounties();
    public static final Escorts ESCORTS = new Escorts();
    public static final Season SEASON = new Season();
    public static final EventShop EVENTS = new EventShop();
    public static final Social SOCIAL = new Social();
    public static final Furniture FURNITURE = new Furniture();
    public static final HomeRaids RAIDS = new HomeRaids();
    public static final TitanCrowd CROWD = new TitanCrowd();
    public static final Tasks TASKS = new Tasks();
    public static final Guard GUARD_FIGHT = new Guard();
    public static final Coins COINS = new Coins();
    public static final Abilities ABILITIES = new Abilities();
    public static final Classes CLASSES = new Classes();
    public static final Ferries FERRIES = new Ferries();
    public static final Fog FOG = new Fog();
    public static final Witness WITNESS = new Witness();
    public static final Horses HORSES = new Horses();
    public static final Extraction EXTRACT = new Extraction();
    private static final java.util.Map<java.util.UUID, Long> LAST_SHOT = new java.util.HashMap<>();

    /** True if this player runs the mod on their client (custom screens and HUD). */
    public static boolean hasClient(ServerPlayerEntity p) {
        return ServerPlayNetworking.canSend(p, Net.Sync.ID);
    }

    /** Map image info, areas and campfires: everything the map and minimap need. */
    public static void sendWorldData(ServerPlayerEntity p) {
        if (!ServerPlayNetworking.canSend(p, Net.Campfires.ID)) return;
        ServerPlayNetworking.send(p, new Net.Campfires(PLACES.campfireArray()));
        ServerPlayNetworking.send(p, new Net.Areas(PLACES.areas()));
        Net.MapFiles mi = PLACES.mapInfo();
        if (mi != null) ServerPlayNetworking.send(p, mi);
    }

    /** Sends the character to the player's HUD, or updates the boss bar for vanilla clients. */
    public static void sync(ServerPlayerEntity p, Profile pr) {
        if (!pr.created) return;
        if (hasClient(p)) ServerPlayNetworking.send(p, Net.Sync.of(pr));
        PROGRESSION.updateBar(p, pr);
    }

    private int ticks;

    @Override
    public void onInitialize() {
        // Players carried over to a new world (/carry): Kata Core has the same, with these paths, if it's here too.
        if (!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("kata_core")) Carry.init();
        // Vanilla monsters that turn up anyway are taken out just after (never mid-load).
        java.util.List<net.minecraft.entity.Entity> unwanted = new java.util.ArrayList<>();
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents.ENTITY_LOAD.register((e, w) -> {
            if (CARE.unwanted(e) && unwanted.size() < 4096) unwanted.add(e);
        });
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(s -> {
            if (unwanted.isEmpty()) return;
            for (var e : unwanted) if (!e.isRemoved()) e.discard();
            unwanted.clear();
        });
        Refueler.register();
        GiantTrees.register();
        AotParticles.register();
        HitSounds.register();
        // (Before the talk and trade handlers: a crouching right-click on a fighter is a grab.)
        Throws.register();
        PassiveHeal.register();
        Occupation.register();
        Elites.register();
        Troops.register();
        Locks.register();
        Cinematics.register();
        Director.register();
        SwingMetrics.register();
        Delves.register();
        Contracts.register();
        Net.register();
        Pursuit.register();
        Prestige.register();
        BuildId.register();
        ServerUpdate.register();
        IslandMaps.register();
        Weekly.register();
        RankedSeasons.register();
        WorldActivities.register();
        Reports.register();
        GameModes.register();
        SwingSites.register();
        Board.register();
        Access.register();
        Backups.register();
        ServerPlayNetworking.registerGlobalReceiver(Net.ContractAction.ID, (payload, ctx) -> Contracts.action(ctx.player(), payload.action(), payload.arg()));
        SatchelHandler.register();
        Crafting.register();
        Harvest.register();
        AirMoves.register();
        Impact.register();
        Adrenaline.register();
        Swings.register();
        Mentors.register();
        // After the payloads exist, and ahead of the other death handlers (a fall in the arena is never a real death).
        Arenas.register();
        WarParties.register();
        Stuns.register();
        Chains.register();
        Clashes.register();
        Finishers.register();
        Trades.register();
        Extraction.registerGuards();
        // A guest in someone's home looks but doesn't touch: no chests, barrels, stations, levers or
        // anything else, only the doors (which take them back out). Ahead of every other handler.
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (world.isClient || !(player instanceof ServerPlayerEntity sp) || world.getRegistryKey() != Homes.WORLD) return ActionResult.PASS;
            if (sp.isCreative() && sp.hasPermissionLevel(2) || Extraction.inLobby(sp)) return ActionResult.PASS;
            if (!HOMES.isHomeSpace(hit.getBlockPos()) || HOMES.canBuild(sp, hit.getBlockPos())) return ActionResult.PASS;
            if (Homes.isDoor(world.getBlockState(hit.getBlockPos()))) return ActionResult.PASS;
            if (hand == net.minecraft.util.Hand.MAIN_HAND) sp.sendMessage(Text.literal("You're a guest here: that isn't yours to touch.").formatted(Formatting.GRAY), true);
            return ActionResult.FAIL;
        });
        net.fabricmc.fabric.api.event.player.UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (world.isClient || !(player instanceof ServerPlayerEntity sp) || world.getRegistryKey() != Homes.WORLD) return ActionResult.PASS;
            if (sp.isCreative() && sp.hasPermissionLevel(2) || Extraction.inLobby(sp) || !HOMES.isHomeSpace(entity.getBlockPos())
                || HOMES.canBuild(sp, entity.getBlockPos())) return ActionResult.PASS;
            if (entity instanceof net.minecraft.entity.player.PlayerEntity) return ActionResult.PASS;
            return ActionResult.FAIL;
        });
        // The Extraction lobby's board and stash, and a run's supply barrels (ahead of the land protection).
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (world.isClient || !(player instanceof ServerPlayerEntity sp) || hand != net.minecraft.util.Hand.MAIN_HAND) return ActionResult.PASS;
            return EXTRACT.use(sp, hit.getBlockPos()) ? ActionResult.SUCCESS : ActionResult.PASS;
        });
        // Chests and barrels out in the world are searched in the loot screen (walk while you
        // rummage), not the vanilla chest window. Homes, home plots and the lobby keep their own.
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (world.isClient || !(player instanceof ServerPlayerEntity sp) || hand != net.minecraft.util.Hand.MAIN_HAND || sp.isSneaking()) return ActionResult.PASS;
            net.minecraft.util.math.BlockPos pos = hit.getBlockPos();
            var key = world.getRegistryKey();
            if (key == Homes.WORLD || key == Extraction.SKY || HomePlots.plotAt(pos, 0) >= 0) return ActionResult.PASS;
            var state = world.getBlockState(pos);
            boolean box = state.isOf(net.minecraft.block.Blocks.BARREL) || state.getBlock() instanceof net.minecraft.block.ChestBlock;
            if (!box || !(world.getBlockEntity(pos) instanceof net.minecraft.block.entity.LootableContainerBlockEntity lc)) return ActionResult.PASS;
            // Someone's chest in town: theft, if anyone is watching.
            if (!CARE.canBuild(sp, pos) && WITNESS.theft(sp)) return ActionResult.FAIL;
            if (world.getRegistryKey() == net.minecraft.world.World.OVERWORLD) LootBox.fillWild(sp.getServerWorld(), pos, lc);
            LootBox.show(sp, pos, state.getBlock().getName().getString());
            return ActionResult.SUCCESS;
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.ExtractionAction.ID, (payload, ctx) -> EXTRACT.action(ctx.player(), payload.action(), payload.arg()));
        // Inventory and money actions: a handful a second at most each (a modified client can't flood them).
        ServerPlayNetworking.registerGlobalReceiver(Net.StashAction.ID, (payload, ctx) -> {
            if (RateLimit.allow(ctx.player(), "stash", 40, 400)) Stash.action(ctx.player(), payload.action(), payload.slot());
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.LootAction.ID, (payload, ctx) -> {
            if (RateLimit.allow(ctx.player(), "loot", 40, 200)) LootBox.action(ctx.player(), payload.action(), payload.slot());
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.MarketAction.ID, (payload, ctx) -> {
            ServerPlayerEntity p = ctx.player();
            if (!RateLimit.allow(p, "market", 120, 20)) return;
            if (!PROFILES.get(p.getUuid()).created) return;
            switch (payload.action()) {
                case "open" -> MARKET.open(p);
                case "buy" -> MARKET.buy(p, payload.item(), payload.qty());
                case "sell" -> MARKET.sell(p, payload.item(), payload.qty());
                case "sellgear" -> MARKET.sellGear(p, payload.qty());
                case "exchange" -> {
                    EXCHANGE.deliver(p);
                    EXCHANGE.send(p);
                }
                case "list" -> {
                    // item carries "startBid:hours" for auctions (empty for buy-now only).
                    long start = 0;
                    int hours = 24;
                    try {
                        String[] parts = payload.item().split(":");
                        if (!parts[0].isBlank()) start = Long.parseLong(parts[0]);
                        if (parts.length > 1) hours = Integer.parseInt(parts[1]);
                    } catch (NumberFormatException ignored) {
                        // buy-now only
                    }
                    EXCHANGE.list(p, payload.qty(), payload.number(), start, hours);
                }
                case "bid" -> {
                    try {
                        EXCHANGE.bid(p, Long.parseLong(payload.item()), payload.number());
                    } catch (NumberFormatException ignored) {
                        // bad listing id
                    }
                }
                case "buylisting" -> EXCHANGE.buy(p, payload.number());
                case "cancel" -> EXCHANGE.cancel(p, payload.number());
                default -> { }
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.ModeAction.ID, (payload, ctx) -> {
            if (payload.mode().equals("open")) MODES.send(ctx.player(), true);
            else MODES.choose(ctx.player(), payload.mode());
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.ForgeAction.ID, (payload, ctx) -> {
            ServerPlayerEntity p = ctx.player();
            // Only at your own home forge.
            if (!Extraction.inLobby(p) && (p.getWorld().getRegistryKey() != Homes.WORLD || !HOMES.canBuild(p, p.getBlockPos()))) return;
            if (payload.action().equals("upgrade")) FORGE.upgrade(p, payload.slot(), payload.quality());
            else if (payload.action().equals("craft")) FORGE.craft(p, payload.recipe(), payload.quality());
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.HomeAction.ID, (payload, ctx) -> HOMES.action(ctx.player(), payload.action(), payload.home(), payload.arg()));
        // Doors: into your home in town, back out inside; the anvil of a home forge opens the forge.
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            // Old horse spawn eggs become owned horses instead of loose ones.
            if (!world.isClient && player instanceof ServerPlayerEntity sp && HORSES.useEgg(sp, player.getStackInHand(hand))) return ActionResult.SUCCESS;
            return ActionResult.PASS;
        });
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (world.isClient || !(player instanceof ServerPlayerEntity sp) || hand != net.minecraft.util.Hand.MAIN_HAND) return ActionResult.PASS;
            var state = world.getBlockState(hit.getBlockPos());
            // Property plots: sneak + use on the plot, or use its "For sale" sign.
            if (world.getRegistryKey() == net.minecraft.world.World.OVERWORLD && PROFILES.get(sp.getUuid()).created) {
                boolean sign = state.getBlock() instanceof net.minecraft.block.AbstractSignBlock;
                if ((sign || sp.isSneaking()) && !Homes.isDoor(state) && HOMES.usePlot(sp, hit.getBlockPos(), sign)) return ActionResult.SUCCESS;
            }
            if (Homes.isDoor(state)) {
                if (world.getRegistryKey() == net.minecraft.world.World.OVERWORLD && PROFILES.get(sp.getUuid()).created
                    && HOMES.useDoor(sp, hit.getBlockPos(), sp.isSneaking())) return ActionResult.SUCCESS;
                if (world.getRegistryKey() == Homes.WORLD && HOMES.useHomeDoor(sp, hit.getBlockPos())) return ActionResult.SUCCESS;
            }
            // Any anvil on your own property is your forge (the yard smithy, or a Workshop Anvil).
            if ((state.isIn(net.minecraft.registry.tag.BlockTags.ANVIL) || state.isOf(net.minecraft.block.Blocks.GRINDSTONE)
                || state.isOf(net.minecraft.block.Blocks.SMITHING_TABLE)) && PROFILES.get(sp.getUuid()).created
                && (HOMES.hasUpgrade(sp, hit.getBlockPos(), Homes.Upgrade.FORGE) || FURNITURE.ownProperty(sp, hit.getBlockPos()))) {
                FORGE.open(sp);
                return ActionResult.SUCCESS;
            }
            return ActionResult.PASS;
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.FactionAction.ID, (payload, ctx) -> {
            if (payload.action().equals("open")) FACTIONS.send(ctx.player(), true);
            else FACTIONS.action(ctx.player(), payload.action(), payload.arg());
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.CharacterAction.ID, (payload, ctx) -> {
            if (payload.action().equals("list")) CHARACTERS.send(ctx.player(), true);
            else CHARACTERS.action(ctx.player(), payload.action(), payload.slot());
        });
        // Danny's AoT bloodline reroll: two per character.
        UseItemCallback.EVENT.register((player, world, hand) -> {
            var stack = player.getStackInHand(hand);
            if (!world.isClient && player instanceof ServerPlayerEntity sp && Characters.isRerollItem(stack) && !CHARACTERS.allowReroll(sp)) {
                return net.minecraft.util.TypedActionResult.fail(stack);
            }
            return net.minecraft.util.TypedActionResult.pass(stack);
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.Struggle.ID, (payload, ctx) -> GRAB.strike(ctx.player()));
        ServerPlayNetworking.registerGlobalReceiver(Net.OdmJump.ID, (payload, ctx) -> ODM.boost(ctx.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(Net.CatalogGive.ID, (payload, ctx) -> Catalog.give(ctx.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(Net.DuelChallenge.ID, (payload, ctx) -> {
            ServerPlayerEntity t;
            try {
                t = ctx.server().getPlayerManager().getPlayer(java.util.UUID.fromString(payload.target()));
            } catch (Exception e) {
                t = null;
            }
            if (t != null) DUELS.challenge(ctx.player(), t, new Duels.Rules(Math.max(0, Math.min(Duels.RINGS.length - 1, payload.ring() % 10)) + 10 * Math.max(0, Math.min(2, payload.ring() / 10 % 10))
                + 100 * Math.max(0, Math.min(3, payload.ring() / 100)),
                payload.odm(), payload.abilities(), payload.food()));
        });
        // Downed: no fighting back and no patching yourself up (a squadmate has to).
        net.fabricmc.fabric.api.event.player.AttackEntityCallback.EVENT.register((player, world, hand, entity, hit) ->
            !world.isClient && player instanceof ServerPlayerEntity sp && DOWNED.isDowned(sp) ? ActionResult.FAIL : ActionResult.PASS);
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) ->
            !(source.getAttacker() instanceof ServerPlayerEntity atk) || !DOWNED.isDowned(atk));
        UseItemCallback.EVENT.register((player, world, hand) -> {
            var stack = player.getStackInHand(hand);
            if (!world.isClient && player instanceof ServerPlayerEntity sp && DOWNED.isDowned(sp)) return net.minecraft.util.TypedActionResult.fail(stack);
            return net.minecraft.util.TypedActionResult.pass(stack);
        });
        // Duels without food: nothing to eat or drink.
        UseItemCallback.EVENT.register((player, world, hand) -> {
            var stack = player.getStackInHand(hand);
            if (!world.isClient && player instanceof ServerPlayerEntity sp
                && (stack.contains(net.minecraft.component.DataComponentTypes.FOOD) || stack.getItem() instanceof net.minecraft.item.PotionItem)
                && DUELS.blocksFood(sp)) return net.minecraft.util.TypedActionResult.fail(stack);
            return net.minecraft.util.TypedActionResult.pass(stack);
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.InboxAction.ID, (payload, ctx) -> INBOX.action(ctx.player(), payload.action(), payload.id()));
        ServerPlayNetworking.registerGlobalReceiver(Net.StoreAction.ID, (payload, ctx) -> {
            if (payload.action().equals("open")) STORE.send(ctx.player(), true);
            else STORE.action(ctx.player(), payload.action(), payload.id());
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.FurnitureAction.ID, (payload, ctx) ->
            FURNITURE.action(ctx.player(), payload.action(), payload.piece(), payload.action().equals("place") ? net.minecraft.util.math.BlockPos.fromLong(payload.at()) : null));
        ServerPlayNetworking.registerGlobalReceiver(Net.SkillReset.ID, (payload, ctx) -> {
            ServerPlayerEntity p = ctx.player();
            Profile pr = PROFILES.get(p.getUuid());
            if (!pr.created || pr.skills.isEmpty()) return;
            if (pr.skillResets >= Skill.MAX_RESETS) {
                Notify.toast(p, Text.literal("No resets left").formatted(Formatting.RED), Text.literal("Each character can reset its skills " + Skill.MAX_RESETS + " times"), 0xC0463A);
                return;
            }
            long cost = Skill.resetCost(pr.skillResets);
            if (cost > 0 && !WALLET.spendMarks(p, cost)) {
                Notify.toast(p, Text.literal("Not enough Marks").formatted(Formatting.RED), Text.literal("This reset costs " + cost + " Marks"), 0xC0463A);
                return;
            }
            int refund = 0;
            for (Skill s : pr.skills) refund += s.cost;
            pr.skills.clear();
            pr.skillPoints += refund;
            pr.skillResets++;
            PROGRESSION.apply(p, pr);
            sync(p, pr);
            PROFILES.save(p.getUuid());
            Notify.toast(p, Text.literal("Skills reset").formatted(Formatting.GOLD),
                Text.literal(refund + " points back · " + (Skill.MAX_RESETS - pr.skillResets) + " resets left"), 0xE0B96A, "minecraft:experience_bottle", null);
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.StableAction.ID, (payload, ctx) -> {
            if (payload.action().equals("close")) HORSES.closed(ctx.player());
            else if (payload.action().equals("view")) HORSES.view(ctx.player());
            else HORSES.action(ctx.player(), payload.action(), payload.horse(), payload.arg());
        });
        ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, amount) ->
            !(entity instanceof net.minecraft.entity.passive.AbstractHorseEntity h) || !HORSES.spare(h));
        ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, amount) -> {
            if (!(entity instanceof ServerPlayerEntity sp)) return true;
            boolean ok = DUELS.allowDeath(sp) && (Finishers.striking() || DOWNED.allowDeath(sp, source, amount)) && EXTRACT.allowDeath(sp, source) && TeamWatch.allowDeath(sp);
            if (!ok && Finishers.striking()) Finishers.cancelled(sp);
            return ok;
        });
        // The balloons are a safe place: nothing hurts anyone aboard (the void included).
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) ->
            !(entity instanceof ServerPlayerEntity sp && sp.getWorld().getRegistryKey() == Extraction.lobbyWorld() && Extraction.inLobby(sp)));
        // A scene's titans and actors only touch the players in that scene (and vice versa).
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            net.minecraft.entity.Entity att = source.getAttacker();
            if (att == null) return true;
            net.minecraft.entity.Entity root = TitanLevels.rootOf(att);
            if (root == null) root = att;
            if (entity instanceof ServerPlayerEntity victim && Story.phased(root)) return Story.visibleTo(root, victim);
            if (att instanceof ServerPlayerEntity hitter && Story.phased(entity)) return Story.visibleTo(entity, hitter);
            return true;
        });
        net.fabricmc.fabric.api.event.player.AttackEntityCallback.EVENT.register((player, world, hand, target, hit) ->
            player instanceof ServerPlayerEntity sp && DOWNED.isDowned(sp) ? ActionResult.FAIL : ActionResult.PASS);
        net.fabricmc.fabric.api.event.player.UseItemCallback.EVENT.register((player, world, hand) -> {
            var stack = player.getStackInHand(hand);
            if (!world.isClient && player instanceof ServerPlayerEntity sp && Horses.isWhistle(stack)) {
                HORSES.call(sp);
                sp.getItemCooldownManager().set(stack.getItem(), 30);
                return net.minecraft.util.TypedActionResult.success(stack);
            }
            return net.minecraft.util.TypedActionResult.pass(stack);
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.SlashHit.ID, (payload, ctx) -> COMBAT.slash(ctx.player(), payload.entity()));
        ServerPlayNetworking.registerGlobalReceiver(Net.GuardKey.ID, (payload, ctx) -> GUARD_FIGHT.set(ctx.player(), payload.on()));
        ServerPlayNetworking.registerGlobalReceiver(Net.LauncherParty.ID, (payload, ctx) -> PARTIES.launcherParty(ctx.player(), payload.leader(), payload.members()));
        ServerPlayNetworking.registerGlobalReceiver(Net.TaskAction.ID, (payload, ctx) -> TASKS.action(ctx.player(), payload.action(), payload.arg()));
        ServerPlayNetworking.registerGlobalReceiver(Net.PassAction.ID, (payload, ctx) -> SEASON.action(ctx.player(), payload.action(), payload.tier()));
        ServerPlayNetworking.registerGlobalReceiver(Net.EventAction.ID, (payload, ctx) -> EVENTS.action(ctx.player(), payload.action(), payload.item()));
        ServerPlayNetworking.registerGlobalReceiver(Net.SocialAction.ID, (payload, ctx) -> SOCIAL.action(ctx.player(), payload.action(), payload.target()));
        SOCIAL.registerEvents();
        ServerPlayNetworking.registerGlobalReceiver(Net.FishResult.ID, (payload, ctx) -> FISHING.result(ctx.player(), payload.quality()));
        ServerPlayNetworking.registerGlobalReceiver(Net.ToggleSheath.ID, (payload, ctx) -> {
            if (PROFILES.get(ctx.player().getUuid()).created) LOADOUT.toggle(ctx.player());
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.QuickHealUse.ID, (payload, ctx) -> {
            if (PROFILES.get(ctx.player().getUuid()).created) HEAL.use(ctx.player());
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.SelectCosmetic.ID, (payload, ctx) -> COSMETICS.select(ctx.player(), payload.cosmetic()));
        // APG gun shots (left click): the shooter's client reports the shot and draws its own
        // trail at once; everyone else nearby gets it from here.
        ServerPlayNetworking.registerGlobalReceiver(Net.ShotFired.ID, (payload, ctx) -> {
            ServerPlayerEntity sp = ctx.player();
            if (!AotItems.isApgGun(sp.getMainHandStack())) return;
            long now = sp.getServerWorld().getTime();
            Long last = LAST_SHOT.get(sp.getUuid());
            if (last != null && now - last < 3) return;
            LAST_SHOT.put(sp.getUuid(), now);
            var dir = sp.getRotationVec(1f);
            var eye = sp.getEyePos();
            var end2 = eye.add(dir.multiply(96));
            var hit = sp.getWorld().raycast(new net.minecraft.world.RaycastContext(eye, end2, net.minecraft.world.RaycastContext.ShapeType.COLLIDER,
                net.minecraft.world.RaycastContext.FluidHandling.NONE, sp));
            var to = hit.getType() == net.minecraft.util.hit.HitResult.Type.MISS ? end2 : hit.getPos();
            var start = eye.add(dir.multiply(0.8)).add(0, -0.25, 0);
            Net.Trail t = new Net.Trail(COSMETICS.styled(sp, "trail"), start.x, start.y, start.z, to.x, to.y, to.z);
            HitSounds.shot(sp.getServerWorld(), start, hit.getType() == net.minecraft.util.hit.HitResult.Type.MISS ? null : to, SoundCategory.PLAYERS);
            for (ServerPlayerEntity o : sp.getServerWorld().getPlayers()) {
                if (o != sp && o.squaredDistanceTo(sp) < 128 * 128 && ServerPlayNetworking.canSend(o, Net.Trail.ID)) ServerPlayNetworking.send(o, t);
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.WorldDataRequest.ID, (payload, ctx) -> {
            sendWorldData(ctx.player());
            QUESTS.send(ctx.player());
            QUESTS.markers(ctx.player(), true);
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.QuestAction.ID, (payload, ctx) -> QUESTS.action(ctx.player(), payload.quest(), payload.action()));
        ServerPlayNetworking.registerGlobalReceiver(Net.SetWaypoint.ID, (payload, ctx) -> QUESTS.setWaypoint(ctx.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(Net.MapRequest.ID, (payload, ctx) -> {
            if (payload.name().startsWith("island:")) {
                IslandMaps.request(ctx.player(), payload.name());
                return;
            }
            byte[] data = PLACES.mapBytes(payload.name());
            if (data == null) return;
            int size = 512 * 1024, total = (data.length + size - 1) / size;
            for (int i = 0; i < total; i++) {
                byte[] part = java.util.Arrays.copyOfRange(data, i * size, Math.min(data.length, (i + 1) * size));
                ServerPlayNetworking.send(ctx.player(), new Net.MapChunk(payload.name(), i, total, part));
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.BagAction.ID, (payload, ctx) -> {
            if (!RateLimit.allow(ctx.player(), "bag", 40, 400)) return;
            if (PROFILES.get(ctx.player().getUuid()).created) SATCHEL.action(ctx.player(), payload.action(), payload.slot(), payload.arg());
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.RegimentAction.ID, (payload, ctx) -> REGIMENTS.action(ctx.player(), payload.action(), payload.arg()));
        ServerPlayNetworking.registerGlobalReceiver(Net.RaidAction.ID, (payload, ctx) -> {
            if (!PROFILES.get(ctx.player().getUuid()).created) return;
            if (payload.action().equals("start")) RAID_BOSSES.start(ctx.player(), payload.boss(), payload.difficulty());
            else RAID_BOSSES.send(ctx.player(), false);
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.EstateAction.ID, (payload, ctx) -> ESTATE.action(ctx.player(), payload.action(), payload.arg()));
        ServerPlayNetworking.registerGlobalReceiver(Net.StatsRequest.ID, (payload, ctx) -> STATS.send(ctx.player()));
        ServerPlayNetworking.registerGlobalReceiver(Net.OpenSatchel.ID, (payload, ctx) -> {
            if (PROFILES.get(ctx.player().getUuid()).created) SATCHEL.openScreen(ctx.player());
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.Cook.ID, (payload, ctx) -> COOKING.cook(ctx.player(), payload.recipe(), payload.times(), payload.quality()));
        // Right-click a lit campfire with an empty hand (or while sneaking) to cook.
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (world.isClient || hand != Hand.MAIN_HAND || !(player instanceof ServerPlayerEntity sp)) return ActionResult.PASS;
            var state = world.getBlockState(hit.getBlockPos());
            if (!Cooking.isLitCampfire(state)) return ActionResult.PASS;
            if (!player.getMainHandStack().isEmpty() && !player.isSneaking()) return ActionResult.PASS;
            if (!PROFILES.get(sp.getUuid()).created || !hasClient(sp)) return ActionResult.PASS;
            COOKING.open(sp, hit.getBlockPos());
            return ActionResult.SUCCESS;
        });
        ServerPlayerEvents.COPY_FROM.register((oldPlayer, newPlayer, alive) -> {
            if (!alive && DeathCare.keepsItems(oldPlayer)) newPlayer.getInventory().clone(oldPlayer.getInventory());
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.Create.ID, (payload, ctx) -> CREATION.submit(ctx.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(Net.SpendPoint.ID, (payload, ctx) -> {
            ServerPlayerEntity p = ctx.player();
            Profile pr = PROFILES.get(p.getUuid());
            if (!pr.created || pr.points <= 0 || payload.stat() < 0 || payload.stat() >= Stat.values().length) return;
            pr.points--;
            pr.stats.merge(Stat.values()[payload.stat()], 1, Integer::sum);
            PROGRESSION.apply(p, pr);
            sync(p, pr);
            PROFILES.save(p.getUuid());
            p.playSoundToPlayer(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, SoundCategory.MASTER, 0.6f, 1.2f);
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.DialoguePick.ID, (payload, ctx) -> STORY.pick(ctx.player(), payload.index()));
        ServerPlayNetworking.registerGlobalReceiver(Net.FerryGo.ID, (payload, ctx) -> FERRIES.go(ctx.player(), payload.dest()));
        ServerPlayNetworking.registerGlobalReceiver(Net.UseAbility.ID, (payload, ctx) -> CLASSES.use(ctx.player(), payload.slot()));
        ServerPlayNetworking.registerGlobalReceiver(Net.ChooseRole.ID, (payload, ctx) -> {
            if (payload.cls() >= 0 && payload.cls() < PlayerClass.values().length) CLASSES.choose(ctx.player(), PlayerClass.values()[payload.cls()]);
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.Learn.ID, (payload, ctx) -> {
            ServerPlayerEntity p = ctx.player();
            Profile pr = PROFILES.get(p.getUuid());
            if (!pr.created || payload.skill() < 0 || payload.skill() >= Skill.values().length) return;
            Skill sk = Skill.values()[payload.skill()];
            if (sk.blocked(pr.level, pr.skillPoints, pr::learned, pr.cls()) != null) return;
            pr.skillPoints -= sk.cost;
            pr.skills.add(sk);
            PROGRESSION.apply(p, pr);
            sync(p, pr);
            PROFILES.save(p.getUuid());
            p.playSoundToPlayer(SoundEvents.BLOCK_ENCHANTMENT_TABLE_USE, SoundCategory.MASTER, 0.8f, 1.1f);
            Titles.show(p, Text.empty(), Text.literal("Skill learned: ").formatted(Formatting.GRAY)
                .append(Text.literal(sk.title).formatted(Formatting.GOLD, Formatting.BOLD)), 5, 40, 10);
        });
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (!world.isClient && player instanceof ServerPlayerEntity sp && !sp.isCreative() && !Gear.canUse(sp, sp.getMainHandStack())) {
                Notify.toast(sp, Text.literal("You can't wield this yet").formatted(Formatting.RED),
                    Text.literal("Needs level " + Gear.requiredLevel(sp.getMainHandStack())), 0xC0463A, null, "levellock");
                return ActionResult.FAIL;
            }
            if (!world.isClient && player instanceof ServerPlayerEntity sp) STAMINA.attack(sp, PROFILES.get(sp.getUuid()));
            return ActionResult.PASS;
        });

        // Protected land: no breaking, no buckets or fire, no knocking down frames and paintings.
        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, be) -> {
            if (!world.isClient && player instanceof ServerPlayerEntity sp && FURNITURE.onBreak(sp, pos)) return false;
            if (CARE.canBuild(player, pos)) return true;
            // The wild outside the towns: trees, ores and underground rock are there to be worked.
            if (!player.isCreative() && Harvest.allowed(player, pos, state)) return true;
            // Anyone may put out a fire.
            if (state.getBlock() instanceof net.minecraft.block.AbstractFireBlock) return true;
            CARE.deny(player);
            return false;
        });
        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, be) -> {
            // What's harvested from the wild grows back in time; anything else broken stays broken.
            if (Harvest.node(state) && !player.isCreative() && Harvest.allowed(player, pos, state)) CARE.regrowLater(pos, 20L * 60 * 15);
            else CARE.forget(pos);
        });
        UseItemCallback.EVENT.register((player, world, hand) -> {
            var stack = player.getStackInHand(hand);
            if (!world.isClient && (stack.getItem() instanceof net.minecraft.item.BucketItem
                || stack.getItem() instanceof net.minecraft.item.PowderSnowBucketItem) && !CARE.canBuild(player, player.getBlockPos())) {
                CARE.deny(player);
                return net.minecraft.util.TypedActionResult.fail(stack);
            }
            return net.minecraft.util.TypedActionResult.pass(stack);
        });
        // Someone else's chest in town: theft, if anyone is watching.
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!world.isClient && hand == net.minecraft.util.Hand.MAIN_HAND && player instanceof ServerPlayerEntity sp
                && world.getBlockEntity(hit.getBlockPos()) instanceof net.minecraft.block.entity.LockableContainerBlockEntity
                && !CARE.canBuild(player, hit.getBlockPos()) && WITNESS.theft(sp)) {
                return ActionResult.FAIL;
            }
            return ActionResult.PASS;
        });
        // No vanilla chest loot: containers with a loot table are emptied of it before they open.
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!world.isClient && !CARE.config.vanillaChestLoot && world.getRegistryKey() == net.minecraft.world.World.OVERWORLD
                && world.getBlockEntity(hit.getBlockPos()) instanceof net.minecraft.block.entity.LootableContainerBlockEntity lc
                && lc.getLootTable() != null) {
                lc.setLootTable(null);
                lc.markDirty();
            }
            return ActionResult.PASS;
        });
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            var item = player.getStackInHand(hand).getItem();
            if (!world.isClient && (item instanceof net.minecraft.item.FlintAndSteelItem || item instanceof net.minecraft.item.FireChargeItem
                || item instanceof net.minecraft.item.BucketItem || item instanceof net.minecraft.item.PowderSnowBucketItem
                || item instanceof net.minecraft.item.HoeItem || item instanceof net.minecraft.item.ShovelItem
                || item instanceof net.minecraft.item.AxeItem) && !CARE.canBuild(player, hit.getBlockPos())) {
                // Hoes till, shovels make paths, axes strip logs: all changes to the land.
                CARE.deny(player);
                return ActionResult.FAIL;
            }
            return ActionResult.PASS;
        });
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (!world.isClient && (entity instanceof net.minecraft.entity.decoration.AbstractDecorationEntity
                || entity instanceof net.minecraft.entity.decoration.ArmorStandEntity) && !CARE.canBuild(player, entity.getBlockPos())) {
                CARE.deny(player);
                return ActionResult.FAIL;
            }
            return ActionResult.PASS;
        });
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (!world.isClient && hand == net.minecraft.util.Hand.MAIN_HAND && player instanceof ServerPlayerEntity sp && EXTRACT.useEntity(sp, entity)) {
                return ActionResult.SUCCESS;
            }
            return ActionResult.PASS;
        });
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (world.isClient || hand != net.minecraft.util.Hand.MAIN_HAND || !(player instanceof ServerPlayerEntity sp)) return ActionResult.PASS;
            if (STORY.interact(sp, entity)) return ActionResult.SUCCESS;
            if (Raids.commander(entity)) {
                RAID_BOSSES.talk(sp);
                return ActionResult.SUCCESS;
            }
            if (Ferries.ferryman(entity)) {
                FERRIES.talk(sp);
                return ActionResult.SUCCESS;
            }
            if (Horses.isStableMaster(entity)) {
                HORSES.openMaster(sp, entity);
                return ActionResult.SUCCESS;
            }
            if (HORSES.useHorse(sp, entity)) return ActionResult.SUCCESS;
            if (ESCORTS.use(sp, entity)) return ActionResult.SUCCESS;
            // Marleyan troops don't chat or trade.
            if (Troops.is(entity)) return ActionResult.FAIL;
            if (VENDORS.use(sp, entity) || DIALOGUE.talk(sp, entity) || FOLK.talk(sp, entity)) return ActionResult.SUCCESS;
            return ActionResult.PASS;
        });
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (!world.isClient && (entity instanceof net.minecraft.entity.decoration.ItemFrameEntity
                || entity instanceof net.minecraft.entity.decoration.ArmorStandEntity) && !CARE.canBuild(player, entity.getBlockPos())) {
                CARE.deny(player);
                return ActionResult.FAIL;
            }
            return ActionResult.PASS;
        });

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            PROFILES.open(server);
            Troops.loadGrip(server);
            DOWNED.open(server);
            STORY.open(server);
            CLASSES.open(server);
            FERRIES.open(server);
            FOG.open(server);
            WITNESS.open(server);
            PLACES.load(server);
            SATCHEL.open(server);
            QUESTS.load(server);
            AotItems.scan(server);
            COSMETICS.open(server);
            CARE.open(server);
            CARE.spawnRules(server);
            MARKET.open(server);
            EXCHANGE.open(server);
            FACTIONS.open(server);
            WAR.open(server);
            DUELS.open(server);
            INBOX.open(server);
            BOUNTIES.open(server);
            Stalls.open(server);
            STATS.open(server);
            REGIMENTS.open(server);
            RAID_BOSSES.open(server);
            ACTIVITY.open(server);
            ESTATE.open(server);
            HOMES.open(server);
            MODES.open(server);
            SEASON.open(server);
            EVENTS.open(server);
            SOCIAL.open(server);
            FURNITURE.open(server);
            HORSES.open(server);
            CAVES.open(server);
            EXTRACT.open(server);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            PROFILES.saveAll();
            SATCHEL.saveAll();
            CARE.save();
            MARKET.save();
            NAMETAGS.clear();
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayerEntity p = handler.getPlayer();
            Profile pr = PROFILES.get(p.getUuid());
            PARTIES.joined(p);
            COSMETICS.sync(p);
            COSMETICS.sendAll(p);
            COSMETICS.broadcast(p);
            // Again once the client has settled into the world: what's sent mid-login can be dropped
            // as the client clears its state, leaving every worn piece (the 1 of 1s most of all) missing.
            for (int d : new int[] {20, 80}) SCHEDULER.later(d, () -> {
                if (p.isDisconnected()) return;
                COSMETICS.sync(p);
                COSMETICS.sendAll(p);
                COSMETICS.broadcast(p);
            });
            LOADOUT.sendAll(p);
            SCHEDULER.later(100, () -> { if (!p.isDisconnected()) INBOX.joined(p); });
            SCHEDULER.later(120, () -> { if (!p.isDisconnected()) BOUNTIES.joined(p); });
            SCHEDULER.later(40, () -> { if (!p.isDisconnected()) RAID_BOSSES.joined(p); });
            // Aboard a balloon when they left: straight back onto a bench (and the balloon rebuilt if the world lost it).
            if (p.getWorld().getRegistryKey() == Extraction.lobbyWorld()) {
                p.fallDistance = 0;
                p.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(net.minecraft.entity.effect.StatusEffects.SLOW_FALLING, 100, 0, false, false));
                SCHEDULER.later(2, () -> { if (!p.isDisconnected()) EXTRACT.reseat(p); });
            }
            HomeAdmin.joined(p);
            SCHEDULER.later(60, () -> {
                if (!p.isDisconnected()) HomeAdmin.notify(p);
            });
            sendWorldData(p);
            SCHEDULER.later(20, () -> {
                if (p.isDisconnected()) return;
                WALLET.sync(p);
                SEASON.daily(p);
                boolean several = PROFILES.account(p.getUuid()).slots.size() > 1;
                // Returning players choose their character (the last one played is ready to continue).
                if (pr.created || several) CHARACTERS.send(p, true);
                if (!pr.created) {
                    if (!several || !hasClient(p)) CREATION.begin(p);
                } else {
                    // Character creation makes you untouchable; never let that outlive it (it's saved with the player).
                    if (!CREATION.active(p) && !p.isCreative() && !p.isSpectator()) p.setInvulnerable(false);
                    PROGRESSION.apply(p, pr);
                    sync(p, pr);
                    NAMETAGS.update(p, pr);
                    SATCHEL.send(p, false);
                    STORY.send(p, pr);
                    EXTRACT.joined(p);
                    p.sendMessage(Text.literal("Welcome back, ").formatted(Formatting.GRAY)
                        .append(Text.literal(pr.name).formatted(Formatting.GOLD, Formatting.BOLD))
                        .append(Text.literal(".").formatted(Formatting.GRAY)), true);
                }
            });
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerPlayerEntity p = handler.getPlayer();
            if (CREATION.active(p)) {
                CREATION.end(p);
                p.setInvulnerable(false);
            }
            NAMETAGS.remove(p);
            STAMINA.remove(p);
            SATCHEL.unload(p.getUuid());
            QUESTS.forget(p);
            HEAL.forget(p);
            DOWNED.forget(p);
            BLADES.forget(p.getUuid());
            LOADOUT.forget(p);
            INBOX.forget(p.getUuid());
            ALERTS.forget(p.getUuid());
            BOUNTIES.left(p);
            TeamWatch.left(p);
            WAVES.forget(p);
            RAID_BOSSES.forget(p);
            ESTATE.forget(p);
            ROLES.forget(p);
            HOMES.forget(p);
            GRAB.forget(p);
            ODM.forget(p.getUuid());
            PROGRESSION.forgetHunger(p);
            PROGRESSION.removeBar(p);
            FISHING.forget(p.getUuid());
            FURNITURE.forget(p.getUuid());
            CROWD.forget(p.getUuid());
            GUARD_FIGHT.forget(p.getUuid());
            ABILITIES.forget(p.getUuid());
            CLASSES.forget(p.getUuid());
            FOG.forget(p.getUuid());
            WITNESS.forget(p.getUuid());
            STORY.forget(p);
            HORSES.forget(p);
            EXTRACT.forget(p);
            COINS.forget(p.getUuid());
            PROFILES.unload(p.getUuid());
        });

        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            Profile pr = PROFILES.get(newPlayer.getUuid());
            PROGRESSION.removeBar(oldPlayer);
            NAMETAGS.remove(oldPlayer);
            if (!pr.created) return;
            PROGRESSION.apply(newPlayer, pr);
            newPlayer.setHealth(newPlayer.getMaxHealth());
            STAMINA.refill(newPlayer);
            PROGRESSION.forgetHunger(newPlayer);
            sync(newPlayer, pr);
            NAMETAGS.update(newPlayer, pr);
            // After a death: wake at the nearest recovery post, or at home if chosen.
            if (!alive && !EXTRACT.respawn(newPlayer)) RECOVERY.respawn(newPlayer);
        });

        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (NAMETAGS.isStray(entity)) entity.discard();
            // Triple T titans never walk this world (whatever spawned them).
            else if (!world.isClient && TitanTypes.banned(entity)) entity.discard();
            // Fast, wild titans only where someone in titan form can fight them.
            else if (!world.isClient && TitanTypes.fast(entity) && !(entity.hasPassengers() && entity.getControllingPassenger() instanceof ServerPlayerEntity)
                && !TitanTypes.shifterNear(world, entity.getX(), entity.getZ(), 96)) entity.discard();
            else if (!world.isClient && ESTATE.stray(entity)) entity.discard();
            else if (!world.isClient && STORY.stray(entity)) entity.discard();
            else if (!world.isClient && Extraction.stray(entity)) entity.discard();
            else if (!world.isClient && CrateShow.stray(entity)) entity.discard();
        });

        ServerTickEvents.END_SERVER_TICK.register(this::tick);
        Infusions.register();
        DREAMS.register();
        ServerPlayNetworking.registerGlobalReceiver(Net.DreamDone.ID, (payload, ctx) -> DREAMS.done(ctx.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(Net.VendorBuy.ID, (payload, ctx) -> {
            if (RateLimit.allow(ctx.player(), "vendor", 80, 30)) VENDORS.buy(ctx.player(), payload.entity(), payload.index(), payload.qty());
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.VendorSell.ID, (payload, ctx) -> {
            if (RateLimit.allow(ctx.player(), "vendor", 80, 30)) VENDORS.sell(ctx.player(), payload.entity(), payload.addr(), payload.qty());
        });
        ServerPlayNetworking.registerGlobalReceiver(Net.TalkChoice.ID, (payload, ctx) -> {
            if (!ESCORTS.choose(ctx.player(), payload.entity(), payload.option())) DIALOGUE.choose(ctx.player(), payload.entity(), payload.option());
        });

        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) ->
            !CREATION.chat(sender, message.getContent().getString()));

        ServerLivingEntityEvents.AFTER_DEATH.register(this::onDeath);

        CommandRegistrationCallback.EVENT.register((dispatcher, registry, env) -> {
            Commands.register(dispatcher);
            PARTIES.register(dispatcher);
        });

        // No friendly fire inside a party (unless the two are dueling), and no duel hits before the count.
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (!(entity instanceof ServerPlayerEntity victim && source.getAttacker() instanceof ServerPlayerEntity attacker)) return true;
            if (Arenas.decides(victim, attacker)) return Arenas.allowHit(victim, attacker);
            if (DUELS.dueling(victim.getUuid(), attacker.getUuid())) return DUELS.allowHit(victim, attacker);
            return !PARTIES.same(attacker.getUuid(), victim.getUuid());
        });
        GUARD_FIGHT.register();
        COMBAT.register();
        TITAN_LEVELS.register();
    }

    private void tick(MinecraftServer server) {
        SCHEDULER.tick();
        ticks++;
        CARE.tick(ticks, false);
        MARKET.tick(ticks);
        EXCHANGE.tick(ticks);
        DOWNED.tick(ticks);
        CLASSES.tick(ticks);
        FERRIES.tick(ticks);
        FOG.tick(ticks);
        WITNESS.tick(ticks);
        FOLK.tick(server.getOverworld(), ticks);
        TOWN_REPAIR.tick(server.getOverworld(), ticks);
        RESIDENTS.tick(server.getOverworld(), ticks);
        VENDORS.tick(server.getOverworld(), ticks);
        BOUNTIES.tick(ticks);
        TeamWatch.tick(server, ticks);
        ESCORTS.tick(server, ticks);
        CAVES.tick(server.getOverworld());
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            CREATION.tick(p);
            ALERTS.tick(p, ticks);
            STAMINA.tick(p, PROFILES.get(p.getUuid()), ticks);
            STORY.tick(p, PROFILES.get(p.getUuid()), ticks);
            QUESTS.tick(p, PROFILES.get(p.getUuid()), ticks);
            if (PROFILES.get(p.getUuid()).created) LOADOUT.tick(p, ticks);
            WAVES.tick(p, ticks);
            if (PROFILES.get(p.getUuid()).created) ROLES.tick(p, ticks);
            GRAB.tick(p, ticks);
            ODM.tick(p, ticks);
            HOMES.tick(p, ticks);
            FURNITURE.tick(p, ticks);
            GUARD_FIGHT.tick(p, ticks);
            ABILITIES.tick(p);
            if (ticks % 2 == 0) BLADES.tick(p);
            if (ticks % 10 == 0) Safe.unstick(p);
            HORSES.tick(p, ticks);
            if (ticks % 20 == 5) GEAR.enforceLevels(p);
            COINS.tick(p, ticks);
            if (ticks % 1200 == 0 && !CROWD.afk(p)) TASKS.count(p, Tasks.MINUTES, 1);
            if (ticks % 5 == 0 && PROFILES.get(p.getUuid()).created) {
                SATCHEL.tickSupplies(p);
                SATCHEL.sweep(p);
                HEAL.sync(p, ticks % 40 == 0);
            }
            if (ticks % 20 == 0 && PROFILES.get(p.getUuid()).created) PROGRESSION.hunger(p);
        }
        PARTIES.tick(server, ticks);
        GUARD.tick(server, ticks);
        RAIDS.tick(server, ticks);
        if (ticks % 600 == 300) HORSES.sweep(server.getOverworld());
        CROWD.tick(server, ticks);
        WAR.tick(ticks);
        DUELS.tick(ticks);
        if (ticks % 60 == 15) PlayerRoster.broadcast(server);
        EXTRACT.tick(ticks);
        LootBox.tick(server);
        Crafting.tick(server, ticks);
        Harvest.tick(server);
        AirMoves.tick(server);
        Impact.tick(server);
        Adrenaline.tick(server);
        if (ticks % 20 == 17) Downed.tickWounds(server);
        Mentors.tick(server, ticks);
        LOOT.tick(ticks);
        TITAN_LEVELS.tick(server, ticks);
        RAID_BOSSES.tick(ticks);
        ACTIVITY.tick(ticks);
        ESTATE.tick(ticks);
        NAMETAGS.tick(server, ticks);
        if (ticks % (20 * 300) == 0) {
            PROFILES.saveAll();
            SATCHEL.saveAll();
        }
    }

    public static boolean isTitan(Entity e) {
        if (e.getCommandTags().contains("aot_titan")) return true;
        String id = Registries.ENTITY_TYPE.getId(e.getType()).getPath();
        return id.contains("titan");
    }

    private void onDeath(LivingEntity dead, net.minecraft.entity.damage.DamageSource source) {
        if (dead instanceof ServerPlayerEntity sp) {
            if (source.getAttacker() instanceof ServerPlayerEntity pk && pk != sp) BOUNTIES.playerKilled(sp, pk);
            ESCORTS.onPlayerDeath(sp);
            DEATH.onDeath(sp, source);
            EXTRACT.onDeath(sp);
            RECOVERY.onDeath(sp);
            return;
        }
        {
            // Kill loot goes straight to the killer's bag, not the ground.
            ServerPlayerEntity looter = source.getAttacker() instanceof ServerPlayerEntity a ? a : isTitan(dead) ? TITAN_LEVELS.lastStriker(dead) : null;
            if (looter != null) Loot.sweep(dead, looter);
        }
        if (Troops.is(dead) && dead instanceof net.minecraft.entity.passive.VillagerEntity v && dead.getWorld() instanceof net.minecraft.server.world.ServerWorld sw) {
            Troops.died(sw, v, source, Extraction.levelIn(sw, dead.getX(), dead.getZ()));
            return;
        }
        if (!isTitan(dead)) return;
        Entity attacker = source.getAttacker();
        // Danny's nape kill may carry no attacker: credit whoever just cut this titan.
        ServerPlayerEntity killer = attacker instanceof ServerPlayerEntity atk ? atk : TITAN_LEVELS.lastStriker(dead);
        WAVES.onKill(killer, dead);
        ACTIVITY.onKill(killer, dead);
        Elites.onKill(killer, dead);
        EXTRACT.onTitanKill(killer, dead);
        if (killer == null) return;
        Mentors.count(killer, "titans", 1);
        long xp = Progression.forLevel(Math.max(1, TitanLevels.level(dead)), PROFILES.get(killer.getUuid()).level, 30 + Math.round(dead.getMaxHealth() / 12));
        if (PROFILES.get(killer.getUuid()).has(Skill.TITAN_SLAYER)) xp = Math.round(xp * 1.25);
        reward(killer, xp, true, "Titan slain");
        // Salvage: a little for every titan, more for bosses and shifters, double out on a run.
        long salvage = TitanGuard.isShifter(dead) ? 12 : dead.hasCustomName() || dead.getMaxHealth() >= 300 ? 5 : 1;
        Stash.earn(killer, Extraction.inRun(killer.getUuid()) ? salvage * 2 : salvage);
        // A bounty in Marks, and maybe gear (bosses and shifters always drop).
        // Personal loot: everyone who fought it gets their own Marks and their own roll at gear.
        java.util.List<ServerPlayerEntity> earners = LOOT.earners(killer, dead);
        long bounty = 4 + Math.round(dead.getMaxHealth() / 40);
        for (ServerPlayerEntity er : earners) {
            Coins.give(er, er == killer ? bounty : Math.max(2, bounty * 3 / 4));
            GEAR.titanDrop(er, dead, Extraction.levelIn(dead.getWorld(), dead.getX(), dead.getZ()));
        }
        QUESTS.onTitanKill(killer, dead.getX(), dead.getZ());
        FACTIONS.onTitanKill(killer, dead.getX(), dead.getZ());
        WAR.onKill(killer, dead);
        REGIMENTS.gain(killer, TitanGuard.isShifter(dead) ? 40 : 5);
        SEASON.xp(killer, Season.XP_TITAN);
        TASKS.count(killer, Tasks.TITANS, 1);
        EVENTS.onTitanKill(killer);
        // Party members within 64 blocks share 60%; anyone else within 32 blocks gets an assist.
        for (ServerPlayerEntity p : killer.getServerWorld().getPlayers()) {
            if (p == killer) continue;
            double d2 = p.squaredDistanceTo(dead);
            if (PARTIES.same(killer.getUuid(), p.getUuid()) && d2 < 64 * 64) {
                reward(p, Math.round(xp * 0.6), false, "Party kill");
                SEASON.xp(p, Season.XP_TITAN / 2);
                QUESTS.onTitanKill(p, dead.getX(), dead.getZ());
            }
            else if (d2 < 32 * 32) reward(p, xp / 2, false, "Assist");
        }
    }

    private void reward(ServerPlayerEntity p, long xp, boolean killer, String label) {
        Profile pr = PROFILES.get(p.getUuid());
        if (!pr.created) return;
        if (killer) pr.titanKills++;
        xp = Math.round(xp * (1 + REGIMENTS.bonus(p.getUuid())));
        if (!Pops.send(p, "xp", xp, label)) p.sendMessage(Text.literal("+" + xp + " XP  ").formatted(Formatting.GOLD, Formatting.BOLD)
            .append(Text.literal(label).formatted(Formatting.RED)), true);
        if (killer) p.playSoundToPlayer(SoundEvents.ENTITY_PLAYER_LEVELUP, SoundCategory.PLAYERS, 0.5f, 1.4f);
        PROGRESSION.addXp(p, pr, xp);
    }
}
