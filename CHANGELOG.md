# Changelog

All notable changes to Augur. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).
Each release lists the harness results it was validated with. The full scorecards are in
[docs/results.md](docs/results.md), and the story of each round is in [docs/devlog.md](docs/devlog.md).

## [0.15.0] - 2026-12-02: 1.21.2-1.21.4 clients through ViaVersion; new addons tested

Validated: seed 1337: 189/189 cheat sessions caught (186 within 30 s, mean 6.9 s), 0/303 legit
sessions alerted, 0/303 with a refused packet; seed 9001: 189/189 (186 within 30 s, mean 6.8 s), 0/303,
0/303 refused (the slower three on each seed are the known `aimassist`, 37-46 s). Slow-evidence group
(360 s, two runs): stealers 12/12 (69-306 s), `killaura_nearest` 6/6 (Probe/Ghost 94-194 s),
`assist_wander` 0/6 (as in 0.14.0), and one legit session alerted per run, both bot artifacts in code
this round did not touch (a bot hit along a grazing ray at 3.30 blocks; a looting bot's duplicate
rotation packets on a seed the group had not used before). Real 1.21.4 clients through ViaVersion in
every real-client arena: 0/33 alerted (5/33 with the 0.14.0 engine); 1.21.1 clients re-run the same
way: 0/29. New addons in Windows Sandbox: seven modules caught in 0.7-44 s. 224 unit tests. See
docs/results.md and docs/research/newer-clients.md.

### Added
- **1.21.2-1.21.4 clients are simulated with their own rules.** Real servers on 1.21.1 run
  ViaVersion, and up to 0.14.0 every newer client was judged with 1.21.1 movement physics. Real
  vanilla 1.21.4 clients through ViaVersion 5.12.3 were run in every real-client arena for the
  first time: with the 0.14.0 engine all four clients in the environment arena (bubble columns,
  powder snow, slime, honey, scaffolding, plants) were alerted, 528 Simulation violations, and
  SprintReset/Order alerted on a riptide client. From the decompiled 1.21.4 client, for clients
  PacketEvents reports at 1.21.2 or newer: a jump keeps a larger upward speed (`max(jump, vy)`);
  tiny unobstructed moves are applied; the client keeps no fall distance for itself (powder snow has
  no falling shape, sneak edges test with 0, no water check at the moved position); block effects
  run at the end of the tick after friction and gravity (slime slowdown from the speed after
  gravity, bubble columns undamped, honey unchanged), from the end box shrunk by 1e-5 or, for a
  block or more per tick, the swept path; and the shift key is sent before the sprint state.
  With them, 0 of 33 real 1.21.4 clients alerted in the same arenas and the traced ticks over the
  threshold fell from 590 of 170,152 to 34 of 169,919 (12 of them Ely Bounce ticks the fixes below
  removed), the 1.21.1 rate (29 of 153,746; the 1.21.1
  clients were re-run as a regression check, 0 of 29 alerted). Clients from 1.21.5 on are not modelled
  yet (see limitations).
- Harness: `real_clients.py --mc-version 1.21.4` (ViaVersion on the server, pinned by digest); the
  input driver builds per game version (`-Pmc=1.21.4`, a small `Compat` class per version); chat
  commands carry non-ASCII text (module names in Chinese) as `%uXXXX` escapes; recording replays use
  the recorded protocol.
- Client store: PathSeeker 1.0.8, CapyAddon 1.0.7 and meteor_tianyi 0.1.0 (official releases, pinned,
  fetched and sealed in the networked sandbox, audited; specs r16-*.json). In Windows Sandbox: tianyi KillAura+ (Reach/A 21 s), its primed crit
  spoof (Timer/Drift 44 s), Criticals+++ (1.1 s), hover (1.8 s), elytra durability trick
  (BadPackets/FallFlying 0.7 s) and mace weapon swap (PacketOrder/Post 1.7 s), and CapyAddon's
  HitboxDesync (Simulation/Offset 2.0 s) caught; CapyAddon's AutoBurrow never acts (its tick handler
  has no event annotation) and PathSeeker crashes without Baritone's API build. The monitor found
  only Meteor's own lookup in every addon client, and Baritone's elytra pathfinding DLL.

### Fixed
- **Walking in the fall-flying pose a glide leaves behind** is slowed as vanilla does it (the pose
  counts as crawling to `isInSwimmingPose` until it updates at the tick end; 0.3x input). Found on
  real 1.21.4 Ely Bounce clients, true for 1.21.1 too.
- **A flags echo crossing an elytra start.** The server's echo of the player's own flags (glide off),
  sent before START_FALL_FLYING arrived and processed by the client after it set its glide flag,
  clears the flag for a tick; it is now a pending clear (glide or walk until it resolves).
- Sandbox runner, analyser and batch summary no longer crash on non-ASCII client output (the
  monitor report was skipped for two runs); module-on times read from logs that cross midnight.
- SprintReset/Order expects shift before sprint from 1.21.2+ clients (they send it from
  `LocalPlayer.tick`), and flags the reverse.

## [0.14.0] - 2026-12-01: Probe/Ghost; mob pushes simulated; rocket boosts in the harness

Validated: seed 1337: 189/189 cheat sessions caught (186 within 30 s, mean 6.7 s), 0/303 legit
sessions alerted, 0/303 with a refused packet; seed 9001: 188/189 (186 within 30 s, mean 6.7 s; the
known slow `aimassist` missed its 60 s once), 1/303 legit (an opponent bot standing on ground only its
own world had, the world-desync class of 0.3.0 and 0.5.0), 0/303 refused. Slow-evidence group (360 s):
stealers 6/6, `killaura_nearest` caught by Probe/Ghost at every latency (79-153 s), 0/36 legit.
Probe/Ghost's null: 1,608 legit bot rounds (mean -0.0045) and 659 real-client rounds (+0.017).
Real clients in Windows Sandbox: Meteor KillAura, LeavesHack Aura, BlackOut Kill Aura+, Wurst Killaura
at FOV 120, Wurst AimAssist with its invisibility filter off and Meteor Rejects AimAssist caught by
Probe/Ghost at 121-198 s; Wurst AimAssist with defaults, ThunderHack Aura and AimBot not. Mobs: four
real clients in an animal pen and villager hall, 4/4 flagged by the 0.13.0 engine, 0/4 by 0.14.0.
217 unit tests. See docs/results.md and docs/research/ghost-and-mobs.md.

