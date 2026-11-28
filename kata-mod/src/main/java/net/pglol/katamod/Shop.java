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
import java.util.UUID;

/**
 * Kata's credits and its shop (the Kata server's own: Kata Core has no money in it).
 *
 * Every Kizuna game keeps its own currency, never shared; but a player can move some of it from one game
 * to another to save up or spend across them. A move is written to the network's exchange
 * (kizuna-exchange/ beside the server, one file per player): this game takes the credits out and writes
 * an entry addressed to the other game, and on joining it collects any entries addressed to "kata". Other
 * games do the same with their own currencies; 1 to 1 for now.
 *
 * Credits come from tournament bouts for now (a win more than a loss); operators can give them. The shop
 * sells more pack room (storage) to start with; the battle pass and the rest come with the overhaul.
 */
public final class Shop {
    private Shop() {}

    public static final String GAME = "kata";
    /** Other Kizuna games credits can be moved to (their exchange names and what they're called). */
    public static final String[][] GAMES = {{"aot_rpg", "AoT RPG"}};

    public record Offer(String id, String name, String about, int price) { }

    public static final List<Offer> OFFERS = List.of(
        new Offer("pack9", "Pack room +9", "Nine more storage slots in your pack", 300)
    );

    // ---- payloads ----

    /** Your balance, and which offers you can still buy (the pack stops growing at its most). */
    public record WalletOf(long credits, int packSize, int packMax) implements CustomPayload {
        public static final Id<WalletOf> ID = new Id<>(Identifier.of(KataMod.ID, "wallet_of"));
        public static final PacketCodec<RegistryByteBuf, WalletOf> CODEC = PacketCodec.of((v, b) -> {
            b.writeVarLong(v.credits);
            b.writeVarInt(v.packSize);
            b.writeVarInt(v.packMax);
        }, b -> new WalletOf(b.readVarLong(), b.readVarInt(), b.readVarInt()));

        @Override
        public Id<? extends CustomPayload> getId() {
            return ID;
        }
    }

    /** Buy an offer (kind 0), or move credits to another game (kind 1: target is its exchange name). */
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

    // ---- the wallet ----

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Map<UUID, Long> WALLET = new HashMap<>();
    private static Path file;
    private static MinecraftServer server;

    static void register() {
        PayloadTypeRegistry.playS2C().register(WalletOf.ID, WalletOf.CODEC);
        PayloadTypeRegistry.playC2S().register(ShopAct.ID, ShopAct.CODEC);
        ServerLifecycleEvents.SERVER_STARTED.register(s -> {
            server = s;
            file = s.getSavePath(WorldSavePath.ROOT).resolve("kata").resolve("wallet.json");
            load();
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> save());
        ServerPlayConnectionEvents.JOIN.register((h, sender, s) -> {
            collect(h.getPlayer());
            send(h.getPlayer());
        });
        ServerPlayNetworking.registerGlobalReceiver(ShopAct.ID, (payload, ctx) -> {
            ServerPlayerEntity p = ctx.player();
            if (payload.kind() == 0) buy(p, payload.target());
            else if (payload.kind() == 1) transfer(p, payload.target(), payload.amount());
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
        return WALLET.getOrDefault(id, 0L);
    }

    public static void add(ServerPlayerEntity p, long n) {
        WALLET.merge(p.getUuid(), n, Long::sum);
        save();
        send(p);
    }

    private static boolean take(ServerPlayerEntity p, long n) {
        long have = balance(p.getUuid());
        if (n <= 0 || have < n) return false;
        WALLET.put(p.getUuid(), have - n);
        save();
        return true;
    }

    static void send(ServerPlayerEntity p) {
        if (ServerPlayNetworking.canSend(p, WalletOf.ID))
            ServerPlayNetworking.send(p, new WalletOf(balance(p.getUuid()), Kit.packSize(p), Kit.PACK_MAX));
    }

    private static void buy(ServerPlayerEntity p, String id) {
        Offer o = null;
        for (Offer x : OFFERS) if (x.id().equals(id)) o = x;
        if (o == null) return;
        if (o.id().equals("pack9") && Kit.packSize(p) >= Kit.PACK_MAX) return;
        if (!take(p, o.price())) {
            p.playSoundToPlayer(SoundEvents.BLOCK_NOTE_BLOCK_BASS.value(), SoundCategory.PLAYERS, 0.8f, 0.6f);
            return;
        }
        if (o.id().equals("pack9")) Kit.expand(p, 9);
        p.playSoundToPlayer(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, SoundCategory.PLAYERS, 0.8f, 1.2f);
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
        p.playSoundToPlayer(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, SoundCategory.PLAYERS, 0.8f, 0.9f);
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
        WALLET.merge(p.getUuid(), got, Long::sum);
        save();
    }

    // ---- saving ----

    private static void load() {
        WALLET.clear();
        try {
            if (file == null || !Files.exists(file)) return;
            Map<String, Long> m = GSON.fromJson(Files.readString(file), new TypeToken<Map<String, Long>>() { }.getType());
            if (m != null) for (var en : m.entrySet()) WALLET.put(UUID.fromString(en.getKey()), en.getValue());
        } catch (Exception ignored) {
        }
    }

    private static void save() {
        if (file == null) return;
        try {
            Map<String, Long> m = new HashMap<>();
            for (var en : WALLET.entrySet()) m.put(en.getKey().toString(), en.getValue());
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(m));
        } catch (Exception ignored) {
        }
    }
}
