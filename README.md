# Augur

**A prediction-based anticheat for Paper 1.21.1, with a harness that proves what it catches.**

Augur re-simulates every movement packet with exact vanilla physics. It reasons about what each
client could have known from the order of its answers to the server's pings, it measures aim and
click behaviour statistically where determinism runs out, and since 0.6.0 it runs randomized
experiments on clients whose false-positive rate is proven rather than calibrated. It ships with a
reproducible test harness: one command starts a Paper server, makes scripted legit and cheating bots fight, build,
mine and glide under simulated latency, and scores detection rate, time to flag and false
positives.

> **Latest: v0.6.0, beyond simulation.** A prediction engine only proves that *some* legal input
> explains a movement, so cheats ride its tolerance, cheat with legal inputs, or cheat with
> information. Augur now also *probes*: it shifts a suspect's opponent by a random ±1.2° in that
> player's packets and tests whether the aim follows the coin faster than a hand can (Probe/Aim),
> and it hides placebo-controlled decoy ores that only X-ray can see (Probe/Ore). Both tests carry
> a false-positive bound of 10⁻⁶ that comes from the randomization itself, with no human
> calibration data. Real Baritone `#mine` and real Meteor KillAura were caught by them.
> Simulation/Drift closes the last tolerance envelope. [Why and how](docs/research/beyond-simulation.md)
> · [Changelog](CHANGELOG.md) · [devlog](docs/devlog.md)

## Results

Each harness run has three latency phases (50 / 120 / 200 ms RTT, ±20% jitter). Every subject
profile plays 60 s in its own arena against an opponent. A cheat session counts as caught when
one of the profile's expected checks alerts. A legit session (legit subjects plus every opponent)
fails on *any* alert.

| version | seed | cheat sessions caught | within 30 s | legit sessions flagged |
|---|---|---|---|---|
| **0.6.0** | 1337 | **132/132** | 128/132 (mean 7.3 s, max 44.4 s) | **0/216** |
| **0.6.0** | 9001 | **132/132** | 128/132 (mean 7.2 s, max 50.5 s) | 3/216 |
| 0.5.0 | 1337 / 9001 | 118/120 · 120/120 | 112/120 · 115/120 | 0/204 · 1/204 |
| 0.4.0 | 1337 / 9001 | 113/114 · 113/114 | 108/114 · 110/114 | 0/192 · 0/192 |
| 0.3.0 | 1337 / 9001 | 114/114 · 114/114 | 114/114 · 114/114 | 1/192 · 0/192 |
| 0.2.0 | 1337 / 9001 | 81/81 · 81/81 | 81/81 · 79/81 | 0/147 · 0/147 |
| 0.1.0 | 1337 / 9001 | 45/45 · 45/45 | 44/45 · 45/45 | 0/63 · 0/63 |

Every cheat session was caught on both seeds. Tolerance-riding speed and glide (below the
engine's threshold) are caught in 2–11 s, an aim lock and a movement-correction aura in 17–18 s.
Seed 9001 flagged three legit opponents, none of them probed: a bot that walked through a block
face of the server's world (the 0.3.0 class), one pushed around by the collide-speed cheater, and
one Aim/Smooth verdict that Probe/Aim then refused to confirm. The detection gate still fails on
time ([details](docs/results.md)): the `aimassist` bot takes 37–51 s, because AutoClicker waits for
400 clicks of stationary tempo so that it never flags real players' steady clicking, and
`tickbase` took 31–34 s in one session per seed.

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

**Probes on real clients** ([details](docs/research/real-clients.md)):
- **Baritone 1.11.3 `#mine`** (it walks to ores it knows from the loaded chunks, hidden ones
  included): caught by Probe/Ore after 2.8 minutes of mining, 8 sent decoys reached against 1 shadow
  (a player who cannot see through rock reaches sent ones 10% of the time); Baritone with
  `legitMine` stayed clean;
- **Meteor KillAura**: caught by Probe/Aim after 169 probes; Wurst's low-gain AimAssist was not
  separated (it barely moves within 100 ms);
- every legit real client went through about 1,000–1,500 probes without an alert.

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

- **Randomized probes with a proven false-positive rate.** Simulation, however exact, cannot see
  cheats that move legally but decide with information or timing no human has. A probe is an
  experiment: a cryptographic coin picks a stimulus the client cannot tell from normal play, and a
  betting martingale tests the response. For any human the response is independent of the coin,
  so Ville's inequality bounds the chance of ever alerting by 10⁻⁶ per session, with no data about
  how humans play. Probe/Aim (random sideways shifts of the opponent) and Probe/Ore (decoy ores
  with a placebo control) are the first two.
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

74 checks (two experimental, off by default). The full list with the vanilla behaviour behind each one is in
[docs/checks.md](docs/checks.md), and the module-by-module coverage table is in
[docs/coverage.md](docs/coverage.md).

| area | examples |
|---|---|
| Movement | speed, fly, step, strafe, NoFall (incl. status-packet landings), Jesus (solid and bob), water and lava speed, swim fly, NoWeb, KeepSprint, NoSlow (incl. re-use and slot-switch modes), velocity (incl. "dig" modes and in water), collide speed, elytra fly, boat fly, tolerance riding below the engine's threshold |
| Information (probes) | X-ray and Baritone-style mining toward hidden ores, aim that follows the client's own world state (kill aura, aimbot, aim lock) |
| Combat | reach, hitbox, killaura and multi-aura, silent aim, aim assist, triggerbot, autoclicker, backtrack, criticals, autoblock, sprint-reset packets, attribute swap |
| Packets & timing | timer, tick banking (TickBase), ping spoof and transaction disablers, crystal ID prediction, bad and flooding packets |
| World & inventory | scaffold, surround/auto-trap, fast place, fast break, instant re-break, nuker, ghost hand, inventory move (incl. close-swap), auto-armor, chest stealer, auto-totem, auto-fish |

Not covered: horse and strider speed, bubble columns, HitSelect, Blink as such, "human"
log-normal autoclickers (real PvP clicks as irregularly), low-gain mouse-level aim assists
(Wurst's AimAssist; the experimental Aim/Reaction separates it so far), and movement correction
judged by its keys alone when the camera follows the same target (experimental Input/MoveFix). Older clients through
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
`build/libs/Augur-0.6.0.jar`. Put it in a Paper 1.21.1 server's `plugins/` folder; PacketEvents is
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
    probe/            randomized probes (aim shifts, decoy ores)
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
- [Research](docs/research/README.md): [beyond simulation](docs/research/beyond-simulation.md),
  [client bypass techniques](docs/research/open-source-clients.md),
  [Vape](docs/research/vape.md), [real-player data](docs/research/human-data.md),
  [real clients](docs/research/real-clients.md)
- [Recording real gameplay](docs/recorder.md)
- [Limitations](docs/limitations.md) · [Devlog](docs/devlog.md) · [Changelog](CHANGELOG.md)

## Before relying on it

The deterministic checks (packet invariants, ping-order proofs, the engine at its default
tolerance) are designed to never flag a vanilla client. The probes' bound holds for any player
whose responses do not depend on the coin; Probe/Aim assumes no legitimate client turns its camera
in response to another entity's rendered position within ~100 ms, and Probe/Ore that no
legitimate client sees blocks whose six faces are covered. The statistical checks have only partly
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
