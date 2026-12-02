# Architecture

Everything runs on each player's Netty event loop. PacketEvents delivers both inbound decode and
outbound encode for a channel there, so per-player state needs no locks. The main thread only
refreshes a few Bukkit values (game mode, attributes, hand state, the active item's remaining use
time and hand, whether the chest slot holds a usable elytra, food, shield cooldown), sends one
transaction per tick, and relays a few pieces of server truth (shield blocking at attack time, break
speed at dig start, fish bites) to the player's event loop.

- **Transactions** (`TransactionTracker`): a tagged Play PING goes out each tick. When the client
  answers ping N, it has processed everything sent before ping N. Every server-side fact is
  tagged with the last ping sent before it.
- **Entity visibility** (`PlayerData.entityVisibility`): every spawn and removal of every entity
  type is tagged the same way, so for any entity id Augur knows whether the client cannot have seen
  it yet, could have, or has certainly removed it.
- **Keepalive ordering**: the vanilla client answers KEEP_ALIVE on its network thread and PING on
  its main thread at the start of the next frame. A keepalive reply therefore proves every earlier
  ping is queued and will be answered within one frame of ticks.
- **Client world replica** (`world/ClientWorld`): rebuilt per player from chunk, block-change and
  multi-block-change packets, exactly as that client saw them. A block change stays *pending* (old
  and new state both possible) until the ping after it is answered. The player's own placements and
  breaks are client predictions held until the server's block-changed acknowledgement for that
  sequence, then handed over to the server's state like any pending change.
- **Block table** (`world/BlockTable`, `NmsBlockTableLoader`): built once at startup by reading the
  server's own block registry by reflection (Paper runs Mojang-mapped). It holds collision and
  outline shapes, friction, speed and jump factors, fluid heights and movement tags for all 26,684
  states, with no hand-maintained shape list. The 240 states whose shape depends on context are
  marked uncertain.
- **Lag-compensated client state** (`sim/ClientState`): attributes, effects, abilities and game mode
  are versioned. Each version becomes possible when the ping before it is acknowledged and certain
  when the ping after it is. It also models the vanilla sprint-modifier desync: attribute packets
  replace the modifier set the client's `setSprinting` maintains, so short W-taps can leave a client
  sprinting without the speed modifier. The elytra flag is tracked the same way: the client sets it
  itself when it sends START_FALL_FLYING, and server metadata replaces it when processed.
- **Prediction engine** (`sim/Simulator`, `sim/PredictionEngine`): see below.
- **Entity reconstruction** (`TrackedEntity`): positions are decoded on the client's 1/4096 grid.
  Vanilla's 3-step interpolation is simulated under early and late transaction-timing bounds, and
  raw snapshots are kept for backtrack analysis.
- **Container model**: OPEN_WINDOW, WINDOW_ITEMS and SET_SLOT are mirrored per player, so each
  click knows which item type it touched and when the screen could first have been on the client.
- **Client action state** (`PlayerData`):
  - **Digs.** The dig model mirrors `MultiPlayerGameMode`: START opens a dig on a block, and only a
    STOP or ABORT for that block closes it. The model only ever stays open longer than the client's
    (the client can also end a dig silently), so a STOP or ABORT it rejects is impossible. A
    rejected STOP never becomes a client prediction of air.
  - **Item use.** A re-sent USE_ITEM while the server still runs the previous use does not restart
    the use clock, and a slot change only ends a *main-hand* use, as in vanilla.
  - **Elytra starts.** START_FALL_FLYING only enables glide physics when the client could know of a
    usable elytra: the server reports one, or one was there in the last round trip plus 1.5 s, or a
    recent inventory click could have equipped it, or a recent right-click while holding an elytra.
- **Checks** extend `Check` and implement hooks: movement, prediction, attack and attack-resolved,
  place, dig, use, slot, click, close, entity action, pong, keepalive, teleport, totem pop, vehicle
  move, inbound packet rate and relayed server truth, plus a packet-order stream. `SameTickCheck`
  is the base for invariants about the order of packets inside one client tick: it only flags when
  the engine proves the segment between two movement packets is a single tick. VL decays linearly,
  and a flag becomes an *alert* at the check's `alert-vl`.
