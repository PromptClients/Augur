# Augur: prediction-based anticheat for Paper 1.21.1 + local verification harness

Augur (formerly Vigil) is a Paper 1.21.1 anticheat built on PacketEvents. It combines:

- **a movement prediction engine**: every movement packet is re-simulated with exact vanilla
  1.21.1 physics for every input the player could have pressed;
- **statistical combat analysis**: aim reaction latency, mouse-sensitivity GCD, click
  distributions and crosshair-entry latency, which a deterministic engine cannot see;
- **deterministic protocol and geometry invariants**: packet order, transactions, placement and
  attack ray geometry, inventory state.

It ships with a reproducible local harness. One command builds the plugin, starts a Paper test
server, makes scripted legit and cheating bots fight each other under simulated latency, and scores
detection rate, time to flag and false positives.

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
`--score-only` (re-score the last run) and `--seed N`. A full run takes about 20 minutes
(3 phases × 18 profiles × 2 bots).

To build only the plugin: `cd anticheat && ./gradlew test shadowJar` produces
`build/libs/Augur-0.1.0.jar`. When upgrading from Vigil, delete `plugins/Vigil*.jar` and rename
the `plugins/Vigil` data folder to `plugins/Augur`. The harness removes old Vigil jars
automatically.

## Results

Each run has 3 latency phases (50 / 120 / 200 ms RTT, ±20% jitter). In each phase, 18 subject
profiles (15 cheats, 3 legit) each fight a legit opponent for 60 s in their own arena, among slabs,
blocks and pillars. That gives 45 cheat sessions and 63 legit sessions per run. The final
configuration was run on two seeds:

| run | cheat sessions detected | within 30 s | time to flag | legit sessions flagged |
|---|---|---|---|---|
| default seed (1337) | 45/45 | 44/45 | mean 8.5 s, max 47.0 s | **0/63** (3 sub-threshold violations) |
| seed 9001 | 45/45 | 45/45 | mean 7.0 s, max 19.8 s | **0/63** (6 sub-threshold violations) |

The one slow detection is `aimassist_strong` at 200 ms on seed 1337 (47 s). Aim/Smooth is the
weakest-margin check (see limitations), and its cutoff is kept where it is to protect legit
players.

Time to first alert per profile, range over both seeds and all three latencies:

| profile | cheat behaviour | caught first by | time to flag |
|---|---|---|---|
| speed | 8% more movement per tick | Simulation/Offset | 0.7–1.2 s |
| fly | jump, then hover at the apex | Simulation/Offset | 0.8–2.1 s |
| nofall | onGround=true while falling | GroundSpoof/NoFall | 0.6–2.0 s |
| timer | 1.1× tick rate (physically consistent extra ticks) | Timer/Clock | 10.9–11.4 s |
| keepsprint | no 0.6× slowdown after sprint-hits | KeepSprint/Slowdown | 6.1–16.9 s |
| killaura | second target per tick, no swing, post-tick attacks | NoSwing, PacketOrder/Post, MultiAura | 0.4–1.2 s |
| silentaim | spoofed rotation the packet *before* the attack | Aim/Snap | 1.7–5.9 s |
| silentaim2 | spoofed rotation *in* the attack tick | Aim/Snap (attack-tick alignment) | 0.8–2.6 s |
| triggerbot | clicks only, and instantly, when the crosshair is on target | TriggerBot/Latency | 11.3–17.0 s |
| backtrack | renders the target 5 ticks old and hits that position | Reach/A, Backtrack/Stale | 1.5–27.1 s |
| invmove | keeps moving, rotating and fighting with its inventory open | Inventory/Rotate, /Move, /Action | 0.3–2.2 s |
| autototem | refills the offhand totem on the tick it sees the pop | AutoTotem/Reaction | 13.2–13.4 s (2nd pop) |
| reach | 3.12 reach + 92% knockback | Velocity/Horizontal, Simulation/Offset | 7.4–13.8 s |
| aimassist | Bezier assist + 11–14 CPS autoclicker | AutoClicker/Distribution | 10.5–14.3 s |
| aimassist_strong | high-gain assist, human clicks | Aim/Smooth | 16.7–47.0 s |
| legit, legit_timed, legit_inv, 18 opponents | vanilla behaviour, incl. real sprint-hits, inventory use and totem refills | nothing | – |

Measured margins on legit bots:

