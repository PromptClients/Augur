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
- **Three ML anticheat projects on GitHub** record their own combat data but publish none of it
  (one's models are under a license that forbids reuse).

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

## Round 7: real PvP with targets, from ReplayMod's Replay Center (Augur 0.7.0)

Every earlier round said no public dataset pairs real players' rotations with their targets'
positions. One does: **ReplayMod's Replay Center**, where players uploaded `.mcpr` replays between
2015 and 2021, is preserved on the Internet Archive
([replay_center_archive](https://archive.org/details/replay_center_archive): 15,083 replays in
yearly tars, 87 GB, with a metadata zip of each replay's title, tags, server and version).

**What a replay holds.** A `.mcpr` is every packet the recording client *received*, with its
arrival time, plus the recording player as an entity: ReplayMod writes one movement packet per
client tick for it (two in 2.x: tick start and tick end, merged here) and its arm swings. So a
replay has, at the client's own timing, the recording player's tick-by-tick position and rotation
and every other player's position as the client received it.

**What it loses.** Rotations are bytes (1.40625 degrees), 1.8 positions 1/32 of a block, attacks
and pings are not recorded. `test-harness/human-data/mcpr_to_augrec.py` converts a replay into an
Augur recorder journal: an attack is inferred from an own swing followed within 600 ms by a hurt
status of a player in front within 4.5 blocks; a synthetic ping before each own tick marks every
packet received before that tick as processed (the earliest moment it could have been rendered,
the conservative choice for a latency test). `ReplayCenterTest` runs the journals through the
current build with Aim/Reaction switched on, and leaves out the checks that need full precision
(the rotation grid, exact view rays, click timing, movement).

**Does the format matter?** Twelve full-precision harness recordings (`AUGUR_RECORD=1`: legit
bots and the aim-assist, strong-assist, aim-lock and movement-correction bots, 3 minutes each)
were replayed exact and cut to the replay grids:

| bots | Aim/Smooth max R0, exact | cut to 1.40625° and 1/32 block |
|---|---|---|
| 8 legit players and opponents | 0.234 | 0.250 |
| `aimassist_strong` | 0.654 (t 8.6) | 0.688 (t 9.2) |
| `aimlock` | 0.964 | 0.962 |
| `movefix` | 1.081 | 1.109 |
| `aimassist` (low gain) | 0.200 | 0.185 |

The grids neither create nor hide a same-tick response, so replays measure what Aim/Smooth sees.

**Real PvP.** 305 replays were downloaded (titles and tags matching PvP game modes, uploads titled
or tagged as cheating evidence excluded), 205 converted with at least 10 inferred hits: **52.7
hours, 14,753 hits**, mostly Hypixel 1.8.9 (Bed Wars, SkyWars, duels, UHC), plus practice servers.

| | real PvP players (205 replays) | legit harness bots |
|---|---|---|
| Aim/Smooth evaluated | 109 replays | every session |
| max R0 per replay, p50 / p90 / p99 / max | 0.246 / 0.512 / 0.752 / 0.795 | at most 0.25 |
| R0 with t >= 3 (7 replays) | 0.24-0.71 | none |
| Aim/Smooth alerts, 0.6.0 cutoffs | **1 replay** (2 alerts) and 1 more with one flag | none |
| Aim/Reaction (enabled for the test), replays with 30+ events | 16, mean early response at most 0.47, no flag | - |
| any other kept check | nothing | - |

Real players couple their rotation to the target's motion in the same tick far more than the
bots' modelled hands do: one replay in ten reaches an R0 above 0.5 at some point, against a
cutoff of 0.45. The alerting replay is a 5-minute 1.8.9 practice-server clip titled "Satisfying
combos" (283 hits, R0 0.714 with t 3.11); whether its player used an assist cannot be known. Every
cheat-bot verdict in the 0.6.0 runs had t >= 4.2, so 0.7.0 raised Aim/Smooth's `min-t` from 3 to 4:
the 205 replays then reach no verdict at all. Excluding the targets' knockback (`exclude-knockback`)
changed nothing on the alerting replay, so it is not one's own hits moving the target along the
aim.

Uploads tagged or titled as cheating evidence (86 converted) were replayed too, but in those the
recording player is mostly the reporter, not the cheater, so they are not cheat data: they only
add 18.9 hours of mostly legit play (no alert).

The replays are third-party data without a stated license: `fetch_replaycenter.py` downloads single
replays out of the tars on request into `human-data/replaycenter/` (git-ignored), and nothing that
identifies a player is committed.

**Other sources checked this round.** The Hugging Face set
[`minecraftrankeddataset/ranked-minecraft-pvp-review-sample`](https://huggingface.co/datasets/minecraftrankeddataset/ranked-minecraft-pvp-review-sample)
(6,000 ranked 1v1 UHC matches, CC-BY-4.0) holds match totals (hits, combos, crits, damage), not
inputs. NetVision and KaelusAI's Shard publish code only (Shard sends data to its own cloud);
LumoAiDetector's releases are plugin jars.

## Round 9: hotbar-key timing in real PvP (Augur 0.9.0)

The [markov-ai/gaming-500-hours](https://huggingface.co/datasets/markov-ai/gaming-500-hours)
dataset (Hugging Face, CC BY-NC 4.0) records raw OS input events (key and button down/up, scroll,
cursor) at about 17 ms resolution next to gameplay video; its 75 Minecraft sessions (41.3 h) include
about twenty PvP sessions on Lunar Client 1.21.11 practice servers. It has no packets, rotations or
targets, but it is the first public source of real players' *hotbar-key* timing in PvP.
`test-harness/human-data/markov_timing.py` reads the event files of the 34 sessions that mention PvP
or combat (downloaded to `human-data/markov/`, never committed): a hotbar key lands within 50 ms
before a left click 19% of the time (n 329), a swap-hit-swap round trip never took less than 63 ms
(n 100, 6% under 100 ms), a hit-swap-hit never less than 134 ms (n 87). A Monte Carlo over the tick
phase of the 74 recorded swap-hit-swap sequences put the old AttributeSwap/RoundTrip rule at 2.3% of
a human swapper's swaps, which made it a rate test ([mace-pvp.md](mace-pvp.md)).

## Round 11: how often real players jump-reset

`Velocity/JumpReset` alerts when a player jumps on the very tick knockback is applied in at least
13 of 16 consecutive knockbacks taken on the ground. The 0.8 was a guess. Replay Center replays can
answer it exactly, because ReplayMod 1.0.x (most 1.8 PvP uploads) records two kinds of velocity
packet for the recording player: the server's knockback on the player's real entity id, and
ReplayMod's own record of the player's motion under a fixed fake id, twice per client tick, at
1/8000 b/t. After a knockback with vertical speed `v`, the motion record reads `v`, then the motion
after that tick's move: `(v - 0.08) * 0.98` without a jump, or exactly `(0.42 - 0.08) * 0.98 =
0.3332` when the player jumped on that tick, since a jump replaces the vertical speed. No grid
problem: the two values are thousands of 1/8000 steps apart. (An arc-height method on positions was
tried first and fooled by those motion records; the exact values replaced it.)

`human-data/jumpreset_replays.py` counts a knockback when the player stood on the ground before it
(motion -0.0784), it is a melee hit (0.2-0.5 up, some horizontal push, not within 0.01 of 0.42) and
the next motion is one of the two values.

| | |
|---|---|
| replays with clean on-ground knockback | 213 of 1,519 (ReplayMod 2.x files have no motion record) |
| on-ground knockbacks | 2,956 |
| jumped on the knockback tick | 40 (1.4%) |
| players with 16 or more | 43; best 16-knockback window **3 of 16** (19%) |

Real 1.8 PvP players almost never land the exact tick, and none came within a factor of four of
the alert threshold (13 of 16). glazed's JumpResetMacro on a real client in Windows Sandbox was
caught by this check after 185 s. The threshold stays at 0.8: these are 2015-2021 players, and jump resetting is
drilled harder on modern servers, so the margin is not used to lower it.

## Round 11: where else real PvP data could come from

The user's question was whether real PvP recordings exist that we were not finding. Checked on
2026-11-30:

| source | result |
|---|---|
| Replay Center (archive.org) | **the answer**: its metadata lists 1,529 PvP-tagged multiplayer replays in versions the converter reads (about 376 hours); rounds 7-10 used a 304-replay sample. All of them are now fetched (below). |
| Hugging Face Hub | `minecraftrankeddataset/ranked-minecraft-pvp-review-sample` (2026-10): 6,000 ranked UHC matches from FlowPvP with per-match aggregates (hits, longest combo, crits, ping, rating); no movement, aim or timing; the full 2.6 M-match release is gated until a paper is published. `jason-yoo-108/lifelong-plaicraft`: PLAICraft gameplay as video latents only ("no keyboard/mouse logs"). Nothing else with player inputs. |
| Zenodo | nothing PvP; MineRL 2019 (mining/navigation camera, overlaps VPT) |
| GitHub / web search | replay tooling (ServerReplay, Flashback, `.mcpr` viewers and libraries) but no shared PvP replay collections; repository code search needs a token |
| YouTube | video holds no packets; descriptions searched in round 8 linked no replay files. Inverse-dynamics models (VPT's IDM) recover only coarse, binned camera moves, far too coarse for aim checks. |
| ML anticheat plugins (MLSAC, MX) | train on their own servers' data; nothing published |

## Round 11: the whole Replay Center PvP set

All 1,529 PvP-tagged replays were fetched (`fetch_replaycenter.py --select pvp --limit 1600`) and
converted (`convert_parallel.py`, at least 10 inferred attacks): **965 players, 247 hours, 61,832
attacks**, 4.7 times round 7's set. Through the current build:

- **Aim/Smooth** alerted on 2 players and gave a single verdict to 2 more, all through the
  early-response path (R0 + R1 within 50 ms): 0.757-0.796 with R0 0.33-0.55 and t 4.2-6.7. The
  uploaders' titles describe ordinary duels and BedWars. That path's bar (0.75) came from harness
  bots (legit up to 0.71, strong assists from 0.86); real players at 1.4-degree resolution reach
  0.80. Raised to **0.85**: 0 alerts on the 965, one single verdict left (06018, a same-tick
  response above 1 from 215 samples). The replay report now prints each verdict's statistics and,
  per player, the largest early response that met the path's other two conditions (19 players have
  one; the top four are 0.74, 0.774, 0.787, 0.796).
- **Aim/Reaction** (experimental, off by default): evaluated in 72 players; early response p99 0.595.
- **Timer/Drift** (new this round) alerted on 72 replays, an artifact of the journals: they carry
  one synthetic ping per recorded movement, stamped with ReplayMod's recording time, and ReplayMod
  1.0.x records the player only when it moves (18.5-19.9 records per second with gaps of seconds).
  The tick-rate checks (Timer/Clock, Timer/Balance, now Timer/Drift) are excluded from replay
  reports; Timer/Drift is validated on real network clients instead (Windows Sandbox runs, bot gate).

## Round 12: real survival movement in natural terrain (Augur 0.11.0)

GamingDatasets' "10 hours of Minecraft gameplay with time-aligned world state" (Hugging Face,
gated, open evaluation licence: internal inspection and pipeline tests, no redistribution; recorded
16-23 November 2026 by three paid adult contractors who consented) is the first public data with
everything a movement replay needs: every client tick's exact position (doubles) and rotation, the
keys of that tick (forward, strafe, jump, sneak, sprint, attack, use), the chunks around the player
with full block palettes, and every block change. Ten one-hour survival sessions, 723,330 ticks. No
block in them is missing from 1.21.1's registry, and the recorded keybinds have none of 1.21.6's,
so the client is 1.21.x; the exact version is not recorded.

`human-data/gamecrate_convert.py` turns the MCAP state logs into compact streams;
`GamecrateReplayTest` rebuilds each world from them with the server's own block table (the plugin
writes it to `block-table.tsv` when `plugins/Augur/dump-block-table` exists) and feeds every tick
to the prediction engine. What the recordings do not contain is left open (the sprint state,
item use) or reported apart (riding and gliding: flat movement faster than any player on foot, or
anything over 0.7 blocks per tick; knockback is not recorded at all).

| | ticks |
|---|---|
| predicted | 665,175 (plus 55,254 riding or gliding, left out) |
| exact (offset below 1e-9) | 614,679 (92.4%) |
| over the 0.003 threshold | 9,202 (1.38%) |
| ... of which in water | 6,172 |
| ... beside stairs, slabs and other partial shapes | 1,825 |

The two large groups did not reproduce on real 1.21.1 clients: a lake one and two blocks deep
(`real_clients.py --scenario shallow`, wading and sprint-swimming) gave 12,407 movement packets
with none over the threshold, and four-block cobblestone staircases climbed at a sprint 70 times
gave none either. The recording client is probably a later 1.21 release whose water and step-up
code differs slightly; the replay is a survey, not a verdict on the engine. It found one real gap on
the way (a client wading under a low ceiling is forced into the swimming pose, which is not
crouching, so holding shift does not slow it; fixed in 0.11.0).

The same ticks through the rotation checks (`HumanReplayTest`, every tick judged as combat, the
recorded sensitivity where the options carry it): 363,288 rotation packets, no alert in any of the ten
sessions, one sub-threshold Aim/Linear violation, every rotation on the sensitivity grid. It is the
first check of Aim/Sensitivity, Aim/Linear and the rotation invariants on a current client (the VPT
data is from 2021).

## What is still uncalibrated

These checks have only seen bots and need real PvP players (enable `telemetry.enabled: true`):

- **Aim/Smooth** and **Aim/Reaction** now have real PvP with targets (Replay Center, above), but at
  1.4° rotations, from 1.8-era players, with attacks inferred from swings. 0.5.0's recorder
  ([recorder.md](../recorder.md)) lets a server collect full-precision data from consenting
  players.
- **TriggerBot**, **AutoCrystal/Timing**, **AutoFish**: human reaction times in combat.
  (**JumpReset** now has 1.8-era players, round 11 above; modern players are still unmeasured.) AutoClicker now rests on real click timing, but at survival tempo (see above);
  ChestStealer/Reaction and Inventory/ClickSpeed on real inventory use, but frame-quantised.
- **Timer/Balance**: real networks (Wi-Fi, mobile) can have more upstream jitter than the
  harness's FIFO proxy.
