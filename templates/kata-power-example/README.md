# Raijin: an example power mod on Kata Core

A complete power mod to start from: two skill trees on the Arts tab (Lightning, a power; Storm step,
movement), actives with their own animations, passives, progression from kills, and an ability that's
only learned in the world. Guide: `docs/KATA_ADDONS.md`.

```
src/main/resources/fabric.mod.json            the mod: depends on kata_core, its two entrypoints
src/main/resources/kata/module.json           its name, seal and colour
src/main/resources/kata/skills/lightning.json the Lightning tree (power): thunder palm -> static skin / chain spark -> storm drum
src/main/resources/kata/skills/storm_step.json the Storm step tree (movement): flash step -> light feet
src/main/resources/kata/animations/           thunder_palm and drum, played when those are used
src/main/java/com/example/raijin/Raijin.java  what each ability does, passives, points and levels, the teacher
src/main/java/.../client/RaijinClient.java    a pose layer: the charge carried in the hand
```

How it plays:
1. Kill something hostile: a skill point (a level every five). `/raijin points 5` and `/raijin level 5` to test.
2. Menu, Arts tab: Lightning. Learn Thunder palm, put it in a slot (Z by default), use it.
3. Raise it to 2 and Chain spark opens; Static skin makes your Kata strikes jolt now and then.
4. Storm drum is "learn": "granted": no points buy it. Here `/raijin teach` stands in for the shrine keeper
   (your own NPC, quest or item would call `KataApi.grant`). It also needs level 5 and its requirements.

To make it yours: change the mod id (`raijin`) in fabric.mod.json and the ids in the kata/ files, rename
the package, put `kata-core.jar` in `libs/`, and `gradle build`.
