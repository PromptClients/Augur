# Augur: prediction-based anticheat for Paper 1.21.1 + local verification harness

Augur is a Paper 1.21.1 anticheat built on PacketEvents. It combines:

- **a movement prediction engine**: every movement packet is re-simulated with exact vanilla
  1.21.1 physics (walking, falling, cobwebs, berry bushes, honey, elytra gliding with rockets) for
  every input the player could have pressed;
- **transaction-ordered invariants**: facts the client provably could or could not know yet,
  derived from where its answers to Augur's pings sit in the packet stream (entities it attacks,
  containers it clicks, knockback it must have applied, pings it must have answered);
- **statistical combat analysis**: aim reaction latency, mouse-sensitivity GCD, click
  distributions and crosshair-entry latency, which a deterministic engine cannot see;
- **deterministic protocol and geometry invariants**: packet order inside a client tick,
  placement, mining and attack ray geometry, inventory state.

It ships with a reproducible local harness. One command builds the plugin, starts a Paper test
server, makes scripted legit and cheating bots fight, build, mine, loot and glide under simulated
latency, and scores detection rate, time to flag and false positives.

```
anticheat/        Gradle project: the plugin (PacketEvents shaded + relocated) and unit tests
test-harness/     run_tests.py / run-tests.sh / run-tests.cmd, Mineflayer bots, server provisioning
```

## Quick start

Requirements: JDK 21 (any vendor; the runner also finds Gradle-provisioned JDKs), Node.js 18+ and
Python 3.10+. The only downloads are pinned, checksum-verified artifacts: Gradle/Maven
dependencies, npm packages, Paper 1.21.1 build 133 (SHA-256 pinned in `run_tests.py`), and the
vanilla server jar that Paper's launcher fetches and verifies from Mojang.

```bash
cd test-harness
./run-tests.sh --accept-eula        # Windows: run-tests.cmd --accept-eula
```

