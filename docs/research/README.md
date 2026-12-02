# Research

How Augur's detections were found, and against what.

| note | what it covers |
|---|---|
| [beyond-simulation.md](beyond-simulation.md) | Why prediction engines can be bypassed (tolerance riding, chosen uncertainty, legal-input cheats, information cheats), and what Augur adds on top: randomized probes with a proven false-positive bound (Probe/Aim, Probe/Ore), input forensics (Input/MoveFix, experimental) and residual drift (Simulation/Drift). |
| [open-source-clients.md](open-source-clients.md) | Every anticheat-bypass mode in LiquidBounce, Meteor, ThunderHack and FDPClient that targets a prediction anticheat, tested against Augur: what it sends, whether it beat Augur 0.2.0, what catches it now. |
| [human-data.md](human-data.md) | Recorded real players: 14.7 hours of VPT play in five tasks replayed through the rotation, placement and inventory checks, 13 hours of real Minecraft click timing (40 players) that changed AutoClicker, real 1.8 PvP with labelled 2016 cheat clients (HALData), and 52.7 hours of real PvP *with target positions* from ReplayMod's Replay Center, which recalibrated Aim/Smooth (round 7). |
| [real-clients.md](real-clients.md) | Real vanilla 1.21.1 clients in the harness (headless, driven like a keyboard and mouse): seven false-positive classes the bots could not show, the water and lava model validated against swimming clients, the vehicle checks built against real riders, and real Wurst, Meteor, Baritone and (source-audited, behind a network jail) ThunderHack modules against Augur. |
| [crystal-pvp.md](crystal-pvp.md) | Round 8: how AutoTotem, crystal auras and crystal macros work (Meteor, ThunderHack, LiquidBounce, ClickCrystals), what another anticheat's published checks do (source-available under a noncompete licence: ideas only), the totem probe and the checks that use the fact that crystals never move, tested on bots, real vanilla clients and real modules, and the search for crystal PvP recordings. |
| [mace-pvp.md](mace-pvp.md) | Round 9: how mace PvP is automated (eleven open-source mace mods, Meteor, Wurst, LiquidBounce), what a vanilla tick allows (ActionOrder), the first public data on real players' hotbar-key timing (markov-ai gaming dataset) and what it changed in AttributeSwap, the Guard mitigation layer, and the results on bots, real vanilla mace PvP and real modules. |
| [jail.md](jail.md) | Round 10: the client jail. Every third-party client in its own Windows AppContainer and job object on a jail drive, with a named-pipe relay as its only connection, what that was verified to block, the problems getting a real game to run inside, the Windows Sandbox (Hyper-V) runner for cheat clients, and the static audit of Meteor Rejects. |
| [sandbox.md](sandbox.md) | Round 11: cheat clients inside Windows Sandbox (a disposable Hyper-V VM with no network adapter) with a malware monitor: Sysmon, fake credentials with read auditing, a JVM agent that sends every host-name lookup to a fake internet, snapshots, a per-client report against vanilla clients; verified with a stealer-like canary and vanilla controls; what it cannot see. |
| [clients-r11.md](clients-r11.md) | Round 11: new open-source clients (Meteor Rejects, MeteorPlus, glazed, Trouser-Streak, Asteroide, Aoba) audited from source and jar, run in the sandbox at closet, medium and blatant settings with their monitor verdicts; legit mod sets; ten "free client" lure repositories that are malware delivery. |
| [exemptions-and-lag.md](exemptions-and-lag.md) | Round 12: the engine's exempt environments (every block with a random render offset, so every grass tuft and flower, plus scaffolding, powder snow and bubble columns), how they are simulated now, the gaps real clients found, and Probe/Lag: fake lag that reacts to a nearby enemy, caught with near and far decoys. |
| [solid-things-and-blackout.md](solid-things-and-blackout.md) | Round 13: trapdoor ladders, shulker boxes and solid entities (boats, shulkers, a boat's own push) simulated instead of skipped, scaled opponents' hitboxes, NaN steering input, the Ely Bounce and cobweb-breaking reports, why Probe/Aim misses Wurst's AimAssist (closest-point aim, a one-degree dead band, per-frame gain), and the BlackOut addon and a crystal optimizer in the sandbox. |
| [fitts-scale-and-vault.md](fitts-scale-and-vault.md) | Round 14: Inventory/Fitts (humanised stealers whose pace ignores how far apart the slots are, against 10,750 real inventory moves from the VPT recordings), the player's own scale simulated, anchor and bed optimizers' collision clip, the sealed client store (vaults, fetching inside a networked VM, what Defender had actually deleted), and LeavesHack, WaveXinAddon and HCsCR in the sandbox. |
| [ghost-and-mobs.md](ghost-and-mobs.md) | Round 15: Probe/Ghost (an invisible player in front of the client at a coin-chosen side: vanilla draws nothing of it, so the test needs no reaction-time bound; which clients' auras and assists target invisible players), mob pushes simulated (every living mob pushes the player on the client), a rocket-box bypass report reproduced, and the bots' rocket physics fixed. |
| [newer-clients.md](newer-clients.md) | Round 16: real 1.21.4 clients through ViaVersion for the first time (what changed in the client's movement code from 1.21.2 on, read from the decompiled client, and the before/after in every real-client arena), two elytra details they exposed, and three new open-source addons (meteor_tianyi, CapyAddon, PathSeeker) in Windows Sandbox. |
| [bypass-reports-2026.md](bypass-reports-2026.md) | The bypasses reported publicly in 2026 and the new anticheat-specific client modes, each tested against Augur (round 7): a KeepSprint slot-swap disabler and boat fly that beat 0.6.0, the teleport-confirm cancel, cobweb breaking, mount speed and fly, and what the forums said. |

## Ground rules

- **Concepts, not code.** The open-source anticheats and clients studied are GPL-3.0. Their source was read to
  understand techniques. Nothing is copied, and every detection is written from vanilla behaviour
  (decompiled from the Paper 1.21.1 server jar) and from first principles.
- **Closed-source binaries are only read, never run.** No cheat binary was executed, unpacked at
  runtime, or authenticated against its vendor. No client was downloaded from unofficial sources.
- **Cheat behaviour exists only as harness bots.** Every technique is reproduced as a scripted
  Mineflayer profile, and the scenario runner refuses any host other than localhost. There is no
  Fabric/Forge cheat mod in this repository.

## Other anticheats

- **Open-source prediction anticheats** (GPL-3.0) were studied for concepts only. Shared ideas: a
  per-player world replica, transaction-based lag compensation, a prediction engine with
  uncertainty, and packet-order checks. Because the architectures match, bypasses reported
  against them are the first thing to test Augur against.
- **Closed, cloud-based anticheats** analyse packets off-server; only their public
  descriptions were available.
- **One source-available anticheat** is under a noncompete licence (PolyForm Perimeter), which
  forbids using it in a competing product. Augur is one, so its source was read for ideas only,
  and none of its code may be used in Augur in any form ([crystal-pvp.md](crystal-pvp.md)).

## Methods that are Augur's own

- Stream-order timer accounting (Timer/Clock) instead of wall-clock time.
- **Tick-banking detection**: stream-order ticks against answer arrival times, crediting catch-up only
  in the interval right after the answer batch a real frame stall produces (Timer/Balance).
- Aim-assist detection through visuomotor reaction latency (Aim/Smooth).
- The sprint-modifier desync model.
- Targeted relaxations that name the cheat.
- Backtrack as "explained only by an older snapshot".
- Crosshair-entry latency with miss rate for TriggerBot.
- Upper-bound reaction times from transaction tags (AutoTotem, ChestStealer, AutoFish).
- A block table read from the running server.
- **Entity visibility by transaction tag** (crystal ID prediction without any threshold).
- **Keepalive/ping ordering**: keepalives are answered on the network thread, so they prove the
  pings are waiting.
- **Swing-counted mining ticks** against the server's own break speed.
- Single-tick proof for in-tick order checks from the prediction engine.
- Modelling the client's block predictions until the server's sequence acknowledgement.
- **An over-approximated client dig model**: any STOP or ABORT it rejects is impossible, with no
  threshold.
- **Exact entity pushing** instead of a tolerance.
- **Verified position-less packets**: vanilla's 2e-4 send threshold is a constraint.
- **Real-player replay** of recorded human input as a calibration step.
- **Fluid physics checked cell by cell** against real clients' own surface heights and flow vectors.
- **Hidden fluid state as hypotheses**: swimming, submersion and the sprint flag at baseTick enumerated where uncertain, including the server's overwrite of the client's own flags.
- **An opt-in, anonymised gameplay recorder** whose recordings replay through any later build.
- **Randomized probes with an anytime-valid test**: random sideways shifts of the opponent in one
  player's packets (Probe/Aim) and placebo-controlled hidden decoy ores (Probe/Ore), scored by a
  betting martingale or likelihood-ratio CUSUM whose false-positive bound comes from the
  randomization itself (Ville, Lorden), with no human calibration data.
- **The probe's share of the client's view tracked exactly**: interpolation is linear, so the
  shifted and the unshifted views are both known, and passive aim statistics keep using the
  unshifted one.
- **Direction of sub-threshold residuals** (Simulation/Drift) instead of a larger per-tick
  tolerance.
- **Vehicle bounds from the mount's own attributes**, with vanilla's onGround reconstructed from
  positions (Y-first collision, swept step-ups) and ambiguous ticks judged by the larger reading.
- **A client-only totem probe**: an empty offhand shown to one client while the server's inventory
  is untouched, with a placebo arm, scored by a likelihood-ratio martingale on responding rounds
  (Probe/Totem).
- **Static entities as exact targets**: an end crystal never moves, so the server knows its box and
  its centre line to float precision, and exact aim at it or a missed box is decided without
  interpolation uncertainty (Hitbox on crystals, AutoCrystal/Exact).
- **Face-centre cursors** (Place/Exact), with the null measured on real players' placement rays.
- **Real PvP replays as calibration** for latency-based aim checks: clientbound recordings give the
  client's own receive order, so "processed before this tick" is known without the server's pings.
