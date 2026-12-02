# Limitations and deviations

- **No cheat client of our own.** Cheat behaviour in the bot harness exists only as scripted
  Mineflayer profiles on the harness's own localhost server. Since 0.4.0 the harness can also run
  real vanilla clients (headless, with an input-driver mod that only presses keys and moves the
  mouse) and official open-source client releases built from their tags, localhost only. No
  commercial or closed-source client was run.
- **Real-client tests are narrow.** The real clients ran on the server's machine without the
  latency proxy, with model or replayed input, and the third-party modules at default settings.
  Meteor 0.5.8 does not start headless (its fonts need STB), so only Wurst was tested.
- **Aim/Smooth has the thinnest margin.** Real players couple their rotation to the target's
  motion in the same tick much more than the harness's modelled hands: over 205 real PvP replays
  (52.7 h, Replay Center, 0.7.0) one replay in ten reached a lag-0 response above 0.5 at some
  point, against the 0.45 cutoff, and one reached the 0.6.0 verdict (R0 0.71, t 3.11). 0.7.0
  requires t >= 4 (every cheat-bot verdict had t >= 4.2), and the replays then reach no verdict.
  The replays have 1.4-degree rotations and inferred attacks, and come from 1.8-era players; the
  margin is real but small. Treat Aim/Smooth alerts as leads: in the default `mode: suspects` they
  make Probe/Aim test the player, with a bound of its own. Round 11 found the margin on the bots'
  side too: a legit opponent at 200 ms reached the lag-0 verdict (0.48, t 5.6), within the range
  of the weakest cheat verdicts (0.47); what separated them was persistence into the next tick
  (0.50-0.53 against 0.74 or more), so `min-persist` is now 0.6 (in a 240 s run, 297 strong-assist
  evaluations that met every other condition all had 0.65 or more).
- **AutoClicker's `max-cps` (20) is close to real PvP.** The fastest 50-click window of a legit
  1.8 PvP player in HALData was 20.8 CPS. Two windows above the limit make an alert; raise it on
  servers where butterfly or drag clicking is allowed.
- **Real-player calibration is partial.** Aim/Sensitivity, Aim/Linear and the rotation
  invariants were replayed on 14.7 h of recorded real players, placement and inventory timing on
  the same data, and AutoClicker on 13 h of real click timing (see
  [research/human-data.md](research/human-data.md)). That is survival play, the rotations at
  one sensitivity, the clicks at survival tempo. Aim/Smooth and Aim/Reaction were replayed on
  52.7 h of real PvP with targets (Replay Center, 0.7.0), but at 1.4-degree rotations with inferred
  attacks. TriggerBot, AutoCrystal, JumpReset, AutoFish and Timer/Balance (on real networks) are
  still validated against bots and model-driven real clients only. Enable `telemetry.enabled: true` and calibrate
  on your players before acting on them.
- **AutoClicker can still hit an unusually steady hand.** Real players click about as regularly as
  a uniform random clicker (5–16% spread). 0.4.0 also requires a stationary tempo over 400 clicks,
  which real players' tempo shifts break, but a player who clicks hundreds of times without a
  pause, a double click or a tempo change would look the same. Treat its alerts as review
  evidence.
