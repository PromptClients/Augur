# Devlog

How Augur got built, round by round: what was tried, what broke, and what the numbers said. The
[changelog](../CHANGELOG.md) lists the changes; this file explains them.

## Round 3: 2026-11-27, "how do real clients bypass anticheats?" (v0.3.0)

**Goal.** Find out how real cheat clients get past prediction anticheats, make Augur catch those
techniques, and check the statistical checks against real players instead of only bots.

**Vape first.** Both Vape samples were analysed statically with REA, without running them.
- **V4** is a launcher that downloads its client after login and injects it.
- **Lite** is wrapped in Themida: encrypted sections, one decoy import per DLL, generated decoy
  resources.

Neither file contains anything a server could match on, and getting the payload means running
untrusted, licensed software, so that path stopped there. ([vape.md](research/vape.md))

**Open-source clients were the gold mine.** LiquidBounce, Meteor, ThunderHack and FDPClient name
their bypass modes after the anticheat they beat ("Grim-2.3.71"), and the comments often say
why. Augur shares Grim's architecture, so every Grim bypass was tested against Augur. Twelve of
them beat or weakened Augur 0.2.0:

- **"Collide" speed** adds 0.08 b/t near other players. Augur tolerated 0.1 b/t in *any*
  direction near players, so this passed. The fix replaced the tolerance with vanilla's
  `Entity.push`, read from the server jar's bytecode: away from the other player, at most ~0.07
  per application, applied by both players' `aiStep`. A first version computed the push from the
  *new* position instead of the start-of-tick position, and the unit test caught it. A legit bot
  that fights body to body (`legit_crowd`) gets real vanilla pushes and stays clean. The first
  full run still flagged two legit opponents, and legit Simulation offsets had doubled. The cause
  was players *brushing past* each other: both of Augur's interpolation bounds were outside the
  0.6 overlap while the client's real view between them overlapped. Adding the segment's closest
  point as a candidate brought the offsets back to the 0.2.0 level.
- **NoSlow "re-use"** re-sends USE_ITEM every two ticks. Each one restarted Augur's item-use
  clock, so NoSlow never became certain. **NoSlow "slot switch"** spams slot changes during an
  *offhand* use. Augur ended the use on any slot change, but vanilla only ends main-hand uses.
  Both are fixed, and both are now also flagged directly: vanilla can't start a use while one
  runs, and never sends three slot changes per tick.
- **NoFall "status"** turns the landing packet into a status-only packet. Augur exempted every
  packet without a position. Vanilla only omits the position below 2e-4 of movement, so that's
  now a constraint the engine checks.
- **"Dig" tricks**: STOP_DESTROY_BLOCK at the feet after cancelling knockback; START+ABORT+STOP
  on cobwebs; a lone STOP to instantly re-break a re-placed block (the vanilla server never
  clears `destroyPos`); ABORTs for unrelated blocks. One over-approximated model of the client's
  dig state catches all of them deterministically. It also stops Augur from believing the client
  broke a web it never could have.
- **Elytra fly spam** sends START_FALL_FLYING every tick without an elytra. Augur granted glide
  physics for it. Now that needs a possible elytra, and the packet itself is checked: a jump-key
  edge, airborne, with an elytra.
- **TickBase** banks ticks at 0.9× and spends them in a burst. The long-run rate is exactly 1.0×,
  invisible to Timer/Clock by design. The new Timer/Balance compares ticks with answer
  *arrival* times. Its first version flagged 7 legit bots: single delayed answers looked like
  deficits. A running median over 5 answers fixed that. Then a unit test of a real vanilla
  300 ms freeze failed, which disproved the assumption that stalls cancel through the RTT. Vanilla
  answers the queued pings first and only then runs its catch-up ticks, so the balance jumps right
  after the batch. The harness bots never showed it, because Node runs its timers before reading
  sockets (the opposite order). A stall leaves a fingerprint, a batch of answers with no ticks
  between them. A first fix gave each batched answer a tick of allowance for the next second,
  and the full run promptly missed TickBase: its skipped ticks plus network bunching earned the
  bot its own allowance. The final rule credits catch-up only in the interval *right after* a
  batch, which is exactly where vanilla puts it.
- **Close-swap InventoryMove** closes the inventory right after every click, so "click…close"
  windows are empty. Inventory/Instant flags a screen open for under one tick while the keys
  stay held.

