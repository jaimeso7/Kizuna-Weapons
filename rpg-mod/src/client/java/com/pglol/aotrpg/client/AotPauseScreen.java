package com.pglol.aotrpg.client;

import com.pglol.aotrpg.Net;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.MessageScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.MultiplayerScreen;
import net.minecraft.client.gui.screen.option.OptionsScreen;
import net.minecraft.text.Text;

/** Pause menu in the AoT style, with shortcuts to the RPG screens. */
public class AotPauseScreen extends Screen {
    public AotPauseScreen() {
        super(Text.literal("Paused"));
    }

    private static final int TW = 120, GAP = 4;
    private int gridX, gridW;

    @Override
    protected void init() {
        headers.clear();
        alertButtons.clear();
        headerNames.clear();
        if (ClientState.profile != null) ClientPlayNetworking.send(new Net.FactionAction("view", ""));
        boolean mods = FabricLoader.getInstance().isModLoaded("modmenu");
        boolean op = client.player != null && client.player.hasPermissionLevel(2);
        boolean hasChar = ClientState.profile != null;
        // Until your first memory is lived through, the wider world waits: community, adventure,
        // switching characters and game modes are shown but greyed out.
        // (The story is off: nothing waits on it any more.)
        boolean open = true;
        boolean war = ClientState.factions != null && !ClientState.factions.event().isEmpty();
        gridW = 3 * TW + 2 * GAP;
        gridX = Math.max(12, Math.min(width / 2 - gridW + 40, width - gridW - 12));
        int bh = height >= 330 ? 22 : 18;
        int total = (bh + 6) + 11 + 2 * (bh + GAP) + (bh + 8);
        int y = Math.max(48, (height - total) / 2 + 12);
        int x = gridX;

        // Few buttons: the four you use most, and four groups that open in place.
        Tile[] character = {
            new Tile("Characters", "minecraft:armor_stand", open, () -> ClientPlayNetworking.send(new Net.CharacterAction("list", 0))),
            new Tile("Game Mode", "minecraft:compass", hasChar && open, () -> ClientPlayNetworking.send(new Net.ModeAction("open"))),
            new Tile("Controls", "minecraft:lever", true, () -> client.setScreen(new ControlsScreen(this, false))),
            new Tile("Combat & Movement", "minecraft:spyglass", true, () -> client.setScreen(new ShoulderSettingsScreen(this))),
            new Tile("Display", "minecraft:painting", true, () -> client.setScreen(new SettingsScreen(this))),
            new Tile("Server & Ranks", "minecraft:gold_ingot", true, () -> client.setScreen(new StatsScreen(this, 1))),
            new Tile("Options", "minecraft:comparator", true, () -> client.setScreen(new OptionsScreen(this, client.options))),
            mods ? new Tile("Mods", "minecraft:command_block", true, this::openModMenu) : null,
            // Replay Mod's recording buttons (start, pause, stop) live on Minecraft's own pause menu, which
            // this replaces: opened as a subclass so it isn't replaced again.
            FabricLoader.getInstance().isModLoaded("replaymod")
                ? new Tile("Recording", "minecraft:jukebox", true, () -> client.setScreen(new net.minecraft.client.gui.screen.GameMenuScreen(true) { })) : null};
        Tile[] progress = {
            new Tile("Journal [J]", "minecraft:book", hasChar, () -> client.setScreen(new JournalScreen())),
            new Tile(ExtractionHud.active() ? "Island Map [M]" : "World Map [M]", "minecraft:filled_map", true,
                () -> client.setScreen(ExtractionHud.active() ? new IslandMapScreen() : new WorldMapScreen())),
            new Tile("Story Moments", "minecraft:writable_book", hasChar, () -> ClientPlayNetworking.send(new Net.MomentAction("open", ""))),
            new Tile("Tasks & Titles", "minecraft:target", hasChar, () -> ClientPlayNetworking.send(new Net.TaskAction("open", "")), "tasks"),
            new Tile("Battle Pass", "minecraft:nether_star", hasChar, () -> ClientPlayNetworking.send(new Net.PassAction("open", 0)), "pass"),
            new Tile("Events", "minecraft:firework_rocket", hasChar, () -> ClientPlayNetworking.send(new Net.EventAction("open", "")))};
        Tile[] community = {
            new Tile("Social", "minecraft:bell", hasChar, () -> ClientPlayNetworking.send(new Net.SocialAction("open", null))),
            new Tile("Arenas", "minecraft:iron_sword", hasChar, () -> ClientPlayNetworking.send(new Net.ArenaAction("open", ""))),
            new Tile(war ? "Factions ⚔" : "Factions", "minecraft:shield", hasChar, () -> ClientPlayNetworking.send(new Net.FactionAction("open", ""))),
            new Tile("Regiment", "minecraft:white_banner", hasChar, () -> ClientPlayNetworking.send(new Net.RegimentAction("open", ""))),
            new Tile("Global Market", "minecraft:emerald", hasChar, () -> {
                client.setScreen(new MarketScreen(true));
                ClientPlayNetworking.send(new Net.MarketAction("exchange", "", 0, 0));
            }),
            new Tile("Store", "minecraft:diamond", true, () -> client.setScreen(new StoreScreen(this))),
            new Tile(InboxScreen.waiting() > 0 ? "Inbox (" + InboxScreen.waiting() + ")" : "Inbox", "minecraft:chest", hasChar, () -> {
                client.setScreen(new InboxScreen(this));
                ClientPlayNetworking.send(new Net.InboxAction("open", ""));
            }, "inbox")};
        Tile[] home = {
            new Tile("Home", "minecraft:oak_door", hasChar, () -> ClientPlayNetworking.send(new Net.HomeAction("list", -1, ""))),
            new Tile("Stables", "minecraft:saddle", hasChar, () -> ClientPlayNetworking.send(new Net.StableAction("view", "", ""))),
            new Tile("Estate & Pets", "minecraft:bricks", hasChar, () -> ClientPlayNetworking.send(new Net.EstateAction("open", ""))),
            op ? new Tile("Properties", "minecraft:filled_map", true, () -> client.player.networkHandler.sendChatCommand("home admin")) : null};

        if (page == null) {
            add(x, y, gridW, bh, Ui.title("RESUME"), () -> client.setScreen(null)).textScale = 1.2f;
            y += bh + 6;
            y = section(y, bh, "", new Tile[] {
                new Tile("Character [K]", "minecraft:writable_book", hasChar, () -> client.setScreen(new CharacterScreen(0)), "character"),
                new Tile("Satchel [B]", "minecraft:bundle", hasChar, () -> ClientPlayNetworking.send(new Net.OpenSatchel())),
                group("Home", "minecraft:oak_door", home),
                group("Progress", "minecraft:nether_star", progress),
                group(war ? "Community ⚔" : "Community", "minecraft:bell", community),
                group("Settings", "minecraft:comparator", character)});
        } else {
            add(x, y, gridW, bh, Text.literal("‹  Back"), () -> {
                page = null;
                clearAndInit();
            });
            y += bh + 6;
            Tile[] tiles = switch (page) {
                case "Progress" -> progress;
                case "Home" -> home;
                case "Settings" -> character;
                default -> community;
            };
            y = section(y, bh, page, tiles);
        }
        if (war) {
            for (var el : children()) {
                if (el instanceof AotButton b && b.getMessage().getString().startsWith("Factions")) b.accent = 0xFFE04A3A;
            }
        }

        y += 4;
        AotButton leave = add(x, y, gridW, bh, Text.literal(client.isInSingleplayer() ? "Save and quit" : "Leave server"), this::leave);
        leave.accent = Ui.RED;
    }