- **Alerts** go to `plugins/Augur/alerts.jsonl`, one JSON object per violation, with `alert: true`
  once VL crosses the threshold. They also go to the console and to throttled staff chat
  (`augur.alerts`). Optional `telemetry.jsonl` records every check's metrics for tuning.
  `/augur [player]` shows ping, recovered sensitivity and VLs. Optional punishments run a console
  command at a per-check `punish-vl` (off by default); BadPackets/Flood can disconnect on its own.

## The prediction engine

`Simulator` reproduces one client tick of vanilla 1.21.1 movement. It follows
`LocalPlayer.aiStep`, `LivingEntity.aiStep/travel`, `Entity.move/collide`,
`Player.maybeBackOffFromEdge` and the block callbacks, decompiled from the server jar and checked
against it. The details matter at 1e-9 precision:

- vanilla's 65,536-entry float sine table, float friction, speed and jump arithmetic, and the
  `0.98F` drag;
- `VoxelShape.collideX` epsilons and collision order (Z before X when |x| < |z|);
- the **1.21 step-up algorithm** (`collectCandidateStepUpHeights`). Paper's server code still uses
  the older algorithm, which is one reason Augur does not simply mirror the server;
- supporting-block selection, `getOnPos` fence and wall rules, soul sand speed factors, slime and
  bed bounces, slime step slowdown, ladders, sneak edge back-off, negligible-velocity zeroing, and
  the jump and sprint-jump boosts;
- **cobwebs and sweet berry bushes**: the stuck multiplier the previous tick's
  `checkInsideBlocks` left behind (0.25/0.05/0.25, or 0.5/0.25/0.5 with Weaving; 0.8/0.75/0.8)
  scales the next move and zeroes the velocity;
- **honey** wall slides (`HoneyBlock.doSlideMovement`) and its speed/jump factors;
- **water and lava** (since 0.5.0), see [below](#fluids);
- **pose**: `updatePlayerPose` forces a crouch (and its slowdown) under a low ceiling, and the
  0.6-high fall-flying pose applies from the tick after an elytra start until the tick after it ends;
- **elytra**: the fall-flying branch of `travel` (pitch-scaled gravity, dive acceleration, lift,
  turn toward the look direction, 0.99/0.98 drag), with firework rocket boosts applied at the end of
  the previous tick using that tick's look, as `FireworkRocketEntity.tick` does after the player;
- the vanilla client's tick structure: what happens before movement (attacks, the 0.6× sprint-hit
  slowdown, knockback) and what is sent after it.

### Fluids

Since 0.5.0 ticks that start in water or lava are predicted like any other (before, they were
exempted, which left water speed, swim fly, knockback in water and bubbling Jesus modes open). The
simulator follows the vanilla 1.21.1 tick order:

1. **`Entity.baseTick`**: the fluid contact test of `updateMovementInFluid` (the box deflated
   0.001, cells whose surface reaches its bottom, the surface being a full block when the same
   fluid is above), the height above the box bottom, and the push: every touching cell's
   `FlowingFluid.getFlow` (height differences to the four neighbours, the falling-water turn
   downwards next to solid faces), scaled by the running height while it is below 0.4, averaged,
   times 0.014 for water and 0.0023 (0.007 in ultrawarm dimensions) for lava, raised to 0.0045
   for a resting entity. Then the eye test of the previous tick becomes `isSubmergedInWater`,
   and `updateSwimming` decides swimming from the sprint flag, submersion and the feet cell.
2. **`LocalPlayer.aiStep`**: holding sneak in water sinks by 0.04; a swimming or crawling pose
   changes the sneak slowdown.
3. **`LivingEntity.aiStep`**: negligible velocity, then a held jump swims up by 0.04 (water or
   lava) unless the player stands in fluid no deeper than 0.4, where it is a normal jump.
