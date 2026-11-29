package net.pglol.katamod;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.TrapdoorBlock;
import net.minecraft.block.enums.BlockHalf;
import net.minecraft.util.math.Direction;

import java.util.Random;

import static net.pglol.katamod.Town.*;

/**
 * The insides of Kizuna's business and industrial buildings: what's actually in an office tower, a
 * factory and a warehouse, so a story mission or a chase can run through them, and so the parkour
 * goes on indoors (gaps in floors under renovation, chains under ceilings and up atriums, catwalks,
 * crane gantries, racking).
 *
 * Every tower floor keeps the same frame: the lift core in the middle (the ladder up it, its door to
 * the south), a corridor cross from the core to the doors in every side, and a two-block walk round
 * the windows. The rooms sit in the four quarters between. Tenant names are placeholders for the
 * story to name (see TENANTS).
 */
final class TownInteriors {
    private TownInteriors() {}

    private enum Program { OPEN_OFFICE, CUBICLES, MEETINGS, SERVERS, BREAK, RENOVATION, EXECUTIVE, ARCHIVE, DEN, HANGOUT, COUNCIL }

    // ================================================================ office towers

    /**
     * Fill a tower (its outer walls x0..x1, z0..z1, ground floor slab at base, floors every 4).
     * Called once the shell, floors and core ladder are in.
     */
    static void office(int x0, int z0, int x1, int z1, int base, int floors, BlockState frame, long seed) {
        Random r = new Random(seed ^ 0x51F0FFL);
        int xm = x0 + (x1 - x0 + 1) / 2, zm = z0 + (z1 - z0 + 1) / 2;
        // Whose it is (see TownLore): Kizuna Tower is the Kurosawa's Kizuna Holdings; the rest one of the families' firms.
        String tenant = floors >= 28 ? "Kizuna Holdings" : TownLore.OFFICE_TENANTS[Math.floorMod((int) (seed >> 3), TownLore.OFFICE_TENANTS.length)];
        TownLore.Family fam = TownLore.owner(tenant);
        // What each floor is: the ground floor the lobby, the top the executive floor, one floor being gutted
        // (from the third up), a server floor in the taller towers, offices of different kinds between.
        Program[] prog = new Program[floors];
        int reno = floors >= 4 ? 2 + r.nextInt(Math.max(1, floors - 3)) : -1;
        int servers = floors >= 7 ? 1 + r.nextInt(floors - 2) : -1;
        for (int f = 1; f < floors; f++) {
            int k = r.nextInt(10);
            prog[f] = k < 3 ? Program.OPEN_OFFICE : k < 5 ? Program.CUBICLES : k < 7 ? Program.MEETINGS : k < 8 ? Program.BREAK : k < 9 ? Program.ARCHIVE : Program.OPEN_OFFICE;
        }
        if (servers > 0 && servers < floors) prog[servers] = Program.SERVERS;
        if (floors >= 3) prog[floors - 1] = Program.EXECUTIVE;
        if (reno > 0 && reno < floors - 1) prog[reno] = Program.RENOVATION;
        // The story floors: a couple in each building that matter.
        //  - Kizuna Tower's top: the council room where the families meet.
        //  - The crooked family's towers: a private floor (cards, cash, guards) under the respectable ones.
        //  - Where a family's kid has a crew: the floor under works is their hangout after hours.
        if (tenant.equals("Kizuna Holdings")) prog[floors - 1] = Program.COUNCIL;
        if (fam.crooked() && floors >= 5) {
            int den = floors - 2 - r.nextInt(Math.max(1, floors / 3));
            if (den > 0 && den != reno) prog[den] = Program.DEN;
        }
        if (!fam.crew().isEmpty() && reno > 0 && reno < floors - 1) prog[reno] = Program.HANGOUT;
        // An atrium in the taller towers: a shaft up through several floors in one quarter, chains to climb.
        int atriumFrom = floors >= 8 ? 1 + r.nextInt(3) : -1, atriumTo = atriumFrom > 0 ? Math.min(floors - 2, atriumFrom + 3 + r.nextInt(3)) : -1;
        int atriumQ = r.nextInt(4);

        for (int f = 0; f < floors; f++) {
            int y = base + 4 * f;
            core(xm, zm, y, frame, f, f == 0 ? "LOBBY" : "FLOOR " + f, f == 0 ? tenant : label(prog[f]));
            int[][] q = quarters(x0, z0, x1, z1, xm, zm);
            if (f == 0) {
                lobby(x0, z0, x1, z1, xm, zm, y, tenant, r);
                continue;
            }
            for (int i = 0; i < 4; i++) {
                int[] c = q[i];
                if (atriumFrom > 0 && f >= atriumFrom && f <= atriumTo && i == atriumQ) {
                    atrium(c, y, f == atriumFrom, f == atriumTo);
                    continue;
                }
                switch (prog[f]) {
                    case OPEN_OFFICE -> { if (i % 2 == 0) desks(c, y, r); else lounge(c, y, r); }
                    case CUBICLES -> cubicles(c, y, r);
                    case MEETINGS -> { if (i < 2) meeting(c, y, r, i == 0 ? Direction.SOUTH : Direction.SOUTH); else desks(c, y, r); }
                    case SERVERS -> servers(c, y, r);
                    case BREAK -> { if (i == 0) kitchen(c, y, r); else if (i == 1) cafeTables(c, y, r); else lounge(c, y, r); }
                    case ARCHIVE -> archive(c, y, r);
                    case EXECUTIVE -> executive(c, y, r, i);
                    case RENOVATION, HANGOUT -> renovation(c, y, r);
                    case DEN -> den(c, y, r, i);
                    case COUNCIL -> { if (i == 0) council(c, y); else executive(c, y, r, i); }
                }
            }
            if (prog[f] == Program.RENOVATION || prog[f] == Program.HANGOUT) renovationFloor(x0, z0, x1, z1, xm, zm, y, r);
            if (prog[f] == Program.HANGOUT) hangout(q[(atriumQ + 1) % 4], y, fam.crew(), r);
            // Plants by the windows, every so often.
            for (int x = x0 + 3; x < x1 - 2; x += 7) {
                if (r.nextInt(3) == 0) set(x, y + 1, z0 + 1, plant(r));
                if (r.nextInt(3) == 0) set(x, y + 1, z1 - 1, plant(r));
            }
        }
    }