- Simulation: median offset 1e-5 blocks (prismarine's `Math.sin` against vanilla's sine table),
  against the 0.003 threshold.
- `legit_timed` lands about 20 real sprint-hits per session with zero KeepSprint flags.
- AutoTotem: legit refills take 9–16 ticks, the cheat 0–2, against a 2-tick cutoff.
- TriggerBot: legit miss rate 58–79%, the cheat 0%.
- Aim/Smooth: legit lag-0 response at most 0.358, the strong assist 0.46–0.75, against the 0.40
  cutoff.

`test-harness/results/scorecard-seed1337.{txt,json}` and `scorecard-seed9001.{txt,json}` hold
the full scorecards: per-check first-alert times, bot-side stats (hits, sprint-hits, cheat
ticks, spoofs, totem pops and refills) and telemetry summaries.

## Architecture

Everything runs on each player's Netty event loop. PacketEvents delivers both inbound decode and
outbound encode for a channel there, so per-player state needs no locks. The main thread only
refreshes a few Bukkit values (game mode, attributes, hand state, food) and sends one transaction
per tick.

- **Transactions** (`TransactionTracker`): a tagged Play PING goes out each tick. When the client
  answers ping N, it has processed everything sent before ping N. Every server-side fact is
  tagged with the last ping sent before it.
- **Client world replica** (`world/ClientWorld`): rebuilt per player from chunk, block-change and
  multi-block-change packets, exactly as that client saw them. A block change stays *pending* (old
  and new state both possible) until the ping after it is answered. The player's own placements and
  breaks are held as client predictions.
- **Block table** (`world/BlockTable`, `NmsBlockTableLoader`): built once at startup by reading the
  server's own block registry by reflection (Paper runs Mojang-mapped). It holds collision and
  outline shapes, friction, speed and jump factors, and movement tags for all 26,684 states, with no
  hand-maintained shape list. The 240 states whose shape depends on context are marked uncertain.
- **Lag-compensated client state** (`sim/ClientState`): attributes, effects, abilities and game mode
  are versioned. Each version becomes possible when the ping before it is acknowledged and certain
  when the ping after it is. It also models the vanilla sprint-modifier desync: attribute packets
  replace the modifier set the client's `setSprinting` maintains, so short W-taps can leave a client
  sprinting without the speed modifier.
- **Prediction engine** (`sim/Simulator`, `sim/PredictionEngine`): see below.
- **Entity reconstruction** (`TrackedEntity`): positions are decoded on the client's 1/4096 grid.
  Vanilla's 3-step interpolation is simulated under early and late transaction-timing bounds, and
  raw snapshots are kept for backtrack analysis.
- **Checks** extend `Check` and implement hooks: movement, prediction, attack and attack-resolved,
  place, dig, use, slot, click, close, entity action, pong, teleport and totem pop, plus a
  packet-order stream. VL decays linearly, and a flag becomes an *alert* at the check's `alert-vl`.
- **Alerts** go to `plugins/Augur/alerts.jsonl`, one JSON object per violation, with `alert: true`
  once VL crosses the threshold. They also go to the console and to throttled staff chat
  (`augur.alerts`). Optional `telemetry.jsonl` records every check's metrics for tuning.
  `/augur [player]` shows ping, recovered sensitivity and VLs.

### The prediction engine

`Simulator` reproduces one client tick of vanilla 1.21.1 movement on land and in air. It follows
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
- the vanilla client's tick structure: what happens before movement (attacks, the 0.6× sprint-hit
  slowdown, knockback) and what is sent after it.

`PredictionEngine` enumerates every hypothesis a legitimate client could have acted on:

- the 9 key combinations and jump;
- sprint, sneak and crouch state around toggles;
- item use, and sprint-hit slowdowns (worked out from attack strength, target type and
  knockback level);
- knockback and explosion velocity whose transaction window covers the tick, plus skipped idle
  ticks;
- every possible server-state version and sprint-modifier state;
- old and new block states around pending block changes.

It takes the hypothesis closest to the reported position. A vanilla client matches to floating
point. Unit tests run 2,000 random-input ticks over slabs, walls and ice with a worst offset below
1e-9.

When nothing fits, targeted relaxations name the cheat: no mandatory sprint-hit slowdown
(KeepSprint), no item-use slowdown (NoSlow), sprinting without forward input (OmniSprint), a jump
in mid-air (AirJump), or ignored knockback. The state is re-anchored to the reported position
every tick, so one unexplained tick never cascades.

