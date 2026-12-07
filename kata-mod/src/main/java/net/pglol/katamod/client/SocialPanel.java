package net.pglol.katamod.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.util.math.MathHelper;
import net.pglol.kata.client.MeditationScreen;
import net.pglol.kata.client.Ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Friends and party, beside the System tab's buttons: the launcher's (it keeps the line to the party
 * service and mirrors everything into config/kizuna/party.json; what's done here goes back to it through
 * config/kizuna/party-actions.jsonl). Friends are added here only, from the people on this server.
 *  - Party: who's in it (the leader marked, where each is), invites to it; leave, or as leader hand over
 *    the lead or remove someone.
 *  - Friends: who's online and where; invite to the party; remove.
 *  - Who added you: add them back.
 *  - On this server: add as a friend.
 */
public final class SocialPanel implements MeditationScreen.Tab {
    private static final int INK = 0x0F1012, PAPER = 0xF2ECE0, DIM = 0x8E887C, GOLD = 0xE0A64A, VERMILION = 0xD9472B, GREEN = 0x7FBF6A;

    record Person(String name, boolean online, boolean pending, String state, String game, boolean leader, boolean you) { }

    private static final Path DIR = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("kizuna");
    private static long readAt, fileTime = -1;
    private static boolean linked, connected;
    private static String you = "";
    private static final List<Person> party = new ArrayList<>(), friends = new ArrayList<>();
    private static final List<String> requests = new ArrayList<>(), invited = new ArrayList<>(), invites = new ArrayList<>();
    /** Just asked for (shown until the launcher's word comes back). */
    private static final java.util.Map<String, Long> SENT = new java.util.HashMap<>();

    @Override
    public String seal() {
        return "";
    }

    @Override
    public String name() {
        return "SOCIAL";
    }

    // ---- the launcher's mirror ----

    private static void read() {
        long now = System.currentTimeMillis();
        if (now - readAt < 500) return;
        readAt = now;
        Path f = DIR.resolve("party.json");
        try {
            if (!Files.exists(f)) {
                linked = false;
                return;
            }
            long t = Files.getLastModifiedTime(f).toMillis();
            if (t == fileTime) return;
            fileTime = t;
            JsonObject j = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
            linked = true;
            connected = !j.has("connected") || j.get("connected").getAsBoolean();
            you = str(j, "you");
            party.clear();
            for (JsonElement e : arr(j, "members")) party.add(person(e.getAsJsonObject()));
            friends.clear();
            for (JsonElement e : arr(j, "friends")) friends.add(person(e.getAsJsonObject()));
            requests.clear();
            for (JsonElement e : arr(j, "requests")) requests.add(e.getAsString());
            invited.clear();
            for (JsonElement e : arr(j, "invited")) invited.add(e.getAsString());
            invites.clear();
            for (JsonElement e : arr(j, "invites")) invites.add(str(e.getAsJsonObject(), "from"));
            SENT.clear();
        } catch (Exception ignored) {
        }
    }

    private static Person person(JsonObject o) {
        return new Person(str(o, "name"), bool(o, "online"), bool(o, "pending"), str(o, "state"), str(o, "game"), bool(o, "leader"), bool(o, "you"));
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
    }

    private static boolean bool(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() && o.get(k).getAsBoolean();
    }

    private static JsonArray arr(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonArray() ? o.getAsJsonArray(k) : new JsonArray();
    }

    /** For the player list: in your party, a friend (as the launcher last said). */
    public static boolean inParty(String name) {
        read();
        return party.stream().anyMatch(p -> p.name.equalsIgnoreCase(name));
    }

    public static boolean isFriend(String name) {
        read();
        return friends.stream().anyMatch(f -> f.name.equalsIgnoreCase(name) && !f.pending);
    }