4. **`Player.travel`**: a swimmer's vertical velocity steers towards its look direction.
5. **`LivingEntity.travel`**: in water 0.02 acceleration and 0.8 drag (0.9 sprinting, 0.96
   with Dolphin's Grace, both blended towards land movement by Depth Strider's
   `water_movement_efficiency`), `getFluidFallingAdjustedMovement` (gravity / 16, the -0.003
   snap), the 0.3 jump out of water next to a free wall; in lava 0.5 drag and gravity / 4.
6. **`Entity.move`** calls `LivingEntity.fall`, which re-runs the water check at the moved
   position when the tick did not start in water: stepping or falling into water gets its push
   in the same tick.

The engine adds the client's hidden fluid state to its search: whether it was swimming (which
also sets the 0.6-high pose), whether its eye was under water a tick ago, and the sprint flag at
`baseTick`, each enumerated when uncertain. Uncertainty comes from exempt ticks, ties between
hypotheses, and the server overwriting the client's own sprint and swimming flags with its
entity metadata. A held jump is tried in mid-air (that is how one swims up). When equally good
hypotheses leave different velocities (pressing into a wall triggers the 0.3 jump-out, not
pressing does not), the other end state is kept and tried if the next tick fails. Ties in
position prefer the ground state the client reports. Older clients behind a protocol translator
have different fluid physics and stay exempt there (`simulation.fluid-physics`). Bubble columns
are simulated since 0.11.0. Newer clients (1.21.2-1.21.4, through ViaVersion) move by slightly
different rules, which the simulator applies when the protocol translator reports such a client
(`Simulator.setModern`, 0.15.0): a jump keeps a larger upward speed, tiny moves are applied, the
client keeps no fall distance of its own, and slime, honey and bubble-column effects come at the end
of the tick (see [research/newer-clients.md](research/newer-clients.md)).

Against real 1.21.1 clients every one of 554 water cells they swam through got the same surface
height and flow vector as the client's own, and holding jump in still water settles at the 0.135
blocks per tick the clients showed ([research/real-clients.md](research/real-clients.md)).

`PredictionEngine` enumerates every hypothesis a legitimate client could have acted on:

- the 9 key combinations and jump;
- sprint, sneak and crouch state around toggles, and forced crouching;
- item use, and sprint-hit slowdowns (worked out from attack strength, target type and
  knockback level);
- knockback and explosion velocity whose transaction window covers the tick, plus skipped idle
  ticks;
- **entity pushes** (`Entity.push`): every player whose hitbox may intersect ours pushes us away
  from its centre by `0.05 * d / sqrt(m) * min(1, 1/sqrt(m))` per application. Our own `aiStep`
  and the other player's both apply it. Candidate positions are both interpolation bounds of this
  tick and the previous one, plus the point between them closest to us (a player brushing past
  can overlap in between while both bounds are outside the box). A push only enters the search when the tick is otherwise unexplained, then the
  whole search reruns with each candidate in the start velocity. Before 0.3.0 any player within
  0.65 blocks bought 0.1 b/t of tolerance in every direction, which "collide" speed modes
  exploited. Since 0.14.0 living mobs are pushers too (on the client every living entity's `aiStep`
  pushes the players its box overlaps; bats, armor stands, parrots, vexes and the ender dragon never
  do), with their own box sizes;
- every possible server-state version and sprint-modifier state;
- old and new block states around pending block changes and unacknowledged predictions;
- cobweb contact under the vanilla and the pre-1.13 (0.001) tolerance;
- gliding or not around elytra starts and stops in flight, both poses, and 0..n rocket boosts
  while a rocket spawned at the player may still be alive on the client.

It takes the hypothesis closest to the reported position. A vanilla client matches to floating
point. Unit tests run thousands of random-input ticks over slabs, walls, ice, cobwebs, berry
bushes, low ceilings, honey walls and elytra glides with rockets, with a worst offset below 1e-9.

**Packets without a position** (rotation-only or status-only) are verified too. Vanilla's
`sendPosition` omits the position only while the player is within 2e-4 of the last position it
sent, so the stillest legal hypothesis must stay inside that bound. A status packet in a tick
where physics must move the player, such as a NoFall landing, is Simulation/Offset (`no-position`).

