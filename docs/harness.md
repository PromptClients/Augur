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
  course (slabs, blocks, 2-high pillars), flat, a cobweb field, water pools, a shallow lake (0.5.0),
  an obsidian floor for crystals, and a stocked chest. Resistance V and saturation for everyone; totem arenas give the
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
- Since 0.5.0 the bots move through water and lava with **vanilla 1.21.1 fluid physics**:
  `bots/lib/vanilla-physics.js` is a fork of prismarine-physics (MIT) whose water and lava code
  follows the decompiled 1.21.1 client (contact test, flow and push, sinking while sneaking, swim-up
  rules, 0.8 / 0.9 drag, gravity / 16, the 0.3 jump out, the in-move water check). Prismarine's own
  water model is pre-1.13 and would have flagged every legit bot in water once Augur predicted
  fluids. Swimming (diving while sprinting) is not modelled: bot pools are one block deep. Since
  round 11 a bot keeps gliding after touch-down until the server's entity data ends the glide, as
  the vanilla client does (prismarine ended it on contact, which diverged from vanilla when the
  server never saw the landing).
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

77 profiles run in the default gate: 38 from rounds 1-2, 13 of the 14 added in round 3, 3 added
in round 5, 4 in round 6, 5 in round 7, 4 in round 8, 8 in round 9, 1 in round 10 (`instacart`) and
1 in round 11 (`noslow_lag`). `clicker_lognormal` and `jumpreset` only run on request
(`--profiles`): Augur does not separate them reliably. `legit_miner` and `xray` are *probe
sessions*: the randomized probes collect evidence over minutes, so they run on their own with a
longer duration (`--profiles legit,aimlock,aimassist_strong,movefix,legit_miner,xray --duration
240`). `AUGUR_NO_PROBES=1` runs any scenario with the probes off, for A/B comparisons.