    private static String label(Program p) {
        return switch (p) {
            case OPEN_OFFICE -> "Offices";
            case CUBICLES -> "Operations";
            case MEETINGS -> "Meeting rooms";
            case SERVERS -> "Data centre";
            case BREAK -> "Staff canteen";
            case RENOVATION -> "Closed: works";
            case EXECUTIVE -> "Executive";
            case ARCHIVE -> "Records";
            case DEN -> "Private";
            case HANGOUT -> "Closed: works";
            case COUNCIL -> "Executive";
        };
    }

    /** The four quarters of a floor between the corridors: {x0, z0, x1, z1} each, NW NE SW SE. */
    private static int[][] quarters(int x0, int z0, int x1, int z1, int xm, int zm) {
        return new int[][] {
            {x0 + 3, z0 + 3, xm - 3, zm - 4}, {xm + 3, z0 + 3, x1 - 3, zm - 4},
            {x0 + 3, zm + 3, xm - 3, z1 - 3}, {xm + 3, zm + 3, x1 - 3, z1 - 3}};
    }

    /** The lift core round the ladder: walls, lift doors either side, the opening south, the floor's sign. */
    private static void core(int xm, int zm, int y, BlockState frame, int f, String floor, String what) {
        BlockState wall = s(Blocks.SMOOTH_QUARTZ);
        for (int k = 1; k <= 3; k++) {
            for (int x = xm - 2; x <= xm + 2; x++) {
                set(x, y + k, zm - 3, wall);
                if (x != xm) set(x, y + k, zm + 2, wall);
            }
            for (int z = zm - 2; z <= zm + 1; z++) {
                set(xm - 2, y + k, z, wall);
                set(xm + 2, y + k, z, wall);
            }
        }
        set(xm, y + 3, zm + 2, wall); // the opening's lintel
        // The lifts (shut: the ladder is the way up).
        door(xm - 2, y + 1, zm - 1, Blocks.IRON_DOOR, Direction.WEST);
        door(xm + 2, y + 1, zm - 1, Blocks.IRON_DOOR, Direction.EAST);
        sign(xm + 1, y + 2, zm + 3, Blocks.BIRCH_WALL_SIGN, Direction.SOUTH, floor, what, "", "");
    }

    // ---- the lobby

    private static void lobby(int x0, int z0, int x1, int z1, int xm, int zm, int y, String tenant, Random r) {
        // A polished floor with a dark border and a crest in the middle of the south hall.
        for (int x = x0 + 1; x < x1; x++)
            for (int z = z0 + 1; z < z1; z++) {
                boolean edge = x == x0 + 1 || x == x1 - 1 || z == z0 + 1 || z == z1 - 1;
                set(x, y, z, edge ? s(Blocks.POLISHED_BLACKSTONE) : (x + z) % 2 == 0 ? s(Blocks.POLISHED_DIORITE) : s(Blocks.SMOOTH_QUARTZ));
            }
        set(xm, y, zm + 6, s(Blocks.GOLD_BLOCK));
        set(xm - 1, y, zm + 6, s(Blocks.POLISHED_BLACKSTONE));
        set(xm + 1, y, zm + 6, s(Blocks.POLISHED_BLACKSTONE));
        // Security gates across in front of the lifts: posts with a gap to walk through between each pair.
        for (int x = xm - 5; x <= xm + 5; x++) {
            int k = Math.abs(x - xm) % 3; // 0: the way through (one straight out from the lifts)
            if (k == 1) set(x, y + 1, zm + 4, s(Blocks.ANDESITE_WALL));
            else if (k == 2) set(x, y + 1, zm + 4, glassBar());
        }
        set(xm - 6, y + 1, zm + 4, s(Blocks.POLISHED_BLACKSTONE));
        set(xm + 6, y + 1, zm + 4, s(Blocks.POLISHED_BLACKSTONE));
        // Reception (the desk's already there): a screen and a bell; a guard's chair behind.
        set(xm - 1, y + 2, z0 + 4, s(Blocks.BLACK_STAINED_GLASS_PANE));
        set(xm, y + 2, z0 + 4, s(Blocks.BELL));
        set(xm - 1, y + 1, z0 + 3, stair(Blocks.DARK_OAK_STAIRS, Direction.SOUTH, false));
        set(x0 + 2, y + 1, z0 + 2, s(Blocks.BARREL));
        // Waiting areas west and east: sofas round a low table, a plant either end.
        for (int side = 0; side < 2; side++) {
            int sx = side == 0 ? x0 + 3 : x1 - 6;
            for (int k = 0; k < 4; k++) {
                set(sx + k, y + 1, zm + 7, stair(Blocks.QUARTZ_STAIRS, Direction.SOUTH, false));
                set(sx + k, y + 1, zm + 10, stair(Blocks.QUARTZ_STAIRS, Direction.NORTH, false));
            }
            set(sx + 1, y + 1, zm + 8, slab(Blocks.DARK_OAK_SLAB, false));
            set(sx + 2, y + 1, zm + 8, slab(Blocks.DARK_OAK_SLAB, false));
            set(sx - 1, y + 1, zm + 7, plant(r));
            set(sx + 4, y + 1, zm + 10, plant(r));
        }
        // Columns either side of the hall, the company name over the lifts.
        for (int z : new int[] {z0 + 5, z1 - 5})
            for (int x : new int[] {x0 + 5, x1 - 5}) box(x, y + 1, z, x, y + 3, z, axis(Blocks.QUARTZ_PILLAR, Direction.Axis.Y));
        sign(xm - 1, y + 3, zm + 3, Blocks.DARK_OAK_WALL_SIGN, Direction.SOUTH, tenant.toUpperCase(), "Welcome", "", "Visitors: reception");
        // The directory beside the gates.
        sign(xm - 1, y + 2, zm + 3, Blocks.BIRCH_WALL_SIGN, Direction.SOUTH, "DIRECTORY", "Lifts out of order", "Use the stairs", "");
    }

    // ---- office quarters

