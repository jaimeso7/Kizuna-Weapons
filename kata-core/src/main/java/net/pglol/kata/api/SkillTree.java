package net.pglol.kata.api;

import java.util.List;

/**
 * A tree of powers and skills an addon adds, shown on the menu's Arts tab under its category. From JSON,
 * {@code kata/skills/<name>.json} in the addon's jar (id {@code <modid>:<name>}):
 * <pre>
 * {
 *   "name": "Flame", "category": "power", "color": "#E07A2E", "seal": "炎",
 *   "description": "Fire drawn from the breath.",
 *   "abilities": [
 *     {"id": "ember", "name": "Ember", "kind": "active", "max_rank": 3, "cost": 1, "cooldown": 6,
 *      "description": "A flick of flame from the lead hand.", "col": 1, "row": 0, "anim": "example_addon:flick"},
 *     {"id": "hot_blood", "name": "Hot blood", "kind": "passive", "requires": ["ember@2"], "col": 1, "row": 1},
 *     {"id": "phoenix", "name": "Phoenix", "kind": "active", "learn": "granted", "requires": ["hot_blood"], "col": 1, "row": 2}
 *   ]
 * }
 * </pre>
 * Categories group the trees on the tab: "power", "technique", "weapon", "body", "spirit", "movement",
 * or any other word (it shows as written).
 */
public record SkillTree(String id, String mod, String name, String category, String description, int color, String seal, List<Ability> abilities) {
}
