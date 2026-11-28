# Real clients: vanilla and open-source cheat clients against Augur

Until 0.3.0 every session in the harness was a Mineflayer bot. Bots are close to vanilla but not
the same program: prismarine physics, their own packet order, their own handling of teleports and
chunk loading. Round 4 adds real Minecraft 1.21.1 clients to the test bench, running headless on
the same machine as the test server, and drives them with recorded or scripted input. Real
vanilla showed seven classes of false positives the bots never could, and two open-source cheat
clients gave a detection table for real modules.

## The real-client runner

`test-harness/real_clients.py` starts the harness's Paper server and any number of clients:

- **The game.** Fabric 1.21.1 launched by [HeadlessMC](https://github.com/headlesshq/headlessmc)
  2.10.0 (`-lwjgl`: LWJGL calls are stubbed, nothing renders), offline accounts, one HeadlessMC
  working directory per client. Everything is downloaded from Mojang and Fabric by the launcher.
- **The input driver** (`test-harness/client/driver`, a small Fabric mod) presses keys and moves
  the mouse the way hardware does. Key states are set before vanilla reads them, clicks are
  `timesPressed` increments, and mouse movement is whole sensor counts fed into the real mouse
  pipeline (`Mouse.cursorDeltaX/Y`, scaled by the sensitivity option). It sends no packets of its
  own and refuses to drive anything unless the server is a loopback address. Modes:
  - `replay`: inputs recorded from real players (VPT): keys, raw mouse counts, clicks, hotbar;
  - `fight`: a duel with a human-like hand (reaction 150–250 ms, partial correction per tick,
    tremor, the recorded players' click timing);
  - `wander`: random walking, sprinting, jumping, sneaking and turning on an obstacle course
    (stairs, slabs, a ladder, steps, a gap);
  - `approach`, `clickonly`, `aimonly`: parts of `fight`, to leave aim or clicks to a third-party
    module.
- **Ground truth.** The driver writes every packet the client sends and every teleport, velocity,
  block update and ping it applies, with timestamps and per-tick state
  (`results/real-clients/<name>.trace`). With `--sim-trace` Augur logs its own prediction for every
  movement packet; `analyze_real_clients.py` lines the two up around each violation.
- **Teleports.** Every 20 s each client is teleported (relative, absolute position, absolute
  position and rotation), because plugins do that constantly on real servers.

```bash
cd test-harness
python real_clients.py --accept-eula --scenario duel,wander,crowd,replay --duration 180
python real_clients.py --accept-eula --scenario "" --third-party thirdparty/wurst-combat.json
```

Twelve clients plus the server overload a 16-thread machine (see Timer/Balance below); runs use
eight at most.

## What real vanilla exposed

All seven classes are fixed in 0.4.0, each with a regression test that reproduces the client trace
with the vanilla-exact simulator standing in for the client. Before the fixes the tests reproduce
the real offsets to four digits (0.0353 vs 0.03527, 0.26760 vs 0.2676).

| what happened | why it flagged | fix |
|---|---|---|
| The player turned after its last movement packet, then got teleported | Vanilla answers a teleport with its new rotation, but its next packet compares with the last *regular* packet, so it repeats that rotation: BadPackets/DuplicateRotation | After a teleport answer, duplicates are judged against the last regular rotation |
| Teleported while sprinting | A teleport zeroes velocity but leaves `onGround` alone; the next tick still accelerates on the ground, and its zero vertical movement then leaves the player airborne for one tick of air friction. Augur took `onGround=false` from the answer: Simulation/Offset 0.035 | Keep the previous ground state; also try the other one in the first tick |
| Relative teleports (`/tp ~ ~ ~`, many plugins) | Relative axes keep the client's velocity; Augur zeroed it | Velocity kept per relative axis (the teleport packet's flags) |
| Falling into a ladder with jump held | Jump made no difference that tick, but `travel` then set the 0.2 climb from the new position, for the next tick. Augur kept the first tied hypothesis (no jump): Simulation/Offset 0.268 | A hidden start state: the next tick may start from the climb |
| Eight players teleported onto one spot | Every overlapping player pushes, twice per tick (both aiSteps); the pushes add up. Augur tried each pusher's candidates alone | Summed most-likely pushes first; for crowds whose rendered positions are uncertain, the needed push clamped to the bounds of the summed pushes |
| Building while standing still | An idle player sends no movement packet in the placement tick; by the next one (up to a second later) the server has placed the block, which then sits in front of the old view ray: Place/Rotation "through-block", up to 27 alerts per session | The placement is judged when it arrives, against the world before it |
| An overloaded server (12 clients on one PC) | The netty thread that reads a player's packets also stamps the pings it encodes. When it falls behind, both stamps move together, the RTT hides the backlog, and its drain looks like a burst of banked ticks: Timer/Balance alerts on 11 of 12 clients | Ping times from the main thread's creation of the ping; the RTT spread covers every answer either median used; a 60-move warm-up after joins and teleports |

The traces also confirmed that Augur's own cost is small: in steady state 40–54 µs per movement
packet (worst 1–2 ms), 0.6–0.9% of one core for eight players. The first minute after start-up is
far more expensive (JIT compilation, first chunk parsing: single packets up to 0.8 s), which is
exactly the kind of netty stall the Timer/Balance fix absorbs. `performance-log: true` prints these
numbers every 30 s.

## Open-source cheat clients

Official open-source releases, built from their release tags (`client/build_thirdparty.py`), run
in the same headless client against the localhost server only, with default settings. Each module
played 90–120 s, combat modules against a legit real-client opponent. Every opponent stayed clean.

**Wurst 7.51.2 for 1.21.1** (`v7.51.2-MC1.21.1`):

| module | caught | first alert | time |
|---|---|---|---|
| Killaura | yes | Reach/A (then Aim/Snap, Aim/Sensitivity, Hitbox/Aim, Backtrack/Stale, Simulation/Offset) | 0.9 s |
| KillauraLegit | yes | Reach/A, TriggerBot/Latency | 9.4 s |
| TriggerBot | yes | TriggerBot/Latency | 27.9 s |
| Reach | yes | Reach/A (block reach: Dig/Geometry) | 0.4 s |
| Criticals | yes | GroundSpoof/NoGround (then Simulation/Offset, Timer/Clock) | 10.3 s |
| AntiKnockback | yes | Simulation/Offset, Velocity/Horizontal | 8.7 s |
| Flight | yes | Simulation/Offset | 0.9 s |
| HighJump + NoFall | yes | Simulation/Offset | 0.8 s |
| HighJump + Glide | yes | Simulation/Offset | 1.2 s |
| BunnyHop | yes | Simulation/Offset | 4.7 s |
| SpeedHack | yes | Simulation/Offset | 5.2 s |
| Timer | yes | Timer/Clock, Timer/Balance | 5.8 s |
| Spider | yes | Simulation/Offset | 18.9 s |
| Step (Simple mode) | yes | Simulation/Offset | 42.8 s (the wandering player rarely meets a step) |
| SpeedNuker | yes | FastBreak/Ticks | 0.4 s |
| Nuker | yes | Dig/Sequence | 4.2 s |
| AimAssist | **no** | - | - |
| Step (default Legit mode) | no | - | it only auto-jumps, like vanilla auto-jump |
| FastPlace | no | - | the replayed builder never holds right-click for the 40 ticks FastPlace needs |

**AimAssist** is the interesting miss. It feeds whole *degrees* into the mouse counts, so at
sensitivity 0.5 it closes only ~15% of the error per tick: a low-gain pursuit with no dead time,
every rotation on the sensitivity grid, no snaps. Aim/Smooth fits one regression over all ticks,
and that smeared response looks like a slightly early human (the harness's legit bots already
reach 0.57 on its same-tick term). What does separate it is the dead time after an unpredictable
change. Locked to the target reversing its strafe, a hand's rotation speed has not changed one or
two ticks later; the assist's has. 0.4.0 ships that measurement as **Aim/Reaction**,
*experimental and off by default*: in 150 s of real fights it found only 5–10 clean reversals per
player, and the values so far are

| client | reversals | early response (ticks 0–1) | t |
|---|---|---|---|
| Wurst AimAssist + human aim | 10 | 1.32 | 7.9 |
| Wurst AimAssist alone | 10 | 0.27 | 0.6 |
| four legit real clients | 5–10 each | −0.74 to −0.03 | ≤ −0.07 |

Promising, not calibrated: it needs longer fights and more reversals before it can alert.

**Meteor Client 0.5.8 for 1.21.1** (`v0.5.8`) builds, but does not start headless: its font
pre-initialisation (`Fonts.refresh`) reads fonts through STB, which HeadlessMC's LWJGL stub turns
into no-ops. Testing it needs a real window or a patched renderer; it is left for a later round.

## Limits

- The legit real clients are driven by a model (the `fight` and `wander` modes) or by recorded
  survival input in a different world (`replay`); they are real vanilla clients, not real players.
- Everything ran on one machine without the latency proxy; network jitter between client and
  server was near zero.
- Third-party modules ran at default settings only. Their "bypass" modes for specific anticheats
  were studied in round 3 ([open-source-clients.md](open-source-clients.md)) and are reproduced by
  the bot harness.