### Added
- **Probe/Ghost** (87th check): aim assists and auras that pick targets from every player the client
  knows, in front of the player and at any speed. Every 3-6 s this client alone is shown an
  *invisible* player (an unlisted tab entry, sent in one bundle with the invisibility flag) 35-55
  degrees left or right of where it looks, 2.2-3.2 blocks away, the side chosen by a coin after both
  spots passed the same tests. Vanilla 1.21.1 draws nothing of an invisible player that wears and
  holds nothing (no model, name tag, shadow, cape or debug hitbox), so a human's camera path cannot
  depend on the coin however long the round lasts: unlike Probe/Decoy there is no reaction-time
  bound. The round ends when the view enters either spot's zone (its box plus 8 degrees; a human never
  meets the ghost by chance), on an attack on the ghost (cancelled), when the player comes within 1.4
  blocks of either spot, or 16 movement packets after the client provably processed the ghost (then
  the net turn counts). A betting martingale on coin times response alerts at 10^6. Runs for every
  player by default (`mode: always`): nothing is visible. Most open-source auras and assists target
  invisible players by default (Meteor KillAura, Meteor Rejects AimAssist, ThunderHack Aura and AimBot,
  LeavesHack, BlackOut, WaveXinAddon, LiquidBounce, Wurst's Killaura); Wurst's AimAssist does not.
- Harness: profiles `assist_wander` (a low-gain aim assist that picks the player closest to its
  crosshair, keeping 6-9 blocks from its opponent) and `legit_distant` in the probe group;
  `legit_rocket` and `fireworkbox` (a public bypass report of 2026-11-29: rocket boost cancelled,
  1.68 blocks/tick on both horizontal axes or a dead stop) in the gate; real-client scenario `mobs`
  (an animal pen, a villager hall, standing mobs of other sizes); specs r15-ghost-a/b/c.json.

### Changed
- **Mob pushes are simulated.** On the client every living mob's `aiStep` pushes the players its box
  overlaps with the same `Entity.push` as a player; up to 0.13.0 the engine modelled only players, so
  a player among villagers or in an animal pen was pushed by something the engine did not have (the
  harness never had mobs). Bats, armor stands, parrots, vexes and the ender dragon never push (checked
  in the server's bytecode); every other living type is a pusher with its registry box and scale
  (adult size for babies, the largest natural size for slimes). A mob pushes once per tick, from its
  own tick, with this tick's or last tick's interpolated position: those are its candidates, and its
  share of a crowd's sum. The living types are read from the server's entity classes at load;
  `simulation.mob-pushes: false` restores the players-only engine. Four real vanilla clients in a new
  arena with an animal pen and a villager hall: with the 0.13.0 engine all four were flagged (92-163
  Simulation/Offset alerts each, 548 of 19,827 ticks over the threshold); with 0.14.0 none (2 of
  19,760 over the threshold, worst 0.016).
- Probe/Decoy and Probe/Ghost never run at the same time.

### Fixed
- The real-client driver's fight mode noticed every player inside a 70-degree cone, including
  invisible ones; it now ignores players the game does not draw (a person cannot see them, and
  Probe/Ghost relies on that).
- Harness bots' rocket boosts: Mineflayer boosted with the current look for a duration of its own
  guessing; the bots' physics fork now boosts as vanilla does (the previous tick's look, while the
  server's rocket entity exists on the client), so rocket gliding can be tested at all.

## [0.13.0] - 2026-12-01: Inventory/Fitts; the player's own scale simulated; anchor and bed optimizers; sealed client store

Validated: seed 1337: 186/186 cheat sessions caught (183 within 30 s, mean 6.7 s), 0/294 legit
sessions alerted, 0/294 with a refused packet (a first run had 185/186 and one legit alert: the bots'
Aim/Smooth margin of round 11); seed 9001: 186/186 (182 within 30 s, mean 6.9 s), 0/294, 0/294.
Inventory/Fitts (240 s sessions): humanised stealer bots caught in every phase at 83-146 s, the
real-timing looter and the other inventory bots clean (0/24); real clients in Windows Sandbox: four
stealers caught (Meteor's humanised setting only by Inventory/Fitts, 209 s), two real-timing looters
clean (717 clicks). Scaled real clients (0.5x-2x and one resized every 6 s): 19,208 traced ticks, one
over the threshold, no alert. LeavesHack 1.11.0 (Aura, AutoCrystal, AutoAnchor, FireworkElytraFly,
scaffold+, AutoArmorPlus, Nuker+) and WaveXinAddon 1.8.0 (Better Elytra Fly) caught in Windows
Sandbox; HCsCR clean in crystal PvP. 210 unit tests. See docs/results.md and
docs/research/fitts-scale-and-vault.md.

### Added
- **Inventory/Fitts** (86th check): clicks whose pace ignores how far apart the slots are. A hand
  needs longer to reach a slot further away (Fitts's law: over 10,750 real players' inventory moves in
  OpenAI's VPT recordings, 150 ms per bit of difficulty; an adjacent slot a median 400 ms, one across
  the screen 750 ms). "Humanised" stealers, cleaners and auto-armour wait a fixed or random delay
  whatever the distance. Each click is placed on its screen (player inventory, chests, shulker boxes,
  crafting table, furnaces, hopper, dispenser, brewing stand; menu type ids checked against the
  server's registry at load); for consecutive moves of different difficulty,
  y = sign(dID) dT / (150 ms x |dID|) is near 1 for a hand and 0 for a distance-blind delay, and an
  anytime-valid betting martingale tests mean y < 0.15 (every real player with 50 or more moves: 0.21
  or more), alerting at 10^4. Slow evidence: about a dozen loot chests. Same-frame bursts (a double
  click, a drag, clicks a network stall delivered together) are not moves and break the chain.
- **Sealed client store** (harness): third-party client jars live on the host only as
  `<name>.jar.vault` (`client/vault.py`: XOR with a SHAKE-256 keystream behind a JSON header; inert at
  rest, decrypted in memory for static audits, unsealed only inside Windows Sandbox).
  `client/sandbox/fetch_in_sandbox.py` pins release assets by their GitHub digest, downloads them in a
  networked Windows Sandbox VM that runs nothing it downloads, and files the sealed copies; the test
  VM unseals before the clients start. Defender inside the VM is told to leave the clients alone and
  asked for a verdict with remediation disabled (on this machine it does not run inside Windows
  Sandbox at all). The 30 plain client jars from earlier rounds were sealed.
- Harness: bot arena `loot` (scattered loot chests, a new layout every 2 s) with profiles
  `legit_fitts` (each move as long as a real player's move of the same length), `stealer_tick` and
  `stealer_ms` (slow-evidence group, run with the probes); real-client scenarios `loot` (driver mode
  `loot`: real players' move times, or open-and-close for stealer mods) and `scale` (0.5x to 2x, and a
  scale the server keeps changing); `human-data/fitts_vpt.py`; specs `r14-stealers.json`,
  `r14-leaveshack.json`, `r14-wavexin.json`, `r14-legit-hcscr.json`; `run_batch.py --scenario`.

### Changed
- **The player's own scale is simulated.** Up to 0.12.0 every tick of a player whose `scale`
  attribute was not 1 was exempt, so on servers that resize players a movement cheat was unchecked for
  as long as the scale held. The simulator now scales the box width, height and eye height of every
  pose as `LivingEntity.getDimensions` does (float arithmetic), for collision, fluids, poses, the
  supporting block, the sneak edge, honey and player pushes; only the ticks of a change in flight and
  the first tick after it are exempt (vanilla's `LivingEntity.tick` resizes the box in
  `refreshDirtyAttributes`, after that tick's move: a real client shrunk from 1.6x to 0.6x hit a wall
  with its old box). Reach, the reach guard, attack geometry, placement and dig geometry and the aim
  checks use the scaled eye height (Reach and its guard skip the ticks of a change and the one after
  it: attacks are picked before the client resizes); other entities keep the larger box one tick
  longer too.
- **Anchor and bed optimizers.** HCsCR and, by its own account, other optimizers drop the player's
  collision with a charged respawn anchor or a bed it detonates on the click, before the server's
  explosion arrives. Such a click (where the block explodes: the dimension type's
  `respawn_anchor_works` / `bed_works`) now makes the block possibly air for that client until the
  server has answered the click; the block table records anchor charges and beds' connected halves
  (two more columns in `block-table.tsv`; older dumps still load).

### Fixed
- **Inventory/ClickSpeed on idle clients.** It counted clicks on consecutive client ticks, which Augur
  counts by movement packets; a 1.21.1 client standing still with a screen open sends one only every 20
  ticks, so a hand clicking about once a second could land every click just after a new tick (found by
  the real-timing legit looter). Consecutive clicks must now also be at most 80 ms apart.
- **Velocity in a cobweb that is being broken.** Vanilla applies a cobweb's (or berry bush's, or
  powder snow's) slowdown to the move after the tick that registered it, so a web broken just as
  knockback arrives still slows that move although Augur's world no longer has the web. Velocity now
  leaves the tick after a stuck tick to the engine too. This is the likely cause of the occasional
  legit alert in the bots' cobweb arena (0.8.0, round 13, and this round's first seed-1337 run).

## [0.12.0] - 2026-12-01: trapdoor ladders, shulker boxes and boats simulated; BadPackets/Steer; scaled opponents

Validated: seed 1337: 186/186 cheat sessions caught (182 within 30 s, mean 6.8 s), 0/294 legit
sessions alerted, 0/294 with a refused packet (a first run had 185/186 and one legit alert: the bots'
cobweb Velocity class of 0.8.0); seed 9001, two runs: 186/186 (181 within 30 s, mean 7.3 and 7.5 s),
0/294, 0/294.
Real vanilla clients on trapdoor ladders, shulker boxes, parked boats and beside a shulker: 23,916
movement packets, no alert; Ely Bounce (chained sprint jumps and glides) 7,544, no alert after the
elytra fix below. BlackOut in Windows Sandbox: 12 modules caught (Kill Aura+, Auto Crystal+,
Offhand+, Speed+, Flight+, Step+, Packet Fly, Jesus+, Strict No Slow, Ping Spoof, Anti Aim, Tick
Shift), Sprint+ Rage has no effect on 1.21.1; Marlow's Crystal Optimizer clean in crystal PvP. 196
unit tests. See docs/results.md and docs/research/solid-things-and-blackout.md.

### Added
- **BadPackets/Steer** (85th check): a steering input (PLAYER_INPUT while riding) that is not a finite
  number within ±0.98 is flagged and refused. The vanilla client's inputs are worth at most 1.0 and are
  damped by 0.98 before the packet is built; a public horse-fly addon sends NaN, which slips past range
  checks written as `abs(v) > limit`.
- Harness: `--scenario solid` for real clients (trapdoor ladders, one with a mismatched trapdoor, a
  step and a wall of closed shulker boxes, parked boats and a chest boat the clients push about, a
  shulker with no AI); `--scenario ely` (the driver's `elybounce` mode: the legal input chain behind a
  public "Ely Bounce" report); driver mode `eatwalk` (walks while eating, for NoSlow modules); chat
  commands may quote module names (`"` travels as `%22`). Specs `thirdparty/blackout-*.json` (the
  BlackOut addon, Windows Sandbox only) and `thirdparty/legit-crystal-optimizer.json` (Marlow's Crystal
  Optimizer, a false-positive test).

### Changed
- **Trapdoor ladders are simulated.** An open trapdoor above a ladder facing the same way is
  climbable (`LivingEntity.onClimbable`); the block table records ladders' and open trapdoors'
  facings. Up to 0.11.0 every tick with a trapdoor and any climbable block near the player was exempt,
  so a fly or FastClimb module beside any trapdoor and ladder was unchecked.
- **Shulker boxes are full cubes while closed.** They were "dynamic" (every tick within about 0.7
  blocks of one exempt). Augur now records the block events each client was sent and leaves out only
  the ticks near a box whose lid the client may be moving: from the open event until ten client ticks
  (twelve with margin) after the client processed the close.
- **Boats and shulkers are solid.** Entities a player collides with (`canBeCollidedWith`: boats,
  chest boats, shulkers) join the collision boxes once the client's interpolation has finished (both
  of Augur's interpolation bounds converged on the newest position for twelve ticks; a shulker's peek
  at zero for 22). A boat beside the player pushes it as `BoatEntity.tick` does (one of the engine's
  push candidates). A moving boat or a peeking shulker within reach of the tick's move is left out.
  Up to 0.11.0 they were not modelled, so a player standing on a parked boat could not be explained.
- **Other entities' hitboxes follow their `scale` attribute** (the larger of the old and new scale
  while a change is in flight), for Reach, Hitbox, WallHit and the reach guard.
- The block table dump (`block-table.tsv`) has three more columns (ladder, open trapdoor and shulker
  box facings); older dumps still load.

### Fixed
- Hits on a player scaled up by the server (`generic.scale`) could read as Reach/A and be refused by
  the reach guard: the hitbox was always the unscaled 0.6 by 1.8.
- A player standing on or walking into a parked boat could not be explained by the engine.
- An elytra the server put into the chest slot (a command, a kit) counted as usable only after the
  main thread's next inventory snapshot and a round trip: real clients that glided at once drew a
  BadPackets/FallFlying violation and walking physics for that glide. A SET_SLOT or WINDOW_ITEMS with
  an elytra in the chest slot now makes it usable at once.

## [0.11.0] - 2026-11-30: no more exempt plants, scaffolding, powder snow or bubble columns; Probe/Lag

Validated: seed 1337: 186/186 cheat sessions caught (182 within 30 s, mean 7.0 s), 0/294 legit
sessions alerted, 0/294 with a refused packet; seed 9001: 186/186 (183 within 30 s, mean 6.8 s), 0/294,
0/294 (the slow sessions are the aim-assist bots, as in every round, and one fastbreak at 30.5 s).
Real vanilla clients teleported through plants, bamboo, dripstone, scaffolding, bubble columns and
powder snow: 23,057 movement packets, none over the threshold; in shallow water and on staircases
14,026, no alert. Meteor in Windows Sandbox: Jesus on powder snow, Collisions, Spider and Speed
caught in that arena. Ten hours of real survival play in natural terrain replayed through the
engine (92.4% of ticks exact) and the rotation checks (no alert). See docs/results.md and
docs/research/exemptions-and-lag.md.

### Added

- **Probe/Lag**: fake lag that holds everything the client sends while an enemy is near (a common
  client's "Dynamic" mode: 2-5 blocks, 300-600 ms). Every other player round of Probe/Decoy (every
  round for a "lag suspect", whose ping answer came 250 ms or more late with a player within 6
  blocks) is a lag round, run only while no real player is within 6.5 blocks: a second coin, drawn
  after all four candidate spots passed the spot test, puts the decoy near (3.0-3.8 blocks) or far
  (7-8.5 blocks), and it stays until the client answered ten per-tick pings. The response is the
  slowest answer's excess round trip over the player's median, from 80 ms; a network cannot know
  where an unseen entity stands, so an anytime-valid martingale on near minus far has an exact
  false-positive bound (alpha 1e-6). About 26 near rounds against a 300-600 ms hold.
- Harness: `--scenario env` for real clients (plants, bamboo, dripstone, scaffolding with a hanging
  bridge, up and down bubble shafts, a powder snow pit; two clients in leather boots; teleports
  rotate through the features); bot profiles `legit_meadow`, `speed_meadow`, `fly_meadow` (in the
  gate), `fakelag` and `legit_kite`; `thirdparty/env-cheats.json` (Meteor Jesus on powder snow,
  Collisions, FastClimb, Spider and Speed in the env arena, Windows Sandbox only).

### Changed

- **Plants and other blocks with a random render offset are no longer exempt.** Short grass, ferns,
  flowers, tall grass, bamboo, pointed dripstone and the rest were "dynamic" up to 0.10.0, and the
  engine skipped every tick within about 0.7 blocks of one: a speed module in a meadow took 32.5 s
  to flag (it was caught only when it left the plants) instead of 1.0 s. The offset is now computed
  as vanilla does (checked against the server's shapes when the plugin loads), for collision and
  for the interaction shapes the ray traces use (short grass keeps its outline in place, flowers move
  theirs).
- **Scaffolding, powder snow and bubble columns are simulated** instead of exempt: the collision
  shape the player's own context gives (scaffolding: feet height and the shift key; powder snow: fall
  distance and leather boots), powder snow's slowdown, its climb in leather boots and the freezing
  slowdown, and bubble columns' pushes, cell by cell.
- The engine keeps up to six alternative end states per box height (was two in all) when several
  inputs explain a tick with different velocities, near-exact fits only, within a hypothesis budget;
  also in the grace ticks after a teleport.
- Held jump during the jump delay (on the ground) is an invisible climb alternative, as in the air.
- A stuck multiplier (powder snow, cobweb, berry bush) carries over a teleport into the next move.
- A start box that only overlaps scaffolding or powder snow boxes keeps its pose instead of being
  exempted as embedded.
- Simulation keeps full weight (0.5) for upward violations while climbing, also right after another
  violation: a real Meteor FastClimb cancels the same gravity every tick but stayed below the alert
  level over six-tick scaffolding climbs with the follow-up cap of 0.25.
- A pose forced to swimming by a low ceiling is not crouching: holding shift does not slow it (in
  water nothing does; out of water the crawl does). Real clients wading under a carpet over shallow
  water were flagged.
- Harness and data tools: the plugin writes its block table to `block-table.tsv` when
  `plugins/Augur/dump-block-table` exists (`BlockTableDump`); `human-data/gamecrate_convert.py`,
  `gamecrate_to_ticks.py` and `GamecrateReplayTest` replay GamingDatasets' survival recordings (every
  tick's position, keys, chunks and block changes) through the engine and the rotation checks;
  `--scenario shallow` (a lake one and two blocks deep, staircases).

### Fixed

- A legit player in a meadow could be flagged: knockback that arrived during an exempt tick was
  dropped before the next simulated one (the exemption is gone).

## [0.10.0] - 2026-11-30: riptide and crawling simulated, Probe/Decoy, the client jail and the client sandbox

### Round 11 (2026-11-30, same version)

Validated (round 11): seed 1337: 180/180 cheat sessions caught (174 within 30 s, mean 7.7 s), 0/282 legit sessions alerted, 0/282 with a refused packet; seed 9001: 179/180 (175 within 30 s, mean 7.3 s; the miss is an `aimassist_strong` fight at 200 ms that reached no Aim/Smooth verdict, which 0.10.0's bars would not have caught either), 0/282, 0/282. Windows Sandbox: real third-party clients at closet, medium and blatant settings; one alert in 57 legit sessions (vanilla opponents and wanderers, Lithium, Tweakeroo, Xaero's Minimap, Freelook), the respawn false positive fixed below; 965 real PvP replays (247 h) with no Aim/Smooth alert after the recalibration. See docs/research/clients-r11.md, docs/research/sandbox.md and docs/results.md.

#### Added
- **Timer/Drift**: slow timers (1.0025-1.015, e.g. Meteor's Timer at 1.005), which sit
  below Timer/Clock's catch-up allowance. The answer-arrival balance of Timer/Balance in one-second
  buckets, compared between the last 5 s and blocks 30-150 s earlier; a rise counts after what a
  shorter RTT explains and the blocks' RTT spread, and only when it is over 3 ticks and steady (0.05
  ticks per second). History is kept across teleports. Real Meteor Timer at 1.01, 1.005 and 1.003:
  39.9, 62.9 and 91.9 s; vanilla clients clean.
- Harness: **Windows Sandbox runs with a malware monitor** (`client/sandbox/`): a staged, read-only
  harness subset in a VM with no network adapter; Sysmon; fake credentials (Discord, launchers,
  browsers, wallets, keys) with file-read auditing; a JVM agent (`netsink`) that sends every host-name
  lookup and connection target in the client JVMs, with the calling stack, to a fake internet on
  127.0.0.2 (TLS server names, full plain HTTP); snapshots; and a per-client report against the
  vanilla clients of the run (`analyze_sandbox.py`). Verified with a stealer-like canary mod (all
  eight actions found, vanilla clients clean), which acts only inside Windows Sandbox behind the
  fake internet and forwards only planted values. `run_batch.py` runs specs one VM after another.
- Harness: `client/jar_audit.py` (static stealer and loader indicators in a jar, never extracted or
  run, with nested jars) and `client/lure_triage.py` ("free client" repositories scored from
  metadata, nothing downloaded).
- Harness: specs for closet and medium settings (`closet-*.json`), the new clients (`glazed-*.json`,
  `rejects-*.json`, `aoba-trouser-plus*.json`, `retest-r11*.json`), legit mod sets
  (`legit-mods.json`, `legit-inv-split.json`) and probes on every player (`closet-aim-probe.json`).
- Harness: bot profile `noslow_lag` (NoSlow while blocking behind a 350 ms transaction hold, from a
  public bypass report) in the gate.
- Unit tests: a public bypass report's firework tricks (hover, diagonal saturation, wave pump) flag on every
  predicted tick; Timer/Drift against slow timers, a legit clock with jitter, stalls and a draining
  network queue, and teleports.
- Human data: the whole Replay Center PvP pool (`convert_parallel.py`), and
  `jumpreset_replays.py`, which measures real jump resets from ReplayMod's own motion records (1.4%
  of 2,956 knockbacks on the exact tick; the best 16-knockback window 3/16).

#### Changed
- **Aim/Smooth's early-response bar** (`min-early-response`) from 0.75 to 0.85: four of 965 real PvP
  players reached 0.757-0.796 (two alerted).
- **Aim/Smooth's persistence bar** (`min-persist`, the response over lags 0 and 1 that the lag-0
  verdict also needs) from 0.5 to 0.6: in the round 11 gate a legit opponent at 200 ms reached the
  lag-0 verdict (0.48, t 5.6) with only 0.50-0.53 over both lags (knockback coupling, which leaves
  lag 1 empty), while every cheat verdict of the run had 0.74 or more. Only removes verdicts.
