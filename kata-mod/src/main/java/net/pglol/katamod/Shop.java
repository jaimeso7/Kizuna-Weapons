package net.pglol.katamod;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.pglol.kata.Kit;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Kata's credits and its shop (the Kata server's own: Kata Core has no money in it). The shop is for
 * grinding and showing off, never for winning: cosmetics, a season's battle pass, and crates (a gacha,
 * with its odds shown and a pity counter); and, under Utility, more pack room.
 *
 * Every Kizuna game keeps its own currency, never shared; but a player can move some of it from one game
 * to another to save up or spend across them. A move is written to the network's exchange
 * (kizuna-exchange/ beside the server, one file per player): this game takes the credits out and writes
 * an entry addressed to the other game, and on joining it collects any entries addressed to "kata". Other
 * games do the same with their own currencies; 1 to 1 for now.
 *
 * Credits and pass XP come from tournament bouts for now (a win more than a loss); operators can give
 * credits. Cosmetics are owned now and worn once their models arrive.
 */
public final class Shop {
    private Shop() {}

    public static final String GAME = "kata";
    /** Other Kizuna games credits can be moved to (their exchange names and what they're called). */
    public static final String[][] GAMES = {{"aot_rpg", "AoT RPG"}};

    // ---- what's for sale ----

    public record Offer(String id, String name, String about, int price) { }

    /** Utility: more pack room. */
    public static final List<Offer> OFFERS = List.of(new Offer("pack9", "Pack room +9", "Nine more storage slots in your pack", 300));

    /** Cosmetics: rarity 0 common, 1 rare, 2 epic, 3 legendary. Bought outright, or from crates. */
    public record Cosmetic(String id, String name, String slot, int rarity, int price) { }

    public static final List<Cosmetic> COSMETICS = List.of(
        new Cosmetic("band_white", "White headband", "Headband", 0, 120),
        new Cosmetic("band_crimson", "Crimson headband", "Headband", 1, 320),
        new Cosmetic("belt_black", "Black belt wrap", "Belt", 0, 150),
        new Cosmetic("wraps_ink", "Ink hand wraps", "Gloves", 1, 380),
        new Cosmetic("gi_midnight", "Midnight gi", "Chest", 2, 900),
        new Cosmetic("mask_kitsune", "Kitsune mask", "Mask", 2, 1100),
        new Cosmetic("aura_ember", "Ember aura", "Aura", 3, 0),
        new Cosmetic("trail_sakura", "Sakura strike trail", "Trail", 3, 0));

    public static Cosmetic cosmetic(String id) {
        for (Cosmetic c : COSMETICS) if (c.id().equals(id)) return c;
        return null;
    }

    /** The season pass: tiers, the XP each takes, and the premium track's price. */
    public static final String SEASON = "Season 1: First Bell";
    public static final int TIERS = 30, TIER_XP = 100, PREMIUM_PRICE = 950;

    /** What a tier gives: on the free track credits (a crate key every fifth), on premium more, keys and cosmetics. */
    public static String reward(int tier, boolean premium) {
        if (!premium) return tier % 5 == 0 ? "key" : "credits:" + 25;
        if (tier == 10) return "cosmetic:band_crimson";
        if (tier == 20) return "cosmetic:wraps_ink";
        if (tier == 30) return "cosmetic:aura_ember";
        return tier % 3 == 0 ? "key" : "credits:" + 50;
    }

    /** The crate: a key, or this many credits, for one roll. */
    public static final int CRATE_PRICE = 160, PITY = 40;
    /** Its table, with odds shown in the shop: credits, pack room, or a cosmetic of a rarity. Weights out of 1000. */
    public static final String[][] CRATE = {
        {"credits:60", "380", "60 credits"},
        {"credits:200", "160", "200 credits"},
        {"pack", "60", "Pack room +9"},
        {"rarity:0", "250", "A common cosmetic"},
        {"rarity:1", "110", "A rare cosmetic"},
        {"rarity:2", "32", "An epic cosmetic"},
        {"rarity:3", "8", "A legendary cosmetic"},
    };

    // ---- payloads ----

