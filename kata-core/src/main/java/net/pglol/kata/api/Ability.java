package net.pglol.kata.api;

import java.util.List;

/**
 * One power or skill on a skill tree (see {@link SkillTree}).
 *
 * @param id          "<modid>:<id>", unique across every addon
 * @param tree        the tree it's on (its id)
 * @param name        as players see it
 * @param description what it does (a sentence or two; per rank if it grows)
 * @param kind        "active" (put in an ability slot and used with its key) or "passive" (always on once learned)
 * @param maxRank     how many times it can be raised (1: learned or not)
 * @param cost        skill points per rank (when it's learned with points)
 * @param learn       how it's learned: "points" (spent on the tree), or "granted" (only the addon gives it:
 *                    a quest, a teacher NPC, a level, an item; see KataApi.grant)
 * @param requires    abilities that must be learned first, each "<id>" or "<id>@<rank>"
 * @param col         where it sits on the tree (column, row): roots at row 0, growing down
 * @param row
 * @param cooldown    seconds between uses (active)
 * @param seal        one character for its node
 * @param anim        an animation played on the user when it's used (a Clip id), or null
 * @param level       the progression it needs (KataApi.level): 0 for none
 */
public record Ability(String id, String tree, String name, String description, String kind, int maxRank, int cost, String learn,
                      List<String> requires, int col, int row, float cooldown, String seal, String anim, int level) {
    public boolean active() {
        return "active".equals(kind);
    }

    public boolean byPoints() {
        return !"granted".equals(learn);
    }
}
