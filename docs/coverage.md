# Coverage of common cheat modules

Status: **H** = caught by a harness cheat bot (with a matching legit bot kept clean), **R** = also caught as a real Wurst module on a real client, **M** = caught as a real Meteor module on a real client ([research/real-clients.md](research/real-clients.md)), **D** = caught in recorded 2016 cheat-client data (HALData, [research/human-data.md](research/human-data.md)), **T** = caught as a real ThunderHack Recode module on a real client (0.7.0), **C** = caught as a real ClickCrystals module on a real client (0.8.0), **B** = caught as a real BlackOut module on a real client inside Windows Sandbox (round 13), **S** = caught as a real module of a newer client (Meteor Rejects, MeteorPlus, glazed, Trouser-Streak) on a real client inside Windows Sandbox (round 11, [research/clients-r11.md](research/clients-r11.md)), **L** = caught as a real LeavesHack or WaveXinAddon module (addons built against another prediction anticheat) inside Windows Sandbox (round 14, [research/fitts-scale-and-vault.md](research/fitts-scale-and-vault.md)), **U** = covered by unit tests or by a check whose mechanism the harness exercises in another form, **–** = not detected (see [limitations](limitations.md)). The per-technique view of the open-source clients' bypass modes is in [research/open-source-clients.md](research/open-source-clients.md).