    /** Desks in rows facing each other, a monitor on each, chairs, a printer at the end. */
    private static void desks(int[] c, int y, Random r) {
        Block top = r.nextBoolean() ? Blocks.BIRCH_SLAB : Blocks.SPRUCE_SLAB;
        for (int z = c[1] + 1; z + 1 <= c[3]; z += 4) {
            for (int x = c[0]; x < c[2]; x++) {
                set(x, y + 1, z, slab(top, true));
                set(x, y + 1, z + 1, slab(top, true));
                if ((x - c[0]) % 2 == 0) {
                    set(x, y + 2, z, s(Blocks.BLACK_STAINED_GLASS_PANE));
                    set(x, y + 2, z + 1, s(Blocks.BLACK_STAINED_GLASS_PANE));
                    if (r.nextInt(4) > 0) set(x, y + 1, z - 1, stair(Blocks.DARK_OAK_STAIRS, Direction.NORTH, false));
                    if (r.nextInt(4) > 0 && z + 2 <= c[3]) set(x, y + 1, z + 2, stair(Blocks.DARK_OAK_STAIRS, Direction.SOUTH, false));
                } else if (r.nextInt(5) == 0) set(x, y + 2, z, s(Blocks.FLOWER_POT));
            }
            set(c[2], y + 1, z, s(Blocks.OBSERVER)); // the printer
            set(c[2], y + 1, z + 1, s(Blocks.CHISELED_BOOKSHELF));
        }
    }

    /** Cubicles: low glass partitions in a grid, a desk and a chair in each. */
    private static void cubicles(int[] c, int y, Random r) {
        BlockState part = s(Blocks.LIGHT_GRAY_STAINED_GLASS_PANE);
        for (int x = c[0]; x <= c[2]; x++)
            for (int z = c[1]; z <= c[3]; z++) {
                int u = (x - c[0]) % 3, v = (z - c[1]) % 3;
                if (u == 0 || v == 0) {
                    if (u == 0 && v == 0) set(x, y + 1, z, s(Blocks.STRIPPED_BIRCH_LOG));
                    else if (!(u == 0 && v == 2)) set(x, y + 1, z, part); // a way into each
                } else if (u == 1 && v == 1) {
                    set(x, y + 1, z, slab(Blocks.BIRCH_SLAB, true));
                    set(x, y + 2, z, s(Blocks.BLACK_STAINED_GLASS_PANE));
                } else if (u == 2 && v == 1 && r.nextInt(3) > 0) set(x, y + 1, z, stair(Blocks.DARK_OAK_STAIRS, Direction.EAST, false));
            }
    }

    /** A glass meeting room: long table, chairs down both sides, a screen on the end wall. */
    private static void meeting(int[] c, int y, Random r, Direction door) {
        BlockState glass = s(Blocks.WHITE_STAINED_GLASS_PANE);
        for (int k = 1; k <= 3; k++)
            for (int x = c[0]; x <= c[2]; x++)
                for (int z = c[1]; z <= c[3]; z++) {
                    boolean edge = x == c[0] || x == c[2] || z == c[1] || z == c[3];
                    if (!edge) continue;
                    boolean doorway = z == c[3] && x == (c[0] + c[2]) / 2 && k <= 2;
                    set(x, y + k, z, doorway ? AIR : k == 3 ? s(Blocks.SMOOTH_QUARTZ) : glass);
                }
        int xmid = (c[0] + c[2]) / 2;
        for (int z = c[1] + 2; z <= c[3] - 2; z++) {
            set(xmid, y + 1, z, slab(Blocks.DARK_OAK_SLAB, true));
            set(xmid - 1, y + 1, z, stair(Blocks.DARK_OAK_STAIRS, Direction.WEST, false));
            set(xmid + 1, y + 1, z, stair(Blocks.DARK_OAK_STAIRS, Direction.EAST, false));
        }
        set(xmid, y + 2, c[1] + 1, s(Blocks.BLACK_CONCRETE)); // the screen
        set(xmid, y + 1, c[1] + 1, s(Blocks.POLISHED_BLACKSTONE));
    }

    /** Sofas, a rug, a bookshelf and a plant: a corner to talk. */
    private static void lounge(int[] c, int y, Random r) {
        Block[] rugs = {Blocks.GRAY_CARPET, Blocks.BLUE_CARPET, Blocks.GREEN_CARPET, Blocks.BROWN_CARPET};
        Block rug = rugs[r.nextInt(rugs.length)];
        for (int x = c[0] + 1; x < c[2]; x++)
            for (int z = c[1] + 1; z < c[3]; z++) set(x, y + 1, z, s(rug));
        for (int x = c[0] + 1; x < c[2]; x++) set(x, y + 1, c[1], stair(Blocks.SPRUCE_STAIRS, Direction.NORTH, false));
        set(c[0], y + 1, c[1], s(Blocks.BOOKSHELF));
        set(c[0], y + 2, c[1], s(Blocks.BOOKSHELF));
        set(c[2], y + 1, c[3], plant(r));
        int xm = (c[0] + c[2]) / 2, zm = (c[1] + c[3]) / 2;
        set(xm, y + 1, zm, s(Blocks.SPRUCE_FENCE));
        set(xm, y + 2, zm, s(Blocks.SPRUCE_PRESSURE_PLATE));
    }

    /** Racks of servers in rows, cold aisles between, cable trays overhead, a cooling unit. */
    private static void servers(int[] c, int y, Random r) {
        for (int x = c[0]; x <= c[2]; x++)
            for (int z = c[1]; z <= c[3]; z++) set(x, y, z, s(Blocks.POLISHED_ANDESITE));
        for (int z = c[1]; z <= c[3]; z += 3)
            for (int x = c[0]; x <= c[2]; x++) {
                set(x, y + 1, z, s(Blocks.BLACK_CONCRETE));
                set(x, y + 2, z, r.nextInt(3) == 0 ? s(Blocks.VERDANT_FROGLIGHT) : s(Blocks.BLACK_CONCRETE));
                set(x, y + 3, z, axis(Blocks.CHAIN, Direction.Axis.X)); // the cable tray along the rack
            }
        set(c[2], y + 1, c[3], s(Blocks.WHITE_CONCRETE));
        set(c[2], y + 2, c[3], s(Blocks.IRON_BARS));
    }

