# Beyond simulation

Round 6 (v0.6.0) asked one question: clients ship modes that get past Grim-style simulation, so
what detects better than simulation? This note explains why prediction engines can be bypassed,
and describes the three methods Augur adds on top of its engine. The most important of them, the
randomized probes, have a false-positive rate that is proven, not calibrated.

## Why a simulation can be bypassed

A prediction engine answers one question: *is there any legal input, and any state the client
could have been in, that explains this movement?* That is a proof of possibility, and every way
around it follows from that.

| bypass class | how it works | examples in public clients | what simulation sees |
|---|---|---|---|
| **Ride the tolerance** | Stay inside whatever offset the engine accepts per tick, every tick | FDPClient's "Grim" speed/fly modes ("kept modest so the speed stays inside Grim's envelope") | Nothing: every tick passes |
| **Choose the uncertainty** | Wherever the server cannot know the client's state (pushes, knockback timing, idle ticks, pending blocks, exempt states), act as if the most favourable state were true | "Collide" speed, velocity "lag" modes, unloaded-chunk fly, exemption abuse | Nothing as long as the claimed state is possible |
| **Cheat with legal inputs** | Produce physically perfect movement from inputs no human would press | Silent kill auras with *movement correction*, perfect jump resets and W-taps, eagle scaffold | Nothing: the movement is vanilla |
| **Cheat with information** | Act on what the screen does not show | Kill aura and aimbots (target positions), ESP, X-ray, Baritone-style mining | Nothing: there is no movement anomaly at all |

Augur's engine already removes most of the second class (exact entity pushes, verified packets
without a position, transaction-tagged state, see [open-source-clients.md](open-source-clients.md)).
The other three classes are out of reach of *any* simulation, however exact, because the movement
is legal. They need a different kind of evidence.

## What is better: three layers on top of the engine

### 1. Randomized probes: experiments with a proven false-positive rate

Passive checks watch what happens and compare it with what humans usually do. That has two
weaknesses: the cheat chooses when to be seen, and the threshold has to be calibrated on real
players. Augur's data shows that this calibration is fragile: real PvP players click as irregularly
as the "human" autoclicker does, and real players' keys follow their mouse in fast turns (below).

A probe turns detection into an experiment. The server injects a small random stimulus that a
legitimate client cannot tell apart from normal gameplay, and tests whether the client responds
to it in a way a human cannot.

- **The stimulus is chosen by a coin the client cannot predict**, so for a human every response
  is independent of the coin. That independence is the whole null hypothesis. It does not depend
  on skill, latency, aim style, sensitivity or mining strategy.
- **The test is a betting martingale.** Each probe's outcome multiplies a "wealth" whose expected
  value stays 1 for any human. By Ville's inequality, the chance that a human's wealth *ever*
  reaches 1/α is at most α, for the whole session, however often it is looked at. Augur alerts at
  α = 10⁻⁶. That bound **is** the false-positive rate, and no calibration data enters it.
- **A cheat cannot learn the probe.** The coin comes from a cryptographic seed. To avoid
  responding, a cheat has to stop doing what it exists for: aiming at what it renders, or mining
  toward what it sees through rock.

**Probe/Aim.** While a player fights (by default only a player another aim check has already
alerted on; see "What the full runs changed"), the position of its opponent in *that player's* packets is
shifted sideways by ±1.2° (a fresh fair coin every 4–7 ticks). The server, everyone else's view
and the opponent's real hitbox are untouched. Augur's own entity reconstruction reads the shifted
packets, so reach and hitbox checks see exactly what the client sees, and the shift's share of the
client's interpolated view is tracked exactly (interpolation is linear). The response is the
rotation in the two ticks right after the client could first have processed the shift (the first
movement packet after it answered the ping sent before the shift), measured against the bearing to
the *unshifted* rendered opponent. Those two ticks end within ~100 ms of the first frame that could
show the shift, so a hand cannot respond yet, while anything that aims from the client's world
state (kill aura, aimbot, aim lock, rotation-smoothed aura) follows the coin in those same ticks.
The estimator (which interpolation bound, with or without the trend before the window) is chosen
per player from earlier probes only, so the choice cannot depend on the current coin.

