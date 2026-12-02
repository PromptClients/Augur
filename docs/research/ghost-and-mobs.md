# Invisible decoys, mob pushes and rocket boxes (round 15, 0.14.0)

Round 15 went after three gaps: aim assistance that works in front of the player and slowly
(Probe/Decoy only covers the back, within ~100 ms), the push every living mob gives a player on the
client (only players' pushes were modelled), and a public report from 2026-11-29 about rocket
boosts on elytras.

## Probe/Ghost: a decoy nobody can see

Probe/Decoy (0.10.0) shows a kill aura a fake player behind the player's back. Its bound needs a
reaction-time assumption: the player can see the decoy (in third person, on a radar) and the round
must close about 100 ms after the client could first have drawn it. That leaves out:

- auras limited to a field of view in front of the player (they never see a decoy behind it);
- auras and aim assists that rotate slowly (half the error per tick or less: no 12-degree turn
  inside the window);
- mouse-level aim assists, which only act on targets near the crosshair.

The ghost probe puts its fake player **in front** of the player and makes it **invisible**. In
vanilla 1.21.1 an invisible player that wears and holds nothing draws nothing: `LivingEntityRenderer`
skips the model of an entity invisible to the viewer, the name tag is hidden
(`isInvisibleTo`), the shadow and the debug hitbox (F3+B) are skipped for invisible entities, the cape
layer checks invisibility, and the layers that could still draw (held items, armour, arrows stuck in
the body, a shoulder parrot) have nothing to draw. It makes no sound, its tab entry is unlisted, and
the spawn and the invisibility flag go out in one bundle, so the client handles both in the same
task and no frame shows the ghost visible. A human therefore has no information about where it
stands, for as long as it stands there: the probe needs no reaction-time bound.

What clients do with it depends on their target filters. From the source of the 1.21.1 releases
in the client store (read, not run):

| client, module | invisible players targeted by default |
|---|---|
| Meteor 0.5.8 KillAura | yes (no invisibility filter) |
| Meteor Rejects AimAssist | yes (FOV 360 by default) |
| ThunderHack Recode Aura | yes (`IgnoreInvisibleEntities` false; FOV 180 means every direction) |
| ThunderHack Recode AimBot, AimAssist mode | yes (`IgnoreInvis` false) |
| LeavesHack Aura, BlackOut Kill Aura+, WaveXinAddon Kill Aura+ | yes (no filter) |
| LiquidBounce (global Targets setting) | yes (`Invisible` is in the default combat list) |
| Wurst Killaura | yes (`Filter invisible` off by default) |
| Wurst AimAssist | **no** (`Filter invisible` on by default) |

### The round

Every 3-6 s (60-120 movement packets; 1.5-3 s for players an aim check already flagged), when no
other probe is running and the player is on foot in survival or adventure with no screen open:

1. Draw a side angle (35-55 degrees) and a distance (2.2-3.2 blocks). The two mirror spots are
   left and right of the player's yaw at that angle and distance.
2. Both spots must pass the decoy probe's spot test (a free player box, a floor within a block,
   a clear line from the eye to the chest), and both bearings must be at least 30 degrees from
   every other entity within 8 blocks, so a human aiming at something real never comes near
   either. If not, try again half a second later. Nothing so far looks at the coin.
