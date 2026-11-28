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

## Your own players

The data above has no PvP with target positions. Augur's opt-in recorder collects exactly that
on your server, from players who agree; see [docs/recorder.md](../../docs/recorder.md).
