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

## Limits

- The legit real clients are driven by a model (the `fight` and `wander` modes) or by recorded
  survival input in a different world (`replay`); they are real vanilla clients, not real players.
- Everything ran on one machine without the latency proxy; network jitter between client and
  server was near zero.
- Third-party modules ran at default settings only. Their "bypass" modes for specific anticheats
  were studied in round 3 ([open-source-clients.md](open-source-clients.md)) and are reproduced by
  the bot harness.
