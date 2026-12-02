# Results

Each run has three latency phases (50 / 120 / 200 ms RTT, ±20% jitter, through a FIFO proxy).
In each phase, every gated subject profile plays 60 s in its own arena against an opponent: a
legit fighter, or a passive player in the building, looting and elytra arenas. A cheat session
counts as caught when one of the profile's expected checks alerts. A legit session (legit
subjects plus every opponent) fails on *any* alert. In 0.3.0 and 0.4.0 that gives 114 cheat
sessions and 192 legit sessions per run (38 cheat and 13 legit profiles); 0.5.0 adds three water
profiles (120 and 204), 0.6.0 four more (132 and 216), 0.7.0 five more (141 and 237), 0.8.0 four
cheat profiles (153 and 249), 0.9.0 seven cheat profiles and one legit (174 and 276), 0.10.0 one cheat profile (177 and 279),
0.10.0 round 11 one more (180 and 282), 0.11.0 two cheat profiles and one legit among plants (186 and 294),
0.12.0 and 0.13.0 the same (186 and 294), 0.14.0 one cheat and one legit
rocket profile (189 and 303), 0.15.0 the same (189 and 303).

## 0.15.0 (2026-12-02)

### Bot harness

The same gated profiles as 0.14.0 (189 cheat sessions and 303 legit sessions per run); the bots are
1.21.1 clients, so this checks that the 1.21.2+ rules left 1.21.1 judgement alone. Default
configuration, phases in two batches, the final jar.

| seed | cheat sessions caught | within 30 s | time to flag | legit sessions with an alert | legit sessions with a refused packet |
|---|---|---|---|---|---|
| 1337 | **189/189** | 186/189 | mean 6.9 s, max 46.0 s | **0/303** (72 sub-threshold violations) | **0/303** |
| 9001 | **189/189** | 186/189 | mean 6.8 s, max 39.5 s | **0/303** (49 sub-threshold violations) | **0/303** |

The three slower sessions on each seed are `aimassist` (37-46 s: AutoClicker's 400-click
stationarity requirement, by design). Guards refused packets in 22 and 19 cheat sessions.

### Slow-evidence sessions (360 s per phase)

`--profiles legit_fitts,stealer_tick,stealer_ms,legit_loot,legit_inv,assist_wander,legit_distant,killaura_nearest
--duration 360`, seed 1337 and, as a second run, seed 9001:

| profile | run 1 (1337): 50 / 120 / 200 ms | run 2 (9001): 50 / 120 / 200 ms |
|---|---|---|
| `stealer_tick` | Inventory/Fitts 305.7 / 114.7 / 96.0 s | 184.3 / 183.2 / 190.1 s |
| `stealer_ms` | Inventory/Fitts 73.8 / 68.8 / 86.4 s | 118.9 / 114.4 / 121.9 s |
| `killaura_nearest` | Reach/A at once; Probe/Ghost 94.1 / 97.8 / 193.7 s | Reach/A at once; Probe/Ghost 94.5 / 163.2 / 192.5 s |
| `assist_wander` | not caught (as in 0.14.0) | not caught |
| legit sessions | 1/36: `opp_linv_120` Reach/A at 172.5 s | 1/36: `lfitts_50` BadPackets/DuplicateRotation at 343.1 s |

Both legit alerts are bot artifacts in code this round did not touch. In run 1 an opponent bot hit
along its look ray at 3.30 blocks (closest point of the box 2.79): Mineflayer bots attack when the
closest point is within 3.0, a vanilla client only what its ray reaches within 3.0 (the grazing-ray
class of the 0.6.0 notes). In run 2, on a seed the slow group had not used before, the looting bot
sent rotation-only packets with an unchanged rotation around its loot windows (vanilla never
sends those), slowly enough that they reached the alert level only after 343 s.

### Real clients: 1.21.4 through ViaVersion

Every real-client arena, vanilla clients driven by the input driver, 240 s per batch, every movement
packet's prediction traced; the same seed for every version and engine. "Over" counts traced ticks
over the 0.003-block threshold (nearly all single re-anchor tails far below an alert).

| arena (clients) | 1.21.4, 0.14.0 engine | 1.21.4, 0.15.0 engine | 1.21.1, 0.15.0 engine |
|---|---|---|---|
| duel (2) | 2 / 11,288 | 0 / 11,278 | 0 / 11,412 |
| environment (4) | **4/4 alerted**, 523 / 20,166 | 2 / 20,374 | 10 / 20,452 |
| swim (4) | 31 / 23,874 | 2 / 23,412 | 4 / 23,442 |
| Ely Bounce (2) | 8 / 9,647 | 1 / 9,000 (12 / 9,556 before the elytra fixes) | 1 / 8,994 |
| crawl (2) | 3 / 9,856 | 2 / 9,877 | 6 / 9,869 |
| solid (4) | 10 / 23,460 | 2 / 23,194 | 2 / 22,985 |
| mobs (4) | 3 / 20,255 | 5 / 20,259 | 0 / 20,322 |
| crystal (2) | 5 / 10,267 | 1 / 10,466 | 0 / 9,820 |
| mace (2) | 1 / 10,863 | 3 / 10,972 | 1 / 10,820 |
| riptide (3) | **1 alerted** (SprintReset/Order), 3 / 15,066 | 4 / 15,117 | 5 / 15,040 |
| replayed VPT players (4) | 1 / 15,410 | 1 / 15,414 | not run |
| alerted clients | **5 of 33** | **0 of 33** | **0 of 29** |

### Real clients: new addons (Windows Sandbox)

Meteor 0.5.8 with meteor_tianyi 0.1.0, CapyAddon 1.0.7 or PathSeeker 1.0.8, default settings, 300 s
(the weapon swap retest 240 s); fighting clients against a vanilla opponent, the others alone with two
vanilla wanderers. Every vanilla client was clean.

| client, module | first alert after the module went on |
|---|---|
| tianyi KillAura+ | Reach/A 21.0 s |
| tianyi primed-crit-spoof | Timer/Drift 43.9 s |
| tianyi Criticals+++ / SmartCriticals | Simulation/Offset 1.1 s |
| tianyi hover | GroundSpoof/NoGround 1.8 s |
| tianyi ElytraDurabilityFreeze | BadPackets/FallFlying 0.7 s |
| tianyi WeaponSwapAttack (mace) | PacketOrder/Post 1.7 s |
| CapyAddon HitboxDesync (24 toggles) | Simulation/Offset 2.0 s |
| CapyAddon AutoBurrow | never acts (no event annotation on its tick handler) |
| PathSeeker ElytraFlyPlusPlus | not run (crashes without Baritone's API build) |

## 0.14.0 (2026-12-01)

### Bot harness

81 gated profiles: 0.13.0's 79 plus `legit_rocket` and `fireworkbox` (189 cheat sessions and 303 legit
sessions per run). Probe/Ghost runs on every bot (its default `mode: always`). Default configuration,
phases in two batches, the final jar.

| seed | cheat sessions caught | within 30 s | time to flag | legit sessions with an alert | legit sessions with a refused packet |
|---|---|---|---|---|---|
| 1337 | **189/189** | 186/189 | mean 6.7 s, max 46.2 s | **0/303** (70 sub-threshold violations) | **0/303** |
| 9001 | 188/189 | 186/189 | mean 6.7 s, max 41.6 s | 1/303 (63 sub-threshold violations) | **0/303** |

The slow sessions are `aimassist` on both seeds (39-46 s: AutoClicker's 400-click stationarity
requirement, by design); at 120 ms on seed 9001 it was not flagged within its 60 s, as in 0.13.0's
first seed-1337 run. `fireworkbox` was caught by Simulation/Offset in 3.5-4.5 s at every latency on both
seeds and `legit_rocket` was clean. The legit alert on seed 9001 was the opponent of the tick-base bot at 50 ms:
it reported standing about half a block above where Augur's world had ground (five movement packets
without a position while the engine had it falling, then a vertical offset of 0.5), the opponent world
desync of 0.3.0 and 0.5.0; no ghost had stood near it for 3.6 s and no push was involved. Probe/Ghost
ran 5,357 rounds on the seed-1337 bots (none of which targets a ghost): mean coin x response +0.008
(z = 0.84), and no Probe/Ghost violation in either seed.

### Slow-evidence sessions (360 s per phase)

`--profiles legit_fitts,stealer_tick,stealer_ms,legit_loot,legit_inv,assist_wander,legit_distant,killaura_nearest --duration 360` (seed 1337):

| profile | 50 ms | 120 ms | 200 ms |
|---|---|---|---|
| `stealer_tick` | Inventory/Fitts 211.7 s (ChestStealer/Reaction 55.1 s) | 68.4 s (Reaction 21.4 s) | 150.4 s (Reaction 47.9 s) |
| `stealer_ms` | Inventory/Fitts 82.5 s | 83.9 s | 69.8 s |
| `killaura_nearest` | Reach/A 1.1 s; Probe/Ghost 79.3 s, Probe/Decoy 146.9 s | Reach/A 1.4 s; Probe/Ghost 147.9 s | Reach/A 0.3 s; Probe/Ghost 152.7 s |
| `assist_wander` | not flagged (53 of 72 ghost rounds matched) | not flagged (53/71) | not flagged (49/69) |
| `legit_fitts`, `legit_loot`, `legit_inv`, `legit_distant` and every opponent | clean | clean | clean |

