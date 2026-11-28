# Changelog

All notable changes to Augur. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).
Each release lists the harness results it was validated with. The full scorecards are in
[docs/results.md](docs/results.md), and the story of each round is in [docs/devlog.md](docs/devlog.md).

## [0.3.0] - 2026-11-27: bypass techniques from real clients, real-player calibration

Validated: 114/114 cheat sessions caught within 30 s on seeds 1337 and 9001. Legit sessions
flagged: 0/192 on seed 9001, 1/192 on seed 1337 (a bot walking through a block face; see
docs/results.md).

### Research
- Read the anticheat-bypass modes of LiquidBounce, Meteor, ThunderHack and FDPClient (all GPL-3.0;
  concepts only, no code copied) and tested each against Augur. Nine techniques beat Augur 0.2.0
  outright and three more weakened a check; all twelve are fixed. See
  [docs/research/open-source-clients.md](docs/research/open-source-clients.md).
- Static analysis of Vape V4 (the launcher downloads its client after login, so nothing to
  extract) and Vape Lite (Themida-packed, no readable code or strings). Neither was run. No
  server-side signatures exist in the files; see [docs/research/vape.md](docs/research/vape.md).
- **Real-player calibration.** 8.2 hours of recorded real players (OpenAI VPT contractor data:
  per-tick client rotations and raw mouse counts) replayed through the rotation checks, with every
  tick judged as combat:
  - 0 of 132 episodes would alert;
  - the sensitivity grid recovered the real setting in 97.7% of evaluations;
  - all checks together produced 5 sub-threshold violations.

  See [docs/research/human-data.md](docs/research/human-data.md).

### Added
- **Dig/Sequence**: STOP/ABORT for a block with no open dig (velocity "dig" bypasses, NoWeb
  START+ABORT+STOP, instant re-break on a stale server `destroyPos`, speed-mine ABORT tricks). No
  threshold.
- **BadPackets/UseWhileUsing**: USE_ITEM while the previous use still runs (NoSlow "re-use" and
  "offhand interact" modes).
- **BadPackets/SlotBurst**: 3+ held-slot changes in one proven tick (slot-switch NoSlow,
  silent swaps).
- **BadPackets/FallFlying**: START_FALL_FLYING without a possible elytra, in consecutive ticks, or
  right after reporting onGround.
- **Inventory/Instant**: a click with movement input the tick before, closed before the next tick
  ("close-swap" InventoryMove).
- **Timer/Balance**: tick banking (TickBase / TimerRange / timer shift), using stream-order tick
  counts against answer arrival times, median-smoothed. A vanilla frame stall (a batch of answers,
  then its catch-up ticks in the very next interval) is credited up to 10 ticks; a burst anywhere
  else is not.
- Engine: **exact vanilla entity push** (`Entity.push`, both aiSteps, both interpolation bounds of
  this and the previous tick plus the closest point between them), searched like a velocity
  hypothesis.