| round-9 profile | technique (source) | expected detection |
|---|---|---|
| `legit_mace` | legit; dropped 7-10 blocks above the opponent every 5 s (mace smashes with Wind Burst), mace key a few ticks into the fall, manual attribute swaps on the ground (hotbar key in the click's tick 20% of clicks, back after 1 tick 13% of the time, else 2-6), wind-charge jumps with the camera turned down by hand | none |
| `mace_spoof` | Wurst MaceDMG / LiquidBounce MaceKill: four unchanged positions, +22.4 blocks, back, before every mace hit | Simulation/Offset, BadPackets/Position (Guard move refuses the hits) |
| `stunslam` | "0-tick" auto stun slam: axe hit, swap, mace hit in one tick | ActionOrder/Tick |
| `stunslam_post` | BetterMaceSwap: the axe hit in the tick, mace swap and hit from END_CLIENT_TICK, slot back 5 ticks later the same way | PacketOrder/Post, ActionOrder/Tick |
| `breachswap_silent` | mace in, hit, sword back, one tick | ActionOrder/Tick, AttributeSwap/RoundTrip |
| `pearlcatch` | pearl (a snowball: no teleport), swap, wind charge, swap back, one tick | ActionOrder/Tick, HotbarMacro/Interact |
| `windcharge_macro` | swap to the wind charge, use it with a silent pitch of 90, swap back, one tick | UseRotation/Mismatch, ActionOrder/Tick, HotbarMacro/Interact |
| `elytraswap` | swap to the elytra, right-click (equip swap), swap back near the target, one tick | ActionOrder/Tick, HotbarMacro/Interact |
| `instacart` *(0.10.0)* | cart PvP InstaCart: a rail on the ground in front, the cart key, a minecart on that rail, back to the weapon, one tick | ActionOrder/Tick, Place/Multi |
| `killaura_nearest` *(0.10.0, probe session)* | kill aura that targets the nearest player in reach (a decoy behind it included), rotation and attack on cooldown | Probe/Decoy (Aim/Sensitivity first) |

The mace loadout (`items: 'mace'`, see `bots/lib/mace.js`): sword, axe, a Wind Burst mace, wind
charges, snowballs, an elytra, an iron chestplate worn. Explosion packets keep their blocks for the
non-destroying types (wind charges, Wind Burst), as in vanilla; Mineflayer had cleared them.

Since 0.9.0 the scorecard also counts guard events: a legit session with a refused packet fails the
gate like one with an alert.

| round-8 profile | technique (source) | expected detection |
|---|---|---|
| `crystalaura_exact` | crystal aura without ID prediction, Meteor-style: rotates exactly at the obsidian face centre it places on (and sends that centre as the cursor) and at the crystal's feet when it breaks, on the first tick the crystal exists | AutoCrystal/Exact, Place/Exact, AutoCrystal/Timing |
| `crystalaura_norot` | the same aura with rotation off (Meteor `rotate false`), random cursors | Place/Rotation, Hitbox/Aim, AutoCrystal/Timing |
| `autototem_delay` | offhand watcher: refills whenever its own inventory shows no offhand totem, 3-6 ticks after a pop, with clicks while moving (Meteor AutoTotem with a delay) | Inventory/Move, Inventory/Rotate, Probe/Totem |
| `autodoublehand` | holds a hotbar totem on the tick a pop is processed, back to the sword a second later | AutoTotem/Reaction |
| `autototem_still` (probe session) | offhand watcher that only refills standing still, with a vanilla-looking inventory session (LiquidBounce Offhand "requires no movement") | Probe/Totem |
| `legit_totemswap` (probe session) | legit; swaps a totem into the offhand through the inventory screen at random times (the probe's null) | none |

Totem probe sessions: `AUGUR_TOTEM_PROBE_ALWAYS=1 python run_tests.py --profiles
autototem_still,autototem_delay,legit_totemswap,legit_inv,autototem,legit --duration 240`
(Probe/Totem on every eligible player; Probe/Aim stays on suspects). The bots apply the server's
slot updates for window -2 (the player's own inventory), which Mineflayer ignores and
minecraft-data mistypes as unsigned.

| round-7 profile | technique (source) | expected detection |
|---|---|---|
| `keepsprint_swap` | KeepSprint, with a slot switch away and back before every hit (LiquidBounce's KeepSprint disabler) | KeepSprint/Slowdown |
| `legit_tp` | legit, teleported in place every 6 s | none |
| `tpskip` | holds every teleport confirm for 3 s while moving and fighting (a public bypass report) | BadPackets/Teleport |
| `legit_webbreak` | legit, fights in the cobweb arena with a sword and breaks the webs it walks into | none |
| `noweb_break` | the same correctly timed web digs, but ignores the web from the first dig packet (a public bypass report) | NoWeb/Stuck |

`--batches 2` (0.7.0) plays each phase's profiles in two sequential groups, same 60 s and same
opponents, so half as many bots run next to the server: with all 63 profiles at once (126 bots) a
full run took about 75 minutes on the 16-thread test machine and bot-side desyncs crossed the alert
line in a few sessions; the 0.7.0 reference results are batched.

`AUGUR_RECORD=1` turns on Augur's recorder for every bot (full-precision `.augrec.gz` journals in
the server's `plugins/Augur/recordings`), for offline replays such as the quantization test in
[research/human-data.md](research/human-data.md).

| round-6 profile | technique | expected detection |
|---|---|---|
| `aimlock` | the camera follows the target as this client renders it, 90% of the error per tick, through the mouse pipeline | Aim/Smooth, Probe/Aim |
| `movefix` | silent aura: server rotations at the target with rotation noise, keys re-chosen every tick relative to them (movement correction) | Aim/Smooth, Probe/Aim (Input/MoveFix is experimental) |
| `tolerance_speed` | +0.0025 blocks per tick along the motion, below the engine threshold | Simulation/Drift |
| `tolerance_glide` | +0.0025 blocks per tick upwards while falling | Simulation/Drift |
| `legit_miner` (probe session) | strip-mines a 41 x 20 x 29 block of deepslate with twelve real diamond ores | none |
| `xray` (probe session) | tunnels to the diamond ores its world shows, decoys included | Probe/Ore |

| round-5 profile | technique | expected detection |
|---|---|---|
| `legit_lake` | legit, fights while wading through a shallow lake | none |
| `waterspeed` | 25% more horizontal movement, only while in water | Simulation/Offset |
| `velocity_lake` | 40% of the horizontal knockback, only while in water | Simulation/Offset, Velocity/Horizontal |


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

| 0.11.0 profile | technique | expected detection |
|---|---|---|
| `legit_meadow` | legit, fights in a meadow of short grass, ferns and flowers (plants with a render offset) | none |
| `speed_meadow` | 8% more horizontal movement among the plants (exempt up to 0.10.0) | Simulation/Offset |
| `fly_meadow` | hovers at the jump apex among the plants | Simulation/Offset, Fly/AirJump |
| `fakelag` (probe) | holds everything it sends for 300-600 ms while a player is 2-5 blocks away, 250 ms recoil, flush on attacks (a public client's documented Dynamic fake lag); keeps 6-10 blocks from its opponent | Probe/Lag |
| `legit_kite` (probe) | the same spacing without the cheat | none |

| 0.13.0 profile (slow evidence: run with the probes, `--duration 240`) | technique | expected detection |
|---|---|---|
| `legit_fitts` | takes every item of a scattered loot chest (11-17 items in 27 slots, a new layout every 2 s), nearest item next, each move as long as a real player's move of about the same length (VPT, `human-data/fitts-vpt.json`) | none |
| `stealer_tick` | a public client's "humanised" stealer: 1-2 ticks before the first click, then a random 2-4 ticks between clicks, random order | Inventory/Fitts (and ChestStealer/Reaction for the short start) |
| `stealer_ms` | a sleep-based stealer: 100 ms plus a random 0-100 ms between clicks, from its own timer, slot order | Inventory/Fitts |

| 0.14.0 profile | technique | expected detection |
|---|---|---|
| `legit_rocket` | glides with a firework rocket every 1.5-3 s (the bots' physics boosts as vanilla does: the previous tick's look, while the server's rocket entity exists) | none |
| `fireworkbox` | a public bypass report (2026-11-29): the rocket's boost cancelled, then 1.68 blocks/tick on both horizontal axes, or a dead stop in mid-air | Simulation/Offset |
| `assist_wander` (probe) | a low-gain mouse-level aim assist (Bezier, 25-40% of the error) that aims at the player in range closest to its crosshair among all it knows, no invisibility filter; keeps 6-9 blocks from its opponent | Probe/Ghost (slow: about a hundred rounds at its match rate) |
| `legit_distant` (probe) | the same spacing without the assist | none |

The earlier profiles are described in `bots/profiles.js`.

## Real-player replay

`test-harness/human-data/` downloads samples of recorded real players and turns them into per-tick
CSVs: OpenAI VPT (rotations, keys, placements, inventory use) for `HumanReplayTest`, and the
Minecraft Mouse Dynamics dataset (click timing) for `HumanClickReplayTest`. See
[research/human-data.md](research/human-data.md).

Real PvP with targets (0.7.0): `fetch_replaycenter.py` downloads selected replays from the Internet
Archive copy of ReplayMod's Replay Center, `mcpr_to_augrec.py` converts them into recorder
journals, and `ReplayCenterTest` (`-Daugur.replayCenter=<dir>`, optionally
`-Daugur.replayQuantize=true` to cut full-precision recordings to the replay grids) runs them
through the build.

The legit bots' clicker follows the recorded players since 0.4.0: 6–16% spread inside a burst and
a tempo that shifts by 3–9% between combos (0.3.0 used 16–24% with no shift).

## Real clients

`real_clients.py` runs real Minecraft clients (1.21.1, or 1.21.4 through ViaVersion since 0.15.0; Fabric, headless through HeadlessMC) against
the same server: duels, an obstacle course, a crowd teleported onto one spot, and replays of
recorded real players' inputs, with test teleports every 20 s. A small input-driver mod
(`client/driver`) presses keys and moves the mouse through the real mouse pipeline; it refuses
non-loopback servers and sends no packets of its own. `--third-party <spec.json>` loads official
open-source client releases (built by `client/build_thirdparty.py` from their release tags) for
detection tests; the specs used in 0.4.0 are in `thirdparty/`. Every client writes a packet trace,
`--sim-trace` makes Augur log its prediction for every movement packet, and
`analyze_real_clients.py` lines them up around each violation. Details and results:
[research/real-clients.md](research/real-clients.md).

```bash
python real_clients.py --accept-eula --scenario duel,wander,crowd,replay --duration 180
python real_clients.py --accept-eula --scenario swim,duel --duration 300 --record
python client/build_thirdparty.py
python real_clients.py --accept-eula --scenario "" --third-party thirdparty/wurst-combat.json
python real_clients.py --accept-eula --scenario "" --third-party thirdparty/meteor-movement.json
```

`--scenario swim` (0.5.0) puts four clients in a pool arena: still water three deep, a stream and a
waterfall of flowing water, waterlogged slabs, kelp, a ladder under water and a lava pool; one
wears Depth Strider III boots, one has Dolphin's Grace. The driver's `swim` mode sprints (swims),
sinks, rises and steers with the pitch. With `--sim-trace` the driver also logs vanilla's own
fluid state each tick (touching water, fluid heights, submerged, swimming, and every water cell of
the box with its height and flow) next to Augur's per-cell flows, so the two can be compared cell
by cell. `--record` turns on Augur's gameplay recorder ([recorder.md](recorder.md)) for every
client and copies the recordings to `results/real-clients/recordings`.

Mounts (0.7.0): `--animals` lets the server keep animals (the default `spawn-animals=false` makes
vanilla discard them every tick, summoned mounts included; natural spawning stays off), and the
driver's `ride` mode drives a mount with real keys (no sneaking, jumps held 2-14 ticks to charge a
horse's jump bar, stick boosts). `thirdparty/ride-legit.json` mounts vanilla clients on a horse, a
donkey, a camel, a pig and a boat in `ride` and `boat` arenas (a step row, slabs, a fence line, ice,
packed and blue ice, soul sand, slime, a pit; an ice field with a raised deck and a water channel);
`thirdparty/ride-cheats.json` runs Meteor's EntitySpeed and BoatFly and Wurst's BoatFly there.
`--vehicle-trace` logs every VEHICLE_MOVE the vehicle checks see.

Crystal PvP (0.8.0): `--scenario crystal` puts two legit clients on an obsidian floor with a
crystal loadout (crystals, obsidian, a sword, anchors and glowstone, totems in the hotbar, the
inventory and the offhand) and 80% resistance, so the lethal damage the runner deals every 15 s
pops a totem. The driver's `crystal` mode plays it the way a person does: the mouse onto a spot on
an obsidian block next to the opponent, right click, wait for the crystal, react 3-8 ticks, aim at
it, left click, with spare clicks at air; after a pop it opens the inventory screen 8-16 ticks
later, waits 3-6 ticks for the cursor and swaps a totem into the offhand, then closes.
`crystalPlaceWithAttack` and `crystalHoldSlot` make it place by punching the obsidian (with the
crystals or a sword in hand), which ClickCrystals' macros turn into placements. Third-party specs
with `"arena": "crystal"` get the same loadout and a legit crystal opponent:
`thirdparty/meteor-crystal.json`, `meteor-totem.json`, `thunderhack-crystal.json` and
`clickcrystals.json`.

Mace PvP (0.9.0): `--scenario mace` puts two legit clients on a flat arena with the mace loadout
(sword, axe, Wind Burst mace, wind charges, an elytra, an iron chestplate) and puts one 7-10 blocks
above the other every 6 s, in turn. The driver's `mace` mode fights like `fight`, presses the mace
key a few ticks into a fall and smashes, swaps back after landing, sometimes presses the mace key in
the tick of a click (back 1 tick later 13% of the time, else 2-6 ticks), and every 8-15 s does a
wind-charge jump (mouse down over several ticks, key 4, jump and right click, mouse back up).
Third-party specs with `"arena": "mace"` get the same loadout and a legit mace opponent:
`thirdparty/mace-clients.json` (Wurst MaceDMG, Meteor Criticals with its smash option).

`--netjail` (0.7.0) routes every client JVM's Java networking (`http(s).proxyHost`,
`socksProxyHost`) into a local jail (`client/netjail.py`) that logs and refuses each outbound
connection attempt, per client, to `results/real-clients/netjail.jsonl`. The game's own netty
connection to the localhost server is unaffected. It is a logging barrier, not a sandbox: code with
its own sockets would bypass it, which is why third-party clients are also source-audited.
`--jail` (0.10.0) replaces it: every client (the launcher and the game) runs inside its own
Windows AppContainer and job object, on a jail drive (`C:\AugurJail` mapped with `subst`, read-only
copies of the JDK, the launcher and the libraries, a fresh folder per client and run), with no
network capability; a relay inside the container (`client/jail/JailRelay.java`) carries the game's
connection over two named pipes only that container may open, and logs and refuses what the
client's Java proxy settings send it (`results/real-clients/<name>.jail-net.jsonl`). What it was
verified to block, and the problems found getting a real game to run inside, are in
[research/jail.md](research/jail.md). `client/sandbox/run_in_sandbox.py` runs the whole real-client
harness inside Windows Sandbox (a disposable Hyper-V VM, networking off, results in one mapped
folder), once an administrator has enabled that feature; cheat clients are only to be built and
run there.

Since round 11 the sandbox runs carry a malware monitor ([research/sandbox.md](research/sandbox.md)):
Sysmon, fake credentials with file-read auditing, the `netsink` agent (every host-name lookup and
connection target in the client JVMs, with the calling stack, answered with a fake internet on
127.0.0.2) and before/after snapshots. `analyze_sandbox.py` writes `results/sandbox-<run>/report.md`
with a verdict per client against the vanilla clients of the same run.

Third-party clients are kept on the host only as sealed vaults (0.13.0, `client/vault.py`): the jar
XORed with a SHAKE-256 keystream behind a JSON header, inert at rest (no launcher or mod loader can
load it, no antivirus signature matches it). `client/sandbox/fetch_in_sandbox.py` pins a release
asset from its GitHub metadata (size and SHA-256 digest), downloads it inside a Windows Sandbox VM
that has a network adapter and runs nothing it downloads, and files the sealed copy after checking it
again in memory; the test VM unseals vaults inside before the clients start. On the host,
`vault.py audit` and `jar_audit.py` read vaults in memory; writing a plain jar is refused outside the
VM. See [research/fitts-scale-and-vault.md](research/fitts-scale-and-vault.md).

```
python client/sandbox/fetch_in_sandbox.py --manifest thirdparty/fetch-r14.json --pin OWNER/REPO TAG ASSET client/thirdparty/jars/x.jar --license GPL-3.0
python client/sandbox/fetch_in_sandbox.py --manifest thirdparty/fetch-r14.json   # fetch and seal in a VM
python -I client/vault.py audit client/thirdparty/jars/x.jar.vault                # static audit, in memory
python client/sandbox/run_batch.py thirdparty/r14-stealers.json --scenario loot --duration 300
python client/sandbox/run_in_sandbox.py --selftest     # the monitor against a stealer-like canary
python client/sandbox/run_in_sandbox.py -- --scenario none --duration 240 --third-party thirdparty/x.json
python client/sandbox/run_batch.py thirdparty/a.json thirdparty/b.json --duration 240
python -I client/jar_audit.py some.jar                 # static stealer/loader indicators
python -I client/lure_triage.py owner/repo             # "free client" repositories, metadata only
```

Round 11 specs: `closet-meteor.json`, `closet-meteor2.json`, `closet-aim.json`, `closet-timer.json`
(closet and medium settings of Meteor and Wurst modules), `glazed-pvp.json`, `glazed-cpvp.json`,
`rejects-combat.json`, `rejects-move.json`, `aoba-trouser-plus.json`, `aoba-trouser-plus-move.json`
(new clients) and `legit-mods.json` (Sodium, Lithium, Krypton, Inventory Profiles Next, Mouse
Tweaks, Item Scroller, Tweakeroo and others: every client legit).

Riptide and crawling (0.10.0): `--scenario riptide` turns rain on and gives three clients a riptide
trident (levels III, I, III) in a field with a pool three deep, a wall and a roofed corner; the
driver's `riptide` mode wanders, turns to a random look (mostly back toward the arena centre),
holds use for 11-20 ticks and lets go, sometimes chaining a second boost in the air.
`--scenario crawl` teleports two clients into a field with a ceiling one block above the floor
(openings to stand up in, a 1.5-high strip, slabs) every 20 s and lets them wander.

Environments (0.11.0): `--scenario env` puts four clients (two in leather boots, one of them
swimming) in an arena with plants everywhere (short grass, ferns, flowers, tall grass), a bamboo
grove, pointed dripstone, a scaffolding tower with a bridge hanging over air, a down (magma) and an
up (soul sand) bubble-column shaft in glass and a powder snow pit two deep, and teleports them into
one feature after another (`--teleport-every 7`). `thirdparty/env-cheats.json` runs Meteor's
Jesus (powder snow walk), Collisions (solid powder snow), FastClimb, Spider and Speed in the same
arena (Windows Sandbox only).

Solid things (0.12.0): `--scenario solid` puts four wandering clients in an arena with trapdoor
ladders (ladders facing north on a wall with open trapdoors facing north above them, and the same
with a trapdoor facing east, which is not climbable), a one-high step and a two-high wall of closed
shulker boxes, two parked boats and a chest boat (the clients push them about) and a shulker with
no AI, and teleports them onto the ladders, the boats, the shulker step or beside the shulker.
`--scenario ely` gives two clients an elytra and the driver's `elybounce` mode: forward and sprint
held, a jump on every landing, a fresh jump press in the air to open the elytra, the camera down
while rising and level before landing (the inputs behind a public "Ely Bounce" report; legal).
The driver's `eatwalk` mode wanders with golden apples in the first hotbar slot and holds use for
35-45 ticks at a time (for NoSlow modules). Chat commands may quote names with spaces (BlackOut's
modules): the runner passes `"` to the client as `%22`, which the driver decodes.

Mobs (0.14.0): `--scenario mobs` builds a fenced pen with 14 wandering animals (cows, sheep, pigs,
chickens, goats, llamas, mooshrooms; two-wide openings), a hall of nine villagers 0.7 blocks apart with
no AI, and standing mobs of other sizes (a size-2 slime, an iron golem, a horse, a baby zombie, a
husk), plus a parrot and an armor stand, which never push; four wandering clients are teleported into
the pen, onto the villager hall and beside the others. Specs `r15-ghost-a.json`, `r15-ghost-b.json`,
`r15-ghost-c.json` run auras and aim assists alone (`"opponent": false`, driver `wander`), so
Probe/Ghost's invisible players are the only targets in range.

Newer clients (0.15.0): `--mc-version 1.21.4` launches 1.21.4 clients instead of 1.21.1 and puts
ViaVersion 5.12.3 (official release, pinned by its SHA-256 digest; `run_tests.ensure_viaversion`)
in the server's plugins, so they join the 1.21.1 server through it as on a real server; every
scenario works the same. The driver builds for that version with `gradlew build -Pmc=1.21.4`
(`real_clients.py` does it; output in `client/driver/build-mc1214/`): one source tree, plus a
`Compat` class per version under `src/mc<version>/java` for the calls whose names changed. Chat
commands may contain non-ASCII text (module names in Chinese, round 16): the runner passes each such
character as `%uXXXX`, which the driver decodes. Specs `r16-tianyi-a.json`, `r16-tianyi-b.json` and
`r16-capy-ps.json` run meteor_tianyi, CapyAddon and PathSeeker (round 16 store additions,
`thirdparty/fetch-r16.json`).

Looting and scale (0.13.0): `--scenario loot` gives two clients a chest each with 11-17 items
scattered over its 27 slots (a new layout every 2 s, their inventories emptied); the driver's `loot`
mode walks up, looks at the lid, opens the chest and shift-clicks every item, nearest next, each move
taking the time of a real player's move of about the same length (`augur.driver.fitts` points at
`human-data/fitts-vpt.json`, written by `human-data/fitts_vpt.py`). With `"driver": {"lootHands":
"false"}` (a stealer mod loaded) it only opens and closes. `--scenario scale` sets five wandering
clients' `scale` attribute (0.5 and 0.75 on the obstacle course; 1.5 and 2.0 among the trapdoor
ladders, shulker boxes and boats; one whose scale the server changes every 6 s). Specs:
`r14-stealers.json` (Meteor, Wurst and ThunderHack stealers), `r14-leaveshack.json`,
`r14-wavexin.json`, `r14-legit-hcscr.json`.

The driver's `fight` target (0.10.0) is the nearest player it has *seen*: a player becomes a target
after six ticks inside a 70-degree cone of the camera, as a person notices someone, and with no
target the driver looks around. Since 0.14.0 it ignores players the game does not draw
(`isInvisibleTo`): Probe/Ghost's invisible players stand inside that cone, and a person could not
notice them. Before, it switched at once to any nearer player, which is what a
kill aura does and what Probe/Decoy tests.

Clients start every run with their modules off (Wurst's `enabled-hacks.json` and Meteor's settings
are removed first), so a chat toggle switches a module on.

The driver also carries a compatibility shim for Meteor Client only: Meteor's font scan reads
font names through STB, which the headless launcher stubs out, so it is skipped and Meteor falls
back to vanilla text. No module or setting that affects play is touched.

Keep runs to about eight clients on a 16-thread machine; twelve clients and the server overloaded
it in testing. Memory is the other limit: each client takes about 1.8 GB. In round 5, with about
10 GB already used by other programs, eight clients made the server fall up to 11 s behind,
and three legit clients got Timer/Balance alerts at 1–2.5 s round trips. Six clients ran clean.
