# Fitts's law, scaled players and a sealed client store (round 14, 0.13.0)

Round 14 added a check from a different kind of evidence (how far a hand has to travel inside an
inventory screen), closed the last attribute-sized exemption in the movement engine (the player's own
`scale`), changed how third-party clients reach the test machine, and ran three new open-source
client releases in Windows Sandbox.

## Inventory/Fitts: stealers that look human

Augur already caught stealers that click faster than a screen can be read (ChestStealer/Reaction),
dump several item types in one frame (ChestStealer/Burst), or move a slot on every single tick
(Inventory/ClickSpeed). The public clients answered with "humanised" modes: one waits a random 2-4
ticks between clicks and picks slots in a random order, another sleeps 100 ms plus a random part. At
that pace nothing above fires, and the delays look as irregular as a hand.

What they do not do is take longer to reach a slot that is further away. Fitts's law describes aimed
movements of a hand: the time to hit a target of width W at distance D grows with
log2(D/W + 1), the "index of difficulty" in bits. A server sees an inventory click as a slot id and
an arrival time, and the screen layouts are fixed, so it knows how far the cursor travelled between
two clicks.

**Real players.** OpenAI's VPT contractor recordings have the cursor position, the buttons and the
GUI state on every tick. `test-harness/human-data/fitts_vpt.py` snaps every GUI click to the nearest
slot centre of the common 176-pixel screens (player inventory, crafting table, furnace, three-row
chest; their inventory parts coincide) and pairs it with the previous click on another slot of the
same screen:

| difficulty (bits) | moves | p10 | median | p90 |
|---|---:|---:|---:|---:|
| 0-1.3 (adjacent slots) | 2,179 | 245 ms | 397 ms | 897 ms |
| 1.3-2.0 | 1,679 | 301 ms | 544 ms | 1,079 ms |
| 2.0-2.6 | 3,309 | 403 ms | 644 ms | 1,113 ms |
| 2.6-3.2 | 2,876 | 495 ms | 744 ms | 1,236 ms |
| 3.2+ (across the screen) | 707 | 518 ms | 751 ms | 1,244 ms |

1,110 episodes, 10,750 moves; the pooled slope is 150 ms per bit (standard error 3.5). The
recordings are survival play (crafting, smelting), slower than looting a chest in a fight, but the
law is a property of the hand, and a faster hand keeps it with a smaller slope.

**The statistic.** For two consecutive moves whose difficulty differs by at least 0.75 bits,
y = sign(dID) * dT / (150 ms * |dID|), clipped to [-1, 1]. A hand gives a positive mean (0.41 over all
players; 0.21 for the lowest of the 22 players with 50 or more judged moves, a slow and noisy hand at
93 ms per bit); a delay that ignores distance gives 0, whatever its spread. Inventory/Fitts bets on
the mean being below 0.15 with Augur's anytime-valid betting martingale (the aGRAPA bets shrink while
the evidence goes the other way, so a hand never builds up the wealth an alert needs). An alert needs
the wealth to reach 10^4 (alpha 1e-4).

