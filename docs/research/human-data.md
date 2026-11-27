# Real-player calibration: VPT recordings

Augur's statistical checks were tuned on scripted bots. The bots' "human" aim and clicking are
models (visuomotor delay, tremor, minimum-jerk flicks, log-normal clicking), and every parameter
of those models is an assumption. To test them against real people without a live server, round 3
replays **recorded human input** through the checks.

## Data

[OpenAI Video PreTraining](https://github.com/openai/Video-Pre-Training) released its contractor
recordings: real players in Minecraft, recorded at 20 Hz. Each episode's action file has, per
client tick, the raw mouse counts (`dx`, `dy`), mouse buttons, held keys, GUI state, and the
**client's own yaw and pitch** as floats. Each episode's options file has the player's
`mouseSensitivity` and `rawMouseInput`. Only the action and options files were downloaded, never
the video.

- **Sample:** 132 episodes from players in the "early game" (7.x) and "obtain a diamond pickaxe"
  (10.x) tasks, 593,638 ticks (**8.2 hours**) of play, with 263,721 rotation packets.
- **Settings:** every episode used sensitivity 0.5 with raw mouse input (the recorder's default),
  so this validates grid recovery for one sensitivity value only.
- **Limits:** this is survival play, not PvP. It says nothing about target tracking, so Aim/Smooth
  and TriggerBot cannot be validated with it. Clicks are recorded once per 50 ms frame, so two
  clicks inside one frame merge. That erases the double-clicks AutoClicker looks for, and click
  statistics were therefore **not** judged from this data.

## Method

`HumanReplayTest` (in `anticheat/src/test/java/dev/augur/tools/`) builds a fresh `PlayerData` per
episode and feeds every tick as a movement packet. The packet carries the recorded rotation when
it changed, as the vanilla client would send it, and nothing while a GUI is open. Every tick is
judged **as a combat tick**, which is the worst case: Aim/Sensitivity and Aim/Linear normally
only judge rotations near attacks.

A rotation change with no mouse counts in the previous frame comes from a vehicle (a boat turns
its passenger at a constant rate) or from the server. Live, Augur exempts players in vehicles, so
the replay exempts the 2 s around such ticks.

Reproduce it (about 3 GB downloaded, a few minutes):

```bash
cd test-harness/human-data
curl -O https://openaipublic.blob.core.windows.net/minecraft-rl/snapshots/all_10xx_Jun_29.json
curl -O https://openaipublic.blob.core.windows.net/minecraft-rl/snapshots/all_7xx_Apr_6.json
python -I fetch_vpt.py . raw 45          # 45 players per index
python -I extract_vpt.py raw ticks       # compact CSVs + manifest.json
cd ../../anticheat
./gradlew test --tests dev.augur.tools.HumanReplayTest -Daugur.humanReplay=../test-harness/human-data/ticks
# report: anticheat/build/reports/human-replay.txt
```

## Results (Augur 0.3.0)

| | value |
|---|---|
| sensitivity-grid evaluations | 5,197 |
| evaluations that recovered the player's real sensitivity within 1% | **97.7%** |
| on-grid fraction of pitch deltas: median / 5th pct / 1st pct / minimum | 1.000 / 0.990 / 0.850 / 0.310 |
| episodes that would have raised an alert | **0 of 132** |
| sub-threshold violations, all checks, 8.2 h | Aim/Linear 3 (in 3 different episodes), Aim/Sensitivity 2 (one episode) |

What real players do that a naive check would flag:

- **Zero-pitch sweeps.** 11.0% of fast yaw ticks (more than 2.5° in a tick) have *exactly* zero
  pitch change: the hand moved purely sideways and the sensor reported no vertical counts.
  Mouse-driven streaks of 10 or more such ticks happened three times in 8.2 hours (13, 15 and 16
  ticks). Aim/Linear flags at 10 and alerts after 3 flags, so it never alerted, but the margin is
  real, not huge.
- **Constant yaw steps.** Mouse-driven streaks of identical yaw steps never exceeded 3 ticks
  (Aim/Linear needs 6). Longer streaks came from boats: 30 ticks of exactly 2.5°.
- **The first rotation after a GUI or at login** compares with nothing. A replay artifact here
  showed BadPackets/DuplicateRotation also flagged the very first rotation packet of a session
  (no previous rotation, so a delta of 0). That is fixed: the check now needs a real previous
  rotation.

## What is still uncalibrated

These checks have only seen bots and need real PvP players (enable `telemetry.enabled: true`):

- **Aim/Smooth**: the reaction-latency regression. No public dataset pairs human rotations with
  target positions.
- **TriggerBot**, **AutoClicker**, **AutoCrystal/Timing**, **JumpReset**,
  **ChestStealer/Reaction**, **AutoFish**, **Inventory/ClickSpeed**: human reaction times and click
  statistics in combat.
- **Timer/Balance**: real networks (Wi-Fi, mobile) can have more upstream jitter than the
  harness's FIFO proxy.