**Probe/Ore.** Around each player Augur keeps decoys: random rock blocks at ore depth whose six
neighbours are opaque, so no face of them is ever on a screen. A coin decides for each decoy
whether it is *sent* (the client gets a block change turning it into diamond ore or ancient
debris; probability 0.1) or a *shadow* that exists only on the server. A player who sees only
visible faces cannot tell the two apart, so every decoy it reaches (digs it or a block against one of its faces) is
sent with probability exactly 0.1, whatever its mining strategy. A sent decoy is turned back into
its real block the moment the player starts digging it or a block against one of its faces, so a legitimate miner never sees a
fake ore. An X-ray user heads for the sent ones. The test is a likelihood-ratio CUSUM, so a
legitimate miner reaches on average at least a million decoys before a false alarm (Lorden).

This is a **placebo control**: the shadows give the base rate at which this player reaches decoys
by chance, measured on the same player, in the same session, with the same strategy.

Density matters for how fast it works, not for whether the bound holds. Decoys passed on the way
are evidence *for* the player (they are shadows 90% of the time), so the decoys have to be sparse
among the rock: 20 per chunk column of solid rock at ore depth, about one block in a thousand,
and proportionally fewer in columns with less hidden rock (a built block of stone in a test arena
would otherwise be ten times as dense as natural terrain).