When nothing fits, targeted relaxations name the cheat: no mandatory sprint-hit slowdown
(KeepSprint), no item-use slowdown (NoSlow), sprinting without forward input (OmniSprint), a jump
in mid-air (AirJump), no cobweb slowdown (NoWeb), or ignored knockback. The state is re-anchored to
the reported position every tick, so one unexplained tick never cascades. The velocity carried out
of an unexplained tick is an estimate, so small offsets in the three ticks after a violation count
as weak evidence (at most 0.25 VL each).

## Probes (since 0.6.0)

The engine proves that *some* legal input explains a movement. That cannot separate a cheat that
moves legally but decides with information or timing no human has (kill aura, X-ray), and a cheat
can ride whatever tolerance or uncertainty the engine has to accept. The probes in
`dev.augur.probe` add randomized experiments
([research/beyond-simulation.md](research/beyond-simulation.md)):

- **`AimProbe`** (outbound, per viewer; by default only for viewers another aim or combat check
  has alerted on): rewrites the relative-move and teleport packets of the viewer's combat opponent so the client renders it shifted sideways by a fresh random sign every
  4-7 ticks. Offsets are multiples of 1/4096, so relative moves stay exact on the client's grid.
  `TrackedEntity` records the offset with every snapshot and interpolates it alongside the
  position, so it knows both the rendered view and the view without the probe (interpolation is
  linear). Each coin is logged with the last transaction sent before the modified packet.
- **`ProbeAim`** arms a coin at the later of its transaction answer and its send time; the next two
  movement packets are the window. It scores the rotation against the unshifted bearing and feeds
  a betting martingale (`util/BettingMartingale`).
- **`OreProbe`** maintains decoys in Augur's replica of the client's world every 40 ticks for the
  chunks around the player, sends the chosen 10% as block changes (which pass through Augur's own
  outbound handler like any server change), turns them back on a dig start within one block or
  when a server change would expose them (deferred to the next movement packet when it happens
  inside the outbound handler), and drops them with their chunk.
- **`ProbeOre`** scores every reached decoy with a likelihood-ratio CUSUM.
- **`DecoyProbe`** (0.10.0) and **`GhostProbe`** (0.14.0) send fake players that exist only on one
  client (`sendPacketSilently`, so Augur's own outbound handler never tracks them; entity ids from
  the server's own counter, attacks on them cancelled in `PacketHandler`). The decoy stands behind
  the player; the ghost stands in front, invisible, sent as one bundle (tab entry, spawn,
  invisibility flag) so the client handles it in a single task. Both start rounds on the player's
  netty thread at a movement packet, never at the same time, and finish at a movement packet or a
  ping answer; `ProbeDecoy`, `ProbeLag` and `ProbeGhost` bet on the rounds. While a ghost may exist
  on the client, `PlayerData.fillPushes` adds it as a push candidate.

Two checks read the engine's output beyond the offset: **Simulation/Drift** (the direction of
sub-threshold residuals) and **Input/MoveFix** (the recovered keys against the same tick's
rotation).

See also: [checks](checks.md), [harness](harness.md), [limitations](limitations.md).

## Guard (since 0.9.0)

Checks score evidence and alert; they never change what the server does. The Guard layer
(`dev.augur.guard.Guard`, one instance per player) is the exception: while a packet is being
handled on the netty thread, a check or `PlayerData` may *request* that this one packet be refused
(an attack after a fake fall, beyond any possible reach or on an entity the client cannot know, a
block break finished too early, an attack over the click cap). `PacketHandler.applyGuard` then
cancels the PacketEvents event before the server sees the packet; for a refused dig STOP it also
acknowledges the dig's sequence to the client, which undoes the client's predicted break. The
verdict is cleared at the start of every inbound packet, so a request made outside packet handling
(a main-thread relay) can never refuse the next packet. Each refusal is written to the alert file
as a `"event":"guard"` line; the harness counts a legit session with any refusal as failed.