    /** Your whole profile for the shop. claimed: one bit a tier (1 << tier). */
    public record WalletOf(long credits, int keys, int xp, boolean premium, long freeClaimed, long premClaimed, int pity,
                           List<String> owned, String lastRoll, int packSize, int packMax) implements CustomPayload {
        public static final Id<WalletOf> ID = new Id<>(Identifier.of(KataMod.ID, "wallet_of"));
        public static final PacketCodec<RegistryByteBuf, WalletOf> CODEC = PacketCodec.of((v, b) -> {
            b.writeVarLong(v.credits);
            b.writeVarInt(v.keys);
            b.writeVarInt(v.xp);
            b.writeBoolean(v.premium);
            b.writeLong(v.freeClaimed);
            b.writeLong(v.premClaimed);
            b.writeVarInt(v.pity);
            b.writeVarInt(v.owned.size());
            for (String s : v.owned) b.writeString(s);
            b.writeString(v.lastRoll);
            b.writeVarInt(v.packSize);
            b.writeVarInt(v.packMax);
        }, b -> {
            long cr = b.readVarLong();
            int keys = b.readVarInt(), xp = b.readVarInt();
            boolean prem = b.readBoolean();
            long fc = b.readLong(), pc = b.readLong();
            int pity = b.readVarInt(), n = b.readVarInt();
            List<String> owned = new ArrayList<>();
            for (int i = 0; i < n; i++) owned.add(b.readString());
            return new WalletOf(cr, keys, xp, prem, fc, pc, pity, owned, b.readString(), b.readVarInt(), b.readVarInt());
        });

        @Override
        public Id<? extends CustomPayload> getId() {
            return ID;
        }
    }

    /**
     * Something done in the shop. kind 0 buy an offer (target its id), 1 move credits to another game
     * (target its exchange name), 2 buy the premium pass, 3 claim a pass tier (amount the tier, target
     * "free" or "premium"), 4 open a crate (target "key" or "credits"), 5 buy a cosmetic (target its id).
     */
    public record ShopAct(int kind, String target, int amount) implements CustomPayload {
        public static final Id<ShopAct> ID = new Id<>(Identifier.of(KataMod.ID, "shop_act"));
        public static final PacketCodec<RegistryByteBuf, ShopAct> CODEC = PacketCodec.of((v, b) -> {
            b.writeVarInt(v.kind);
            b.writeString(v.target);
            b.writeVarInt(v.amount);
        }, b -> new ShopAct(b.readVarInt(), b.readString(), b.readVarInt()));

        @Override
        public Id<? extends CustomPayload> getId() {
            return ID;
        }
    }

    // ---- profiles ----

    /** A player's Kata profile: credits, crate keys, the season pass, the cosmetics they own, crate pity. */
    static final class Profile {
        long credits;
        int keys, xp, pity, honor;
        boolean premium;
        long freeClaimed, premClaimed;
        List<String> owned = new ArrayList<>();
        String lastRoll = "";
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Map<UUID, Profile> PROFILES = new HashMap<>();
    private static final Random RNG = new Random();
    private static Path file;
    private static MinecraftServer server;

    static Profile of(UUID id) {
        return PROFILES.computeIfAbsent(id, k -> new Profile());
    }

    static void register() {
        PayloadTypeRegistry.playS2C().register(WalletOf.ID, WalletOf.CODEC);
        PayloadTypeRegistry.playC2S().register(ShopAct.ID, ShopAct.CODEC);
        ServerLifecycleEvents.SERVER_STARTED.register(s -> {
            server = s;
            file = s.getSavePath(WorldSavePath.ROOT).resolve("kata").resolve("profiles.json");
            load();
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> save());
        ServerPlayConnectionEvents.JOIN.register((h, sender, s) -> {
            collect(h.getPlayer());
            send(h.getPlayer());
        });
        ServerPlayNetworking.registerGlobalReceiver(ShopAct.ID, (payload, ctx) -> {
            ServerPlayerEntity p = ctx.player();
            switch (payload.kind()) {
                case 0 -> buy(p, payload.target());
                case 1 -> transfer(p, payload.target(), payload.amount());
                case 2 -> premium(p);
                case 3 -> claim(p, payload.amount(), "premium".equals(payload.target()));
                case 4 -> crate(p, "key".equals(payload.target()));
                case 5 -> buyCosmetic(p, payload.target());
                default -> { }
            }
        });
        CommandRegistrationCallback.EVENT.register((d, reg, env) -> d.register(CommandManager.literal("credits")
            .executes(c -> {
                ServerPlayerEntity p = c.getSource().getPlayerOrThrow();
                c.getSource().sendFeedback(() -> Text.literal(balance(p.getUuid()) + " credits"), false);
                return 1;
            })
            .then(CommandManager.literal("give").requires(s -> s.hasPermissionLevel(2))
                .then(CommandManager.argument("player", EntityArgumentType.player())
                    .then(CommandManager.argument("amount", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1)).executes(c -> {
                        ServerPlayerEntity p = EntityArgumentType.getPlayer(c, "player");
                        int n = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "amount");
                        add(p, n);
                        c.getSource().sendFeedback(() -> Text.literal("Gave " + p.getName().getString() + " " + n + " credits"), true);
                        return 1;
                    }))))));
    }