| tested on | judged moves | result |
|---|---:|---|
| VPT, every player (1,110 episodes, replayed through the check) | 2,885 | no alert; highest log-wealth 1.5 of the 9.2 needed |
| modelled fast hands (unit test: 120 ms + 90 ms/bit, log-normal noise; 20 seeds x 60 chests) | - | no alert |
| random 100-200 ms, random order (simulated) | about 110 to alert | caught |
| random 2-4 ticks (unit test, 10 seeds) | - | 10/10 caught, 30 chests or fewer on average |
| harness bots (240 s sessions, scattered loot chests, three latency phases) | about 110 at the alert | `stealer_tick` (random 2-4 ticks, random order) caught at 90-146 s, `stealer_ms` (100 ms + random 0-100 ms, slot order) at 83-98 s, in every phase; `legit_fitts` (real players' move times), `legit_loot` and `legit_inv` never alerted (0/24 legit sessions). The first run found the Inventory/ClickSpeed false positive below |
| real clients in Windows Sandbox, 300 s, one scattered loot chest each (`r14-stealers.json`) | 95-112 at the alert | all four caught by Inventory/Fitts: ThunderHack ChestStealer (100 ms + random) about 70 s after it was switched on, Meteor's auto-steal at its defaults (20 ms + random 0-50 ms) about 160 s, Meteor "humanised" (120 ms + random 0-100 ms, 250 ms before the first click) 209 s, Wurst AutoSteal (100 ms) about 240 s; mean y at the alert -0.01 to 0.00. ChestStealer/Reaction had already caught three of them (29-75 s); the humanised Meteor setting only Inventory/Fitts caught. Two vanilla looters clicking at real players' pace (380 and 337 clicks, 52 chests): no violation of any check |

**What it assumes.** Every click it judges was aimed by a hand moving the cursor. Clicks within 20 ms
(shift + double-click, drags; all sent in one frame) are not moves, and pauses over a second are not
movement times. Screens Augur has no layout for (anvils, villagers, plugin menus with their own
shapes) are ignored. Inventory sorters that click at a fixed pace (sorting mods with an interval
between clicks) are automation in this sense and can alert. A stealer that adds a delay proportional
to log2(distance) would pass; it then also gives up most of its speed.

## The player's own scale

Since 1.20.5 the `scale` attribute resizes a player: `LivingEntity.getDimensions` multiplies the
width, height and eye height of every pose (float arithmetic, `EntityDimensions.scale`), and
`makeBoundingBox` halves the float width. Nothing else in the movement code depends on it: step
height, jump strength, speed and gravity are attributes of their own. `Entity.refreshDimensions`
never moves a player after a size change (it skips players and runs only on the server).

Up to 0.12.0 every tick of a player whose scale was not 1 was exempt. On a server that resizes
players (size plugins, minigames, the `/attribute` command) a movement cheat was unchecked for as
long as the scale held. Now the simulator takes the scale per tick and uses scaled boxes for
collision, fluids, poses (a half-size player walks upright through a one-block gap), the supporting
block, the sneak edge, honey and the player pushes; only the ticks of a change still in flight (old
and new scale both possible) and the first tick after it are exempt. That last tick was found by a
real client: `LivingEntity.tick` calls `aiStep` (the move) before `refreshDirtyAttributes` (which calls
`refreshDimensions`), so the client moves one more tick with its old box after the attribute packet. A
client the server shrank from 1.6x to 0.6x ran into a wall that only its old box reached, and the
engine, already at 0.6x, missed it by 0.095 blocks. Reach, the reach guard, the attack geometry, placement and
dig geometry and the aim checks use the scaled eye height. Unit tests walk scaled clients through
walls, steps, pillars and a low tunnel (0.5x, 0.75x, 1.5x, 2x), and a control run with the engine at
the wrong size mispredicts.

Real clients (`--scenario scale`: five wandering vanilla clients at 0.5x and 0.75x on the obstacle
course, 1.5x and 2x among trapdoor ladders, shulker boxes and boats, and one the server resized every
12 s): the first run, 300 s, 32,245 movement packets, had no violation at all. A second run with every
prediction traced (180 s) predicted 19,113 ticks and left 5.8% out (idle packets without a position,
teleports and their grace ticks, a 2x box teleported against a wall), three of them for a scale
change; five ticks were over the 0.003 threshold, none near an alert: the 0.095 one at the 1.6x-to-0.6x
change above, the end of the join grace on that client (0.046) and two at 2x right before a teleport
while falling among the boats (0.006 and 0.004). After the fix (the changing client now resized every 6 s, 30 commands): 19,208 predicted ticks, 5.5% left out (24 of them scale-change ticks on the changing client, one each on the others at their first resize), one tick over the threshold and no alert. That tick (0.081) came after the changing client grew while touching a ladder wall: vanilla never moves a player out after a resize, so its box started inside the wall (`embedded`, left out), and after the re-anchor the engine had lost the climb the client was still in.

## A sealed store for third-party clients

The user noticed client downloads disappearing and suspected Windows Defender. Its history on this
machine showed what it had removed: only Vape loader downloads and files built from it, and one test
DLL of an unrelated tool. None of the open-source releases the harness runs had been touched. The
store changed anyway, so that a test client never sits on the host as something runnable:

- `client/vault.py`: a client jar is kept only as `<name>.jar.vault`, the jar XORed with a SHAKE-256
  keystream behind a JSON header (name, size, SHA-256, source, tag, licence). It is not secrecy (the
  key is in the file); it makes the file inert at rest: no launcher or mod loader can load it, and an
  antivirus signature cannot match it. On the host a vault is only ever decrypted in memory
  (`vault.py audit`, `jar_audit.py`); writing a plain jar is refused outside Windows Sandbox.
- `client/sandbox/fetch_in_sandbox.py`: downloads happen in a Windows Sandbox VM with a network
  adapter, which runs nothing it downloads. Each file is pinned beforehand by its release's own
  metadata (`--pin owner/repo tag asset dest` reads the size and SHA-256 digest GitHub publishes), the
  VM fetches it from release hosts only, checks size and hash, and hands back the sealed copy; the
  host checks it again in memory before filing it.
- The test VM (`run_in_sandbox.py`) stages vaults and unseals them inside before the clients start.
- Defender inside Windows Sandbox: the scripts switch real-time, behaviour and cloud protection off
  and sample submission to "never", and ask for an on-demand verdict with remediation disabled. On
  this Windows 11 24H2 machine Defender's service does not run inside Windows Sandbox at all (no
  engine, no signatures), so there is nothing to switch off and no verdict; the status is recorded with
  every run.

