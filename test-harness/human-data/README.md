# Real-player replay data

These scripts download a sample of OpenAI's [Video PreTraining](https://github.com/openai/Video-Pre-Training)
contractor recordings and turn them into compact per-tick CSVs for `HumanReplayTest`. The
recordings are real Minecraft players at 20 Hz: raw mouse counts, keys, GUI state, and the
client's own yaw and pitch. Only the action and options files are fetched, not the videos.
Nothing downloaded is executed, and the downloads are git-ignored.

```bash
curl -O https://openaipublic.blob.core.windows.net/minecraft-rl/snapshots/all_10xx_Jun_29.json
curl -O https://openaipublic.blob.core.windows.net/minecraft-rl/snapshots/all_7xx_Apr_6.json
python -I fetch_vpt.py . raw 45        # one episode per player, 45 players per index (~3 GB)
python -I extract_vpt.py raw ticks     # ticks/*.csv + ticks/manifest.json
cd ../../anticheat
./gradlew test --tests dev.augur.tools.HumanReplayTest -Daugur.humanReplay=../test-harness/human-data/ticks
```

The report goes to `anticheat/build/reports/human-replay.txt`. Results and caveats are in
[docs/research/human-data.md](../../docs/research/human-data.md).
