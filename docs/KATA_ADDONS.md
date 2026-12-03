# Building on Kata Core

Kata Core is the body, movement and combat underneath Kizuna. It's open: weapon mods, power mods,
more fighting styles, or a whole anime fighting game can sit on top of it and use everything it does
with the body (the bending rig, the strikes and their contact, blocks, dodges, the body's weight and
the smoothing that keeps every animation joined up).

Two starters to copy: `templates/kata-power-example/` (Raijin: a complete power mod with skill trees,
actives, passives, progression and a taught ability) and `templates/kata-addon/` (a smaller one with a
fighting style too). Put `kata-core.jar` from `dist/` in its `libs/`
folder, rename the mod id and the package, and build with `gradle build`.

## What an addon can add

| What | Where | Notes |
|---|---|---|
| Powers and skills | `kata/skills/<tree>.json` | Skill trees on the **Arts** tab (right of Combat Deck), grouped by category. Each ability: active or passive, ranks, cost, requirements, level, cooldown. |
| What an active does | `KataApi.onUse("<id>", (player, rank) -> ...)` | Used with its ability slot's key (Z C B H by default); the server checks it's learned and off cooldown. |
| Progression | `KataApi.givePoints`, `setLevel`, `grant`, `rank` | Points are spent on the trees; `"learn": "granted"` abilities only come from your mod (a teacher NPC, a quest, an item). |
| Animations | `kata/animations/<name>.json` | Keyframes per bone, id `<modid>:<name>`. An ability's `"anim"` plays when it's used; `KataApi.play` plays one any time. |
| Fighting styles (combat mods) | `kata/styles/index.json` + `kata/styles/<name>.json` | Same format as Kata Core's own. They join the **Combat Deck**, not Arts. A move's `"anim"` gives it its own look. |
| Combat settings | `kata/module.json` → `"combat"` | `replace_core_styles`: take Kata Core's own schools out. `learn`: `start` (known from the start) or `granted` (only once you call `KataApi.teach`); `learn_each` per style. |
| Code, both sides | entrypoint `"kata"` → `KataAddon` | `onLanded`, `onUse`, `onLearned`, `play`, `teach`, `grant`... |
| Code, client | entrypoint `"kata_client"` → `KataClientAddon` | `KataClientApi.layer(...)`, `knock(...)`, `shove(...)`, `toward(...)` |

The Arts tab is only for powers and skills. Kata Core's own fighting, and any combat mod's styles, live
in the Combat Deck.

Both sides need the same addons: styles, moves, abilities and animations are numbered in id order for the network.

## How a body is drawn each frame (the layers)

Every layer is open to read; addons add theirs at step 4.

1. **Springs**: the walk, run, jump and landing, from how the body moves.
2. **Holding on**: ledges, chains, ropes, a grapple, meditation.
3. **The strike**: the move's path (or its clip).
4. **Animations, then addon layers**: clips playing on the body, then every `PoseLayer`.
5. **Defence and contact**: hit reactions, the guard tracking what's coming, blocks meeting the strike, slips.
6. **Weight** (`Physique`): every part springs about its pose. Blows knock the part they land on, landed strikes rebound, guards give, and the body's own speeding up, stopping and turning sway the chest, head and arms. Motion runs down the body: chest to head and arms, arm to forearm.
7. **Smoothing** (`Fluid.settle`): wherever the pose would jump between frames, it carries on from where it was drawn and settles onto the new pose.

Rules for a layer:
- Change only the bones you mean to; the rest of the body keeps doing what it was.
- Blend a bone toward a shape as one rotation (`KataClientApi.toward`), never angle by angle.
- Don't smooth or delay inside your layer; steps 6 and 7 do that for everything, the same way.
- Don't fight Minecraft's model: Kata owns the limbs, so Minecraft's walk swing never adds on top.

## Angles

Degrees, as `[pitch, yaw, roll]` on top of standing straight, the same numbers the pose editor shows
(press O in game). Arms: pitch -90 points forward, -180 straight up. Forearms and shins only bend
(pitch, positive). `offset` is the whole body's shift in model pixels: x left, y down, z back.