`--accept-eula` accepts the [Minecraft EULA](https://aka.ms/MinecraftEULA) for the local test
server; it is written to `eula.txt` once and remembered. Other flags: `--duration 60`,
`--latencies 50,120,200`, `--profiles legit,speed,...`, `--max-ttf 30`, `--skip-build`,
`--score-only` (re-score the last run) and `--seed N`. A full run takes about 25 minutes
(3 phases × 38 profiles × 2 bots).

To build only the plugin: `cd anticheat && ./gradlew test shadowJar` produces
`build/libs/Augur-0.1.0.jar`. When upgrading from Vigil, delete `plugins/Vigil*.jar` and rename
the `plugins/Vigil` data folder to `plugins/Augur`. The harness removes old Vigil jars
automatically.

## Results

Each run has 3 latency phases (50 / 120 / 200 ms RTT, ±20% jitter). In each phase, 38 subject
profiles (27 cheats, 11 legit) each play for 60 s in their own arena against an opponent: a legit
fighter, or a passive player that keeps its distance in the building, looting and elytra
arenas. That gives 81 cheat sessions and 147 legit sessions per run (legit subjects plus every
opponent). The final configuration was run on two seeds:

| run | cheat sessions detected | within 30 s | time to flag | legit sessions flagged |
|---|---|---|---|---|
| default seed (1337) | 81/81 | 81/81 | mean 7.5 s, max 23.9 s | **0/147** (55 sub-threshold violations) |
| seed 9001 | 81/81 | 79/81 | mean 9.3 s, max 40.6 s | **0/147** (78 sub-threshold violations) |

Two detections on seed 9001 (both at 50 ms) took longer than the 30 s target, so the harness's
strict pass/fail reports FAIL for that seed: the strong aim assist (40.6 s, Aim/Smooth, see
limitations) and fastplace (37.5 s; FastPlace/Interval needs 40 consecutive ticks, and the bot's
crosshair sometimes misses a block for a tick).

Time to first alert per profile, range over both seeds and all three latencies:

| profile | behaviour | caught first by | time to flag |
|---|---|---|---|
| speed | 8% more movement per tick | Simulation/Offset | 0.8–1.2 s |
| fly | jump, then hover at the apex | Simulation/Offset | 1.2–8.8 s |
| nofall | onGround=true while falling | GroundSpoof/NoFall | 1.0–1.7 s |
| timer | 1.1× tick rate (physically consistent extra ticks) | Timer/Clock | 11.0–28.3 s |
| keepsprint | no 0.6× slowdown after sprint-hits | KeepSprint/Slowdown | 9.8–13.5 s |
| killaura | second target per tick, no swing, post-tick attacks | NoSwing/Attack (+ MultiAura, PacketOrder/Post) | 0.5–1.6 s |
| silentaim | spoofed rotation the packet *before* the attack | Aim/Snap | 2.8–5.9 s |
| silentaim2 | spoofed rotation *in* the attack tick | Aim/Snap | 0.7–2.5 s |
| triggerbot | clicks only, and instantly, when the crosshair is on target | TriggerBot/Latency | 8.7–17.4 s |
| backtrack | renders the target 5 ticks old and hits that position | Reach/A, Backtrack/Stale | 0.6–12.4 s |
| invmove | keeps moving, rotating and fighting with its inventory open | Inventory/Rotate | 0.6–2.1 s |
| autototem | refills the offhand totem on the tick it sees the pop | AutoTotem/Reaction | 13.4–23.2 s (2nd pop) |
| reach | 3.12 reach + 92% knockback | Velocity/Horizontal, Simulation/Offset | 2.9–26.8 s |
| aimassist | Bezier assist + 11–14 CPS autoclicker | AutoClicker/Distribution | 10.8–17.1 s |
| aimassist_strong | high-gain assist, human clicks | Aim/Smooth | 16.7–40.6 s |
| scaffold | places against the floor behind it without looking | Place/Rotation | 3.7–5.1 s |
| surround | four blocks around its feet in one tick | Place/Rotation (+ Place/Multi) | 1.2–2.9 s |
| fastplace | a placement on every tick for 2.5 s at a time | FastPlace/Interval | 15.6–37.5 s |
| fastbreak | finishes digs at 70% progress | FastBreak/Ticks | 14.2–25.2 s |
| crystalaura | attacks the predicted crystal id in the placement tick | BadPackets/Entity | 6.5–8.5 s |
| autoblock | hits with the shield raised; lowers and raises it around hits in one tick | AutoBlock/Shield (+ /Release) | 1.5–9.5 s |
| noweb | ignores the cobweb multiplier | NoWeb/Stuck | 0.4–1.6 s |
| jesus | stands on water pools as if solid | Simulation/Offset (`jesus`) | 0.7–20.2 s |
| stealer | quick-moves the whole chest the moment it arrives | ChestStealer/Burst (+ /Reaction) | 11.2–16.6 s |
| sprintreset | STOP+START sprinting right before every sprint-hit | SprintReset/Order | 3.0–26.0 s |
| pingspoof | answers keepalives, holds pings back 1.5 s | Disabler/Transaction (+ Reach, Hitbox, Simulation) | 12.8–15.3 s |
| elytrafly | holds altitude and cruise speed while gliding | Simulation/Offset (`elytra`) | 3.0–4.5 s |
| legit, legit_timed, legit_inv, legit_build, legit_crystal, legit_shield, legit_web, legit_water, legit_loot, legit_wtap, legit_elytra, all opponents | vanilla behaviour: real sprint-hits and W-taps, inventory use and totem refills, aimed building and swing-paced mining, crystal PvP, shield blocking with the 0.2× slowdown, fighting in cobwebs and around water, human-paced looting, elytra glides | nothing | – |

Legit-side margins: the sub-threshold violations of legit sessions are mostly single-tick
Simulation/Offset (prismarine's `Math.sin` and collision differences) and Velocity/Horizontal
residuals; none reached an alert. Per-check first-alert times, bot-side stats (hits, sprint-hits,
placements, digs, crystals, loots, glides, cheat ticks) and telemetry summaries are in
`test-harness/results/scorecard-seed1337.{txt,json}` and `scorecard-seed9001.{txt,json}`.

## Coverage of common cheat modules

Status: **H** = caught by a harness cheat bot (with a matching legit bot kept clean), **U** =
covered by unit tests or by a check whose mechanism the harness exercises in another form,
**–** = not detected (see limitations).

| category | module | how Augur sees it | status |
|---|---|---|---|
| Combat | KillAura, MultiAura | MultiAura/Targets, NoSwing/Attack, PacketOrder/Post, Hitbox/Aim, Aim/* | H |
| | Silent aim, AimBot | Aim/Snap, Aim/Sensitivity, Hitbox/Aim | H |
| | AimAssist | Aim/Smooth (reaction latency), AutoClicker | H |
| | TriggerBot | TriggerBot/Latency | H |
| | Reach, Hitbox expansion | Reach/A, Hitbox/Aim | H |
| | AutoClicker | AutoClicker/Distribution | H |
| | Criticals | Simulation/Offset (`criticals`), GroundSpoof/NoGround | U |
| | KeepSprint | KeepSprint/Slowdown | H |
| | SprintReset / W-Tap / SuperKnockback (packet) | SprintReset/Order | H |
| | Backtrack / fake lag | Backtrack/Stale, Reach/A | H |
| | AutoBlock | AutoBlock/Shield, AutoBlock/Release | H |
| | HitSelect | – (a timing choice a human can make) | – |
| Crystal / anchor / mace | AutoCrystal / CrystalAura (ID predict) | BadPackets/Entity, AutoCrystal/Timing | H |
| | AutoAnchor, MidClickPearl, AutoSwitch | HotbarMacro/Interact | U |
| | Mace attribute swap, ShieldBreaker | AttributeSwap/RoundTrip | U |
| | Surround, AutoTrap, AutoWeb, BedAura, PistonAura | Place/Rotation, Place/Multi, Place/Face | H (surround) |
| | AntiSurround / CityBoss, SpeedMine | FastBreak/Ticks, Dig/Geometry | H (fastbreak) |
| Inventory | AutoTotem | AutoTotem/Reaction | H |
| | AutoArmor, InventoryManager, InvMove | Inventory/Rotate, /Move, /Action, /ClickSpeed | H (invmove) |
| | ChestStealer | ChestStealer/Burst, /Reaction, Inventory/Unseen | H |
| | AutoPot, AutoSoup, AutoXP | UseRotation/Mismatch, /Snap, FastUse/Interval | U |
| | FastUse, FastPlace | FastUse/Interval, FastPlace/Interval | H (fastplace) |
| | NoSlowdown | NoSlow/ItemUse | U (legit shield slowdown kept clean) |
| | Scaffold, SafeWalk | Place/Rotation, Place/Face, Simulation/Offset | H (scaffold) |
| | AutoFish | AutoFish/Reaction | U |
| | AutoTool, AutoEat | – (humans do the same, just slower) | – |
| Movement | Velocity / AntiKB | Velocity/Horizontal, Simulation (`velocity`) | H |
| | JumpReset | Velocity/JumpReset (supporting signal) | H (off the default list) |
| | Fly, Speed, Bhop, Strafe, Y-Port, LongJump, HighJump, Step, ReverseStep, Spider, FastLadder, IceSpeed, AntiLevitation | Simulation/Offset | H (speed, fly) / U |
| | AirJump | Fly/AirJump | U |
| | NoFall | GroundSpoof/NoFall | H |
| | Jesus (solid water) | Simulation/Offset (`jesus`), GroundSpoof/NoFall | H |
| | NoWeb | NoWeb/Stuck | H |
| | ElytraFly, ElytraBoost | Simulation/Offset (`elytra`) | H (elytrafly) / U (boost) |
| | BoatFly | BoatFly/Gravity | U |
| | Phase, VClip, HClip | Simulation/Offset, BadPackets/Position | U |
| | EntitySpeed (horses, striders) | – | – |
| Packets | Timer | Timer/Clock | H |
| | PingSpoof, transaction disablers | Disabler/Transaction, BadPackets/Transaction | H |
| | Blink / pulse | – directly; its reach/knockback effect is neutralised | – |
| | Freecam, GhostHand | Place/Rotation, Dig/Geometry, WallHit/Blocks | U |
| | Nuker | Dig/Geometry | U |
| | Crasher, PacketSpammer | BadPackets/Flood (+ optional kick), BadPackets/Position | U |
| | Derp / SpinBot | BadPackets/Pitch, Aim/Sensitivity | U |
| | AntiHunger | Simulation/Offset (sprint spoof), GroundSpoof | U |
| | Regen / FastHeal | server-authoritative since 1.9; packet-rate variants hit Timer | U |
| | X-Ray, AutoMine (Baritone) | – (use Paper's anti-xray `engine-mode: 2`) | – |
| | AntiBot | not a cheat to detect (it hides fake players from auras) | – |

## Architecture

Everything runs on each player's Netty event loop. PacketEvents delivers both inbound decode and
outbound encode for a channel there, so per-player state needs no locks. The main thread only
refreshes a few Bukkit values (game mode, attributes, hand state, food, shield cooldown), sends one
transaction per tick, and relays a few pieces of server truth (shield blocking at attack time, break
speed at dig start, fish bites) to the player's event loop.

- **Transactions** (`TransactionTracker`): a tagged Play PING goes out each tick. When the client
  answers ping N, it has processed everything sent before ping N. Every server-side fact is
  tagged with the last ping sent before it.
- **Entity visibility** (`PlayerData.entityVisibility`): every spawn and removal of every entity
  type is tagged the same way, so for any entity id Augur knows whether the client cannot have seen
  it yet, could have, or has certainly removed it.
- **Keepalive ordering**: the vanilla client answers KEEP_ALIVE on its network thread and PING on
  its main thread at the start of the next frame. A keepalive reply therefore proves every earlier
  ping is queued and will be answered within one frame of ticks.
- **Client world replica** (`world/ClientWorld`): rebuilt per player from chunk, block-change and
  multi-block-change packets, exactly as that client saw them. A block change stays *pending* (old
  and new state both possible) until the ping after it is answered. The player's own placements and
  breaks are client predictions held until the server's block-changed acknowledgement for that
  sequence, then handed over to the server's state like any pending change.
- **Block table** (`world/BlockTable`, `NmsBlockTableLoader`): built once at startup by reading the
  server's own block registry by reflection (Paper runs Mojang-mapped). It holds collision and
  outline shapes, friction, speed and jump factors, fluid heights and movement tags for all 26,684
  states, with no hand-maintained shape list. The 240 states whose shape depends on context are
  marked uncertain.
- **Lag-compensated client state** (`sim/ClientState`): attributes, effects, abilities and game mode
  are versioned. Each version becomes possible when the ping before it is acknowledged and certain
  when the ping after it is. It also models the vanilla sprint-modifier desync: attribute packets
  replace the modifier set the client's `setSprinting` maintains, so short W-taps can leave a client
  sprinting without the speed modifier. The elytra flag is tracked the same way: the client sets it
  itself when it sends START_FALL_FLYING, and server metadata replaces it when processed.
- **Prediction engine** (`sim/Simulator`, `sim/PredictionEngine`): see below.
- **Entity reconstruction** (`TrackedEntity`): positions are decoded on the client's 1/4096 grid.
  Vanilla's 3-step interpolation is simulated under early and late transaction-timing bounds, and
  raw snapshots are kept for backtrack analysis.
- **Container model**: OPEN_WINDOW, WINDOW_ITEMS and SET_SLOT are mirrored per player, so each
  click knows which item type it touched and when the screen could first have been on the client.
- **Checks** extend `Check` and implement hooks: movement, prediction, attack and attack-resolved,
  place, dig, use, slot, click, close, entity action, pong, keepalive, teleport, totem pop, vehicle
  move, inbound packet rate and relayed server truth, plus a packet-order stream. `SameTickCheck`
  is the base for invariants about the order of packets inside one client tick: it only flags when
  the engine proves the segment between two movement packets is a single tick. VL decays linearly,
  and a flag becomes an *alert* at the check's `alert-vl`.
- **Alerts** go to `plugins/Augur/alerts.jsonl`, one JSON object per violation, with `alert: true`
  once VL crosses the threshold. They also go to the console and to throttled staff chat
  (`augur.alerts`). Optional `telemetry.jsonl` records every check's metrics for tuning.
  `/augur [player]` shows ping, recovered sensitivity and VLs. Optional punishments run a console
  command at a per-check `punish-vl` (off by default); BadPackets/Flood can disconnect on its own.

### The prediction engine

`Simulator` reproduces one client tick of vanilla 1.21.1 movement. It follows
`LocalPlayer.aiStep`, `LivingEntity.aiStep/travel`, `Entity.move/collide`,
`Player.maybeBackOffFromEdge` and the block callbacks, decompiled from the server jar and checked
against it. The details matter at 1e-9 precision:

- vanilla's 65,536-entry float sine table, float friction, speed and jump arithmetic, and the
  `0.98F` drag;
- `VoxelShape.collideX` epsilons and collision order (Z before X when |x| < |z|);
- the **1.21 step-up algorithm** (`collectCandidateStepUpHeights`). Paper's server code still uses
  the older algorithm, which is one reason Augur does not simply mirror the server;
- supporting-block selection, `getOnPos` fence and wall rules, soul sand speed factors, slime and
  bed bounces, slime step slowdown, ladders, sneak edge back-off, negligible-velocity zeroing, and
  the jump and sprint-jump boosts;
- **cobwebs and sweet berry bushes**: the stuck multiplier the previous tick's
  `checkInsideBlocks` left behind (0.25/0.05/0.25, or 0.5/0.25/0.5 with Weaving; 0.8/0.75/0.8)
  scales the next move and zeroes the velocity;
- **honey** wall slides (`HoneyBlock.doSlideMovement`) and its speed/jump factors;
- **the exact fluid boundary**: physics only switch to fluid when the start-of-tick box (deflated
  0.001) reaches a water or lava surface (own height, or full when the same fluid is above).
  Standing next to or on top of water is simulated, so walking on water is caught;
- **pose**: `updatePlayerPose` forces a crouch (and its slowdown) under a low ceiling, and the
  0.6-high fall-flying pose applies from the tick after an elytra start until the tick after it ends;
- **elytra**: the fall-flying branch of `travel` (pitch-scaled gravity, dive acceleration, lift,
  turn toward the look direction, 0.99/0.98 drag), with firework rocket boosts applied at the end of
  the previous tick using that tick's look, as `FireworkRocketEntity.tick` does after the player;
- the vanilla client's tick structure: what happens before movement (attacks, the 0.6× sprint-hit
  slowdown, knockback) and what is sent after it.

`PredictionEngine` enumerates every hypothesis a legitimate client could have acted on:

- the 9 key combinations and jump;
- sprint, sneak and crouch state around toggles, and forced crouching;
- item use, and sprint-hit slowdowns (worked out from attack strength, target type and
  knockback level);
- knockback and explosion velocity whose transaction window covers the tick, plus skipped idle
  ticks;
- every possible server-state version and sprint-modifier state;
- old and new block states around pending block changes and unacknowledged predictions;
- cobweb contact under the vanilla and the pre-1.13 (0.001) tolerance;
- gliding or not around elytra starts and stops in flight, both poses, and 0..n rocket boosts
  while a rocket spawned at the player may still be alive on the client.

It takes the hypothesis closest to the reported position. A vanilla client matches to floating
point. Unit tests run thousands of random-input ticks over slabs, walls, ice, cobwebs, berry
bushes, low ceilings, honey walls and elytra glides with rockets, with a worst offset below 1e-9.

When nothing fits, targeted relaxations name the cheat: no mandatory sprint-hit slowdown
(KeepSprint), no item-use slowdown (NoSlow), sprinting without forward input (OmniSprint), a jump
in mid-air (AirJump), no cobweb slowdown (NoWeb), or ignored knockback. The state is re-anchored to
the reported position every tick, so one unexplained tick never cascades. The velocity carried out
of an unexplained tick is an estimate, so small offsets in the three ticks after a violation count
as weak evidence (at most 0.25 VL each).

## Checks

**Movement (prediction engine)**

| check | what it catches |
|---|---|
| Simulation/Offset | Any movement no legal input explains: speed, fly, step, high jump, strafe, packet criticals, mace fall-distance spoofing, walking on water, elytra fly and boost. Details include a kind label (`speed`, `fly-up`, `vertical`, `criticals`, `velocity`, `jesus`, `elytra`). |
| GroundSpoof/NoFall, /NoGround | onGround flag ≠ the ground state the explained move produced. |
| KeepSprint/Slowdown | A charged sprint-hit on a player always slows the vanilla client to 0.6× (client-side `RemotePlayer.hurt` returns true). |
| NoSlow/ItemUse | Movement without the 0.2× impulse slowdown while the server confirms an item in use. |
| Sprint/Omni | Sprint acceleration sideways or backwards. |
| Fly/AirJump | Jump impulse while airborne. |
| NoWeb/Stuck | Movement only explained without the cobweb / berry-bush multiplier. |
| Velocity/Horizontal | Knockback scale below 98% (transaction-correlated fit; ticks in cobwebs or gliding are left to the engine). |
| Velocity/JumpReset | Perfect jump-reset rate over 16 standing knockbacks (statistical, see limitations). |
| Timer/Clock | **Transaction-clocked**: tick packets counted *in stream order* between two answered pings, against the server's send times of those pings. Upstream lag and bursts cannot affect it. Windows of 3/8/20/45 s catch blatant timers within seconds and 1.02× timers given time. |
| BoatFly/Gravity | An airborne boat (no block, fluid or bubble column near the hull) must gain 0.04 blocks/tick of downward speed; hovering or climbing for 3+ ticks flags. |

**Combat & aim**

| check | what it catches |
|---|---|
| Aim/Smooth | Aim assist through reaction latency: the immediate (lag-0) rotation response to target motion. Humans have ~150–250 ms of visuomotor delay; an assist responds in the same tick. |
| Aim/Snap | Silent aim in both alignments: a large rotation into the attack that snaps straight back, with an accuracy spike or a GCD break. |
| Aim/Sensitivity, Aim/Linear | Rotations off the recovered mouse-sensitivity grid; zero-pitch sweeps and constant steps. |
| AutoClicker/Distribution | Randomised clickers: no double-clicks or hesitations, platykurtic tick intervals, near-quantisation-floor variance. |
| TriggerBot/Latency | Crosshair-entry latency of attacks (from the exact view ray per tick) plus the miss-swing rate. Humans react in 3–5 ticks or spam at air; a trigger fires in 0–1 ticks and never misses. |
| Reach/A | Transaction-compensated interpolated-hitbox ray trace, > 3.00 + 0.05. |
| Hitbox/Aim | No possible view ray (exact tick rotation, eye on the interpolation segment) intersects any hitbox the client could have been rendering. |
| Backtrack/Stale | The attack misses every acknowledged hitbox but hits a *few snapshots older* one: the client delayed entity updates while still answering pings. |
| WallHit/Blocks | Every view ray reaching the target hits a block outline first (in both client-world views; cobwebs count, as in vanilla's pick). |
| MultiAura/Targets | Two different entities attacked in one client tick. |
| NoSwing/Attack | An attack not followed by its arm swing in the same tick. |
| SprintReset/Order | Inside one tick vanilla sends every action from `handleKeybinds` before the single sprint and shift updates of `sendPosition`. A sprint toggle followed by an attack, two sprint toggles, or sneak before sprint in one tick is a packet W-tap / SuperKnockback module. |
| AutoBlock/Release, /Shield | Vanilla discards attack clicks while an item is in use and in the tick the use key is released. Attacking in the same tick as RELEASE_USE_ITEM, or while the server (in stream order) has the shield raised, is AutoBlock. Shield cooldown ends and recent inventory changes are excluded. |
| AttributeSwap/RoundTrip | Hotbar swap into the attack tick and back within a tick (mace attribute swap, auto shield-breaker). |
| HotbarMacro/Interact | The same round trip around placements or item use (AutoAnchor, place macros). |
| AutoCrystal/Timing | End crystals broken within ≤1 tick of becoming visible, 10 of 12 times, with almost no miss-swings. |
| UseRotation/Mismatch, /Snap | USE_ITEM carries the client's rotation in 1.21 and must equal the tick's rotation (silent AutoPot). Pitch snaps into an item use and straight back. |

**Packets and transactions**

| check | what it catches |
|---|---|
| BadPackets/Entity | Attacking or interacting with an entity the client cannot know: an id never sent to it (crystal-aura **ID prediction**), a spawn it cannot have processed yet, or an entity whose removal it processed two pings ago. No threshold. |
| Disabler/Transaction | Transaction answers withheld while keepalives are answered: more than 20 movement ticks after a keepalive reply without answering the pings sent before that keepalive. Vanilla answers them within one frame (≤ 10 ticks). Ping spoof and disablers freeze lag compensation this way. |
| BadPackets/* | Pitch > 90°; non-finite or out-of-world positions; > 10-block single moves; duplicate rotation, slot, sprint or sneak packets (vanilla only sends changes); out-of-range slots; flight claims without permission; unknown or out-of-order transaction answers; unexpected teleport confirms; self-hits; packet floods (> 600 packets/s, disconnect above 2500/s). |
| PacketOrder/Post | A tick-bound action (attack, use, place, dig, slot, sprint) sent after the tick's movement packet and before the next ping answer. Gated on movement on both sides, to exclude idle ticks. |

**World interaction and inventory**

| check | what it catches |
|---|---|
| Place/Face, /Reach, /Rotation, /Air | Scaffold, ghost-hand and far-place. Checks the clicked face against the eye's side of its plane and the hit point against range. The tick's exact view ray must hit the clicked block first, in both world views, and on full blocks the reported cursor must be where it hits. Also catches placing against air. After an idle tick the previous rotation is accepted too, since the client sent no packet for that tick. |
| Place/Multi | Two different clicked blocks or faces in one tick. Every use-click of a tick resolves against the same crosshair hit, so this is Surround, AutoTrap, AutoWeb, BedAura or multi-place scaffold. |
| FastPlace/Interval, FastUse/Interval | Exactly one placement (or item use) on each of 40 consecutive ticks. Holding the key repeats every 4 ticks, and human clicking drifts against the tick clock. |
| Dig/Geometry | Nuker, ghost-hand mining: digging a face the eye cannot see, or out of range. |
| FastBreak/Ticks | Mining ticks are counted from the swings vanilla sends every tick while mining (exact, independent of jitter). The required tick count is the float-accumulated break progress per tick that the server itself computed at dig start. Finishing earlier is SpeedMine / FastBreak; the vanilla server only refuses below 70%. |
| Inventory/Rotate, /Move, /Action | Between a window click and the next CLOSE_WINDOW, vanilla cannot rotate, press movement keys (the engine proves no-key hypotheses fail), attack, place or use. Catches InventoryMove, AutoArmor and cleaners. |
| Inventory/ClickSpeed | Quick-moves on a different slot every single tick (same-tick bursts excluded, since vanilla shift+double-click makes them). |
| Inventory/Unseen | Clicking a container before answering the ping that precedes its OPEN_WINDOW. |
| ChestStealer/Reaction | First click in a container within 75 ms of the earliest moment it could have been on screen, in 3 of the last 5 containers. |
| ChestStealer/Burst | Six or more quick-moves of at least three different item types inside one 5 ms window with no ping answer between them (vanilla's only burst moves one item type). |
| AutoTotem/Reaction | Ticks between the earliest moment a totem pop could have been processed (its transaction) and the refill click or offhand swap. This is an upper bound on reaction time; ≤ 1 tick flags. |
| AutoFish/Reaction | Reel-in within 100 ms of the earliest moment a bite was visible, 4 of the last 6 bites. |

All thresholds live in `config.yml`.

## Test harness

- `run_tests.py` builds the plugin (unit tests + jar) and provisions `server/runtime`: a fresh
  superflat world, peaceful, PvP on, spawn protection 0, RCON on localhost with a random password,
  and the harness plugin config (telemetry on). It then runs each phase, scrapes `alerts.jsonl` and
  prints the scorecard. Exit code 0 means every cheat profile alerted within `--max-ttf` and no
  legit session alerted.
- `bots/run-scenario.js` runs one phase: a FIFO TCP latency/jitter proxy, one subject per profile
  plus an opponent each, in arenas 200 blocks apart. Pairs are teleported first so the server
  loads their chunks, then the arenas are built (RCON commands on unloaded chunks fail silently;
  failures are now logged), then the bots are put back on their spawns. Arena types: an obstacle
  course (slabs, blocks, 2-high pillars), flat, a cobweb field, water pools, an obsidian floor for
  crystals, and a stocked chest. Resistance V and saturation for everyone; totem arenas give the
  subject totems and lethal `/damage` every 5 s; elytra bots are launched 30 blocks up every 10 s.
  The runner refuses non-local hosts.
- `bots/lib/combat-bot.js` drives each bot **in vanilla tick order** by wrapping prismarine's
  `simulatePlayer`: aim, then clicks and attacks, then item use, then keys and sprint packets, then
  physics, then the movement packet. Bots apply vanilla's 0.6× sprint-hit slowdown,
  attack-strength rules and the 0.2× item-use slowdown, and they ray-cast hits against the
  interpolated target view, *including* block outlines and cobwebs. Every rotation-carrying packet
  gets an exact float rotation from the vanilla mouse pipeline (`lib/mouse.js`).
- `bots/lib/tasks.js` adds world tasks with raw packets in vanilla order: a builder that aims at
  block faces and places with the exact cursor, mines with vanilla's swing pattern and
  float-accumulated progress, crystal PvP, shield blocking with RELEASE_USE_ITEM, chest looting at
  human pace, and elytra glides.
- Cheat behaviour is a small set of switches in `profiles.js`: movement scaling, hover,
  onGround spoofing, extra ticks, skipped slowdown, extra targets, no swing, post-tick attacks,
  rotation spoofs, trigger clicking, a delayed target view, blind or multi placement, every-tick
  placement, 70% digs, crystal ID prediction, attacking through the shield, ignoring cobwebs,
  standing on water, emptying chests on arrival, packet sprint resets, withheld pings and
  elytra hover.

## Research notes

- **Grim** (GPLv3) was studied for concepts only. No code was copied. Shared ideas: per-player
  world replica, transaction-based lag compensation, a prediction engine with uncertainty, and
  packet-order checks. Augur's own methods are listed below.
- **Polar** is closed source and cloud-based (packets are analysed off-server, with mitigation
  before punishment). Only its public description was available.
- Augur's own methods: stream-order (rather than wall-clock) timer accounting; aim-assist detection
  through visuomotor reaction latency; the sprint-modifier desync model; targeted relaxations that
  name the cheat; backtrack as "explained only by an older snapshot"; crosshair-entry latency with
  miss rate for TriggerBot; upper-bound reaction times from transaction tags (AutoTotem,
  ChestStealer, AutoFish); a block table read from the running server; **entity visibility by
  transaction tag** (crystal ID prediction without any threshold); **keepalive/ping ordering**
  (keepalives answered on the network thread prove pings are waiting); **swing-counted mining
  ticks** against the server's own break speed; single-tick proof for in-tick order checks from
  the prediction engine; and modelling the client's block predictions until the server's
  sequence acknowledgement.

## Limitations and deviations

- **No Fabric client mod.** Cheat behaviour exists only as scripted Mineflayer bot profiles that
  connect to the harness's own localhost server. A Fabric cheat client would be a working cheat
  usable anywhere, and could not run headless here anyway. Profiles model generic module
  behaviour, not any specific commercial client.
- **Aim/Smooth has the thinnest margin.** With obstacles in every arena, the worst legit window
  reached a lag-0 response of 0.44 (knockback from one's own hits moves the target along one's
  aim). The cutoff is now 0.45; the strong assist sits at 0.47–0.76, so it is still caught, but
  more slowly at 200 ms. `exclude-knockback: true` removes the coupling but cost too many samples
  in testing (strong-assist detection rose to about 50 s).
- **Legit baselines are synthesized, not recorded humans.** Thresholds for the statistical checks
  (Aim/Smooth, AutoClicker, TriggerBot, AutoCrystal, JumpReset, Inventory/ClickSpeed, FastPlace,
  ChestStealer/Reaction, AutoFish) were validated against modelled behaviour only. Enable
  `telemetry.enabled: true` and calibrate on real players before acting on them.
- **The engine's tolerance is set for the bots.** Vanilla clients match the simulator to about
  1e-9; prismarine physics (Math.sin, pre-1.21 collision) to about 1e-5. The default threshold
  (0.003 blocks) leaves margin for that. The engine also accepts the pre-1.21 collision and step-up
  rules as a legitimate alternative (older clients via ViaVersion use them, and so does
  prismarine), so collision-order differences never flag.
- **Not modelled by the engine** (those ticks are exempted and re-anchored, not flagged): being
  *in* water or lava (swimming, water speed, bubbling Jesus modes), powder snow, scaffolding,
  bubble columns, riptide, vehicles (boats get the separate gravity check), creative flight, entity
  scale ≠ 1, crawling, trapdoor ladders, context-dependent block shapes, and the 0.05/tick push
  from overlapping players (tolerated instead). Prismarine's water physics differ from vanilla,
  so a fluid model could not be validated with the bots; that is the next step.
- **Elytra** landings accept both gliding and walking physics until the server's flag is
  processed. Rocket boosts are attributed to rockets spawned within 48 blocks of the player, which
  is lenient by design (the server spawns the rocket at its older view of a fast player).
- **Untested in the harness** (unit-tested or reasoned only): NoSlow with food, AutoCrystal/Timing
  (the crystal aura is caught first by BadPackets/Entity), HotbarMacro, UseRotation,
  AttributeSwap, AutoFish, BoatFly, FastUse and most BadPackets types against real cheats.
- **JumpReset is a supporting signal.** Skilled players jump-reset predictable trades at high
  rates, so only perfect 16/16 windows count and two are needed. The `jumpreset` profile is
  excluded from the default pass/fail set.
- **Blink and fake lag** are not detected as such. The transaction-based checks neutralise their
  effect on reach and velocity, and backtrack is detected through stale snapshots.
- **Client mods**: Mouse Tweaks-style inventory sweeps stay below ChestStealer/Burst's single-frame
  rule but can trip Inventory/ClickSpeed if the player moves while sweeping. Litematica easy-place
  and Tweakeroo fast placement place with fake rotations or without delay and are flagged as
  Place/* and FastPlace; servers that allow them should disable those checks.
- **Bedrock players** (Geyser/Floodgate, UUIDs with zero high bits) are not checked
  (`ignore-bedrock`): Geyser answers transaction pings at the proxy.
- **Memory**: like Grim, every player keeps its own palette-compressed copy of the chunks it has
  loaded (roughly 10 MB per player at view distance 10).
- Reach and Hitbox are evaluated against player targets only. The plugin supports Paper 1.21.1 /
  protocol 767 only; 1.21.2+ adds `CLIENT_TICK_END`, which would remove the idle-tick
  uncertainty.
- **Earlier results**: before this version the harness built arenas before bots arrived, so only
  the first arena had obstacles; the earlier scorecards mostly covered flat ground.
