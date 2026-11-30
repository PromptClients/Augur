# Bypass reports, 2026

Round 7 (v0.7.0) went through the bypasses reported against Grim in 2026, the anticheat-specific
modes added to open-source clients since round 3, and the Minecraft sections of MPGH, elitepvpers
and UnknownCheats, and tested each technique that applies to Augur. Augur shares Grim's
architecture (a prediction engine with transaction-based lag compensation), so a trick written
against Grim is the first thing to try against Augur.

**Sources** (read through the `forum-research` and `unknowncheat` research servers, 2026-11-28):
GrimAnticheat/Grim issues labelled `bypass` (#2468-#3039), LiquidBounce PR #9504 (its table of
anticheat-specific modes), the Minecraft forums of MPGH, elitepvpers and UnknownCheats. Forum and
issue claims are unverified until reproduced; the "verified" column says how each was checked.
Grim and the clients are GPL-3.0: only the ideas were taken, no code.

**Verification:** **H** a harness bot reproduces it on localhost, with a legit counterpart kept
clean; **R** a real client (official open-source release, localhost only) runs it; **U** a unit
test; **–** reasoned only.

## Techniques tested

| report | technique | Augur 0.6.0 | Augur 0.7.0 | verified |
|---|---|---|---|---|
| [Grim #2849](https://github.com/GrimAnticheat/Grim/issues/2849) (2026-08-20), LiquidBounce `DisablerGrimKeepSprint` | Two held-slot packets (slot+1, back) before every attack, so an anticheat that resets its attack-cooldown model per slot packet believes the hit was not charged and stops requiring the 0.6x sprint-hit slowdown; then KeepSprint. | **bypassed**: any slot packet in the last 5 ticks made the hit "uncertain" (A/B: 28 sprint hits, no alert) | Vanilla compares the main-hand item once per tick (`Player.tick`, after the tick's attacks), on both sides, so only the slot held at each tick's end counts. A switch away and back inside one tick changes nothing; KeepSprint/Slowdown catches the bot at 6.6 s. A changed tick-end slot now also restarts the strength ticker (it used to be ignored, which was a small false-positive risk). | H (`keepsprint_swap`, A/B against 0.6.0) |
| [Grim #2991](https://github.com/GrimAnticheat/Grim/issues/2991) (2026-10-31, open) | Cancelling ACCEPT_TELEPORTATION after a server teleport. The vanilla server then ignores every movement packet (the player looks frozen to everyone else) and still accepts hits within its 6-block interaction allowance of the frozen spot, while the client moves on. | partial: the frozen-vs-real offsets showed up in Simulation/Offset (22 s), the missing confirm itself was not checked | **BadPackets/Teleport (unconfirmed)**: vanilla sends the confirm from inside `handleMovePlayer`, before it processes any later packet, so answering a ping sent after the teleport while the teleport is unconfirmed is impossible. Deterministic, first teleport; caught at 4.2 s. | H (`tpskip`, `legit_tp`), U |
| [Grim #3039](https://github.com/GrimAnticheat/Grim/issues/3039) (2026-11-22, open), LiquidBounce NoWeb `GrimBreak` | Walking through cobwebs at full speed by breaking each web it touches with correctly paced digs, removing it client-side at once. | caught (unknown before this round) | NoWeb/Stuck: the web exists in Augur's view of the client's world until the dig finishes, so the unslowed ticks before it are flagged (2.8 s). A legit counterpart that breaks webs and stays slowed until the STOP is clean. | H (`noweb_break`, `legit_webbreak`) |
| [Grim #2983](https://github.com/GrimAnticheat/Grim/issues/2983) (2026-10-28), Meteor EntitySpeed, horse-fly addons | Mount speed and mount flight: the rider's client moves its mount and reports VEHICLE_MOVE; the vanilla server only refuses moves over 10 blocks or 0.25 blocks of collision disagreement. | **bypassed**: ridden mobs were not checked at all | **Vehicle/Speed, Vehicle/Fly** (new): the mount's horizontal move against vanilla's friction-and-acceleration bound from its own speed attribute; airborne vertical moves against gravity and both drags; jumps only after START_RIDING_JUMP, bounded by jump strength. Real Meteor EntitySpeed caught on a horse and a pig; vanilla riders on horses, donkeys, camels and pigs clean. | R (vanilla riders, Meteor 0.5.8) |
| [Grim #3021](https://github.com/GrimAnticheat/Grim/issues/3021) (2026-11-14), Meteor and Wurst BoatFly | Boat fly. | **bypassed**: BoatFly/Gravity existed but never ran (riding set Augur's general exemption, and the check returned on it) | BoatFly/Gravity runs while riding; Meteor BoatFly caught at 3.3 s, Wurst BoatFly at 4.8 s; vanilla boating on ice and water clean. | R |
| [Grim #2489](https://github.com/GrimAnticheat/Grim/issues/2489) (2026-02-14) | "Collide" speed near armor stands and other living entities (+0.06 per axis in the air). | caught: Augur models player pushes exactly and has no blanket tolerance near entities (round 3) | unchanged | – (mechanism covered by `collidespeed`) |
| [Grim #2479](https://github.com/GrimAnticheat/Grim/issues/2479) (2026-02-04) | Velocity: cancelling knockback, and accepting teleports with fake positions while holding transactions. | caught: velocity is required once its ping is answered; held pings are Disabler/Transaction | unchanged | – |
| [Grim #2802](https://github.com/GrimAnticheat/Grim/issues/2802) (2026-07-28, open) | Hitboxes on 1.9-1.21.1 clients: hits at the edge of the interpolation range the server cannot narrow (no CLIENT_TICK_END before 1.21.2). | same uncertainty (Reach/A and Hitbox/Aim accept every interpolation view the client could have rendered) | unchanged; a known limit of 1.21.1 | – |
| [Grim #2636](https://github.com/GrimAnticheat/Grim/issues/2636) (2026-05-01, open) | High jump from an opening shulker box's lid. | exempt: shulker boxes are dynamic blocks (no modelled shape), so the ticks are left out | unchanged; listed in [limitations](../limitations.md) | – |
| [Grim #3038](https://github.com/GrimAnticheat/Grim/issues/3038) (2026-11-22) | "Ely bounce": chained sprint-jump and elytra glides. | legal physics (Grim closed it as intended behaviour) | unchanged | – |
| [Grim #2843](https://github.com/GrimAnticheat/Grim/issues/2843) (2026-08) | Trusting a server plugin's forced swimming pose (GSit crawl). | not applicable: Augur derives swimming from fluid state and enumerates the server's flag overwrite as a hypothesis | unchanged | – |
| UnknownCheats [784661](https://www.unknowncheats.me/forum/minecraft/784661-trident-fly-2b2t-grim-ac.html) (2026-11-27) | Riptide "trident fly" against Grim, with held pongs and spoofed looks. | **open**: riptide exempts movement entirely (Bukkit `isRiptiding`) | unchanged; a riptide model is the next movement item ([limitations](../limitations.md)) | – |

Held pings, the core of several of these modes, are Disabler/Transaction (round 2) in Augur.

## Found while testing them

- **BoatFly/Gravity never ran.** Riding a vehicle sets Augur's general exemption ("vehicle"), and
  the check returned on it. Vehicle checks now have their own exemption rule.
- **Duplicate rotations while riding.** A riding client sends its rotation every tick whether it
  changed or not (`ClientPlayerEntity.tick`: LOOK before PLAYER_INPUT and VEHICLE_MOVE), so
  BadPackets/DuplicateRotation alerted on a boat rider who did not move the mouse (30 alerts in
  2.5 minutes). A real player riding a horse straight would have hit the same. The check skips
  riding ticks now.
- **Mounts vanished in the harness.** The real-client runner's server had `spawn-animals=false`,
  which makes vanilla discard every animal each tick, including summoned mounts. `--animals` turns
  it on with natural spawning off.

## What the forums said

- The common advice for beating simulation-based anticheats (UnknownCheats
  [746671](https://www.unknowncheats.me/forum/minecraft/746671-bypass-polar-ac-anti-cheat-killaura.html),
  April-July 2026, about Polar) is a client-side simulation that drops illegal moves, rotations
  snapped to the sensitivity grid, Bezier smoothing and movement correction. That is the
  "legal inputs" class from [beyond-simulation.md](beyond-simulation.md), which Probe/Aim and
  Aim/Smooth address through timing rather than legality.
- Vision-based aim (a YOLO model on screen captures, UnknownCheats 754642) aims at what is rendered,
  so it follows Probe/Aim's shifts; whether it does so within the probe's window depends on its
  capture-to-mouse latency. Not tested.
- DMA cheats (elitepvpers 5264892) are information cheats read from memory; X-ray through DMA is
  still X-ray to Probe/Ore. The thread itself found none.

## Real clients this round

Meteor 0.5.8 and Wurst 7.51.2 vehicle modules, and a new client, ThunderHack Recode 1.7, run for
the first time (round 3 had only read its Grim modes): source-audited, built without its native
libraries and run behind a network jail. Its Aura with Grim rotations, Velocity `GrimNew`,
Criticals `Grim` and Speed `GrimEntity2` were caught in 1.4-13.6 s; its AimBot `AimAssist` was not
separated. Details: [real-clients.md](real-clients.md).

## Reports from 2026-11-20 to 2026-11-29 (round 9)

| report | what it claims | Augur |
|---|---|---|
| [Grim #3047](https://github.com/GrimAnticheat/Grim/issues/3047) (2026-11-29) | Grim models firework boosts as an uncertainty box around plain gliding, so a client that cancels the boost can stop dead, hover, or reach 100+ b/s inside the box | Not applicable: Augur's glide tick applies vanilla's rocket update (`v += look * 0.1 + (look * 1.5 - v) * 0.5`) exactly, 0-3 boosts per tick, with no box; a cancelled or reshaped boost leaves an offset (Simulation/Offset, kind `elytra`). Not run with a bot. |
| [Grim #3038](https://github.com/GrimAnticheat/Grim/issues/3038) (2026-11-22) | "Ely bounce": sprint-jump, glide, land, repeat, steered by a module | Vanilla mechanics with automated inputs; Grim closed it as legitimate. Nothing to detect in the movement itself. |
| [Grim #3040](https://github.com/GrimAnticheat/Grim/issues/3040) (2026-11-23) | "Triple swapping": two slot changes before the hit to combine spear reach and mace damage (1.21.11) | Legit packet order (`SLOT, SLOT, ATTACK`): ActionOrder/Tick allows it and BadPackets/SlotBurst needs three. Spears do not exist in 1.21.1. |
| [Grim #3035](https://github.com/GrimAnticheat/Grim/issues/3035) (2026-11-23) | Rise client scaffold | Closed-source client; not run. |
| [UnknownCheats 784661](https://www.unknowncheats.me/forum/minecraft/784661-trident-fly-2b2t-grim-ac.html) "Trident Fly for 2b2t grim ac" (2026-11-28, source of a "Storm client" module, read as text) | Rocketless elytra flight with a Riptide trident anywhere: it sends placements of a block and water under the player that the anticheat records as client predictions but the server rejects ("fake block and water only the anticheat sees"), holds ping answers back (`PongHold`, up to 1 s) so the anticheat keeps them, and starts a spyglass or shield use before swapping the trident in, because newer Grim only accepts a riptide after a use | Not run (it needs a 1.21.2+ client). By its mechanism it should not work: Augur exempts riptide only when the *server* reports the spin attack, which needs real water or rain on the server, and it predicts only block items, never water; an ungranted push is unexplained movement for Simulation/Offset, and a held ping answer counts toward Disabler/Transaction. Riptide itself stays exempt (open since round 7). Unverified. |
| [LiquidBounce #9113](https://github.com/CCBlueX/LiquidBounce/issues/9113) (2026-08..11) | A bypass of the "MaceGuard" anti-macekill plugin | MaceKill's fake fall is an unexplained move; since 0.9.0 the move guard refuses the hit that follows ([mace-pvp.md](mace-pvp.md)). |

## Reports up to 2026-11-29 (round 10)

| report | what it claims | Augur |
|---|---|---|
| [Grim #2843](https://github.com/GrimAnticheat/Grim/issues/2843) (2026-08, open) | GSit's `/crawl` puts the player in the swimming pose on dry land (`setSwimming(true)` plus a client-side barrier over the head, or shulker boxes); Grim trusts the pose and grants swimming movement in the open | **Real gap in Augur up to 0.9.0, by code reading** (not reproduced with GSit): every tick in which not even a crouch fits was exempt as `crawl`, so with a barrier carried over the head a cheat could move freely. Fixed in 0.10.0: the forced crawl is simulated (0.6 box, crawl slowdown); only a box that starts inside blocks (a world desync) stays exempt, as `embedded`. Shulker-box crawls (entity collision) are still not modelled. |
| Grim #3039 (see above) | Cobweb NoSlow by breaking webs | Already covered: the `noweb_break` bot is caught by NoWeb/Stuck in 0.4-7 s in every gate since it was added; the web stays in Augur's view of the client's world until the client's own valid dig finishes. |
| [Grim #2802](https://github.com/GrimAnticheat/Grim/issues/2802) (open) | Hitbox expanders pass ~5% of hits within the interpolation uncertainty on 1.9-1.21.1 | Same class for Augur (Hitbox/Aim accepts every box the client could have rendered); the tick-proven segments narrow it where the client sends a packet every tick. |
| [Grim #3038](https://github.com/GrimAnticheat/Grim/issues/3038) | Ely bounce | Vanilla mechanics (see round 9). |
| UnknownCheats 784661 trident fly (round 9) | Riptide anywhere via fake water | **Riptide is simulated since 0.10.0**: the boost is a hypothesis only in the tick of a riptide release with a riptide trident in the used hand, at least 10 ticks of use, and water at the start box or rain at the feet or head (`Level.isRainingAt`). Movement on top of a boost, and boosts without water or rain, are unexplained. Validated on real clients (218 releases). |
| [WurstForum 1601](https://wurstforum.net/d/1601-what-does-wurst-do-vs-translation-exploits) (2026-05) | Servers detect mods through the sign/anvil translation-key exploit; Wurst and others defend against it | **Not adopted.** It reads what a player's client has installed through a vanilla data leak that Wurst's developer calls a security hole; clients already defeat it or make its filtering detectable. Augur stays behavioural. |

Clients surveyed this round (read as text only): **Marlow Client** (all-rights-reserved licence,
Minecraft 26.3 with a 1.21.11 branch, so not runnable here). Its 109 modules map what is popular
in late 2026: crystal (AutoHitCrystal, AutoPlaceCrystal, Surround), mace (AutoMace, LungeSwap,
PearlCatch, AutoWindcharge), **cart PvP** (InstaCart, XbowCart, CartRefill), UHC keybinds (lava,
water, web), HitSelect, STap/WTap, KBDisplacement, FakeLag, Blink, ShieldDrain, WebStun. The
same-tick ones (InstaCart's rail-cart-shot, keybind macros) fall under ActionOrder/Tick, Place/Multi
and HotbarMacro. **Meteor Rejects** (GPL-3.0, has a 1.21 build) was audited for a later run in the
VM ([jail.md](jail.md)). Leaked or decompiled builds of closed clients (several "Argon" repositories)
were not used.
