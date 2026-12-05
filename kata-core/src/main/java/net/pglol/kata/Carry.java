package net.pglol.kata;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;
import net.minecraft.util.WorldSavePath;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Carrying players over to a new world (a fresh map after the old one was lost, wrecked or replaced):
 * everything that belongs to the players (their characters, inventories and gear, ranks and ratings,
 * leaderboards and seasons, regiments, mail, cosmetics, homes, stats, advancements) packed into one file
 * and unpacked into the new world, so everyone picks up where they were.
 *
 *  - /carry export          the players' data, into carry/ beside the world folder
 *  - /carry export all      that, and what's tied to places in this world (stalls, campfires, benches,
 *                           swing sites, arenas built): only for moving to a copy of the same map
 *  - /carry list            what's in carry/
 *  - /carry import <file>   brings that file in the next time the server starts (restart it)
 *  - /carry cancel          not after all
 * Every time the server stops, the players' data is also packed on its own (carry/latest-<world>.zip),
 * so there is always a recent one outside the world folder. A file dropped into a world folder as
 * carry_import.zip is brought in at the next start too. Whatever an import replaces is packed first
 * (carry/replaced-...zip), so it can be undone.
 */
public final class Carry {
    private Carry() {}

    public enum Kind { PLAYER, PLACE }

    private static final Map<String, Kind> PATHS = new LinkedHashMap<>();
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static boolean started;
    /** The game rules (no mob spawning and so on) travel too: a new world starts with the defaults otherwise. */
    private static final String RULES = "carry_gamerules.txt";
    private static boolean packsCame;

    /** Something to carry: a file or a folder, relative to the world folder. */
    public static void add(String path, Kind kind) {
        PATHS.put(path, kind);
    }

    static {
        // Minecraft's own, about the players: inventories and positions (and every mod's data kept on
        // the player), statistics, advancements, scoreboards.
        add("playerdata", Kind.PLAYER);
        add("stats", Kind.PLAYER);
        add("advancements", Kind.PLAYER);
        add("data/scoreboard.dat", Kind.PLAYER);
        // The world's own setup: its data packs (and its game rules, written beside them; see RULES).
        add("datapacks", Kind.PLAYER);
        // Kata: the players' (characters, ranks and ratings, seasons, regiments, mail, homes...)
        add("kata/profiles.json", Kind.PLAYER);
        add("kata_skills", Kind.PLAYER);
        add("kata_core/injuries.txt", Kind.PLAYER);
        // ...and what's tied to places in this world
        add("kata_core/town.txt", Kind.PLACE);
        add("kata_core/town_touched.bin", Kind.PLACE);
        add("kata_arenas.json", Kind.PLACE);
        add("kata_walls.txt", Kind.PLACE);
        // Paradis: the players' (characters, ranks and ratings, seasons, regiments, mail, homes...)
        add("aot_rpg/players", Kind.PLAYER);
        add("aot_rpg/satchels", Kind.PLAYER);
        add("aot_rpg/lockers", Kind.PLAYER);
        add("aot_rpg/inbox", Kind.PLAYER);
        add("aot_rpg/reports", Kind.PLAYER);
        add("aot_rpg/cosmetics.json", Kind.PLAYER);
        add("aot_rpg/regiments.json", Kind.PLAYER);
        add("aot_rpg/factions.json", Kind.PLAYER);
        add("aot_rpg/board.json", Kind.PLAYER);
        add("aot_rpg/season.json", Kind.PLAYER);
        add("aot_rpg/ranked_season.json", Kind.PLAYER);
        add("aot_rpg/exchange.json", Kind.PLAYER);
        add("aot_rpg/event.json", Kind.PLAYER);
        add("aot_rpg/access.json", Kind.PLAYER);
        add("aot_rpg/extraction_allow.json", Kind.PLAYER);
        add("aot_rpg/modes.json", Kind.PLAYER);
        add("aot_rpg/homes.json", Kind.PLAYER);
        add("aot_rpg/furniture.json", Kind.PLAYER);
        add("dimensions/aot_rpg/homes", Kind.PLAYER);
        // ...and what's tied to places in this world
        add("aot-rpg.json", Kind.PLACE);
        add("aot_rpg/stalls.json", Kind.PLACE);
        add("aot_rpg/campfires.json", Kind.PLACE);
        add("aot_rpg/benches.dat", Kind.PLACE);
        add("aot_rpg/swing_sites", Kind.PLACE);
        add("aot_rpg/swing_metrics.json", Kind.PLACE);
        add("aot_rpg/caves_enlarged.txt", Kind.PLACE);
        add("aot_rpg/troop_grip2.dat", Kind.PLACE);
        add("aot_rpg/arenas.json", Kind.PLACE);
        add("aot_rpg/extraction.json", Kind.PLACE);
        add("aot_rpg/aot-items.txt", Kind.PLACE);
    }

