# Real-player data

Scripts that download public recordings of real Minecraft players and turn them into compact
streams for Augur's offline replays. Nothing downloaded is executed, and the downloads are
git-ignored. Results and caveats: [docs/research/human-data.md](../../docs/research/human-data.md).

## OpenAI VPT: rotations, keys, placements, inventories

[Video PreTraining](https://github.com/openai/Video-Pre-Training) contractor recordings, 20 Hz:
raw mouse counts, keys, GUI state, the client's own yaw/pitch, position and cumulative statistics.
Only the action and options files are fetched, never the video.

```bash
mkdir idx && cd idx
for n in all_6xx_Jun_29 all_7xx_Apr_6 all_8xx_Jun_29 all_9xx_Jun_29 all_10xx_Jun_29; do
  curl -O https://openaipublic.blob.core.windows.net/minecraft-rl/snapshots/$n.json; done
cd ..
python -I fetch_vpt.py idx raw all_10xx_Jun_29=60 all_7xx_Apr_6=60 all_6xx_Jun_29=60 all_8xx_Jun_29=70 all_9xx_Jun_29=70
python -I extract_vpt.py raw ticks     # ticks/*.csv + ticks/manifest.json (~3.6 GB downloaded)
cd ../../anticheat
./gradlew test --tests dev.augur.tools.HumanReplayTest -Daugur.humanReplay=../test-harness/human-data/ticks
# report: anticheat/build/reports/human-replay.txt
```

`extract_vpt.py` also writes blocks placed per tick, damage dealt and the GUI type; the CSVs feed
`real_clients.py --scenario replay` too (real vanilla clients replaying the recorded inputs).

## Minecraft Mouse Dynamics: click timing

40 players, about 19 minutes of Minecraft each, every mouse event with sub-millisecond time stamps
(Siddiqui, Dave and Seliya, 2021).

```bash
mkdir mmd && cd mmd
curl -L -o 40raw.zip https://raw.githubusercontent.com/NyleSiddiqui/Minecraft-Mouse-Dynamics-Dataset/master/40raw.zip
python -I -c "import zipfile; zipfile.ZipFile('40raw.zip').extractall('x40')"
cd ..
python -I extract_mmd.py mmd/x40 clicks                 # one press-time file per player
python -I fit_click_model.py clicks clicks-model 40     # sustained PvP-tempo streams from a fitted model
cd ../../anticheat
./gradlew test --tests dev.augur.tools.HumanClickReplayTest -Daugur.clickReplay=../test-harness/human-data/clicks
./gradlew test --tests dev.augur.tools.HumanClickReplayTest -Daugur.clickReplay=../test-harness/human-data/clicks-model
# report: anticheat/build/reports/human-clicks.txt (+ the tick intervals AutoClicker saw)
```

## HALData: real PvP and 2016 cheat clients

FrozenOrb's [HALData](https://github.com/FrozenOrb/HALData): 30-second clips recorded server-side
on a 1.8 PvP server in 2016 (legit players, named cheat clients, caught cheaters, an external
autoclicker), with per-packet rotation deltas and click and attack times. The repository has no
license file, so the clips are downloaded at a pinned commit and checked against a digest, never
committed.

```bash
python -I fetch_haldata.py hal-zip hal
cd ../../anticheat
./gradlew test --tests dev.augur.tools.HalReplayTest -Daugur.halReplay=../test-harness/human-data/hal
# report: anticheat/build/reports/hal-replay.txt
```

## Replay Center: real PvP with target positions

ReplayMod's Replay Center (2015-2021) survives on the Internet Archive as
[replay_center_archive](https://archive.org/details/replay_center_archive): 15,083 `.mcpr` replays
in yearly tars (87 GB) and a metadata zip. archive.org serves single tar members, so
`fetch_replaycenter.py` reads the metadata, picks replays by version, server, length and the
uploader's title and tags, and downloads only those (into `replaycenter/`, git-ignored; the
replays have no stated license and are never committed). `mcpr_to_augrec.py` parses them (1.8.x
and 1.12.1/1.12.2) and writes Augur recorder journals; it reads the zip in memory and never
extracts it. See [docs/research/human-data.md](../../docs/research/human-data.md) for what a
replay holds and loses.

```bash
python -I fetch_replaycenter.py --select pvp --limit 300 --workers 5
python -I mcpr_to_augrec.py replaycenter/pvp replay-journals/pvp --label legit --min-attacks 10
cd ../../anticheat
./gradlew test --rerun --tests dev.augur.tools.ReplayCenterTest -Daugur.replayCenter=../test-harness/human-data/replay-journals/pvp
# report: anticheat/build/reports/replay-center.txt
```

`--select hack` picks uploads titled or tagged as cheating evidence; in those the recording player
is usually the reporter, so they are not cheat data.

Round 11 fetched the whole PvP pool (1,529 replays, `--limit 1600`; 965 usable players after
`--min-attacks 10`). `convert_parallel.py` converts in parallel and skips replays that already
have a journal. `jumpreset_replays.py` measures real jump resets from ReplayMod 1.0.x's own motion
records of the player (after a knockback the next motion is exactly 0.3332 when the player jumped
on that tick); it writes nothing that identifies a player.

```bash
python -I fetch_replaycenter.py --select pvp --limit 1600 --workers 4
python -I convert_parallel.py replaycenter/pvp replay-journals/pvp --min-attacks 10 --workers 3
python -I jumpreset_replays.py replaycenter/pvp --workers 3
```

## markov-ai gaming dataset: hotbar-key and click timing in PvP (0.9.0)

Raw OS input events (keys, mouse buttons, scroll) from Lunar Client 1.21.11 PvP practice sessions,
[markov-ai/gaming-500-hours](https://huggingface.co/datasets/markov-ai/gaming-500-hours)
(CC BY-NC 4.0; videos are not downloaded). The timing behind AttributeSwap's rate test
([docs/research/mace-pvp.md](../../docs/research/mace-pvp.md)):

```bash
python -I fetch_markov.py                       # -> markov/<id>.events.json (~420 MB, git-ignored)
python -I markov_timing.py markov --json markov/timing.json
```

## GamingDatasets: survival movement with world state (0.11.0)

[minecraft-10hr-mcap-actions](https://huggingface.co/datasets/GamingDatasets/minecraft-10hr-mcap-actions)
(gated: accept the conditions on the page, then `hf auth login`; open evaluation licence, internal
use only, never redistribute):

    cd human-data/gamingdatasets
    uvx --from huggingface_hub hf download GamingDatasets/minecraft-10hr-mcap-actions --repo-type dataset         --include "*.jsonl" --include "*.json" --include "*.md" --include "sessions/*/seg-*.mcap" --local-dir .
    cd ../.. && uv run human-data/gamecrate_convert.py human-data/gamingdatasets --jobs 6
    uv run human-data/gamecrate_to_ticks.py human-data/gamingdatasets human-data/gamingdatasets/ticks

The video (44 GB) is not needed. Copy the server's block table (start the harness server once with
`plugins/Augur/dump-block-table` present) to `human-data/gamingdatasets/block-table-1.21.1.tsv`, then

    ./gradlew test --tests dev.augur.tools.GamecrateReplayTest -Daugur.gamecrate=<.../gamingdatasets>
    ./gradlew test --tests dev.augur.tools.HumanReplayTest -Daugur.humanReplay=<.../gamingdatasets/ticks>

## Your own players

Augur's opt-in recorder collects full-precision PvP with target positions on your server, from
players who agree; see [docs/recorder.md](../../docs/recorder.md).