    /** Which group page is open (null: the main page). */
    private static String page;

    @Override
    public void removed() {
        page = null;
    }

    /** A tile that opens a group of tiles in place; it lights up if anything inside wants you. */
    private Tile group(String name, String icon, Tile[] tiles) {
        String alert = null;
        for (Tile t : tiles) if (t != null && t.alert() != null && ClientState.alerts.contains(t.alert())) alert = t.alert();
        String key = name.startsWith("Community") ? "Community" : name;
        return new Tile(name + "  ›", icon, true, () -> {
            page = key;
            clearAndInit();
        }, alert);
    }

    private record Tile(String label, String icon, boolean active, Runnable action, String alert) {
        Tile(String label, String icon, boolean active, Runnable action) {
            this(label, icon, active, action, null);
        }
    }

    /** Tile buttons by alert key, so a new alert can light them without a rebuild. */
    private final java.util.Map<AotButton, String> alertButtons = new java.util.HashMap<>();

    public void refreshAlerts() {
        for (var e : alertButtons.entrySet()) e.getKey().alert = ClientState.alerts.contains(e.getValue());
    }

    /** While true, the tiles being laid out are locked (greyed out). */
    private boolean locking;

    private final java.util.List<int[]> headers = new java.util.ArrayList<>();
    private final java.util.List<String> headerNames = new java.util.ArrayList<>();

