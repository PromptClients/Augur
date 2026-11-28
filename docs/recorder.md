# Recording real gameplay

Augur's statistical checks (aim smoothness and reaction, triggerbot latency, click timing) can
only be calibrated on real players fighting real players, and no public dataset has that with
target positions. The recorder lets a server owner collect it on their own server, with their
players' consent, and re-run it through any later Augur build.

## What it records

For each recorded player, one gzip text file with the inputs Augur's checks see:

- every movement packet (position, rotation, ground flag), arm swing, attack, interaction,
  item use, hotbar change, sprint and sneak change, teleport confirmation;
- every ping Augur sends and the answer, with times (this is what lag compensation runs on);
- the other players' positions as the server sent them to this client (spawns, moves,
  teleports, removals);
- knockback the player received, server teleports, and the per-tick state Augur reads from the
  server (movement speed, reach and attack speed attributes, hand state, food).

Not recorded: chat, names, UUIDs, IP addresses, inventories, the world. The format is described at
the top of [`Journal.java`](../anticheat/src/main/java/dev/augur/record/Journal.java).

## Privacy

- **Opt-in.** Off unless `recorder.enabled: true`. Even then only players with the
  `augur.record` permission (default: nobody) or players an admin starts by command are recorded.
  `all-players: true` records everyone. Only use it when every player has agreed, for example on
  a private test server.
- **Anonymous.** A recording names its player by a salted hash (12 hex digits). The salt is
  generated once per server (`recordings/salt.txt`) and never written into a recording, so the
  same player gets the same id on your server and an unrelated one elsewhere.
- **No locations.** Horizontal coordinates are shifted by a random whole number of blocks per
  recording (up to ±100,000), and the offset is not stored. Distances, angles and movement are
  unchanged, so the checks see the same geometry.
- A size cap (`max-megabytes`) stops recording for the rest of the server run.

## Use

```yaml
# plugins/Augur/config.yml
recorder:
  enabled: true
  all-players: false
  directory: recordings
  max-megabytes: 1024
```

```
/augur record <player> start [label]     e.g. label "legit", "cheat:wurst-killaura", "pvp-event"
/augur record <player> stop
```

Players with `augur.record` start recording automatically about a second after joining, and stop
when they leave. Files land in `plugins/Augur/recordings/<date>/<id>-<time>.augrec.gz`.

## Replay

```bash
cd anticheat
./gradlew test --tests dev.augur.tools.RecordingReplayTest -Daugur.recordingReplay=<folder>
# report: build/reports/recording-replay.txt (per recording and per label)
```

The replay feeds every recorded line into a fresh `PlayerData` with the default configuration at
its recorded time. Because the world is not recorded, the movement engine sees unloaded terrain
and exempts every tick (Simulation and GroundSpoof are left out of the report); everything that
runs on rotations, clicks, attacks, entity positions and ping timing sees what it saw live.

`real_clients.py --record` turns the recorder on for the harness's real clients; the replay of
those recordings reproduces the live combat-check results (see [harness](harness.md)).