- **"Human" autoclickers are not separated, and should not be.** A clicker with independent
  log-normal intervals (σ 0.45, 11–14 CPS, as in a public client's "human" mode) passes
  AutoClicker/Distribution. Survival recordings made real hands look 3–5× more regular than that,
  but real PvP (HALData, 0.5.0) is as irregular as the clicker at tick resolution, in spread and
  in serial correlation, so a "too irregular" rule would flag real players. `clicker_lognormal`
  is a research profile, outside the pass/fail gate.
- **Low-gain mouse-level aim assists pass Aim/Smooth.** Wurst's AimAssist (about 15% of the error
  per tick, through the mouse pipeline) was not caught on a real client. The event-locked
  Aim/Reaction check stays disabled: over 247 hours of real PvP replays its early response reaches
  0.595 at the 99th percentile, above the 0.27 the assist alone showed (round 13). Round 13 also found
  why Probe/Aim misses this assist: by default it aims at the point of the hitbox closest to the
  player's eyes and only moves the mouse when it is at least a whole degree off (it truncates the
  angle to whole mouse counts), so the probe's shifts of up to 1.2 degrees often fall inside its dead
  band, and a sideways shift of the target only moves that closest point while the player's eye is
  off to the side of the target's box, not while it lines up with the box along a world axis. Its gain also depends on the frame rate (it acts per frame,
  not per tick), so the headless harness, which renders few frames, sees a weaker assist than a
  player at 144 FPS would run. Since 0.14.0 Probe/Ghost catches the assists and auras that target
  invisible players (most open-source ones by default, see below); Wurst's AimAssist skips them by
  default and stays undetected.
- **Timer/Balance assumes moderate upstream jitter.** It tolerates 1.25 ticks plus the RTT
  spread of the window (from the ping's creation on the main thread, so a server-side netty
  backlog is included), after median smoothing, and skips the first 60 movement packets after a
  join or teleport. Connections with large one-way jitter that RTT
  doesn't reveal (asymmetric Wi-Fi or mobile links) need calibration from telemetry.
- **The probes change what players see, slightly.** Probe/Aim draws a fighting player's opponent
  up to 1.2 degrees to one side (0.03-0.15 blocks), with a new random side every 4-7 ticks; the
  client's 3-tick interpolation smooths each shift. Hits register as they always do (the client
  picks the entity it sees; the server checks distance only). **It interacts with Reach.** With
  every fight probed, the 0.6.0 full runs had 4 and 2 legit Reach/A or WallHit alerts in 216
  legit sessions per seed (earlier rounds: none from Reach in about 1,600 sessions): grazing view
  rays are sensitive to sideways shifts, and the bots' views and Augur's interpolation bounds
  disagreed by more than a shift a few times. Probe/Aim therefore only probes players another
  aim or combat check has alerted on (`mode: suspects`, the default), and while a player is
  probed, Reach, Hitbox and WallHit also accept the unshifted views plus one shift of margin
  sideways (up to 0.15 blocks of leniency, for probed players only). `mode: always` probes every
  fight, for testing or for servers that accept that trade. Probe/Ore sends hidden ores that are turned back
  into rock the moment a player digs next to them; an instantly broken neighbour (Efficiency V
  with Haste II on stone) can show one for a round trip. Turn either probe off with
  `probe-aim.enabled` / `probe-ore.enabled`, or lower `amplitude-degrees`.
- **What the probes' bound assumes.** Probe/Aim: no legitimate client turns the camera in response
  to another entity's rendered position within ~100 ms (two client ticks after it could first have
  processed the shift), and window ticks are consecutive client ticks (a packet that arrives late
  only counts if the client was moving, so it sent a packet every tick). Probe/Ore: a legitimate
  client cannot see a block whose six faces are covered (spectators and players whose camera is
  inside a block are not probed or would see through rock). Mods that render hidden blocks (cave
  finders, some minimap cave modes) are X-ray to Probe/Ore.
