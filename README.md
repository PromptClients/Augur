# Augur

**A prediction-based anticheat for Paper 1.21.1, with a harness that proves what it catches.**

Augur re-simulates every movement packet with exact vanilla physics. It reasons about what each
client could have known from the order of its answers to the server's pings, it measures aim and
click behaviour statistically where determinism runs out, and since 0.6.0 it runs randomized
experiments on clients whose false-positive rate is proven rather than calibrated. It ships with a
reproducible test harness: one command starts a Paper server, makes scripted legit and cheating bots fight, build,
mine and glide under simulated latency, and scores detection rate, time to flag and false
positives.

> **Latest: v0.15.0, newer clients through ViaVersion; new addons tested.**
> Servers on 1.21.1 let newer players in through ViaVersion, and until now every one of them was
> judged with 1.21.1 physics. Real vanilla 1.21.4 clients ran through ViaVersion in every real-client
> arena for the first time: with the 0.14.0 engine 5 of 33 were flagged (every client among bubble
> columns, powder snow and slime blocks, and one riptide client on a packet-order rule). From the
> decompiled 1.21.4 client, the engine now applies 1.21.2+ rules for those players (a jump keeps a
> larger upward speed, the client keeps no fall distance of its own, block effects come at the end of
> the tick, the shift key is sent before sprint): 0 of 33 flagged, at the same per-tick rate as 1.21.1
> clients. Two elytra rules the newer clients exposed hold for 1.21.1 too and are fixed. 189/189
> cheat sessions caught on both seeds with 0/303 legit sessions flagged; tianyi's aura, crit spoof,
> hover, elytra trick and mace swap and CapyAddon's HitboxDesync caught on real clients in Windows
> Sandbox. Clients from 1.21.5 on are not modelled yet.
> [Newer clients and new addons](docs/research/newer-clients.md) · [Changelog](CHANGELOG.md) · [devlog](docs/devlog.md)
>
> v0.14.0, Probe/Ghost; mob pushes simulated; a rocket-box report.
> Aim assists and "legit" auras turn toward targets in front of the player, slowly, so the
> behind-the-back decoy (and its ~100 ms reaction bound) cannot test them. **Probe/Ghost** shows a
> client alone an *invisible* player in front of it, left or right by a coin. Vanilla draws nothing of
> an invisible player that wears nothing, so a human's camera cannot follow the coin however long the
> round lasts, and the test's false-positive bound needs no reaction-time assumption. Most open-source
> auras and assists target invisible players by default. Mobs now push players in the engine as they
> do in vanilla (only players' pushes were modelled; a player among villagers was pushed by something
> the engine did not have; four real clients in a villager hall were all flagged before, none now).
> 189/189 and 188/189 cheat sessions caught with 0/303 and 1/303 legit sessions flagged (a bot world
> desync); Meteor KillAura, LeavesHack, BlackOut, Wurst's Killaura at a 120-degree FOV and two aim
> assists caught by the ghost on real clients in Windows Sandbox.
> [Ghosts, mobs and rockets](docs/research/ghost-and-mobs.md) · [Changelog](CHANGELOG.md) · [devlog](docs/devlog.md)
>
> v0.13.0, Inventory/Fitts; the player's own scale simulated; a sealed client store.
> "Humanised" chest stealers wait a random 2-4 ticks or 100 ms plus a random part between clicks, which
> looks as irregular as a hand. What a hand also does is take longer to reach a slot further away
> (Fitts's law: 150 ms per bit over 10,750 real inventory moves from OpenAI's VPT recordings).
> **Inventory/Fitts** bets, with an anytime-valid test, that a player's click pace ignores the distance
> between slots. Players resized with the `scale` attribute were exempt from movement checks; they are
> now simulated at their size (a real client showed vanilla resizes the box one tick late). Anchor and
> bed optimizers that drop a detonated block's collision early no longer look like phasing. Third-party
> clients now live on the test machine only as sealed, unrunnable vaults, downloaded inside a networked
> Windows Sandbox. 186/186 cheat sessions caught on both seeds with 0/294 legit sessions flagged (a
> first seed-1337 run had one bot alert on Aim/Smooth's known margin); four real stealers and every
> LeavesHack and WaveXin module that ran caught, HCsCR clean.
> [Fitts, scale and the vault](docs/research/fitts-scale-and-vault.md) · [Changelog](CHANGELOG.md) · [devlog](docs/devlog.md)
>
> v0.12.0, trapdoor ladders, shulker boxes and boats simulated; BadPackets/Steer.
> Three more places the movement engine skipped or could not see: every tick near a trapdoor and a
> ladder, every tick beside a shulker box (open or shut), and boats, which were not modelled at all
> (a player standing on a parked boat could not be explained). Trapdoor ladders now climb as in
> vanilla, closed shulker boxes are cubes (only a moving lid is left out), and boats and shulkers are
> solid once the client has finished interpolating them, including the push a boat gives a player
> beside it. Scaled opponents (`generic.scale`) are judged by their real hitbox. New:
> **BadPackets/Steer**, against a horse-fly addon that sends NaN steering input. The BlackOut addon
> (about fifty crystal-PvP and anarchy modules) and Marlow's Crystal Optimizer ran in Windows Sandbox.
> 186/186 cheat sessions caught on both seeds with 0/294 legit sessions flagged (a first seed-1337
> run had one bot alert in the cobweb arena); 12 BlackOut modules caught, the optimizer clean.
> [Solid things and BlackOut](docs/research/solid-things-and-blackout.md) · [Changelog](CHANGELOG.md) · [devlog](docs/devlog.md)
>
> v0.11.0, no more exempt grass, scaffolding, powder snow or bubble columns; Probe/Lag.
> Up to 0.10.0 the movement engine skipped every tick within about 0.7 blocks of a block it did not
> model, and that included every short grass, fern and flower (their random render offset made them
> "dynamic"): an 8% speed module in a meadow took 32.5 s to flag instead of 1.0 s. Plants now use
> vanilla's exact offsets, and scaffolding, powder snow (slowdown, climb, freezing) and bubble
> columns are simulated, validated on real vanilla clients teleported through all of them (23,057
> movement packets, none over the threshold). New: **Probe/Lag**, which catches fake lag that holds
> the client's packets when an enemy comes close, by showing the decoy near or far by a coin: a
> network cannot know where an unseen entity stands. 186/186 cheat sessions caught on both seeds with
> 0/294 legit sessions flagged; ten hours of real survival recordings (GamingDatasets) replayed
> through the engine in the players' own worlds.
> [Exemptions and fake lag](docs/research/exemptions-and-lag.md)
>
> v0.10.0, riptide and crawling simulated, decoys, and a real client jail. Two
> exemptions turned out to be holes: riptide (trident fly hid any movement in it) and crawling (a
> plugin that forces the crawl pose, like GSit's `/crawl`, made every tick exempt). Both are now
> simulated from the decompiled client and validated on real vanilla clients (218 riptide releases
> in rain and water). New: **Probe/Decoy**, which shows one client a player (or, for bed wars'
> AntiFireball, a fireball) behind its back at a coin-chosen spot and bets on which way it turns,
> with the same proven false-positive bound as the other probes; the client jail, which runs every
> third-party client in a Windows AppContainer with a pipe relay as its only connection, and a
> Windows Sandbox (Hyper-V) runner for cheat clients. 176/177 cheat sessions caught on seed 1337 with
> 0/279 legit sessions flagged; the final real-client runs had no legit alert.
> [Jail](docs/research/jail.md) · [Changelog](CHANGELOG.md) · [devlog](docs/devlog.md)
>
> v0.9.0, mace PvP automation and mitigation. About a dozen open-source mace mods
> (BetterMaceSwap, duelkit, stun-slam mods), Meteor, Wurst and LiquidBounce were read for how auto
> stun slam, breach swap, pearl catch, wind-charge and elytra macros and fake-fall "MaceKill" work.
> New: **ActionOrder/Tick**, the order of a vanilla client tick as a check (hotbar keys are applied
> before any attack, so no hand can send attack, slot, attack in one tick; it also catches crystal
> auras that break and place together); **Guard**, which refuses single impossible packets before
> the server processes them (fake-fall smashes, out-of-reach hits, ID-predict hits, early breaks,
> click floods); and the first public data on real players' hotbar-key timing (Lunar Client PvP
> recordings), which showed the old AttributeSwap rule would flag legit attribute swappers. 174/174
> cheat sessions caught; 0 of 22 legit real clients alerted; Wurst MaceDMG and Meteor's mace
> Criticals caught and their smashes refused; ThunderHack AutoCrystal caught by the tick order.
> [Mace PvP research](docs/research/mace-pvp.md) · [Changelog](CHANGELOG.md) · [devlog](docs/devlog.md)
>
> v0.8.0, crystal PvP automation: AutoTotem and crystal auras were taken apart in
> Meteor, ThunderHack, LiquidBounce and ClickCrystals, and another anticheat's published checks
> were read for ideas only. New: **Probe/Totem**, which shows one
> client a fake empty offhand that only an AutoTotem refills, with a proven false-positive bound;
> exact crystal geometry (crystals never move, so exact aim at them and missed hitboxes are
> decided without uncertainty); face-centre cursors (Place/Exact). Real vanilla clients playing
> crystal PvP found three false-positive classes the bots never could (still players' reaction
> times, explosion knockback in Reach, phantom blocks from crystals), all fixed: 0 of 19 legit real
> clients alerted, 10 of 11 real crystal/totem module configurations caught.
> [Crystal PvP research](docs/research/crystal-pvp.md) · [Bypass reports](docs/research/bypass-reports-2026.md) ·
> [Changelog](CHANGELOG.md) · [devlog](docs/devlog.md)
>
> v0.6.0 added randomized probes: a suspect's opponent shifted by a random ±1.2° in that player's
> packets (Probe/Aim) and placebo-controlled decoy ores (Probe/Ore), each with a false-positive
> bound of 10⁻⁶ that comes from the randomization itself. [Why and how](docs/research/beyond-simulation.md)

## Results

Each harness run has three latency phases (50 / 120 / 200 ms RTT, ±20% jitter). Every subject
profile plays 60 s in its own arena against an opponent. A cheat session counts as caught when
one of the profile's expected checks alerts. A legit session (legit subjects plus every opponent)
fails on *any* alert.

| version | seed | cheat sessions caught | within 30 s | legit sessions flagged |
|---|---|---|---|---|
| **0.15.0** | 1337 | **189/189** | 186/189 (mean 6.9 s, max 46.0 s) | **0/303** alerts |
| **0.15.0** | 9001 | **189/189** | 186/189 (mean 6.8 s, max 39.5 s) | **0/303** alerts |
| 0.15.0 slow group, 360 s | 1337 / 9001 | 9/12 · 9/12 (`assist_wander` 0/3) | (stealers 69-306 s, Probe/Ghost 94-194 s) | 1/36 · 1/36 (bot artifacts) |
| 0.15.0 real 1.21.4 clients via ViaVersion | all arenas | (legit only) | | **0/33** (0.14.0 engine: 5/33) |
| 0.14.0 | 1337 | 189/189 | 186/189 (mean 6.7 s, max 46.2 s) | 0/303 alerts |
| 0.14.0 | 9001 | 188/189 | 186/189 (mean 6.7 s, max 41.6 s) | 1/303 alerts |
| 0.14.0 slow group, 360 s | 1337 | 9/12 (`assist_wander` 0/3) | (stealers 68-212 s, Probe/Ghost 79-153 s) | 0/36 alerts |
| 0.13.0 | 1337 | 186/186 | 183/186 (mean 6.7 s, max 41.0 s) | **0/294** alerts |
| 0.13.0 | 9001 | 186/186 | 182/186 (mean 6.9 s, max 42.8 s) | **0/294** alerts |
| 0.13.0 Inventory/Fitts, 240 s | 1337 | 6/6 | (83-146 s, slow evidence by design) | 0/24 alerts |
| 0.12.0 | 1337 | 186/186 | 182/186 (mean 6.8 s, max 59.1 s) | 0/294 alerts |
| 0.12.0 | 9001 | 186/186 | 181/186 (mean 7.5 s, max 51.2 s) | 0/294 alerts |
| 0.11.0 | 1337 | 186/186 | 182/186 (mean 7.0 s, max 50.8 s) | 0/294 alerts |
| 0.11.0 | 9001 | 186/186 | 183/186 (mean 6.8 s, max 42.4 s) | 0/294 alerts |
| 0.10.0 round 11 | 1337 | 180/180 | 174/180 (mean 7.7 s, max 47.6 s) | 0/282 alerts |
| 0.10.0 round 11 | 9001 | 179/180 | 175/180 (mean 7.3 s, max 42.4 s) | 0/282 alerts |
| 0.10.0 | 1337 | 176/177 | 174/177 (mean 7.0 s, max 40.6 s) | 0/279 alerts |
| 0.10.0 | 9001 | 177/177 | 174/177 (mean 7.2 s, max 44.7 s) | 1/279 alerts |
| 0.9.0 | 1337 | 174/174 | 170/174 (mean 7.4 s, max 49.4 s) | 0/276 alerts |
| 0.9.0 | 9001 | 174/174 | 171/174 (mean 7.0 s, max 40.8 s) | 3/276 alerts |
| 0.9.0 confirmation | 9001 | 33/33 | 33/33 | 0/63 (no alert, no refused packet) |
| 0.8.0 | 1337 / 9001 | 153/153 · 153/153 | 150/153 · 150/153 | 0/249 · 2/249 |
| 0.7.0 | 1337 / 9001 | 141/141 · 140/141 | 138/141 · 137/141 | 0/237 · 0/237 |
| 0.6.0 | 1337 / 9001 | 132/132 · 132/132 | 128/132 · 128/132 | 0/216 · 3/216 |
| 0.5.0 | 1337 / 9001 | 118/120 · 120/120 | 112/120 · 115/120 | 0/204 · 1/204 |
| 0.4.0 | 1337 / 9001 | 113/114 · 113/114 | 108/114 · 110/114 | 0/192 · 0/192 |
| 0.3.0 | 1337 / 9001 | 114/114 · 114/114 | 114/114 · 114/114 | 1/192 · 0/192 |
| 0.2.0 | 1337 / 9001 | 81/81 · 81/81 | 81/81 · 79/81 | 0/147 · 0/147 |
| 0.1.0 | 1337 / 9001 | 45/45 · 45/45 | 44/45 · 45/45 | 0/63 · 0/63 |

Round 11 (the final 0.10.0 build): no legit session alerted and no legit packet was refused on
either seed. The one miss is an `aimassist_strong` fight at 200 ms whose aim never reached either
Aim/Smooth verdict (0.10.0's bars would not have caught it either); its other sessions took
16.7-35.7 s. Two earlier runs of the round each had one legit alert, both fixed: a difference
between the test bots' elytra physics and vanilla, and Aim/Smooth's persistence bar (now 0.6).

In 0.9.0, every cheat session was caught on both seeds; the seven mace cheat profiles in 0.4-16.7 s, the
legit mace bots clean. Since 0.9.0 a legit session also fails when a guard refused one of its
packets: the full runs had five such sessions, all from a first move-guard threshold that reacted
to single weak engine flags, and the confirmation run with the final threshold had none. The three
legit alerts on seed 9001 are the bot-side desync class at 200 ms. The detection gate still fails on
time ([details](docs/results.md)): the `aimassist` bot takes 39-49 s, because AutoClicker waits for
400 clicks of stationary tempo so that it never flags real players' steady clicking.

**Real clients, mace PvP** (0.9.0, [details](docs/research/real-clients.md#round-9-mace-pvp-the-tick-order-and-the-guards)):
vanilla clients playing mace PvP (smashes with Wind Burst, wind-charge jumps, manual attribute
swaps at recorded players' timing), crystal PvP, duels, crowds and replays: 0 of 22 legit clients
alerted, none had an ActionOrder violation or a refused packet. Wurst MaceDMG and Meteor Criticals'
smash option caught, with 108 and 58 of their fake-fall smashes refused; ThunderHack AutoCrystal
caught, and ActionOrder/Tick saw it break and place in the same tick.

**Real clients, crystal PvP** (0.8.0, [details](docs/research/real-clients.md#round-8-crystal-pvp)):
vanilla clients playing crystal PvP through the real key and mouse path, against eight real
modules: Meteor's CrystalAura, AnchorAura, AutoTotem and Surround, ThunderHack's AutoCrystal and
AutoTotem, and ClickCrystals' ClickCrystal and CrystalSwitch macros (ThunderHack and ClickCrystals
source-audited and behind a network jail). 10 of 11 configurations caught, from 0.7 s (Surround)
to 56 s (ClickCrystal); 0 of 19 legit clients alerted.

**Real players** (offline replay of recorded human input, [details](docs/research/human-data.md)):
- **real PvP with targets** (0.7.0): 205 ReplayMod Replay Center replays, 52.7 h and 14,753 hits,
  mostly Hypixel 1.8.9: no alert from any check that works at the replays' precision. Real
  players couple their aim to the target in the same tick much more than the harness bots, and
  one replay reached Aim/Smooth's old verdict, so its significance cutoff went from t 3 to t 4;
- 14.7 h over 240 episodes in five tasks (survival, diamonds, house building), every tick judged as
  combat: **0 episodes would alert**, and the sensitivity grid recovered each player's real setting
  in **99.2%** of evaluations;
- 12,269 real block placements and 6,108 inventory clicks, far from FastPlace's and
  Inventory/ClickSpeed's limits;
- 13 h of real click timing from 40 players, which changed AutoClicker (real hands click as
  regularly as a uniform autoclicker; their tempo drifts, an autoclicker's does not);
- **real PvP**: 25 min of legit 1.8 PvP and 43 min of 2016 cheat clients (FrozenOrb's HALData):
  0 of 53 legit clips alert, Aim/Sensitivity alerts on 61 of 75 cheat-client clips, and real PvP
  clicking turns out as irregular as a "human" autoclicker (so that one stays undetected on
  purpose).

**Probes on real clients** ([details](docs/research/real-clients.md)):
- **Baritone 1.11.3 `#mine`** (it walks to ores it knows from the loaded chunks, hidden ones
  included): caught by Probe/Ore after 2.8 minutes of mining, 8 sent decoys reached against 1 shadow
  (a player who cannot see through rock reaches sent ones 10% of the time); Baritone with
  `legitMine` stayed clean;
- **Meteor KillAura**: caught by Probe/Aim after 169 probes; Wurst's low-gain AimAssist was not
  separated (it barely moves within 100 ms);
- every legit real client went through about 1,000–1,500 probes without an alert.

**Real clients** ([details](docs/research/real-clients.md)):
- **in Windows Sandbox with a malware monitor** (round 11, [details](docs/research/clients-r11.md)):
  newer open-source clients (Meteor Rejects, MeteorPlus, glazed, Trouser-Streak, Aoba) and closet
  settings, each in a disposable VM with no network adapter. Closet reach (+0.2), hitboxes (+0.05),
  velocity (85%), a 3.0-range aura, jump criticals, slow timers (new Timer/Drift: 1.003-1.01 in
  40-92 s) and glazed's PvP macros were caught; an S-tap macro, NoJumpDelay and a low-gain mouse aim
  assist were not. No client stole anything ([what each did](docs/research/sandbox.md)); Inventory
  Profiles Next's Auto Refill turned out to be an AutoTotem;
- **mounts**: vanilla clients riding horses, donkeys, camels, pigs and boats never exceed
  Vehicle/Speed's and Vehicle/Fly's bounds; Meteor's EntitySpeed and Meteor's and Wurst's BoatFly
  are caught;
- **ThunderHack Recode** (0.7.0, source-audited, built without its native libraries, behind a network
  jail): Aura, Velocity, Criticals and collide Speed in their anticheat-bypass modes caught in
  1.4-13.6 s; its AimAssist is not;
- 18 legit real vanilla clients in the final runs (duels, a crowd, replays of recorded players,
  wanderers, swimmers in still and flowing water and lava with Depth Strider and Dolphin's Grace):
  **0 alerted**. Every one of the 554 water cells the swimmers touched got the same surface
  height and flow in Augur as in the client;
- Wurst 7.51.2 at default settings, localhost only: 16 of 19 modules caught (Killaura 0.9 s,
  Reach 0.4 s, Flight 0.9 s, Timer 5.8 s); AimAssist was not;
- Meteor 0.5.8 at default settings (new): Jesus in both modes, Speed, Flight, NoFall, Step,
  KillAura, Velocity, Criticals and AutoClicker caught; Spider was not reached in 150 s.

Per-profile times to flag and earlier scorecards are in [docs/results.md](docs/results.md).

## What makes it different

- **Randomized probes with a proven false-positive rate.** Simulation, however exact, cannot see
  cheats that move legally but decide with information or timing no human has. A probe is an
  experiment: a cryptographic coin picks a stimulus the client cannot tell from normal play, and a
  betting martingale tests the response. For any human the response is independent of the coin,
  so Ville's inequality bounds the chance of ever alerting by 10⁻⁶ per session, with no data about
  how humans play. Probe/Aim (random sideways shifts of the opponent) and Probe/Ore (decoy ores
  with a placebo control) are the first two.
- **A 1e-9 movement engine.** It reproduces vanilla 1.21.1 down to the float sine table, collision
  epsilons and the 1.21 step-up rules, and since 0.5.0 water and lava: flow pushes from every
  fluid cell, swimming, sinking, Depth Strider and the jump out of water, matched cell by cell
  against real clients. It searches every input, server-state version, knockback,
  block prediction and entity push the client could have acted on, so no tolerance envelope is
  left for speeds tuned to stay just under a tolerance.
- **Proofs from ping order.** A ping answer proves the client processed everything sent before
  it. Augur uses that to prove:
  - an attacked entity was never visible yet, which catches crystal ID prediction with no
    threshold;
  - pings are held back while keepalives flow;
  - a container was clicked before it could have opened;
  - ticks were banked.
- **Vanilla's own packet logic as invariants.** It checks what `MultiPlayerGameMode`,
  `handleKeybinds` and `sendPosition` can and cannot send: dig sequences, uses while using, slot
  bursts, elytra starts, packets without a position, same-tick order.
- **Behaviour statistics with a physiological basis.** Aim assist is caught through the missing
  human visuomotor delay, triggerbots through crosshair-entry latency, and silent aim through
  sensitivity-grid breaks.
- **Tested against real bypasses, real players and real clients.** Recorded players' input, real
  vanilla clients replaying it, and real cheat modules. See [docs/research](docs/research/README.md).

## What it catches

87 checks (two experimental, off by default) and the Guard mitigation layer. The full list with the vanilla behaviour behind each one is in
[docs/checks.md](docs/checks.md), and the module-by-module coverage table is in
[docs/coverage.md](docs/coverage.md).

| area | examples |
|---|---|
| Movement | speed, fly, step, strafe, NoFall (incl. status-packet landings), Jesus (solid and bob), water and lava speed, swim fly, NoWeb (incl. breaking webs), KeepSprint (incl. slot-swap disablers), NoSlow (incl. re-use and slot-switch modes), velocity (incl. "dig" modes and in water), collide speed, elytra fly, boat fly, mount speed and fly (horses, camels, pigs), tolerance riding below the engine's threshold |
| Information (probes) | X-ray and Baritone-style mining toward hidden ores, aim that follows the client's own world state (kill aura, aimbot, aim lock) |
| Combat | reach, hitbox, killaura and multi-aura, silent aim, aim assist, triggerbot, autoclicker, backtrack, criticals, autoblock, sprint-reset packets, attribute swap |
| Mace | fake-fall smashes (MaceDMG, MaceKill: also refused), instant and post-tick auto stun slam, silent breach swap, pearl-catch, wind-charge and elytra-swap macros |
| Mitigation (Guard) | refuses hits after a fake fall, hits and entity interactions beyond any possible reach, attacks on unknown entities, early block breaks, more than 30 attacks a second |
| Packets & timing | timer, tick banking (TickBase), ping spoof and transaction disablers, cancelled teleport confirms, crystal ID prediction, bad and flooding packets |
| World & inventory | scaffold, surround/auto-trap, fast place, fast break, instant re-break, nuker, ghost hand, inventory move (incl. close-swap), auto-armor, chest stealer (incl. "humanised" random-delay stealers, by Fitts's law), auto-totem, auto-fish |

Not covered: striders on lava, HitSelect, Blink as such, "human" log-normal autoclickers (real PvP
clicks as irregularly), low-gain mouse-level aim assists (Wurst's AimAssist: it aims at the hitbox's
closest point with a one-degree dead band, inside the aim probe's shifts), movement next to a moving
boat, an opening shulker box or a moving piston, a single chest robbed by a humanised stealer
(Inventory/Fitts needs about a dozen), and movement
correction judged by its keys alone when the camera follows the same target (experimental
Input/MoveFix). Older clients through ViaVersion stay exempt in fluids; newer ones are simulated
with their own rules up to 1.21.4, and clients from 1.21.5 on are not modelled yet. Details in
[docs/limitations.md](docs/limitations.md).

## Quick start

Requirements: JDK 21, Node.js 18+, Python 3.10+. All downloads are pinned and checksum-verified.

```bash
cd test-harness
./run-tests.sh --accept-eula        # Windows: run-tests.cmd --accept-eula
```

A full run takes about 35 minutes (3 phases × 51 profiles × 2 bots). `--accept-eula` accepts the
[Minecraft EULA](https://aka.ms/MinecraftEULA) for the local test server. Other flags are in
[docs/harness.md](docs/harness.md).

To build only the plugin: `cd anticheat && ./gradlew test shadowJar`, which produces
`build/libs/Augur-0.15.0.jar`. Put it in a Paper 1.21.1 server's `plugins/` folder; PacketEvents is
shaded in, so nothing else is needed. Configuration is in `plugins/Augur/config.yml`. Alerts go to the
console, to staff with `augur.alerts`, and to `alerts.jsonl`. Punishments are off by default.

To help calibrate Augur on real PvP, turn on the [recorder](docs/recorder.md) for players who
agree (`augur.record`): it writes anonymised recordings that any later build can replay.

## Repository layout

```
anticheat/            Gradle project: the plugin and its unit tests
  src/main/java/dev/augur/
    sim/              prediction engine (Simulator, PredictionEngine)
    world/            per-player client world replica, block table from the server registry
    data/             per-player state, transactions, entity tracking
    check/impl/       the checks, by area
    record/           the opt-in gameplay recorder
    probe/            randomized probes (aim shifts, decoy ores)
test-harness/         run_tests.py, Mineflayer bots and profiles, server provisioning
  real_clients.py     real headless Minecraft clients against the same server
  client/driver/      input-driver mod for those clients (keys and mouse only, localhost only)
  human-data/         scripts to fetch and replay recorded real players, real click timing, real PvP
  bots/lib/vanilla-physics.js   the bots' physics with vanilla 1.21.1 water and lava
docs/                 architecture, checks, coverage, harness, results, limitations
  research/           client bypass catalogue, real players, real clients, client sandbox
  devlog.md           how each round went
CHANGELOG.md
```

## Documentation

- [Architecture and the prediction engine](docs/architecture.md)
- [Checks](docs/checks.md) · [Coverage of cheat modules](docs/coverage.md)
- [Test harness](docs/harness.md) · [Results](docs/results.md)
- [Research](docs/research/README.md): [beyond simulation](docs/research/beyond-simulation.md),
  [client bypass techniques](docs/research/open-source-clients.md),
  [real-player data](docs/research/human-data.md),
  [real clients](docs/research/real-clients.md)
- [Recording real gameplay](docs/recorder.md)
- [Limitations](docs/limitations.md) · [Devlog](docs/devlog.md) · [Changelog](CHANGELOG.md)

## Before relying on it

The deterministic checks (packet invariants, ping-order proofs, the engine at its default
tolerance) are designed to never flag a vanilla client. The probes' bound holds for any player
whose responses do not depend on the coin; Probe/Aim assumes no legitimate client turns its camera
in response to another entity's rendered position within ~100 ms, and Probe/Ore that no
legitimate client sees blocks whose six faces are covered. The statistical checks have only partly
seen real players: TriggerBot, Aim/Smooth, Timer/Balance and the reaction-time checks are
calibrated on bots and model-driven real clients, and AutoClicker on real click timing at
survival tempo and on 25 minutes of real 1.8 PvP. Enable `telemetry.enabled: true`, watch real players, and only
then turn on punishments. Bedrock players through Geyser are skipped by default
(`ignore-bedrock`), because the proxy answers pings for them.

## Notes

- Cheat behaviour exists as scripted bots, and as official open-source client releases built
  locally (never committed), all connecting only to the harness's own localhost server. There is no
  cheat client in this repository.
- The open-source anticheats and clients studied are GPL-3.0. They were read for concepts only, and no code was
  copied. Vanilla behaviour comes from the Paper 1.21.1 server jar.