3. A cryptographic coin picks the spot. The ghost (a fresh UUID, a plausible name, an entity id from
   the server's own counter) is sent in a bundle: tab entry, spawn, invisibility flag.
4. Each movement packet, each spot has a zone: its bearing from the player's current position
   plus or minus its box's angular half width and 8 degrees. The round ends when the arc the yaw
   swept since the last packet enters a zone (response +1 or -1 for that side), when the client
   attacks the ghost (the ghost's side), when the player comes within 1.4 blocks of either spot, or
   16 movement packets after the client answered the first ping sent after the spawn (response:
   the net turn since the spawn over the side angle, clipped to [-1, 1]; nothing under 1 degree).
5. The ghost is removed. Attacks on it are cancelled before the server or the other checks see
   them; while it may exist on the client it is also a push candidate in the engine.

The stopping rule treats both spots alike, and a human's camera path does not depend on the coin,
so neither does the response. `x = coin * response` has conditional mean zero for a legitimate
client whatever it does, and Probe/Ghost bets on it (aGRAPA, alpha 10^-6, as Probe/Lag). Because the
round ends before the view comes near the ghost, a human never meets it by chance: no attack
indicator over an empty spot, no click lost to an entity it cannot see.

What it assumes: no legitimate client renders invisible players. Spectators do (the probe skips
them), team mates with `seeFriendlyInvisibles` do (the ghost is never on a team), and ESP, tracer and
"true sight" mods do. Minimap radars that show invisible players would leak it as well.

### Results

**Unit tests.** An aura that turns to every ghost alerts about every 33 rounds (each alert resets the
wealth), one that attacks without turning about as fast, and a 12%-per-tick assist under a hand that
keeps moving the mouse (2.5 degrees of noise per tick) about every 27 rounds. Five camera habits that
ignore the ghost (random walks, a steady drift to one side, wide sweeps, sudden flicks, standing
still), 16 sessions each at alpha 0.05, alarmed in 1 of 80 sessions.

**Bots.** `killaura_nearest` (an aura that rotates to the nearest player in reach, every direction)
was flagged by Probe/Ghost at 74.8 s and 97.7 s in two sessions, before Probe/Decoy (112-130 s) and
with every player probed. `assist_wander` (a weak mouse-level assist, 25-40% of the error, under a hand
that keeps chasing an opponent 6-9 blocks away) matched the ghost's side in 75% of its rounds; at that
rate the test needs about a hundred rounds, more than a 240 s session holds, and it was not flagged.
The first two bot sessions averaged +0.08 on the legit bots' rounds (z = 2.8 over 532 rounds), where
the null says exactly zero. Nothing in the bots reads entities other than their opponent, so a
dedicated run settled it: six legit profiles at three latencies, 240 s, **1,608 rounds: mean
-0.0045 (z = -0.25)**. It was chance.

**Real clients in Windows Sandbox.** Each module on a real 1.21.1 client wandering alone (no opponent,
so the ghosts were the only targets in reach), 300 s, default settings unless noted, with two vanilla
wanderers beside them in each VM:

| client, module | ghost side matched | Probe/Ghost first alert (s after the module was switched on) | other first alerts |
|---|---|---|---|
| Meteor KillAura | 66 of 67 rounds (63 attacks on the ghost) | 120.7 (two alerts) | Simulation/Offset 17.6 s |
| Meteor Rejects AimAssist | 57 of 63 | 197.9 | none (round 11: not caught at default speed) |
| LeavesHack Aura | 64 of 65 (62 attacks) | 123.9 (two) | none |
| BlackOut Kill Aura+ | 63 of 64 (62 attacks) | 123.5 (two) | PacketOrder/Post 14.7 s |
| Wurst Killaura, FOV 120 | 59 of 63 | 182.3 | Simulation/Offset 20.3 s |
| Wurst AimAssist, invisibility filter off | 54 of 59 | 188.0 | none (undetected in every earlier round) |
| Wurst AimAssist, defaults (filters invisible) | 30 of 57 | none | none |
| ThunderHack Aura | 32 of 55 | none | none |
| ThunderHack AimBot, AimAssist mode | 20 of 37 | none | none |

The aura's alerts come about two minutes in because rounds run every 3-6 s and the test needs about
25 responding rounds at alpha 10^-6; rounds before the module was switched on count as nothing. Wurst's
AimAssist with its defaults is the control: it skips invisible entities and its rounds look like a
human's. ThunderHack's Aura only takes targets its ray-trace reaches within 3.1 blocks of the eyes and
responded weakly; its AimBot assist ramps its pull by 0.003 per tick, applied per rendered frame, and
a headless client renders few frames (the same frame-rate caveat as Wurst's assist in round 13).

The six vanilla wanderers in the VMs (364 rounds) averaged +0.081 (z = 2.1), leaning the same way as
the first bot sessions. The wander driver's camera is a seeded random walk that reads no entity, and
the coin over every client in those VMs was balanced (458 to 444), so this looks like chance again;
a further host run of four vanilla clients (two wandering, two in a duel, 420 s) gave 295 rounds at
-0.06 (z = -1.5), and all 659 real-client rounds together average +0.017 (z = 0.5). None of these
clients was alerted.

**Gate.** Probe/Ghost ran on every bot of both gate seeds (its default `mode: always`) without a
single violation, over 5,357 rounds on the seed-1337 bots (mean coin x response +0.008, z = 0.84);
in the 360 s slow-evidence group it caught `killaura_nearest` at 50, 120 and 200 ms (79.3, 147.9,
152.7 s; Probe/Decoy only at 50 ms, 146.9 s), and `assist_wander` stayed below the bar at 71-74%
matched rounds.

## Mob pushes

On the client, `LivingEntity.pushEntities` runs in every living entity's `aiStep`, and on the
client side it looks only for players (`EntityTypeTest.forClass(Player.class)`), of which
`EntitySelector.pushableBy` keeps only the local one. So every cow, villager and zombie the player's
box overlaps pushes it with `Entity.push(Entity)`, the same 0.05-per-tick formula as a player, once
per tick from the mob's own tick. The player's own `pushEntities` on the client looks only for
players, so it adds nothing for mobs. Augur modelled the player case exactly since 0.3.0 and
nothing else: a player standing among villagers or walking through an animal pen was pushed by
something the engine did not have. The harness never had a mob, so it never showed.

Checked in the Paper 1.21.1 bytecode: `Bat` overrides both `doPush` and `pushEntities` with nothing,
`ArmorStand.pushEntities` only looks for minecarts, `Parrot.doPush` skips players, and a vex and the
ender dragon have `noPhysics` set, which `Entity.push` refuses. Iron golems and wardens add
behaviour to `doPush` and then push as usual.

0.14.0 treats every living entity except those five as a pusher, with its registry box (times its
scale attribute; the adult size, so babies only add candidates; slimes and magma cubes at the
largest natural size). A mob pushes once per client tick, from its own `aiStep`: with last tick's
interpolated position if it ticked after the player (the usual order, since mobs join the client's
entity list after the local player), or this tick's if before. Those two are its candidates, and its
share of a crowd's summed push is one of them (a player's share is two pushes: its `aiStep` and
ours). The list of living types comes from the server's own entity classes when the plugin loads; a
config switch (`simulation.mob-pushes`) restores the players-only engine for comparisons.

**Real clients.** A new real-client arena (`--scenario mobs`): a fenced pen with 14 wandering animals,
a hall of nine villagers 0.7 blocks apart with no AI, standing mobs of other sizes (a size-2 slime,
an iron golem, a horse, a baby zombie, a husk), and a parrot and an armor stand. Four vanilla 1.21.1
clients wandered through it for 240 s, teleported into the pen, onto the hall and beside the others,
with every movement packet traced. The same seed was run with the 0.13.0 behaviour
(`--no-mob-pushes`) and with 0.14.0:

| engine | legit clients alerted | ticks predicted | over 0.003 | worst offset | ticks explained by a push |
|---|---|---|---|---|---|
| players only (0.13.0) | **4 of 4** (92-163 Simulation/Offset alerts each, Sprint/Omni) | 19,827 | 548 | 0.079 | 73 |
| mobs push (0.14.0) | 0 of 4 | 19,760 | 2 | 0.016 | 741 |

So up to 0.13.0 a legitimate player walking through an animal pen or a villager hall on a real
server was flagged within seconds. A first version gave mobs the player's candidates (one or two
pushes from either view) and left 27 ticks over the threshold, all with two mobs overlapping; one
push per mob, from one view, brought that to 2.

## A rocket box report (2026-11-29)

A public bypass report against another prediction anticheat ([report #3047](https://github.com/GrimAnticheat/Grim/issues/3047),
2026-11-29, unverified there) describes a client that cancels the rocket's velocity update on an
elytra and then moves anywhere inside the box that anticheat allows around an unboosted glide:
1.68 blocks per tick on both horizontal axes when flying diagonally (41% faster than a rocket can
go), a dead stop in mid-air, or a reversal. Augur never used such a box: the engine applies vanilla's
rocket update (`v += look * 0.1 + (look * 1.5 - v) * 0.5`, with the previous tick's look, once per
rocket attached when the previous tick ended) as a hypothesis, so a boost that did not happen, or one
that went elsewhere, leaves an offset.

The harness bots could not use rockets before: Mineflayer boosts with the current look for a
duration it guesses, while vanilla boosts with the previous tick's look for as long as the server's
rocket entity exists on the client. The bots' physics fork now does what vanilla does, and two
profiles fly with rockets: `legit_rocket` and `fireworkbox` (the report's diagonal box speed and
dead stops).

In a first 150 s session the legit glider fired rockets on 589 of its 1,471 gliding ticks, and every
one was explained (the worst offset 0.0029, under the 0.003 threshold); `fireworkbox` was flagged
by Simulation/Offset in 3.8 s and 3.5 s in two sessions (offsets of 0.03 to 0.9 blocks: the diagonal
box speed and the dead stops both leave the rocket hypothesis). The first legit run also found a bug
in the bot: it sent the rocket's use packet with the previous tick's rotation (UseRotation/Mismatch);
vanilla's use and movement packets carry the same one. In the gate `fireworkbox` was caught in 3.5-4.5 s at every latency on
both seeds, and `legit_rocket` was clean.

## Data

PLAICraft (arXiv 2505.12707, revised 2026-02-18) records multiplayer Minecraft with keyboard and
mouse at millisecond resolution, including BedWars and fights, but logs no game state (no positions,
no other players), so it cannot calibrate aim against targets; only a subset is public. Not used.