## Checks

**Movement (prediction engine)**

| check | what it catches |
|---|---|
| Simulation/Offset | Any movement no legal input explains: speed, fly, step, high jump, strafe, packet criticals, mace fall-distance spoofing. Details include a kind label (`speed`, `fly-up`, `vertical`, `criticals`, `velocity`). |
| GroundSpoof/NoFall, /NoGround | onGround flag ≠ the ground state the explained move produced. |
| KeepSprint/Slowdown | A charged sprint-hit on a player always slows the vanilla client to 0.6× (client-side `RemotePlayer.hurt` returns true). |
| NoSlow/ItemUse | Movement without the 0.2× impulse slowdown while the server confirms an item in use. |
| Sprint/Omni | Sprint acceleration sideways or backwards. |
| Fly/AirJump | Jump impulse while airborne. |
| Velocity/Horizontal | Knockback scale below 98% (transaction-correlated fit). |
| Velocity/JumpReset | Perfect jump-reset rate over 16 standing knockbacks (statistical, see limitations). |
| Timer/Clock | **Transaction-clocked**: tick packets counted *in stream order* between two answered pings, against the server's send times of those pings. Upstream lag and bursts cannot affect it. Windows of 3/8/20/45 s catch blatant timers within seconds and 1.02× timers given time. |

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
| WallHit/Blocks | Every view ray reaching the target hits a block outline first (in both client-world views). |
| MultiAura/Targets | Two different entities attacked in one client tick. |
| NoSwing/Attack | An attack not followed by its arm swing in the same tick. |
| AttributeSwap/RoundTrip | Hotbar swap into the attack tick and back within a tick (mace attribute swap, auto shield-breaker). |
| HotbarMacro/Interact | The same round trip around placements or item use (AutoAnchor, place macros). |
| AutoCrystal/Timing | End crystals broken within ≤1 tick of becoming visible, 10 of 12 times, with almost no miss-swings. |
| UseRotation/Mismatch, /Snap | USE_ITEM carries the client's rotation in 1.21 and must equal the tick's rotation (silent AutoPot). Pitch snaps into an item use and straight back. |

**Packets, world interaction, inventory**

