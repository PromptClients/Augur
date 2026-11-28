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

## Round 4 (Augur 0.4.0): more tasks, placements, inventories

The sample grew to **240 episodes, 14.7 hours** (1,057,847 ticks, 507,160 rotation packets) from
five tasks: early game (6.x, 7.x), diamond pickaxe (10.x), and the two house-building tasks (8.x
from scratch, 9.x from random materials). The recorder forced sensitivity 0.5 with raw input in
every task, so the data still validates one sensitivity. The BASALT tasks (caves, waterfalls, pens,
village houses) were checked too, but their action files carry no rotation, position or
statistics.

| | value |
|---|---|
| episodes that would have raised an alert | **0 of 240** |
| sensitivity-grid evaluations recovering the real setting within 1% | **99.2%** (10,079 evaluations) |
| on-grid fraction of pitch deltas: median / 5th pct / 1st pct / minimum | 1.000 / 0.990 / 0.980 / 0.640 |
| sub-threshold violations, 14.7 h, every tick judged as combat | Aim/Linear 10 (3 in one building episode) |

**Zero-pitch sweeps, again.** Real streaks of fast yaw ticks with exactly zero pitch change fell off
geometrically: 15 of 8 ticks, 7 of 9, 6 of 10, 1 of 11, 2 of 13, 1 of 14, none longer (round 3's
sample reached 16). House builders sweep horizontally a lot, and one episode collected three
10-tick flags, one short of an alert in the worst case. `zero-pitch-streak` is now 15: the longest
recorded sweep (16 ticks, round 3) gives one flag where an alert needs three, while a yaw-only
assist tracking a target produces 40+ ticks.

**Block placement timing** (new columns in `extract_vpt.py`: blocks placed per tick from the
`use_item` statistics of block items, damage dealt, GUI type). 12,269 real placements: never two in
consecutive ticks, the shortest interval 2 ticks (13 times), the mode 4 ticks (the held-key
repeat). FastPlace needs 40 consecutive ticks with exactly one placement each, so the margin is
enormous. (The statistic is counted on the integrated server, 0-5 ticks behind the button; the
intervals keep their shape.)

**Inventory clicks.** 6,108 clicks in 1,606 GUI sessions: never more than two consecutive frames
with a click (Inventory/ClickSpeed needs 8). The first left click after a container or inventory
opened came within one frame in 3 of 1,061 openings (0.3%); ChestStealer/Reaction needs 3 of the
last 5 openings under 75 ms, which for these players has a chance of about 3·10⁻⁷.

## Click timing: the Minecraft Mouse Dynamics dataset

VPT records clicks once per frame, which erases what AutoClicker looks at. The
[Minecraft Mouse Dynamics dataset](https://github.com/NyleSiddiqui/Minecraft-Mouse-Dynamics-Dataset)
(Siddiqui, Dave and Seliya, 2021) has every mouse event of **40 real players**, about 19 minutes of
Minecraft each (13.1 h, 9,380 left presses), with sub-millisecond timestamps.

What real hands do:

- **They are regular.** Inside clicking bursts (gaps under 250 ms, 12+ presses) the spread of the
  intervals was 5–16% (10th–90th percentile), median 8.5%, at 6–7.7 clicks per second. The
  harness's "human" clicker used 16–24%, much noisier than real hands.
- **Their tempo drifts.** Consecutive intervals are positively correlated (lag-1 median +0.23,
  independent intervals: 0) and the two halves of a burst differ more than independent intervals
  allow (|drift z| 1.49 against 0.88). Between bursts, a player's tempo moved 4–16% (median 6.6%,
  2.8× what independent intervals give), but for one of the four players with enough bursts the
  difference was within independent noise.
- **Aim and click timing interact a little.** Intervals were about 2.5% longer while the mouse moved
  fast (Spearman 0.13, about two standard deviations above shuffled data): real, but far too small to
  see through 50 ms ticks.

What that means for AutoClicker/Distribution: at tick resolution, a regular hand clicking without
pause at PvP tempo fills the same two adjacent tick counts as a uniform 11–14 CPS autoclicker. A
replay of a timing model fitted to these players (spread, serial correlation, drift and
between-burst tempo shifts, sustained combos at 10–16 CPS, no hesitations: the worst case) alerted
on **145 of 160 streams** with the 0.3.0 rule. The recorded players at their own tempo, and
compressed to PvP tempo with their real pauses, never flagged; the risk is in sustained,
hesitation-free clicking.

