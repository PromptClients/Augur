# Coverage of common cheat modules

Status: **H** = caught by a harness cheat bot (with a matching legit bot kept clean), **R** = also caught as a real Wurst module on a real client ([research/real-clients.md](research/real-clients.md)), **U** = covered by unit tests or by a check whose mechanism the harness exercises in another form, **–** = not detected (see [limitations](limitations.md)). The per-technique view of the open-source clients' bypass modes is in [research/open-source-clients.md](research/open-source-clients.md).

| category | module | how Augur sees it | status |
|---|---|---|---|
| Combat | KillAura, MultiAura | MultiAura/Targets, NoSwing/Attack, PacketOrder/Post, Hitbox/Aim, Aim/*, Reach/A | H, R (Killaura 0.9 s, KillauraLegit 9.4 s) |
| | Silent aim, AimBot | Aim/Snap, Aim/Sensitivity, Hitbox/Aim | H |
| | AimAssist | Aim/Smooth (reaction latency), AutoClicker; experimental Aim/Reaction | H (bot assists); – for Wurst's low-gain mouse assist |
| | TriggerBot | TriggerBot/Latency | H, R (27.9 s) |
| | Reach, Hitbox expansion | Reach/A, Hitbox/Aim | H, R (0.4 s) |
| | AutoClicker | AutoClicker/Distribution | H (uniform-random clickers) |
| | "Human" log-normal click timing (i.i.d. intervals, σ 0.45) | – (not separated reliably; see limitations) | – |
| | Criticals | Simulation/Offset (`criticals`), GroundSpoof/NoGround | H (criticals_packet), R (10.3 s) |
| | KeepSprint | KeepSprint/Slowdown | H |
| | SprintReset / W-Tap / SuperKnockback (packet) | SprintReset/Order | H |
| | Backtrack / fake lag | Backtrack/Stale, Reach/A | H |
| | AutoBlock | AutoBlock/Shield, AutoBlock/Release | H |
| | HitSelect | – (a timing choice a human can make) | – |
| Crystal / anchor / mace | AutoCrystal / CrystalAura (ID predict) | BadPackets/Entity, AutoCrystal/Timing | H |
| | AutoAnchor, MidClickPearl, AutoSwitch | HotbarMacro/Interact | U |
| | Mace attribute swap, ShieldBreaker | AttributeSwap/RoundTrip | U |
| | Surround, AutoTrap, AutoWeb, BedAura, PistonAura | Place/Rotation, Place/Multi, Place/Face | H (surround) |
| | AntiSurround / CityBoss, SpeedMine | FastBreak/Ticks, Dig/Geometry | H (fastbreak) |
| | Instant re-break, SpeedMine "bypass" ABORTs | Dig/Sequence | H (rebreak) / U |
| Inventory | AutoTotem | AutoTotem/Reaction | H |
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
| Movement | Velocity / AntiKB | Velocity/Horizontal, Simulation (`velocity`) | H, R (AntiKnockback 8.7 s) |
| | Velocity "dig" / duplicate-exempt modes | Dig/Sequence, BadPackets/DuplicateRotation, Velocity | H (velocity_dig) |
| | Speed "collide" (boost near entities) | Simulation/Offset (exact entity push) | H (collidespeed; legit_crowd clean) |
| | JumpReset | Velocity/JumpReset (supporting signal) | H (off the default list) |
| | Fly, Speed, Bhop, Strafe, Y-Port, LongJump, HighJump, Step, ReverseStep, Spider, FastLadder, IceSpeed, AntiLevitation | Simulation/Offset | H (speed, fly) / U; R: Flight 0.9 s, HighJump 0.8 s, Glide 1.2 s, BunnyHop 4.7 s, SpeedHack 5.2 s, Spider 18.9 s, Step (Simple) 42.8 s |
| | AirJump | Fly/AirJump | U |
| | NoFall | GroundSpoof/NoFall | H |
| | NoFall "status packet" landing | Simulation/Offset (`no-position`) | H (nofall_status; legit_fall clean) |
| | Jesus (solid water) | Simulation/Offset (`jesus`), GroundSpoof/NoFall | H |
| | NoWeb | NoWeb/Stuck | H |
| | NoWeb "dig" mode (START+ABORT+STOP on the web) | Dig/Sequence, NoWeb/Stuck | H (noweb_dig) |
| | ElytraFly, ElytraBoost | Simulation/Offset (`elytra`) | H (elytrafly) / U (boost) |
| | Fall-flying spam without an elytra | BadPackets/FallFlying, Simulation/Offset | H (elytra_spam) |
| | BoatFly | BoatFly/Gravity | U |
| | Phase, VClip, HClip | Simulation/Offset, BadPackets/Position | U |
| | EntitySpeed (horses, striders) | – | – |
| Packets | Timer | Timer/Clock | H, R (5.8 s) |
| | TickBase / TimerRange / timer shift (banked ticks) | Timer/Balance | H (tickbase) |
| | PingSpoof, transaction disablers | Disabler/Transaction, BadPackets/Transaction | H |
| | Blink / pulse | – directly; its reach/knockback effect is neutralised | – |
| | Freecam, GhostHand | Place/Rotation, Dig/Geometry, WallHit/Blocks | U |
| | Nuker | Dig/Geometry, Dig/Sequence, FastBreak/Ticks | R (Nuker 4.2 s, SpeedNuker 0.4 s) |
| | Crasher, PacketSpammer | BadPackets/Flood (+ optional kick), BadPackets/Position | U |
| | Derp / SpinBot | BadPackets/Pitch, Aim/Sensitivity | U |
| | AntiHunger | Simulation/Offset (sprint spoof), GroundSpoof | U |
| | Regen / FastHeal | server-authoritative since 1.9; packet-rate variants hit Timer | U |
| | X-Ray, AutoMine (Baritone) | – (use Paper's anti-xray `engine-mode: 2`) | – |
| | AntiBot | not a cheat to detect (it hides fake players from auras) | – |
