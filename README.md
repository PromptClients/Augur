# Augur

**A prediction-based anticheat for Paper 1.21.1, with a harness that proves what it catches.**

Augur re-simulates every movement packet with exact vanilla physics. It reasons about what each
client could have known from the order of its answers to the server's pings, and it measures aim
and click behaviour statistically where determinism runs out. It ships with a reproducible test
harness: one command starts a Paper server, makes scripted legit and cheating bots fight, build,
mine and glide under simulated latency, and scores detection rate, time to flag and false
positives.

> **Latest: v0.5.0.** The engine now simulates water and lava exactly (until now every tick in a
> fluid was exempt): swimming, flowing water, Depth Strider, Dolphin's Grace, lava. Validated cell by
> cell against real vanilla clients, it catches water speed, swim fly, Jesus "bob" modes and
> knockback cancelled in water. New: real 1.8 PvP data (HALData), an opt-in gameplay recorder for
> collecting real PvP on your own server, and Meteor Client tested on real clients.
> [Changelog](CHANGELOG.md) · [devlog](docs/devlog.md)

## Results

Each harness run has three latency phases (50 / 120 / 200 ms RTT, ±20% jitter). Every subject
profile plays 60 s in its own arena against an opponent. A cheat session counts as caught when
one of the profile's expected checks alerts. A legit session (legit subjects plus every opponent)
fails on *any* alert.

| version | seed | cheat sessions caught | within 30 s | legit sessions flagged |
|---|---|---|---|---|
| **0.5.0** | 1337 | 118/120 | 112/120 (mean 9.1 s, max 57.7 s) | **0/204** |
| **0.5.0** | 9001 | 120/120 | 115/120 (mean 8.5 s, max 51.4 s) | 1/204 |
| 0.4.0 | 1337 / 9001 | 113/114 · 113/114 | 108/114 · 110/114 | 0/192 · 0/192 |
| 0.3.0 | 1337 / 9001 | 114/114 · 114/114 | 114/114 · 114/114 | 1/192 · 0/192 |
| 0.2.0 | 1337 / 9001 | 81/81 · 81/81 | 81/81 · 79/81 | 0/147 · 0/147 |
| 0.1.0 | 1337 / 9001 | 45/45 · 45/45 | 44/45 · 45/45 | 0/63 · 0/63 |

Seed 1337 flagged no legit session; seed 9001 flagged one, an opponent bot whose world fell out of
step with the server's (the 0.3.0 class, no water involved). The water cheats are caught in 1–12 s.
The detection gate does not pass ([details](docs/results.md)): the `aimassist` bot takes 37–56 s,
because AutoClicker waits for 400 clicks of stationary tempo so that it never flags real players'
steady clicking, and `tickbase` was missed twice at 50 and 200 ms on seed 1337.

**Real players** (offline replay of recorded human input, [details](docs/research/human-data.md)):
- 14.7 h over 240 episodes in five tasks (survival, diamonds, house building), every tick judged as
  combat: **0 episodes would alert**, and the sensitivity grid recovered each player's real setting
  in **99.2%** of evaluations;
- 12,269 real block placements and 6,108 inventory clicks, far from FastPlace's and
  Inventory/ClickSpeed's limits;