0.4.0 therefore requires stationarity: a consistent window only counts once **8 disjoint consistent
windows in a row (400 clicks)** have mean intervals within 1.6% of each other. An independent-delay
clicker's windows agree within about 1% (still caught in all 160 streams); a hand whose tempo shifts
between combos is not. Under the same worst-case model, 70 of 160 streams still alerted: the
model draws each player's between-combo shift from the four measured values, one of which is zero,
and a hand with no tempo shift that never hesitates is, at tick resolution, an independent
clicker. That residual is real: treat AutoClicker alerts as evidence for review, not proof. The log-normal "human" clicker of public
clients is still not caught, and is 3–5× more irregular than any recorded player.

Reproduce: `test-harness/human-data/extract_mmd.py`, `fit_click_model.py`, and
`HumanClickReplayTest` (`-Daugur.clickReplay=<dir>`).

## Real PvP: FrozenOrb's HALData (round 5)

Everything above is survival play. [HALData](https://github.com/FrozenOrb/HALData) (FrozenOrb,
2016) is real PvP: 30-second clips recorded server-side on a 1.8 PvP server, with every movement
packet's rotation change and every arm swing and attack with its arrival time. It is labelled:

| folder | clips | what |
|---|---|---|
| `Vanilla` | 62 (53 with movement) | five legit players fighting, 25.3 min |
| `Hacks` | 76 (75) | 2016 cheat clients by module: Huzuni, Wolfram, Wurst KillAura / Forcefield / Aimbot / Reach, a Python aura |
| `UnidentifiedHacks` | 19 (18) | players caught cheating with unknown clients |
| `Advantages` | 2 | an external autoclicker at 10 and 100 CPS |

The clips hold rotation deltas but no positions and no target, so `HalReplayTest` replays them
twice: the swings at the client tick they arrived in through AutoClicker, and the rotation stream
(integrated from the deltas, every tick judged as combat) through the checks that need no target.
1.8 sends the swing before its attack, which is not the 1.21 order NoSwing checks, so NoSwing is left
out. Fetch: `test-harness/human-data/fetch_haldata.py` (pinned commit and content digest; the
repository has no license file, so the data is downloaded, never committed).

| | legit (Vanilla) | cheat clips (Hacks) | caught cheaters | autoclicker |
|---|---|---|---|---|
| clips with an alert | **0 of 53** | 61 of 75 (rotations), 22 (clicks) | 16 of 18 (rotations) | 1 of 2 |
| what alerted | nothing | Aim/Sensitivity, AutoClicker (cps) | Aim/Sensitivity, BadPackets/Pitch | AutoClicker (100 CPS) |
| sensitivity recovered | 100% (all five players at 0.5) | | | |
| AutoClicker windows | 294, **0 consistent** | 860 | 53 | 167 |
| window CPS p50 / p99 / max | 7.9 / 18.9 / 20.8 | 17.2 / 90.9 / 1000 | 9.6 / 50 / 50 | 125 / 167 / 200 |

- **The sensitivity grid holds in real PvP.** Every legit player's deltas sat on the 0.15° grid of
  sensitivity 0.5, the rotation checks raised nothing in 25 minutes of fights, and a 2016 aura's
  server-side rotations break the grid in 61 of 75 clips. The 14 clips it missed are modules that
  do not rotate (Forcefield hits without turning) or only move (Speed). Those need positions,
  which the clips do not have.
- **The 10 CPS autoclicker was not caught**, as expected: a 30-second clip has about 300 clicks
  and AutoClicker needs 400 at a steady tempo. Its 100 CPS mode was caught at once.
- **Real PvP clicking is not regular.** At the tick resolution Augur sees, the legit players'
  50-click windows had an interval spread (CV) of 0.27–0.73 (5th–95th percentile, median 0.43),
  and none was consistent. That is as irregular as the log-normal "human" clicker of public
  clients (median CV 0.52 at 11–14 CPS, 0.50 at 8–11), and their lag-1 autocorrelation
  (−0.40 to +0.37, median −0.07) overlaps the clicker's (−0.31 to +0.07). The survival recordings above
  suggested the opposite (real hands 3–5× more regular). In real fights the clicks are jittery,
  burst-y and interrupted, so **a "too irregular" check would flag real PvP players**, and the
  log-normal clicker stays a documented limitation. Uniform autoclickers are still separated:
  their lag-1 autocorrelation at tick resolution is −0.62 (alternating 1/2-tick intervals).