    /** Kitchen counters along a wall: a sink, a fridge, the coffee machine, cupboards. */
    private static void kitchen(int[] c, int y, Random r) {
        for (int x = c[0]; x <= c[2]; x++) {
            set(x, y + 1, c[1], s(Blocks.SMOOTH_STONE));
            set(x, y + 2, c[1], slab(Blocks.SMOOTH_QUARTZ_SLAB, false));
            set(x, y + 3, c[1], trap(Blocks.SPRUCE_TRAPDOOR, Direction.SOUTH)); // the cupboards
        }
        set(c[0] + 1, y + 1, c[1], s(Blocks.CAULDRON));
        set(c[0] + 2, y + 2, c[1], s(Blocks.BREWING_STAND));
        box(c[2], y + 1, c[1], c[2], y + 2, c[1], s(Blocks.WHITE_CONCRETE)); // the fridge
        set(c[2] - 1, y + 2, c[1], s(Blocks.FURNACE)); // the microwave
        for (int x = c[0]; x <= c[2]; x += 3) {
            set(x, y + 1, c[3], s(Blocks.WHITE_CONCRETE));
            set(x, y + 2, c[3], s(new Block[] {Blocks.RED_STAINED_GLASS, Blocks.LIGHT_BLUE_STAINED_GLASS, Blocks.LIME_STAINED_GLASS}[r.nextInt(3)]));
        }
    }

    /** Tables and stools. */
    private static void cafeTables(int[] c, int y, Random r) {
        for (int x = c[0] + 1; x < c[2]; x += 3)
            for (int z = c[1] + 1; z < c[3]; z += 3) {
                set(x, y + 1, z, s(Blocks.BIRCH_FENCE));
                set(x, y + 2, z, s(Blocks.BIRCH_PRESSURE_PLATE));
                set(x - 1, y + 1, z, stair(Blocks.BIRCH_STAIRS, Direction.WEST, false));
                set(x + 1, y + 1, z, stair(Blocks.BIRCH_STAIRS, Direction.EAST, false));
            }
    }

    /** Records: tall shelving in rows, boxes, a desk at the end. */
    private static void archive(int[] c, int y, Random r) {
        for (int x = c[0]; x <= c[2]; x += 2)
            for (int z = c[1]; z < c[3]; z++) {
                set(x, y + 1, z, r.nextInt(4) == 0 ? s(Blocks.BARREL) : s(Blocks.CHISELED_BOOKSHELF));
                set(x, y + 2, z, s(Blocks.BOOKSHELF));
                set(x, y + 3, z, r.nextInt(3) == 0 ? s(Blocks.BARREL) : AIR);
            }
    }

    /** The top floor: the boss's office, a boardroom, a bar, a reception. */
    private static void executive(int[] c, int y, Random r, int i) {
        for (int x = c[0]; x <= c[2]; x++)
            for (int z = c[1]; z <= c[3]; z++) set(x, y, z, s(Blocks.DARK_OAK_PLANKS));
        switch (i) {
            case 0 -> {
                // The office: a wide desk, the chair, two seats facing it, shelves, a safe.
                int xm = (c[0] + c[2]) / 2;
                for (int x = xm - 2; x <= xm + 2; x++) set(x, y + 1, c[1] + 2, slab(Blocks.DARK_OAK_SLAB, true));
                set(xm, y + 2, c[1] + 2, s(Blocks.BLACK_STAINED_GLASS_PANE));
                set(xm + 2, y + 2, c[1] + 2, s(Blocks.LANTERN));
                set(xm, y + 1, c[1] + 1, stair(Blocks.DARK_OAK_STAIRS, Direction.NORTH, false));
                set(xm - 1, y + 1, c[1] + 4, stair(Blocks.SPRUCE_STAIRS, Direction.SOUTH, false));
                set(xm + 1, y + 1, c[1] + 4, stair(Blocks.SPRUCE_STAIRS, Direction.SOUTH, false));
                for (int x = c[0]; x <= c[2]; x++) box(x, y + 1, c[1], x, y + 3, c[1], s(Blocks.BOOKSHELF));
                set(c[0], y + 1, c[3], s(Blocks.IRON_BLOCK)); // the safe
                for (int x = c[0] + 1; x < c[2]; x++) for (int z = c[1] + 5; z < c[3]; z++) set(x, y + 1, z, s(Blocks.RED_CARPET));
            }
            case 1 -> meeting(c, y, r, Direction.SOUTH);
            case 2 -> {
                // The bar: a counter, stools, bottles on the shelves behind.
                for (int x = c[0]; x <= c[2]; x++) {
                    set(x, y + 1, c[1] + 2, s(Blocks.POLISHED_BLACKSTONE_BRICKS));
                    set(x, y + 2, c[1] + 2, slab(Blocks.SMOOTH_QUARTZ_SLAB, false));
                    set(x, y + 1, c[1], s(Blocks.CHISELED_BOOKSHELF));
                    if ((x - c[0]) % 2 == 0) set(x, y + 1, c[1] + 3, s(Blocks.DARK_OAK_FENCE));
                    if ((x - c[0]) % 3 == 0) set(x, y + 2, c[1], s(Blocks.BREWING_STAND));
                }
            }
            default -> lounge(c, y, r);
        }
    }

    // ---- the story rooms

    /**
     * The council room at the top of Kizuna Tower: one long table, eight high-backed seats (one per
     * family), each family's name on a plate at its seat, the town spread out through the window.
     */
    private static void council(int[] c, int y) {
        for (int x = c[0]; x <= c[2]; x++) for (int z = c[1]; z <= c[3]; z++) set(x, y, z, s(Blocks.DARK_OAK_PLANKS));
        int xm = (c[0] + c[2]) / 2;
        for (int z = c[1] + 1; z <= c[3] - 1; z++) {
            set(xm, y + 1, z, s(Blocks.POLISHED_BLACKSTONE_BRICKS));
            set(xm, y + 2, z, slab(Blocks.DARK_OAK_SLAB, false));
        }
        int seat = 0;
        for (int z = c[1] + 1; z <= c[3] - 1 && seat < 8; z += Math.max(1, (c[3] - c[1] - 1) / 4))
            for (int side = -1; side <= 1 && seat < 8; side += 2) {
                int x = xm + side;
                set(x, y + 1, z, stair(Blocks.DARK_OAK_STAIRS, side < 0 ? Direction.WEST : Direction.EAST, false));
                set(x + side, y + 1, z, s(Blocks.DARK_OAK_PLANKS));
                set(x + side, y + 2, z, s(Blocks.DARK_OAK_PLANKS));
                // The family's name on the seat back, facing the table.
                sign(x, y + 2, z, Blocks.DARK_OAK_WALL_SIGN, side < 0 ? Direction.EAST : Direction.WEST, TownLore.FAMILIES[seat].name().toUpperCase(), "", "", "");
                seat++;
            }
        set(xm, y + 3, c[1], s(Blocks.GOLD_BLOCK));
    }

