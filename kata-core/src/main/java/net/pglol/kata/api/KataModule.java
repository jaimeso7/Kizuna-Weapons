package net.pglol.kata.api;

import java.util.List;

/**
 * One addon built on Kata Core, as the menu's Arts tab shows it: a weapon mod, a power mod, a set of
 * fighting styles. Declared in the addon's own jar at {@code kata/module.json}, or from code with
 * {@link KataApi#module}.
 *
 * @param id     the addon's mod id
 * @param name   its name as players see it
 * @param kind   "style", "weapon" or "power" (anything else shows as written)
 * @param blurb  a line or two about it
 * @param color  its colour (0xRRGGBB)
 * @param seal   one character for its seal in the menu (a kanji reads best)
 * @param styles the fighting styles it adds (their ids), if any
 */
public record KataModule(String id, String name, String kind, String blurb, int color, String seal, List<String> styles) {
}