- **The fastest legit window was 20.8 CPS**, just above `max-cps` (20). One such window is a 1.0
  flag, two make an alert. No legit clip reached a second one, but 1.8-era jitter clicking is close
  to the limit, so servers with butterfly or drag clickers should raise `autoclicker.max-cps`.

## Other sources checked

- **BEACON** (28 players, 102 h of competitive Valorant with >500 Hz mouse and keyboard events and
  packet captures) would add high-rate competitive clicking, but Hugging Face gates it behind a
  manual access request.
- **osu!** replays hold millisecond key timing of trained tappers, but downloading them needs an
  osu! account or API key.
- **LumoAiDetector** records labelled combat windows on a server but ships no data.
- No public, labelled Minecraft autoclicker dataset was found; a "ReplayModCenter-Archive" of PvP
  replays suggested by a search summary does not exist.
- **MCSR Ranked replays** (Hugging Face `Infatoshi/mcsr-speedrun-train`, 33 GB of `.rrf` files):
  per-tick position and look of real competitive speedrunners, but in an undocumented binary
  format, for 1.16.1, without combat between players. Not used.
- **grimml**, **mc-behavioral-cheat-detection**, **SnowLeopard**: ML anticheat projects that record
  their own combat data, but publish none of it (grimml's models are under a license that forbids
  reuse).

## Round 6: keys and turns (Augur 0.6.0)

The VPT recordings also hold the keys of every tick, which made them the calibration set for the
experimental Input/MoveFix (movement correction, [beyond-simulation.md](beyond-simulation.md)).

- **Keys follow fast turns.** A key change counts as *compensating* when the key direction moved
  against the turn of the same tick. Over 14.7 h it was 49% in ticks that turned 1-10 degrees,
  but 61-78% above 15 degrees: people look around while walking and press the key that keeps them
  on course. The rate of key changes rises with the turn too (2% of slow ticks, 10-18% of fast
  ones). One building session reached 72% compensating even in slow ticks. A test on the sign of
  key steps would have flagged real players.
- **Humans keep their keys.** Where the world direction a player had been keeping (eight ticks)
  and the yaw of the tick called for a different key combination, players switched to it at 5%
  of such ticks (at most 17% in a session); a CUSUM of 0.7 against 0.25 peaked at 3.5 of 13.8.
- **Flicker** (a one-sector key step and straight back on the next tick, both against the turn):
  once in 14.7 hours.

Sources searched again this round, none usable: PLAICraft (10,000 h of multiplayer Minecraft with
millisecond keyboard and mouse events; its public S3 bucket no longer exists), the 2026
"Cheating in Multiplayer Online Games" dataset (an Unreal Engine shooter, not Minecraft), and the
open-source ML anticheats (LumoAiDetector, MKAC, MX, AIAClient, mc-behavioral-cheat-detection),
which publish models or collection tools but no player data. The randomized probes were built
because of this gap: their false-positive bound needs no human data at all.

## What is still uncalibrated

These checks have only seen bots and need real PvP players (enable `telemetry.enabled: true`):

- **Aim/Smooth** and **Aim/Reaction**: no public dataset pairs human rotations with target
  positions (HALData has the rotations but not the targets). 0.5.0's recorder
  ([recorder.md](../recorder.md)) lets a server collect exactly that from consenting players. Real vanilla clients now play in the harness ([real-clients.md](real-clients.md)), but
  driven by a model hand.
- **TriggerBot**, **AutoCrystal/Timing**, **JumpReset**, **AutoFish**: human reaction times in
  combat. AutoClicker now rests on real click timing, but at survival tempo (see above);
  ChestStealer/Reaction and Inventory/ClickSpeed on real inventory use, but frame-quantised.
- **Timer/Balance**: real networks (Wi-Fi, mobile) can have more upstream jitter than the
  harness's FIFO proxy.
