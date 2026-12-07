# Kata NPC fighter ontology

How a Kata NPC (`Dummy` and every fighter built on it) sees a fight, moves and decides. The code in
`kata-core/.../Dummy.java` (the section "the mind") follows this document term for term: if one
changes, the other changes with it.

The rule over everything: **an NPC is held to a player's body and a person's mind.** It moves with a
player's speeds and a player's parkour, it can only do what a player's inputs could do, and it decides
on a human beat with a human reaction time, never "as soon as the numbers allow".

## 1. Perception (what it knows, and when)

It does not read the world every tick. It takes a **read** once a **beat** (section 4), and acts on
that read until the next one. Between reads it is blind to changes, exactly like reaction time.

| Fact | Meaning |
|---|---|
| `dist` | Centre to centre, flat. |
| `band` | The range band `dist` falls in (section 2). |
| `closing` | How fast the gap is shrinking (blocks a tick, + = coming together). |
| `foeGuard` | The foe has the guard up. |
| `foeStriking` | The foe threw something it saw wind up (`anticipate`). |
| `foeWhiffed` | The foe's strike ended without landing on it: they're recovering. |
| `foeBreath` / `ownBreath` | Guard stamina (poise), 0 to 1. |
| `foeDown` | The foe is lying down or getting up. |
| `foeAbove` | The foe is more than a body's height above it (on something, or in the air). |
| `hurt` | It was hit since the last read. |

## 2. Range bands

| Band | Distance | What happens here |
|---|---|---|
| `CLINCH` | under 1.2 | Too close to strike well: grab, or step out. |
| `POCKET` | 1.2 to 2.4 | Striking range (the lunge covers the rest). |
| `FRINGE` | 2.4 to 4.5 | Measuring range: footwork, feints, entries. |
| `OUTSIDE` | 4.5 to 14 | Out of it: walk or run back in. |
| `GONE` | over 14 | Find a way to them (pathfinding), running. |

## 3. Phases (tempo)

A fight is a cycle, not a stream of attacks:

`NEUTRAL → ENTER → EXCHANGE → EXIT → NEUTRAL`, with `PRESS`, `RECOVER` and `CHASE` around it.

| Phase | Body | Leaves when |
|---|---|---|
| `CHASE` | Runs at them; vaults, climbs and jumps whatever is in the way. | In `FRINGE`. |
| `NEUTRAL` | Circles at about 3 blocks, bouncing in and out of the edge of their reach, changing direction now and then. | It chooses to enter (initiative or an opening). |
| `ENTER` | A committed step or dash in. | In `POCKET` (then `EXCHANGE`), or the entry is stuffed (hit). |
| `EXCHANGE` | Feet planted, a string of 1 to 3 strikes. | The string is done, it's hit, or the foe's guard holds twice. |
| `EXIT` | Steps back out at an angle to `FRINGE`. | Back in `FRINGE`. |
| `PRESS` | Follows a foe who's hurt, winded or down, staying in `POCKET`; strikes on openings. | The opening closes. |
| `RECOVER` | Low on breath: keeps out in `FRINGE`/`OUTSIDE`, guard ready, circling. | Breath back over half. |

Each phase is held for at least its **commitment** (a few beats): nobody changes their mind every tick.

## 4. Beat and reaction

- A **beat** is 5 to 9 ticks (shorter the more skilled). Decisions are only made on a beat.
- **Reaction** to a strike coming in (guard, dodge, or misread) is 100 to 400 ms, decided when the wind-up
  is seen, never at the moment of contact.
- **Hesitation**: entering `POCKET` does not mean striking at once. It strikes on the next beat, sooner
  when there's an opening.

## 5. Openings (when to hit)

It only starts an exchange on **initiative** or an **opening**:

- `foeWhiffed`: punish window, from their strike ending until 6 ticks after.
- The foe's breath under 0.25 (their guard is about to break).
- The foe just took a hit (`PRESS`).
- The foe is backing straight away (no angle) at `POCKET` edge.
- **Initiative**: nothing at all is happening, and it decides to make something happen (more often the
  more aggressive / skilled it is, and less often against a raised guard).

## 6. Movement (a player's body)

| Primitive | Speed (blocks a tick) | Notes |
|---|---|---|
| `walk` | 0.13 | Footwork in `FRINGE` / `POCKET`. |
| `run` | 0.27 | `CHASE`, `OUTSIDE`. Sprinting: drawn running. |
| `dash` | 0.38 burst | `ENTER` only, one burst then walk. |
| `backstep` | 0.18 | `EXIT`, dodges. |
| `circle` | 0.11 sideways | `NEUTRAL`, `RECOVER`. |
| `step-up` | jump 0.42 | A one-block rise ahead. |
| `climb` | jump 0.62 | A two-block wall with room on top, when the way on is over it. |
| `leap` | jump 0.42, run ×1.35 | A drop or gap ahead with ground beyond, while running. |

Its feet are its own: in combat it never uses vanilla pathfinding (that's only for `GONE`). Velocity
is set as a player's input would set it (accelerating, not teleporting), and in the air it keeps its
momentum with only a little air control.

## 7. Actions (a player's inputs only)

`strike(move)`, `guard`, `dodge(back|left|right)`, `grab`, `jump`, `airStrike` — the same moves,
costs (breath) and rules a player has. It never does what a player couldn't.

## 8. Weight, mistakes and adapting

- **Heavies**: 14% of strikes, more into a guard that's holding (12% per held strike), against a winded
  foe (+20%) and at the end of a string; never when low on breath itself. Thrown with 0.45 to 0.75 power,
  sometimes a full 0.85.
- **Reading** a strike coming: 50% + 8% per skill level; ×0.45 for 0.7 s after being hit (rattled, so
  strings get through), ×0.7 when low on breath, ×0.8 against strikes coming one on another.
- **Wrong side**: 18% − 4% per skill level of reads guard the wrong side.
- **Riposte**: off a parry it strikes straight back (a counter).
- **Adapting**: its read is scaled by how the fight is going, ×0.82 (well ahead) to ×1.15 (well behind),
  reset when it calms down.

## 9. Crowds

- Several NPCs on one foe take **turns**: one claims the attack (its ENTER) and the rest hold a wider ring
  (3.8 blocks) until the turn passes. One on one, neutral lasts only a moment and it stays close (2.6).
- **Leaping in**: from 2.8 to 5 blocks, 12% + 5% per skill level of its entries come through the air, the
  strike thrown on the way down.
- **Backstep** is slow (0.115), as a player's backing off is while squared up.