**Real players.** OpenAI's VPT dataset has real players' per-tick client rotations and raw mouse
counts: 8.2 hours were replayed through the rotation checks with every tick judged as combat.
- **Sensitivity grid**: recovered the true setting 97.7% of the time.
- **Alerts**: zero.
- **Behaviour bots don't have**: 11% of fast turns have exactly zero pitch change; boats turn
  their rider at a perfectly constant rate. Neither is covered by the bot models.
- **A bug the bots missed**: BadPackets/DuplicateRotation fired on the first rotation of every
  session. ([human-data.md](research/human-data.md))

**Last calibration pass.** The first full run with every fix in caught all 114 cheat sessions
within 30 s, but two legit sessions alerted, both on tails of 0.2.0 checks.
- **Aim/Smooth in water.** A legit bot in water showed a large same-tick "response" with a
  *negative* response at 200 ms. Real tracking always responds at 200 ms, so that is now required. The next run turned up a
  legit falling bot whose lag-0 response was cancelled one tick later. An assist re-aims every
  tick, so its response persists, and that is required too.
- **Crystal aura.** One session placed only two crystals. Both were proven ID predictions, but
  VL decayed just short of the 2.0 alert. Two proofs now alert (1.75).
- **Backtrack.** Four attacks arrived in the same millisecond after the bot process stalled, all
  aimed at one frozen view. Catch-up bursts now count once.

**Numbers.**
- **Cheat sessions**: 114/114 caught within 30 s on both seeds.
- **Legit sessions**: 0/192 flagged on seed 9001 and 1/192 on seed 1337. That one is a bot moving
  through a block face its world copy apparently lacked.
- **Slow cases**: the strong aim assist went from up to 41 s to 17–23 s.
- **Effort**: six full runs on seed 1337 to get there.

**What didn't work.** LiquidBounce's "human" clicker (independent log-normal intervals) does
differ from the bots' human clicker, but there's no real PvP click data to set a safe line, so
AutoClicker was left alone and the profile is documented as undetected. The Aim/Smooth "early
response" verdict flagged a legit falling bot at the first cutoff (0.65). It now also needs a
real same-tick component.

## Round 2: 2026-11-27, transaction-ordered invariants (v0.2.0)

**Goal.** Cover a long cheat list without thresholds wherever possible.

Facts the client provably could or could not know, from where its ping answers sit in the
packet stream:
- **Attacking an entity before seeing its spawn** catches crystal ID prediction.
- **Holding pings while answering keepalives** catches ping spoof and transaction disablers.
- **Clicking a container before it could have opened.**

Same-tick packet order became its own check family (SprintReset/Order, AutoBlock, Place/Multi).
It only flags when the prediction engine proves the segment is one tick. The engine learned
cobwebs, berry bushes, honey, the exact water boundary (Jesus), forced crouching and elytra with
rockets.

**The embarrassing bug.** RCON `fill`/`setblock` on unloaded chunks fails silently. The harness
built its arenas before the bots arrived, so only the first arena ever had obstacles, and round
1's "obstacle" results were mostly on flat ground. Arenas are now built after the chunks load,
and failures are logged.

**Numbers.** 81/81 cheat sessions caught on both seeds, 0/147 legit flagged. Two seed-9001
detections took longer than 30 s (strong aim assist 40.6 s, fastplace 37.5 s), and round 3
fixed both.

## Round 1: 2026-11-26, the engine (v0.1.0)

**Goal.** An original prediction anticheat, not a Grim copy.

- **The engine.** Vigil became Augur. The core is a movement engine that reproduces vanilla 1.21.1
  to 1e-9: the 65,536-entry sine table, float friction, `collideX` epsilons, the 1.21 step-up
  algorithm (Paper's server still uses the old one).
- **Hypotheses.** It searches every input a player could have pressed, under every server-state
  version the client could have seen, with transaction-tagged uncertainty.
- **First checks.** 47 checks on top.
- **The harness.** Mineflayer bots driven in vanilla tick order, with exact float rotations from
  the mouse pipeline and a FIFO latency proxy. Prismarine physics differ from vanilla (Math.sin,
  collision order), so the engine's tolerance is bot-calibrated at 0.003.

**Numbers.** 45/45 cheat sessions, 0/63 legit flagged. One 47 s detection (strong aim assist).