    /**
     * A private floor of the Ishikawa's firms, off the directory: card tables under low lamps, a bar,
     * the cashier's cage, a guard post at the core. Where money changes hands that shouldn't.
     */
    private static void den(int[] c, int y, Random r, int i) {
        for (int x = c[0]; x <= c[2]; x++) for (int z = c[1]; z <= c[3]; z++) set(x, y + 1, z, s(Blocks.RED_CARPET));
        switch (i) {
            case 0, 3 -> {
                for (int x = c[0] + 1; x < c[2]; x += 3)
                    for (int z = c[1] + 1; z < c[3]; z += 3) {
                        set(x, y + 1, z, s(Blocks.DARK_OAK_FENCE));
                        set(x, y + 2, z, s(Blocks.GREEN_CARPET)); // the baize
                        set(x - 1, y + 1, z, stair(Blocks.DARK_OAK_STAIRS, Direction.WEST, false));
                        set(x + 1, y + 1, z, stair(Blocks.DARK_OAK_STAIRS, Direction.EAST, false));
                        set(x, y + 3, z, lantern(true));
                    }
            }
            case 1 -> {
                // The cashier: behind bars, a counter, the chests.
                for (int x = c[0]; x <= c[2]; x++) for (int k = 1; k <= 3; k++) set(x, y + k, c[3], k == 1 ? s(Blocks.POLISHED_BLACKSTONE_BRICKS) : s(Blocks.IRON_BARS));
                for (int x = c[0]; x <= c[2]; x += 2) set(x, y + 1, c[1], s(Blocks.CHEST));
                set(c[0] + 1, y + 2, c[3], slab(Blocks.SMOOTH_QUARTZ_SLAB, false));
            }
            default -> {
                // The bar.
                for (int x = c[0]; x <= c[2]; x++) {
                    set(x, y + 1, c[1] + 1, s(Blocks.POLISHED_BLACKSTONE_BRICKS));
                    set(x, y + 2, c[1] + 1, slab(Blocks.SMOOTH_QUARTZ_SLAB, false));
                    set(x, y + 1, c[1], s(Blocks.CHISELED_BOOKSHELF));
                    if ((x - c[0]) % 2 == 0) set(x, y + 1, c[1] + 2, s(Blocks.DARK_OAK_FENCE));
                }
            }
        }
    }

    /**
     * A crew's hangout on a floor that's meant to be shut for works (their parents' building: nobody
     * comes up): their name sprayed big on the wall, an old sofa, a speaker, a TV on crates, cans.
     */
    private static void hangout(int[] c, int y, String crew, Random r) {
        Block[] paint = {Blocks.RED_CONCRETE, Blocks.LIME_CONCRETE, Blocks.PURPLE_CONCRETE, Blocks.ORANGE_CONCRETE};
        Block p = paint[Math.floorMod(crew.hashCode(), paint.length)];
        box(c[0], y + 1, c[1], c[2], y + 3, c[3], AIR);
        // The tag: a slash of paint along the back wall, the crew's name on it.
        for (int x = c[0]; x <= c[2]; x++) {
            set(x, y + 1 + (x + c[1]) % 3 / 2, c[1], s(p));
            if (r.nextInt(3) == 0) set(x, y + 3, c[1], s(p));
        }
        sign(c[0] + 1, y + 2, c[1] + 1, Blocks.SPRUCE_WALL_SIGN, Direction.SOUTH, "", crew.toUpperCase(), "", "");
        for (int x = c[0] + 1; x < c[2]; x++) set(x, y + 1, c[3], stair(Blocks.SPRUCE_STAIRS, Direction.SOUTH, false)); // the sofa
        set((c[0] + c[2]) / 2, y + 1, c[1] + 2, s(Blocks.BARREL));
        set((c[0] + c[2]) / 2, y + 2, c[1] + 2, s(Blocks.BLACK_CONCRETE)); // the TV, on a crate
        set(c[2], y + 1, c[1] + 1, s(Blocks.JUKEBOX)); // the speaker
        for (int n = 0; n < 4; n++) set(c[0] + 1 + r.nextInt(Math.max(1, c[2] - c[0] - 1)), y + 1, c[1] + 3 + r.nextInt(Math.max(1, c[3] - c[1] - 4)), s(Blocks.FLOWER_POT));
    }

    // ---- under renovation: the indoor parkour floor

    /** A gutted quarter: stripped to the slab, scaffolding, paint, drywall stacked, plastic sheeting. */
    private static void renovation(int[] c, int y, Random r) {
        int sx = c[0] + r.nextInt(Math.max(1, c[2] - c[0] - 1)), sz = c[1] + r.nextInt(Math.max(1, c[3] - c[1] - 1));
        box(sx, y + 1, sz, sx, y + 3, sz, s(Blocks.SCAFFOLDING));
        set(c[0], y + 1, c[3], s(Blocks.CAULDRON));
        set(c[0] + 1, y + 1, c[3], s(Blocks.CAULDRON));
        box(c[2] - 1, y + 1, c[1], c[2], y + 1, c[1], slab(Blocks.SMOOTH_QUARTZ_SLAB, false)); // drywall
        box(c[2], y + 2, c[1], c[2], y + 2, c[1], slab(Blocks.SMOOTH_QUARTZ_SLAB, false));
        for (int z = c[1]; z <= c[3]; z++) if (r.nextInt(3) > 0) set(c[0], y + 2, z, s(Blocks.WHITE_STAINED_GLASS_PANE)); // plastic sheets
    }