| category | module | how Augur sees it | status |
|---|---|---|---|
| Combat | KillAura, MultiAura | MultiAura/Targets, NoSwing/Attack, PacketOrder/Post, Hitbox/Aim, Aim/*, Reach/A, Probe/Aim (aim that follows the probe's random shifts) | H, R (Killaura 0.9 s, KillauraLegit 9.4 s), M (4.8 s), D (Aim/Sensitivity: 61 of 75 2016 aura clips), L (LeavesHack Aura: 29.1 s) |
| | Silent aim, AimBot | Aim/Snap, Aim/Sensitivity, Hitbox/Aim | H |
| | Aim lock / rotation-smoothed aura (aims from the client's world state) | Aim/Smooth (lock verdict since 0.6.0), Probe/Aim (confirms, minutes) | H (`aimlock`: Aim/Smooth 16.7-17.9 s; Probe/Aim 224 s with every fight probed), M (Meteor KillAura: Probe/Aim after 169 probes) |
| | Silent rotations with movement correction ("MoveFix") | Aim/Smooth, Probe/Aim on the rotations; Input/MoveFix (experimental, off) on the keys | H (`movefix`: Aim/Smooth 16.6-18.1 s, Probe/Aim 230 s with every fight probed) |
| | AimAssist | Aim/Sensitivity (assists that set the rotation: off the mouse grid), Aim/Smooth (reaction latency), AutoClicker; experimental Aim/Reaction; Probe/Aim; Probe/Ghost (0.14.0, assists that target invisible players) | H (bot assists), S (glazed speed 2: 8.0 s; Rejects speed 3: 7.6 s; Rejects defaults wandering: Probe/Ghost 197.9 s); – for low-gain mouse-level assists that skip invisible players (Wurst 7.51.2 defaults) or barely act headless (ThunderHack) |
| | TriggerBot | TriggerBot/Latency; Backtrack/Stale and Reach/A when it attacks after a delay without a new crosshair check | H, R (27.9 s; closet range 3.0: 30.1 s), S (glazed HumanTriggerBot: 78.6 s) |
| | Reach, Hitbox expansion | Reach/A, Hitbox/Aim | H, R (0.4 s) |
| | AutoClicker | AutoClicker/Distribution, PacketOrder/Post (clicks sent after the movement packet) | H (uniform-random clickers), M (12.2 s) |
| | "Human" log-normal click timing (i.i.d. intervals, σ 0.45) | – (not separated reliably; see limitations) | – |
| | Criticals | Simulation/Offset (`criticals`), GroundSpoof/NoGround | H (criticals_packet), R (10.3 s), M (12.7 s) |
| | KeepSprint (incl. the slot-swap disabler, 0.7.0) | KeepSprint/Slowdown | H (`keepsprint_swap` 6.6 s) |
| | SprintReset / W-Tap / SuperKnockback (packet) | SprintReset/Order | H |
| | Backtrack / fake lag | Backtrack/Stale, Reach/A | H |
| | AutoBlock | AutoBlock/Shield, AutoBlock/Release | H |
| | HitSelect | – (a timing choice a human can make) | – |
| Crystal / anchor / mace | AutoCrystal / CrystalAura (ID predict) | BadPackets/Entity, AutoCrystal/Timing | H |
| | AutoCrystal / CrystalAura (rotating, no ID predict) | AutoCrystal/Exact (rotation exactly at the crystal's base/centre/top), Place/Exact (face-centre cursor), Reach/A (default ranges 4.5-5), WallHit, AutoCrystal/Timing, PacketOrder/Post | H (`crystalaura_exact` 1.6 s), M (CrystalAura: Place/Exact and AutoCrystal/Exact within 0.2 s of its first crystal), T (AutoCrystal 34 s, its bypass rotation mode 3.2 s), L (LeavesHack AutoCrystal: Inventory/Rotate 2.2 s, Place/Exact) |
| | CrystalAura without rotations | Hitbox/Aim (crystals since 0.8.0: their box is exact), Place/Rotation, PacketOrder/Post | H (`crystalaura_norot`), M (rotate=false: within 0.3 s of its first crystal) |
| | Crystal aura rounding rotations to the mouse grid, breaking 2+ ticks late | Reach/A, WallHit, Place/* only | – (see limitations) |
| | Crystal macros (ClickCrystal, CrystalSwitch: a punch on obsidian becomes a placement) | Dig/Sequence (the cancelled START leaves an ABORT without a dig), Place/Rotation (corner cursor), HotbarMacro/Interact | C (22-56 s) |
| | AutoAnchor, MidClickPearl, AutoSwitch | HotbarMacro/Interact, Place/Exact | M (AnchorAura: Place/Exact 1.1 s, once), L (LeavesHack AutoAnchor: BadPackets/Slot 0.5 s, Place/Exact), U |
| | Mace attribute swap, ShieldBreaker | AttributeSwap/RoundTrip | U |
| | Surround, AutoTrap, AutoWeb, BedAura, PistonAura | Place/Exact (face-centre cursor, 0.8.0), Place/Rotation, Place/Multi, Place/Face | H (surround), M (Surround: Place/Exact 0.7 s) |
| | AntiSurround / CityBoss, SpeedMine | FastBreak/Ticks, Dig/Geometry | H (fastbreak) |
| | Instant re-break, SpeedMine "bypass" ABORTs | Dig/Sequence | H (rebreak) / U |
| Inventory | AutoTotem (refill on the pop tick) | AutoTotem/Reaction, Inventory/* (clicks without a screen while moving) | H, M (Strict: Inventory/Rotate 42.6 s, AutoTotem/Reaction 59 s), T (default mode: AutoTotem/Reaction 17.8 s) |
| | Inventory Profiles Next's Auto Refill (a "legit" mod) refilling a popped totem | AutoTotem/Reaction (3.3 ms), Probe/Totem (12 of 12 fake empty offhands refilled), Inventory/Move and /Rotate | S (round 11; documented in research/clients-r11.md) |
| | AutoTotem with a delay, or that pauses to look legit | Probe/Totem (a fake empty offhand only it refills, 0.8.0), Inventory/* | H (`autototem_delay`, `autototem_still`: Probe/Totem only), M (delay 5: Inventory 23.8 s, Probe/Totem 304 s) |
| | AutoDoubleHand (hotbar totem the moment the offhand one pops) | AutoTotem/Reaction (slot switch) | H (`autodoublehand`) |
| | AutoArmor, InventoryManager, InvMove | Inventory/Rotate, /Move, /Action, /Instant, /ClickSpeed | H (invmove), L (LeavesHack AutoArmorPlus: Inventory/Instant 0.7 s) |
| | InvMove "close swap" (close after every click) | Inventory/Instant | H (invmove_swap) |
| | ChestStealer | ChestStealer/Burst, /Reaction, Inventory/Unseen | H |
| | "Humanised" ChestStealer / InventoryCleaner (random 2-4 ticks, 100 ms plus a random part) | Inventory/Fitts (pace that ignores the distance between slots; about a dozen loot chests) | H (`stealer_tick` 64-90 s, `stealer_ms` 60-88 s in 240 s sessions), M (Meteor auto-steal "humanised", 120 ms + random 0-100 ms: 209 s, caught by nothing else), and Inventory/Fitts also on Meteor's defaults (~160 s), ThunderHack ChestStealer (~70 s) and Wurst AutoSteal (~240 s), which ChestStealer/Reaction caught first (29-75 s) |
| | AutoPot, AutoSoup, AutoXP | UseRotation/Mismatch, /Snap, FastUse/Interval | U |
| | FastUse, FastPlace | FastUse/Interval, FastPlace/Interval | H (fastplace) |
| | NoSlowdown | NoSlow/ItemUse | U (legit shield slowdown kept clean) |
| | NoSlow "re-use" / "offhand interact" / "slot switch" modes | BadPackets/UseWhileUsing, BadPackets/SlotBurst, NoSlow/ItemUse | H |
| | Scaffold, SafeWalk | Place/Rotation, Place/Face, Simulation/Offset | H (scaffold), L (LeavesHack scaffold+: BadPackets/Slot 18.7 s, Place/Exact, Place/Rotation) |
| | AutoFish | AutoFish/Reaction | U |
| | AutoTool, AutoEat | – (humans do the same, just slower) | – |
| Movement | Velocity / AntiKB | Velocity/Horizontal, Simulation (`velocity`) | H, R (AntiKnockback 8.7 s), M (11.7 s; closet 85%: 4.1 s; closet bundle with 90%: 10.1 s) |
| | Velocity "dig" / duplicate-exempt modes | Dig/Sequence, BadPackets/DuplicateRotation, Velocity | H (velocity_dig) |
| | Speed "collide" (boost near entities) | Simulation/Offset (exact entity push) | H (collidespeed; legit_crowd clean) |
| | JumpReset | Velocity/JumpReset (supporting signal; real players hit the exact tick in 1.4% of 2,956 knockbacks, round 11) | H (off the default list), S (glazed JumpResetMacro: 185 s) |
| | S-tap / W-tap macros (back key on the attack tick for exactly two ticks) | – (legal inputs; only the regularity is evidence) | – (glazed TapResetMacro, round 11) |
| | NoJumpDelay | – (unknowable on 1.21.1: a released and re-pressed jump key does the same) | – (Meteor Rejects, round 11) |
| | Fly, Speed, Bhop, Strafe, Y-Port, LongJump, HighJump, Step, ReverseStep, Spider, FastLadder, IceSpeed, AntiLevitation | Simulation/Offset | H (speed, fly) / U; R: Flight 0.9 s, HighJump 0.8 s, Glide 1.2 s, BunnyHop 4.7 s, SpeedHack 5.2 s, Spider 18.9 s, Step (Simple) 42.8 s; M: Speed 0.8 s, Flight 0.7 s, Step (Spider not reached in 150 s) |
| | AirJump | Fly/AirJump | U |
| | NoFall | GroundSpoof/NoFall | H, M (14 s) |
| | NoFall "status packet" landing | Simulation/Offset (`no-position`) | H (nofall_status; legit_fall clean) |
| | Jesus (solid water) | Simulation/Offset (`jesus`), GroundSpoof/NoFall | H, M (Solid 18 s) |
| | Jesus "bob" / dolphin modes, swim fly, water and lava speed | Simulation/Offset (fluid physics since 0.5.0) | H (waterspeed), M (Bob 11 s) |
| | Velocity / AntiKB while in water | Simulation/Offset (`velocity`) | H (velocity_lake) |
| | NoWeb | NoWeb/Stuck | H |
| | NoWeb "dig" mode (START+ABORT+STOP on the web) | Dig/Sequence, NoWeb/Stuck | H (noweb_dig) |
| | ElytraFly, ElytraBoost | Simulation/Offset (`elytra`) | H (elytrafly) / U (boost), L (WaveXin Better Elytra Fly 0.6 s; LeavesHack FireworkElytraFly's chestplate-swap "durability" mode: Inventory/Rotate 25.6-37.4 s, Simulation/Offset) |
| | Fall-flying spam without an elytra | BadPackets/FallFlying, Simulation/Offset | H (elytra_spam) |
| | BoatFly | BoatFly/Gravity (live since 0.7.0) | R (4.8 s), M (3.3 s) |
| | Phase, VClip, HClip | Simulation/Offset, BadPackets/Position | U |
| | EntitySpeed, mount fly, horse high jump | Vehicle/Speed, Vehicle/Fly (0.7.0; striders on lava are exempt) | M (horse 24.6 s, pig 13.2 s), U |
| | Mount fly with NaN steering input (a public horse-fly addon) | BadPackets/Steer (0.12.0: refused), Vehicle/Speed, Vehicle/Fly | U |
| | Fly, speed and FastClimb on trapdoor ladders, beside shulker boxes, on parked boats | Simulation/Offset (0.12.0; those ticks were exempt or unexplained before) | U (FastClimb on a trapdoor ladder, speed beside closed shulker boxes, glide off a boat), real clients in the `solid` arena clean |
| Packets | Timer | Timer/Clock | H, R (5.8 s) |
| | Slow timer (1.0025-1.015, e.g. Meteor Timer 1.005) | Timer/Drift (round 11): the answer-arrival balance climbing steadily for 30-150 s | U, M (Meteor Timer 1.01: 39.9 s, 1.005: 62.9 s, 1.003: 91.9 s; 0.10.0 without it: not caught) |
| | TickBase / TimerRange / timer shift (banked ticks) | Timer/Balance | H (tickbase) |
| | PingSpoof, transaction disablers | Disabler/Transaction, BadPackets/Transaction | H |
| | Blink / pulse | – directly; its reach/knockback effect is neutralised; a frozen position the client moves on from is a Simulation offset | S (MeteorPlus Freeze: 1.1 s) |
| | Freecam, GhostHand | Place/Rotation, Dig/Geometry, WallHit/Blocks | U |
| | Nuker | Dig/Geometry, Dig/Sequence, FastBreak/Ticks | R (Nuker 4.2 s, SpeedNuker 0.4 s), L (LeavesHack Nuker+ with its packet mining: Dig/Sequence 5.1 s) |
| | Crasher, PacketSpammer | BadPackets/Flood (+ optional kick), BadPackets/Position | U |
| | Derp / SpinBot | BadPackets/Pitch, Aim/Sensitivity | D (2016 "derp" aura) |
| | AntiHunger | Simulation/Offset (sprint spoof), GroundSpoof | U |
| | Regen / FastHeal | server-authoritative since 1.9; packet-rate variants hit Timer | U |
| | X-Ray, Baritone `#mine` (walks to ores it knows from loaded chunks) | Probe/Ore (placebo-controlled decoy ores; evidence builds over a mining session) | U, real Baritone 1.11.3 (caught after 2.8 minutes of mining; `legitMine` clean); harness `xray`: 40% sent against 10% in 4 minutes, not yet alerting |
| | AntiBot | not a cheat to detect (it hides fake players from auras) | – |

**Tolerance riding (0.6.0).** Speed and glide modes that stay below the engine's per-tick
threshold ("inside the prediction's envelope"): Simulation/Drift, H (`tolerance_speed` 2.2-2.6 s,
`tolerance_glide` 7.6-11.4 s).

**Round 15 additions** (0.14.0): Probe/Ghost on real clients wandering alone in Windows Sandbox,
times after the module was switched on ([research/ghost-and-mobs.md](research/ghost-and-mobs.md)).

| category | module | how Augur sees it | status |
|---|---|---|---|
| Combat | Auras with an invisibility filter off (most defaults): Meteor KillAura, LeavesHack Aura, BlackOut Kill Aura+ | Probe/Ghost (an invisible player in front, a coin picks the side) | M (120.7 s), L (123.9 s), B (123.5 s); H (`killaura_nearest` 74.8-97.7 s) |
| Combat | Kill aura limited to a field of view in front (Wurst Killaura at FOV 120) | Probe/Ghost; Simulation/Offset for its silent rotation | R (Probe/Ghost 182.3 s; Simulation/Offset 20.3 s) |
| Combat | Aim assists that target invisible players: Meteor Rejects AimAssist (defaults), Wurst AimAssist with its filter off | Probe/Ghost | S (197.9 s), R (188.0 s) |
| Combat | Wurst AimAssist (defaults: skips invisible entities), ThunderHack AimBot's AimAssist mode, ThunderHack Aura wandering | – (Probe/Ghost needs a target the module takes; ThunderHack's responses were weak) | – |
| Movement | Elytra rocket "box" (rocket boost cancelled, speed chosen inside another anticheat's allowed box: diagonal 1.68 b/t, dead stops) | Simulation/Offset (the rocket update is simulated) | H (`fireworkbox` 3.5-4.5 s) |
| Movement | Standing or walking among mobs (legit; not a cheat) | mob pushes simulated: 0 of 4 real clients flagged (all 4 with the 0.13.0 engine) | U, real clients |

**Round 13 additions** (0.12.0): the BlackOut addon (Meteor 0.5.8, crystal PvP and anarchy modules)
in Windows Sandbox, status **B**, times after the module was switched on
([research/solid-things-and-blackout.md](research/solid-things-and-blackout.md)).

| category | module | how Augur sees it | status |
|---|---|---|---|
| Combat | Kill Aura+, Anti Aim (server-side spin) | Reach/A, Backtrack/Stale, PacketOrder/Post, KeepSprint/Slowdown, Hitbox/Aim; Anti Aim: Simulation/Offset, Sprint/Omni | B (23.5 s, 0.5 s) |
| Crystal | Auto Crystal+ (instant place and break), Offhand+ (AutoTotem) | Place/Exact, Place/Rotation; Inventory/Rotate, AutoTotem/Reaction, Probe/Totem | B (7.1 s, 17.5 s) |
| Movement | Speed+, Flight+, Step+, Packet Fly, Jesus+ | Simulation/Offset, Timer/* (Step+), BadPackets/Position and /Teleport (Packet Fly) | B (1.4 s, 2.7 s, 7.8 s, 0.4 s, 4.4 s) |
| Movement | Strict No Slow (same-slot resend after each use, with Meteor's NoSlow) | NoSlow/ItemUse, BadPackets/Slot | B (0.2 s) |
| Packets | Ping Spoof (keep-alives and pongs held) | Simulation/Offset and Velocity/Horizontal (knockback applied before the preceding ping was answered), BadPackets/Transaction | B (6.1 s) |
| Packets | Tick Shift (banks ticks while no movement packet goes out, spends them at timer 2) | Timer/Balance | B (5.3 s and 3.7 s standing still then sprinting; a vanilla client doing the same stayed clean) |
| Legit | Marlow's Crystal Optimizer (removes a struck crystal on the client at once) | not a cheat: crystal timing checks must stay quiet | clean in crystal PvP (2 clients) |

**Round 9 additions** (0.9.0, mace PvP; [research/mace-pvp.md](research/mace-pvp.md)). "Refused"
means the Guard layer stops the effect of the packets as well as the checks flagging them.

| category | module | how Augur sees it | status |
|---|---|---|---|
| Mace | Fall-height spoofing for smashes (Wurst MaceDMG, LiquidBounce MaceKill, Meteor Criticals' smash-attack option) | Simulation/Offset, BadPackets/Position, GroundSpoof/NoGround, Timer/Clock; **Guard move refuses the hit** | H (`mace_spoof` 0.4-1.4 s), R (MaceDMG), M (Criticals 2.7 s) |
| | Instant ("0-tick") auto stun slam: axe hit, swap, mace hit in one tick | ActionOrder/Tick (attack-slot-attack), BadPackets/SlotBurst | H (`stunslam` 0.5-3.9 s) |
| | Auto stun slam from END_CLIENT_TICK (BetterMaceSwap pattern) | PacketOrder/Post, ActionOrder/Tick, AttributeSwap/RoundTrip | H (`stunslam_post` 0.9-3.5 s) |
| | Silent breach / attribute swap (swap, hit, swap back in one tick) | ActionOrder/Tick (attack-then-slot), AttributeSwap/RoundTrip (rate) | H (`breachswap_silent` 0.6-0.8 s) |
| | Manual attribute swap (hotbar key in the click's tick) | legitimate; no check (recorded players do it 18% of the time) | – (by design) |
| | Instant pearl catch (pearl, swap, wind charge in one tick) | ActionOrder/Tick (use-slot-use), HotbarMacro/Interact, BadPackets/SlotBurst | H (`pearlcatch` 9-11 s) |
| | Wind-charge macro with a silent pitch | UseRotation/Mismatch, ActionOrder/Tick, HotbarMacro/Interact | H (`windcharge_macro` 11 s) |
| | Elytra / chestplate swapper (equip by right-click, swap back) | ActionOrder/Tick, HotbarMacro/Interact | H (`elytraswap` 9 s) |
| | Smash assist / auto mace (aim and click while falling) | the aim checks, TriggerBot/Latency, Probe/Aim | U (no dedicated bot) |
| | Same-tick stun slam with a 1-tick gap, swap back after 2+ ticks | AttributeSwap/RoundTrip only if it goes back within a tick | – (looks like a fast hand; see limitations) |
| Crystal | Break and place in the same tick | ActionOrder/Tick (entity-and-block, use-then-attack) | U |
| Combat | Entity interactions beyond reach (entity aura, auto-mount) | Guard reach refuses them | U |

**Round 7 additions** (0.7.0):

| category | module | how Augur sees it | status |
|---|---|---|---|
| Exploit | Teleport-confirm cancel (frozen on the server, moving on the client) | BadPackets/Teleport (unconfirmed) | H (`tpskip` 4.2 s) |
| Movement | NoWeb by breaking webs | NoWeb/Stuck | H (`noweb_break` 1-7 s) |
| Movement | Round 11 modules: Rejects PacketFly, Glide, FullFlight, Jetpack, Boost; Trouser-Streak TPFly, FlightAntikick | BadPackets/Teleport (PacketFly 0.4 s), Simulation/Offset (all others, 0.7-5.2 s), GroundSpoof/NoGround | S |
| Combat | Round 11 modules: Rejects KnockbackPlus; glazed BreachSwap; Trouser-Streak MaceKill; Meteor Criticals Jump mode; Meteor KillAura at range 3.0 | SprintReset/Order, BadPackets/DuplicateAction (KnockbackPlus 6.9 s); PacketOrder/Post, AttributeSwap/RoundTrip (BreachSwap 10.1 s); BadPackets/Position (MaceKill 0.3 s); Reach/A, Backtrack/Stale (Jump criticals 17 s); Simulation, Aim/Sensitivity, Aim/Smooth, Probe/Decoy (closet aura 25-62 s) | S, M |
| Combat | ThunderHack Aura and Criticals (anticheat-bypass modes) | Simulation/Offset, Reach/A, Hitbox/Aim, Aim/Snap, Backtrack/Stale, Timer | T (1.4 s, 3.9 s) |
| Movement | ThunderHack Velocity and Speed (anticheat-bypass modes) | Simulation/Offset, Dig/Sequence | T (2.9 s, 13.6 s) |

**Round 10 additions** (0.10.0):

| category | module | how Augur sees it | status |
|---|---|---|---|
| Combat | KillAura with 360-degree targeting (also packet-only auras that attack without turning) | Reach/A, Aim/Sensitivity, Aim/Smooth; Probe/Decoy (a player shown behind the client at a coin-chosen mirror spot) confirms suspects | H (`killaura_nearest`: Reach/A 0.3-1.4 s, Aim/Sensitivity 8.2 s; Probe/Decoy 91.8 s at 50 ms, not within 240 s at 200 ms, in the default suspects mode; 124-157 s with every player probed) |
| Combat (bed wars) | AntiFireball (hits every incoming fireball) | Probe/Decoy (fireball decoys, 30% of rounds) | U |
| Movement | Trident fly (riptide boosts without water or rain, speed on top of a boost) | Simulation/Offset (riptide simulated since 0.10.0, exempt before) | U; vanilla riptide on real clients explained (0 legit alerts in the final run) |
| Movement | Movement cheats in a plugin-forced crawl (GSit `/crawl`) | Simulation/Offset (crawling simulated since 0.10.0, exempt before) | U |
| Combat (cart PvP) | InstaCart (rail, cart and shot in one tick) | ActionOrder/Tick (use, slot, use), Place/Multi, Place/Exact (the macro builds its clicks from the block) | H (`instacart`: Place/Exact 4.9-6.2 s, ActionOrder/Tick and Place/Multi 7.0-13.3 s) |