- The replay report prints each Aim/Smooth verdict and leaves the tick-rate checks out (journals
  carry synthetic pings stamped with recording time).
- The input driver sends chat as Enter does (`addToHistory`), which some mods hook (Aoba).
- `real_clients.py` reports clients that never joined as NOT JOINED instead of clean, and copies
  third-party clients' `config/`.

#### Fixed
- **Hits on a player who just respawned** (round 11, a real vanilla client in Windows Sandbox): a
  respawning player keeps its entity id, and Augur moved it to the respawn point at once, so clicks
  the attacker's client sent at the dying body before it processed the respawn read as 28-block
  reach (Reach/A alert, reach Guard refusal). Attacks are judged by the target's position only once
  the client answered the first ping after the target's latest spawn.
- Harness: the bots' physics ended an elytra glide on touch-down, which the vanilla client never
  does (only the server's entity data ends it). When a landing fell inside a pending teleport, the
  server, which ignores movement until the teleport is confirmed, never ended the glide; a vanilla
  client glides on after the teleport, the bot fell, and Augur, predicting the vanilla glide,
  flagged it (one `legit_elytra` Simulation/Offset alert at 120 ms on seed 1337 of the first round 11
  gate). The bots now keep the glide until the server ends it.

#### Found
- **Inventory Profiles Next's Auto Refill is an AutoTotem**: it refilled popped totems in 3.3 ms
  without a screen while moving and refilled the fake empty offhand of Probe/Totem in 12 of 12 rounds.
  Detected (AutoTotem/Reaction, Probe/Totem, Inventory/*); documented for server owners.
- Not detected: S-tap macros (legal inputs, see limitations), NoJumpDelay (unknowable on 1.21.1),
  a low-gain mouse aim assist (Wurst AimAssist at 120-200 degrees/s), even with every probe on every player for 300 s.

Validated: bot harness (two batches) **176/177 cheat sessions caught on seed 1337 and 177/177 on seed 9001**, 174 within 30 s on both (the miss and the slow ones are `aimassist`, by design); legit sessions with an alert **0/279** and 1/279 (a bot-side world desync), no legit packet refused. `instacart` caught in every phase. Real vanilla clients: duels, riptide in rain and water (jailed), crawling, crowds, crystal and mace PvP, wandering, swimming and replays; the two false-positive classes they found (eye height 0.4, the spin-pose window) are fixed and the final runs had no legit alert. Probe/Decoy confirmed the `killaura_nearest` bot at 91.8 s at 50 ms in its default suspects mode. See docs/results.md and docs/research/jail.md.

### Added
- **Probe/Decoy**: a randomized experiment on kill auras and AntiFireball. Every few seconds the
  server shows one client, and only that client, a player (an unlisted tab entry with a plausible
  name and an id from the server's own entity counter) or a fireball flying in, behind its back
  at one of two mirror-image spots. Both spots are checked first (free of blocks, in plain view
  from the eye) and a cryptographic coin picks one. The response is the direction of the first
  turn of 12 degrees or more from the spawn until two movement packets after the client answers the
  first per-tick ping sent after it, or an attack on the decoy (cancelled before the server or the other checks see
  it). A human cannot see the decoy and cannot react within that window, so the response's direction
  matches the coin with probability exactly 1/2 whatever the player does; a betting martingale
  (alpha 1e-6, Ville) alerts on clients that keep matching. Catches 360-degree auras out of combat,
  packet-only auras that attack without turning, smoothed auras and AntiFireball modules; auras
  limited to a field of view in front never see the decoy. On by default in `mode: suspects`
  (players an aim or combat-automation check alerted on, a round every 1-2 s), like Probe/Aim and
  Probe/Totem: run for every player (`mode: always`, a round every 3-7 s), it gave the harness's
  Mineflayer bots server-wide Timer bursts whose cause is not understood yet (real vanilla clients
  showed none). The probe sends no ping of its own: the first per-tick ping after the spawn proves the
  client processed it (an extra mid-tick ping disturbed Timer/Clock).
- Harness: `real_clients.py --jail` runs every client inside its own Windows AppContainer and job
  object, on a jail drive, with a named-pipe relay as its only connection (see
  docs/research/jail.md); `client/sandbox/run_in_sandbox.py` runs the real-client harness inside
  Windows Sandbox (a disposable Hyper-V VM, networking off) once that feature is enabled;
  `riptide` and `crawl` scenarios; driver `riptide` mode, perception delay before a player becomes a
  target, looking around without one; bot profile `killaura_nearest` (an aura that targets the
  nearest player, as real ones do).

### Changed
- **Riptide is simulated** instead of exempt. `TridentItem.releaseUsing` runs in the client's
  `handleKeybinds`: the boost (the look vector scaled to the trident's spin-attack strength, from
  vanilla's own `EnchantmentHelper`) is a hypothesis only in the tick of a riptide release after at
  least 10 ticks of use, touching water or rained on (vanilla's `Level.isRainingAt` at the feet or
  head cell), followed on the ground by vanilla's 1.2-block lift with full collision. The 0.6-high
  spin-attack pose is possible while the server's riptide flag (the player's own living-entity
  flags) may be applied on the client, and a spin attack that hits an entity (with or without the
  sprint-hit slowdown, then x-0.2) is an alternative start for the next tick. Trident fly no longer
  hides other movement.
- **Place/Rotation, Place/Face, Place/Reach and Dig/Geometry try the 0.4 eye height** when a 0.6-high
  pose (swimming, crawling, the riptide spin, fall flying) was possible in the last three ticks.
  Underwater and spin-pose clicks false-flagged on real clients.
- **Crawling is simulated** instead of exempt: where not even a crouch fits, the swimming pose is
  forced (0.6 box, crawl slowdown). A plugin forcing the pose with a client-side barrier over the
  head (GSit's `/crawl`) made every such tick exempt up to 0.9.0. A box that starts
  inside blocks (a world desync after a join or teleport) is still exempt, as `embedded`.

## [0.9.0] - 2026-11-29: mace PvP automation, ActionOrder, the Guard mitigation layer

Validated: bot harness (two batches) **174/174 cheat sessions caught on both seeds**, 170 and 171 within 30 s (the rest `aimassist`, by design, and one `tickbase` at 33 s); legit sessions with an alert 0/276 on seed 1337 and 3/276 on seed 9001 (the bot-side desync class at 200 ms); the full runs' five legit sessions with a refused packet came from a first move-guard threshold of 0.02, raised to 1.0, and the confirmation run with the final build had 33/33 caught, 0/63 legit flagged, 0 legit refusals. Real clients: **0 of 22 legit vanilla clients alerted**, none with an ActionOrder violation or a refused packet (mace PvP, crystal PvP, duels, crowds, replays); Wurst MaceDMG and Meteor Criticals' smash option caught with their smashes refused; ThunderHack AutoCrystal caught, ActionOrder/Tick on its break-and-place ticks. See docs/results.md and docs/research/mace-pvp.md.

### Added
- **ActionOrder/Tick**: action orders the vanilla 1.21.1 client tick cannot produce
  (`MinecraftClient.handleInputEvents`, decompiled): hotbar keys are applied before any attack,
  attack clicks run before use clicks, the held slot is only synced right before an attack, use or
  dig-progress packet, offhand swap and drop come first, release and clicks are separate branches,
  and the crosshair is picked once per tick. Flags instant stun slams (attack, slot, attack),
  silent breach swaps (slot back after the hit), instant pearl catches (use, slot, use), wind-charge
  and elytra macros (slot back after the use), crystal auras that break and place in one tick, late
  offhand swaps and drops, and release-and-reuse NoSlow. Only segments the engine proves hold one
  tick (vertical motion now counts as moving), native 1.21 clients only. No human-speed threshold.
- **Guard** (`guard:` in config.yml, `"event":"guard"` lines in the alert file): refuses single
  packets no vanilla client could have sent, before the server processes them. `move`: attacks in
  or right after a tick with an unexplained move of at least 1 block (mace fall-height spoofing
  needs a fake fall above 1.5); `reach`: attacks and entity interactions beyond the closest possible hitbox
  point + 0.3; `entity`: attacks on entities the client cannot know (ID prediction); `break`:
  blocks finished 10% or more early (the dig sequence is acknowledged so the client restores the
  block); `clicks`: more than 30 attacks per second. Augur's own versions of the "limiter" idea
  in another anticheat's public check list.
- Harness: mace loadout and drops, `bots/lib/mace.js`, profiles `legit_mace`, `mace_spoof`,
  `stunslam`, `stunslam_post`, `breachswap_silent`, `pearlcatch`, `windcharge_macro`,
  `elytraswap` in the gate; guard events in the scorecard (a legit session with a refused packet
  fails); real clients `--scenario mace`, the driver's `mace` mode, `thirdparty/mace-clients.json`
  (Wurst MaceDMG, Meteor Criticals' smash option).
- Human data: `human-data/markov_timing.py` measures hotbar-key, click and scroll timing from the
  raw input events of the markov-ai gaming dataset (Lunar Client 1.21.11 PvP).
- `MacePvpTest`, `JsonTest`, `PacketCostBench` (`-Daugur.bench=true`, `-Daugur.benchJfr=<file>`).

### Changed
- **AttributeSwap/RoundTrip and HotbarMacro/Interact are rate tests**: 7 of the last 10 swap-ins
  on an action's tick must go straight back. Recorded players press the hotbar key in the click's
  tick 18% of the time and swap back within a tick after 13% of those, so the per-event rule flagged
  ~2.3% of a legit attribute swapper's swaps.
- Projectiles the client moves itself (wind charges, fireballs, arrows...) are not judged by the
  attack geometry checks or the reach guard and are not a combat target for the aim checks.
- Faster packet handling: Timer/Clock's window scan without a modulo per step, a one-entry chunk
  column cache in ClientWorld, JSON numbers without `String.format` (ping answers 2.6 -> 1.95 us).

### Fixed
- A real vanilla client punching a wind charge got a Reach/A alert (3.26 blocks): the client
  dead-reckons projectiles, so Augur's interpolated view of it was behind.
- Harness: Mineflayer removed the blocks listed in every explosion packet; vanilla keeps them for
  wind charges and Wind Burst (`TRIGGER_BLOCK`) and `KEEP`. Bots fell through ground that still
  existed, and their legit opponents were flagged.

## [0.8.0] - 2026-11-29: crystal PvP automation, the totem probe

Validated: bot harness (two batches) **153/153 cheat sessions caught on both seeds**, 150 within 30 s (the rest `aimassist`, by design), 0/249 legit sessions flagged on seed 1337 and 2/249 on seed 9001 (Velocity/Horizontal in the cobweb arena, the bot-side class 0.7.0 showed below the alert line). Totem probe sessions: the two offhand-watcher bots caught by Probe/Totem in 140-236 s (`autototem_still` by nothing else), legit totem swappers clean. Real clients: 0 of 19 legit vanilla clients alerted, crystal-PvP opponents included; 10 of 11 configurations of eight crystal and totem modules caught (Meteor CrystalAura, AnchorAura, AutoTotem, Surround; ThunderHack AutoCrystal, AutoTotem; ClickCrystals' ClickCrystal and CrystalSwitch, the last two source-audited and behind the network jail). Real placements (VPT, 12,271): none within Place/Exact's 1e-4 of a face centre. See docs/results.md and docs/research/crystal-pvp.md.

### Added
- **Probe/Totem**: a randomized experiment on offhand automation. Every 1.5-3 s a round starts for
  a player with a totem in the offhand and another one in the inventory; a coin (25%) decides
  whether this client alone is shown an empty offhand (inventory slot 40; nothing changes on the
  server), and a ping follows either way. A totem moved into the offhand before the window closes
  (three movement packets or three further ping answers after that ping's answer) is the response;
  a likelihood-ratio martingale over responding rounds bounds the false-positive probability by
  10^-6 for any player who cannot react within ~150 ms to an unannounced change. Inventory clicks
  and hand swaps are cancelled while a stimulus shows and the real inventory is re-sent right
  after, so a probe never moves or costs a totem. `mode: suspects` (default) probes players an
  automation check alerted on. Idea after another anticheat's AutoTotem challenge, which moves the totem on
  the server instead.
- **AutoCrystal/Exact**: crystal attacks whose rotation points within 0.02 degrees at the
  crystal's base, centre or top (a crystal never moves, so the point is known exactly); three of
  the last 20.
- **Place/Exact**: the placement cursor exactly at the clicked face's centre (crystal auras,
  Surround, AutoTrap, AnchorAura and scaffolds build their click from the block). None of 528,761
  candidate face hits of 12,271 real VPT placements came within 1e-4 of a centre.
- **BadPackets/Action**: release, drop and swap-hands actions with a block position, face or
  sequence (vanilla sends BlockPos.ZERO, DOWN, 0); after another anticheat's release-face check.
- **Hitbox/Aim on end crystals**; **AutoTotem/Reaction** also times a hotbar switch to a totem
  (AutoDoubleHand).
- Harness: profiles `crystalaura_exact`, `crystalaura_norot`, `autototem_delay`, `autodoublehand`
  in the gate, probe sessions `autototem_still` and `legit_totemswap`, `AUGUR_TOTEM_PROBE_ALWAYS=1`;
  bots apply window -2 slot updates; real clients `--scenario crystal`, the driver's `crystal`
  mode, crystal loadouts and arenas, `thirdparty/meteor-crystal.json`, `meteor-totem.json`,
  `thunderhack-crystal.json`, `clickcrystals.json`; ClickCrystals 1.2.9 in
  `client/build_thirdparty.py` (source-audited, wrapper checked, prebuilt utils jar deleted).
- `CrystalTotemTest`.

### Fixed
- **Reaction times of a player standing still**: client ticks were counted by movement packets,
  and a vanilla client that stands still (an open inventory) sends none for up to 20 ticks, so a
  600-1000 ms totem refill looked instant. Three legit real crystal-PvP clients alerted on
  AutoTotem/Reaction. Fast reactions now also need few answered pings (one per server tick
  whatever the client does); AutoCrystal/Timing too.
- **Reach/A during knockback**: rays were cast from the latest eye position only; vanilla picks from
  the eye between the last two tick positions, and a crystal explosion moves a player more than a
  block in a tick (a legit real crystal opponent alerted).
- **Phantom blocks from crystal placement**: every block click predicted a full block in the next
  cell until the server's answer, also for end crystals used on obsidian; only block items predict
  a block now.
- Harness: totem bots ran out of totems in long sessions (then died and respawned at the world
  spawn while their opponents swung at the old spot); the per-pop resupply then landed in the held
  hotbar slot, and vanilla pops a main-hand totem first, so the offhand never emptied (totem bots
  now hold a stick); a legit refill due during another inventory session was dropped;
  `--skip-build` could pick an old jar after a version bump; the real-client server ran on
  peaceful, where explosions deal no damage and crystal auras never fire.

### Changed
- **AutoTotem/Reaction** flags a fast reaction only when 4 of the player's last 6 reactions were
  fast (a hand that swaps totems often is fast right after some pop by coincidence); alert-vl 1.

## [0.7.0] - 2026-11-28: 2026 bypass reports, mounts, real PvP with targets

Validated: bot harness (phases played in two batches, `--batches 2`) 141/141 cheat sessions caught on seed 1337 and 140/141 on seed 9001 (one `tickbase` session at 200 ms reached Timer/Balance VL 2.4 of 3.0), 138 and 137 within 30 s (the rest is `aimassist`, by design), **0/237 legit sessions flagged on both seeds**. Real PvP with targets (205 Replay Center replays, 52.7 h, 14,753 hits): no alert from any check that works at the replays' precision, after Aim/Smooth's significance cutoff was raised from 3 to 4 (with 3, one replay alerted). Real vanilla clients riding horses, donkeys, camels, pigs and boats: clean; Meteor EntitySpeed (horse, pig) and Meteor/Wurst BoatFly caught. New client ThunderHack Recode 1.7, source-audited, built without its native libraries and run behind a network jail: Aura, Velocity and Criticals in their anticheat-bypass modes caught in 1.4-3.9 s. See docs/results.md, docs/research/bypass-reports-2026.md and docs/research/real-clients.md.

### Added
- **Vehicle/Speed** and **Vehicle/Fly**: ridden mobs (horses, donkeys, mules, skeleton and zombie
  horses, camels, pigs, striders) held to vanilla's `travel` bounds from the mount's own
  attributes: horizontal friction and acceleration, gravity with both drags, jumps only after
  START_RIDING_JUMP within the jump strength, steps within the step height, one VEHICLE_MOVE per
  tick. Built and validated against real vanilla riders (the model was wrong four ways until real
  clients showed it: the client's extra 0.98 for a mob it controls, Y-first collision at edges,
  1.21's swept step-up, the supporting block's slipperiness).
- **BadPackets/Teleport (unconfirmed)**: a ping answered after a server teleport the client never
  confirmed. Vanilla confirms inside `handleMovePlayer`; cancelling it freezes the player on the
  server while the client walks and hits.
- `ReplayCenterTest`, `test-harness/human-data/fetch_replaycenter.py` and `mcpr_to_augrec.py`: real
  players' PvP from ReplayMod's Replay Center (Internet Archive) converted into recorder journals
  and run through the checks; `-Daugur.replayQuantize=true` cuts full-precision recordings to the
  replays' grids for comparison.
- Harness: profiles `keepsprint_swap`, `legit_tp`, `tpskip`, `legit_webbreak`, `noweb_break` in the
  gate; `AUGUR_RECORD=1`; real clients `--animals`, `--vehicle-trace`, `--netjail`
  (`client/netjail.py`), the driver's `ride` mode, `ride` and `boat` arenas,
  `thirdparty/ride-legit.json`, `ride-cheats.json`, `thunderhack-a.json`, `thunderhack-b.json`;
  ThunderHack Recode in `client/build_thirdparty.py` (pinned commit, wrapper and distribution
  checksums, native libraries removed).
- Unit tests: `VehicleTest`, teleport-confirm tests in `ClientBypassTest`.

### Fixed
- **KeepSprint bypass**: a slot switch away and back before every hit (LiquidBounce's
  KeepSprint disabler) made Augur treat every sprint-hit as uncertain, so
  KeepSprint passed (A/B: no alert in 60 s). The held item now counts by the slot at each tick's
  end, as vanilla compares it; a changed tick-end slot restarts the attack strength ticker.
- **BoatFly/Gravity never ran**: riding set the player's general exemption, and the check
  returned on it. Vehicle checks have their own exemption rule.
- **Duplicate rotations while riding**: a riding client sends its rotation every tick, changed or
  not; BadPackets/DuplicateRotation alerted on a boat rider who held the mouse still.
- **Velocity in water**: the knockback fallback fit models land physics only and now leaves fluid
  ticks to the engine, which simulates them (a rare legit vertical-knockback alert in the lake
  arena; `velocity_lake` is still caught by Simulation/Offset in 5-9 s).
- Harness: the real-client server discarded every animal (`spawn-animals=false`); Wurst and Meteor
  kept switched-on modules between runs; the bots' cobweb ray test sampled every 0.05 blocks and
  could hit through a web's corner; the new web-breaking bot breaks at vanilla's speed (a fifth
  off the ground) and removes the web locally at STOP, as vanilla does.

### Changed
- **Aim/Smooth** needs t >= 4 (was 3) for its lag-0 and early verdicts: real PvP players reach
  far higher same-tick responses than the harness's bots, and the one real replay that reached the
  0.6.0 verdict had t 3.11; every cheat-bot verdict had t >= 4.2.
- Mount sizes in the entity-size fallback table.

## [0.6.0] - 2026-11-28: beyond simulation (randomized probes)

Validated: bot harness 132/132 cheat sessions caught on both seeds (128 within 30 s), 0/216 legit sessions flagged on seed 1337 and 3/216 on seed 9001 (three opponents, none probed: a bot-side world desync, a push from the collide-speed cheater, and an Aim/Smooth verdict Probe/Aim then refused to confirm); the gate still fails on time (`aimassist` 37-51 s, `tickbase` 31-34 s once per seed). Probe sessions (4 minutes, every fight probed): Probe/Aim caught the `aimlock` and `movefix` bots at 224 s and 230 s, and no legit bot or opponent; a 4-minute A/B run with probes on and off gave the same reach distribution over 2,600+ legit hits each. Real clients: Baritone 1.11.3 `#mine` caught by Probe/Ore after 2.8 minutes of mining (`legitMine` control clean); Meteor KillAura caught by Probe/Aim after 169 probes; Wurst's low-gain AimAssist not separated; 0 of 6 legit real clients alerted, each through roughly 1,000-1,500 probes. See docs/results.md and docs/research/beyond-simulation.md.

### Added
- **Randomized probes** (`dev.augur.probe`): small experiments whose outcome a legitimate client
  cannot influence, scored by anytime-valid sequential tests whose false-positive bound comes from
  the randomization itself (`util/BettingMartingale`, Ville's inequality; Lorden's bound for the
  CUSUM), not from calibration data.
  - **Probe/Aim**: shifts a fighting player's opponent sideways by ±1.2° in that player's packets
    (a fresh cryptographic coin every 4-7 ticks, a ping right behind each shifted packet), and tests
    whether the rotation in the next two ticks follows the coin, against the bearing to the
    *unshifted* rendered opponent (the probe's share of the client's interpolated view is tracked
    exactly). Alpha 1e-6 per session. Default `mode: suspects`: only players another aim or combat
    check alerted on (five minutes); `mode: always` probes every fight.
  - **Probe/Ore**: hidden decoy ores around each player (rock whose six faces are covered), 10% sent
    to the client as diamond ore or ancient debris, 90% kept on the server as a placebo; sent decoys
    turn back into rock before a dig can expose them. A player who sees only visible faces reaches
    sent ones at exactly 10%; X-ray and Baritone-style mining head for them. Decoy density follows
    each column's hidden rock.
- **Simulation/Drift**: a one-sided CUSUM of sub-threshold residuals along the horizontal motion and
  upwards while airborne, against tolerance riding ("inside the prediction's envelope" speed and
  glide). The `tolerance_speed` and `tolerance_glide` bots (+0.0025 blocks per tick) are caught in
  2-3 s and 7-10 s.
- **Input/MoveFix** *(experimental, off)*: re-chosen keys of movement correction, calibrated on 14.7 h
  of real players' keys (VPT); see the research note for why it cannot separate a client whose
  camera tracks the same target as its silent rotation.
- **Aim/Smooth lock verdict**: a near-complete, highly significant same-tick response needs no
  200 ms response (an aim lock leaves nothing to correct).
- Harness: profiles `aimlock`, `movefix`, `tolerance_speed`, `tolerance_glide` in the gate; probe
  sessions `legit_miner`, `xray` (a block of deepslate with real ores); `AUGUR_NO_PROBES=1` (A/B) and
  `AUGUR_PROBE_ALWAYS=1`; a `mine` arena and per-client extra commands for real clients; Baritone in
  `client/build_thirdparty.py` (official release, SHA-256 checked); `thirdparty/baritone-mine.json`,
  `thirdparty/probe-combat.json`.
- Unit tests: `ProbeTest` (the martingale's null control with arbitrary dependent magnitudes; the
  aim probe in a simulated client loop at one-way latencies of 1-3 ticks: aimbot and smoothed aim
  caught, delayed and random aim never flagged over 30,000 ticks; decoys: strip mining at the base
  rate, X-ray caught; Drift; MoveFix).

### Changed
- Probe/Aim probes by default only players another aim or combat check has alerted on: probing
  every fight gave rare legit Reach/A and WallHit alerts in the full runs (grazing view rays are
  sensitive to sideways shifts).
- Aim/Smooth and Aim/Reaction regress on the target's unshifted view; TriggerBot, Aim/Snap,
  Reach, Hitbox and WallHit keep the view the client was given (with the unshifted views and one
  shift of margin while a probe is active).
- Timer/Balance ignores the probe's extra pings.
- The block table records which states occlude (`OPAQUE`) and which rock a decoy ore may replace.

## [0.5.0] - 2026-11-28: water and lava, real PvP data, a gameplay recorder

Validated: bot harness 0/204 legit sessions flagged on seed 1337 and 1/204 on seed 9001 (a bot-side world desync, as in 0.3.0); 118/120 and 120/120 cheat sessions caught, 112 and 115 within 30 s (the gate still fails on `aimassist`'s 37-56 s and two `tickbase` misses). The new water profiles are caught in 1-12 s. Real vanilla clients: 0 of 18 legit clients alerted in the final runs (duel, crowd, replays of recorded players, wanderers, swimmers in still and flowing water and lava). Real PvP (HALData, 1.8, 2016): 0 of 53 legit
clips alert; Aim/Sensitivity alerts on 61 of 75 cheat-client clips. Meteor Client 0.5.8 now runs
headless: Jesus (Solid and Bob), Speed, Flight, NoFall, Step, KillAura, Velocity, Criticals and AutoClicker caught at default settings, Spider not reached in 150 s. See docs/results.md.

### Added
- **Water and lava physics in the prediction engine.** Ticks that start in a fluid were exempt
  until now, which left water speed, swim fly, Jesus "bob" modes and knockback in water open. The
  simulator now follows vanilla 1.21.1: the fluid contact test, flow and push of
  `updateMovementInFluid` (every cell's `FlowingFluid.getFlow`), eye submersion and swimming,
  sinking while sneaking, the swim-up and shallow-jump rules, swim steering, the water branch of
  `travel` (0.8 / 0.9 / Dolphin's Grace drag, Depth Strider's `water_movement_efficiency`, gravity
  / 16, the 0.3 jump out next to a wall), the lava branch, and the water check `LivingEntity.fall`
  runs inside `Entity.move`. The engine enumerates the client's hidden swimming, submersion and
  sprint state where it is uncertain. Validated against real clients: all 554 water cells they swam
  through got the client's own surface height and flow. `simulation.fluid-physics` (on); clients
  older than 1.21 through ViaVersion stay exempt in fluids.
- **Gameplay recorder** (`recorder:`, off by default): records what Augur's checks see for players
  who opted in (`augur.record`, or `/augur record <player> start [label]`), anonymised (salted id,
  shifted coordinates, no chat or names), and `RecordingReplayTest` re-runs recordings through the
  current checks. Made for collecting real PvP from consenting players. See docs/recorder.md.
- **Real PvP replay**: `HalReplayTest` and `human-data/fetch_haldata.py` (FrozenOrb's HALData:
  30-second clips of real 1.8 PvP and of 2016 cheat clients).
- Harness: profiles `legit_lake`, `waterspeed`, `velocity_lake` and a lake arena; the bots move
  through fluids with a vanilla-fluid fork of their physics library
  (`bots/lib/vanilla-physics.js`, MIT); `real_clients.py --scenario swim`, `--record`,
  `--join-timeout`; the driver's `swim` mode and fluid-state trace; a headless compatibility shim
  for Meteor Client (skips its STB font scan and icon atlas, vanilla text instead).
- Unit tests: `FluidTest` (still-water speeds measured on real clients, a vanilla swimmer through
  still and flowing water predicted to 1e-9, water speed caught), `HalReplayTest`,
  `RecordingReplayTest`.

### Changed
- **Ties between equally good hypotheses** prefer the ground state the client reports, and in
  fluid ticks and at sneak edges a second fitting end state with a different velocity is kept for
  the next tick.
- **Entity pushes**: after a tick explained only approximately by another player's push, the
  remainder is carried into the velocity (a small error used to linger for many ticks).
- **Velocity/Horizontal** defers to the engine: when the strict prediction explained the tick
  exactly with the knockback applied, the simple knockback fit does not flag. A legit real client
  hit while bunched with others (pushes from overlapping players) was flagged at 92-97% of the
  expected knockback.
- **Recorder starts** run on the player's netty thread (a consistent snapshot of the players it
  sees) and wait until no teleport is pending.
- **Self entity flags**: the server's copy of the player's sprint and swimming flags, which
  overwrites the client's for a tick, makes the next fluid tick's sprint and swim state uncertain.
- The `jesus` harness profile walks on the lake instead of the small pools (it stepped on water a
  few times a minute and was missed at 120 and 200 ms).

### Research
- **Real PvP clicks are irregular.** HALData's legit players click with a tick-interval spread of
  0.27-0.73 (median 0.43) and none of their 294 AutoClicker windows was consistent; the log-normal
  "human" autoclicker is no more irregular than they are (0.52), so it stays undetected on purpose.
  Their fastest window was 20.8 CPS (`max-cps` is 20). See docs/research/human-data.md.
- Real clients exposed seven fluid model gaps (mid-air swim-up, the in-move water push, crawling
  out of water, floor ties, the lava jump-out tie, the self-flag overwrite, push remainders), all
  fixed. See docs/research/real-clients.md.

## [0.4.0] - 2026-11-27: real clients, real click timing

Validated: bot harness 0/192 legit sessions flagged on both seeds 1337 and 9001; 113/114
cheat sessions caught on each, 108/114 and 110/114 within 30 s (the `aimassist` bot is now caught
in 35-51 s, and a `jesus` bot that barely touched water was missed at 120 ms on both seeds). Real
vanilla clients: 0 of 14 legit clients alerted (duels, obstacle course, crowd, replays; teleports
every 20 s). See docs/results.md.

### Research
- **Real vanilla clients in the harness.** `real_clients.py` runs headless Minecraft 1.21.1
  clients (Fabric via HeadlessMC) against the test server, driven by an input mod that only
  presses keys and moves the mouse: duels, an obstacle course, crowds, replays of recorded real
  players' inputs, test teleports every 20 s. Every client writes a packet trace that can be lined
  up with Augur's per-tick predictions. Real vanilla exposed seven false-positive classes the
  bots could not show (all fixed below). See
  [docs/research/real-clients.md](docs/research/real-clients.md).
- **Real cheat modules.** Wurst 7.51.2 (official tag, built from source, localhost only): 16 of
  19 modules tested at default settings were caught, most within 10 s (Killaura 0.9 s, Reach 0.4 s,
  Flight 0.9 s, Timer 5.8 s, Nuker 4.2 s). Not caught: AimAssist, Step in its Legit (auto-jump)
  mode, and FastPlace on a replayed builder. Meteor 0.5.8 builds but does not start headless.
- **More real players.** 14.7 h of VPT recordings over five tasks, now including house building:
  0 of 240 episodes alert, sensitivity recovered in 99.2% of evaluations; 12,269 real block
  placements were never in consecutive ticks; real inventory clicks never ran past two frames.
- **Real click timing.** 13 h of mouse events from 40 players (Minecraft Mouse Dynamics dataset):
  real hands click with only 5-16% spread, as regular as a uniform random clicker at tick
  resolution, but their tempo shifts between combos. See
  [docs/research/human-data.md](docs/research/human-data.md).

### Added
- **Aim/Reaction** (experimental, off by default): the rotation response within two ticks of the
  target reversing its strafe. A hand has a visuomotor dead time; an assist that re-aims every tick
  does not, however low its gain. Separates Wurst's AimAssist in the data so far; too few clean
  reversals per minute to alert yet.
- `performance-log`: Augur's own packet-processing cost every 30 s (steady state 40-54 µs per
  movement packet).
- `simulation.trace`: every movement packet's prediction to telemetry, for debugging.
- Harness: `real_clients.py`, `analyze_real_clients.py`, the input-driver mod (`client/driver`),
  `client/build_thirdparty.py`, third-party test specs (`thirdparty/`), click and placement data
  scripts (`human-data/extract_mmd.py`, `fit_click_model.py`), `HumanClickReplayTest`.
- 8 unit tests: the real-client false positives reproduced with the vanilla-exact simulator, the server freeze and read backlog, a regular human clicker, and the click replay (110 in total, the two data replays skipped without data).

### Changed
- **AutoClicker/Distribution** needs a stationary tempo: 8 disjoint consistent 50-click windows in
  a row with mean intervals within 1.6% (`stationary-windows`, `max-tempo-cv`). A hesitation-free
  model of the recorded players alerted on 145 of 160 streams under the 0.3.0 rule, 70 of 160 now;
  the uniform clicker is still caught in all of them. The verdict then weighs 2.0 (alerts at once).
- **Aim/Linear** `zero-pitch-streak` 10 → 15 (real sweeps reached 16 ticks).
- **Teleports**: the client keeps its `onGround` (the first post-teleport tick also tries the
  other value) and its velocity on relative axes; BadPackets/DuplicateRotation compares the first
  rotation after a teleport answer with the last regular rotation.
- **Ladders**: a tick that ends inside a climbable without the 0.2 climb lets the next tick start
  from it (held jump is invisible in the tick it matters).
- **Crowds**: pushes from several overlapping players are summed (most likely shares first, then
  the needed push clamped to the bounds of the summed pushes).
- **Timer/Balance** times pings from their creation on the main thread (a netty backlog stamps
  pings and reads answers alike), widens the RTT spread to every answer either median used, and
  waits 60 movement packets after joins and teleports.
- **Place/Rotation** judges a placement with the previous rotation when it arrives, so an idle
  tick resolved a second later is not judged against a world that already holds the new block.
- The legit bots' clicker follows the recorded players (6-16% spread, tempo shifts between combos).

## [0.3.0] - 2026-11-27: bypass techniques from real clients, real-player calibration

Validated: 114/114 cheat sessions caught within 30 s on seeds 1337 and 9001. Legit sessions
flagged: 0/192 on seed 9001, 1/192 on seed 1337 (a bot walking through a block face; see
docs/results.md).

### Research
- Read the anticheat-bypass modes of LiquidBounce, Meteor, ThunderHack and FDPClient (all GPL-3.0;
  concepts only, no code copied) and tested each against Augur. Nine techniques beat Augur 0.2.0
  outright and three more weakened a check; all twelve are fixed. See
  [docs/research/open-source-clients.md](docs/research/open-source-clients.md).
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
