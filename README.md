# Augur

**A prediction-based anticheat for Paper 1.21.1, with a harness that proves what it catches.**

Augur re-simulates every movement packet with exact vanilla physics. It reasons about what each
client could have known from the order of its answers to the server's pings, and it measures aim
and click behaviour statistically where determinism runs out. It ships with a reproducible test
harness: one command starts a Paper server, makes scripted legit and cheating bots fight, build,
mine and glide under simulated latency, and scores detection rate, time to flag and false
positives.

> **Latest: v0.3.0.** Every anticheat-bypass mode aimed at Grim in four open-source clients was
> tested, and the nine that beat Augur outright are now caught. Six new checks (69 in total).
> First calibration against 8.2 hours of recorded *real* players. [Changelog](CHANGELOG.md) ·
> [devlog](docs/devlog.md)

## Results

Each harness run has three latency phases (50 / 120 / 200 ms RTT, ±20% jitter). Every subject
profile plays 60 s in its own arena against an opponent. A cheat session counts as caught when
one of the profile's expected checks alerts. A legit session (legit subjects plus every opponent)
fails on *any* alert.

| version | seed | cheat sessions caught | within 30 s | legit sessions flagged |
|---|---|---|---|---|
| **0.3.0** | 1337 | 114/114 | 114/114 (mean 6.8 s, max 23.4 s) | **1/192** |
| **0.3.0** | 9001 | 114/114 | 114/114 (mean 6.7 s, max 28.6 s) | **0/192** |
| 0.2.0 | 1337 / 9001 | 81/81 · 81/81 | 81/81 · 79/81 | 0/147 · 0/147 |
| 0.1.0 | 1337 / 9001 | 45/45 · 45/45 | 44/45 · 45/45 | 0/63 · 0/63 |

The one legit alert in 0.3.0 (seed 1337) is a bot that walked through a block face its own world
copy apparently lacked; it is counted as a failure anyway ([details](docs/results.md)). Last
round's two slow detections are fixed: the strong aim assist now flags in 17–23 s (was up to
41 s), fastplace in 3–11 s.

**Real players** (offline replay of recorded human input, [details](docs/research/human-data.md)):
- 8.2 h over 132 episodes, every tick judged as combat;
- **0 episodes would alert**;
- the sensitivity grid recovered each player's real setting in **97.7%** of evaluations.

Per-profile times to flag and earlier scorecards are in [docs/results.md](docs/results.md).

## What makes it different

- **A 1e-9 movement engine.** It reproduces vanilla 1.21.1 down to the float sine table, collision
  epsilons and the 1.21 step-up rules. It searches every input, server-state version, knockback,
  block prediction and entity push the client could have acted on, so no tolerance envelope is
  left for "Grim-safe" speeds.
- **Proofs from ping order.** A ping answer proves the client processed everything sent before
  it. Augur uses that to prove:
  - an attacked entity was never visible yet, which catches crystal ID prediction with no
    threshold;
  - pings are held back while keepalives flow;
  - a container was clicked before it could have opened;
  - ticks were banked.
- **Vanilla's own packet logic as invariants.** It checks what `MultiPlayerGameMode`,
  `handleKeybinds` and `sendPosition` can and cannot send: dig sequences, uses while using, slot
  bursts, elytra starts, packets without a position, same-tick order.
- **Behaviour statistics with a physiological basis.** Aim assist is caught through the missing
  human visuomotor delay, triggerbots through crosshair-entry latency, and silent aim through
  sensitivity-grid breaks.
- **Tested against real bypasses and real players.** See [docs/research](docs/research/README.md).

## What it catches

69 checks. The full list with the vanilla behaviour behind each one is in
[docs/checks.md](docs/checks.md), and the module-by-module coverage table is in
[docs/coverage.md](docs/coverage.md).

| area | examples |
|---|---|
| Movement | speed, fly, step, strafe, NoFall (incl. status-packet landings), Jesus, NoWeb, KeepSprint, NoSlow (incl. re-use and slot-switch modes), velocity (incl. "dig" modes), collide speed, elytra fly, boat fly |
| Combat | reach, hitbox, killaura and multi-aura, silent aim, aim assist, triggerbot, autoclicker, backtrack, criticals, autoblock, sprint-reset packets, attribute swap |
| Packets & timing | timer, tick banking (TickBase), ping spoof and transaction disablers, crystal ID prediction, bad and flooding packets |
| World & inventory | scaffold, surround/auto-trap, fast place, fast break, instant re-break, nuker, ghost hand, inventory move (incl. close-swap), auto-armor, chest stealer, auto-totem, auto-fish |

Not covered: physics inside water or lava, horse and strider speed, X-ray, HitSelect, Blink as
such, and "human" log-normal autoclickers. Details in [docs/limitations.md](docs/limitations.md).

## Quick start

Requirements: JDK 21, Node.js 18+, Python 3.10+. All downloads are pinned and checksum-verified.

```bash
cd test-harness
./run-tests.sh --accept-eula        # Windows: run-tests.cmd --accept-eula
```

A full run takes about 35 minutes (3 phases × 51 profiles × 2 bots). `--accept-eula` accepts the
[Minecraft EULA](https://aka.ms/MinecraftEULA) for the local test server. Other flags are in
[docs/harness.md](docs/harness.md).

To build only the plugin: `cd anticheat && ./gradlew test shadowJar`, which produces
`build/libs/Augur-0.3.0.jar`. Put it in a Paper 1.21.1 server's `plugins/` folder; PacketEvents is
shaded in, so nothing else is needed. Configuration is in `plugins/Augur/config.yml`. Alerts go to the
console, to staff with `augur.alerts`, and to `alerts.jsonl`. Punishments are off by default.

## Repository layout

```
anticheat/            Gradle project: the plugin and its unit tests
  src/main/java/dev/augur/
    sim/              prediction engine (Simulator, PredictionEngine)
    world/            per-player client world replica, block table from the server registry
    data/             per-player state, transactions, entity tracking
    check/impl/       the checks, by area
test-harness/         run_tests.py, Mineflayer bots and profiles, server provisioning
  human-data/         scripts to fetch and replay recorded real players
docs/                 architecture, checks, coverage, harness, results, limitations
  research/           client bypass catalogue, Vape analysis, real-player calibration
  devlog.md           how each round went
CHANGELOG.md
```

## Documentation

- [Architecture and the prediction engine](docs/architecture.md)
- [Checks](docs/checks.md) · [Coverage of cheat modules](docs/coverage.md)
- [Test harness](docs/harness.md) · [Results](docs/results.md)
- [Research](docs/research/README.md): [client bypass techniques](docs/research/open-source-clients.md),
  [Vape](docs/research/vape.md), [real-player data](docs/research/human-data.md)
- [Limitations](docs/limitations.md) · [Devlog](docs/devlog.md) · [Changelog](CHANGELOG.md)

## Before relying on it

The deterministic checks (packet invariants, ping-order proofs, the engine at its default
tolerance) are designed to never flag a vanilla client. The statistical checks have only partly
seen real players: AutoClicker, TriggerBot, Aim/Smooth, Timer/Balance and the reaction-time
checks are calibrated on bots. Enable `telemetry.enabled: true`, watch real players, and only
then turn on punishments. Bedrock players through Geyser are skipped by default
(`ignore-bedrock`), because the proxy answers pings for them.

## Notes

- Cheat behaviour exists **only** as scripted bots that connect to the harness's own localhost
  server. There is no cheat client in this repository.
- Grim and the studied clients are GPL-3.0. They were read for concepts only, and no code was
  copied. Vanilla behaviour comes from the Paper 1.21.1 server jar.
