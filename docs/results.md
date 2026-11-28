# Results

Each run has three latency phases (50 / 120 / 200 ms RTT, ±20% jitter, through a FIFO proxy).
In each phase, every gated subject profile plays 60 s in its own arena against an opponent: a
legit fighter, or a passive player in the building, looting and elytra arenas. A cheat session
counts as caught when one of the profile's expected checks alerts. A legit session (legit
subjects plus every opponent) fails on *any* alert. In 0.3.0 that gives 114 cheat sessions and
192 legit sessions per run (38 cheat and 13 legit profiles).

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