0/36 legit sessions alerted (103 sub-threshold violations), no refused packet. Probe/Ghost caught the
nearest-target aura at every latency, Probe/Decoy only at 50 ms (it needs a 12-degree turn within
~100 ms of the client drawing the decoy). `assist_wander` matched the ghost's side in 71-74% of its
rounds; at that rate the martingale needs about a hundred rounds, more than a 360 s session gives at
the default spacing. The legit bots' 2,192 ghost rounds in this run averaged +0.016 (z = 1.05).

### Probe/Ghost null runs

- Bots: six legit profiles at three latencies, 240 s (`legit`, `legit_distant`, `legit_kite`,
  `legit_timed`, `legit_wtap`, `legit_lake` and their opponents): 1,608 rounds, mean -0.0045
  (z = -0.25). One legit alert in that run, `legit_timed` at 50 ms: four sub-threshold speed offsets of
  0.05-0.13 within 1.7 s, one to three ticks after knockback the Velocity check had matched, with no
  push or velocity candidate open (the same bot pattern appears 3-14 times per gate in the round 7 and
  round 12 logs, below the alert).
- Real clients: 659 rounds from ten vanilla clients (six wanderers beside the sandbox runs, two
  wanderers and a duel pair on the host): mean +0.017 (z = 0.5), no alert.

### Real clients

- Mobs (`--scenario mobs`, four vanilla clients, 240 s, every movement packet traced, the same seed
  twice): with mob pushes off (the 0.13.0 engine, `simulation.mob-pushes: false`) all four were alerted
  (92-163 Simulation/Offset alerts each, Sprint/Omni), 548 of 19,827 predicted ticks over the
  threshold, worst 0.079; with 0.14.0 none, 2 of 19,760 over the threshold, worst 0.016, 741 ticks
  explained by a push.
- Probe/Ghost in Windows Sandbox (`r15-ghost-a/b/c.json`, each module on a client wandering alone,
  300 s): Meteor KillAura 120.7 s (66 of 67 rounds on the ghost's side), LeavesHack Aura 123.9 s
  (64/65), BlackOut Kill Aura+ 123.5 s (63/64), Wurst Killaura at FOV 120 182.3 s (59/63), Wurst
  AimAssist with its invisibility filter off 188.0 s (54/59), Meteor Rejects AimAssist 197.9 s (57/63);
  not caught by it: Wurst AimAssist with defaults (skips invisible entities: 30/57), ThunderHack Aura
  (32/55) and ThunderHack AimBot's AimAssist mode (20/37). Earlier first alerts by other checks:
  Meteor KillAura Simulation/Offset 17.6 s, BlackOut PacketOrder/Post 14.7 s, Wurst Killaura
  Simulation/Offset 20.3 s. The six vanilla wanderers were clean. Monitor verdicts: Meteor's known
  lookups only.

## 0.13.0 (2026-12-01)

### Bot harness

The same 79 gated profiles as 0.12.0 (186 cheat sessions and 294 legit sessions per run); the
Inventory/Fitts profiles need minutes of looting and run with the slow-evidence group below. Default
configuration, phases in two batches, the final jar (every round-14 change included).

| seed | run | cheat sessions caught | within 30 s | time to flag | legit sessions with an alert | legit sessions with a refused packet |
|---|---|---|---|---|---|---|
| 1337 | 1 | 185/186 | 182/186 | mean 6.6 s, max 49.0 s | 1/294 (55 sub-threshold violations) | 0/294 |
| 1337 | 2 | **186/186** | 183/186 | mean 6.7 s, max 41.0 s | **0/294** (65 sub-threshold violations) | **0/294** |
| 9001 | 1 | **186/186** | 182/186 | mean 6.9 s, max 42.8 s | **0/294** (56 sub-threshold violations) | **0/294** |

The committed scorecards are the second seed-1337 run and the seed-9001 run. The slow sessions are
`aimassist` on every run (37-43 s: AutoClicker's 400-click stationarity
requirement, by design) and `aimassist_strong` at 50 ms (49.0 s and 32.7 s). In the first seed-1337
run `aimassist` at 120 ms was not flagged within its 60 s, and the kill-aura bot's legit opponent at
200 ms drew an Aim/Smooth alert on the early-response path (0.917 against the 0.85 bar, t 8.5): the
bot-side margin documented in round 11 (Aim/Smooth is calibrated on bots and replays), in code this
round does not change at scale 1. An earlier, superseded seed-1337 run (before the last two engine
changes) had 186/186 and one legit Velocity/Horizontal alert in the cobweb arena, the bot class of
0.8.0 and round 13; the Velocity change above is its likely cause.

### Slow-evidence sessions (Inventory/Fitts, 240 s per phase)

`--profiles legit_fitts,stealer_tick,stealer_ms,legit_loot,legit_inv --duration 240` (seed 1337):

| profile | 50 ms | 120 ms | 200 ms |
|---|---|---|---|
| `stealer_tick` (random 2-4 ticks, random order) | Inventory/Fitts 136.7 s (ChestStealer/Reaction 131.6 s) | 89.8 s (Reaction 80.8 s) | 146.1 s (Reaction 83.2 s) |
| `stealer_ms` (100 ms + random 0-100 ms, slot order) | Inventory/Fitts 83.1 s | 97.5 s | 97.9 s |
| `legit_fitts`, `legit_loot`, `legit_inv` and every opponent | clean | clean | clean |

0/24 legit sessions alerted (71 sub-threshold violations), no refused packet. An earlier run with the
first null (0.2) caught both stealers at 60-90 s and showed one Inventory/ClickSpeed alert on
`legit_fitts` at 120 ms: an idle client's clicks counted as consecutive ticks (fixed, see the
changelog).

### Real clients

- Scale (`--scenario scale`, five wandering vanilla clients at 0.5x, 0.75x, 1.5x, 2x and one resized by
  the server every 12 s): 300 s, 32,245 movement packets, no violation of any check. A traced 180 s
  run predicted 19,113 ticks (5.8% left out: idle packets, teleports, a 2x box teleported against a
  wall, three scale-change ticks) with five over the 0.003 threshold and no alert; one of them (0.095)
  was a tick the client still moved with its old box after shrinking (vanilla resizes after the move),
  now exempt. After that fix (resized every 6 s): 19,208 predicted ticks, one over the threshold (a client that grew against a ladder wall, its box starting inside it), no violation reached an alert.
- Looting (Windows Sandbox, `r14-stealers.json` with `--scenario loot`, 300 s, a scattered loot chest
  per client): two vanilla looters at real players' pace (VPT move times; 717 clicks, 52 chests) had
  no violation of any check. Meteor auto-steal "humanised" (120 ms + random 0-100 ms, 250 ms first
  click): Inventory/Fitts at 209 s, nothing else. Meteor's defaults, ThunderHack ChestStealer and Wurst
  AutoSteal: ChestStealer/Reaction at 29.4, 32.4 and 75.1 s, then Inventory/Fitts too (about 160, 70
  and 240 s). Each Fitts alert came after 95-112 judged moves with a mean y of -0.01 to 0.00.