    /**
     * The whole floor being gutted: holes in the slab down to the floor below (jump them or drop
     * through), steel beams exposed under the ceiling with chains slung between them to hang off and
     * swing across, a barrier at the core with a warning sign.
     */
    private static void renovationFloor(int x0, int z0, int x1, int z1, int xm, int zm, int y, Random r) {
        // Holes: a few, 2 by 3, out in the quarters (never at the core, the corridors or the window walk).
        int[][] q = quarters(x0, z0, x1, z1, xm, zm);
        for (int i = 0; i < 4; i++) {
            if (r.nextInt(3) == 0) continue;
            int[] c = q[i];
            int hx = c[0] + 1 + r.nextInt(Math.max(1, c[2] - c[0] - 3)), hz = c[1] + 1 + r.nextInt(Math.max(1, c[3] - c[1] - 4));
            box(hx, y, hz, hx + 1, y, hz + 2, AIR);
            box(hx, y + 1, hz, hx + 1, y + 3, hz + 2, AIR);
            // Hazard tape round it.
            for (int x = hx - 1; x <= hx + 2; x++) {
                set(x, y, hz - 1, s(Blocks.YELLOW_CONCRETE));
                set(x, y, hz + 3, s(Blocks.YELLOW_CONCRETE));
            }
        }
        // Beams across under the ceiling, east-west, every 6; a chain slung between each pair.
        for (int z = z0 + 4; z < z1 - 3; z += 6) {
            box(x0 + 1, y + 3, z, x1 - 1, y + 3, z, axis(Blocks.STRIPPED_DARK_OAK_LOG, Direction.Axis.X));
            if (z + 6 < z1 - 3)
                for (int x = x0 + 4; x < x1 - 3; x += 8)
                    if (Math.abs(x - xm) > 3) box(x, y + 3, z + 1, x, y + 3, z + 5, axis(Blocks.CHAIN, Direction.Axis.Z));
        }
        // The core's way out barred, a warning on it.
        sign(xm - 1, y + 2, zm + 3, Blocks.OAK_WALL_SIGN, Direction.SOUTH, "DANGER", "Works in", "progress", "Hard hats");
    }

    /**
     * A shaft up through several floors in one quarter: the slabs cut away, a railing round the edge on
     * each floor (iron bars: climbable), chains hanging down the middle to climb, and one slung across
     * at every level to cross on.
     */
    private static void atrium(int[] c, int y, boolean bottom, boolean top) {
        if (!bottom) box(c[0], y, c[1], c[2], y, c[3], AIR);
        box(c[0], y + 1, c[1], c[2], y + 3, c[3], AIR);
        if (!bottom) {
            // Railing round the cut on this floor.
            for (int x = c[0] - 1; x <= c[2] + 1; x++) {
                set(x, y + 1, c[1] - 1, s(Blocks.IRON_BARS));
                set(x, y + 1, c[3] + 1, s(Blocks.IRON_BARS));
            }
            for (int z = c[1]; z <= c[3]; z++) {
                set(c[0] - 1, y + 1, z, s(Blocks.IRON_BARS));
                set(c[2] + 1, y + 1, z, s(Blocks.IRON_BARS));
            }
            set((c[0] + c[2]) / 2, y + 1, c[3] + 1, AIR); // a gap to jump from
        } else {
            // The atrium's floor: a garden.
            for (int x = c[0]; x <= c[2]; x++)
                for (int z = c[1]; z <= c[3]; z++) set(x, y, z, (x + z) % 3 == 0 ? s(Blocks.MOSS_BLOCK) : s(Blocks.POLISHED_ANDESITE));
            set((c[0] + c[2]) / 2, y + 1, (c[1] + c[3]) / 2, s(Blocks.AZALEA));
        }
        int xm = (c[0] + c[2]) / 2, zm = (c[1] + c[3]) / 2;
        // A chain down the middle (climb it), one across at the top of each level.
        for (int k = bottom ? 1 : 0; k <= 3; k++) set(xm, y + k, zm, s(Blocks.CHAIN));
        box(c[0], y + 3, zm + 1, c[2], y + 3, zm + 1, axis(Blocks.CHAIN, Direction.Axis.X));
        if (top) set(xm, y + 4, zm, s(Blocks.SEA_LANTERN));
    }

    // ================================================================ industry