- 13 h of real click timing from 40 players, which changed AutoClicker (real hands click as
  regularly as a uniform autoclicker; their tempo drifts, an autoclicker's does not);
- **real PvP**: 25 min of legit 1.8 PvP and 43 min of 2016 cheat clients (FrozenOrb's HALData):
  0 of 53 legit clips alert, Aim/Sensitivity alerts on 61 of 75 cheat-client clips, and real PvP
  clicking turns out as irregular as a "human" autoclicker (so that one stays undetected on
  purpose).

**Real clients** ([details](docs/research/real-clients.md)):
- 18 legit real vanilla clients in the final runs (duels, a crowd, replays of recorded players,
  wanderers, swimmers in still and flowing water and lava with Depth Strider and Dolphin's Grace):
  **0 alerted**. Every one of the 554 water cells the swimmers touched got the same surface
  height and flow in Augur as in the client;
- Wurst 7.51.2 at default settings, localhost only: 16 of 19 modules caught (Killaura 0.9 s,
  Reach 0.4 s, Flight 0.9 s, Timer 5.8 s); AimAssist was not;
- Meteor 0.5.8 at default settings (new): Jesus in both modes, Speed, Flight, NoFall, Step,
  KillAura, Velocity, Criticals and AutoClicker caught; Spider was not reached in 150 s.

Per-profile times to flag and earlier scorecards are in [docs/results.md](docs/results.md).

## What makes it different

- **A 1e-9 movement engine.** It reproduces vanilla 1.21.1 down to the float sine table, collision
  epsilons and the 1.21 step-up rules, and since 0.5.0 water and lava: flow pushes from every
  fluid cell, swimming, sinking, Depth Strider and the jump out of water, matched cell by cell
  against real clients. It searches every input, server-state version, knockback,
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
- **Tested against real bypasses, real players and real clients.** Recorded players' input, real
  vanilla clients replaying it, and real cheat modules. See [docs/research](docs/research/README.md).

## What it catches

70 checks (one experimental, off by default). The full list with the vanilla behaviour behind each one is in
[docs/checks.md](docs/checks.md), and the module-by-module coverage table is in
[docs/coverage.md](docs/coverage.md).

| area | examples |
|---|---|
| Movement | speed, fly, step, strafe, NoFall (incl. status-packet landings), Jesus (solid and bob), water and lava speed, swim fly, NoWeb, KeepSprint, NoSlow (incl. re-use and slot-switch modes), velocity (incl. "dig" modes and in water), collide speed, elytra fly, boat fly |
| Combat | reach, hitbox, killaura and multi-aura, silent aim, aim assist, triggerbot, autoclicker, backtrack, criticals, autoblock, sprint-reset packets, attribute swap |
| Packets & timing | timer, tick banking (TickBase), ping spoof and transaction disablers, crystal ID prediction, bad and flooding packets |
| World & inventory | scaffold, surround/auto-trap, fast place, fast break, instant re-break, nuker, ghost hand, inventory move (incl. close-swap), auto-armor, chest stealer, auto-totem, auto-fish |

Not covered: horse and strider speed, bubble columns, X-ray, HitSelect, Blink as such, "human"
log-normal autoclickers (real PvP clicks as irregularly), and low-gain mouse-level aim assists
(Wurst's AimAssist; the experimental Aim/Reaction separates it so far). Older clients through
ViaVersion stay exempt in fluids. Details in [docs/limitations.md](docs/limitations.md).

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
`build/libs/Augur-0.5.0.jar`. Put it in a Paper 1.21.1 server's `plugins/` folder; PacketEvents is
shaded in, so nothing else is needed. Configuration is in `plugins/Augur/config.yml`. Alerts go to the
console, to staff with `augur.alerts`, and to `alerts.jsonl`. Punishments are off by default.

To help calibrate Augur on real PvP, turn on the [recorder](docs/recorder.md) for players who
agree (`augur.record`): it writes anonymised recordings that any later build can replay.

## Repository layout

```
anticheat/            Gradle project: the plugin and its unit tests
  src/main/java/dev/augur/
    sim/              prediction engine (Simulator, PredictionEngine)
    world/            per-player client world replica, block table from the server registry
    data/             per-player state, transactions, entity tracking
    check/impl/       the checks, by area
    record/           the opt-in gameplay recorder
test-harness/         run_tests.py, Mineflayer bots and profiles, server provisioning
  real_clients.py     real headless Minecraft clients against the same server
  client/driver/      input-driver mod for those clients (keys and mouse only, localhost only)
  human-data/         scripts to fetch and replay recorded real players, real click timing, real PvP
  bots/lib/vanilla-physics.js   the bots' physics with vanilla 1.21.1 water and lava
docs/                 architecture, checks, coverage, harness, results, limitations
  research/           client bypass catalogue, Vape analysis, real players, real clients
  devlog.md           how each round went
CHANGELOG.md
```

## Documentation

- [Architecture and the prediction engine](docs/architecture.md)
- [Checks](docs/checks.md) · [Coverage of cheat modules](docs/coverage.md)
- [Test harness](docs/harness.md) · [Results](docs/results.md)
- [Research](docs/research/README.md): [client bypass techniques](docs/research/open-source-clients.md),
  [Vape](docs/research/vape.md), [real-player data](docs/research/human-data.md),
  [real clients](docs/research/real-clients.md)
- [Recording real gameplay](docs/recorder.md)
- [Limitations](docs/limitations.md) · [Devlog](docs/devlog.md) · [Changelog](CHANGELOG.md)

## Before relying on it

The deterministic checks (packet invariants, ping-order proofs, the engine at its default
tolerance) are designed to never flag a vanilla client. The statistical checks have only partly
seen real players: TriggerBot, Aim/Smooth, Timer/Balance and the reaction-time checks are
calibrated on bots and model-driven real clients, and AutoClicker on real click timing at
survival tempo and on 25 minutes of real 1.8 PvP. Enable `telemetry.enabled: true`, watch real players, and only
then turn on punishments. Bedrock players through Geyser are skipped by default
(`ignore-bedrock`), because the proxy answers pings for them.

## Notes

- Cheat behaviour exists as scripted bots, and as official open-source client releases built
  locally (never committed), all connecting only to the harness's own localhost server. There is no
  cheat client in this repository.
- Grim and the studied clients are GPL-3.0. They were read for concepts only, and no code was
  copied. Vanilla behaviour comes from the Paper 1.21.1 server jar.
