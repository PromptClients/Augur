# Limitations and deviations

- **No Fabric client mod.** Cheat behaviour exists only as scripted Mineflayer bot profiles that
  connect to the harness's own localhost server. A Fabric cheat client would be a working cheat
  usable anywhere, and could not run headless here anyway. Profiles model generic module
  behaviour, or the published technique of an open-source client's mode (see research). No
  commercial client was run.
- **Aim/Smooth has the thinnest margin and no real-player validation.** With obstacles in every
  arena, the worst legit window reached a lag-0 response of 0.57 with low significance (a legit
  opponent; knockback from one's own hits moves the target along one's aim). The lag-0 cutoff is
  0.45 with t ≥ 3. The 0.3.0 early-response verdict (lag 0 + 1 ≥ 0.75 *and* lag 0 ≥ 0.3) adds
  margin for assists under latency. A legit falling bot reached 0.71 on lag 0 + 1, but with lag 0
  near 0.2. No public dataset pairs human rotations with target positions, so these cutoffs are
  bot-calibrated.
- **Real-player calibration is partial.** Aim/Sensitivity, Aim/Linear and the rotation
  invariants were replayed on 8.2 h of recorded real players (0 alerts; see
  [research/human-data.md](research/human-data.md)). That data is survival play at one
  sensitivity, so Aim/Smooth, AutoClicker, TriggerBot, AutoCrystal, JumpReset,
  Inventory/ClickSpeed, FastPlace, ChestStealer/Reaction, AutoFish and Timer/Balance are still
  validated against bots only. Enable `telemetry.enabled: true` and calibrate on your players
  before acting on them.
- **"Human" autoclickers are not separated.** A clicker with independent log-normal intervals
  (σ 0.45, 11–14 CPS, as in a public client's "human" mode) passes AutoClicker/Distribution.
  Its tick-quantized statistics (low kurtosis, low variance ratio) differ from the bots' human
  clicker, but without real PvP click data a cutoff could hit real jitter-clickers.
  `clicker_lognormal` is a research profile, outside the pass/fail gate.
- **Timer/Balance assumes moderate upstream jitter.** It tolerates 1.25 ticks plus the RTT
  spread of the window, after median smoothing. Connections with large one-way jitter that RTT
  doesn't reveal (asymmetric Wi-Fi or mobile links) need calibration from telemetry.
- **The engine's tolerance is set for the bots.** Vanilla clients match the simulator to about
  1e-9; prismarine physics (Math.sin, pre-1.21 collision) to about 1e-5. The default threshold
  (0.003 blocks) leaves margin for that. The engine also accepts the pre-1.21 collision and step-up
  rules as a legitimate alternative (older clients via ViaVersion use them, and so does
  prismarine), so collision-order differences never flag.
- **Not modelled by the engine** (those ticks are exempted and re-anchored, not flagged): being
  *in* water or lava (swimming, water speed, bubbling Jesus modes), powder snow, scaffolding,
  bubble columns, riptide, vehicles (boats get the separate gravity check), creative flight, entity
  scale ≠ 1, crawling, trapdoor ladders, context-dependent block shapes, and the 0.05/tick push
  from overlapping mobs (players' pushes are modelled exactly since 0.3.0). Prismarine's water physics differ from vanilla,
  so a fluid model could not be validated with the bots; that is the next step.
- **Elytra** landings accept both gliding and walking physics until the server's flag is
  processed. Rocket boosts are attributed to rockets spawned within 48 blocks of the player, which
  is lenient by design (the server spawns the rocket at its older view of a fast player).
- **Untested in the harness** (unit-tested or reasoned only): NoSlow with food, AutoCrystal/Timing
  (the crystal aura is caught first by BadPackets/Entity), HotbarMacro, UseRotation,
  AttributeSwap, AutoFish, BoatFly, FastUse and most BadPackets types against real cheats.
- **JumpReset is a supporting signal.** Skilled players jump-reset predictable trades at high
  rates, so only perfect 16/16 windows count and two are needed. The `jumpreset` profile is
  excluded from the default pass/fail set.
- **Entity pushes from non-player entities** are not modelled. Mobs push players on the
  client too, but harness bots never meet mobs, so those ticks fall back on the engine's normal
  tolerance. Scoreboard teams with `collisionRule: never` disable pushing; the engine then just
  has candidates it doesn't need.
- **Blink and fake lag** are not detected as such. The transaction-based checks neutralise their
  effect on reach and velocity, and backtrack is detected through stale snapshots.
- **Client mods**: Mouse Tweaks-style inventory sweeps stay below ChestStealer/Burst's single-frame
  rule but can trip Inventory/ClickSpeed if the player moves while sweeping. Litematica easy-place
  and Tweakeroo fast placement place with fake rotations or without delay and are flagged as
  Place/* and FastPlace; servers that allow them should disable those checks.
- **Bedrock players** (Geyser/Floodgate, UUIDs with zero high bits) are not checked
  (`ignore-bedrock`): Geyser answers transaction pings at the proxy.
- **Memory**: like Grim, every player keeps its own palette-compressed copy of the chunks it has
  loaded (roughly 10 MB per player at view distance 10).
- Reach and Hitbox are evaluated against player targets only. The plugin supports Paper 1.21.1 /
  protocol 767 only; 1.21.2+ adds `CLIENT_TICK_END`, which would remove the idle-tick
  uncertainty.
- **Earlier results**: before 0.2.0 the harness built arenas before bots arrived, so only the
  first arena had obstacles; the 0.1.0 scorecards mostly covered flat ground.
