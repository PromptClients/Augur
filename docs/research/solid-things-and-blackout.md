# Solid things, a NaN, and a crystal-PvP addon (round 13, 0.12.0)

Round 12 closed the exemptions for plants, scaffolding, powder snow and bubble columns. Three more
places were left where the movement engine either looked away or could not see what the client
collides with, and two public bypass reports from November 2026 pointed at inputs nobody had
validated. This round closes those, tests a crystal-PvP client addon with about fifty modules, and
explains a long-standing miss (a mouse-level aim assist).

## What the engine still skipped

| place | up to 0.11.0 | 0.12.0 |
|---|---|---|
| trapdoor ladder (an open trapdoor above a ladder facing the same way) | every tick with a trapdoor and any climbable block near the player exempt | simulated: `LivingEntity.onClimbable` checks the trapdoor's `OPEN` and `FACING` against the ladder below |
| shulker box | every tick beside one exempt, open or shut | a closed box is a full cube; only a lid the client may be moving is left out |
| boats and shulkers | not modelled at all: a player standing on a parked boat could not be explained | an exact box once the client's interpolation has finished; a moving one within reach of the tick is left out |

**Trapdoor ladders.** The block table now records each ladder's facing and each open trapdoor's
facing; the climb rule is vanilla's: the feet cell is in the `climbable` tag, or it is an open
trapdoor whose facing equals the facing of a ladder directly below. A trapdoor facing another way is
not climbable, and the unit test checks that the client falls off the top of the ladder there.
FastClimb on a trapdoor ladder, unchecked before, is flagged like on any ladder.

