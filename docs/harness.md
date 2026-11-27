# Test harness

One command builds the plugin, provisions a Paper 1.21.1 test server, runs scripted legit and cheating Mineflayer bots under simulated latency, and scores detection rate, time to flag and false positives. Bots connect to localhost only.

```bash
cd test-harness
./run-tests.sh --accept-eula        # Windows: run-tests.cmd --accept-eula
```

Flags: `--duration 60`, `--latencies 50,120,200`, `--profiles legit,speed,...`, `--max-ttf 30`, `--skip-build`, `--score-only` (re-score the last run), `--seed N`. Exit code 0 means every gated cheat profile alerted within `--max-ttf` and no legit session alerted.

## How it works

- `run_tests.py` builds the plugin (unit tests + jar) and provisions `server/runtime`: a fresh
  superflat world, peaceful, PvP on, spawn protection 0, RCON on localhost with a random password,
  and the harness plugin config (telemetry on). It then runs each phase, scrapes `alerts.jsonl` and
  prints the scorecard. Exit code 0 means every cheat profile alerted within `--max-ttf` and no
  legit session alerted.
- `bots/run-scenario.js` runs one phase: a FIFO TCP latency/jitter proxy, one subject per profile
  plus an opponent each, in arenas 200 blocks apart. Pairs are teleported first so the server
  loads their chunks, then the arenas are built (RCON commands on unloaded chunks fail silently;
  failures are now logged), then the bots are put back on their spawns. Arena types: an obstacle
  course (slabs, blocks, 2-high pillars), flat, a cobweb field, water pools, an obsidian floor for
  crystals, and a stocked chest. Resistance V and saturation for everyone; totem arenas give the
  subject totems and lethal `/damage` every 5 s; elytra bots are launched 30 blocks up every 10 s.
  Some subjects are dropped from 8 blocks every 10 s (fall profiles). The runner refuses
  non-local hosts.
- `bots/lib/combat-bot.js` drives each bot **in vanilla tick order** by wrapping prismarine's
  `simulatePlayer`: aim, then clicks and attacks, then item use, then keys and sprint packets, then
  physics, then the movement packet. Bots apply vanilla's 0.6× sprint-hit slowdown,
  attack-strength rules and the 0.2× item-use slowdown, and they ray-cast hits against the
  interpolated target view, *including* block outlines and cobwebs. Every rotation-carrying packet
  gets an exact float rotation from the vanilla mouse pipeline (`lib/mouse.js`). Every bot also
  applies **vanilla entity pushing** (`Entity.push`, from both players' aiStep, against the
  opponent as it renders it), which prismarine lacks, so body-to-body fights are realistic.
- `bots/lib/tasks.js` adds world tasks with raw packets in vanilla order: a builder that aims at
  block faces and places with the exact cursor, mines with vanilla's swing pattern and
  float-accumulated progress, crystal PvP, shield blocking with RELEASE_USE_ITEM, chest looting at
  human pace, and elytra glides.
- Cheat behaviour is a small set of switches in `profiles.js`: movement scaling, hover,
  onGround spoofing, extra ticks, skipped slowdown, extra targets, no swing, post-tick attacks,
  rotation spoofs, trigger clicking, a delayed target view, blind or multi placement, every-tick
  placement, 70% digs, crystal ID prediction, attacking through the shield, ignoring cobwebs,
  standing on water, emptying chests on arrival, packet sprint resets, withheld pings and
  elytra hover. Round 3 added the techniques of public bypass modes
  ([research](research/open-source-clients.md)):
  - cancelled knockback with duplicate positions and a STOP at the feet;
  - "collide" speed;
  - re-sent USE_ITEM and slot-switch NoSlow;
  - status-packet NoFall landings;
  - START+ABORT+STOP on cobwebs;
  - instant re-break;
  - START_FALL_FLYING spam;
  - tick banking;
  - close-swap inventory clicks;
  - "rewound" packet criticals;
  - log-normal "human" autoclicking.

## Profiles

51 profiles run in the default gate: 38 from earlier rounds plus 13 of the 14 added in round 3.
`clicker_lognormal` and `jumpreset` only run on request (`--profiles`): Augur does not separate
them reliably.

| round-3 profile | technique (source mode) | expected detection |
|---|---|---|
| `legit_crowd` | legit, fights body to body (hitboxes overlap, vanilla pushing every tick) | none |
| `collidespeed` | +0.08 b/t along the look direction near entities (Speed "collide") | Simulation/Offset |
| `velocity_dig` | knockback dropped; position resent 4×; STOP at the feet (Velocity "duplicate exempt") | Dig/Sequence, BadPackets/DuplicateRotation, Velocity, Simulation |
| `noslow_reuse` | shield blocking without slowdown; USE_ITEM re-sent every 2 ticks | BadPackets/UseWhileUsing, NoSlow/ItemUse |
| `noslow_switch` | offhand shield without slowdown; slot +1, +2, back every tick | BadPackets/SlotBurst, NoSlow/ItemUse |
| `legit_fall` | legit, dropped 8 blocks every 10 s | none |
| `nofall_status` | the landing tick sends a status packet without position | Simulation/Offset (`no-position`) |
| `noweb_dig` | ignores cobwebs; START+ABORT+STOP on the web every tick | Dig/Sequence, NoWeb/Stuck |
| `rebreak` | re-places a mined block, finishes it with a lone STOP | Dig/Sequence |
| `elytra_spam` | START_FALL_FLYING twice per airborne tick, no elytra, slow descent | BadPackets/FallFlying, Simulation/Offset |
| `tickbase` | banks up to 3 ticks at 0.9× out of reach, spends them on approach | Timer/Balance |
| `invmove_swap` | quick-move click + close in the same tick while walking | Inventory/Instant |
| `criticals_packet` | +0.003 / +0.001 hops with onGround=false while standing | Simulation/Offset, GroundSpoof/NoGround |
| `clicker_lognormal` (research) | i.i.d. log-normal clicks, σ 0.45, 11–14 CPS | not detected |

The earlier profiles are described in `bots/profiles.js`.

## Real-player replay

`test-harness/human-data/` downloads a sample of recorded real players (OpenAI VPT) and turns it
into per-tick CSVs, and `HumanReplayTest` replays them through Augur. See
[research/human-data.md](research/human-data.md).