    /** A labelled block of tiles, three per row. Returns the y below it. */
    private int section(int y, int bh, String name, Tile[] all) {
        java.util.List<Tile> list = new java.util.ArrayList<>();
        for (Tile t : all) if (t != null) list.add(t);
        Tile[] tiles = list.toArray(new Tile[0]);
        if (!name.isEmpty()) {
            headers.add(new int[] {gridX, y});
            headerNames.add(name);
        }
        y += 11;
        for (int i = 0; i < tiles.length; i++) {
            Tile t = tiles[i];
            int tx = gridX + (i % 3) * (TW + GAP), ty = y + (i / 3) * (bh + GAP);
            AotButton b = add(tx, ty, TW, bh, Text.literal(t.label()), t.action());
            if (bh >= 18) b.icon(new net.minecraft.item.ItemStack(net.minecraft.registry.Registries.ITEM.get(net.minecraft.util.Identifier.of(t.icon()))));
            b.active = t.active() && !locking;
            if (t.alert() != null) {
                alertButtons.put(b, t.alert());
                b.alert = b.active && ClientState.alerts.contains(t.alert());
            }
            if (locking) b.setTooltip(net.minecraft.client.gui.tooltip.Tooltip.of(Text.literal("Opens once you've lived your first memory and come back to the present.")));
        }
        return y + ((tiles.length + 2) / 3) * (bh + GAP);
    }

    private AotButton add(int x, int y, int w, int h, Text label, Runnable r) {
        return addDrawableChild(new AotButton(x, y, w, h, label, r));
    }

    private void openModMenu() {
        try {
            Class<?> c = Class.forName("com.terraformersmc.modmenu.gui.ModsScreen");
            client.setScreen((Screen) c.getConstructor(Screen.class).newInstance(this));
        } catch (Exception e) {
            com.pglol.aotrpg.AotRpg.LOG.warn("Could not open Mod Menu", e);
        }
    }

    private void leave() {
        boolean single = client.isInSingleplayer();
        if (client.world != null) client.world.disconnect();
        if (single) client.disconnect(new MessageScreen(Text.translatable("menu.savingLevel")));
        else client.disconnect();
        client.setScreen(single ? new TitleScreen() : new MultiplayerScreen(new TitleScreen()));
    }