- New clients in Windows Sandbox (default settings, 240 s, legit vanilla opponents or wanderers in
  every run, none of which alerted): LeavesHack Aura (KeepSprint/Slowdown 29.1 s, then Reach/A,
  Aim/*, TriggerBot/Latency, Probe/Decoy), AutoCrystal (Inventory/Rotate 2.2 s, Place/Exact),
  AutoAnchor (BadPackets/Slot 0.5 s), FireworkElytraFly in its chestplate-swap "durability" mode
  (Inventory/Rotate 37.4 s and 25.6 s, Simulation/Offset), scaffold+ (BadPackets/Slot 18.7 s),
  AutoArmorPlus (Inventory/Instant 0.7 s), Nuker+ with PacketMine+ (Dig/Sequence 5.1 s; a first run toggled names that do not exist); WaveXin Better Elytra Fly
  (Simulation/Offset 0.6 s at its default 1.8 blocks per tick, 0.9 s at 1.0). HCsCR (crystal and
  anchor optimizer) in crystal PvP: two clients, 7,073 movement packets, no violation of any check;
  monitor verdict CLEAN. LeavesHack, WaveXin and the stealers' clients showed nothing on the machine
  beyond Meteor's known `meteorclient.com` request.

## 0.12.0 (2026-12-01)

### Bot harness

The same 79 gated profiles as 0.11.0 (186 cheat sessions and 294 legit sessions per run); no
profile was added, since prismarine physics, which the bots use, has no trapdoor-ladder rule and no
collisions with boats (the real clients cover those). Default configuration, phases in two batches.

| seed | run | cheat sessions caught | within 30 s | time to flag | legit sessions with an alert | legit sessions with a refused packet |
|---|---|---|---|---|---|---|
| 1337 | 1 | 185/186 | 182/186 | mean 6.9 s, max 43.5 s | 1/294 (72 sub-threshold violations) | 0/294 |
| 1337 | 2 | **186/186** | 182/186 | mean 6.8 s, max 59.1 s | **0/294** (55 sub-threshold violations) | **0/294** |
| 9001 | 1 | **186/186** | 181/186 | mean 7.3 s, max 53.2 s | **0/294** (68 sub-threshold violations) | **0/294** |
| 9001 | 2 | **186/186** | 181/186 | mean 7.5 s, max 51.2 s | **0/294** (66 sub-threshold violations) | **0/294** |

The slow sessions are `aimassist` on every run (37-46 s: AutoClicker's 400-click stationarity
requirement, by design), and one each of `crystalaura_norot` at 50 ms (59.1 s, 20 placements),
`aimassist_strong` at 200 ms (53.2 s) and `tickbase` at 200 ms (31.1 s), and in the second seed-9001
run `tickbase` at 120 and 200 ms (51.2 s and 40.1 s; flagged by Simulation/Offset at 16.7 s first). The
committed scorecards are the second runs of each seed. In the first seed-1337 run
`aimassist` at 200 ms was not flagged within its 60 s, and the legit web-breaking bot at 120 ms drew
a Velocity/Horizontal alert in the cobweb arena (knockback ratios 0.01-0.78 in single ticks; the
vertical one is exactly a tick of gravity and drag early, (0.4 - 0.08) × 0.98): the bot-side cobweb
class seen in 0.8.0 (two such alerts on seed 9001), in a part of the engine this round did not touch.
The rerun had none.

### Real clients

- Solid things (`--scenario solid`, four vanilla clients teleported every 15 s onto trapdoor
  ladders, a ladder with a mismatched trapdoor, parked boats, a shulker box step and beside a shulker
  with no AI, wandering in between): the first run had no alert in 22,689 movement packets (3 over
  the threshold, each on the first tick after a re-anchor), but 1,461 ticks were left out near boats:
  the clients push the boats about, and the server's periodic re-sync of a parked boat's unchanged
  position counted as movement. With "still" meaning both interpolation bounds converged on the
  boat's position, and only ticks whose touch region reaches a moving boat left out, the second run
  (with the two Ely Bounce clients) left out 263 ticks; 23,916 movement packets of the four
  solid-arena clients were predicted, 7 over the threshold (re-anchors again), no alert.
- Ely Bounce (`--scenario ely`, two clients with an elytra, 300 s, 12,330 movement packets): no
  alert. Each client's first glide drew one BadPackets/FallFlying violation and walking physics: the
  elytra was given by a command and used within the round trip, before Augur's main-thread snapshot
  saw it; fixed (a server-sent elytra in the chest slot is usable at once). Rerun after the fix
  (200 s, 7,544 movement packets): no FallFlying violation, one tick over the threshold (a client's
  first jump after joining).

- Windows Sandbox, the BlackOut addon (`thirdparty/blackout-*.json`, five runs of 240 s, one module
  per client, see [solid things and BlackOut](research/solid-things-and-blackout.md)): Kill Aura+
  23.5 s, Auto Crystal+ 7.1 s, Offhand+ 17.5 s, Speed+ 1.4 s, Flight+ 2.7 s, Step+ 7.8 s, Packet Fly
  0.4 s, Jesus+ 4.4 s, Strict No Slow with Meteor's NoSlow 0.2 s, Ping Spoof 6.1 s, Anti Aim 0.5 s;
  Tick Shift 5.3 s and 3.7 s in a retest that stands still before sprinting (in the wandering run it
  never banked a tick). Sprint+ Rage has no effect on 1.21.1; Auto Crystal+ with ID prediction placed
  two crystals in 240 s (not exercised). The ten vanilla opponents and wanderers and the vanilla
  stop-and-go control stayed clean; the monitor found nothing beyond Meteor's own version check.
- Windows Sandbox, Marlow's Crystal Optimizer (`thirdparty/legit-crystal-optimizer.json`, two clients
  in crystal PvP for 240 s against vanilla opponents, 28 and 38 crystals placed): no alert, monitor
  clean.

## 0.11.0 (2026-11-30)

### Bot harness

79 gated profiles (three new, in a meadow of short grass, ferns and flowers: `legit_meadow`,
`speed_meadow`, `fly_meadow`), so 186 cheat sessions and 294 legit sessions per run. Default
configuration, phases in two batches.

| seed | cheat sessions caught | within 30 s | time to flag | legit sessions with an alert | legit sessions with a refused packet |
|---|---|---|---|---|---|
| 1337 | **186/186** | 182/186 | mean 7.0 s, max 50.8 s | **0/294** (57 sub-threshold violations) | **0/294** |
| 9001 | **186/186** | 183/186 | mean 6.8 s, max 42.4 s | **0/294** (66 sub-threshold violations) | **0/294** |

The slow sessions are `aimassist` on both seeds (37.3-50.8 s: AutoClicker needs 400 clicks of
stationary tempo, as in every round) and `fastbreak` at 200 ms on seed 1337 (30.5 s). On the 0.10.0 build the
meadow speed bot took 32.5 s at 50 ms (it was caught only when it wandered off the plants) and a legit
bot in the meadow drew an alert; on 0.11.0 the meadow profiles flagged in 0.7-1.6 s.

### Real clients

- Environments (`--scenario env`, four vanilla clients, two in leather boots, teleported through
  plants, bamboo, dripstone, scaffolding with a hanging bridge, up and down bubble shafts and a
  powder snow pit every 7 s): the first runs drew alerts, each an engine gap (see the changelog); the
  last run had 23,057 movement packets, none over the threshold, and no alert.
- Shallow water and staircases (`--scenario shallow`, three clients wading and sprint-swimming in a
  lake one and two blocks deep, sprinting up four-block staircases): no alert in 14,026 movement
  packets after the forced-crawl fix (the run before it had two clients alerted under a carpet over
  the water).
- Windows Sandbox, `thirdparty/env-cheats.json` (Meteor 0.5.8 in the env arena): Jesus walking on
  powder snow without boots 69.6 s, Collisions (solid powder snow) 38.9 s, Spider 26.5 s, Speed 0.3 s;
  FastClimb reached violation level 2.48 over each short climb without an alert (Simulation now keeps
  full weight for climbing violations; see below); the vanilla client in the same arena stayed clean.
  The monitor found nothing new (Meteor contacts meteorclient.com, as before).
- Windows Sandbox, `thirdparty/env-fastclimb.json` (after the climbing-weight change): one of two
  FastClimb clients alerted (219 s). Every climbing tick is flagged (0.08-0.17 blocks over the
  vanilla climb), and the alert needs about five consecutive climbing ticks (1.4 blocks at FastClimb's
  speed); the driver mostly climbed two or three ticks at a time. The vanilla client stayed clean.
- Probes on for everyone (`AUGUR_PROBE_ALWAYS=1`, duel, wander and crowd, eight vanilla clients,
  300 s): 235 Probe/Lag rounds (104 near, 131 far), one far round with a held answer, no Probe/Lag
  or other alert.
- Probe/Lag against the harness bot `fakelag` (default configuration, 420 s): 22 lag rounds, near
  decoys held 9 of 10, far 3 of 12; not enough rounds for an alert (about 26 near rounds are needed
  against a 300-600 ms hold, as in the unit tests), and the bot's packet bursts stall the Node
  process all bots share, which other checks flag.

### Real survival recordings

GamingDatasets' ten hours of survival with world state (see [human data](research/human-data.md)):
665,175 predicted ticks in the players' own worlds, 92.4% exact, 1.38% over the threshold (mostly in
water and on stairs; real 1.21.1 clients doing the same were exact, so most likely a later 1.21
client); 363,288 rotations through the rotation checks with no alert.

## 0.10.0 (2026-11-29)

### Bot harness

76 gated profiles (one new: `instacart`), so 177 cheat sessions and 279 legit sessions per run.
Default configuration, phases in two batches.

| seed | cheat sessions caught | within 30 s | time to flag | legit sessions with an alert | legit sessions with a refused packet |
|---|---|---|---|---|---|
| 1337 | **176/177** | 174/177 | mean 7.0 s, max 40.6 s | **0/279** (57 sub-threshold violations) | **0/279** |
| 9001 | **177/177** | 174/177 | mean 7.2 s, max 44.7 s | 1/279 (60 sub-threshold violations) | **0/279** |

The legit alert on seed 9001 is an opponent at 120 ms: a pre-1.21 step-up followed by a 0.5-block
rise and a few unexplained ticks, the bot-side world desync class of earlier rounds (nothing in it
involves riptide, crawling or the decoy probe). The one cheat session not caught on seed 1337 is `aimassist` at 200 ms (AutoClicker needs 400 clicks
of stationary tempo; its other two sessions took 37.1 and 40.6 s, as in 0.9.0). `instacart` was
caught in all three phases (Place/Exact 4.9-6.2 s, ActionOrder/Tick and Place/Multi 7.0-13.3 s).

**Probe/Decoy and the timer checks.** The first two full runs had Probe/Decoy on for every player
(`mode: always`): 41 and then 102 of 279 legit sessions alerted, every one on Timer/Clock or
Timer/Balance, in bursts where nearly every bot of a phase flagged in the same minute (1,108 Timer/Clock
alerts in one minute of the second run). The first run's decoy rounds sent a ping of their own in the
middle of a tick, which Timer/Clock does not expect; the second run used the next per-tick ping
instead and was worse. An A/B of the 50 ms phase with only the decoy probe switched off had 0 of 93.
The real vanilla clients (835 decoy rounds) had no Timer violation, the bots' alerts were synchronised
across all of them, and all bots run in one Node process: the evidence points at that process
stalling and catching up, but the mechanism was not found. Probe/Decoy therefore runs on suspects by
default (the third run above). In a probe session (`killaura_nearest` against three legit profiles,
240 s per phase), the aura bot was caught by Reach/A and Aim/Sensitivity within 9 s, and Probe/Decoy
confirmed it at 91.8 s at 50 ms but not within 240 s at 200 ms, where its real opponent was often
the nearer target; the legit sessions were clean (0 of 14).

### Real clients

Real vanilla clients, 1.21.1, headless, the driver's model input (details in
[research/real-clients.md](research/real-clients.md#round-10-riptide-crawling-the-decoy-probe-and-the-jail)):

| run | clients | legit alerts |
|---|---|---|
| duel + riptide (rain, pool; riptide I and III), jailed, 240 s | 5 | 1 (Place/Rotation: eye 0.4 missing, fixed) |
| crawl + crowd, 180 s | 6 | 0 |
| mace + crystal + wander, 180 s | 6 | 0 |
| swim + 2 replays, 180 s | 6 | 0 |
| duel + riptide, jailed, 300 s, after the eye fix | 5 | 1 (Simulation: spin window, fixed) |
| duel + riptide, jailed, 300 s, final | 5 | **0** |

Probe/Decoy ran for every client in these runs: 835 rounds, 138 with a response, 64 matching the
decoy's side (46%; the null is 50%), highest log-wealth 1.16 against the alert at 13.8.

### Round 11 (2026-11-30): bot harness

77 gated profiles (one new: `noslow_lag`), so 180 cheat sessions and 282 legit sessions per run,
on the final round 11 build (Timer/Drift, the respawn rule for attacks, Aim/Smooth's two new bars,
the bots' elytra fix). Default configuration, phases in two batches.

| seed | cheat sessions caught | within 30 s | time to flag | legit sessions with an alert | legit sessions with a refused packet |
|---|---|---|---|---|---|
| 1337 | **180/180** | 174/180 | mean 7.7 s, max 47.6 s | **0/282** (69 sub-threshold violations) | **0/282** |
| 9001 | 179/180 | 175/180 | mean 7.3 s, max 42.4 s | **0/282** (61 sub-threshold violations) | **0/282** |

- **Two earlier runs of this round each had one legit alert; both are fixed.** On seed 1337 of
  the first run, `legit_elytra` at 120 ms alerted on Simulation/Offset: the bots' physics ended a
  glide on touch-down, which the vanilla client never does, and the landing fell inside a pending
  teleport, so the server (which ignores movement until the teleport is confirmed) never ended the
  glide either. A vanilla client glides on after the teleport; the bot fell. The bots now keep the
  glide until the server ends it (Augur unchanged; a 240 s check of the elytra profiles was clean).
  On seed 9001 of the second run, `opp_adouble_200` reached Aim/Smooth's lag-0 verdict (0.48, t 5.6)
  with only 0.50-0.53 over lags 0 and 1; Aim/Smooth's `min-persist` is now 0.6.
- **The miss** is `aimassist_strong` at 200 ms on seed 9001: in that fight its lag-0 response never
  passed 0.33 and its early response 0.78, so neither verdict was reached, and 0.10.0's bars would
  not have caught it either. Its other 29 sessions in this round's runs and the 0.9.0 and 0.10.0
  gates were caught in 16.7-35.7 s, and a 240 s run of the aim profiles on the final build in 17.8-22.7 s;
  there, 297 of its evaluations met every other lag-0 condition, all with a persistence of 0.65 or
  more, against the new 0.6 bar.
- **Slow sessions** (beyond 30 s): `aimassist` 39.5-47.6 s (AutoClicker's 400-click
  stationarity, as before), `keepsprint` 46.5 s and `collidespeed` 38.2 s at 50 ms and
  `aimassist_strong` 35.7 s at 50 ms on seed 1337, `tickbase` 37.3 s at 200 ms on seed 9001.
- `noslow_lag` was caught in all six sessions within 0.4-1.0 s (NoSlow/ItemUse).
  Timer/Drift flagged only cheat profiles (`timer`, `mspoof`, `veldig`), never a legit session,
  not even below the alert threshold.

### Round 11 (2026-11-30): clients in Windows Sandbox

Real 1.21.1 clients with third-party mods, each inside a disposable Windows Sandbox VM with no
network adapter and the malware monitor on ([research/sandbox.md](research/sandbox.md)), against
legit vanilla opponents or next to vanilla wanderers, 240-300 s, the default configuration (Probe/Aim,
Probe/Totem and Probe/Decoy on suspects only). Per-module results are in
[research/clients-r11.md](research/clients-r11.md).

| | |
|---|---|
| VM runs | 16 (plus 2 monitor self-tests) |
| cheat modules caught | Meteor closet/medium (reach, hitboxes, velocity, bundle, criticals, auras, timer with Timer/Drift), Wurst TriggerBot, glazed (AimAssist, HumanTriggerBot, JumpResetMacro, BreachSwap), Meteor Rejects (AimAssist, KnockbackPlus, Boost, PacketFly, Glide, FullFlight, Jetpack), Trouser-Streak (MaceKill, TPFly, FlightAntikick), MeteorPlus Freeze |
| not caught | glazed TapResetMacro, Rejects NoJumpDelay (both legal inputs), Wurst AimAssist at 120-200 degrees/s (also with every probe on every player for 300 s) |
| legit clients (vanilla opponents and wanderers, Lithium, Mouse Tweaks, Item Scroller, Tweakeroo + Xaero's Minimap + Freelook) | **1 alert in 57 legit sessions** (the two Inventory Profiles Next clients counted separately below): a vanilla opponent clicking a player it had just killed while the server respawned that player 28 blocks away (Reach/A; fixed: attacks are judged once the client has seen the target's latest spawn) |
| Inventory Profiles Next (Auto Refill on by default) | alerted: AutoTotem/Reaction, Probe/Totem (12 of 12 stimuli), Inventory/Move: its Auto Refill is an AutoTotem |
| monitor verdicts | no client stole or persisted anything; Aoba SUSPICIOUS (Discord URL handler that outlives it), the rest phone home only or clean; the stealer-like canary MALICIOUS-LOOKING with all 8 actions |

**Real PvP replays (round 11).** All 1,529 PvP-tagged Replay Center replays: 965 usable players,
247 hours, 61,832 attacks. Aim/Smooth's early-response bar raised from 0.75 to 0.85 (two real
players alerted at 0.75, four reached 0.757-0.796); after it, 0 alerts. Velocity/JumpReset's inputs
measured on 2,956 real knockbacks (1.4% exact-tick jumps, best 16-window 3/16).

## 0.9.0 (2026-11-29)

### Bot harness

75 gated profiles (eight new: `legit_mace` and the cheats `mace_spoof`, `stunslam`, `stunslam_post`,
`breachswap_silent`, `pearlcatch`, `windcharge_macro`, `elytraswap`), so 174 cheat sessions and 276
legit sessions per run. Default configuration, phases in two batches. Since 0.9.0 a legit session
also fails if a guard refused one of its packets.

| seed | cheat sessions caught | within 30 s | time to flag | legit sessions with an alert | legit sessions with a refused packet |
|---|---|---|---|---|---|
| 1337 | **174/174** | 170/174 | mean 7.4 s, max 49.4 s | **0/276** (61 sub-threshold violations) | 3/276 (fixed, see below) |
| 9001 | **174/174** | 171/174 | mean 7.0 s, max 40.8 s | 3/276 (60 sub-threshold violations) | 2/276 (fixed) |
| 9001, confirmation (16 profiles incl. every one above, final build) | **33/33** | 33/33 | mean 6.1 s, max 23.1 s | **0/63** | **0/63** |

**The refused packets.** These full runs used a first `move-offset` of 0.02 blocks: the move guard
refused a hit after *any* Simulation flag, and five legit bot sessions had one of their single weak
engine flags (0.04-0.40 blocks, which Simulation itself never alerts on alone) right before a hit.
Real vanilla clients peaked at 0.51 blocks (crystal explosions). A fake smash needs a fake fall of
more than 1.5 blocks, so the final threshold is 1.0: every legit refusal of both runs had an offset
at or below 0.40 and would not happen, while Wurst MaceDMG's 22.4-block fakes and Meteor's
1.5-block spoofs are still refused (108 and 58 hits in the real-client runs). The confirmation run
with the final build ([scorecard](../test-harness/results/scorecard-confirm-guard-9001.txt)) had no
legit refusals; the guard refused 355 of `mace_spoof`'s hits.

**The alerts on seed 9001** are the bot-side desync class of earlier rounds at 200 ms with more
bots per batch: `ltimed_200` and `opp_tglide_200` Simulation/Offset (a sprinting speed offset of
0.12 and a ground mismatch of 0.30), and `lcrowd_200` one Reach/A violation of 3.16 blocks in the
crowd arena (weight 2, alert line 2). The legit sub-threshold violations are at the 0.8.0 level
(Simulation 47-48 per run against 37-41). None of them was in the confirmation run.

**Slow sessions**: `aimassist` 39-49 s (AutoClicker's stationarity requirement, by design) and one
`tickbase_200` at 33.2 s on seed 1337.

| new profile | first alert | time (both seeds) |
|---|---|---|
| `mace_spoof` | Simulation/Offset, BadPackets/Position | 0.41-5.6 s |
| `stunslam` | ActionOrder/Tick (attack-slot-attack) | 0.67-3.2 s |
| `stunslam_post` | PacketOrder/Post, ActionOrder/Tick | 0.81-8.1 s |
| `breachswap_silent` | ActionOrder/Tick (attack-then-slot) | 0.56-3.3 s |
| `pearlcatch` | ActionOrder/Tick (use-slot-use) | 8.2-13.4 s |
| `windcharge_macro` | UseRotation/Mismatch, ActionOrder/Tick | 8.1-11.6 s |
| `elytraswap` | ActionOrder/Tick (use-then-slot) | 8.8-16.7 s |
| `legit_mace` | clean on both seeds and all phases, no refused packet | |

### Real clients

Final runs with 0.9.0: **0 of 22 legit vanilla clients alerted, none had an ActionOrder violation
or a refused packet** (duels, crystal PvP, mace PvP with about 20 wind-charge jumps each, wanderers,
a crowd, replays, the legit opponents of every module). Wurst MaceDMG caught 14-16 s after it was
switched on, Meteor Criticals' smash option 2.7-18.5 s, both with their smashes refused;
ThunderHack AutoCrystal caught on its first crystal, with ActionOrder/Tick (break and place in one
tick) 1.3 s later, the first real client that check caught; ThunderHack AutoTotem 31.3 s. Meteor's
CrystalAura and AnchorAura never placed in 240 s against opponents at 80% resistance (as in round
8). See [research/real-clients.md](research/real-clients.md#round-9-mace-pvp-the-tick-order-and-the-guards).

### Performance

`PacketCostBench` (a walking, fighting client through the full check set, idle machine): a ping
answer 2.61 -> 1.95 us, a movement packet 3.04 -> 2.85 us, an attack 0.58 us, a swing 0.40 us.

## 0.8.0 (2026-11-29)

### Bot harness

67 gated profiles (four new cheat profiles: `crystalaura_exact`, `crystalaura_norot`,
`autototem_delay`, `autodoublehand`), so 153 cheat sessions and 249 legit sessions per run (the new
profiles' opponents are legit sessions). Default configuration, phases in two batches.

| seed | phase batches | cheat sessions caught | within 30 s | time to flag | legit sessions flagged |
|---|---|---|---|---|---|
| 1337 | 2 | **153/153** | 150/153 | mean 7.3 s, max 41.8 s | **0/249** (50 sub-threshold violations) |
| 9001 | 2 | **153/153** | 150/153 | mean 7.3 s, max 43.2 s | 2/249 (66 sub-threshold violations) |

The three sessions past 30 s on each seed are `aimassist` (37-43 s, AutoClicker's 400-click
stationarity requirement, by design). The two legit alerts on seed 9001 are Velocity/Horizontal in
the cobweb arena (`opp_lweb_120`, `lwbreak_200`, knockback ratio 0.01 and 0.73 in single ticks):
the bot-side class the 0.7.0 runs showed below the alert line (9 and 15 legit Velocity/Horizontal
violations in the cobweb and lake arenas then, 11 and 21 now). Nothing in 0.8.0 touches knockback
or cobwebs; it is the bots' physics library's cobweb handling, not a client behaviour. A first
seed-9001 run had used a stale plugin jar (`--skip-build` took the first jar of an unsorted glob
after the version bump; it now takes the newest) and is not counted.

| new profile | first alert | time |
|---|---|---|
| `crystalaura_exact` | Place/Exact, AutoCrystal/Exact | 3.7-5.7 s (AutoCrystal/Exact 3.8-6.9 s) |
| `crystalaura_norot` | Place/Rotation, then Hitbox/Aim | 2.9-7.0 s (Hitbox/Aim 4.5-51.7 s) |
| `autototem_delay` | Inventory/Rotate, /Move (it clicks without a screen while moving) | 3.5-3.7 s |
| `autodoublehand` | AutoTotem/Reaction (hotbar switch, 4 of 6 fast) | 18.3-23.4 s (the fourth pop) |
| `autototem` | Inventory/Move first; AutoTotem/Reaction now needs the fourth fast refill | 3.4 s; 18.3-18.5 s |
| `surround`, `scaffold` (existing) | Place/Exact now first | 1.4-2.0 s, 2.6-4.2 s |

**Totem probe sessions** (`AUGUR_TOTEM_PROBE_ALWAYS=1`, 300 s per phase, 50 and 200 ms, a lethal
hit every 5 s, about 110-125 probe rounds per bot, a quarter of them stimuli):

| profile | caught by | Probe/Totem | stimuli answered |
|---|---|---|---|
| `autototem_still` (refills only standing still, in a vanilla-looking inventory session) | **Probe/Totem only** | 150 s, 140 s | 25 of 30, 27 of 27 |
| `autototem_delay` | Inventory/* at 3.6 s | 171 s, 236 s | 26 of 27, 23 of 26 |
| `autototem` (refills on the pop tick) | AutoTotem/Reaction at 18 s | – (never refills without a pop) | 0 |
| `legit_totemswap` (swaps a totem into the offhand through the screen every ~2 s) | clean | log-wealth never above 0 | 4 stimuli and 26 placebos among its responding rounds (a quarter would be expected for any hand) |
| `legit_inv`, `legit`, every opponent | clean | 0 | - |

### Real clients

Final runs with 0.8.0 (crystal PvP against vanilla crystal-PvP opponents, Probe/Totem on every
eligible player): **0 of 19 legit vanilla clients alerted**; 10 of 11 module configurations caught
(Meteor AnchorAura placed few anchors in the final run; an earlier run caught it at 1.1 s). Per
module, see [research/real-clients.md](research/real-clients.md#round-8-crystal-pvp):
ThunderHack AutoCrystal 3.2 s (its bypass rotation mode) and on its first crystal (default), AutoTotem 17.8 s;
Meteor Surround 0.7 s, AutoTotem 23.8-42.6 s (Probe/Totem 208-304 s), CrystalAura within 0.3 s of
its first crystal; ClickCrystals' ClickCrystal and CrystalSwitch macros 22-56 s (Dig/Sequence).

## 0.7.0 (2026-11-28)

### Bot harness

63 gated profiles (five new: `keepsprint_swap`, `legit_tp`, `tpskip`, `legit_webbreak`,
`noweb_break`), so 141 cheat sessions and 237 legit sessions per run. Default configuration.

| seed | phase batches | cheat sessions caught | within 30 s | time to flag | legit sessions flagged |
|---|---|---|---|---|---|
| 1337 | 2 | **141/141** | 138/141 | mean 7.2 s, max 40.8 s | **0/237** (51 sub-threshold violations) |
| 9001 | 2 | 140/141 | 137/141 | mean 7.0 s, max 57.7 s | **0/237** (47 sub-threshold violations) |
| 1337 | 1 | 141/141 | 131/141 | mean 10.1 s, max 99.0 s | 4/237 (282 sub-threshold violations) |
| 9001 | 1 | 141/141 | 135/141 | mean 8.8 s, max 66.6 s | 3/237 (138 sub-threshold violations) |

- **Load.** With five more profiles a phase runs 126 bots next to the server, and the single-batch
  runs took about 75 minutes instead of 50. Detections got slower in scattered sessions
  (fastplace 77 s, autototem 36 s, tickbase 99 s, each at one latency only), and three
  bot-side classes that the 0.6.0 runs also showed as sub-threshold violations crossed the alert
  line: Velocity/Horizontal in the cobweb arena, Simulation/Offset for the builder (a bot walking
  into a block it has not seen removed, the 0.3.0 desync class), and one Velocity alert in the lake
  arena. `--batches 2` plays each phase's profiles in two sequential groups (same 60 s, same
  opponents) and removes all of it: the batched runs are the reference for 0.7.0.
- **The gate still fails on time, mostly by design**: `aimassist` takes 39-58 s because AutoClicker
  waits for 400 clicks of stationary tempo so that it never flags real players' steady clicking.
  `tickbase` was caught within 26 s in five of six sessions; at 200 ms on seed 9001 its
  Timer/Balance VL reached 2.4 of the 3.0 alert line in 60 s (a miss; Timer/Balance's tolerance
  grows with the round trip's spread).
- **New profiles**: `keepsprint_swap` 5.7-14.6 s (KeepSprint/Slowdown; with the 0.6.0 rule: no
  alert), `tpskip` 4.1-4.2 s (BadPackets/Teleport), `noweb_break` 0.4-4.1 s (NoWeb/Stuck);
  `legit_tp` and `legit_webbreak` clean.
- **Aim/Smooth at t >= 4**: `aimassist_strong` 17.1-19.3 s, `aimlock` 16.6-17.7 s, `movefix`
  17.3-17.6 s, as in 0.6.0.
- Fixed in the bots on the way: the legit web breaker first broke webs at full speed in the air and
  did not remove them locally at STOP (both unlike vanilla, both flagged by Augur), and every bot
  decided whether a cobweb blocked its hit by sampling the ray every 0.05 blocks, which stepped
  over web corners (WallHit/Blocks then flagged hits vanilla could not make).

### Real clients

| run | result |
|---|---|
| 12 legit vanilla clients (duels, a crowd, wanderers, replays of recorded players; 66 test teleports) | 0 alerted |
| vanilla riders: horse, donkey, camel, pig, boat | 0 alerted; no vehicle violation; largest excess over the vehicle bound 0.0 |
| Meteor 0.5.8 EntitySpeed (horse, pig), BoatFly; Wurst 7.51.2 BoatFly | all caught: Vehicle/Speed 24.6 s and 13.2 s, BoatFly/Gravity 3.3 s and 4.8 s |
| ThunderHack Recode 1.7 Aura, Velocity, Criticals and Speed in their anticheat-bypass modes | all caught: 1.4 s, 2.9 s, 3.9 s, 13.6 s |
| ThunderHack AimBot AimAssist | not separated (lag-0 response 0.03) |
| ThunderHack loaded, nothing on (control), and every ThunderHack opponent | 0 alerted |

Details: [research/real-clients.md](research/real-clients.md).

### Real PvP replays

205 Replay Center replays (52.7 h, 14,753 inferred hits) through every check that works at the
replays' precision: no alert, no Aim/Smooth verdict, no Aim/Reaction flag. With the 0.6.0
Aim/Smooth cutoff (t >= 3) one replay alerted. Details:
[research/human-data.md](research/human-data.md).

## 0.6.0 (2026-11-28)

### Bot harness

58 gated profiles (four new: `aimlock`, `movefix`, `tolerance_speed`, `tolerance_glide`), so 132
cheat sessions and 216 legit sessions per run. Default configuration: Probe/Aim only probes
players another aim or combat check alerted on.

| seed | cheat sessions caught | within 30 s | time to flag | legit sessions flagged |
|---|---|---|---|---|
| 1337 | **132/132** | 128/132 | mean 7.3 s, max 44.4 s | **0/216** (56 sub-threshold violations) |
| 9001 | **132/132** | 128/132 | mean 7.2 s, max 50.5 s | 3/216 (58 sub-threshold violations) |

- **Every cheat session was caught on both seeds**, a first. The new profiles: `tolerance_speed`
  2.2-2.6 s and `tolerance_glide` 7.6-11.4 s (Simulation/Drift; both ride below the 0.003
  threshold that Simulation/Offset needs), `aimlock` 16.7-17.9 s (Aim/Smooth's new lock verdict;
  before it, five of six sessions were missed), `movefix` 16.6-18.1 s (Aim/Smooth).
- **The three legit alerts on seed 9001** are opponents, and none of them had been probed:
  `opp_trigger_50` walked through a block face Augur's world has (the bot-side world desync of
  0.3.0 and 0.5.0), `opp_collide_50` was pushed around by the collide-speed cheater, and
  `opp_invmove_200` reached Aim/Smooth's ordinary verdict (lag-0 response 0.69, t 10; the thin
  margin noted in [limitations](limitations.md)). After that alert the player became a probe
  suspect: 80 probes did *not* confirm it (log-wealth -0.64).
- **The gate still fails on time** (`--max-ttf 30`): `aimassist` takes 37-51 s (AutoClicker's
  400-click stationarity), `tickbase` 31.5 s and 34.3 s in one session per seed.
- An earlier run that probed every fight (`mode: always`) had 4 and 2 legit Reach/A or WallHit
  alerts: see [research/beyond-simulation.md](research/beyond-simulation.md). That run is why the
  default only probes suspects.

### Probes

Probe sessions run on their own: every fight probed (`AUGUR_PROBE_ALWAYS=1`), 4 minutes at 120 ms.

| profile | Probe/Aim | other checks |
|---|---|---|
| `aimlock` | alert at 224 s (gain 0.29 shifts) | (Aim/Smooth before its lock verdict: missed) |
| `movefix` | alert at 230 s | Aim/Smooth 18.7 s |
| `aimassist_strong` | log-wealth 2.7 after 920 probes | Aim/Smooth 21.6 s |
| `legit`, every opponent | no alert, log-wealth -3.6 to 0.3 | (one Reach/A at 55.7 s on `legit`; see above) |
| `xray` | Probe/Ore: 4 sent and 6 shadow decoys reached (40% against 10%), log-ratio 2.0 | in a block of stone ten times denser in decoys than natural terrain; decoy density now follows the rock |
| `legit_miner` | Probe/Ore: 1 sent, 2 shadow | - |

A/B, probes on and off, the same four legit profiles and their opponents (eight legit players), 4
minutes at 120 ms: no alert either way; Reach distance over 2,621 and 2,671 legit hits, 99th
percentile 2.915 and 2.921, maximum 2.949 and 2.950.

Real clients (Baritone, Meteor, Wurst): [research/real-clients.md](research/real-clients.md).

Time to first alert per profile, over both seeds and all three latencies:

| profile | caught first by | time to flag (all seeds and latencies) |
|---|---|---|
| reach | Velocity/Horizontal, Reach/A, Simulation/Offset | 7.9–16.0 s |
| aimassist | AutoClicker/Distribution | 37.0–50.5 s |
| aimassist_strong | Aim/Smooth | 16.7–19.8 s |
| silentaim | Aim/Snap | 1.5–13.7 s |
| speed | Simulation/Offset | 0.7–1.8 s |
| fly | Simulation/Offset | 1.1–1.4 s |
| nofall | GroundSpoof/NoFall | 0.6–2.2 s |
| timer | Timer/Clock | 11.1–12.6 s |
| keepsprint | KeepSprint/Slowdown | 5.5–20.3 s |
| killaura | NoSwing/Attack | 0.4–0.8 s |
| silentaim2 | Aim/Snap | 0.7–4.6 s |
| triggerbot | TriggerBot/Latency | 9.4–14.2 s |
| backtrack | Reach/A, Backtrack/Stale | 0.5–4.2 s |
| invmove | Inventory/Rotate | 0.5–2.2 s |
| autototem | AutoTotem/Reaction | 13.4–13.6 s |
| scaffold | Place/Rotation | 2.4–6.2 s |
| surround | Place/Rotation | 1.0–1.7 s |
| fastplace | FastPlace/Interval | 3.1–3.9 s |
| fastbreak | FastBreak/Ticks | 13.8–23.0 s |
| crystalaura | BadPackets/Entity | 3.6–7.9 s |
| autoblock | AutoBlock/Shield, AutoBlock/Release | 0.9–4.2 s |
| noweb | NoWeb/Stuck | 0.7–2.4 s |
| jesus | Simulation/Offset | 1.5–3.9 s |
| stealer | ChestStealer/Burst | 10.7–14.3 s |
| sprintreset | SprintReset/Order | 3.2–15.3 s |
| pingspoof | Disabler/Transaction | 3.5–8.4 s |
| elytrafly | Simulation/Offset | 2.9–3.3 s |
| collidespeed | Simulation/Offset | 2.0–8.7 s |
| velocity_dig | BadPackets/DuplicateRotation | 1.1–4.9 s |
| noslow_reuse | BadPackets/UseWhileUsing | 0.5–3.1 s |
| noslow_switch | NoSlow/ItemUse, BadPackets/SlotBurst | 0.5–1.5 s |
| nofall_status | Simulation/Offset | 3.2–13.3 s |
| noweb_dig | NoWeb/Stuck, Dig/Sequence | 0.3–2.4 s |
| rebreak | Dig/Sequence | 3.6–6.8 s |
| elytra_spam | BadPackets/FallFlying | 0.1–0.4 s |
| tickbase | Timer/Balance | 8.9–34.3 s |
| invmove_swap | Inventory/Instant | 5.3–7.4 s |
| criticals_packet | Simulation/Offset | 0.7–1.6 s |
| waterspeed | Simulation/Offset | 0.8–1.0 s |
| velocity_lake | Simulation/Offset | 4.1–8.5 s |
| aimlock | Aim/Smooth | 16.7–17.9 s |
| movefix | Aim/Smooth | 16.6–18.1 s |
| tolerance_speed | Simulation/Drift | 2.2–2.6 s |
| tolerance_glide | Simulation/Drift | 7.6–11.4 s |

## 0.5.0 (2026-11-28)

### Bot harness

54 gated profiles (three new for water: `legit_lake`, `waterspeed`, `velocity_lake`), so 120 cheat
sessions and 204 legit sessions per run.

| seed | cheat sessions caught | within 30 s | time to flag | legit sessions flagged |
|---|---|---|---|---|
| 1337 | 118/120 | 112/120 | mean 9.1 s, max 57.7 s | **0/204** (115 sub-threshold violations) |
| 9001 | 120/120 | 115/120 | mean 8.5 s, max 51.4 s | 1/204 (96 sub-threshold violations) |

- **The water profiles** are caught in 1-12 s and their legit bots stay clean on both seeds:
  `waterspeed` 1.0-2.0 s, `velocity_lake` 3.8-11.6 s, and `jesus` (now on the lake) 2.3-4.4 s.
  0.4.0 missed `jesus` at 120 ms on both seeds.
- **The false positive on seed 9001** is the opponent bot of `legit_timed` at 50 ms: from 4.8 s on
  it stood 0.036 above a floor the server's world did not have and walked through a block face it
  did have. That is the same bot-side world desync as 0.3.0's one false positive. No water was
  involved, and the land simulation is unchanged.
- **The gate does not pass**, as in 0.4.0: `aimassist` needs 37-56 s (AutoClicker's 400-click
  stationarity), `tickbase` was missed twice (Timer/Balance rose to VL 1.1 and 2.2 of 3.0 at 50 and
  200 ms on seed 1337; it banks only out of reach, so it depends on how the fight goes), and single
  sessions of `aimassist_strong` (57.7 s, Aim/Smooth right at its cutoff) and `sprintreset`
  (32.7 s) were slow.

Time to first alert per profile, over both seeds and all three latencies:

| profile | caught first by | time to flag (both seeds, all latencies) |
|---|---|---|
| reach | Velocity/Horizontal, Reach/A | 3.9–9.5 s |
| aimassist | AutoClicker/Distribution | 37.2–56.0 s |
| aimassist_strong | Aim/Smooth | 17.9–57.7 s |
| silentaim | Aim/Snap, Aim/Sensitivity | 1.5–10.2 s |
| speed | Simulation/Offset | 1.1–2.4 s |
| fly | Simulation/Offset | 1.7–3.4 s |
| nofall | GroundSpoof/NoFall | 1.0–2.6 s |
| timer | Simulation/Offset, Timer/Clock | 17.4–25.8 s |
| keepsprint | KeepSprint/Slowdown | 6.3–21.5 s |
| killaura | NoSwing/Attack | 0.7–1.2 s |
| silentaim2 | Aim/Snap | 1.0–3.1 s |
| triggerbot | TriggerBot/Latency | 10.3–19.9 s |
| backtrack | Reach/A, Backtrack/Stale | 5.3–15.6 s |
| invmove | Inventory/Move, Inventory/Action | 1.2–2.6 s |
| autototem | Inventory/Move, Inventory/Rotate | 15.3–27.8 s |
| scaffold | Place/Rotation | 2.6–6.3 s |
| surround | Place/Rotation | 1.5–2.3 s |
| fastplace | Place/Rotation | 9.9–23.7 s |
| fastbreak | FastBreak/Ticks | 11.8–28.4 s |
| crystalaura | BadPackets/Entity, Reach/A | 7.0–11.9 s |
| autoblock | AutoBlock/Shield | 2.3–4.8 s |
| noweb | NoWeb/Stuck | 1.3–5.0 s |
| jesus | Simulation/Offset | 2.3–4.4 s |
| stealer | ChestStealer/Burst | 14.3–19.0 s |
| sprintreset | SprintReset/Order | 7.5–32.7 s |
| pingspoof | Reach/A, Hitbox/Aim | 2.1–12.7 s |
| elytrafly | Simulation/Offset | 3.5–6.0 s |
| collidespeed | Simulation/Offset | 2.0–10.7 s |
| velocity_dig | BadPackets/DuplicateRotation | 2.2–4.0 s |
| noslow_reuse | BadPackets/UseWhileUsing | 1.2–2.7 s |
| noslow_switch | NoSlow/ItemUse, BadPackets/SlotBurst | 1.0–3.5 s |
| nofall_status | Simulation/Offset | 15.1–21.1 s |
| noweb_dig | NoWeb/Stuck, Dig/Geometry | 0.6–5.2 s |
| rebreak | Dig/Sequence | 3.9–8.6 s |
| elytra_spam | BadPackets/FallFlying | 0.2–0.4 s |
| tickbase | Timer/Balance | 23.1–48.9 s (2 missed) |
| invmove_swap | Inventory/Instant | 4.9–11.5 s |
| criticals_packet | GroundSpoof/NoGround, Simulation/Offset | 0.8–1.8 s |
| waterspeed | Simulation/Offset | 1.0–2.0 s |
| velocity_lake | Simulation/Offset | 3.8–11.6 s |

### Real clients

- Legit (final runs, 6 clients each): duel + crowd, four replays of recorded players + two
  wanderers, four swimmers + duel: **0 of 18** alerted. Eight clients overloaded the machine's
  memory (the server fell 11 s behind; three Timer/Balance alerts at 1-2.5 s round trips).
- Meteor 0.5.8: 10 of 11 modules caught (Spider not reached). Wurst results unchanged from 0.4.0.
  See [research/real-clients.md](research/real-clients.md).

### Real players

- HALData (real 1.8 PvP): 0 of 53 legit clips alert; Aim/Sensitivity alerts on 61 of 75 cheat clips.
  See [research/human-data.md](research/human-data.md).

## 0.4.0 (2026-11-27)

### Bot harness

| seed | cheat sessions caught | within 30 s | time to flag | legit sessions flagged |
|---|---|---|---|---|
| 1337 | 113/114 | 108/114 | mean 8.1 s, max 51.4 s | **0/192** (102 sub-threshold violations) |
| 9001 | 113/114 | 110/114 | mean 7.0 s, max 42.2 s | **0/192** (108 sub-threshold violations) |

Both seeds pass on false positives (0.3.0: 1/192 on seed 1337). The detection gate does not pass,
for two reasons, both reported as they are:

- **`aimassist` is caught later (40.6–51.4 s, was 10–13 s).** Its uniform 11–14 CPS clicker was the
  first thing to flag. Recorded players click about as regularly, so AutoClicker/Distribution now
  needs 400 clicks of stationary tempo before it counts consistency
  ([research/human-data.md](research/human-data.md)). Aim/Smooth alone does not catch this weaker
  assist within 30 s. That is the cost of not flagging steady human clickers.
- **Single slow or missed sessions** that vary with the bots' random fights: `jesus` at 120 ms
  stood on water for only 4 short stretches on seed 1337 (peak VL 2.97 of 3.0) and once on seed
  9001, and was missed both times; `tickbase` at
  120 ms took 34.8 s (12.7 s and 23.2 s at the other latencies); `keepsprint` at 50 ms took 32.0 s
  (17.0 s and 9.8 s at the other latencies).

Time to first alert per profile, over both seeds and all three latencies:

| profile | caught first by | time to flag (all seeds and latencies) |
|---|---|---|
| reach | Velocity/Horizontal, Simulation/Offset, Reach/A | 9.1–24.9 s |
| aimassist | AutoClicker/Distribution | 35.4–51.4 s |
| aimassist_strong | Aim/Smooth | 17.3–19.8 s |
| silentaim | Aim/Snap | 0.9–7.8 s |
| speed | Simulation/Offset | 0.8–1.9 s |
| fly | Simulation/Offset | 1.1–1.7 s |
| nofall | GroundSpoof/NoFall | 0.7–1.9 s |
| timer | Timer/Clock | 11.2–16.3 s |
| keepsprint | KeepSprint/Slowdown | 7.2–32.0 s |
| killaura | NoSwing/Attack | 0.5–0.8 s |
| silentaim2 | Aim/Snap | 0.8–3.4 s |
| triggerbot | TriggerBot/Latency | 8.6–19.9 s |
| backtrack | Backtrack/Stale, Reach/A | 1.0–24.1 s |
| invmove | Inventory/Rotate, Inventory/Move | 0.4–2.4 s |
| autototem | AutoTotem/Reaction | 13.5–13.8 s |
| scaffold | Place/Rotation | 2.7–6.3 s |
| surround | Place/Rotation | 1.1–1.7 s |
| fastplace | FastPlace/Interval | 3.2–3.9 s |
| fastbreak | FastBreak/Ticks | 13.6–23.0 s |
| crystalaura | BadPackets/Entity | 3.7–5.6 s |
| autoblock | AutoBlock/Shield | 1.0–7.0 s |
| noweb | NoWeb/Stuck | 0.8–2.6 s |
| jesus | Simulation/Offset | 0.7–9.8 s (2 missed) |
| stealer | ChestStealer/Burst | 10.8–14.2 s |
| sprintreset | SprintReset/Order | 5.5–29.5 s |
| pingspoof | Disabler/Transaction | 5.1–11.8 s |
| elytrafly | Simulation/Offset | 2.9–3.5 s |
| collidespeed | Simulation/Offset | 2.9–9.1 s |
| velocity_dig | BadPackets/DuplicateRotation | 1.2–1.4 s |
| noslow_reuse | BadPackets/UseWhileUsing | 0.5–3.9 s |
| noslow_switch | NoSlow/ItemUse, BadPackets/SlotBurst | 0.5–3.2 s |
| nofall_status | Simulation/Offset | 13.2–13.6 s |
| noweb_dig | NoWeb/Stuck, Dig/Sequence | 0.5–3.8 s |
| rebreak | Dig/Sequence | 3.6–6.7 s |
| elytra_spam | BadPackets/FallFlying | 0.2–0.3 s |
| tickbase | Timer/Balance | 7.0–34.8 s |
| invmove_swap | Inventory/Instant | 4.7–10.9 s |
| criticals_packet | Simulation/Offset | 0.8–2.0 s |

Legit subjects: legit (0/6 flagged), legit_timed (0/6 flagged), legit_inv (0/6 flagged), legit_build (0/6 flagged), legit_crystal (0/6 flagged), legit_shield (0/6 flagged), legit_web (0/6 flagged), legit_water (0/6 flagged), legit_loot (0/6 flagged), legit_wtap (0/6 flagged), legit_elytra (0/6 flagged), legit_crowd (0/6 flagged), legit_fall (0/6 flagged).

### Real clients

Legit real vanilla 1.21.1 clients with the final build, test teleports every 20 s (relative,
absolute, absolute with rotation):

| set | clients | duration | alerted | sub-threshold violations |
|---|---|---|---|---|
| duel (2), obstacle course (2), crowd of four on one spot (4) | 8 | 180 s | **0/8** | 4 (Simulation/Offset) |
| replays of recorded players' inputs (6 episodes, survival and house building) | 6 | 180 s | **0/6** | 3 (Simulation/Offset) |

Before the 0.4.0 fixes, the same kinds of runs alerted 5 of 8 and 11 of 12 legit clients
(Timer/Balance under load, Place/Rotation for builders). Wurst's modules against real
opponents: [research/real-clients.md](research/real-clients.md).

## 0.3.0 (2026-11-27)

| seed | cheat sessions caught | within 30 s | time to flag | legit sessions flagged |
|---|---|---|---|---|
| 1337 | 114/114 | 114/114 | mean 6.8 s, max 23.4 s | **1/192** (126 sub-threshold violations) |
| 9001 | 114/114 | 114/114 | mean 6.7 s, max 28.6 s | **0/192** (126 sub-threshold violations) |

Both seeds ran the released code. Seed 9001 passes the harness gate outright.

**The one legit alert (seed 1337, `legit` at 50 ms)** is Simulation/Offset from seven
horizontal offsets of 0.015–0.30 blocks. In six of them the engine predicts zero movement on one
axis because a solid block face is in the way (horizontal collision), while the bot moves through
it. That is what a bot whose own world copy lacks a block looks like (Mineflayer applying fewer
block updates than the server sent), not a physics difference a vanilla client could produce. It
is reported as a failure regardless. It is the only legit alert in the two final runs (384 legit
sessions).

Getting here took six full runs on seed 1337. Each one exposed a rare tail that only a full run
shows (stall batches, brush-past pushes, coupling in Aim/Smooth, catch-up attack bursts), and each
fix is a separate commit. The [devlog](devlog.md) has the sequence.

Time to first alert per profile, over both seeds and all three latencies:

| profile | caught first by | time to flag (all seeds and latencies) |
|---|---|---|
| reach | Velocity/Horizontal, Simulation/Offset | 8.6–22.6 s |
| aimassist | AutoClicker/Distribution | 10.1–12.6 s |
| aimassist_strong | Aim/Smooth | 17.1–22.9 s |
| silentaim | Aim/Snap | 1.6–6.8 s |
| speed | Simulation/Offset | 0.5–1.2 s |
| fly | Simulation/Offset | 1.1–3.5 s |
| nofall | GroundSpoof/NoFall | 0.8–2.1 s |
| timer | Timer/Clock | 11.2–20.5 s |
| keepsprint | KeepSprint/Slowdown | 6.3–16.4 s |
| killaura | NoSwing/Attack | 0.5–0.9 s |
| silentaim2 | Aim/Snap | 0.9–2.7 s |
| triggerbot | TriggerBot/Latency | 10.7–18.1 s |
| backtrack | Backtrack/Stale, Reach/A | 6.4–21.9 s |
| invmove | Inventory/Rotate, Inventory/Move | 0.9–2.0 s |
| autototem | AutoTotem/Reaction | 13.6–14.0 s |
| scaffold | Place/Rotation | 3.6–5.1 s |
| surround | Place/Rotation | 1.2–2.0 s |
| fastplace | FastPlace/Interval | 3.4–10.8 s |
| fastbreak | FastBreak/Ticks | 12.9–25.5 s |
| crystalaura | BadPackets/Entity | 3.8–11.7 s |
| autoblock | AutoBlock/Shield | 2.9–6.9 s |
| noweb | NoWeb/Stuck | 0.4–2.0 s |
| jesus | Simulation/Offset | 0.6–28.6 s |
| stealer | ChestStealer/Burst | 10.9–13.9 s |
| sprintreset | SprintReset/Order | 2.4–16.4 s |
| pingspoof | Disabler/Transaction | 4.9–11.2 s |
| elytrafly | Simulation/Offset | 3.0–3.3 s |
| collidespeed | Simulation/Offset | 2.5–7.9 s |
| velocity_dig | BadPackets/DuplicateRotation | 1.4–3.3 s |
| noslow_reuse | BadPackets/UseWhileUsing | 0.8–3.2 s |
| noslow_switch | NoSlow/ItemUse, BadPackets/SlotBurst | 0.6–1.4 s |
| nofall_status | Simulation/Offset | 13.3–13.7 s |
| noweb_dig | NoWeb/Stuck, Dig/Sequence | 0.4–1.8 s |
| rebreak | Dig/Sequence | 4.3–14.2 s |
| elytra_spam | BadPackets/FallFlying | 0.2–0.5 s |
| tickbase | Timer/Balance | 3.8–23.4 s |
| invmove_swap | Inventory/Instant | 5.7–8.4 s |
| criticals_packet | Simulation/Offset, GroundSpoof/NoGround | 0.4–1.3 s |

Legit subjects: legit (1/6 flagged), legit_timed (0/6 flagged), legit_inv (0/6 flagged), legit_build (0/6 flagged), legit_crystal (0/6 flagged), legit_shield (0/6 flagged), legit_web (0/6 flagged), legit_water (0/6 flagged), legit_loot (0/6 flagged), legit_wtap (0/6 flagged), legit_elytra (0/6 flagged), legit_crowd (0/6 flagged), legit_fall (0/6 flagged).

The scorecards with every bot's stats and telemetry summaries are
`test-harness/results/scorecard-seed1337.{txt,json}` and `scorecard-seed9001.{txt,json}`.
Regenerate this table with `python test-harness/results_table.py <scorecards>`.

**Real players** (offline, [details](research/human-data.md)): 8.2 h of recorded play, 132
episodes, every tick judged as combat: 0 episodes would alert, and the sensitivity was recovered
in 97.7% of evaluations.

## 0.2.0 (2026-11-27)

38 profiles (27 cheat, 11 legit): 81 cheat and 147 legit sessions per run.

| seed | caught | within 30 s | time to flag | legit flagged |
|---|---|---|---|---|
| 1337 | 81/81 | 81/81 | mean 7.5 s, max 23.9 s | 0/147 (55 sub-threshold) |
| 9001 | 81/81 | 79/81 | mean 9.3 s, max 40.6 s | 0/147 (78 sub-threshold) |

Slow: the strong aim assist (40.6 s) and fastplace (37.5 s), both at 50 ms on seed 9001.

## 0.1.0 (2026-11-26)

18 profiles (15 cheat, 3 legit): 45 cheat and 63 legit sessions per run. Arenas were mostly flat,
because of the chunk-loading bug fixed in 0.2.0.

| seed | caught | within 30 s | time to flag | legit flagged |
|---|---|---|---|---|
| 1337 | 45/45 | 44/45 | mean 8.5 s, max 47.0 s | 0/63 (3 sub-threshold) |
| 9001 | 45/45 | 45/45 | mean 7.0 s, max 19.8 s | 0/63 (6 sub-threshold) |
