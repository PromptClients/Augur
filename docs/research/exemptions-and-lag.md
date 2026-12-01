# Exempt environments and fake lag (round 12, 0.11.0)

Two kinds of gap: places where the movement engine did not look at all, and a cheat that looks like a
bad network.

## The exemption surface

The engine exempts a tick (follows the client, checks nothing) when the start box is near something
it does not model. Up to 0.10.0 that list held powder snow, scaffolding, bubble columns and every
"dynamic" block state, and the test was generous: any such block within about 0.7 blocks of the
player's box (the touch region grows with speed) exempted the whole tick.

"Dynamic" meant a block whose shape the table could not reproduce from position 0,0,0: shulker
boxes, moving pistons, and every state with a random render offset (`hasOffsetFunction`). The last
group is large and everywhere: short grass, ferns, every small flower, tall grass and the tall
flowers, bamboo, pointed dripstone, hanging roots, small dripleaf, nether sprouts and roots. The
harness world is a superflat with no plants, so no bot or real client had ever stood in grass.

A meadow arena (short grass, ferns and flowers on the floor) showed it at once, on the 0.10.0 build:

| profile (50 ms) | 0.10.0 time to flag | 0.11.0 |
|---|---|---|
| `speed` (8% faster, flat floor) | 1.0 s | 1.0 s |
| `speed_meadow` (the same, among plants) | 32.5 s (only when it wandered off the plants) | 0.7 s |
| `fly_meadow` | 2.4 s (only above the plants' reach) | 1.6 s |

and a legit bot in the meadow drew a Simulation alert, because knockback that arrived during an
exempt tick was dropped before the next simulated one.

## Exact render offsets

The offset is a pure function of the position (`Mth.getSeed(x, 0, z)`, the block's maximum
horizontal and vertical offset, XZ or XYZ). The loader reproduces it and checks it against the
running server's own `getOffset` and shapes at 13 spread positions per state before trusting it.
Two things the check caught:

- `getMaxHorizontalOffset`/`getMaxVerticalOffset` are protected on 1.21.1 (the first build fell back
  to the default table: every block dynamic, every tick exempt);
- the offset does not move every shape: short grass and ferns keep their outline in place, flowers
  move theirs. Each state records which shapes move.

All 126 offset states are reproduced; the 114 left dynamic are shulker boxes and moving pistons.

## Context-dependent shapes

Scaffolding and powder snow have no fixed collision: the shape depends on the colliding entity.

- Scaffolding: the stable shape (top slab and legs) when the entity's feet are above the block
  (`bottom > y + 1 - 1e-5`) and it is not descending (the shift key); the bottom slab of an
  unsupported bottom scaffolding when the feet are above the block below; nothing otherwise.
- Powder snow: a 0.9-high box after a fall of more than 2.5 blocks; the full block for an entity in
  leather boots above it and not descending; nothing otherwise.

The block table stores no collision for these states, and the collision space adds the right boxes
for the context of each move (feet height before the move, then after it for the supporting block).
A trap: the loader reads shapes with vanilla's empty collision context, whose `isAbove` returns its
`canAscend` argument, so scaffolding's recorded shape was the full stable shape. Real clients walked
into the ghost legs of every scaffolding column at ground level until that was removed.

Powder snow also slows (0.9/1.5/0.9, only while the feet block is powder snow), lets an entity in
leather boots climb (0.2) and freezes: the client recomputes a movement-speed modifier from its
synced frozen ticks after every travel. The engine tries every frozen-ticks value the server had
during the last round trip, and none.

Bubble columns push the velocity once per overlapped cell after the move, in x, y, z order:
`min(1.8, vy + 0.1)` / `max(-0.9, vy - 0.03)` under air, `min(0.7, vy + 0.06)` / `max(-0.3, vy - 0.03)`
inside. Magma drags down, soul sand pushes up.

## What real clients taught the engine

Four vanilla clients (two in leather boots, one swimming) teleported through the features every 7 s.
The first runs drew alerts; each one was a real gap:

- **Jump delay.** Holding jump on the ground during the 10-tick jump delay does not jump but still
  sets the 0.2 climb at the end of the tick. The "held jump is invisible" alternative was only
  allowed in the air; a client walking into scaffolding with jump held climbed the next tick.
- **Too few remembered end states.** When several inputs explain a tick with different end
  velocities, the engine keeps them for the next tick. Two were not enough: sneaking on a
  scaffolding bridge cuts every input's movement to zero (nothing is below a descending player), so
  all nine key combinations fit. And a swimmer teleported into a bubble shaft fits both its 0.6-high
  swimming box and a standing box (bubble pushes come after the move), which overlap two and three
  bubble cells: near fits from the standing box filled the list first. Now up to six per box height,
  near-exact fits only, with a hypothesis budget.
- **Ambiguous first ticks after a teleport.** A still tick is explained by a zero velocity in the
  air and by resting on the ground; the two part ways on the next tick. The grace ticks after a
  teleport now keep both.
- **Stuck multipliers survive teleports.** The multiplier the last tick in powder snow (or a cobweb)
  set is consumed by the next move, wherever the player was teleported to. A client teleported out
  of the powder pit moved 0.9x and stopped dead.

The last run: 23,057 movement packets from the four clients, none over the threshold, no exempt
tick other than teleports and the grace after them.

## Fake lag

Fake-lag modules hold everything the client sends while an enemy is close, then release it at
once, so opponents see and hit an old position. LiquidBounce's documented FakeLag (GPL, read for the
concept only) queues every outgoing packet, the answers to the server's pings included, while an
enemy is 2-5 blocks away and the held position is not closer to it, for 300-600 ms with 250 ms of
recoil, and flushes on attacks, block actions, knockback and damage.

To the server that is a lag spike. The difference is causal: a network does not know where an
entity the player cannot see stands. Probe/Lag uses Probe/Decoy's rounds: every other player round
(every round for a player whose answer came 250 ms late with someone within 6 blocks) is a lag
round, run only while no real player is within 6.5 blocks (a real enemy in range would trigger the
module by itself). After all four candidate spots pass the spot test, a second coin puts the decoy
near (3.0-3.8 blocks) or far (7-8.5 blocks), and it stays until the client answered ten per-tick
pings. The response is the largest excess of those answers' round trips over the player's median
before the round, counted from 80 ms (so sub-millisecond rendering differences between a near and a
far model cannot leak in). `x = (near ? 1 : -1) * clip((excess - 80) / 300, 0, 1)` has mean zero
under the null, and an aGRAPA betting martingale alerts at 10^6.

Unit tests: a client that holds 300-600 ms whenever a decoy is within 5 blocks is caught after about
26 near rounds; clients on a network that stalls 200-900 ms on 3% of ticks never were, and with
alpha 0.05 none of 120 such sessions alarmed. The harness bot `fakelag` mirrors the documented
mode; its own packet bursts also stall the Node process all bots share, which other checks notice.
No open-source client with this module has a 1.21.1 build (LiquidBounce publishes none for 1.21.1;
a closed-source 1.21.1 client lists FakeLag, which is outside what this project runs).
