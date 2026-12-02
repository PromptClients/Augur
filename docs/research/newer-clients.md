# Newer clients through ViaVersion, and new addons (round 16, 0.15.0)

Augur runs on Paper 1.21.1. Real servers on 1.21.1 almost always run ViaVersion so that players on
newer game versions can join, and up to 0.14.0 every such player was judged with 1.21.1 movement
physics: "no newer client has been tested, so a movement change in a later version would show as
false positives" (limitations, 0.14.0). Round 16 measured that for the first time with real
vanilla 1.21.4 clients, found what changed in the client's movement code from 1.21.2 on, and
models it. It also tested three new open-source addons in Windows Sandbox.

## Setup

- **ViaVersion on the harness server.** `run_tests.py` can install ViaVersion 5.12.3 (the official
  GitHub release, pinned by the SHA-256 digest GitHub publishes for the asset); `real_clients.py
  --mc-version 1.21.4` installs it and launches 1.21.4 clients, which join the 1.21.1 server through
  it as they would on a real server. Without the option nothing changes (ViaVersion is removed).
- **The input driver per game version.** The driver mod (`client/driver`) builds for another game
  version with `gradlew build -Pmc=1.21.4`: the same source with a small `Compat` class per version
  for the three calls whose names changed (the teleport packet's accessors, `isFallFlying` ->
  `isGliding`, a packet's type name). Each version has its own build directory.
- **The decompiled clients.** Fabric Loom's `genSources` gave Yarn-named sources of both clients;
  every method on the movement path was diffed (`LivingEntity.travel/aiStep/jumpFromGround`,
  `Entity.move/tickBlockCollision`, `Player.travel`, `LocalPlayer.tick/aiStep/sendPosition`,
  `KeyboardInput`, the block callbacks of slime, honey and bubble columns, the input handling of
  `Minecraft`). Vanilla code was read to be reproduced, as for 1.21.1; no anticheat code was copied.

## What changed for the player's movement in 1.21.2-1.21.4

| change (1.21.2) | effect on prediction |
|---|---|
| `jumpFromGround` sets the vertical speed to `max(jumpPower, vy)` instead of `jumpPower` | a jump on a tick that already moves up faster (an explosion's or a mace's launch on a grounded tick) keeps the faster speed |
| `Entity.move` also applies a tiny move (below 1e-7 squared) that collisions did not shorten | the last ticks of a slow-down move a little further |
| `Entity.move` no longer calls `fall` for players: the client never accumulates the local player's fall distance (the server still does, from the movement packets) | powder snow never shows its "falling" shape to a 1.21.2+ client (a fall onto it sinks in), the sneak edge test always runs with a fall distance of 0, and there is no water check at the moved position (stepping into flowing water gets its push one tick later) |
| block effects moved from the end of `Entity.move` to `Entity.tickBlockCollision` at the end of `LivingEntity.aiStep`, after travel's friction and gravity | a slime block's slowdown is computed from the speed after gravity (0.4157x instead of 0.4x on walking ticks); a bubble column's push is not damped by water drag in the same tick; honey slides undo and redo gravity and drag themselves, so they come out the same |
| the cells those effects come from: the end-of-tick box shrunk by 1e-5 (1e-7 before), x fastest, and for a move of a block or more also every cell along the path (`BlockView.collectCollisionsBetween`) | the same cells at walking speed; elytra and riptide moves can touch cells between their ends |
| the shift key is sent from `LocalPlayer.tick` right after the player ticks, before `sendPosition` sends the sprint state | in a tick, shift now comes before sprint: SprintReset/Order flagged it as a packet sprint-reset |
| sprinting stops while using an item or sneaking (`shouldStopSprinting`), and cannot start while sneaking | only stricter; the engine follows the client's sprint packets, so nothing to change for false positives |

Travel in air, on the ground, in water and lava and while gliding, rocket boosts, the attack
slowdown, input handling order (`handleKeybinds`) and fluid pushes are the same. 1.21.4 also
renders invisible entities exactly as 1.21.1 does (no model, name tag, shadow, cape or debug
hitbox), so Probe/Ghost's assumption holds for these clients.

The engine applies these rules when PacketEvents reports a client at 1.21.2 or newer
(`PlayerData.modernClient`), in `Simulator` (`setModern`) and in the cobweb/berry/powder-snow
multiplier search (the 1e-5 inset); SprintReset/Order expects the newer order for those clients.
`ModernClientTest` checks each rule both ways: a scripted client moving by the newer rules is
predicted exactly when the engine knows its version, and shows offsets under the 1.21.1 rules in
bubble columns, a fall onto powder snow and on slime.

## Before and after, on real clients

Every real-client arena, 240 s per batch with every movement packet's prediction traced
(`--sim-trace`), on the same seed. "Over" counts traced ticks whose offset exceeded the 0.003
threshold; most are single re-anchor tails that never approach an alert.

| arena | 1.21.4, 0.14.0 engine | 1.21.4, 0.15.0 engine | 1.21.1, 0.15.0 engine |
|---|---|---|---|
| duel (2) | clean; 2 over / 11,288 | clean; 0 / 11,278 | clean; 0 / 11,412 |
| environment: bubble columns, powder snow, slime, honey, scaffolding, plants (4) | **4/4 alerted** (Simulation/Offset 16-249 alerts each, GroundSpoof); 523 over / 20,166 | clean; 2 / 20,374 | clean; 10 / 20,452 |
| swim: still water, a stream, a waterfall, Depth Strider, Dolphin's Grace (4) | clean; 31 / 23,874 | clean; 2 / 23,412 | clean; 4 / 23,442 |
| Ely Bounce (2) | clean; 8 / 9,647 | clean; 12 / 9,556 before the two elytra fixes below, 1 / 9,000 after (the first jump after joining) | clean; 1 / 9,584, 1 / 8,994 after (the first jump after joining) |
| crawl (2) | clean; 3 / 9,856 | clean; 2 / 9,877 | clean; 6 / 9,869 |
| solid: trapdoor ladders, shulker boxes, boats (4) | clean; 10 / 23,460 | clean; 2 / 23,194 | clean; 2 / 22,985 |
| mobs: animal pen, villager hall (4) | clean; 3 / 20,255 | clean; 5 / 20,259 | clean; 0 / 20,322 |
| crystal (2) | clean; 5 / 10,267 | clean; 1 / 10,466 | clean; 0 / 9,820 |
| mace (2) | clean; 1 / 10,863 | clean; 3 / 10,972 | clean; 1 / 10,820 |
| riptide in rain (3) | **1 alert** (SprintReset/Order, shift before sprint); 3 / 15,066 | clean; 4 / 15,117 | clean; 5 / 15,040 |
| replayed VPT players (4) | clean; 1 / 15,410 | clean; 1 / 15,414 | (not run) |
| **total** | **5 of 33 clients alerted**; 590 over / 170,152 (0.35%) | **0 of 33**; 34 / 169,919 (0.020%) | **0 of 29**; 29 / 153,746 (0.019%) |

An earlier 90 s run of two 1.21.4 wanderers had no alert but two SprintReset/Order violations each,
the first sign of the packet order. With the 0.15.0 engine the newer clients sit at the 1.21.1 rate.
The largest 1.21.1 tails are older classes this round did not touch: a water column against a wall
where the engine expected the 0.3 jump out of the water (0.47 once), and a riptide release whose
boost the engine did not allow at the edge of the rain (3.04 once).

### Two elytra details the newer clients exposed (both versions)

The Ely Bounce clients (sprint-jump, open the elytra in the air, land, repeat) were the only
1.21.4 scenario still over the 1.21.1 rate after the changes above (12 ticks over the threshold in
9,556, against 1 in 7,544 for 1.21.1 clients in round 13). The clients' own traces showed two causes,
both vanilla rules that hold in 1.21.1 too and that 1.21.4 merely hits more often:

- **The fall-flying pose a glide leaves behind slows like a crawl.** When the server clears the
  glide flag, the client walks the next tick still in the FALL_FLYING pose (poses update at the tick
  end), and `LivingEntity.isInSwimmingPose` counts FALL_FLYING without the flag as swimming, so
  `shouldSlowDown` multiplies the input by 0.3 as sneaking does. The engine offered that 0.6-high box
  only unslowed (right for the riptide spin pose, not for this). 1.21.2+ clients also stop sprinting
  on that tick (`shouldStopSprinting`), so their landing jump loses its sprint boost and the forward
  push is exactly 0.1 x 0.3 x 0.98 = 0.0294, the offset every one of those ticks showed.
- **A flags echo can cancel a glide start for one tick.** Because that landing tick stops sprinting,
  a 1.21.4 client restarts sprinting right before it opens the elytra. The server echoes the
  player's own flags byte (sprint on, glide off) and the client, which set its glide flag in the
  meantime, processes the echo afterwards: the flag is cleared for one tick (one walking tick in the
  gliding pose, a STOP_SPRINTING) until the server's answer to the start sets it again. Augur tracked
  pending clears only for echoes sent while it knew the client glided; an echo sent before the start
  arrived, and not yet processed by the client when it started, is now a pending clear too (glide or
  walk until it resolves).

## Not covered: 1.21.5 and newer

Clients from 1.21.5 on were not run. Another open-source prediction anticheat keeps version branches
for them in the input vector, collision epsilons, the trigonometry tables, velocity packet precision,
entity interpolation (which reach checks depend on), teleports and block breaking, so they very likely
move differently again; until they are modelled, a server should expect false positives from
1.21.5+ clients. Through ViaVersion Augur sees the translated 1.21.1 packets, so the 1.21.2+
`PLAYER_INPUT` (the client's movement keys) and `CLIENT_TICK_END` packets are not available to it.
A client that uses a protocol translator of its own (ViaFabricPlus) to connect as an older version
reports that version and is judged by its physics.

## New addons in Windows Sandbox

A scraped index of 940 open-source Meteor addons (the community's addon list, read as data) gave
the 1.21.1 addons with combat or movement modules; most active addons now target 1.21.8, 1.21.11 or
26.x, and several "free client" repositories in the same searches were lures (no source, archive
downloads) and were left alone. Three were taken, each an official GitHub release pinned by the
SHA-256 digest GitHub publishes, downloaded inside the networked fetch VM and kept on the host only
as a sealed vault (`thirdparty/fetch-r16.json`):

| addon | licence | audit | notes |
|---|---|---|---|
| [meteor_tianyi](https://github.com/JHRASD/meteor_tianyi) 0.1.0 | CC0-1.0 | no network code, no hosts | 34 classes; the jar was built after its tag, every class has public source on the default branch (the authors say it was written with AI assistants); module names are in Chinese |
| [CapyAddon](https://github.com/CapyKing10/CapyAddon) 1.0.7 | none stated | a "Discord" command that only prints an invite, a generic webhook sender for a user-set URL, Base64 of integer lists | 68 classes, one to one with the tag |
| [PathSeeker](https://github.com/FaxHack/PathSeeker) 1.0.8 | Apache-2.0 | an update check, a 2b2t API lookup, webhook URLs as user settings | 47 classes, one to one with the tag; travel and exploration modules, needs Baritone |

Results (Meteor 0.5.8, default settings unless noted, 300 s, each fighting client against a
vanilla opponent, the others alone with two vanilla wanderers):

| client, module | first alert (s after the module went on) | what it does |
|---|---|---|
| tianyi KillAura+ (自动攻击专业版) | Reach/A 21.0 (also Simulation/Offset, Backtrack/Stale, Aim/Sensitivity, Timer) | attacks from beyond reach and holds the reported position still while moving |
| tianyi primed-crit-spoof | Timer/Drift 43.9 (Simulation/Offset alerts too) | after a first jump, two position packets 0.00042 down and back before an attack, every 10 s |
| tianyi Criticals+++ and SmartCriticals | Simulation/Offset 1.1 | the classic 0.0625 hop packets |
| tianyi hover (智能悬浮) | GroundSpoof/NoGround 1.8, Simulation/Offset | zero vertical speed in the air |
| tianyi ElytraDurabilityFreeze (鞘翅无限耐久) | BadPackets/FallFlying 0.7 | START_FALL_FLYING every 2 ticks so the server toggles gliding off and on |
| tianyi WeaponSwapAttack (附魔秒切) | PacketOrder/Post 1.7 (288 alerts, 240 s retest; the first run gave it an axe and it only reported that it found no mace) | swaps to the mace for the hit after the tick's movement packet |
| CapyAddon HitboxDesync, toggled 24 times | Simulation/Offset 2.0 | each toggle snaps the player to a block edge in one tick |
| CapyAddon AutoBurrow | none: never acts | the release's tick handler has no event annotation, so it is never called |
| PathSeeker ElytraFlyPlusPlus (bounce, motion-y boost) | not run | the client crashed at start: PathSeeker needs Baritone's API build, the store has the standalone build |

The vanilla opponents and wanderers beside them were clean. The sandbox monitor rated the
PathSeeker client "malicious-looking" for a DLL written to the temp folder: Baritone's own elytra
pathfinding native (`nether_pathfinder`), extracted by Baritone during its start-up before PathSeeker
initialised (the log shows the order); nothing else came from it. Every other addon client's only
new behaviour against the vanilla clients of its VM was Meteor's own lookup of meteorclient.com
("phones home", refused by the VM's fake internet) and a JDK imaging DLL.

A single HitboxDesync snap stays below an alert on its own, by design: one unexplained move scores
one third of Simulation/Offset's alert level, because real clients show rare engine misses of up to
0.15 blocks. Its effect is a position up to half a block off for one tick; repeated, it is caught.