    /**
     * The factory hall's working insides: a raised control room at the west end with its windows over
     * the floor, a catwalk round the walls under the roof, an overhead crane on a gantry (its chains to
     * swing on), a conveyor line down the middle, lockers and a washroom, hazard lines on the floor.
     */
    static void factoryInside(int x0, int z0, int wx, int wz, int wallH, long seed) {
        Random r = new Random(seed ^ 0xFAC7L);
        int x1 = x0 + wx - 1, z1 = z0 + wz - 1, base = G - 1, top = base + wallH, zm = z0 + wz / 2;
        // Walkways painted on the floor either side of the conveyor.
        for (int x = x0 + 1; x < x1; x++) {
            set(x, base, zm - 3, s(Blocks.YELLOW_CONCRETE));
            set(x, base, zm + 3, s(Blocks.YELLOW_CONCRETE));
        }
        // The conveyor: a raised belt of slabs on legs with rails along it, crates going down it.
        for (int x = x0 + 8; x < x1 - 3; x++) {
            set(x, base + 1, zm, (x % 4 == 0) ? s(Blocks.POLISHED_BLACKSTONE_WALL) : AIR);
            set(x, base + 2, zm, slab(Blocks.SMOOTH_STONE_SLAB, false));
            set(x, base + 2, zm - 1, trap(Blocks.IRON_TRAPDOOR, Direction.NORTH));
            set(x, base + 2, zm + 1, trap(Blocks.IRON_TRAPDOOR, Direction.SOUTH));
            if (r.nextInt(5) == 0) set(x, base + 3, zm, s(Blocks.BARREL));
        }
        // The control room: raised on the west end, stairs up, windows over the hall, the desk of screens.
        int cx1 = x0 + 6, cy = base + 5;
        box(x0 + 1, cy, z0 + 1, cx1, cy, z0 + 9, s(Blocks.SMOOTH_STONE));
        for (int z = z0 + 1; z <= z0 + 9; z++) for (int k = 1; k <= 3; k++) set(cx1, cy + k, z, k == 3 ? s(Blocks.GRAY_CONCRETE) : s(Blocks.GLASS_PANE));
        for (int x = x0 + 1; x <= cx1; x++) for (int k = 1; k <= 3; k++) set(x, cy + k, z0 + 9, k == 3 ? s(Blocks.GRAY_CONCRETE) : s(Blocks.GLASS_PANE));
        set(cx1, cy + 1, z0 + 9, AIR);
        set(cx1, cy + 2, z0 + 9, AIR);
        for (int k = 0; k < 5; k++) set(cx1 + 1, base + 1 + k, z0 + 14 - k, stair(Blocks.STONE_BRICK_STAIRS, Direction.NORTH, false));
        set(cx1 + 1, cy, z0 + 9, s(Blocks.SMOOTH_STONE));
        // (The machine under it keeps its pipe below the floor.)
        box(x0 + 5, cy + 1, z0 + 5, x0 + 5, cy + 3, z0 + 7, AIR);
        set(cx1, cy + 1, z0 + 6, s(Blocks.GLASS_PANE));
        for (int z = z0 + 2; z <= z0 + 7; z++) {
            set(cx1 - 1, cy + 1, z, s(Blocks.POLISHED_BLACKSTONE));
            set(cx1 - 1, cy + 2, z, z % 2 == 0 ? Blocks.LEVER.getDefaultState().with(net.minecraft.block.LeverBlock.FACE, net.minecraft.block.enums.BlockFace.FLOOR) : s(Blocks.BLACK_STAINED_GLASS_PANE));
            if (z % 2 == 1) set(cx1 - 2, cy + 1, z, stair(Blocks.DARK_OAK_STAIRS, Direction.WEST, false));
        }
        sign(x0 + 2, cy + 2, z0 + 1, Blocks.SPRUCE_WALL_SIGN, Direction.SOUTH, "CONTROL", "Shift lead", "", "");
        // Lockers and a bench in the south-west corner.
        for (int x = x0 + 1; x <= x0 + 6; x++) {
            box(x, base + 1, z1 - 1, x, base + 2, z1 - 1, s(Blocks.IRON_BLOCK));
            set(x, base + 1, z1 - 2, trap(Blocks.IRON_TRAPDOOR, Direction.NORTH));
        }
        for (int x = x0 + 2; x <= x0 + 5; x++) set(x, base + 1, z1 - 4, slab(Blocks.SPRUCE_SLAB, false));
        // The catwalk round the walls under the roof, with ladders up at two corners.
        int yc = top - 3;
        for (int x = x0 + 1; x < x1; x++) {
            set(x, yc, z0 + 1, grate());
            set(x, yc, z1 - 1, grate());
            if (x < x1 - 2) {
                set(x, yc + 1, z0 + 2, s(Blocks.IRON_BARS));
                set(x, yc + 1, z1 - 2, s(Blocks.IRON_BARS));
            }
        }
        for (int z = z0 + 1; z < z1; z++) {
            set(x1 - 1, yc, z, grate());
            if (z > z0 + 2 && z < z1 - 2) set(x1 - 2, yc + 1, z, s(Blocks.IRON_BARS));
        }
        for (int k = base + 1; k < yc + 1; k++) set(x1 - 1, k, z1 - 2, facing(Blocks.LADDER, Direction.NORTH));
        box(x1 - 1, base + 1, z1 - 1, x1 - 1, yc - 1, z1 - 1, s(Blocks.BRICKS));
        // The overhead crane: a gantry beam across the hall on the rails, its hook on chains down, and
        // a chain slung the length of the hall beside each rail to hang off.
        int gx = x0 + wx / 2 + r.nextInt(6) - 3;
        box(gx, top - 1, z0 + 1, gx + 1, top - 1, z1 - 1, s(Blocks.YELLOW_CONCRETE));
        for (int k = top - 6; k < top - 1; k++) set(gx, k, zm + 2, s(Blocks.CHAIN));
        set(gx, top - 7, zm + 2, s(Blocks.ANVIL));
        for (int z : new int[] {z0 + 4, z1 - 4})
            box(x0 + 3, top - 2, z, x1 - 3, top - 2, z, axis(Blocks.CHAIN, Direction.Axis.X));
        // After hours the catwalk's corner is Tetsu's (the Onoda boy's crew): their tag, a crate to sit on.
        for (int x = x1 - 8; x < x1 - 2; x++) set(x, yc + 1, z0, s(Blocks.ORANGE_CONCRETE));
        set(x1 - 4, yc + 1, z0 + 2, s(Blocks.BARREL));
        sign(x1 - 5, yc + 2, z0 + 1, Blocks.SPRUCE_WALL_SIGN, Direction.SOUTH, "", "TETSU", "", "");
        // The furnace bank glowing at the east end, behind a rail.
        for (int z = zm - 2; z <= zm + 2; z++) {
            set(x1 - 3, base + 1, z, s(Blocks.BLAST_FURNACE));
            set(x1 - 3, base + 2, z, s(Blocks.SHROOMLIGHT));
            set(x1 - 4, base + 1, z, s(Blocks.IRON_BARS));
        }
    }