    public static void init() {
        if (started) return;
        started = true;
        // (Before any mod reads its data: the world folder is there, nothing's been loaded from it yet.)
        ServerLifecycleEvents.SERVER_STARTING.register(Carry::arrive);
        ServerLifecycleEvents.SERVER_STARTED.register(Carry::settle);
        ServerLifecycleEvents.SERVER_STOPPED.register(s -> {
            try {
                Path z = export(s, false, "latest-" + safe(world(s).getFileName().toString()) + ".zip");
                log("packed the players' data on the way down: " + z);
            } catch (Exception e) {
                log("couldn't pack the players' data on the way down: " + e);
            }
        });
        CommandRegistrationCallback.EVENT.register((d, reg, env) -> d.register(CommandManager.literal("carry")
            .requires(src -> src.hasPermissionLevel(4))
            .then(CommandManager.literal("export")
                .executes(c -> exportCmd(c.getSource(), false))
                .then(CommandManager.literal("all").executes(c -> exportCmd(c.getSource(), true))))
            .then(CommandManager.literal("list").executes(c -> list(c.getSource())))
            .then(CommandManager.literal("cancel").executes(c -> cancel(c.getSource())))
            .then(CommandManager.literal("import")
                .then(CommandManager.argument("file", StringArgumentType.greedyString())
                    .suggests((c, b) -> {
                        for (String n : files(c.getSource().getServer())) b.suggest(n);
                        return b.buildFuture();
                    })
                    .executes(c -> stage(c.getSource(), StringArgumentType.getString(c, "file")))))));
    }

    private static void log(String s) {
        System.out.println("[carry] " + s);
    }

    private static String safe(String s) {
        return s.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    static Path world(MinecraftServer s) {
        return s.getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
    }

    static Path dir(MinecraftServer s) {
        return world(s).getParent().resolve("carry");
    }

    private static List<String> files(MinecraftServer s) {
        List<String> l = new ArrayList<>();
        try (Stream<Path> st = Files.list(dir(s))) {
            st.filter(f -> f.getFileName().toString().endsWith(".zip")).sorted().forEach(f -> l.add(f.getFileName().toString()));
        } catch (IOException ignored) { }
        return l;
    }

    // ---- packing ----

    private static int exportCmd(ServerCommandSource src, boolean places) {
        MinecraftServer s = src.getServer();
        // Everything written out first: the players as they are now, the worlds.
        s.getPlayerManager().saveAllPlayerData();
        s.saveAll(true, true, true);
        String name = (places ? "all-" : "players-") + safe(world(s).getFileName().toString()) + "-" + LocalDateTime.now().format(STAMP) + ".zip";
        try {
            Path z = export(s, places, name);
            src.sendFeedback(() -> Text.literal("Packed into " + z.getFileName() + " (in " + z.getParent() + "). Copy it beside the new world and run /carry import "
                + z.getFileName() + " there, or drop it into the new world's folder as carry_import.zip. Best done with nobody online."), true);
            return 1;
        } catch (Exception e) {
            src.sendError(Text.literal("Couldn't pack it: " + e.getMessage()));
            return 0;
        }
    }

    /** Packs what's to be carried into carry/name; returns the file. */
    static Path export(MinecraftServer s, boolean places, String name) throws IOException {
        Path w = world(s), out = dir(s);
        Files.createDirectories(out);
        Path zip = out.resolve(name), part = out.resolve(name + ".part");
        int n = 0;
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(part))) {
            StringBuilder m = new StringBuilder();
            m.append("{\"from\":\"").append(w.getFileName()).append("\",\"when\":\"").append(LocalDateTime.now()).append("\",\"places\":").append(places).append(",\"paths\":[");
            boolean first = true;
            for (Map.Entry<String, Kind> e : PATHS.entrySet()) {
                if (e.getValue() == Kind.PLACE && !places) continue;
                Path p = w.resolve(e.getKey());
                if (!Files.exists(p)) continue;
                m.append(first ? "" : ",").append('"').append(e.getKey()).append('"');
                first = false;
                List<Path> list = new ArrayList<>();
                if (Files.isDirectory(p)) {
                    try (Stream<Path> st = Files.walk(p)) {
                        st.filter(Files::isRegularFile).forEach(list::add);
                    }
                } else list.add(p);
                for (Path f : list) {
                    String rel = w.relativize(f).toString().replace('\\', '/');
                    if (rel.endsWith("session.lock")) continue;
                    z.putNextEntry(new ZipEntry(rel));
                    try (InputStream in = Files.newInputStream(f)) {
                        in.transferTo(z);
                    } catch (IOException busy) {
                        log("skipped " + rel + " (" + busy.getMessage() + ")");
                    }
                    z.closeEntry();
                    n++;
                }
            }
            // The game rules, as they are now.
            StringBuilder r = new StringBuilder();
            net.minecraft.world.GameRules rules = s.getGameRules();
            rules.accept(new net.minecraft.world.GameRules.Visitor() {
                @Override
                public <T extends net.minecraft.world.GameRules.Rule<T>> void visit(net.minecraft.world.GameRules.Key<T> key, net.minecraft.world.GameRules.Type<T> type) {
                    r.append(key.getName()).append(' ').append(rules.get(key).serialize()).append('\n');
                }
            });
            z.putNextEntry(new ZipEntry(RULES));
            z.write(r.toString().getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
            m.append("],\"files\":").append(n).append('}');
            z.putNextEntry(new ZipEntry("carry.json"));
            z.write(m.toString().getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
        Files.move(part, zip, StandardCopyOption.REPLACE_EXISTING);
        return zip;
    }

    private static int list(ServerCommandSource src) {
        List<String> l = files(src.getServer());
        if (l.isEmpty()) src.sendFeedback(() -> Text.literal("Nothing in " + dir(src.getServer()) + " yet: /carry export makes one."), false);
        else for (String n : l) src.sendFeedback(() -> Text.literal(n), false);
        return l.size();
    }

    // ---- bringing it in ----

    private static int stage(ServerCommandSource src, String file) {
        MinecraftServer s = src.getServer();
        Path f = dir(s).resolve(file).normalize();
        if (!f.startsWith(dir(s)) || !Files.isRegularFile(f)) {
            src.sendError(Text.literal("No such file in " + dir(s) + " (see /carry list)."));
            return 0;
        }
        try {
            Files.copy(f, world(s).resolve("carry_import.zip"), StandardCopyOption.REPLACE_EXISTING);
            src.sendFeedback(() -> Text.literal(file + " will be brought in when the server next starts: restart it now (with nobody online). "
                + "What it replaces is kept in carry/replaced-....zip. /carry cancel if not."), true);
            return 1;
        } catch (IOException e) {
            src.sendError(Text.literal("Couldn't stage it: " + e.getMessage()));
            return 0;
        }
    }

    private static int cancel(ServerCommandSource src) {
        try {
            boolean had = Files.deleteIfExists(world(src.getServer()).resolve("carry_import.zip"));
            src.sendFeedback(() -> Text.literal(had ? "Nothing will be brought in." : "Nothing was waiting."), false);
        } catch (IOException e) {
            src.sendError(Text.literal(e.getMessage()));
        }
        return 1;
    }

    /** At start: a carry_import.zip in the world folder is unpacked into it (what it replaces packed first). */
    private static void arrive(MinecraftServer s) {
        Path w = world(s), in = w.resolve("carry_import.zip");
        if (!Files.isRegularFile(in)) return;
        String stamp = LocalDateTime.now().format(STAMP);
        int n = 0;
        try {
            Files.createDirectories(dir(s));
            // What would be replaced, packed first (so it can be undone).
            try (ZipInputStream z = new ZipInputStream(Files.newInputStream(in));
                 ZipOutputStream keep = new ZipOutputStream(Files.newOutputStream(dir(s).resolve("replaced-" + safe(w.getFileName().toString()) + "-" + stamp + ".zip")))) {
                for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                    Path t = target(w, e);
                    if (t == null || !Files.isRegularFile(t)) continue;
                    keep.putNextEntry(new ZipEntry(w.relativize(t).toString().replace('\\', '/')));
                    Files.copy(t, keep);
                    keep.closeEntry();
                }
            }
            try (ZipInputStream z = new ZipInputStream(Files.newInputStream(in))) {
                for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                    Path t = target(w, e);
                    if (t == null) continue;
                    if (e.getName().startsWith("datapacks/")) packsCame = true;
                    Files.createDirectories(t.getParent());
                    try (OutputStream o = Files.newOutputStream(t)) {
                        z.transferTo(o);
                    }
                    n++;
                }
            }
            Files.move(in, w.resolve("carry_imported-" + stamp + ".zip"), StandardCopyOption.REPLACE_EXISTING);
            log("brought in " + n + " files from carry_import.zip");
        } catch (Exception e) {
            log("couldn't bring in carry_import.zip (nothing was changed after the error): " + e);
        }
    }

