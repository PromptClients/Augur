# Bypass techniques in open-source clients

Round 3 (v0.3.0) read the anticheat-bypass modes of four open-source cheat clients and checked
each technique against Augur. Augur shares Grim's architecture: a prediction engine plus
transaction-based lag compensation. A trick written to get past Grim is therefore the most likely
to get past Augur too. Several of them did, and those are fixed now.

| client | version read | language | license |
|---|---|---|---|
| [LiquidBounce](https://github.com/CCBlueX/LiquidBounce) (nextgen) | `ae0eb39`, 2026-11-24 | Kotlin, Fabric 1.21 | GPL-3.0 |
| [Meteor Client](https://github.com/MeteorDevelopment/meteor-client) | `f614f4a`, 2026-11-27 | Java, Fabric 1.21 | GPL-3.0 |
| [ThunderHack Recode](https://github.com/Pan4ur/ThunderHack-Recode) | `49c76bc`, 2024-11-06 | Java, Fabric 1.21 | GPL-3.0 |
| [FDPClient](https://github.com/SkidderMC/FDPClient) | `67834c5`, 2026-11-20 | Kotlin, Forge 1.8.9 | GPL-3.0 |

**Method.** The sources were cloned to a scratch directory, never built, and never run. Only
modes whose names or comments target Grim, plus the generic "human-like" rotation and click
helpers, were read. **No client code is copied into Augur.** All four clients are GPL-3.0, so this
work only took the idea of each mode: which packets it sends and why. Every detection and every
harness bot is written from scratch. Bots reproduce a technique's packet signature on the
harness's own localhost server and nowhere else.

**Status before this round:**
- **bypassed**: the technique beat Augur 0.2.0.
- **partial**: it weakened a check, or beat one check while another still caught it.
- **caught**: Augur 0.2.0 already flagged it.

**Verification:**
- **H**: a harness bot reproduces it, with a legit counterpart kept clean.
- **U**: a unit test covers it.
- **R**: reasoned from the code only.

## Movement

| technique (client / mode) | what it sends | why it beat Grim (per the mode's comments) | before | Augur now | verified |
|---|---|---|---|---|---|
| Speed "collide" (LiquidBounce `Grim-2.3.73` / `GrimCollide`; ThunderHack `GrimEntity2`, `GrimCombo`) | +0.08 b/t along the look direction for each entity within a 0.5–1.0-inflated box | Grim tolerates entity collisions with a lenient margin | **bypassed**: Augur allowed 0.1 b/t in any direction near a player | Vanilla `Entity.push` is modelled exactly: away from the other player's centre, at most ~0.07 per application, applied by both players' `aiStep`, using the interpolation views of this tick and the last. A push only explains movement pointing away from the pusher, so this boost shows up as Simulation/Offset. | H (`collidespeed`, `legit_crowd`) |
| Speed "entity" (ThunderHack `GrimEntity`) | Removes ground friction while within 1.5 blocks of a player | Same leniency | **bypassed** (same tolerance) | Simulation/Offset: a push never cancels friction | R |
| NoFall "status" (LiquidBounce `Grim-2.3.71-MC1.9`, FDPClient `Grim2371`) | The landing tick's movement packet becomes a status-only packet (onGround=true, no position) after a 2.5+ block fall, followed by a jump | The packet carries no position to simulate | **bypassed**: packets without a position were never verified | Vanilla omits the position only when the player moved less than 2e-4 since the last one it sent. The engine now requires the stillest legal tick to stay inside that bound. Simulation/Offset (`no-position`). | H (`nofall_status`, `legit_fall`) |
| NoFall "2b2t" (ThunderHack `Grim2b2t`) | An extra full movement packet at y+1e-9 every falling tick, plus a client-side landing | — | caught | Simulation/Offset (a tick no physics explains), Timer | R |
| NoWeb "dig" (LiquidBounce `Grim-2.3.65`) | START + ABORT + STOP on the cobweb every tick it touches one; the web is removed client-side | The fake break made the anticheat believe the web was gone | **partial**: any STOP made Augur predict air until the server's acknowledgement | A STOP without an open dig no longer predicts anything. Dig/Sequence and NoWeb/Stuck flag it. | H (`noweb_dig`) |
| NoWeb / Fly / Speed / LongJump "Grim" (FDPClient) | Ground strafe to 0.36, low hop at 0.33, ×1.3 long jump, ±0.18 glide, web strafe | "Kept modest so the speed stays inside Grim's envelope" | caught | Simulation/Offset (a 1e-9 engine has no envelope) | R (mechanism covered by the speed and fly profiles) |
| Fly "unloaded chunks" (LiquidBounce `Grim-2.3.59`) | Reports positions 1152 blocks away (unloaded chunks) during a jump | Grim skips simulation in unloaded chunks | caught | BadPackets/Position (more than 10 blocks in one move) | R |
| Fly "fall-flying spam" (LiquidBounce `Grim-2.3.73`) | START_FALL_FLYING twice per airborne tick (before and after the movement packet); holds pings after its own velocity | Grim assumes glide physics while the client claims to glide | **partial**: Augur gave glide physics to any START_FALL_FLYING | Glide physics now need an elytra the client can know of. BadPackets/FallFlying flags starts with no elytra, starts in two consecutive ticks (vanilla needs a jump-key press) and starts right after reporting onGround. Held pings are Disabler/Transaction. | H (`elytra_spam`) |
| Speed "ice" (ThunderHack `GrimIce`) | On the jump tick: silent swap to ice, look down, STOP (optionally START+ABORT) on the block underfoot, place ice there, set ice client-side | The client predicts the ice | **partial**: the lone STOP made Augur predict air | Dig/Sequence, HotbarMacro/Interact (swap round trip). An invalid STOP gives no prediction. | U |

## Knockback

| technique | what it sends | before | Augur now | verified |
|---|---|---|---|---|
| Velocity "duplicate exempt" (LiquidBounce `Grim-2.3.44-MC1.17`, ThunderHack `GrimNew`) | Drops the knockback packet; next tick resends its position (4 times in LiquidBounce) and a STOP_DESTROY_BLOCK at its own feet (Grim issue #1133) | caught (Velocity/Horizontal, Simulation, BadPackets/DuplicateRotation) | Dig/Sequence too: a deterministic flag on every use | H (`velocity_dig`) |
| Velocity "blink click" (LiquidBounce `Grim-2.3.71`) | Drops the knockback, blinks all inbound packets, clicks the block underfoot at pitch 90, cancels its own ticks until the block update and a pong arrive | caught: once the velocity's ping is answered, the knockback must appear in the next tick that moves (IGNORED_VELOCITY) | unchanged | R |
| Velocity "drop pings" (ThunderHack `OldGrim`) | Drops the knockback and the next 6 inbound pings | caught (BadPackets/Transaction: skipped answers; Velocity) | unchanged | R |

## Item use and inventory

| technique | what it sends | before | Augur now | verified |
|---|---|---|---|---|
| NoSlow "re-use" (LiquidBounce `Grim-2.3.71`, Grim issue #2216; ThunderHack `GrimNew` for the main hand) | USE_ITEM again every two ticks while already using | **bypassed**: each USE_ITEM restarted Augur's item-use clock, so NoSlow never became certain | A re-sent use no longer restarts the clock (the server ignores it too). BadPackets/UseWhileUsing: vanilla's `handleKeybinds` never starts a use while one is running. | H (`noslow_reuse`) |
| NoSlow "slot switch" (LiquidBounce `Grim-2.3.60` / `Grim-2.3.64-MC1.8`, ThunderHack `Grim`) | During an offhand use, three slot packets per tick: slot+1, slot+2, back (based on Grim issue #874) | **bypassed**: any slot change cleared Augur's use state, but vanilla (client and server) only ends a *main-hand* use on a slot change | Offhand uses survive slot changes, so NoSlow/ItemUse sees the use. BadPackets/SlotBurst: vanilla sends at most two slot changes per tick in practice. | H (`noslow_switch`) |
| NoSlow "offhand interact" (LiquidBounce `Grim-2.3.60`, main hand) | USE_ITEM for the empty offhand every tick while using the main hand | **bypassed** (same use-clock reset) | BadPackets/UseWhileUsing | U |
| InventoryMove "close swap" (ThunderHack GuiMove `GrimSwap`) | CLOSE_WINDOW(0) right after every non-pickup click, so the inventory always looks closed | **bypassed**: the Inventory checks judge the time between a click and its close, and that window was empty | Inventory/Instant: a click whose previous tick had movement input, closed again in the same tick. Opening a screen releases every key, and no human opens, aims, clicks and closes inside 50 ms. | H (`invmove_swap`) |

## Mining

| technique | what it sends | before | Augur now | verified |
|---|---|---|---|---|
| Instant re-break (ThunderHack SpeedMine `GrimInstant`) | After mining a block once, a lone STOP for a block placed back at the same spot. The vanilla server breaks it at once, because `ServerPlayerGameMode` never clears `destroyPos` and its stale start tick makes the progress look complete. | **bypassed**: FastBreak only judges START→STOP digs | Dig/Sequence | H (`rebreak`) |
| SpeedMine "grim-bypass" (Meteor, Grim issue #1296) | An ABORT for the block above after every STOP | not detected (harmless on its own) | Dig/Sequence | U |

## Timer

| technique | what it sends | before | Augur now | verified |
|---|---|---|---|---|
| TickBase / TimerRange (LiquidBounce) | Runs the game at 0.9× near an enemy to bank up to 3 ticks (configurable to 40), then spends them at 5× or all at once to land the first hit | **bypassed** for small balances: the long-run rate stays 1.0×, so Timer/Clock cannot see it by design | Timer/Balance: tick packets between ping answers against the answers' arrival times (send time + RTT). A vanilla frame stall shows up as a batch of answers followed immediately by its catch-up ticks, and only those are credited; banking keeps answering on time. | H (`tickbase`), U |
| Timer "shift" (ThunderHack) | Stand still, then run 10 ticks in one frame | caught when it exceeds Timer/Clock's catch-up allowance | Timer/Balance | R |
| Timer "Grim" (ThunderHack) | Drops inbound pings while standing to build "energy", then speeds up | caught (BadPackets/Transaction) | unchanged | R |
| ElytraPlus firework extender (ThunderHack) | Drops pings while flying | caught (BadPackets/Transaction) | unchanged | R |

## Combat

| technique | what it does | assessment | verified |
|---|---|---|---|
| Packet criticals "rewound" (LiquidBounce, made for NoCheatPlus) | After two ground ticks it reports hops of +0.003, then about +0.001, with onGround=false while standing | Simulation/Offset for the first hop; the +0.001 hops sit below the bot-calibrated 0.003 tolerance, so GroundSpoof/NoGround has to see them. See the harness results. | H (`criticals_packet`) |
| Criticals "Grim" (ThunderHack) | An extra in-air full packet at y−1e-6 before the hit | Simulation/Offset (an extra, unexplained tick) | R |
| "Human" click timing (LiquidBounce `HumanClickTiming`, also used by KillAura) | Independent log-normal intervals (σ 0.45) on a CPS drawn per combo from 11–14, at most 2 per tick | Intervals are i.i.d.: no tempo drift, fatigue or serial dependence, which human tapping has. See the harness results for whether AutoClicker/Distribution separates it. | H (`clicker_lognormal`) |
| Rotation smoothing (LiquidBounce `AngleSmooth`: Linear, Sigmoid, Acceleration with acceleration/constant error, Interpolation; ShortStop, Fail processors) | Turns toward the *current* target position at a shaped rate, with noise and occasional pauses or deliberate misses | Shaping and noise don't add a visuomotor delay: every mode reacts to target motion in the same tick, which is what Aim/Smooth measures. Covered by the Bezier assist profiles (`aimassist`, `aimassist_strong`). | H (mechanism) |
| "AI" rotation (LiquidBounce `AiAngleSmooth`) | A regression model trained on rotations the user recorded from their own combat | Not reproduced: it needs a trained model. If it learned a real human's delay it would be the hardest case, and the motivation for calibrating on real data (below). | – |

## What this changed in Augur

- **Engine**:
  - Exact entity push replaces the 0.1 b/t blanket tolerance.
  - Packets without a position are verified.
  - A STOP from an impossible dig sequence no longer predicts air.
  - Glide physics require a possible elytra.
  - A re-sent USE_ITEM no longer restarts the item-use clock.
  - Offhand uses survive slot changes.
- **New checks**: Dig/Sequence, BadPackets/UseWhileUsing, BadPackets/SlotBurst,
  BadPackets/FallFlying, Inventory/Instant, Timer/Balance.

Real-player calibration data for the statistical checks is covered in
[human-data.md](human-data.md). The Vape clients are covered in [vape.md](vape.md).