**Probe/Decoy (0.10.0).** Probe/Aim needs a fight, but most kill auras pick targets in every
direction and act the tick a target becomes valid. Every few seconds the server shows one client,
and only that client, a decoy behind its back: a player (an unlisted tab entry, a fresh random UUID,
a plausible name, an entity id from the server's own counter) or, in 30% of rounds, a fireball
flying in (bed wars' AntiFireball hits every incoming fireball). There are two mirror-image spots,
25-55 degrees to the left or right of the back direction; both are checked first (free of blocks,
standing on a floor, in plain view from the eye), and only then does a coin pick one, so whether a
round happens never depends on the coin. The response is read from the spawn until two movement
packets after the client answers the first per-tick ping sent after it (which proves the decoy was
processed; the probe sends no ping of its own, because extra mid-tick pings disturbed Timer/Clock): the direction of the first turn of at least 12
degrees from the yaw at the answer, or an attack on the decoy. The decoy is behind the camera,
there is no sound, and the window closes ~100 ms after the client could first draw it, so a human's
turn direction is independent of the coin and matches the decoy's side with probability exactly
1/2. An attack without such a turn would need a crosshair on an entity behind the camera, which
vanilla cannot produce. A betting martingale on responding rounds (wealth x 2q or x 2(1-q), q
estimated from earlier rounds) alerts at 10^6. Attacks on a decoy are cancelled before the server
and the other checks see them, and the decoy is removed when the window closes. By default only
players another aim or combat-automation check has alerted on are probed, a round every 1-2 s
(`mode: always`, everyone every 3-7 s, gave the bot harness Timer bursts that are not explained yet;
see the limitations).

What it does not catch: auras limited to a field of view in front of the player (ghost clients),
which never see the decoy; anti-bot filters that recognise it (tab-list absence is covered by the
unlisted entry; a filter on entity age or on players that never moved would see through it); and
modules that only act during combat with a chosen target. Its cost: a player or fireball behind the
player for a round trip plus ~100 ms, visible only in third person, on entity radars and to ESP.

### 2. Input forensics: what the recovered keys say

The engine does not only accept or reject a tick: it recovers which keys were pressed. Those keys
are evidence of their own.

**Input/MoveFix (experimental).** A silent-rotation aura would fail any prediction engine,
because keys are pressed relative to the camera while physics runs on the sent yaw. So clients
re-choose the keys every tick relative to the *sent* yaw ("movement correction"). Each packet is
then physically perfect, which is the reason the feature exists. The re-chosen keys depend on the
rotation of the same tick: where the world direction the player has been keeping and this tick's
yaw call for a different key combination, a re-choosing client switches in that tick and a human
keeps its keys. Real players switched at 5% of such ticks.

It ships off by default. The intended direction follows the *camera*, which the server never
sees. When the camera tracks the same opponent as the silent rotation (a closet aura), the
intended direction moves with the sent yaw, and the re-chosen keys look like a human's. Tested on
a simulated movement-correction client and on the harness bot, neither the sign of the key steps
(54% "against the turn") nor the re-chosen-key test separated them. Only a sent rotation that
moves on its own (a 360° aura, hitting backwards, switching targets) leaves the trace. Such a
client is caught through its rotations anyway (Aim/Smooth, Probe/Aim).

### 3. Closing the last envelope

**Simulation/Drift.** Augur's per-tick threshold (0.003 blocks) exists for the harness bots;
vanilla clients match to ~10⁻⁹. A residual without direction is noise; one that always points the
way the player gains is tolerance riding. A one-sided CUSUM sums the residual along the horizontal
motion (and upwards while airborne) beyond an allowance of 0.0002 blocks per tick.

## What real data changed

- **Humans couple keys to fast turns.** In 14.7 hours of recorded real players (OpenAI VPT, per-tick
  keys and rotations), key changes were "compensating" (against the turn) 49% of the time in
  ticks that turned 1–10°, but 68–78% in ticks that turned faster than 20°: people look around
  while walking and press the key that keeps them on course. One building session reached 72%
  even in the slow band. A test on the sign of key steps would have flagged real players; the
  re-chosen-key test (5% for humans, worst session 17%) and *flicker* (a one-sector step and
  straight back on the next tick, once in 14.7 hours) replaced it.
- **The aim probe's null needs no human data**, but its power does: the response a client gives
  depends on how directly it aims from world state. A 15%-per-tick mouse-level assist (Wurst's
  AimAssist) barely moves in the probe window, so it stays with the passive Aim/Reaction.
- **No public PvP dataset with target positions exists.** Searched again this round: PLAICraft's
  public bucket (10,000 h of multiplayer keyboard and mouse) no longer exists, the 2026
  "Cheating in Multiplayer Online Games" dataset is an Unreal Engine shooter, and the open-source
  ML anticheats publish models, not data. The probes are the answer to that gap: their
  false-positive bound does not need it. Augur's [recorder](../recorder.md) remains the way to
  collect real PvP from consenting players.

## Related work

- *Shoot the Honey, Cloak the Player* (CCS 2026, arXiv 2606.25734) puts adversarial textures that
  only an object-detection aimbot locks onto into shooter maps; its false-positive control is a
  binomial tail over independent interactions. Probe/Aim and Probe/Ore share the honeypot idea,
  but their null hypothesis is a randomization the server controls, so the bound holds exactly
  instead of by assumption.
- *Identify As A Human Does* (arXiv 2409.14830) reviews CS:GO demos the way human reviewers do,
  including a qualitative occluder-penetration feature. Probe/Ore makes that kind of evidence
  exact for one information channel.
- Paper's anti-xray (engine modes 2 and 3) *hides* ores by sending fake ones everywhere. That
  prevents X-ray but cannot tell who used it. Probe/Ore detects, and works with anti-xray off or in
  engine mode 1.

## What the full runs changed

Probing every fight in the full harness runs gave rare legit Reach/A and WallHit alerts (4 and
2 in 216 legit sessions per seed; earlier rounds had none from Reach in about 1,600). A Reach verdict casts
the look ray against the client's possible views, and a grazing ray is sensitive to sideways
errors: a few times the bots' views and Augur's interpolation bounds disagreed by more than a
shift. The probe's own bound was never in question (no legit Probe/Aim alert anywhere), but a
probe must not make another check wrong. So Probe/Aim now probes by default only players another
aim or combat check has alerted on, as a confirmation with a bound the others lack, and while a
player is probed, Reach, Hitbox and WallHit accept the unshifted views and one shift of margin.

The new `aimlock` bot also showed a gap in Aim/Smooth: an aim lock re-aims completely in the same
tick, so its response 200 ms later, which Aim/Smooth required as evidence of real tracking, is
gone. A third verdict accepts a near-complete, highly significant same-tick response (legit at
most 0.66 with t 4, the lock 0.89-0.98 with t 13-18).

## Results

See [results.md](../results.md) for the harness scorecard and [real-clients.md](real-clients.md)
for real clients (Baritone mining, kill auras) against the probes.