    public static long balance(UUID id) {
        return of(id).credits;
    }

    public static void add(ServerPlayerEntity p, long n) {
        of(p.getUuid()).credits += n;
        save();
        send(p);
    }

    /** Honour (courtesy shown: bows returned). A mark of character, no advantage. */
    public static void honor(ServerPlayerEntity p, int n) {
        of(p.getUuid()).honor += n;
        save();
    }

    public static int honorOf(java.util.UUID id) {
        return of(id).honor;
    }

    /** Season pass XP (bouts give it). */
    public static void xp(ServerPlayerEntity p, int n) {
        Profile f = of(p.getUuid());
        f.xp = Math.min(TIERS * TIER_XP, f.xp + n);
        save();
        send(p);
    }

    private static boolean take(ServerPlayerEntity p, long n) {
        Profile f = of(p.getUuid());
        if (n <= 0 || f.credits < n) return false;
        f.credits -= n;
        save();
        return true;
    }

    static void send(ServerPlayerEntity p) {
        Profile f = of(p.getUuid());
        if (ServerPlayNetworking.canSend(p, WalletOf.ID))
            ServerPlayNetworking.send(p, new WalletOf(f.credits, f.keys, f.xp, f.premium, f.freeClaimed, f.premClaimed, f.pity,
                new ArrayList<>(f.owned), f.lastRoll, Kit.packSize(p), Kit.PACK_MAX));
    }

    private static void no(ServerPlayerEntity p) {
        p.playSoundToPlayer(SoundEvents.BLOCK_NOTE_BLOCK_BASS.value(), SoundCategory.PLAYERS, 0.8f, 0.6f);
    }

    private static void yes(ServerPlayerEntity p, float pitch) {
        p.playSoundToPlayer(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, SoundCategory.PLAYERS, 0.8f, pitch);
    }

    private static void buy(ServerPlayerEntity p, String id) {
        Offer o = null;
        for (Offer x : OFFERS) if (x.id().equals(id)) o = x;
        if (o == null) return;
        if (o.id().equals("pack9") && Kit.packSize(p) >= Kit.PACK_MAX) return;
        if (!take(p, o.price())) {
            no(p);
            return;
        }
        if (o.id().equals("pack9")) Kit.expand(p, 9);
        yes(p, 1.2f);
        send(p);
    }

    private static void buyCosmetic(ServerPlayerEntity p, String id) {
        Cosmetic c = cosmetic(id);
        Profile f = of(p.getUuid());
        if (c == null || c.price() <= 0 || f.owned.contains(id)) return;
        if (!take(p, c.price())) {
            no(p);
            return;
        }
        f.owned.add(id);
        save();
        yes(p, 1.3f);
        send(p);
    }

    private static void premium(ServerPlayerEntity p) {
        Profile f = of(p.getUuid());
        if (f.premium) return;
        if (!take(p, PREMIUM_PRICE)) {
            no(p);
            return;
        }
        f.premium = true;
        save();
        yes(p, 1.4f);
        send(p);
    }

    private static void claim(ServerPlayerEntity p, int tier, boolean prem) {
        Profile f = of(p.getUuid());
        if (tier < 1 || tier > TIERS || f.xp < tier * TIER_XP || (prem && !f.premium)) return;
        long bit = 1L << tier;
        if (((prem ? f.premClaimed : f.freeClaimed) & bit) != 0) return;
        if (prem) f.premClaimed |= bit;
        else f.freeClaimed |= bit;
        give(p, f, reward(tier, prem));
        save();
        yes(p, 1.5f);
        send(p);
    }

    /** Hand over a reward: "credits:N", "key", "pack", or "cosmetic:id" (a duplicate turns into credits). */
    private static String give(ServerPlayerEntity p, Profile f, String r) {
        if (r.startsWith("credits:")) {
            f.credits += Integer.parseInt(r.substring(8));
            return r.substring(8) + " credits";
        }
        if (r.equals("key")) {
            f.keys++;
            return "A crate key";
        }
        if (r.equals("pack")) {
            if (!Kit.expand(p, 9)) {
                f.credits += 150;
                return "150 credits (your pack is full size)";
            }
            return "Pack room +9";
        }
        if (r.startsWith("cosmetic:")) {
            Cosmetic c = cosmetic(r.substring(9));
            if (c == null) return "";
            if (f.owned.contains(c.id())) {
                int back = 40 * (c.rarity() + 1) * (c.rarity() + 1);
                f.credits += back;
                return c.name() + " (owned: " + back + " credits)";
            }
            f.owned.add(c.id());
            return c.name();
        }
        return "";
    }