    @Override
    public void renderBackground(DrawContext c, int mouseX, int mouseY, float delta) {
        c.fillGradient(0, 0, width, height, 0xC00A0D0A, 0xE0050605);
        c.fillGradient(0, 0, width / 2, height, 0x40000000, 0x00000000);
        int x = gridX;
        Ui.text(c, Ui.title("ATTACK ON TITAN"), x, 14, 1.8f, Ui.GOLD, false);
        c.drawTextWithShadow(textRenderer, Text.literal("Paused"), x + 2, 34, Ui.MUTED);

        for (int i = 0; i < headers.size(); i++) {
            int[] h = headers.get(i);
            Ui.text(c, Ui.heading(headerNames.get(i).toUpperCase(java.util.Locale.ROOT)), h[0] + 1, h[1] + 1, 0.7f, Ui.GOLD, false);
            c.fill(h[0] + 4 + (int) (Ui.font().getWidth(headerNames.get(i).toUpperCase(java.util.Locale.ROOT)) * 0.7f) + 6, h[1] + 4,
                h[0] + gridW, h[1] + 5, 0x40E0B96A);
        }
        // The world's numbers turning over on the left, when there's room.
        int deckW = Math.min(180, gridX - 24);
        if (deckW >= 120) StatDeck.render(c, 12, Math.max(20, height / 2 - 140), deckW, 0, Math.max(1, Math.min(3, (height - 40) / 94)));
        // Character card on the right (when there is room).
        int cw = 190, cx = gridX + gridW + 20, cy = height / 2 - 80;
        if (cx + cw > width - 8) return;
        Ui.panel(c, cx, cy, cw, 172);
        Ui.crest(c, cx + cw / 2 - 24, cy + 8, 48, 1f);
        Net.Sync p = ClientState.profile;
        if (p != null) {
            Ui.text(c, Ui.heading(p.name()), cx + cw / 2f, cy + 60, 1.1f, Ui.CREAM, true);
            // The title you wear, as others see it (Mythic ones animate).
            Net.RosterEntry me = client.player == null ? null : ClientState.roster.get(client.player.getUuid());
            int dy = 0;
            if (me != null && !me.title().isEmpty() && !me.title().equals(me.tag())) {
                Ui.text(c, TitleFx.styled(me.title(), me.titleColor()), cx + cw / 2f, cy + 73, 0.85f, 0xFF000000 | me.titleColor(), true);
                dy = 12;
            }
            Text sub = Text.literal("Level " + p.level() + " ").withColor(Ui.GOLD)
                .append(Text.literal(p.role().tag() + " " + p.role().title).withColor(p.role().color));
            c.drawCenteredTextWithShadow(textRenderer, sub, cx + cw / 2, cy + 74 + dy, 0xFFFFFFFF);
            Ui.bar(c, cx + 16, cy + 86 + dy, cw - 32, 4, p.need() > 0 ? (float) p.xp() / p.need() : 1, Ui.XP);
            Ui.divider(c, cx + 12, cy + 98 + dy, cw - 24);
            Net.Objective o = ClientState.objective;
            if (o != null && o.chapter().isEmpty() && o.text().isEmpty()) o = null;
            if (o != null) {
                c.drawTextWithShadow(textRenderer, Ui.heading(textRenderer.trimToWidth(o.chapter(), cw - 20)), cx + 10, cy + 106 + dy, Ui.GOLD);
                Ui.wrapped(c, Text.literal("▶ " + o.text() + (o.progress().isEmpty() ? "" : "  " + o.progress())), cx + 10, cy + 118 + dy, cw - 20, Ui.CREAM);
            }
            int party = ClientState.party.size();
            if (party > 0) c.drawTextWithShadow(textRenderer, Text.literal("Party: " + (party + 1) + " members"), cx + 10, cy + 158, 0xFF5BD35B);
        } else {
            c.drawCenteredTextWithShadow(textRenderer, Text.literal("No character yet"), cx + cw / 2, cy + 70, Ui.MUTED);
        }
        // Your numbers and the boards, turning over under your card.
        int below = height - (cy + 180) - 8;
        if (below >= 90) StatDeck.render(c, cx, cy + 180, cw, 1, Math.max(1, Math.min(2, below / 94)));
    }
}
