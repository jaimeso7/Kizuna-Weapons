# Kata combat rules

The rules every fighter (player or NPC) is held to. Code: `kata-core/.../Fighting.java` (server),
`client/Fight.java` (the striker's side), `client/Hitbox.java` (touch), `Dummy.java` (NPCs, see
`NPC_FIGHTER_ONTOLOGY.md`).

## Touch
- Bodies are the model's own boxes, posed every frame: head 8³ px, torso 8×12×4, arms 4×4 (slim 3×4)
  split at the elbow, legs 4×4 split at the knee. Limp bodies use their ragdoll's points; NPCs use the
  position they're drawn at.
- A strike lands when the striking limb (fist/foot path, forearm/shin, upper arm/thigh), with its own
  thickness, meets a box inside its contact window.
- Air strikes at the one you're stringing, and the launcher, land whenever that body is truly within the
  strike's reach (1.7 punches, 2.0 kicks) in front of you; only a dodge (or a guard, for the launcher)
  stops them.
- `/kdebug` draws every box and logs each strike to `kata_hits.log`.

## Force
- Every blow drives the body the way it travelled: straights back, hooks/roundhouses/elbows across (a
  right one to the striker's left), backfists the other way, overhands down and across, uppercuts up.
  Air hits drive straight on (the string stays in front).
- The struck body shifts and leans off the impact, the far leg bracing; the striker steps in after a
  ground hit (takes the ground given).

## Timing
- Hit-stop on contact; a landed light flows into the next pressed one through its recovery (hit-confirm).
- A dodge can cut a strike's recovery short (a little breath); so can raising the guard after its last hit.
- **Counter hit**: struck while winding up (or by a riposte, the strike right after a parry): ×1.3,
  longer stagger, their strike cancelled, `COUNTER`.
- **Proration**: each further hit in a string does 8% less (down to 50%) and holds them 6% less (down to
  55%); a string ends after 1.5 s without a hit. The striker sees the count from 3 hits.

## Weight
- Stepping in as it lands: up to +25%; backing off: down to −15%. Out of breath: down to 75%.
- Sounds by where it landed: a crack to the head, a thud to the body, the wind knocked out by a heavy
  to the gut.

## Launcher
- Space + click on the ground: an uppercut (Tenkyaku: skyward kick, Senpu: rising crescent), planted.
  On hit: popped up hard, then held light in the air, helpless, for you to jump up and string. In a fight,
  space waits 0.2 s for a click before it jumps.

## Recovery
- Knocked down: space with a direction rolls out that way; space alone gets up where you lie.

## The sense and the counter
- Anyone winding a strike up at you (player or NPC) is marked: a glint over their head (gold; red for a
  heavy) that tightens as it comes; out of view, a chevron at the screen's edge points round to them.
- Tap guard while a mark's within 0.55 s of landing (and they're within 5.5 blocks): you turn to them,
  their strike is met (a parry, whichever way it comes), and your strike goes straight back as a counter
  (6% breath).
- `/kata spar <count> [skill]` puts a ring of sparring partners on you (they take turns, as a crowd does);
  `/kata spar stop` ends it.

## Ground and guard
- A heavy met on the guard drives the blocker back along its line (and their body shows the shove).
- Squared up (locked on or in a fight), backing straight off is 38% slower (players and NPCs).
- Knocked-down bodies only start getting up once they're lying on something.

## Free flow
- In the thick of a fight (you landed a hit in the last 2.2 s, or someone's winding up at you), a light
  thrown at a fighter up to 7.5 blocks away within ~35° of your look carries you across to them.

## Finishing blows and deaths
- The blow that kills (or knocks out, in a bout) slows the world for both fighters, lands with a heavy
  jolt and calls K.O.; a dead body is sent the way the blow drove it.
- Deaths: no red flash, no tipping over. The one who died is hidden and a body is left in their place
  (dressed as they were), limp from their last pose and flung by the killing blow: a ragdoll that never
  gets up. It lies 16 s, then sinks into the ground over 3 s in a drift of ash. At most 16 bodies at once.
- The warning is on the attacker's nameplate: a bold `!` (`!!` for a heavy), the plate edged gold or red,
  flashing once it's in the counter's window. Out of view: large outlined chevrons at the screen's edge,
  sized to the screen.
