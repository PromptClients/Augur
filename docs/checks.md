# Checks

Augur 0.7.0 registers 76 checks per player (two experimental and off by default: Aim/Reaction, Input/MoveFix). Thresholds live in `anticheat/src/main/resources/config.yml`. Each check states the vanilla behaviour it relies on in its Javadoc.

**Movement (prediction engine)**

| check | what it catches |
|---|---|
| Simulation/Offset | Any movement no legal input explains: speed, fly, step, high jump, strafe, packet criticals, mace fall-distance spoofing, walking on water, swimming, wading and lava movement (water speed, swim fly, Jesus bob modes, ignored knockback in water, since 0.5.0), elytra fly and boost, "collide" speed near players (pushes are modelled exactly), and status or rotation packets in ticks where the player must have moved. Details include a kind label (`speed`, `fly-up`, `vertical`, `criticals`, `velocity`, `jesus`, `elytra`, `no-position`). |
| Simulation/Drift *(0.6.0)* | Tolerance riding: offsets that stay below the engine's per-tick threshold but always point the way the player gains. A one-sided CUSUM sums the residual along the horizontal motion (and upwards while airborne) beyond 0.0002 blocks per tick and flags at 0.03 blocks. Ticks with pushes, knockback, gliding or right after an unexplained tick are left out. A vanilla client's residual is ~1e-9 and has no direction. |
| Input/MoveFix *(0.6.0, experimental, off by default)* | Movement correction for silent rotations: keys re-chosen every tick relative to the sent yaw, which is what lets silent kill auras and scaffolds pass a prediction engine. Where the world direction the player kept and this tick's yaw call for different keys, real players kept their keys: they switched to the re-chosen ones at 5% of such ticks (at most 17% in a session, a CUSUM of 3.5 against the alarm at 13.8). Plus *flicker* (a sector step and straight back on the next tick, both against the yaw): once in 14.7 h of recordings. Off by default because the re-chosen keys follow the camera, which the server never sees: a client whose camera tracks the same target as its silent rotation is not separated (see [research/beyond-simulation.md](research/beyond-simulation.md)). |
| GroundSpoof/NoFall, /NoGround | onGround flag ≠ the ground state the explained move produced. |
| KeepSprint/Slowdown | A charged sprint-hit on a player always slows the vanilla client to 0.6× (client-side `RemotePlayer.hurt` returns true). The held item counts as stable by the slot at each tick's end (0.7.0): vanilla compares the main-hand item once per tick, so a switch away and back before the hit (LiquidBounce's `GrimKeepSprint` disabler) changes nothing. |
| NoSlow/ItemUse | Movement without the 0.2× impulse slowdown while the server confirms an item in use. |
| Sprint/Omni | Sprint acceleration sideways or backwards. |
| Fly/AirJump | Jump impulse while airborne. |
| NoWeb/Stuck | Movement only explained without the cobweb / berry-bush multiplier. |
| Velocity/Horizontal | Knockback scale below 98% (transaction-correlated fit; ticks in cobwebs or gliding are left to the engine). |
| Velocity/JumpReset | Perfect jump-reset rate over 16 standing knockbacks (statistical, see limitations). |
| Timer/Clock | **Transaction-clocked**: tick packets counted *in stream order* between two answered pings, against the server's send times of those pings. Upstream lag and bursts cannot affect it. Windows of 3/8/20/45 s catch blatant timers within seconds and 1.02× timers given time. |
| Timer/Balance | **Tick banking** (TickBase, timer shift): slowing down to save ticks, then spending them in a burst. The long-run rate is 1.0×, so Timer/Clock can't see it. Tick packets between answers are compared with the answers' *arrival* times (send + RTT). A stalled vanilla client answers its queued pings in one batch and then catches up, so the interval right after a batch may carry up to one catch-up tick per batched answer (at most 10, vanilla's limit). A burst anywhere else gets no credit; banking answers on time. The balance is median-smoothed over 5 answers, and a rise must exceed 2.5 ticks and 1.25 + the window's RTT spread. |
| BoatFly/Gravity | An airborne boat (no block, fluid or bubble column near the hull) must gain 0.04 blocks/tick of downward speed; hovering or climbing for 3+ ticks flags. (Live since 0.7.0: before, riding exempted the player and the check with it.) |
| Vehicle/Speed *(0.7.0)* | Ridden mobs (horses, donkeys, mules, skeleton and zombie horses, camels, pigs, striders). The rider's client moves its mount and reports VEHICLE_MOVE; the move of a tick is at most the previous move times the friction after it (`slipperiness * 0.91` on the ground, 0.91 in the air) and the client's 0.98 for a mob it controls, plus the largest input acceleration from the mount's own speed attribute (`speed * 0.216 / slipperiness^3` on the ground, `speed * 0.1` in the air), plus 0.4 times the strength of a horse's jump. Ridden mobs are never pushed. Ground state follows vanilla's onGround (Y collides first; step-ups end at a swept collision top), ambiguous ticks take the larger reading. Also two VEHICLE_MOVEs without the tick's rotation packet between them. Catches EntitySpeed and vehicle timers. |
| Vehicle/Fly *(0.7.0)* | A ridden mob in the air follows gravity and both drags, `(dy - 0.08) * 0.98 * 0.98`; leaving the ground it rises at most by its jump (jump strength x the START_RIDING_JUMP power, horses and camels only, only after that packet), and onto a block by at most its step height. Catches mount fly and high jump. |

**Combat & aim**

| check | what it catches |
|---|---|
| Aim/Smooth | Aim assist and aim lock through reaction latency. *Lock verdict (0.6.0):* a near-complete, highly significant same-tick response (R0 >= 0.8, t >= 10, R0 + R1 >= 0.8) needs no lag-4 response, because a lock leaves nothing to correct 200 ms later (legit players at most R0 0.66 with t 4; the aim-lock bot 0.89-0.98 with t 13-18). Otherwise: the immediate (lag-0) rotation response to target motion. Humans have ~150–250 ms of visuomotor delay; an assist responds in the same tick. A second verdict uses the response within 50 ms (lag 0 + lag 1), because latency smears an assist's response by about a tick. Both verdicts need a positive response at 200 ms too, and the lag-0 verdict a response that persists into lag 1 (an assist re-aims every tick): real tracking has both, coupling and timing artifacts do not. Significance t >= 4 since 0.7.0 (real PvP replays, [research/human-data.md](research/human-data.md)). |
| Aim/Reaction *(experimental, off by default)* | Event-locked dead time: after the target reverses its strafe, a hand's rotation speed is unchanged for 2 ticks (visuomotor delay); an assist that re-aims every tick has already responded, however low its gain. Found with Wurst's AimAssist on a real client; too few clean reversals per minute yet to alert. |
| Aim/Snap | Silent aim in both alignments: a large rotation into the attack that snaps straight back, with an accuracy spike or a GCD break. |
| Aim/Sensitivity, Aim/Linear | Rotations off the recovered mouse-sensitivity grid; zero-pitch sweeps and constant steps. |
| AutoClicker/Distribution | Randomised clickers: no double-clicks or hesitations, platykurtic tick intervals, near-quantisation-floor variance, *and* a stationary tempo: 8 disjoint 50-click windows in a row within 1.6% of each other (recorded players click with only 5-16% spread, but their tempo shifts between combos). |
| TriggerBot/Latency | Crosshair-entry latency of attacks (from the exact view ray per tick) plus the miss-swing rate. Humans react in 3–5 ticks or spam at air; a trigger fires in 0–1 ticks and never misses. |
| Reach/A | Transaction-compensated interpolated-hitbox ray trace, > 3.00 + 0.05. |
| Hitbox/Aim | No possible view ray (exact tick rotation, eye on the interpolation segment) intersects any hitbox the client could have been rendering. |
| Backtrack/Stale | The attack misses every acknowledged hitbox but hits a *few snapshots older* one: the client delayed entity updates while still answering pings. Attacks arriving within 100 ms count once (a stalled client catches up several ticks of attacks against one frozen view). |
| WallHit/Blocks | Every view ray reaching the target hits a block outline first (in both client-world views; cobwebs count, as in vanilla's pick). |
| MultiAura/Targets | Two different entities attacked in one client tick. |
| NoSwing/Attack | An attack not followed by its arm swing in the same tick. |
| SprintReset/Order | Inside one tick vanilla sends every action from `handleKeybinds` before the single sprint and shift updates of `sendPosition`. A sprint toggle followed by an attack, two sprint toggles, or sneak before sprint in one tick is a packet W-tap / SuperKnockback module. |
| AutoBlock/Release, /Shield | Vanilla discards attack clicks while an item is in use and in the tick the use key is released. Attacking in the same tick as RELEASE_USE_ITEM, or while the server (in stream order) has the shield raised, is AutoBlock. Shield cooldown ends and recent inventory changes are excluded. |
| AttributeSwap/RoundTrip | Hotbar swap into the attack tick and back within a tick (mace attribute swap, auto shield-breaker). |
| HotbarMacro/Interact | The same round trip around placements or item use (AutoAnchor, place macros). |
| AutoCrystal/Timing | End crystals broken within ≤1 tick of becoming visible, 10 of 12 times, with almost no miss-swings. |
| UseRotation/Mismatch, /Snap | USE_ITEM carries the client's rotation in 1.21 and must equal the tick's rotation (silent AutoPot). Pitch snaps into an item use and straight back. |

**Randomized probes** *(0.6.0, see [research/beyond-simulation.md](research/beyond-simulation.md))*

The server runs small experiments a legitimate client cannot influence. A fair coin chosen from a
cryptographic seed decides each stimulus, so for a human the response is independent of the coin
whatever the player's skill, latency or habits, and a betting martingale with Ville's inequality
bounds the probability of ever alerting by alpha (10^-6). No calibration data enters that bound.

| check | what it catches |
|---|---|
| Probe/Aim | Aim that follows the client's world state: kill aura, aimbot, aim lock, smoothed aura rotations. In the packets sent to a fighting player, its opponent is shifted sideways by +-1.2 degrees (a fresh coin every 4-7 ticks); nobody else's view and nothing on the server changes. The rotation in the two ticks right after the client could first have processed a shift, against the bearing to the unshifted rendered opponent, has to follow the coin. Those ticks end within ~100 ms of the first frame that could show the shift, before any hand responds. By default (`mode: suspects`) it only probes players another aim or combat-automation check (Aim/*, AutoClicker, TriggerBot, MultiAura, NoSwing) has alerted on, for five minutes: it confirms with a bound the others do not have. `mode: always` probes every fight. |
| Probe/Ore | X-ray and mining toward known hidden ores (Baritone-style). Hidden decoys (random rock blocks whose six neighbours are opaque) are kept around each player; a coin sends 10% of them to the client as diamond ore or ancient debris, the rest stay on the server as a placebo. A player who sees only visible faces reaches sent and shadow decoys alike (10% sent, exactly); a sent decoy turns back into rock the moment the player digs next to it. A likelihood-ratio CUSUM flags a player who keeps reaching the sent ones; a legitimate miner reaches on average a million decoys before a false alarm. |

**Packets and transactions**

| check | what it catches |
|---|---|
| BadPackets/Entity | Attacking or interacting with an entity the client cannot know: an id never sent to it (crystal-aura **ID prediction**), a spawn it cannot have processed yet, or an entity whose removal it processed two pings ago. No threshold. |
| Disabler/Transaction | Transaction answers withheld while keepalives are answered: more than 20 movement ticks after a keepalive reply without answering the pings sent before that keepalive. Vanilla answers them within one frame (≤ 10 ticks). Ping spoof and disablers freeze lag compensation this way. |
| BadPackets/UseWhileUsing | USE_ITEM while the server still runs the client's previous use (no release, no main-hand slot change, more ticks left than a round trip). Vanilla's `handleKeybinds` never starts a use while one runs. NoSlow modes re-send it to restart an anticheat's item-use clock. |
| BadPackets/SlotBurst | Three or more held-slot changes inside one engine-proven tick (server echoes excluded). Vanilla sends one from `gameMode.tick` and at most one more from `handleKeybinds`. Slot-switch NoSlow and silent-swap modules send three or more. |
| BadPackets/FallFlying | START_FALL_FLYING without an elytra the client could know of, in two consecutive ticks (vanilla needs a jump-key press), or right after reporting onGround. Elytra-fly modes spam it to get glide physics. |
| BadPackets/Teleport | A TELEPORT_CONFIRM with no teleport pending, or *(0.7.0)* a teleport the client processed without confirming it: vanilla confirms inside `handleMovePlayer`, before any later packet, so answering a ping sent after the teleport while it is unconfirmed is a cancelled confirm (the server then ignores the player's movement while the client walks on and hits within the 6-block allowance of the frozen spot; Grim issue #2991). No threshold. |
| BadPackets/* | Pitch > 90°; non-finite or out-of-world positions; > 10-block single moves; duplicate rotation, slot, sprint or sneak packets (vanilla only sends changes); out-of-range slots; flight claims without permission; unknown or out-of-order transaction answers; self-hits; packet floods (> 600 packets/s, disconnect above 2500/s). |
| PacketOrder/Post | A tick-bound action (attack, use, place, dig, slot, sprint) sent after the tick's movement packet and before the next ping answer. Gated on movement on both sides, to exclude idle ticks. |

**World interaction and inventory**

| check | what it catches |
|---|---|
| Place/Face, /Reach, /Rotation, /Air | Scaffold, ghost-hand and far-place. Checks the clicked face against the eye's side of its plane and the hit point against range. The tick's exact view ray must hit the clicked block first, in both world views, and on full blocks the reported cursor must be where it hits. Also catches placing against air. After an idle tick the previous rotation is accepted too, since the client sent no packet for that tick. |
| Place/Multi | Two different clicked blocks or faces in one tick. Every use-click of a tick resolves against the same crosshair hit, so this is Surround, AutoTrap, AutoWeb, BedAura or multi-place scaffold. |
| FastPlace/Interval, FastUse/Interval | Exactly one placement (or item use) on each of 40 consecutive ticks, alerting on the first such run; a run survives up to 3 single empty ticks (a module skipping a missed block). Holding the key repeats every 4 ticks, and human clicking drifts against the tick clock. |
| Dig/Geometry | Nuker, ghost-hand mining: digging a face the eye cannot see, or out of range. |
| Dig/Sequence | STOP or ABORT for a block with no open dig. `MultiPlayerGameMode` only finishes or aborts its own open dig. Catches velocity "dig" bypasses (STOP at the feet), NoWeb START+ABORT+STOP, instant re-break (a lone STOP the vanilla server accepts on a stale `destroyPos`), and speed-mine ABORT tricks. No threshold. |
| FastBreak/Ticks | Mining ticks are counted from the swings vanilla sends every tick while mining (exact, independent of jitter). The required tick count is the float-accumulated break progress per tick that the server itself computed at dig start. Finishing earlier is SpeedMine / FastBreak; the vanilla server only refuses below 70%. |
| Inventory/Rotate, /Move, /Action | Between a window click and the next CLOSE_WINDOW, vanilla cannot rotate, press movement keys (the engine proves no-key hypotheses fail), attack, place or use. Catches InventoryMove, AutoArmor and cleaners. |
| Inventory/Instant | A window click whose previous tick had movement keys pressed, closed again before the next tick. Opening a screen releases every key, and no human opens, aims, clicks and closes within 50 ms. Catches "close-swap" InventoryMove modes, which close after every click so the inventory always looks closed. |
| Inventory/ClickSpeed | Quick-moves on a different slot every single tick (same-tick bursts excluded, since vanilla shift+double-click makes them). |
| Inventory/Unseen | Clicking a container before answering the ping that precedes its OPEN_WINDOW. |
| ChestStealer/Reaction | First click in a container within 75 ms of the earliest moment it could have been on screen, in 3 of the last 5 containers. |
| ChestStealer/Burst | Six or more quick-moves of at least three different item types inside one 5 ms window with no ping answer between them (vanilla's only burst moves one item type). |
| AutoTotem/Reaction | Ticks between the earliest moment a totem pop could have been processed (its transaction) and the refill click or offhand swap. This is an upper bound on reaction time; ≤ 1 tick flags. |
| AutoFish/Reaction | Reel-in within 100 ms of the earliest moment a bite was visible, 4 of the last 6 bites. |
