package net.pglol.katamod;

/**
 * Kizuna's families: who owns what in town, and whose kids are getting out of hand. The buildings
 * take their tenants, signs and story rooms from here (see TownInteriors), so the town and the story
 * agree. The full write-up for the story team is docs/KIZUNA_LORE.md; keep the two in step.
 *
 * Kizuna is a clean, corporate town. Seven of the eight families are what they look like. One isn't:
 * the Ishikawa, whose logistics business moves more than it declares. Their twins, and the sons and
 * daughters of a few others, are the town's rising delinquents: old enough now to think their
 * parents' names and buildings put them out of reach.
 */
final class TownLore {
    private TownLore() {}

    /**
     * A family: its name, what it owns (the first is its flagship), its kid in the story (empty: none
     * that matter), what the kid runs with, and whether the family itself is crooked.
     */
    record Family(String name, String[] businesses, String kid, String crew, boolean crooked) { }

    static final Family KUROSAWA = new Family("Kurosawa", new String[] {"Kizuna Holdings", "Kurosawa Estates"},
        "Kurosawa Ren", "", false);
    static final Family HOSHINO = new Family("Hoshino", new String[] {"Hoshi Trading", "Hoshino Department Store"},
        "Hoshino Kenta", "", false);
    static final Family TACHIBANA = new Family("Tachibana", new String[] {"Kaminari Systems", "Tachibana Labs"},
        "Tachibana Mio", "", false);
    static final Family MORI = new Family("Mori", new String[] {"Mori & Sato Law", "Mori Clinic"},
        "", "", false);
    static final Family ONODA = new Family("Onoda", new String[] {"Onoda Steelworks"},
        "Onoda Daiki", "Tetsu", false);
    static final Family ISHIKAWA = new Family("Ishikawa", new String[] {"Ishikawa Logistics", "Kuro Security", "Tenma Shipping"},
        "Ishikawa Kaito & Rina", "Sabi", true);
    static final Family FUJIMOTO = new Family("Fujimoto", new String[] {"Fuji Bank", "Aoba Insurance"},
        "Fujimoto Aya", "the Lilies", false);
    static final Family NAKAMURA = new Family("Nakamura", new String[] {"Nakamura Construction", "Nakamura Properties"},
        "Nakamura Sho", "Kaze Runners", false);

    static final Family[] FAMILIES = {KUROSAWA, HOSHINO, TACHIBANA, MORI, ONODA, ISHIKAWA, FUJIMOTO, NAKAMURA};

    /** The tower tenants (office businesses), with the family behind each. */
    static final String[] OFFICE_TENANTS = {
        "Kurosawa Estates", "Hoshi Trading", "Kaminari Systems", "Tachibana Labs", "Mori & Sato Law",
        "Kuro Security", "Tenma Shipping", "Fuji Bank", "Aoba Insurance", "Nakamura Properties"};

    static Family owner(String business) {
        for (Family f : FAMILIES) for (String b : f.businesses()) if (b.equals(business)) return f;
        return KUROSAWA;
    }
}