| check | what it catches |
|---|---|
| BadPackets/* | Pitch > 90°; non-finite or out-of-world positions; > 10-block single moves; duplicate rotation, slot, sprint or sneak packets (vanilla only sends changes); out-of-range slots; flight claims without permission; unknown or out-of-order transaction answers; unexpected teleport confirms; self-hits. |
| PacketOrder/Post | A tick-bound action (attack, use, place, dig, slot, sprint) sent after the tick's movement packet and before the next ping answer. Gated on movement on both sides, to exclude idle ticks. |
| Place/Face, /Reach, /Rotation, /Air | Scaffold, ghost-hand and far-place. Checks the clicked face against the eye's side of its plane and the hit point against range. The tick's exact view ray must hit the clicked block first, in both world views, and on full blocks the reported cursor must be where it hits. Also catches placing against air. |
| Dig/Geometry | Nuker, ghost-hand mining: digging a face the eye cannot see, or out of range. |
| Inventory/Rotate, /Move, /Action | Between a window click and the next CLOSE_WINDOW, vanilla cannot rotate, press movement keys (the engine proves no-key hypotheses fail), attack, place or use. Catches InventoryMove, AutoArmor and cleaners. |
| Inventory/ClickSpeed | Quick-moves on a different slot every single tick (same-tick bursts excluded, since vanilla shift+double-click makes them). |
| AutoTotem/Reaction | Ticks between the earliest moment a totem pop could have been processed (its transaction) and the refill click or offhand swap. This is an upper bound on reaction time; ≤ 1 tick flags. |

All thresholds live in `config.yml`.

## Test harness

- `run_tests.py` builds the plugin (unit tests + jar) and provisions `server/runtime`: a fresh
  superflat world, peaceful, PvP on, spawn protection 0, RCON on localhost with a random password,
  and the harness plugin config (telemetry on). It then runs each phase, scrapes `alerts.jsonl` and
  prints the scorecard. Exit code 0 means every cheat profile alerted within `--max-ttf` and no
  legit session alerted.
- `bots/run-scenario.js` runs one phase: a FIFO TCP latency/jitter proxy, one subject per profile
  plus a legit opponent each, and separate arenas with obstacles (slabs, blocks, 2-high pillars),
  Resistance V and saturation. Kill-aura arenas get an invulnerable armor stand as the second
  target. Totem arenas give the subject totems, no Resistance, and lethal `/damage` every 5 s.
  The runner refuses non-local hosts.
- `bots/lib/combat-bot.js` drives each bot **in vanilla tick order** by wrapping prismarine's
  `simulatePlayer`: aim, then clicks and attacks, then keys and sprint packets, then physics, then
  the movement packet. Bots apply vanilla's 0.6× sprint-hit slowdown and attack-strength rules.
  They ray-cast hits against the interpolated target view, *including* block line of sight. Every
  rotation-carrying packet gets an exact float rotation from the vanilla mouse pipeline
  (`lib/mouse.js`).
- Cheat behaviour is a small set of switches in `profiles.js`: movement scaling, hover, onGround
  spoofing, extra physically consistent ticks, skipped slowdown, extra targets, no swing, post-tick
  attacks, rotation spoofs, trigger clicking and a delayed target view.

## Research notes

- **Grim** (GPLv3) was studied for concepts only. No code was copied. Shared ideas: per-player
  world replica, transaction-based lag compensation, a prediction engine with uncertainty, and
  packet-order checks. Augur's own methods are listed below.
- **Polar** is closed source and cloud-based (packets are analysed off-server, with mitigation
  before punishment). Only its public description was available.
- Augur's own methods: stream-order (rather than wall-clock) timer accounting; aim-assist detection
  through visuomotor reaction latency; the sprint-modifier desync model; targeted relaxations that
  name the cheat; backtrack as "explained only by an older snapshot"; crosshair-entry latency with
  miss rate for TriggerBot; an upper-bound reaction-time measurement for AutoTotem from transaction
  tags; and a block table read from the running server instead of hand-written collision data.

## Limitations and deviations

- **No Fabric client mod.** Cheat behaviour exists only as scripted Mineflayer bot profiles that
  connect to the harness's own localhost server. A Fabric cheat client would be a working cheat
  usable anywhere, and could not run headless here anyway. Profiles model generic module
  behaviour, not any specific commercial client.
- **Legit baselines are synthesized, not recorded humans.** Thresholds for the statistical checks
  (Aim/Smooth, AutoClicker, TriggerBot, AutoCrystal, JumpReset, Inventory/ClickSpeed) were
  validated against modelled behaviour only. Enable `telemetry.enabled: true` and calibrate on
  real players before acting on them.
- **The engine's tolerance is set for the bots.** Vanilla clients match the simulator to about
  1e-9; prismarine physics (Math.sin, pre-1.21 collision) to about 1e-5. The default threshold
  (0.003 blocks) leaves margin for that. The engine also accepts the pre-1.21 collision and step-up
  rules as a legitimate alternative (older clients via ViaVersion use them, and so does
  prismarine), so collision-order differences never flag.
- **Not modelled by the engine** (those ticks are exempted and re-anchored, not flagged): fluids
  (water and lava physics, including waterlogged blocks), cobweb, powder snow, honey,
  scaffolding, bubble columns, elytra, riptide, vehicles, creative flight, entity scale ≠ 1,
  trapdoor ladders, context-dependent block shapes, and the 0.05/tick push from overlapping
  players (tolerated instead).
- **Untested in the harness** (unit-tested or reasoned only): NoSlow, placement and dig geometry,
  AutoCrystal, HotbarMacro, UseRotation, AttributeSwap, Inventory/ClickSpeed, and most BadPackets
  types against real cheats. Scaffold, crystal, mace and potion bots would need block-placement and
  item scripting the harness does not do yet. Inventory move and AutoTotem *are* exercised.
- **JumpReset is a supporting signal.** Skilled players jump-reset predictable trades at high
  rates, so only perfect 16/16 windows count and two are needed. The `jumpreset` profile is
  excluded from the default pass/fail set.
- **Blink and fake lag** are not detected as such. The transaction-based checks neutralise their
  effect on reach and velocity, and backtrack is detected through stale snapshots.
- **Memory**: like Grim, every player keeps its own palette-compressed copy of the chunks it has
  loaded (roughly 10 MB per player at view distance 10).
- Reach and Hitbox are evaluated against player targets only. The plugin supports Paper 1.21.1 /
  protocol 767 only; 1.21.2+ adds `CLIENT_TICK_END`, which would remove the idle-tick
  uncertainty.