    /** Once up: brought-in data packs switched on (they're read before the start), then the game rules set. */
    private static void settle(MinecraftServer s) {
        Path f = world(s).resolve(RULES);
        var src = s.getCommandSource().withSilent();
        if (packsCame) {
            packsCame = false;
            s.getCommandManager().executeWithPrefix(src, "reload");
        }
        if (!Files.isRegularFile(f)) return;
        int n = 0;
        try {
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                String[] kv = line.trim().split(" ");
                if (kv.length != 2 || !kv[0].matches("[A-Za-z0-9_.:-]+") || !kv[1].matches("[A-Za-z0-9_.-]+")) continue;
                s.getCommandManager().executeWithPrefix(src, "gamerule " + kv[0] + " " + kv[1]);
                n++;
            }
            Files.move(f, world(s).resolve(RULES + ".done"), StandardCopyOption.REPLACE_EXISTING);
            log("set " + n + " game rules carried from the old world");
        } catch (Exception e) {
            log("couldn't set the carried game rules: " + e);
        }
    }

    /** Where an entry goes in the world folder; null for the manifest, folders, or anything that would land outside it. */
    private static Path target(Path w, ZipEntry e) {
        String name = e.getName();
        if (e.isDirectory() || name.equals("carry.json") || name.endsWith("session.lock")) return null;
        Path t = w.resolve(name).normalize();
        return t.startsWith(w) && !t.equals(w) ? t : null;
    }
}
