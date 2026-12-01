# Real clients: vanilla and open-source cheat clients against Augur

Until 0.3.0 every session in the harness was a Mineflayer bot. Bots are close to vanilla but not
the same program: prismarine physics, their own packet order, their own handling of teleports and
chunk loading. Round 4 adds real Minecraft 1.21.1 clients to the test bench, running headless on
the same machine as the test server, and drives them with recorded or scripted input. Real
vanilla showed seven classes of false positives the bots never could, and two open-source cheat
clients gave a detection table for real modules.

## The real-client runner

`test-harness/real_clients.py` starts the harness's Paper server and any number of clients:

- **The game.** Fabric 1.21.1 launched by [HeadlessMC](https://github.com/headlesshq/headlessmc)
  2.10.0 (`-lwjgl`: LWJGL calls are stubbed, nothing renders), offline accounts, one HeadlessMC
  working directory per client. Everything is downloaded from Mojang and Fabric by the launcher.
- **The input driver** (`test-harness/client/driver`, a small Fabric mod) presses keys and moves
  the mouse the way hardware does. Key states are set before vanilla reads them, clicks are
  `timesPressed` increments, and mouse movement is whole sensor counts fed into the real mouse
  pipeline (`Mouse.cursorDeltaX/Y`, scaled by the sensitivity option). It sends no packets of its
  own and refuses to drive anything unless the server is a loopback address. Modes:
  - `replay`: inputs recorded from real players (VPT): keys, raw mouse counts, clicks, hotbar;
  - `fight`: a duel with a human-like hand (reaction 150–250 ms, partial correction per tick,
    tremor, the recorded players' click timing);
  - `wander`: random walking, sprinting, jumping, sneaking and turning on an obstacle course
    (stairs, slabs, a ladder, steps, a gap);
  - `approach`, `clickonly`, `aimonly`: parts of `fight`, to leave aim or clicks to a third-party
    module.
- **Ground truth.** The driver writes every packet the client sends and every teleport, velocity,
  block update and ping it applies, with timestamps and per-tick state
  (`results/real-clients/<name>.trace`). With `--sim-trace` Augur logs its own prediction for every
  movement packet; `analyze_real_clients.py` lines the two up around each violation.
- **Teleports.** Every 20 s each client is teleported (relative, absolute position, absolute
  position and rotation), because plugins do that constantly on real servers.

```bash
cd test-harness
python real_clients.py --accept-eula --scenario duel,wander,crowd,replay --duration 180
python real_clients.py --accept-eula --scenario "" --third-party thirdparty/wurst-combat.json
```

Twelve clients plus the server overload a 16-thread machine (see Timer/Balance below); runs use
eight at most.

## What real vanilla exposed

All seven classes are fixed in 0.4.0, each with a regression test that reproduces the client trace
with the vanilla-exact simulator standing in for the client. Before the fixes the tests reproduce
the real offsets to four digits (0.0353 vs 0.03527, 0.26760 vs 0.2676).

| what happened | why it flagged | fix |
|---|---|---|
| The player turned after its last movement packet, then got teleported | Vanilla answers a teleport with its new rotation, but its next packet compares with the last *regular* packet, so it repeats that rotation: BadPackets/DuplicateRotation | After a teleport answer, duplicates are judged against the last regular rotation |
| Teleported while sprinting | A teleport zeroes velocity but leaves `onGround` alone; the next tick still accelerates on the ground, and its zero vertical movement then leaves the player airborne for one tick of air friction. Augur took `onGround=false` from the answer: Simulation/Offset 0.035 | Keep the previous ground state; also try the other one in the first tick |
| Relative teleports (`/tp ~ ~ ~`, many plugins) | Relative axes keep the client's velocity; Augur zeroed it | Velocity kept per relative axis (the teleport packet's flags) |
| Falling into a ladder with jump held | Jump made no difference that tick, but `travel` then set the 0.2 climb from the new position, for the next tick. Augur kept the first tied hypothesis (no jump): Simulation/Offset 0.268 | A hidden start state: the next tick may start from the climb |
| Eight players teleported onto one spot | Every overlapping player pushes, twice per tick (both aiSteps); the pushes add up. Augur tried each pusher's candidates alone | Summed most-likely pushes first; for crowds whose rendered positions are uncertain, the needed push clamped to the bounds of the summed pushes |
| Building while standing still | An idle player sends no movement packet in the placement tick; by the next one (up to a second later) the server has placed the block, which then sits in front of the old view ray: Place/Rotation "through-block", up to 27 alerts per session | The placement is judged when it arrives, against the world before it |
| An overloaded server (12 clients on one PC) | The netty thread that reads a player's packets also stamps the pings it encodes. When it falls behind, both stamps move together, the RTT hides the backlog, and its drain looks like a burst of banked ticks: Timer/Balance alerts on 11 of 12 clients | Ping times from the main thread's creation of the ping; the RTT spread covers every answer either median used; a 60-move warm-up after joins and teleports |

The traces also confirmed that Augur's own cost is small: in steady state 40–54 µs per movement
packet (worst 1–2 ms), 0.6–0.9% of one core for eight players. The first minute after start-up is
far more expensive (JIT compilation, first chunk parsing: single packets up to 0.8 s), which is
exactly the kind of netty stall the Timer/Balance fix absorbs. `performance-log: true` prints these
numbers every 30 s.

## Round 5: water and lava

0.5.0 predicts fluid ticks instead of exempting them, so the swim scenario puts four real clients
in a pool arena: still water three deep, a stream and a waterfall of flowing water, waterlogged
slabs, kelp, a ladder under water, a lava pool. One client wears Depth Strider III boots and one has
Dolphin's Grace. They swim, dive (sprint under water), sink (sneak), rise (jump), steer with the
pitch, walk out and fall back in, every 20 s teleported. The driver logs vanilla's own fluid state
each tick next to Augur's per-tick prediction.

| run | clients | violations | alerts |
|---|---|---|---|
| first model | 4 swimmers, 35 s (aborted) | 10+ in seconds | yes |
| + mid-air swim-up | 4, 180 s | 60 | 1 (GroundSpoof) |
| + in-move water push, crawl slowdown, ground tie-break | 4, 180 s | 4 | 0 |
| + alternative end states, self-flag overwrite, edge rescan | 4 swimmers + 2 duelists, 300 s | 6 (all on the Depth Strider client) | **0** |

What the traces showed, each now in the model:

| what vanilla did | why the first model disagreed |
|---|---|
| Held jump in mid-air swims up 0.04 | the search only tried a jump on the ground (an air jump is impossible on land) |
| Stepping or falling into water pushes in the same tick | `LivingEntity.fall`, called inside `Entity.move`, re-runs the water check at the new position when the tick did not start in water |
| A swimmer leaving the water still has the swimming pose for a tick, which counts as crawling and slows like sneaking | the land tick ignored the pose |
| Resting on the pool floor while swimming down and floating with no vertical speed end at the same position, but only one is on the ground (and Depth Strider halves off the ground) | the tie went to the first hypothesis found; ties now prefer the ground state the client reports |
| Pressing into a lava pool's corner triggers the 0.3 jump out of liquid, not pressing does not; the position is the same | the next tick needs the other velocity; fluid ticks now keep a second fitting end state |
| The server's copy of the player's shared flags (sent when its own swimming state changes) overwrites the client's sprint and swimming bits for a tick, without any packet back | the sprint state at `baseTick` was taken from the client's packets only |
| After a push from another player, the velocity estimate carried a small error for many ticks, which flipped vanilla's 0.003 negligible-velocity cutoff on landing | the unexplained remainder of a push-explained tick is now carried into the velocity |
| A swimmer standing in the spawn crowd took the duelists' hits while being pushed | Velocity/Horizontal's own knockback fit does not model pushes (92-97% of the expected knockback); it now defers to the engine when the strict prediction explained the tick with the knockback |

Cell by cell, the engine's water surface heights and flow vectors matched the client's for all
554 water cells the four swimmers touched. Holding jump in still water, real clients settle at a
velocity of exactly 0.135 blocks per tick, which `FluidTest` now checks.

**Final runs with all fixes** (six clients per run; eight overloaded this machine's memory,
see below): duel + crowd, replays of four recorded players + two wanderers, four swimmers + duel:
**0 of 18 legit clients alerted**, 9 sub-threshold violations in 54 client-minutes. The run just
before the Velocity fix had 1 of 6 (that swimmer). Recording all clients of one run and replaying
the recordings ([recorder.md](../recorder.md)) reproduced every live non-movement violation
exactly (the same four Velocity/Horizontal violations on the same client, nothing else).
Augur's cost with four of six players in water: 90-100 µs per movement packet in steady state,
1.2% of one core (40-54 µs on land in round 4; fluid ticks search every fitting hypothesis).

With eight clients, about 10 GB of memory already in use by other programs and 40 GB in the
machine, the server fell up to 11 s behind; three legit clients then got Timer/Balance alerts at
round trips of 1-2.5 s. That is an overloaded test machine, not a network a real server sees.

The 6 remaining violations of the earlier 300 s run (no alerts) are: one 0.096 offset after a teleport into unloaded chunks
(the re-anchored velocity was the raw movement, a pre-existing estimate), one tick of Timer/Balance,
and four small offsets on the Depth Strider client.

## Open-source cheat clients

Official open-source releases, built from their release tags (`client/build_thirdparty.py`), run
in the same headless client against the localhost server only, with default settings. Each module
played 90–120 s, combat modules against a legit real-client opponent. Every opponent stayed clean.

**Wurst 7.51.2 for 1.21.1** (`v7.51.2-MC1.21.1`):

| module | caught | first alert | time |
|---|---|---|---|
| Killaura | yes | Reach/A (then Aim/Snap, Aim/Sensitivity, Hitbox/Aim, Backtrack/Stale, Simulation/Offset) | 0.9 s |
| KillauraLegit | yes | Reach/A, TriggerBot/Latency | 9.4 s |
| TriggerBot | yes | TriggerBot/Latency | 27.9 s |
| Reach | yes | Reach/A (block reach: Dig/Geometry) | 0.4 s |
| Criticals | yes | GroundSpoof/NoGround (then Simulation/Offset, Timer/Clock) | 10.3 s |
| AntiKnockback | yes | Simulation/Offset, Velocity/Horizontal | 8.7 s |
| Flight | yes | Simulation/Offset | 0.9 s |
| HighJump + NoFall | yes | Simulation/Offset | 0.8 s |
| HighJump + Glide | yes | Simulation/Offset | 1.2 s |
| BunnyHop | yes | Simulation/Offset | 4.7 s |
| SpeedHack | yes | Simulation/Offset | 5.2 s |
| Timer | yes | Timer/Clock, Timer/Balance | 5.8 s |
| Spider | yes | Simulation/Offset | 18.9 s |
| Step (Simple mode) | yes | Simulation/Offset | 42.8 s (the wandering player rarely meets a step) |
| SpeedNuker | yes | FastBreak/Ticks | 0.4 s |
| Nuker | yes | Dig/Sequence | 4.2 s |
| AimAssist | **no** | - | - |
| Step (default Legit mode) | no | - | it only auto-jumps, like vanilla auto-jump |
| FastPlace | no | - | the replayed builder never holds right-click for the 40 ticks FastPlace needs |

**AimAssist** is the interesting miss. It feeds whole *degrees* into the mouse counts, so at
sensitivity 0.5 it closes only ~15% of the error per tick: a low-gain pursuit with no dead time,
every rotation on the sensitivity grid, no snaps. Aim/Smooth fits one regression over all ticks,
and that smeared response looks like a slightly early human (the harness's legit bots already
reach 0.57 on its same-tick term). What does separate it is the dead time after an unpredictable
change. Locked to the target reversing its strafe, a hand's rotation speed has not changed one or
two ticks later; the assist's has. 0.4.0 ships that measurement as **Aim/Reaction**,
*experimental and off by default*: in 150 s of real fights it found only 5–10 clean reversals per
player, and the values so far are

| client | reversals | early response (ticks 0–1) | t |
|---|---|---|---|
| Wurst AimAssist + human aim | 10 | 1.32 | 7.9 |
| Wurst AimAssist alone | 10 | 0.27 | 0.6 |
| four legit real clients | 5–10 each | −0.74 to −0.03 | ≤ −0.07 |

Promising, not calibrated: it needs longer fights and more reversals before it can alert.

**Meteor Client 0.5.8 for 1.21.1** (`v0.5.8`) did not start headless in round 4: its font scan,
its click-GUI icon atlas and its HUD layout read fonts and images through STB, which HeadlessMC's
LWJGL stub turns into no-ops. Since round 5 the input driver carries four small compatibility
mixins for Meteor only (`@Pseudo`, inert without it): skip the font scan and the icon atlas, and
default Meteor's and its HUD's "custom font" to off, so text uses vanilla's renderer. No module
or setting that affects play is changed. Default settings, localhost only, 150 s each, combat
modules against a legit real-client opponent (8 clients; a 10-client run overloaded the machine
and gave one legit opponent a Timer/Balance alert at round trips of 0.5–2.5 s, the known overload
pattern):

| module | caught | first alert | time |
|---|---|---|---|
| Jesus (Solid, default) | yes | Simulation/Offset (`jesus`) | 18 s after reaching the pool |
| Jesus (Bob) | yes | Simulation/Offset (fluid prediction) | 11 s after reaching the pool |
| Speed (Vanilla mode, default) | yes | Simulation/Offset | 0.8 s |
| Flight | yes | Simulation/Offset | 0.7 s |
| NoFall (with HighJump) | yes | GroundSpoof/NoFall | 14 s |
| Step | yes | Simulation/Offset | (10-client run) |
| KillAura | yes | Simulation/Offset, Reach/A, Aim/Sensitivity, Aim/Snap | 4.8 s after the arena start |
| Velocity | yes | Simulation/Offset, Velocity/Horizontal | 11.7 s |
| Criticals | yes | Simulation/Offset, Timer/Clock, Reach/A | 12.7 s |
| AutoClicker | yes | PacketOrder/Post | 12.2 s after the arena start |
| Spider | **no** | - | one sub-threshold violation in 150 s: the wandering client rarely pressed into a plain wall |

All four legit opponents stayed clean. Both Jesus modes were invisible to Augur before 0.5.0,
because every tick in water was exempt.

## Round 6: the probes against real clients

Round 6 (0.6.0) added randomized probes ([beyond-simulation.md](beyond-simulation.md)). Their
false-positive bound needs no calibration, but whether they *catch* anything had to be shown on
real clients, and whether they disturb anything on real legit clients too.

**X-ray mining: Baritone 1.11.3.** Baritone's `#mine <ore>` walks to every ore it knows from the
loaded chunks, including ones behind rock: to a server that is X-ray mining. The official
release jar (SHA-256 checked against the digest GitHub publishes) ran in two real clients in a
49 x 40 x 49 block of deepslate with 30 real diamond ores, one with default settings and one with
`legitMine true` (it only mines ores it has seen), commands sent two minutes after joining so the
rock existed first.

| client | result | Probe/Ore |
|---|---|---|
| Baritone `#mine deepslate_diamond_ore` | **caught** after 2.8 minutes of mining | 8 sent decoys reached and 1 shadow (base rate: 10% sent), log-ratio 14.5 of 13.8; again later at 10 sent, 4 shadow |
| Baritone with `legitMine` | clean | no decoy reached |

The first attempts taught the probe two things. Decoys passed on the way count *for* the player,
so in a small built block of stone (ten times as dense as natural terrain per rock block) the
incidental shadows swamped the signal; decoy density now follows each column's hidden rock. And
only a dig that opens one of a decoy's faces exposes it (an edge or corner neighbour does not), so
only those trigger the turn-back and count.

**Aim: real kill auras.** Each cheat client fought a legit real-client opponent (the `fight`
mode, 150-250 ms visuomotor delay) for six minutes.

| client | Probe/Aim | other checks |
|---|---|---|
| Meteor 0.5.8 KillAura | **caught**: first alert after 169 probes (about 40 s of probing), then twice more; response gain 0.30 shifts | Reach/A (14.5 s), Aim/Sensitivity, Simulation/Offset (its silent rotations have no movement correction) |
| Wurst 7.51.2 AimAssist | not separated: gain 0.08 +- 0.08 over 1,200 probes | (the 15%-per-tick mouse-level assist barely moves within the probe window) |
| Wurst KillauraLegit | not tested: it sent no attack in this run (round 4: caught in 9.4 s) | - |

**Legit real clients under the probes.** Every legit real client stayed below the alert line:
the two duel clients of the mining runs went through 920-1,560 probes each, the three opponents
above through 1,040-1,340, all with negative log-wealth, and no legit real client alerted on any
check (0 of 6 across both runs).

## Round 7: mounts, and a new client behind a network jail

**Mounts.** The vehicle checks (Vehicle/Speed, Vehicle/Fly, and BoatFly/Gravity, which had never
run on a live server before 0.7.0) were built against real vanilla clients riding with real keys
(`thirdparty/ride-legit.json`, `--animals`, the driver's `ride` mode). The first model was wrong in
four ways that only real clients showed, each confirmed in the decompiled 1.21.1 code:

- the client multiplies a mob it controls by 0.98 before every `travel`
  (`LivingEntity.tickMovement`: `canMoveVoluntarily()` is false on the client), so airborne
  mounts fall by `(dy - 0.08) * 0.98 * 0.98`, not `* 0.98`;
- Y is resolved before X and Z, so the first tick walking off an edge keeps `dy = 0` and vanilla
  still counts it as on the ground (the downward move was stopped by the block under the start
  position), and a mount landing beside a fence post collides with the post and slides off it in
  the same tick: supports count under the start and the end footprint;
- 1.21's step-up lifts the box to a collision top found anywhere in the swept box and does not drop
  it again, so a mount can end a step level with a fence post's top over air;
- the slipperiness comes from the supporting block (`getVelocityAffectingPos`), which at a slab
  or ledge edge is not the block under the mount's centre.

Plus two packet details: a START_RIDING_JUMP with power 0 (a tapped key) or below still jumps at
strength 0.4, and the jump runs in the mount's next tick that starts on the ground, because the
client sets the jump strength while ticking the rider, after the mount.

| client (seconds riding) | result |
|---|---|
| vanilla horse, donkey, camel, pig, boat (180 s each, final build) | **clean, no vehicle violation at all**: 3,400 judged moves each on the horse, donkey and camel, 2,000 on the pig; the largest excess over the bound was 0.0 on every mount (the bound is reached exactly, never passed) |
| Meteor 0.5.8 EntitySpeed on a horse | **caught** (Vehicle/Speed, 24.6 s after activation: its 10 m/s is below a fast horse's ground speed, so it shows in the air) |
| Meteor 0.5.8 EntitySpeed on a pig | **caught** (Vehicle/Speed, 13.2 s) |
| Meteor 0.5.8 BoatFly | **caught** (BoatFly/Gravity, 3.3 s) |
| Wurst 7.51.2 BoatFly | **caught** (BoatFly/Gravity, 4.8 s) |

Two harness problems turned up on the way: the server ran with `spawn-animals=false`, which makes
vanilla discard every animal each tick (the first "clean" legit riders were never mounted), and
Wurst keeps its switched-on hacks between runs (`wurst/enabled-hacks.json`), so a later `.t`
command switched BoatFly *off*. The runner now starts every client with its modules off.

**A new client: ThunderHack Recode.** Round 3 read ThunderHack's bypass modes from source; this round
ran them. Checks before anything was built or launched:

1. **Pinned source**: commit `49c76bc` of github.com/Pan4ur/ThunderHack-Recode (main, 2024-11-06,
   mod version 1.7, Minecraft `~1.21`, so it loads on 1.21.1).
2. **Build scripts**: Fabric Loom, Orbit from Meteor's Maven, Netty's proxy codecs from Maven
   Central (bundled), Baritone compile-only; nothing else runs at build time. The repo's
   `gradle-wrapper.jar` matches the checksum Gradle publishes for its 8.1.1 wrapper; the Gradle 8.8
   distribution it fetches is pinned to Gradle's published SHA-256 before the first run.
3. **Binaries in the repo**: prebuilt `discord-rpc` native libraries (Windows, Linux, macOS) loaded
   through JNA for Discord Rich Presence. They cannot be checked against source, so they are
   deleted before the build; the built jar has no native code and no nested jars.
4. **Source audit** (every outbound URL, process launch, class loading, native loading, session
   and file access): a telemetry POST of the *username* to `api.thunderhack.net` every 90 s (on by
   default), GETs of capes, configs, a version file and a team list from raw.githubusercontent.com,
   GitHub API calls for its credits screen, a Google Translate chat translator, `catfact.ninja`;
   process launches only for desktop notifications on macOS (`osascript`) and Linux (`notify-send`);
   the updater only opens a browser link. No access to session tokens, launcher account files,
   browser or Discord stores, no encoded payloads, no runtime class definition.
5. **Network jail** (`--netjail`): every client JVM's Java networking goes to a local listener that
   logs and refuses each attempt; the game's own netty connection to the localhost server is
   unaffected. It is a logging barrier for the audit's findings, not a sandbox.

The first launch showed why removing a binary is not enough: ThunderHack loads `discord-rpc`
eagerly in a static initializer and did not start without it. Its JNA loader is now replaced by a
no-op proxy at build time (the only source change), so no native library is looked up at all.

What the jail recorded per ThunderHack client in 3 minutes: `api.thunderhack.net` x9 (the
username telemetry), `raw.githubusercontent.com` x8 (capes, configs, version), `api.github.com` x2,
plus what the vanilla clients next to them also tried (`sessionserver.mojang.com` and Microsoft's
endpoints by address). Nothing else, which matches the audit.

Each module ran at default settings apart from the mode, switched on by chat 20 s after joining,
against a legit vanilla opponent (`fight` mode), 180 s:

| ThunderHack module | first alert after activation | checks |
|---|---|---|
| Aura, bypass rotation mode | 1.4 s | Simulation/Offset, Reach/A (3.07-3.15 blocks), Backtrack/Stale, Hitbox/Aim, Aim/Snap, Timer/Balance, Timer/Clock, BadPackets/DuplicateRotation |
| Velocity, bypass mode | 2.9 s | Simulation/Offset, Dig/Sequence (its STOP at the feet), Timer/Balance, Timer/Clock, BadPackets/DuplicateRotation |
| Criticals, bypass mode | 3.9 s | Simulation/Offset, Backtrack/Stale, Reach/A, Timer/Balance, Timer/Clock, BadPackets/DuplicateRotation |
| Speed, collide mode | 13.6 s | Simulation/Offset |
| AimBot `AimAssist` (driver clicks, the module aims) | not separated | Aim/Smooth's lag-0 response 0.03 over 455 samples, like its legit opponent's 0.07; as with Wurst's AimAssist, a slow mouse-side assist does not respond within a tick |
| none (ThunderHack loaded, nothing switched on) | clean | control: the Timer and duplicate-rotation alerts above come from the modules, not from the client being loaded |

All four legit opponents and the control stayed clean.

**Legit regression.** The final build against twelve legit vanilla clients (two duels, a crowd of
four teleported onto one spot, two wanderers on the obstacle course, four replays of recorded real
players; 180 s, 66 test teleports): 0 of 12 alerted.

## Round 8: crystal PvP

Round 8 (0.8.0) added a crystal-PvP arena (an obsidian floor, crystals, obsidian, anchors,
glowstone, totems in the hotbar, inventory and offhand, 80% resistance, lethal damage every 15 s)
and a driver mode that plays crystal PvP through the real key and mouse path
([harness.md](../harness.md)). Every third-party crystal test gets such a client as its opponent,
so the legit side of every run is a vanilla client placing and breaking crystals, popping totems
and refilling them through the inventory screen.

**What real clients exposed: idle ticks.** Augur counts a client's ticks by its movement packets.
A vanilla client that stands still sends a movement packet only every 20 ticks (the position
reminder), and the crystal driver stands still whenever it refills a totem (the inventory screen
releases the keys and the mouse). Its refills came 480-1050 ms after the pop but spanned 0-2
movement packets, so AutoTotem/Reaction saw instant refills: in the first runs, three of the legit
crystal opponents alerted on it (6-12 alerts each). Bots send a packet every tick, which is why no
bot ever showed this. The client answers the server's transaction ping every server tick whatever
it does, so a fast reaction now needs both counts small (at most 3 pings answered since the pop,
as well as at most 2 ticks); AutoCrystal/Timing got the same bound, and Probe/Totem's window
closes at three movement packets *or* three further ping answers, whichever comes first (with
movement packets alone, the window of a player standing still could have lasted a second, long
enough for a hand). `CrystalTotemTest.stillPlayerRefillingSlowlyIsNotFast` keeps it.

**Peaceful difficulty.** The harness server runs on peaceful, where explosions deal no damage.
Meteor's CrystalAura and AnchorAura and ThunderHack's AutoCrystal compute the damage before they
act (minimum damage 6), so in the first runs they were switched on and never placed a crystal.
Crystal runs now set the difficulty to normal (no hostile mobs spawn).

**Two more crystal-PvP false-positive classes** turned up once the auras actually fought. A legit
crystal opponent got a Reach/A alert at 3.33 blocks (vanilla's pick never goes beyond 3.0):
Reach cast its rays from the latest eye position only, but vanilla picks from the eye between the
last two tick positions, and a crystal explosion had just pushed the attacker more than a block.
Reach now samples that segment, as Hitbox always did. And every block click predicted a full block
in the neighbouring cell until the server's answer, also when the item was an end crystal on
obsidian: a phantom block a later placement's ray went "through" (two sub-threshold Place/Rotation
violations). Only block items predict a block now (the main thread samples which hotbar slots hold
blocks). Both have regression tests in `CrystalTotemTest`.

**Final runs** (0.8.0, 240-300 s each, every legit opponent a vanilla crystal-PvP client, Probe/Totem
on every eligible player, ThunderHack and ClickCrystals behind `--netjail`). Times from the module's
activation (ClickCrystals: from joining; its modules are switched on in its config before launch,
because its chat commands never reached it headless):

| client and module | first alert | checks that alerted |
|---|---|---|
| ThunderHack AutoCrystal, bypass rotation mode, Interact Strict | 3.2 s | Reach/A, Place/Reach, Simulation/Offset, then Place/Rotation, MultiAura/Targets, PacketOrder/Post, WallHit/Blocks |
| ThunderHack AutoCrystal (default: Rotate CC, range 5) | 34.0 s (its first crystal) | Place/Exact, Place/Reach, Place/Rotation, Reach/A, Hitbox/Aim within 1 s, MultiAura/Targets |
| ThunderHack AutoTotem (default mode) | 17.8 s | AutoTotem/Reaction, Inventory/Instant |
| Meteor Surround | 0.7 s | Place/Exact, then HotbarMacro/Interact, Place/Rotation |
| Meteor AutoTotem, Strict, delay 0 | 42.6 s | Inventory/Rotate, /Move, AutoTotem/Reaction, Probe/Totem (208 s) |
| Meteor AutoTotem, Strict, delay 5 | 23.8 s | Inventory/Rotate, /Move, Probe/Totem (304 s); AutoTotem/Reaction never (the delay) |
| Meteor CrystalAura, rotate off, min-damage 1 | 146 s (its first crystal) | Place/Exact, Place/Rotation, Hitbox/Aim, PacketOrder/Post within 0.3 s, then Reach/A, AutoCrystal/Timing |
| Meteor CrystalAura, min-damage 1 | 184 s (it rarely fired) | Simulation/Offset, Reach/A; in an earlier run Place/Exact and AutoCrystal/Exact within 0.2 s of its first crystal |
| Meteor AnchorAura | not in the final run (one sub-threshold Place/Exact; it placed few anchors) | an earlier run: Place/Exact at 1.1 s |
| ClickCrystals CrystalSwitch | 22 s | Place/Reach, Dig/Sequence, then HotbarMacro/Interact, Place/Rotation |
| ClickCrystals ClickCrystal | 56 s | Dig/Sequence, Place/Rotation |

ClickCrystals' macros cancel the client's own START dig packet on obsidian and send a placement
built from the block's corner instead; the client's dig state still thinks it is digging, so its
later ABORT has no START (Dig/Sequence, no threshold), and the corner cursor is not where the ray
hits (Place/Rotation). Meteor's CrystalAura computes the damage it would deal and holds fire below
its minimum: with the opponent at 80% resistance it fired rarely even at min-damage 1, and every
time it did, it was caught within a fraction of a second. The network jail logged ThunderHack's
calls to its telemetry API and GitHub and ClickCrystals' one call to `itzispyder.github.io`, all
refused; every other refused attempt (Mojang and Microsoft hosts) came from the vanilla client
itself, its opponents too.

**Legit**: 0 of 19 vanilla clients alerted in the final runs (13 crystal-PvP opponents and controls,
including ClickCrystals loaded with nothing on, two duellists, two wanderers and the two clients
of `--scenario crystal`), each through dozens of Probe/Totem rounds.

## Round 9: mace PvP, the tick order, and the guards

**Mace PvP by hand.** `--scenario mace` (two clients, the driver's `mace` mode: dropped above each
other in turn every 6 s, mace key a few ticks into the fall, smashes with Wind Burst, manual
attribute swaps at recorded players' timing, a wind-charge jump every 8-15 s with the mouse turned
down by hand: about 20 jumps per client per run). The first run had one legit alert: Reach/A at
3.26 blocks on a **wind charge** the client had punched (vanilla lets players deflect wind charges
and fireballs). The client moves projectiles itself from their velocity, so where it drew the wind
charge is not Augur's interpolated view of it; projectiles are no longer judged by the attack
geometry checks or the reach guard (`MacePvpTest.punchingAWindChargeIsNotReach`).

**ActionOrder and the guards on vanilla clients.** Both depend on the exact order of a vanilla tick,
so the final runs put every kind of legit play on them. No legit client had an ActionOrder violation
or a refused packet:

| run (300 s) | clients | legit alerts | ActionOrder violations | guard refusals |
|---|---|---|---|---|
| duel, crystal PvP, mace PvP | 6 | 0 | 0 | 0 |
| wander, crowd | 6 | 0 | 0 | 0 |
| 2 replays of recorded players, 2 legit mace opponents | 4 | 0 | 0 | 0 |
| legit crystal opponents of Meteor's and ThunderHack's auras (240 s) | 6 | 0 | 0 | 0 |

**Real modules** (times from the module's activation; thirdparty specs `mace-clients.json`,
`thunderhack-crystal.json` behind `--netjail`, `meteor-crystal.json`):

| client and module | first alert | checks that alerted | refused by the guards |
|---|---|---|---|
| Wurst 7.51.2 MaceDMG | 14.1-16.3 s (its first mace hit after a drop) | BadPackets/Position, Simulation/Offset, GroundSpoof/NoGround, Timer/Clock | 108-125 hits (move) |
| Meteor 0.5.8 Criticals, smash-attack option | 2.7-18.5 s | Simulation/Offset, Timer/Clock, GroundSpoof/NoGround | 115-193 hits (move) |
| ThunderHack AutoCrystal (default) | 33.5 s (its first crystal) | Place/Reach, Place/Exact, Place/Rotation, then **ActionOrder/Tick** (entity-and-block: the crystal broken and the next one placed in the same tick) 1.3 s later, Hitbox/Aim, MultiAura/Targets | 41 hits (reach), 7 (move) |
| ThunderHack AutoCrystal, bypass rotation mode | 6.9 s | Place/Rotation, Place/Reach, Simulation/Offset, Hitbox/Aim, Reach/A (ActionOrder 3 times below the line) | 12 (reach), 24 (move) |
| ThunderHack AutoTotem | 31.3 s | AutoTotem/Reaction, Inventory/Instant | |
| Meteor CrystalAura (two configurations), AnchorAura | not in 240 s | they never placed: with the opponents at 80% resistance Meteor's damage calculation held fire (round 8 saw the first crystal after 146-184 s) | |

The network jail again refused ThunderHack's calls to its telemetry API (`api.thunderhack.net`) and
to GitHub.

## Round 10: riptide, crawling, the decoy probe and the jail

**Riptide on vanilla clients.** `--scenario riptide` (rain, a pool three deep, riptide I and III,
the driver's `riptide` mode charging 11-20 ticks at random looks). The first run (180 s, 218
releases in water and in rain, on the ground and in the air) explained every boost to the
engine's precision from the first tick it was simulated. What it found:

- a spin attack that touches another player bounces the attacker (x-0.2 of its velocity) at the end
  of the tick, after `Player.attack`, so a sprinting attacker is first slowed to 0.6x horizontally
  (the client's STOP_SPRINTING in that tick shows it); a walking one is not, and the engine now tries
  both;
- the 0.6-high spin pose follows the server's riptide flag (living-entity flags, bit 0x04, in the
  player's own metadata), not the boost: the spin ends early on a hit or a wall, and a fixed window
  after every boost let a 0.6 box explain a water-edge tick the standing client never had (one legit
  alert, kind `vertical`);
- **Place/Rotation and Dig/Geometry only tried the standing and crouching eye heights.** Clicks in a
  0.6-high pose (swimming, crawling, the spin attack, fall flying: eye 0.4) failed the view-ray test:
  one legit riptide client alerted with 9 violations, the other two had 8 and 9. The 0.4 eye is now
  tried when the engine says such a pose was possible in the last three ticks;
- a teleport into chunks the client had not loaded yet left it falling through blocks Augur had,
  which the old crawl exemption had hidden; such ticks are now `embedded` (exempt).

**Crawling.** `--scenario crawl` (a field with a one-block ceiling, openings, a 1.5-high strip,
teleports back into the gap every 20 s): 0 legit alerts; the only offsets were the post-teleport
transients every scenario with test teleports has.

**The decoy probe on legit clients.** Probe/Decoy ran in `mode: always` (everyone) in every run:
835 rounds on 23 legit real clients (478 player decoys, 357 fireballs). 138 rounds had a response
and 64 of them matched the decoy's side (46%, the null's 50%); the highest log-wealth any client
reached was 1.16 against the alert at 13.8. The input driver's own `fight` mode had to change first:
it switched to any nearer player at once, which is exactly what a kill aura does; it now notices a
player after 300 ms in view.

**The final round-10 runs** (`--jail` where marked):

| run | clients | legit alerts | notes |
|---|---|---|---|
| duel + riptide, jailed, 240 s | 5 | 1 (Place/Rotation, fixed) | the eye-height class above |
| crawl + crowd, 180 s | 6 | 0 | |
| mace + crystal + wander, 180 s | 6 | 0 | |
| swim + 2 replays, 180 s | 6 | 0 | |
| duel + riptide, jailed, 300 s (eye fix) | 5 | 1 (Simulation, fixed) | the spin-window class above |
| duel + riptide, jailed, 300 s (spin flag) | 5 | **0** | |

**The jail.** Every run marked jailed had all its clients in AppContainers on the jail drive, with the
pipe relay as their only connection ([jail.md](jail.md)). No cheat client ran this round: the user
wants the virtual-machine layer (Windows Sandbox) enabled first.

## Limits

- The legit real clients are driven by a model (the `fight` and `wander` modes) or by recorded
  survival input in a different world (`replay`); they are real vanilla clients, not real players.
- Everything ran on one machine without the latency proxy; network jitter between client and
  server was near zero.
- The crystal-PvP clients' timing (when they place, break and refill) is modelled, not human; it
  validates the crystal checks' geometry and the probe's null, not real players' reaction times.
- Third-party modules ran at default settings only. Their "bypass" modes for specific anticheats
  were studied in round 3 ([open-source-clients.md](open-source-clients.md)) and are reproduced by
  the bot harness.
