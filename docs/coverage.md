# Coverage of common cheat modules

Status: **H** = caught by a harness cheat bot (with a matching legit bot kept clean), **R** = also caught as a real Wurst module on a real client, **M** = caught as a real Meteor module on a real client ([research/real-clients.md](research/real-clients.md)), **D** = caught in recorded 2016 cheat-client data (HALData, [research/human-data.md](research/human-data.md)), **T** = caught as a real ThunderHack Recode module on a real client (0.7.0), **C** = caught as a real ClickCrystals module on a real client (0.8.0), **U** = covered by unit tests or by a check whose mechanism the harness exercises in another form, **–** = not detected (see [limitations](limitations.md)). The per-technique view of the open-source clients' bypass modes is in [research/open-source-clients.md](research/open-source-clients.md).

| category | module | how Augur sees it | status |
|---|---|---|---|
| Combat | KillAura, MultiAura | MultiAura/Targets, NoSwing/Attack, PacketOrder/Post, Hitbox/Aim, Aim/*, Reach/A, Probe/Aim (aim that follows the probe's random shifts) | H, R (Killaura 0.9 s, KillauraLegit 9.4 s), M (4.8 s), D (Aim/Sensitivity: 61 of 75 2016 aura clips) |
| | Silent aim, AimBot | Aim/Snap, Aim/Sensitivity, Hitbox/Aim | H |
| | Aim lock / rotation-smoothed aura (aims from the client's world state) | Aim/Smooth (lock verdict since 0.6.0), Probe/Aim (confirms, minutes) | H (`aimlock`: Aim/Smooth 16.7-17.9 s; Probe/Aim 224 s with every fight probed), M (Meteor KillAura: Probe/Aim after 169 probes) |
| | Silent rotations with movement correction ("MoveFix") | Aim/Smooth, Probe/Aim on the rotations; Input/MoveFix (experimental, off) on the keys | H (`movefix`: Aim/Smooth 16.6-18.1 s, Probe/Aim 230 s with every fight probed) |
| | AimAssist | Aim/Smooth (reaction latency), AutoClicker; experimental Aim/Reaction | H (bot assists); – for Wurst's and ThunderHack's low-gain assists |
| | TriggerBot | TriggerBot/Latency | H, R (27.9 s) |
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
| | AutoCrystal / CrystalAura (rotating, no ID predict) | AutoCrystal/Exact (rotation exactly at the crystal's base/centre/top), Place/Exact (face-centre cursor), Reach/A (default ranges 4.5-5), WallHit, AutoCrystal/Timing, PacketOrder/Post | H (`crystalaura_exact` 1.6 s), M (CrystalAura: Place/Exact and AutoCrystal/Exact within 0.2 s of its first crystal), T (AutoCrystal 34 s, GRIM mode 3.2 s) |
| | CrystalAura without rotations | Hitbox/Aim (crystals since 0.8.0: their box is exact), Place/Rotation, PacketOrder/Post | H (`crystalaura_norot`), M (rotate=false: within 0.3 s of its first crystal) |
| | Crystal aura rounding rotations to the mouse grid, breaking 2+ ticks late | Reach/A, WallHit, Place/* only | – (see limitations) |
| | Crystal macros (ClickCrystal, CrystalSwitch: a punch on obsidian becomes a placement) | Dig/Sequence (the cancelled START leaves an ABORT without a dig), Place/Rotation (corner cursor), HotbarMacro/Interact | C (22-56 s) |
| | AutoAnchor, MidClickPearl, AutoSwitch | HotbarMacro/Interact, Place/Exact | M (AnchorAura: Place/Exact 1.1 s, once), U |
| | Mace attribute swap, ShieldBreaker | AttributeSwap/RoundTrip | U |
| | Surround, AutoTrap, AutoWeb, BedAura, PistonAura | Place/Exact (face-centre cursor, 0.8.0), Place/Rotation, Place/Multi, Place/Face | H (surround), M (Surround: Place/Exact 0.7 s) |
| | AntiSurround / CityBoss, SpeedMine | FastBreak/Ticks, Dig/Geometry | H (fastbreak) |
| | Instant re-break, SpeedMine "bypass" ABORTs | Dig/Sequence | H (rebreak) / U |
| Inventory | AutoTotem (refill on the pop tick) | AutoTotem/Reaction, Inventory/* (clicks without a screen while moving) | H, M (Strict: Inventory/Rotate 42.6 s, AutoTotem/Reaction 59 s), T (Matrix mode: AutoTotem/Reaction 17.8 s) |
| | AutoTotem with a delay, or that pauses to look legit | Probe/Totem (a fake empty offhand only it refills, 0.8.0), Inventory/* | H (`autototem_delay`, `autototem_still`: Probe/Totem only), M (delay 5: Inventory 23.8 s, Probe/Totem 304 s) |
| | AutoDoubleHand (hotbar totem the moment the offhand one pops) | AutoTotem/Reaction (slot switch) | H (`autodoublehand`) |
| | AutoArmor, InventoryManager, InvMove | Inventory/Rotate, /Move, /Action, /ClickSpeed | H (invmove) |
| | InvMove "close swap" (close after every click) | Inventory/Instant | H (invmove_swap) |
| | ChestStealer | ChestStealer/Burst, /Reaction, Inventory/Unseen | H |
| | AutoPot, AutoSoup, AutoXP | UseRotation/Mismatch, /Snap, FastUse/Interval | U |
| | FastUse, FastPlace | FastUse/Interval, FastPlace/Interval | H (fastplace) |
| | NoSlowdown | NoSlow/ItemUse | U (legit shield slowdown kept clean) |
| | NoSlow "re-use" / "offhand interact" / "slot switch" modes | BadPackets/UseWhileUsing, BadPackets/SlotBurst, NoSlow/ItemUse | H |
| | Scaffold, SafeWalk | Place/Rotation, Place/Face, Simulation/Offset | H (scaffold) |
| | AutoFish | AutoFish/Reaction | U |
| | AutoTool, AutoEat | – (humans do the same, just slower) | – |
| Movement | Velocity / AntiKB | Velocity/Horizontal, Simulation (`velocity`) | H, R (AntiKnockback 8.7 s), M (11.7 s) |
| | Velocity "dig" / duplicate-exempt modes | Dig/Sequence, BadPackets/DuplicateRotation, Velocity | H (velocity_dig) |
| | Speed "collide" (boost near entities) | Simulation/Offset (exact entity push) | H (collidespeed; legit_crowd clean) |
| | JumpReset | Velocity/JumpReset (supporting signal) | H (off the default list) |
| | Fly, Speed, Bhop, Strafe, Y-Port, LongJump, HighJump, Step, ReverseStep, Spider, FastLadder, IceSpeed, AntiLevitation | Simulation/Offset | H (speed, fly) / U; R: Flight 0.9 s, HighJump 0.8 s, Glide 1.2 s, BunnyHop 4.7 s, SpeedHack 5.2 s, Spider 18.9 s, Step (Simple) 42.8 s; M: Speed 0.8 s, Flight 0.7 s, Step (Spider not reached in 150 s) |
| | AirJump | Fly/AirJump | U |
| | NoFall | GroundSpoof/NoFall | H, M (14 s) |
| | NoFall "status packet" landing | Simulation/Offset (`no-position`) | H (nofall_status; legit_fall clean) |
| | Jesus (solid water) | Simulation/Offset (`jesus`), GroundSpoof/NoFall | H, M (Solid 18 s) |
| | Jesus "bob" / dolphin modes, swim fly, water and lava speed | Simulation/Offset (fluid physics since 0.5.0) | H (waterspeed), M (Bob 11 s) |
| | Velocity / AntiKB while in water | Simulation/Offset (`velocity`) | H (velocity_lake) |
| | NoWeb | NoWeb/Stuck | H |
| | NoWeb "dig" mode (START+ABORT+STOP on the web) | Dig/Sequence, NoWeb/Stuck | H (noweb_dig) |
| | ElytraFly, ElytraBoost | Simulation/Offset (`elytra`) | H (elytrafly) / U (boost) |
| | Fall-flying spam without an elytra | BadPackets/FallFlying, Simulation/Offset | H (elytra_spam) |
| | BoatFly | BoatFly/Gravity (live since 0.7.0) | R (4.8 s), M (3.3 s) |
| | Phase, VClip, HClip | Simulation/Offset, BadPackets/Position | U |
| | EntitySpeed, mount fly, horse high jump | Vehicle/Speed, Vehicle/Fly (0.7.0; striders on lava are exempt) | M (horse 24.6 s, pig 13.2 s), U |
| Packets | Timer | Timer/Clock | H, R (5.8 s) |
| | TickBase / TimerRange / timer shift (banked ticks) | Timer/Balance | H (tickbase) |
| | PingSpoof, transaction disablers | Disabler/Transaction, BadPackets/Transaction | H |
| | Blink / pulse | – directly; its reach/knockback effect is neutralised | – |
| | Freecam, GhostHand | Place/Rotation, Dig/Geometry, WallHit/Blocks | U |
| | Nuker | Dig/Geometry, Dig/Sequence, FastBreak/Ticks | R (Nuker 4.2 s, SpeedNuker 0.4 s) |
| | Crasher, PacketSpammer | BadPackets/Flood (+ optional kick), BadPackets/Position | U |
| | Derp / SpinBot | BadPackets/Pitch, Aim/Sensitivity | D (2016 "derp" aura) |
| | AntiHunger | Simulation/Offset (sprint spoof), GroundSpoof | U |
| | Regen / FastHeal | server-authoritative since 1.9; packet-rate variants hit Timer | U |
| | X-Ray, Baritone `#mine` (walks to ores it knows from loaded chunks) | Probe/Ore (placebo-controlled decoy ores; evidence builds over a mining session) | U, real Baritone 1.11.3 (caught after 2.8 minutes of mining; `legitMine` clean); harness `xray`: 40% sent against 10% in 4 minutes, not yet alerting |
| | AntiBot | not a cheat to detect (it hides fake players from auras) | – |

**Tolerance riding (0.6.0).** Speed and glide modes that stay below the engine's per-tick
threshold ("inside the prediction's envelope"): Simulation/Drift, H (`tolerance_speed` 2.2-2.6 s,
`tolerance_glide` 7.6-11.4 s).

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
| Combat | ThunderHack Aura (Grim rotations), Criticals Grim | Simulation/Offset, Reach/A, Hitbox/Aim, Aim/Snap, Backtrack/Stale, Timer | T (1.4 s, 3.9 s) |
| Movement | ThunderHack Velocity GrimNew, Speed GrimEntity2 | Simulation/Offset, Dig/Sequence | T (2.9 s, 13.6 s) |

**Round 10 additions** (0.10.0):

| category | module | how Augur sees it | status |
|---|---|---|---|
| Combat | KillAura with 360-degree targeting (also packet-only auras that attack without turning) | Reach/A, Aim/Sensitivity, Aim/Smooth; Probe/Decoy (a player shown behind the client at a coin-chosen mirror spot) confirms suspects | H (`killaura_nearest`: Reach/A 0.3-1.4 s, Aim/Sensitivity 8.2 s; Probe/Decoy 91.8 s at 50 ms, not within 240 s at 200 ms, in the default suspects mode; 124-157 s with every player probed) |
| Combat (bed wars) | AntiFireball (hits every incoming fireball) | Probe/Decoy (fireball decoys, 30% of rounds) | U |
| Movement | Trident fly (riptide boosts without water or rain, speed on top of a boost) | Simulation/Offset (riptide simulated since 0.10.0, exempt before) | U; vanilla riptide on real clients explained (0 legit alerts in the final run) |
| Movement | Movement cheats in a plugin-forced crawl (GSit `/crawl`, Grim #2843) | Simulation/Offset (crawling simulated since 0.10.0, exempt before) | U |
| Combat (cart PvP) | InstaCart (rail, cart and shot in one tick) | ActionOrder/Tick (use, slot, use), Place/Multi, Place/Exact (the macro builds its clicks from the block) | H (`instacart`: Place/Exact 4.9-6.2 s, ActionOrder/Tick and Place/Multi 7.0-13.3 s) |
