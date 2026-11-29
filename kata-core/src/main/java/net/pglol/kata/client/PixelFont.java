package net.pglol.kata.client;

import net.minecraft.client.gui.DrawContext;

import java.util.HashMap;
import java.util.Map;

/**
 * Block letters drawn from rectangles: for screens shown before Minecraft's fonts are loaded (the
 * loading screen), and for big titles that should look crisp at any size.
 */
public final class PixelFont {
    private PixelFont() {}

    private static final Map<Character, String[]> G = new HashMap<>();

    private static void g(char c, String... rows) {
        G.put(c, rows);
    }

    static {
        g('A', " ### ", "#   #", "#   #", "#####", "#   #", "#   #", "#   #");
        g('B', "#### ", "#   #", "#   #", "#### ", "#   #", "#   #", "#### ");
        g('C', " ####", "#    ", "#    ", "#    ", "#    ", "#    ", " ####");
        g('D', "#### ", "#   #", "#   #", "#   #", "#   #", "#   #", "#### ");
        g('E', "#####", "#    ", "#    ", "#### ", "#    ", "#    ", "#####");
        g('F', "#####", "#    ", "#    ", "#### ", "#    ", "#    ", "#    ");
        g('G', " ####", "#    ", "#    ", "#  ##", "#   #", "#   #", " ### ");
        g('H', "#   #", "#   #", "#   #", "#####", "#   #", "#   #", "#   #");
        g('I', "#####", "  #  ", "  #  ", "  #  ", "  #  ", "  #  ", "#####");
        g('J', "  ###", "    #", "    #", "    #", "#   #", "#   #", " ### ");
        g('K', "#   #", "#  # ", "# #  ", "##   ", "# #  ", "#  # ", "#   #");
        g('L', "#    ", "#    ", "#    ", "#    ", "#    ", "#    ", "#####");
        g('M', "#   #", "## ##", "# # #", "#   #", "#   #", "#   #", "#   #");
        g('N', "#   #", "##  #", "# # #", "#  ##", "#   #", "#   #", "#   #");
        g('O', " ### ", "#   #", "#   #", "#   #", "#   #", "#   #", " ### ");
        g('P', "#### ", "#   #", "#   #", "#### ", "#    ", "#    ", "#    ");
        g('Q', " ### ", "#   #", "#   #", "#   #", "# # #", "#  # ", " ## #");
        g('R', "#### ", "#   #", "#   #", "#### ", "# #  ", "#  # ", "#   #");
        g('S', " ####", "#    ", "#    ", " ### ", "    #", "    #", "#### ");
        g('T', "#####", "  #  ", "  #  ", "  #  ", "  #  ", "  #  ", "  #  ");
        g('U', "#   #", "#   #", "#   #", "#   #", "#   #", "#   #", " ### ");
        g('V', "#   #", "#   #", "#   #", "#   #", " # # ", " # # ", "  #  ");
        g('W', "#   #", "#   #", "#   #", "# # #", "# # #", "## ##", "#   #");
        g('X', "#   #", " # # ", "  #  ", "  #  ", "  #  ", " # # ", "#   #");
        g('Y', "#   #", " # # ", "  #  ", "  #  ", "  #  ", "  #  ", "  #  ");
        g('Z', "#####", "    #", "   # ", "  #  ", " #   ", "#    ", "#####");
        g('0', " ### ", "#   #", "#  ##", "# # #", "##  #", "#   #", " ### ");
        g('1', "  #  ", " ##  ", "  #  ", "  #  ", "  #  ", "  #  ", " ### ");
        g('2', " ### ", "#   #", "    #", "   # ", "  #  ", " #   ", "#####");
        g('3', "#### ", "    #", "    #", " ### ", "    #", "    #", "#### ");
        g('4', "#   #", "#   #", "#   #", "#####", "    #", "    #", "    #");
        g('5', "#####", "#    ", "#    ", "#### ", "    #", "    #", "#### ");
        g('6', " ### ", "#    ", "#    ", "#### ", "#   #", "#   #", " ### ");
        g('7', "#####", "    #", "   # ", "  #  ", "  #  ", "  #  ", "  #  ");
        g('8', " ### ", "#   #", "#   #", " ### ", "#   #", "#   #", " ### ");
        g('9', " ### ", "#   #", "#   #", " ####", "    #", "    #", " ### ");
        g('+', "     ", "  #  ", "  #  ", "#####", "  #  ", "  #  ", "     ");
        g('%', "##  #", "##  #", "   # ", "  #  ", " #   ", "#  ##", "#  ##");
        g('.', "     ", "     ", "     ", "     ", "     ", "     ", "  #  ");
        g('-', "     ", "     ", "     ", "#####", "     ", "     ", "     ");
        g(':', "     ", "  #  ", "     ", "     ", "     ", "  #  ", "     ");
        g('/', "    #", "    #", "   # ", "  #  ", " #   ", "#    ", "#    ");
        g(' ', "     ", "     ", "     ", "     ", "     ", "     ", "     ");
    }

    /** Width of s at block size px with gap blocks between letters (in pixels). */
    public static float width(String s, float px, float gap) {
        if (s.isEmpty()) return 0;
        return s.length() * 5 * px + (s.length() - 1) * gap * px;
    }

    /** Draws s with its top-left at (x, y): each letter 5 by 7 blocks of px pixels, gap blocks apart. */
    public static void draw(DrawContext c, String s, float x, float y, float px, float gap, int col) {
        s = s.toUpperCase(java.util.Locale.ROOT);
        for (int i = 0; i < s.length(); i++) {
            String[] rows = G.getOrDefault(s.charAt(i), G.get(' '));
            for (int r = 0; r < 7; r++) {
                String row = rows[r];
                int run = -1;
                for (int k = 0; k <= 5; k++) {
                    boolean on = k < 5 && row.charAt(k) == '#';
                    if (on && run < 0) run = k;
                    if (!on && run >= 0) {
                        // A run of blocks in a row as one rectangle.
                        c.fill(Math.round(x + run * px), Math.round(y + r * px), Math.round(x + k * px), Math.round(y + (r + 1) * px), col);
                        run = -1;
                    }
                }
            }
            x += (5 + gap) * px;
        }
    }

    public static void centered(DrawContext c, String s, float cx, float y, float px, float gap, int col) {
        draw(c, s, cx - width(s, px, gap) / 2, y, px, gap, col);
    }
}