        /** Hand an action to the launcher (it picks them up every second). */
    static void act(String t, String key, String name) {
        if (!linked || !connected) {
            notice = !linked ? "Start Kata from the launcher" : "The launcher can't reach friends";
            noticeSub = "for friends and parties";
            noticeAt = System.nanoTime();
        } else if (t.equals("add") && name != null) {
            notice = "Request sent to " + name;
            noticeSub = "they'll be asked in game";
            noticeAt = System.nanoTime();
        }
        try {
            Files.createDirectories(DIR);
            JsonObject o = new JsonObject();
            o.addProperty("t", t);
            if (name != null) o.addProperty(key, name);
            Files.writeString(DIR.resolve("party-actions.jsonl"), o + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            if (name != null) SENT.put(t + ":" + name.toLowerCase(), System.currentTimeMillis());
        } catch (Exception ignored) {
        }
    }

    private static boolean sent(String t, String name) {
        Long at = SENT.get(t + ":" + name.toLowerCase());
        return at != null && System.currentTimeMillis() - at < 8000;
    }

    // ---- drawing ----

    private MeditationScreen s;
    private float dt;

    @Override
    public void draw(MeditationScreen s, DrawContext c, int x, int y, int w, int h, float a, float dt) {
        this.s = s;
        this.dt = dt;
        read();
        MinecraftClient mc = MinecraftClient.getInstance();
        int yy = y;
        // ---- the party ----
        s.title(c, x, yy, "PARTY", "", a);
        yy += 16;
        boolean inParty = !party.isEmpty();
        boolean lead = inParty && party.stream().anyMatch(p -> p.you && p.leader);
        if (!linked) {
            s.text(c, "Start Kata from the launcher", x, yy, 0.7f, DIM, a);
            s.text(c, "to see your friends and party.", x, yy + 9, 0.7f, DIM, a);
            yy += 24;
        } else if (!connected) {
            s.text(c, "The launcher can't reach friends just now.", x, yy, 0.7f, DIM, a);
            yy += 14;
        }
        for (String from : invites) {
            yy = row(c, x, yy, w, a, from, "invites you", GOLD, new String[] {"JOIN", "NO"}, new Runnable[] {() -> act("accept", "from", from), () -> act("decline", "from", from)});
        }
        if (inParty) {
            for (Person p : party) {
                String where = p.you ? "you" : place(p);
                List<String> labels = new ArrayList<>();
                List<Runnable> runs = new ArrayList<>();
                if (lead && !p.you) {
                    labels.add("LEAD");
                    runs.add(() -> act("promote", "name", p.name));
                    labels.add("REMOVE");
                    runs.add(() -> act("kick", "name", p.name));
                }
                yy = row(c, x, yy, w, a, (p.leader ? "★ " : "") + p.name, where, p.online ? (p.state.equals("playing") ? GREEN : GOLD) : DIM,
                    labels.toArray(new String[0]), runs.toArray(new Runnable[0]));
            }
            for (String n : invited) yy = row(c, x, yy, w, a, n, "invited", DIM, new String[0], new Runnable[0]);
            yy = small(c, x, yy + 2, "LEAVE PARTY", () -> act("leave", null, null), a) + 6;
        } else if (linked && invites.isEmpty()) {
            s.text(c, "Not in a party. Invite a friend below.", x, yy, 0.7f, DIM, a);
            yy += 14;
        }
        yy += 8;
        // ---- friends ----
        long on = friends.stream().filter(f -> f.online).count();
        s.title(c, x, yy, "FRIENDS  " + on + "/" + friends.size(), "", a);
        yy += 16;
        int bottom = y + h - 10;
        List<Person> sorted = new ArrayList<>(friends);
        sorted.sort((p, q) -> Boolean.compare(q.online, p.online));
        for (Person f : sorted) {
            if (yy > bottom - 60) break;
            boolean inMine = party.stream().anyMatch(p -> p.name.equalsIgnoreCase(f.name));
            List<String> labels = new ArrayList<>();
            List<Runnable> runs = new ArrayList<>();
            if (f.online && !f.pending && !inMine && party.size() < 5) {
                labels.add(sent("invite", f.name) ? "SENT" : "INVITE");
                runs.add(() -> act("invite", "name", f.name));
            }
            labels.add("✕");
            runs.add(() -> act("remove", "name", f.name));
            yy = row(c, x, yy, w, a, f.name, f.pending ? "hasn't added you yet" : place(f), f.pending ? DIM : f.online ? (f.state.equals("playing") ? GREEN : GOLD) : DIM,
                labels.toArray(new String[0]), runs.toArray(new Runnable[0]));
        }
        if (friends.isEmpty()) {
            s.text(c, "None yet: add people from this server below.", x, yy, 0.7f, DIM, a);
            yy += 14;
        }
        for (String n : requests) {
            if (yy > bottom - 40) break;
            yy = row(c, x, yy, w, a, n, "added you", GOLD, new String[] {sent("add", n) ? "ADDED" : "ADD BACK"}, new Runnable[] {() -> act("add", "name", n)});
        }
        yy += 8;
        // ---- near you (and anyone by name) ----
        if (mc.getNetworkHandler() != null && mc.player != null && yy < bottom - 24) {
            List<String> here = new ArrayList<>();
            for (var pl : mc.world.getPlayers()) {
                if (pl == mc.player || pl.getId() < 0 || pl.getUuid().equals(mc.player.getUuid()) || pl.squaredDistanceTo(mc.player) > 24 * 24) continue; // (never you, nor a body lying in the world)
                String n = pl.getGameProfile().getName();
                if (friends.stream().anyMatch(f -> f.name.equalsIgnoreCase(n)) || requests.stream().anyMatch(r -> r.equalsIgnoreCase(n))) continue;
                here.add(n);
            }
            s.title(c, x, yy, "NEAR YOU", "", a);
            yy = small(c, x + w - 90, yy - 2, "ADD BY NAME", () -> mc.setScreen(new AddFriendScreen(mc.currentScreen)), a) + 6;
            if (here.isEmpty()) {
                s.text(c, "Nobody close by.", x, yy, 0.7f, DIM, a);
                yy += 12;
            }
            for (String n : here) {
                if (yy > bottom - 16) break;
                yy = row(c, x, yy, w, a, n, "", DIM, new String[] {sent("add", n) ? "SENT" : "+ ADD"}, new Runnable[] {() -> act("add", "name", n)});
            }
        }
    }

    // ---- notices: a friend request or a party invite pops up wherever you are ----

    private static final java.util.Set<String> SEEN = new java.util.HashSet<>();
    private static boolean primed;
    private static String notice = "", noticeSub = "";
    private static long noticeAt;

    static void tick() {
        read();
        if (!linked) return;
        java.util.Set<String> now = new java.util.HashSet<>();
        for (String r : requests) now.add("r:" + r.toLowerCase());
        for (String i : invites) now.add("i:" + i.toLowerCase());
        for (String k : now) {
            if (SEEN.contains(k) && primed) continue;
            String who = k.substring(2);
            for (String r : requests) if (k.startsWith("r:") && r.equalsIgnoreCase(who)) who = r;
            for (String i : invites) if (k.startsWith("i:") && i.equalsIgnoreCase(who)) who = i;
            Prompts.ask(k.startsWith("i:"), who);
        }
        for (String k : SEEN) if (!now.contains(k)) Prompts.drop(k.startsWith("i:"), k.substring(2));
        SEEN.clear();
        SEEN.addAll(now);
        primed = true;
    }

    static void hud(DrawContext c) {
        if (notice.isEmpty()) return; // (requests and invites are Prompts now; this is just "sent")
        float s = (System.nanoTime() - noticeAt) / 1e9f;
        if (s > 6) {
            notice = "";
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.options.hudHidden) return;
        float in = Math.min(1, s / 0.3f), out = Math.min(1, (6 - s) / 0.5f), k = Math.min(in, out);
        var tr = mc.textRenderer;
        int w = c.getScaledWindowWidth();
        int tw = (int) Math.max(tr.getWidth(notice) * 0.8f, tr.getWidth(noticeSub) * 0.6f) + 26;
        int x = w - tw - 10 + (int) (20 * (1 - in)), y = 40;
        c.fill(x, y, x + tw, y + 26, Ui.alpha(INK, 0.9f * k));
        c.fill(x, y, x + 2, y + 26, Ui.alpha(VERMILION, k));
        net.pglol.kata.client.KataBrand.emblem(c, x + 11, y + 13, 10, 0, Ui.alpha(GOLD, k));
        Ui.text(c, tr, notice, x + 20, y + 5, 0.8f, Ui.alpha(PAPER, k));
        Ui.text(c, tr, noticeSub, x + 20, y + 15, 0.6f, Ui.alpha(DIM, k));
    }

    private static String place(Person p) {
        if (!p.online) return "offline";
        if (p.state.equals("playing")) return p.game.isEmpty() ? "playing" : "in " + p.game;
        return "in the launcher";
    }

    /** One person: a status dot, the name, where they are, and small actions at the right. */
    private int row(DrawContext c, int x, int y, int w, float a, String name, String where, int dot, String[] labels, Runnable[] runs) {
        int h = 17;
        boolean over = s.mouseOver(x, y, w, h);
        float hv = s.hoverOf("soc" + name + y, over, dt);
        c.fill(x, y, x + w, y + h - 2, Ui.alpha(0xF0E9DC, (0.03f + 0.04f * hv) * a));
        c.fill(x + 6, y + 6, x + 10, y + 10, Ui.alpha(dot, a));
        s.text(c, name, x + 16, y + 3, 0.75f, PAPER, a);
        if (!where.isEmpty()) {
            float nw = MinecraftClient.getInstance().textRenderer.getWidth(name) * 0.75f;
            s.text(c, where, x + 22 + nw, y + 4.5f, 0.6f, DIM, a);
        }
        int bx = x + w - 4;
        for (int i = labels.length - 1; i >= 0; i--) {
            String l = labels[i];
            int lw = (int) (MinecraftClient.getInstance().textRenderer.getWidth(l) * 0.6f) + 8;
            bx -= lw;
            boolean ob = s.mouseOver(bx, y + 2, lw, h - 6);
            float bh = s.hoverOf("socb" + name + l + y, ob, dt);
            c.fill(bx, y + 2, bx + lw, y + h - 4, Ui.alpha(l.equals("✕") || l.equals("REMOVE") || l.equals("NO") ? VERMILION : GOLD, (0.25f + 0.55f * bh) * a * (0.4f + 0.6f * hv)));
            s.text(c, l, bx + 4, y + 5, 0.6f, PAPER, a * (0.5f + 0.5f * Math.max(hv, bh)));
            Runnable run = runs[i];
            s.clickable(bx, y + 2, lw, h - 6, run);
            bx -= 4;
        }
        return y + h;
    }

    private int small(DrawContext c, int x, int y, String label, Runnable run, float a) {
        int lw = (int) (MinecraftClient.getInstance().textRenderer.getWidth(label) * 0.6f) + 12;
        boolean ob = s.mouseOver(x, y, lw, 12);
        float bh = s.hoverOf("socs" + label, ob, dt);
        c.fill(x, y, x + lw, y + 12, Ui.alpha(VERMILION, (0.2f + 0.5f * bh) * a));
        s.text(c, label, x + 6, y + 3, 0.6f, PAPER, a);
        s.clickable(x, y, lw, 12, run);
        return y + 12;
    }
}