    /** A crate roll: weighted, and a legendary guaranteed by the PITY-th roll without one. */
    private static void crate(ServerPlayerEntity p, boolean key) {
        Profile f = of(p.getUuid());
        if (key) {
            if (f.keys <= 0) {
                no(p);
                return;
            }
            f.keys--;
        } else if (!take(p, CRATE_PRICE)) {
            no(p);
            return;
        }
        String pick;
        f.pity++;
        if (f.pity >= PITY) pick = "rarity:3";
        else {
            int total = 0;
            for (String[] e : CRATE) total += Integer.parseInt(e[1]);
            int r = RNG.nextInt(total);
            pick = CRATE[0][0];
            for (String[] e : CRATE) {
                r -= Integer.parseInt(e[1]);
                if (r < 0) {
                    pick = e[0];
                    break;
                }
            }
        }
        if (pick.startsWith("rarity:")) {
            int rar = Integer.parseInt(pick.substring(7));
            if (rar == 3) f.pity = 0;
            List<Cosmetic> pool = new ArrayList<>();
            for (Cosmetic c : COSMETICS) if (c.rarity() == rar) pool.add(c);
            pick = pool.isEmpty() ? "credits:100" : "cosmetic:" + pool.get(RNG.nextInt(pool.size())).id();
        }
        f.lastRoll = give(p, f, pick);
        save();
        yes(p, pick.startsWith("cosmetic:") ? 1.8f : 1.1f);
        send(p);
    }

    // ---- the exchange between games ----

    private record Entry(String from, String to, long amount, long at) { }

    private static Path exchange(UUID id) {
        return server.getRunDirectory().resolve("kizuna-exchange").resolve(id + ".json");
    }

    private static List<Entry> read(UUID id) {
        try {
            Path f = exchange(id);
            if (!Files.exists(f)) return new ArrayList<>();
            List<Entry> l = GSON.fromJson(Files.readString(f), new TypeToken<List<Entry>>() { }.getType());
            return l == null ? new ArrayList<>() : new ArrayList<>(l);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private static void write(UUID id, List<Entry> l) {
        try {
            Path f = exchange(id);
            Files.createDirectories(f.getParent());
            Files.writeString(f, GSON.toJson(l));
        } catch (Exception ignored) {
        }
    }

    private static void transfer(ServerPlayerEntity p, String to, int amount) {
        boolean known = false;
        for (String[] g : GAMES) known |= g[0].equals(to);
        if (!known || amount <= 0 || !take(p, amount)) return;
        List<Entry> l = read(p.getUuid());
        l.add(new Entry(GAME, to, amount, System.currentTimeMillis()));
        write(p.getUuid(), l);
        yes(p, 0.9f);
        send(p);
    }

    /** Credits other games sent here: collected on joining. */
    private static void collect(ServerPlayerEntity p) {
        if (server == null) return;
        List<Entry> l = read(p.getUuid()), keep = new ArrayList<>();
        long got = 0;
        for (Entry e : l) {
            if (GAME.equals(e.to())) got += e.amount();
            else keep.add(e);
        }
        if (got <= 0) return;
        write(p.getUuid(), keep);
        of(p.getUuid()).credits += got;
        save();
    }

    // ---- saving ----

    private static void load() {
        PROFILES.clear();
        try {
            if (file == null) return;
            if (Files.exists(file)) {
                Map<String, Profile> m = GSON.fromJson(Files.readString(file), new TypeToken<Map<String, Profile>>() { }.getType());
                if (m != null) for (var en : m.entrySet()) PROFILES.put(UUID.fromString(en.getKey()), en.getValue());
            }
            // The earlier wallet (credits only), carried over once.
            Path old = file.resolveSibling("wallet.json");
            if (Files.exists(old)) {
                Map<String, Long> m = GSON.fromJson(Files.readString(old), new TypeToken<Map<String, Long>>() { }.getType());
                if (m != null) for (var en : m.entrySet()) of(UUID.fromString(en.getKey())).credits += en.getValue();
                Files.move(old, old.resolveSibling("wallet.json.migrated"));
                save();
            }
        } catch (Exception ignored) {
        }
        for (Profile f : PROFILES.values()) if (f.owned == null) f.owned = new ArrayList<>();
    }

    private static void save() {
        if (file == null) return;
        try {
            Map<String, Profile> m = new HashMap<>();
            for (var en : PROFILES.entrySet()) m.put(en.getKey().toString(), en.getValue());
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(m));
        } catch (Exception ignored) {
        }
    }
}