- Engine: **packets without a position are verified** (the stillest legal tick must stay within
  vanilla's 2e-4), so status-packet NoFall landings are Simulation/Offset `no-position`.
- Aim/Smooth: second verdict on the response within 50 ms (lag 0 + lag 1, with a real lag-0
  component), for assists whose same-tick response latency smears into the next tick. Both
  verdicts now need a positive 200 ms response, and the lag-0 verdict a response that persists
  into lag 1 (an assist re-aims every tick). Legit bots produced a coupling artifact (in water)
  and a one-tick misalignment (falling) without them.
- BadPackets/Entity alerts on two proofs within ~12 s (alert-vl 1.75; 2.0 could not be reached
  after any decay).
- Harness: 14 profiles, 12 techniques plus 2 legit counterparts. `collidespeed`, `velocity_dig`,
  `noslow_reuse`, `noslow_switch`, `nofall_status`, `noweb_dig`, `rebreak`, `elytra_spam`,
  `tickbase`, `invmove_swap`, `criticals_packet`, `clicker_lognormal` (research only, not gated);
  `legit_crowd` (fights body to body with vanilla pushing) and `legit_fall` (plain 8-block drops).
  Every bot now applies vanilla entity pushing.
- `HumanReplayTest` and `test-harness/human-data/` scripts to reproduce the real-player replay.
- 11 unit tests for the new techniques (97 in total, including the replay, which is skipped
  without data).

### Changed
- Removed the 0.1 b/t tolerance near other players. A push explains only movement away from the
  pusher, and the leftover tolerance is 0.01 (`simulation.push-tolerance`).
- A re-sent USE_ITEM no longer restarts the item-use clock, and slot changes only end main-hand
  uses (as in vanilla), so NoSlow/ItemUse sees both bypass modes.
- START_FALL_FLYING only grants glide physics when the client could know of a usable elytra
  (server truth relayed each tick).
- A STOP_DESTROY_BLOCK from an impossible dig sequence no longer counts as the client predicting air.
- FastPlace/FastUse runs survive up to 3 single empty ticks (`max-gaps`) and alert on the first
  qualifying run: 40 ticks of exactly one interaction each can't come from held keys (4-tick
  repeat) or human clicking.
- The main thread also relays the active item's remaining use time and hand, and whether the chest
  slot holds a usable elytra.

### Fixed
- Backtrack/Stale counted every attack of a catch-up burst (several ticks of attacks arriving
  together after a stall); attacks within 100 ms now count once.
- BadPackets/DuplicateRotation flagged the first rotation packet of a session (found by the
  real-player replay).
- The fastplace bot's detection could exceed 30 s when its crosshair missed a block for a tick.

## [0.2.0] - 2026-11-27: transaction-ordered invariants, more physics

Validated: 81/81 cheat sessions caught on seeds 1337 and 9001 (79/81 within 30 s on 9001), 0/147
legit sessions flagged.

### Added
- 16 checks, 63 in total:
  - BadPackets/Entity: crystal-aura ID prediction, proven from ping order with no threshold;
  - Disabler/Transaction: keepalives answered while pings are held;
  - SprintReset/Order, AutoBlock/Release and /Shield, Place/Multi: same-tick packet order;
  - FastBreak/Ticks: mining swings against the server's own break speed;
  - FastPlace, FastUse, NoWeb, BoatFly, ChestStealer (reaction time, same-frame bursts),
    Inventory/Unseen, AutoFish, BadPackets/Flood.
- Engine:
  - cobwebs, berry bushes and honey are simulated instead of skipped;
  - the exact fluid boundary, so Jesus is caught;
  - forced crouching under low ceilings;
  - elytra gliding with rocket boosts;
  - block-prediction acknowledgements;
  - several knockback packets in one frame.
- Harness: 38 profiles, with build/mine/crystal/shield/loot/elytra tasks.

### Fixed
- Mining swings were counted as clicks (AutoClicker vs miners).
- Knockback in cobwebs looked like reduced knockback.
- Placements, uses and attacks on idle ticks were judged with a later rotation.
- Two knockback packets in one frame were not both applied.
- The harness built arenas before any bot was nearby, so only the first arena had obstacles.
  Earlier results were mostly on flat ground.

## [0.1.0] - 2026-11-26: first public version

Validated: 45/45 cheat sessions caught on seeds 1337 and 9001 (one 47 s detection), 0/63 legit
sessions flagged.

### Added
- Renamed from Vigil to Augur.
- Movement prediction engine with exact vanilla 1.21.1 physics. Per-player client world replica,
  and a block table read from the server's registry.
- Transaction-based lag compensation, versioned client state, entity interpolation bounds.
- 47 checks across movement, combat and aim statistics, packets, world interaction and inventory.
- Mineflayer harness with 18 profiles under simulated latency, scored by detection rate, time to
  flag and false positives.

[0.3.0]: https://github.com/PromptClients/Augur/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/PromptClients/Augur/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/PromptClients/Augur/releases/tag/v0.1.0