The 30 plain client jars already on the host (built or downloaded in earlier rounds) were sealed and
removed.

## New clients

All three are official GitHub releases, pinned by GitHub's digest, fetched and sealed in the VM,
audited in memory (`jar_audit.py`) and cross-checked against their source at the release tag.

| client | licence | audit | modules run |
|---|---|---|---|
| LeavesHack 1.11.0 (Meteor addon, the last 1.21.1 build) | AGPL-3.0 | 71/71 jar classes have a source file at the tag; reflection on Baritone/Litematica; an AutoLogin that reads the session (for the user name); no network | Aura, FireworkElytraFly (default "durability" mode), AutoCrystal, AutoAnchor, NukerPlus, scaffold+, AutoArmorPlus |
| WaveXinAddon 1.8.0 for 1.21.1 | GPL-3.0 | every jar class has a source file at v1.8.0; an update check against GitHub and three GitHub proxy mirrors (version information only); one IP literal, the target server in AutoLogin's allowlist; passwords kept with Windows DPAPI | Better Elytra Fly. Its KillAura+ is locked behind a redeem code (a local licence file) and was not used. |
| HCsCR 2.1.14 (crystal and anchor optimizer) | Apache-2.0 | 24 classes, no network | legit, crystal PvP |

Results (Windows Sandbox, default settings, 240 s each, legit vanilla opponents and wanderers beside
them; times from the module being switched on):

| module | first alert | also |
|---|---|---|
| LeavesHack Aura (range 3.5, rotations, silent switch) | KeepSprint/Slowdown, 29.1 s | Reach/A, Aim/Sensitivity, Aim/Smooth, Aim/Linear, TriggerBot/Latency, Probe/Decoy |
| LeavesHack AutoCrystal | Inventory/Rotate, 2.2 s | Inventory/Move and /Action, Place/Exact, Place/Rotation, ActionOrder/Tick, Reach/A |
| LeavesHack AutoAnchor | BadPackets/Slot, 0.5 s | Place/Exact, ActionOrder/Tick |
| LeavesHack FireworkElytraFly, durability mode | Inventory/Rotate, 37.4 s (25.6 s while sprint-jumping) | Inventory/Move, /Action, /Instant, UseRotation/Mismatch, HotbarMacro/Interact, Simulation/Offset (thousands) |
| LeavesHack scaffold+ | BadPackets/Slot, 18.7 s | Place/Exact, Place/Rotation, PacketOrder/Post, ActionOrder/Tick |
| LeavesHack AutoArmorPlus | Inventory/Instant, 0.7 s | |
| LeavesHack Nuker+ with PacketMine+ (it refuses to run without it) | Dig/Sequence, 5.1 s | (202 alerts in 180 s), PacketOrder/Post |
| WaveXin Better Elytra Fly (defaults: 1.8 blocks per tick control flight) | Simulation/Offset, 0.6 s | (4,740 alerts in 240 s) |
| WaveXin Better Elytra Fly at 1.0 blocks per tick | Simulation/Offset, 0.9 s | |
| HCsCR 2.1.14 (legit), crystal PvP, two clients | none | 7,073 movement packets, no violation of any check; monitor verdict CLEAN |

The monitor saw nothing from LeavesHack itself (Meteor's own `meteorclient.com` request only); the
vanilla opponents and wanderers had no alert (sub-threshold only: three Simulation/Offset ticks for
the opponent beside the exploding anchors, one Timer/Balance).

**LeavesHack's FireworkElytraFly** in its default mode keeps a chestplate on and, every three ticks,
moves the elytra into the chest slot with three inventory clicks, sends START_FALL_FLYING, fires a
rocket and swaps the chestplate back (the elytra loses no durability), sends an extra full position
packet with its own rotation each tick, and holds the player in the air with a fixed fall speed when
no key is pressed.

**HCsCR** (and, by its own description, other anchor optimizers) also removes the player's collision
with a respawn anchor or bed it detonates, until the server's block update arrives. A player who walks
into that space within the round trip is somewhere the server still has a block. Augur does not
model this yet (see limitations).

## Other research

No new public bypass reports since round 13's (the newest, an elytra firework uncertainty box, was
already covered in 0.11.0). LiquidBounce still publishes no release jars (only its own launcher), so
its stealer and fake-lag modules were modelled from its documentation (a 2-4 tick ClickDelay, a
random or distance-sorted slot order, a "miss chance").