**Shulker boxes.** Without a block entity a shulker box's shape is the full cube, and that is what
the client shows until it is told otherwise. It is told by a block event (`ShulkerBoxBlockEntity`
event 1: the number of players viewing it); from the first one the lid opens by 0.1 per tick, growing
the box by up to half a block toward its facing and pushing entities out of the way (a "shulker high
jump" has been reported publicly). Augur records the block events each client was sent and leaves out
the ticks near a box whose lid may be moving: from the open event until ten client ticks after the
client processed the close (twelve, with margin). A box that was never opened in front of the client
is a cube, including one somebody else holds open while the client joins: vanilla shows that one
shut too.

**Solid entities.** `Entity.collide` gathers entity collisions as well as blocks:
`Level.getEntityCollisions` returns the boxes of entities whose `canBeCollidedWith` is true for the
mover. For a player that is boats (and chest boats) and shulkers; minecarts are not solid to players.
Their boxes now join the block boxes for every hypothesis, but `findSupportingBlock` (friction and
the block under the feet) still sees only blocks, as in vanilla: a player standing on a boat over
grass walks with air's friction. Where the client draws the entity matters, so a box is exact only
when both of Augur's interpolation bounds have converged on the newest position and stayed there for
twelve ticks (a boat interpolates over ten); a shulker also needs its peek at zero for 22 ticks (its
shell closes 0.05 per tick). A boat that moves (players push boats) is a union box, and a tick whose
move could reach it is left out.

One more vanilla detail surfaced while building the real-client arena: a boat pushes the player.
`BoatEntity.tick` calls `pushAwayFrom` on every entity within its box grown by 0.2 blocks sideways
whose feet are not above the boat's bottom, with the same 0.05 push as between players, applied to
the player's next move whichever entity ticks first. That push is now one of the engine's push
candidates. Without it a player walking into a parked boat would have been flagged.

## Scaled opponents

Augur 0.11.0 exempted the player's own movement while its `scale` attribute was not 1, but judged
other players' hitboxes at their unscaled 0.6 by 1.8. A player scaled to 2x is 1.2 wide: a hit on its
near face 2.9 blocks away is legal, and read as a 3.2-block reach to Reach/A and to the reach guard,
which would have refused it. Other entities' boxes now follow their scale, the larger of the old and
new one while the change is in flight. The player's own scaled movement is still exempt.

## Two November 2026 reports

- **NaN steering** ([a public report](https://github.com/GrimAnticheat/Grim/issues/2983), 28 October 2026, with
  [a CC0 Meteor addon](https://github.com/crabs3/horsefly) that flies horses). On 1.21.1 a rider sends its movement inputs in PLAYER_INPUT; the addon sends NaN, which
  passes a check written as `abs(v) > 0.98` (every comparison with NaN is false) and turns the
  prediction's acceleration into NaN. Augur did not read the packet at all (its vehicle checks bound
  the mount's movement whatever the rider pressed). It now flags and refuses any steering input that
  is not a finite number within ±0.98, the largest value a vanilla client sends: its inputs are worth
  at most 1.0 and `LivingEntity.aiStep` damps them by 0.98 before the packet is built
  (**BadPackets/Steer**, the 85th check).
- **Ely Bounce** ([a report](https://github.com/GrimAnticheat/Grim/issues/3038), 22 November 2026, closed as
  working as intended): sprint-jump, open the elytra in the air,
  land, jump again, with the camera pitched down while rising so the player lands sooner. Gliding
  keeps 99% of horizontal speed per tick and every sprint jump adds 0.2, so speed builds up. Every
  input is legal, so the question for Augur is a false positive: the driver's `elybounce` mode
  plays it on real clients (results below).
- **Cobweb breaking** ([another report](https://github.com/GrimAnticheat/Grim/issues/3039) the same week, unverified: break each web on contact, ignore its
  slowdown, pace the digs to stay under break-speed checks, hold packets to fit the ping exchange).
  Augur's `noweb_break` bot (round 7) already plays the correctly timed digs with the web ignored from
  the first dig packet, and is caught: the web stays in both of Augur's views of the client's world
  until the dig finishes, so holding pongs adds no uncertainty about it.

## Why Probe/Aim misses Wurst's AimAssist

Since round 4 the one aim cheat Augur could not catch on a real client was Wurst's AimAssist.
Reading its 1.21.1 source explains it better than "low gain":

- **It aims at the closest point.** Its default target point is the point of the hitbox closest to
  the player's eyes (each eye coordinate clamped into the box). When the eye lines up with the target's
  box along a world axis, that point is straight ahead and a sideways shift of the box does not move it.
- **It has a one-degree dead band.** It adds the angle to the target point, truncated to a whole
  number, to the mouse counts. Below one degree of error it does nothing. Probe/Aim shifts the
  opponent by at most 1.2 degrees, so a probe often stays inside the dead band and gets no response at all (how often depends on how
  closely the assist had converged; not measured).
- **It acts per frame.** Each frame adds a fraction of a degree (0.15 degrees per count at
  sensitivity 0.5), so its pull per tick grows with the frame rate. The headless harness renders few
  frames; a player at 144 FPS runs a several times stronger assist, which Aim/Smooth and a probe would
  see sooner.

Aim/Reaction, the experimental event-locked check meant for this assist, cannot be switched on: on
the 965 real PvP players of round 11 its early response reaches 0.595 at the 99th percentile, above
the 0.27 the assist alone produced. A probe for closest-point assists needs a stimulus that moves the
closest point by more than a degree (a larger shift, or one chosen from the geometry before the coin
is drawn, which keeps the bound): an item for the next round.

## BlackOut

BlackOut ([KassuK1/BlackOut](https://github.com/KassuK1/BlackOut), GPL-3.0) is a Meteor addon for
1.21.1 aimed at crystal PvP and anarchy servers, about fifty modules: Auto Crystal+, Anchor Aura+, Bed
Aura+, Kill Aura+, Offhand+, Surround+, Speed+, Step+, Flight+, Packet Fly, Tick Shift, Strict No Slow,
Ping Spoof, Anti Aim and more. Release 1.0.2 (the `latest` tag, January 2025) builds against Meteor
0.5.8, the version the harness already runs.

Audit: the official release jar (SHA-256 `b75f6d825ec161564c209c33ab688b8b5cdb2f64a94a5acb0e02b4779bc11a0d`)
holds 122 top-level classes, exactly the tag's source files; `jar_audit.py` finds no network code,
process execution or file access (one `Class.forName` checks whether Baritone is installed). It ran
only inside Windows Sandbox, with the monitor on.

Five Windows Sandbox runs (240 s each, one module per client; fighting modules against a vanilla
opponent, movement modules beside two vanilla wanderers), default settings unless noted. Times are
seconds after the module was switched on.

| module (settings) | caught | first alert | what flagged it |
|---|---|---|---|
| Kill Aura+ (defaults: rotations on hit, 0.5 s delay) | yes | 23.5 s | Reach/A, Backtrack/Stale, PacketOrder/Post, KeepSprint/Slowdown, Hitbox/Aim |
| Auto Crystal+ (defaults: instant place and break) | yes | 7.1 s | Place/Exact, Place/Rotation, Place/Reach |
| Offhand+ (its AutoTotem), in crystal PvP | yes | 17.5 s | Inventory/Rotate and /Move, AutoTotem/Reaction (2 ms refills), Probe/Totem |
| Speed+ (Instant, 0.287) | yes | 1.4 s | Simulation/Offset |
| Flight+ (Momentum) | yes | 2.7 s | Simulation/Offset, Timer/* |
| Step+ (2.5 blocks) | yes | 7.8 s | Simulation/Offset, Timer/Clock, Timer/Balance, Timer/Drift (it speeds up the timer to step) |
| Packet Fly | yes | 0.4 s | BadPackets/Position, BadPackets/Teleport |
| Jesus+ (in a pool) | yes | 4.4 s | Simulation/Offset |
| Strict No Slow with Meteor's NoSlow (eating golden apples while walking) | yes | 0.2 s | NoSlow/ItemUse; its same-slot resend after each use is BadPackets/Slot |
| Ping Spoof (keep-alives and pongs held 150 ms), fighting | yes | 6.1 s | Simulation/Offset and Velocity/Horizontal (knockback applied before the ping that precedes it was answered), BadPackets/Transaction |
| Anti Aim (random yaw, pitch 90, server-side), fighting | yes | 0.5 s | Simulation/Offset (keys chosen for the real camera), Hitbox/Aim, Sprint/Omni |
| Sprint+ Rage (sprint in every direction) | no effect | - | it sets the sprint flag before the tick, and 1.21.1's own `tickMovement` clears it again without forward input: nothing changes |
| Tick Shift (50 packets, timer 2) | not exercised, then yes | 5.3 s in the retest | it banks a tick only when no movement packet goes out, and the wandering driver moves the mouse every tick; in the retest below (stand still, then sprint) Timer/Balance |
| Auto Crystal+ with ID prediction, instant break off | not exercised | - | 2 placements in 240 s: against the arena's Resistance opponents its damage stays under its own threshold (Meteor's aura did the same in round 8) |

Every vanilla opponent and wanderer in these runs stayed clean (0 of 10 alerted). The monitor found
nothing BlackOut does beyond Meteor itself: every client with Meteor looks up `meteorclient.com`
(Meteor's own version check, known since round 11), and nothing else is new against the vanilla
clients of the same run.

**Tick Shift retest.** The driver's `stopgo` mode stands completely still for 2-4 s (no key, no mouse
movement, so the vanilla client sends no movement packet at all), then sprints for 2-4 s. Two
clients with Tick Shift (50 and 20 banked packets) and a vanilla client in the same mode: Timer/Balance
alerted on Tick Shift after 5.3 s and 3.7 s; the vanilla client stayed clean. Banked ticks spent in a
burst are the case Timer/Balance was built for (round 3, against TickBase).

## Marlow's Crystal Optimizer

A client-side mod most crystal-PvP servers allow
([Bram1903/MarlowsCrystalOptimizer](https://github.com/Bram1903/MarlowsCrystalOptimizer), MIT,
release 2.0.0 for 1.20.5-1.21.4, SHA-256
`903c8a2d17b1cc667ca1e40948b59e988e75f6182b8a29b973556bdca3ec56c2`): when the player hits an end
crystal it removes the crystal on the client at once, instead of waiting for the server's removal,
so the next placement can follow sooner. Crystal timing checks (AutoCrystal/Timing, Place/*) look at
exactly that loop, so it is a false-positive test. Its only network code is an update checker
(GitHub and Modrinth APIs), which has no network in the sandbox.

Two clients with the mod played crystal PvP against vanilla opponents in Windows Sandbox for 240 s
(28 and 38 crystals placed, 9 and 11 crystals hit): no alert, and the monitor verdict was clean (the
update checker found no network).

## Data

No new public PvP data with inputs and targets turned up. Two leads: `OpenBlock-Team/Nyvex-Minecraft-Bedwars-20fps`
(Hugging Face, October 2026, CC BY-NC 4.0, gated by a terms click) is Bed Wars video in tar packs,
which would need a frame-to-input pipeline before it could calibrate anything; the November 2026
uploads are skins, logs, frames and agent trajectories.