    /**
     * The warehouse's working insides: the shipping office by the side door, a caged secure store,
     * pallets waiting at the loading doors, forklifts, a staff corner.
     */
    static void warehouseInside(int x0, int z0, int wx, int wz, int wallH, long seed) {
        Random r = new Random(seed ^ 0x3A5EL);
        int x1 = x0 + wx - 1, z1 = z0 + wz - 1, base = G - 1;
        // The shipping office: a glazed box inside the west door, desk, screens, files, a clock.
        int ox1 = x0 + 7, oz0 = z1 - 10, oz1 = z1 - 4; // the south-west corner, clear of the racking
        for (int k = 1; k <= 3; k++) {
            for (int x = x0 + 1; x <= ox1; x++) {
                set(x, base + k, oz0, k == 2 ? s(Blocks.GLASS_PANE) : s(Blocks.WHITE_CONCRETE));
                set(x, base + k, oz1, k == 2 ? s(Blocks.GLASS_PANE) : s(Blocks.WHITE_CONCRETE));
            }
            for (int z = oz0; z <= oz1; z++) set(ox1, base + k, z, k == 2 ? s(Blocks.GLASS_PANE) : s(Blocks.WHITE_CONCRETE));
        }
        box(x0 + 1, base + 4, oz0, ox1, base + 4, oz1, s(Blocks.SMOOTH_STONE_SLAB));
        set(ox1, base + 1, oz0 + 3, AIR);
        set(ox1, base + 2, oz0 + 3, AIR);
        for (int z = oz0 + 1; z <= oz0 + 3; z++) {
            set(x0 + 2, base + 1, z, slab(Blocks.SPRUCE_SLAB, true));
            set(x0 + 2, base + 2, z, s(Blocks.BLACK_STAINED_GLASS_PANE));
        }
        set(x0 + 3, base + 1, oz0 + 2, stair(Blocks.DARK_OAK_STAIRS, Direction.EAST, false));
        for (int z = oz0 + 4; z < oz1; z++) set(x0 + 1, base + 1, z, s(Blocks.BARREL));
        sign(x0 + 2, base + 3, oz1 - 1, Blocks.SPRUCE_WALL_SIGN, Direction.NORTH, "SHIPPING", "Manifests", "", "");
        // The secure store: a chain-link cage under the mezzanine in the north-east corner, a gate, crates inside.
        int cx0 = x1 - 12, cz1 = z0 + 9;
        for (int k = 1; k <= 3; k++) {
            for (int x = cx0; x < x1; x++) set(x, base + k, cz1, s(Blocks.IRON_BARS));
            for (int z = z0 + 1; z <= cz1; z++) set(cx0, base + k, z, s(Blocks.IRON_BARS));
        }
        door(cx0, base + 1, z0 + 5, Blocks.IRON_DOOR, Direction.WEST);
        for (int n = 0; n < 6; n++) {
            int x = cx0 + 2 + r.nextInt(8), z = z0 + 2 + r.nextInt(6);
            set(x, base + 1, z, r.nextBoolean() ? s(Blocks.BARREL) : s(Blocks.CHEST));
        }
        post(cx0 - 1, base + 1, cz1 + 1, 4, "SECURE", "STORE", "", "Authorised");
        // Pallets at the loading doors, waiting to go.
        for (int x = x0 + 5; x < x1 - 4; x += 4) {
            set(x, base + 1, z1 - 3, slab(Blocks.SPRUCE_SLAB, false));
            set(x + 1, base + 1, z1 - 3, slab(Blocks.SPRUCE_SLAB, false));
            if (r.nextBoolean()) box(x, base + 2, z1 - 3, x + 1, base + 1 + 1 + r.nextInt(2), z1 - 3, s(Blocks.STRIPPED_SPRUCE_WOOD));
        }
        // Forklifts.
        forklift(x0 + 30, z1 - 8, r);
        forklift(x0 + 46, z1 - 8, r);
        // Behind the racking, the Ishikawa twins' crew (Sabi) keep their den: walled off with crates,
        // a sofa, a table of whatever came in off the trucks, their tag on the wall. The cage holds the
        // rest: what the manifests don't list.
        int dx0 = x0 + 28, dz0 = z0 + 11;
        for (int x = dx0; x <= dx0 + 7; x++) box(x, base + 1, dz0, x, base + 3, dz0, s(Blocks.STRIPPED_SPRUCE_WOOD));
        for (int z = dz0; z <= dz0 + 5; z++) {
            box(dx0, base + 1, z, dx0, base + 3, z, s(Blocks.STRIPPED_SPRUCE_WOOD));
            box(dx0 + 7, base + 1, z, dx0 + 7, base + 3, z, s(Blocks.STRIPPED_SPRUCE_WOOD));
        }
        box(dx0 + 3, base + 1, dz0 + 5, dx0 + 4, base + 2, dz0 + 5, AIR); // the way in, between the racks
        for (int x = dx0 + 1; x <= dx0 + 6; x++) set(x, base + 2, dz0 + 1, s(Blocks.RED_CONCRETE));
        sign(dx0 + 2, base + 3, dz0 + 1, Blocks.SPRUCE_WALL_SIGN, Direction.SOUTH, "", "SABI", "", "");
        for (int x = dx0 + 1; x <= dx0 + 4; x++) set(x, base + 1, dz0 + 1, stair(Blocks.SPRUCE_STAIRS, Direction.NORTH, false));
        set(dx0 + 5, base + 1, dz0 + 3, s(Blocks.CHEST));
        set(dx0 + 2, base + 1, dz0 + 3, s(Blocks.SPRUCE_FENCE));
        set(dx0 + 2, base + 2, dz0 + 3, s(Blocks.SPRUCE_PRESSURE_PLATE));
        // The staff corner: a vending machine, a table, the noticeboard.
        set(x1 - 2, base + 1, z1 - 6, s(Blocks.WHITE_CONCRETE));
        set(x1 - 2, base + 2, z1 - 6, s(Blocks.LIGHT_BLUE_STAINED_GLASS));
        set(x1 - 4, base + 1, z1 - 7, s(Blocks.SPRUCE_FENCE));
        set(x1 - 4, base + 2, z1 - 7, s(Blocks.SPRUCE_PRESSURE_PLATE));
        sign(x1 - 1, base + 2, z1 - 8, Blocks.SPRUCE_WALL_SIGN, Direction.WEST, "NOTICES", "Night shift", "doubled", "");
    }

    /** A forklift pointing north: yellow body, the cage over the seat, the mast and forks in front. */
    private static void forklift(int x, int z, Random r) {
        int y = G;
        box(x, y, z, x + 1, y, z + 2, s(Blocks.YELLOW_CONCRETE));
        set(x, y + 1, z + 2, stair(Blocks.BLACKSTONE_STAIRS, Direction.SOUTH, false));
        set(x + 1, y + 1, z + 2, s(Blocks.YELLOW_CONCRETE));
        box(x, y + 2, z + 1, x + 1, y + 2, z + 2, s(Blocks.IRON_TRAPDOOR));
        set(x, y + 1, z + 1, s(Blocks.IRON_BARS));
        set(x + 1, y + 1, z + 1, s(Blocks.IRON_BARS));
        box(x, y, z - 1, x + 1, y + 2, z - 1, s(Blocks.POLISHED_BLACKSTONE_WALL));
        set(x, y, z - 2, slab(Blocks.POLISHED_BLACKSTONE_SLAB, false));
        set(x + 1, y, z - 2, slab(Blocks.POLISHED_BLACKSTONE_SLAB, false));
        if (r.nextBoolean()) set(x, y + 1, z - 2, s(Blocks.STRIPPED_SPRUCE_WOOD));
    }

    // ---- bits

    private static BlockState plant(Random r) {
        Block[] p = {Blocks.POTTED_FERN, Blocks.POTTED_BAMBOO, Blocks.POTTED_AZALEA_BUSH, Blocks.POTTED_SPRUCE_SAPLING};
        return s(p[r.nextInt(p.length)]);
    }

    private static BlockState glassBar() {
        return s(Blocks.WHITE_STAINED_GLASS_PANE);
    }

    private static BlockState trap(Block b, Direction f) {
        return b.getDefaultState().with(TrapdoorBlock.FACING, f).with(TrapdoorBlock.HALF, BlockHalf.TOP).with(TrapdoorBlock.OPEN, true);
    }
}