- **The totem probe flickers the offhand.** On a stimulus round (a quarter of Probe/Totem's rounds,
  one round every 1.5-3 s) the probed player's client shows an empty offhand until the real inventory
  is re-sent right after the window: roughly 150-250 ms plus the round trip, with the hand's
  re-equip animation. Nothing changes on the server, and inventory clicks and hand swaps are
  cancelled while it shows, so no totem can be lost or moved by it; a player clicking in the
  inventory at that moment has the click undone. In the default `mode: suspects` only players an
  automation check alerted on are probed. What its bound assumes: no legitimate client moves a
  totem into the offhand within ~150 ms of an unannounced change of the offhand slot. Mods that
  refill hands automatically (Tweakeroo's hand restock, Inventory Profiles Next's auto refill,
  ClickCrystals' AutoReplenish) are offhand automation in this sense. An AutoTotem whose reaction
  is slower than the window, or that only acts after a real pop packet, is not separated by the
  probe (AutoTotem/Reaction still times real pops).
- **Crystal auras that aim like a mouse and wait are not separated.** AutoCrystal/Exact needs the
  aura's own float rotation (exact to 0.02 degrees); an aura that rounds its rotation to the mouse
  grid, aims at a random point of the crystal and breaks two or more ticks after the crystal appears
  passes AutoCrystal/Exact and /Timing. Reach/A (crystal auras' default ranges are 4.5-5 blocks),
  WallHit, Hitbox and Place/* still apply to it. Crystal macros that only rewrite the player's own
  clicks (ClickCrystals) are caught when they build their placement from the block (Place/Rotation,
  Place/Exact) and not otherwise.
- **Fake lag is detected only when it reacts to someone nearby (0.11.0).** Probe/Lag separates
  modules that hold the client's packets while an enemy is within a few blocks, using decoys near
  or far by a coin, so it needs no network calibration; it runs in Probe/Decoy's rounds (suspects
  by default, plus "lag suspects": a ping answer 250 ms or more late with a player within 6 blocks)
  and only while no real player is within 6.5 blocks, since a real enemy in range already triggers
  the module. Fake lag that is always on looks like a slow connection and is not separated; its
  effect on reach and knockback is still neutralised by the transaction-ordered checks. The only
  open-source 1.21.1 client with such a module (LiquidBounce) publishes no 1.21.1 build, so the
  probe was validated with unit tests and a harness bot that mirrors its documented behaviour.
- **Probe/Aim needs aim that responds within the window.** Kill auras, aimbots and aim locks
  follow the shift at once; a rotation-smoothed aura (half the error per tick) takes a few
  thousand probes; a 15%-per-tick mouse-level assist (Wurst's AimAssist) barely moves within
  100 ms and stays with the passive Aim/Reaction. A client that waits more than ~100 ms before
  reacting to its own world state is not separated, and gives up most of what aim assistance is for.
  Probe/Ghost (0.14.0) has no such window: a slow assist that takes invisible targets is separated
  however long it waits, but more slowly the weaker it pulls (a bot assist matching three rounds in
  four needs about a hundred rounds, eight minutes or more at the default spacing).
- **What Probe/Ghost assumes (0.14.0).** No legitimate client renders an invisible player that wears
  and holds nothing. Vanilla does not (model, name tag, shadow, cape and debug hitbox all check
  invisibility), but spectators do (the probe skips them), team mates with `seeFriendlyInvisibles`
  do (the ghost is never on a team), and so do ESP, tracer and "true sight" mods; a minimap radar that
  shows invisible players would leak the ghost's side as well. The ghost costs a client nothing
  visible: it stands 35-55 degrees off the player's view and the round ends before the view comes
  within 8 degrees of its box, so a human never aims at it by chance. The F3 screen's entity count
  goes up by one while it stands. Auras and assists that skip invisible entities (Wurst's AimAssist
  by default, LiquidBounce with `Invisible` removed from its targets) are not separated by it, and an
  assist only acts on a ghost when no real target is closer to its crosshair, so a player who only
  uses one in fights gives few responding rounds.
- **Movement correction is not detected by default.** Input/MoveFix (experimental, off) separates
  re-chosen keys only when the silent rotation moves independently of the camera; a client whose
  camera follows the same target is not separated by its keys (its rotations still are, by
  Aim/Smooth and Probe/Aim). Its null rate was calibrated on survival players; PvP players
  strafing around a target were not in that data.
- **The engine's tolerance is set for the bots.** Vanilla clients match the simulator to about
  1e-9; prismarine physics (Math.sin, pre-1.21 collision) to about 1e-5. The default threshold
  (0.003 blocks) leaves margin for that. The engine also accepts the pre-1.21 collision and step-up
  rules as a legitimate alternative (older clients via ViaVersion use them, and so does
  prismarine), so collision-order differences never flag.
- **Not modelled by the engine** (those ticks are exempted and re-anchored, not flagged): vehicles (ridden mobs get
  the Vehicle/Speed and Vehicle/Fly bounds since 0.7.0, boats the separate gravity check),
  creative flight, the few ticks while a change of the player's own scale is in flight and the tick
  after it (old and new size both possible; the client resizes its box after that tick's move;
  simulated otherwise since 0.13.0), boxes that start inside blocks (`embedded`: the
  client has not loaded those blocks yet after a join or teleport), a boat that is moving or still
  interpolating on the client and a shulker that peeks (within reach of the tick's move), a shulker
  box whose lid is opening, open or closing, and moving pistons. Pushes from overlapping players
  (since 0.3.0) and mobs (since 0.14.0) are modelled exactly; in a crowd of two or more the summed
  push is bounded rather than exact, which leaves a cheat standing in a crowd some slack away from it.
- **Trapdoor ladders, shulker boxes and solid entities (0.12.0).** Every tick with a trapdoor and a
  climbable block near the player was exempt up to 0.11.0, and so was every tick beside a shulker
  box, open or shut; boats and shulkers (the only entities a player collides with) were not modelled
  at all, so standing on a parked boat could not be explained. Now an open trapdoor above a ladder
  facing the same way is climbable as in vanilla; a closed shulker box is a full cube, and only a lid
  the client may be moving (from the block events it was sent, until ten ticks after it processed the
  close) is left out; a boat or shulker that has stood still long enough for the client's
  interpolation to finish is an exact box, and a boat beside the player pushes it as vanilla's boat
  tick does. A boat the player keeps pushing moves, so ticks touching it are still left out: in a
  real-client arena built around boats that was about one tick in sixteen. Validated against real
  vanilla clients (the `solid` arena); a moving piston or an open shulker box is still a place a
  movement cheat goes unchecked for as long as it moves.
- **Scaled players (0.12.0).** Other entities' hitboxes follow their `scale` attribute (the larger of
  the old and new size while a change is in flight), so Reach, Hitbox and WallHit judge a scaled-up
  opponent by its real box; before, hits on a player scaled to 2x read as reach. Since 0.13.0 the
  player's own movement is simulated at its scale too (exempt up to 0.12.0): boxes, poses, fluids and
  eye heights scale as in vanilla, and only the ticks of a change in flight are left out. Validated
  with unit tests and real vanilla clients at 0.5x to 2x (19,208 traced ticks, one over the threshold);
  a player grown into a wall (vanilla never moves a player out after a resize) is left out until it is
  free again, and riding at a scale was not tested.
- **Plants, scaffolding, powder snow and bubble columns** are simulated since 0.11.0 (every tick
  within about 0.7 blocks of one was exempt before, so a movement module in a meadow or beside
  scaffolding was unchecked). Plants and other blocks with a random render offset (short grass,
  flowers, bamboo, pointed dripstone) use vanilla's own offset function, checked against the
  server's shapes when the plugin loads; scaffolding and powder snow get the collision shape the
  player's own context gives (feet height, sneaking, fall distance, leather boots); powder snow's
  0.9/1.5/0.9 slowdown, its climb with leather boots and the freezing slowdown (from the frozen-ticks
  values the server sent during the last round trip) and bubble columns' pushes are applied as
  vanilla does. Validated against real vanilla clients (23,057 movement packets in the env arena,
  none over the threshold); elytra landings in powder snow and riding through these blocks were not
  tested.
- **FastClimb needs a few ticks of climbing.** Every climbing tick faster than vanilla's is flagged,
  but the alert needs about five consecutive ones (about 1.4 blocks at a common module's speed): a
  module used only for one-block hops onto ladders stays below it.
- **Riptide** is simulated since 0.10.0 (exempt before). The boost is only a hypothesis in the tick
  of a riptide release; the server decides "touching water or rain" from this tick's or the last
  tick's start box and from rain at the feet or head cell during the last round trip plus 300 ms
  (lenient around the start and end of rain), and accepts a release after 10 movement packets or
  450 ms of use. The client-side spin-attack hit (x-0.2, after the attack's own sprint-hit slowdown)
  is an alternative start for the next tick. Validated on real clients in rain and water with
  riptide I and III; riptide with elytras was not tested.
- **Crawling** is simulated since 0.10.0. A crawl forced by shulker boxes (an entity) instead of a
  block is not, since entity collisions are not modelled.
- **The decoy probe shows a fake player or fireball** behind a player for one round trip plus about
  100 ms, to that player only: every 1-2 seconds for players another aim or combat-automation check
  alerted on (the default `mode: suspects`), every 3-7 seconds for everyone in `mode: always`.
  **Open item:** in `mode: always` the bot harness's Mineflayer bots (all in one Node process) got
  server-wide bursts of Timer/Clock and Timer/Balance alerts (41-102 of 279 legit sessions per run,
  0 of 93 with the probe off). Removing the probe's own ping did not change it. 23 real vanilla
  clients played with it on and showed nothing, so it is probably the bot process, but the
  mechanism was not found; until it is, the probe only runs on suspects. In first person it is behind the camera; in third
  person, on minimaps with entity radar and to ESP mods it can be seen briefly. Its assumption: no
  legitimate client turns toward an entity behind its camera within ~100 ms of first being able
  to draw it (mods that turn the camera to new players by themselves are automation in this
  sense). Kill auras limited to a field of view in front of the player are left to Probe/Ghost
  (0.14.0), and auras with an anti-bot filter that recognises the decoy are not separated by it. Turn it off with
  `probe-decoy.enabled`, or limit it to aim suspects with `mode: suspects`.
- **Fluids** are simulated since 0.5.0 for 1.21 clients; older clients behind ViaVersion have
  other water physics (no swimming before 1.13, other contact boxes) and stay exempt there. The
  model was validated against real vanilla clients (still and flowing water, waterfalls,
  waterlogged blocks, kelp, a ladder under water, lava, Depth Strider, Dolphin's Grace) but not
  against elytra landings in water (exempt) or fluids in moving pistons. The harness bots swim
  with a vanilla-fluid fork of their physics library that does not model swimming itself: bot
  pools are one block deep, so the bots never dive.
- **Elytra** landings accept both gliding and walking physics until the server's flag is
  processed. Rocket boosts are attributed to rockets spawned within 48 blocks of the player, which
  is lenient by design (the server spawns the rocket at its older view of a fast player).
- **Untested in the harness** (unit-tested or reasoned only): NoSlow with food, UseRotation,
  AttributeSwap, AutoFish, FastUse and most BadPackets types against real cheats. (AutoCrystal/Timing
  and HotbarMacro/Interact alerted on real crystal modules in round 8.)
- **Crystal PvP timing is not calibrated on real players.** No public crystal-PvP recordings were
  found (see [research/crystal-pvp.md](research/crystal-pvp.md)). AutoCrystal/Timing and
  AutoTotem/Reaction rest on reaction-time reasoning, bots and model-driven real clients; Probe/Totem
  needs no such calibration.
- **Vehicles are bounded, not simulated.** Vehicle/Speed and Vehicle/Fly hold a ridden mob to the
  parts of vanilla's `travel` that bound it whatever the rider pressed (friction, acceleration from
  the mount's own speed attribute, gravity, jump strength, step height). Inside that bound a mount
  can still steer freely, so a speed cheat that stays below the mount's real top speed (Meteor's
  EntitySpeed default of 10 m/s is slower than a fast horse on the ground) is only caught in the
  air, where vanilla slows it. Ticks in fluids, near climbable or sticky blocks, after a velocity
  the server sent to the mount, on slime and beds, and the ticks of a camel's dash are left out.
  Striders on lava are therefore unchecked. Validated against real vanilla clients riding horses,
  donkeys, camels, pigs and boats, not mules, llamas (not steerable) or skeleton and zombie horses.
- **Shulker boxes** (0.12.0) are full cubes while closed; a player near one whose lid moves is exempt
  for those ticks (a "shulker high jump" has been reported publicly), and the lid's state comes from
  the block events the client was sent: a client that joins while a box is held open sees it shut,
  and so does the engine.
- **JumpReset is a supporting signal.** Skilled players jump-reset predictable trades at high
  rates, so only perfect 16/16 windows count and two are needed. The `jumpreset` profile is
  excluded from the default pass/fail set.
- **Mob pushes (0.14.0).** Every living mob pushes an overlapping player on the client, as a player
  does; up to 0.13.0 only players' pushes were modelled, so a player among villagers or in an animal
  pen was pushed by something the engine did not have (the harness never had mobs). Bats, armor
  stands, parrots, vexes and the ender dragon never push and are left out; babies are judged with the
  adult box and slimes with the largest natural one, which only adds candidates. A mob riding another
  entity, and mobs whose size changes in ways the server does not send as a scale (a pufferfish
  puffing up, a phantom's size), were not tested. Scoreboard teams with `collisionRule: never` disable
  pushing; the engine then just has candidates it doesn't need.
- **Inventory/Fitts judges hands, slowly (0.13.0).** It needs about a dozen chests of looting (a few
  hundred clicks) before a stealer's distance-blind pace is evidence enough, so a single chest robbed
  with a humanised stealer is not flagged by it. Its null comes from survival players in the VPT
  recordings (slow, deliberate clicking); fast PvP looters were not in that data, so it rests on
  Fitts's law holding for them too, as it does for aimed movements generally. Inventory sorters that
  click at a fixed pace (an "interval between clicks" option) are automation to it. A stealer that adds
  a delay growing with log2 of the distance passes, at the cost of its speed.
- **Anchor and bed optimizers are not modelled (0.13.0, found in round 14).** HCsCR, and by its own
  description other optimizers, removes the player's collision with a respawn anchor or bed it
  detonates as soon as it is clicked, before the server's block update arrives. A player who moves into
  that block's space within the round trip is somewhere Augur's world still has a block. Crystal PvP
  with HCsCR was clean in Windows Sandbox, but no driver fought with anchors, so this was not tested.
- **Blink and fake lag** are not detected as such. The transaction-based checks neutralise their
  effect on reach and velocity, and backtrack is detected through stale snapshots.
- **Client mods**: Mouse Tweaks-style inventory sweeps stay below ChestStealer/Burst's single-frame
  rule but can trip Inventory/ClickSpeed if the player moves while sweeping. Litematica easy-place
  and Tweakeroo fast placement place with fake rotations or without delay and are flagged as
  Place/* and FastPlace; servers that allow them should disable those checks.
- **Bedrock players** (Geyser/Floodgate, UUIDs with zero high bits) are not checked
  (`ignore-bedrock`): Geyser answers transaction pings at the proxy.
- **Memory**: as in other packet-level anticheats, every player keeps its own palette-compressed copy of the chunks it has
  loaded (roughly 10 MB per player at view distance 10).
- Reach and WallHit are evaluated against every tracked entity, Hitbox and Backtrack against
  players and (Hitbox, 0.8.0) end crystals; mobs move with other interpolation and are only
  ray-traced by Reach. The plugin supports Paper 1.21.1 /
  protocol 767 servers only.
- **Newer clients through ViaVersion (0.15.0).** 1.21.2-1.21.4 clients are simulated with their own
  movement rules (read from the decompiled 1.21.4 client, see
  [research/newer-clients.md](research/newer-clients.md)) and were tested as real vanilla 1.21.4
  clients in every real-client arena; 1.21.2 and 1.21.3 were not run separately. **Clients from
  1.21.5 on are not modelled and were not run**: they are judged with the 1.21.4 rules, and another
  open-source anticheat's version branches suggest they move differently again (input vector,
  collision epsilons, trigonometry tables, velocity precision, entity interpolation), so expect
  false positives from them until a later round models them. Through ViaVersion Augur sees the
  translated packets, so the newer clients' `PLAYER_INPUT` (movement keys) and `CLIENT_TICK_END`
  are not available to it. The client version comes from the protocol translator; a client that
  connects as an older version through a translator of its own (ViaFabricPlus) is judged by that
  version's physics. Older clients get the pre-1.21 collision rules as an alternative.
- **Mace automation that looks like a fast hand (0.9.0).** A stun slam spread over two ticks, a
  breach swap that goes back two or more ticks after the hit, and a one-way swap to the mace on the
  click's tick are all within reach of a human hand (recorded players press the hotbar key in the
  click's tick 18% of the time), so nothing flags them; only same-tick orders (ActionOrder/Tick),
  post-tick packets (PacketOrder/Post) and consistent one-tick round trips (AttributeSwap's rate
  test) are evidence. Smash assists that aim and click for the player are left to the aim checks.
  Almost all mace mods target 1.21.11 and 26.x, which Augur does not support, so they were studied
  and reproduced as bots, not run.
- **Guards refuse, they do not set back (0.9.0).** A refused attack, break or interaction is simply
  not processed; there are no movement setbacks. The move guard trusts the prediction engine: an
  engine error of a block or more right before a hit would cost that player the hit (the largest
  legit errors seen were 0.40 blocks on bots and 0.51 on real clients). The reach guard keeps a 0.3-block margin and
  never judges projectiles the client moves itself.
- **Attribute swaps on Paper's `update-equipment-on-player-actions`.** When that Paper option is on,
  attribute swapping has no effect; the checks are unchanged either way.
- **NoJumpDelay is invisible on 1.21.1 (round 11).** Vanilla waits 10 ticks before jumping again
  while the jump key stays held, and resets that wait whenever the key is released. A player who
  lets go in the air and presses again on landing jumps on the landing tick legally, which is all
  NoJumpDelay does; without the jump key in a packet (1.21.2's PLAYER_INPUT) the server cannot tell
  them apart. The engine therefore allows a jump on any grounded tick. Meteor Rejects' NoJumpDelay
  was not flagged in Windows Sandbox.
- **Tap macros (S-tap / W-tap after hits) use legal inputs (round 11).** glazed's TapResetMacro
  presses S on the very tick of every attack and holds it exactly two ticks. Every tick of it is
  vanilla movement; only its regularity is evidence, and humans who S-tap synchronise the key with
  the click often enough that a rule needs real players' input timing first. Not flagged.
- **Inventory Profiles Next's Auto Refill is flagged (round 11).** It refills a popped totem by
  itself within milliseconds, without an inventory screen, while the player moves: that is AutoTotem,
  and AutoTotem/Reaction, Probe/Totem and Inventory/* flag it. There is no per-mod exemption; servers
  that allow the mod for sorting should ask players to switch Auto Refill off.
- **Timer/Drift needs time and real timing (round 11).** It judges climbs over 30-150 s, so a slow
  timer is flagged after roughly a minute, not seconds; tick rates in replays (recording time, not
  network arrival) cannot be judged. A timer below 1.0025 (one extra tick every 20 s) stays under
  its rate floor by design.
- **The client sandbox (round 11)** sees what a client does within a 4-minute offline run. Code
  that checks for Windows Sandbox (its user is always `WDAGUtilityAccount`), waits for a real
  server or account, or downloads a second stage stays dormant; `client/jar_audit.py` flags such
  checks statically. HTTPS is recorded as the server name only. See
  [research/sandbox.md](research/sandbox.md).
- **Earlier results**: before 0.2.0 the harness built arenas before bots arrived, so only the
  first arena had obstacles; the 0.1.0 scorecards mostly covered flat ground.
