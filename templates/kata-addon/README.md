# Kata addon template

A working starter for a mod built on Kata Core: a skill tree of powers (actives, a passive, one learned
only through the world), a fighting style with an animated move, a pose layer for holding something,
and hooks on landed strikes and ability use. Full guide:
`docs/KATA_ADDONS.md` in the Kizuna repository.

1. Copy this folder out, put `kata-core.jar` (from Kizuna's `dist/`) in `libs/`.
2. Change the mod id in `src/main/resources/fabric.mod.json` (and in the `anim` ids), and the Java package.
3. `gradle build`; the jar is in `build/libs/`. It needs Kata Core installed alongside it, on the server too.

```
src/main/resources/kata/module.json          the addon, and its combat settings (styles: replace or add, how they're learned)
src/main/resources/kata/skills/              skill trees: powers and skills on the Arts tab
src/main/resources/kata/styles/              fighting styles (same format as Kata Core's)
src/main/resources/kata/animations/          keyframe animations, id <modid>:<file name>
src/main/java/.../ExampleAddon.java          both sides: landed strikes, playing animations
src/main/java/.../client/ExampleClient.java  client: pose layers, knocking bodies about
```
