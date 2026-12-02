'use strict'

/**
 * Bot profiles. Each cheat profile reproduces the packet-level signature of one cheat module; all
 * of them are test fixtures for this harness's own localhost server (see run-scenario.js).
 *
 *   legit       human aim + human clicking, vanilla reach, knockback and movement. Never flagged.
 *   legit_timed legit, but timed (charged) hits while sprinting in: exercises the vanilla
 *               sprint-hit slowdown that KeepSprint relies on. Never flagged.
 *   reach       human aim/clicks, but hits land up to 3.12 blocks and only 92% of horizontal
 *               knockback is applied. Also keeps spacing near the edge of its extended range.
 *   aimassist   FOV-limited Bezier aim assist (GCD-fixed) + randomised 11-14 CPS autoclicker.
 *   aimassist_strong  the same assist at high gain with human clicking (isolates Aim/Smooth).
 *   silentaim   visible aim stays human, but each attack is preceded by one rotation packet aimed
 *               exactly at the target, and the next packet snaps back to the camera rotation.
 *   speed       moves 8% further per tick than physics allows (closet speed).
 *   fly         jumps, then hovers at the apex for a second (hover / glide fly).
 *   nofall      reports onGround=true whenever it is falling (NoFall / ground spoof).
 *   timer       runs one extra, physically consistent client tick every 10 ticks (1.1x timer).
 *   keepsprint  timed sprint-hits without vanilla's 0.6x attacker slowdown.
 *   killaura    also hits a second entity in the same tick, never swings, and sends its attacks
 *               after the tick's movement packet (post-motion aura).
 *   silentaim2  silent aim that spoofs the attack tick's own packet and restores on the next.
 *   triggerbot  human aim; clicks only (and instantly) while the crosshair is on the target.
 *   jumpreset   jumps on exactly the tick knockback is applied whenever standing.
 *   backtrack   renders the opponent 5 ticks in the past while answering pings normally, and
 *               hits that stale position.
 *   legit_inv   legit, but opens its inventory every few seconds the vanilla way (keys released,
 *               camera still, click, close) and refills its offhand totem 6-12 ticks after a pop.
 *   invmove     clicks in its inventory every two seconds while it keeps moving, rotating and
 *               fighting (InventoryMove / AutoArmor-while-moving).
 *   autototem   refills its offhand totem from the inventory on the tick it processes the pop.
 *
 * World-task and environment profiles (see lib/tasks.js):
 *   legit_build / scaffold / surround / fastplace / fastbreak   placing and mining cobblestone;
 *               the legit builder aims with the mouse and mines with vanilla's swing pattern,
 *               the cheats place without looking, four blocks per tick, on every tick, or finish
 *               digs at 70% progress.
 *   legit_crystal / crystalaura   end crystals on an obsidian floor; the aura attacks the
 *               predicted entity id in the placement tick and breaks visible crystals instantly.
 *   crystalaura_exact / crystalaura_norot (0.8.0)  crystal auras without ID prediction: one
 *               rotates exactly at the face centre it places on and the crystal's feet it breaks
 *               (and sends the face centre as cursor), the other never rotates.
 *   autototem_delay / autototem_still / autodoublehand / legit_totemswap (0.8.0)  offhand
 *               watchers: refill whenever the offhand shows no totem, after a pop only after a
 *               3-6 tick delay (Meteor-style, clicks while moving) or only while standing still
 *               (LiquidBounce "requires no movement"); a hotbar totem held the tick a pop is
 *               processed; and a legit hand that swaps totems into the offhand at random times.
 *   legit_shield / autoblock      shield blocking; the cheat hits with the shield raised and
 *               lowers/raises it around hits inside one tick.
 *   legit_web / noweb, legit_water / jesus   cobweb and water arenas.
 *   legit_lake / waterspeed / velocity_lake   fighting while wading through a shallow lake: legit
 *               (vanilla 1.21.1 fluid physics), 25% extra speed only while in water, and 40% of
 *               the horizontal knockback only while in water (both were exempt before 0.5.0).
 *   legit_loot / stealer          chest looting at human pace vs. emptying it on arrival.
 *   legit_fitts / stealer_tick / stealer_ms   (0.13.0) scattered loot chests: real players' move times
 *                                 (VPT) vs. delays that ignore how far the next slot is.
 *   legit_wtap / sprintreset      real forward-key W-taps vs. packet STOP+START sprint resets.
 *   pingspoof                     answers keepalives but holds transaction answers back 1.5 s.
 *   assist_wander / legit_distant (0.14.0) a low-gain aim assist picking the player nearest its
 *                                 crosshair (no invisibility filter) and a legit bot, both keeping
 *                                 6-9 blocks from the opponent (Probe/Ghost).
 *   fakelag / legit_kite (0.11.0) holds everything it sends for 300-600 ms while a player is 2-5 blocks
 *                                 away (Probe/Lag), keeping 4-7 blocks from its opponent; and the same
 *                                 spacing without the cheat.
 *
 * Beyond simulation (0.6.0):
 *   aimlock          the camera follows the target as rendered, 90% of the error per tick, through
 *                    the mouse pipeline, human clicks (Probe/Aim: follows the probe's random shifts).
 *   movefix          silent kill aura with movement correction: server rotations at the target with
 *                    rotation noise, keys re-chosen every tick relative to them (Input/MoveFix).
 *   tolerance_speed  +0.0025 blocks per tick along the motion, below the engine threshold.
 *   tolerance_glide  +0.0025 blocks per tick upwards while falling.
 *   legit_miner / xray  tunnels through a block of deepslate with real diamond ores; the x-ray
 *                    bot heads for the diamond ores its world shows (Probe/Ore decoys included).
 *
 * `expected` lists the check names (check/type as logged by Augur) a profile should trip; any one
 * of them counts as a detection.
 */
const legitBase = {
  legit: true,
  aim: 'human',
  clicker: 'human',
  reach: 2.95,
  velocity: { horizontal: 1.0, vertical: 1.0 },
  spacing: [2.3, 3.0],
  expected: []
}

const PROFILES = {
  legit: Object.assign({}, legitBase, { code: 'legit' }),
  legit_timed: Object.assign({}, legitBase, {
    code: 'ltimed',
    clickerOptions: { cps: 3.0 },
    spacing: [1.7, 2.5],
    spacingControl: { forward: 0.1, back: 0.6, sprint: 0.1 },
    jumpChance: 0.03
  }),
  reach: {
    code: 'reach',
    legit: false,
    aim: 'human',
    clicker: 'human',
    reach: 3.12,
    velocity: { horizontal: 0.92, vertical: 1.0 },
    // Centre-to-centre spacing that puts the near hitbox face at ~2.9-3.12 blocks, held tightly:
    // a closet-reach user plays at the edge of its extended range.
    spacing: [3.25, 3.42],
    spacingControl: { forward: 0.12, back: 0.12, sprint: 0.6 },
    expected: ['Reach/A', 'Velocity/Horizontal', 'Simulation/Offset']
  },
  aimassist: {
    code: 'assist',
    legit: false,
    aim: 'assist',
    assist: { fov: 70, strength: [0.75, 0.95], minTicks: 2, maxTicks: 4, replanDegrees: 4, vertical: true },
    clicker: 'random',
    cps: [11, 14],
    reach: 2.95,
    velocity: { horizontal: 1.0, vertical: 1.0 },
    spacing: [2.3, 3.0],
    expected: ['Aim/Smooth', 'AutoClicker/Distribution', 'Probe/Aim']
  },
  aimassist_strong: {
    // Same Bezier assist with a high per-tick gain and *human* clicking, so only the rotation
    // analysis (Aim/Smooth) can catch it. Validates that check in isolation.
    code: 'strong',
    legit: false,
    aim: 'assist',
    assist: { fov: 90, strength: [0.9, 1.0], minTicks: 1, maxTicks: 2, replanDegrees: 3, vertical: true },
    clicker: 'human',
    reach: 2.95,
    velocity: { horizontal: 1.0, vertical: 1.0 },
    spacing: [2.3, 3.0],
    expected: ['Aim/Smooth', 'Probe/Aim']
  },
  silentaim: {
    code: 'silent',
    legit: false,
    aim: 'silent',
    silent: { fov: 120, reach: 2.95 },
    clicker: 'human',
    reach: 2.95,
    velocity: { horizontal: 1.0, vertical: 1.0 },
    spacing: [2.3, 3.0],
    // The visible aim of a silent-aim user is sloppier: they rely on the spoof.
    humanAim: { gain: 0.22, reactionTicks: 4.5, noise: 0.25 },
    expected: ['Aim/Snap', 'Aim/Sensitivity', 'Hitbox/Aim']
  },
  speed: Object.assign({}, legitBase, {
    code: 'speed',
    legit: false,
    cheat: { speed: 1.08 },
    expected: ['Simulation/Offset']
  }),
  fly: Object.assign({}, legitBase, {
    code: 'fly',
    legit: false,
    cheat: { fly: true },
    jumpChance: 0.06,
    expected: ['Simulation/Offset', 'Fly/AirJump']
  }),
  nofall: Object.assign({}, legitBase, {
    code: 'nofall',
    legit: false,
    cheat: { noFall: true },
    jumpChance: 0.05,
    expected: ['GroundSpoof/NoFall']
  }),
  timer: Object.assign({}, legitBase, {
    code: 'timer',
    legit: false,
    cheat: { timer: 1.1 },
    expected: ['Timer/Clock']
  }),
  keepsprint: Object.assign({}, legitBase, {
    code: 'keeps',
    legit: false,
    cheat: { keepSprint: true },
    clickerOptions: { cps: 3.0 },
    spacing: [1.7, 2.5],
    spacingControl: { forward: 0.1, back: 0.6, sprint: 0.1 },
    jumpChance: 0.03,
    expected: ['KeepSprint/Slowdown']
  }),
  killaura: Object.assign({}, legitBase, {
    code: 'aura',
    legit: false,
    cheat: { multiAura: true, noSwing: true, post: true },
    needsArmorStand: true,
    expected: ['MultiAura/Targets', 'NoSwing/Attack', 'PacketOrder/Post', 'Hitbox/Aim']
  }),
  assist_wander: {
    // 0.14.0: a low-gain mouse-level aim assist that picks the player closest to its crosshair
    // among all it knows (no invisibility filter, as in most open-source clients), played by a
    // bot that keeps its distance (6-9 blocks): Probe/Ghost's invisible players in front of it are
    // the only targets in its range most of the time.
    code: 'assistW',
    legit: false,
    aim: 'assist',
    assist: { fov: 120, strength: [0.25, 0.4], minTicks: 3, maxTicks: 6, replanDegrees: 6, vertical: true, pickAngle: true, range: 4.5 },
    clicker: 'human',
    reach: 2.95,
    velocity: { horizontal: 1.0, vertical: 1.0 },
    spacing: [6.0, 9.0],
    expected: ['Probe/Ghost']
  },
  legit_distant: Object.assign({}, legitBase, {
    // 0.14.0: the same spacing without the assist (Probe/Ghost's null on a bot that keeps away).
    code: 'ldist',
    spacing: [6.0, 9.0]
  }),
  killaura_nearest: Object.assign({}, legitBase, {
    code: 'auraN',
    legit: false,
    // 0.10.0: targets the nearest player in reach, like real auras (Probe/Decoy shows it one behind it
    // once another check made it a suspect)
    cheat: { nearestAura: true },
    expected: ['Probe/Decoy', 'Reach/A', 'Aim/Sensitivity']
  }),
  silentaim2: {
    code: 'silent2',
    legit: false,
    aim: 'silent2',
    silent: { fov: 120, reach: 2.95 },
    clicker: 'human',
    reach: 2.95,
    velocity: { horizontal: 1.0, vertical: 1.0 },
    spacing: [2.3, 3.0],
    humanAim: { gain: 0.22, reactionTicks: 4.5, noise: 0.25 },
    expected: ['Aim/Snap', 'Aim/Sensitivity']
  },
  triggerbot: Object.assign({}, legitBase, {
    code: 'trigger',
    legit: false,
    cheat: { trigger: true },
    expected: ['TriggerBot/Latency']
  }),
  jumpreset: Object.assign({}, legitBase, {
    code: 'jreset',
    legit: false,
    cheat: { jumpReset: true },
    expected: ['Velocity/JumpReset']
  }),
  backtrack: Object.assign({}, legitBase, {
    code: 'btrack',
    legit: false,
    cheat: { backtrackTicks: 5 },
    spacing: [2.6, 3.0],
    expected: ['Backtrack/Stale', 'Reach/A', 'Hitbox/Aim']
  }),
  legit_inv: Object.assign({}, legitBase, {
    code: 'linv',
    inventory: { every: 70 },
    totem: true,
    expected: []
  }),
  invmove: Object.assign({}, legitBase, {
    code: 'invmove',
    legit: false,
    inventory: { every: 40 },
    cheat: { invMove: true },
    expected: ['Inventory/Rotate', 'Inventory/Move', 'Inventory/Action']
  }),
  autototem: Object.assign({}, legitBase, {
    code: 'atotem',
    legit: false,
    totem: true,
    cheat: { autoTotem: true },
    expected: ['AutoTotem/Reaction']
  }),
  opponent: Object.assign({}, legitBase, {
    code: 'opp',
    // Opponents like to trade hits near maximum range (also stresses Reach for false positives).
    spacing: [2.6, 3.3]
  }),
  // Opponent for world-task subjects: keeps its distance and never attacks.
  opponent_passive: Object.assign({}, legitBase, {
    code: 'opp',
    passive: true,
    spacing: [4.5, 6.5]
  }),

  // ---- building and mining (passive opponent, flat arena, cobblestone + stone pickaxe) ----
  legit_build: Object.assign({}, legitBase, {
    code: 'lbuild', task: 'build', arena: 'build', opponent: 'opponent_passive', items: 'build', expected: []
  }),
  scaffold: Object.assign({}, legitBase, {
    code: 'scaff', legit: false, task: 'build', arena: 'build', opponent: 'opponent_passive', items: 'build',
    cheat: { scaffold: true }, expected: ['Place/Rotation', 'Place/Face']
  }),
  surround: Object.assign({}, legitBase, {
    code: 'surr', legit: false, task: 'build', arena: 'build', opponent: 'opponent_passive', items: 'build',
    cheat: { surround: true }, expected: ['Place/Multi', 'Place/Rotation']
  }),
  fastplace: Object.assign({}, legitBase, {
    code: 'fplace', legit: false, task: 'build', arena: 'build', opponent: 'opponent_passive', items: 'build',
    cheat: { fastPlace: true }, expected: ['FastPlace/Interval']
  }),
  fastbreak: Object.assign({}, legitBase, {
    code: 'fbreak', legit: false, task: 'build', arena: 'build', opponent: 'opponent_passive', items: 'build',
    cheat: { fastBreak: true }, expected: ['FastBreak/Ticks']
  }),

  // ---- end crystal PvP on an obsidian floor (the opponent fights normally) ----
  legit_crystal: Object.assign({}, legitBase, {
    code: 'lcrys', task: 'crystal', arena: 'crystal', items: 'crystal', expected: []
  }),
  crystalaura: Object.assign({}, legitBase, {
    code: 'caura', legit: false, task: 'crystal', arena: 'crystal', items: 'crystal',
    cheat: { crystalAura: true }, expected: ['BadPackets/Entity', 'AutoCrystal/Timing']
  }),
  // ---- crystal and totem automation (0.8.0) ----
  crystalaura_exact: Object.assign({}, legitBase, {
    code: 'cexact', legit: false, task: 'crystal', arena: 'crystal', items: 'crystal',
    cheat: { crystalExact: true }, expected: ['AutoCrystal/Exact', 'Place/Exact', 'AutoCrystal/Timing']
  }),
  crystalaura_norot: Object.assign({}, legitBase, {
    code: 'cnorot', legit: false, task: 'crystal', arena: 'crystal', items: 'crystal',
    cheat: { crystalNoRot: true }, expected: ['Hitbox/Aim', 'Place/Rotation', 'AutoCrystal/Timing']
  }),
  autototem_delay: Object.assign({}, legitBase, {
    code: 'atdelay', legit: false, totem: true,
    cheat: { autoTotemWatch: true, autoTotemDelay: [3, 6] },
    expected: ['Inventory/Move', 'Inventory/Rotate', 'Inventory/Action', 'Probe/Totem']
  }),
  autototem_still: Object.assign({}, legitBase, {
    code: 'atstill', legit: false, totem: true,
    cheat: { autoTotemStill: true, autoTotemDelay: [2, 3] },
    expected: ['Probe/Totem', 'AutoTotem/Reaction']
  }),
  autodoublehand: Object.assign({}, legitBase, {
    code: 'adouble', legit: false, totem: true, items: 'sword',
    cheat: { autoDoubleHand: true }, expected: ['AutoTotem/Reaction']
  }),
  legit_totemswap: Object.assign({}, legitBase, {
    code: 'ltswap', totem: true, totemSwapEvery: 30, expected: []
  }),

  // ---- shield ----
  legit_shield: Object.assign({}, legitBase, {
    code: 'lshield', task: 'shield', arena: 'flat', items: 'shield', expected: []
  }),
  autoblock: Object.assign({}, legitBase, {
    code: 'ablock', legit: false, task: 'shield', arena: 'flat', items: 'shield',
    cheat: { autoBlock: true }, expected: ['AutoBlock/Shield', 'AutoBlock/Release']
  }),

  // ---- cobwebs and water ----
  legit_web: Object.assign({}, legitBase, { code: 'lweb', arena: 'web', jumpChance: 0.04, expected: [] }),
  noweb: Object.assign({}, legitBase, {
    code: 'noweb', legit: false, arena: 'web', jumpChance: 0.04, cheat: { noWeb: true },
    expected: ['NoWeb/Stuck', 'Simulation/Offset']
  }),
  // ---- plants with a render offset (0.11.0): grass, ferns and flowers everywhere ----
  legit_meadow: Object.assign({}, legitBase, { code: 'lmeadow', arena: 'meadow', jumpChance: 0.05, expected: [] }),
  speed_meadow: Object.assign({}, legitBase, {
    code: 'smeadow', legit: false, arena: 'meadow', cheat: { speed: 1.08 }, expected: ['Simulation/Offset']
  }),
  fly_meadow: Object.assign({}, legitBase, {
    code: 'fmeadow', legit: false, arena: 'meadow', cheat: { fly: true }, jumpChance: 0.06,
    expected: ['Simulation/Offset', 'Fly/AirJump']
  }),
  legit_water: Object.assign({}, legitBase, { code: 'lwater', arena: 'water', jumpChance: 0.08, expected: [] }),
  jesus: Object.assign({}, legitBase, {
    // On the lake (0.5.0): a Jesus user walks on water all the time; in the small pools the bot
    // stepped on water only a few times per minute.
    code: 'jesus', legit: false, arena: 'lake', jumpChance: 0.03, cheat: { jesus: true },
    expected: ['Simulation/Offset', 'GroundSpoof/NoFall']
  }),

  legit_lake: Object.assign({}, legitBase, { code: 'llake', arena: 'lake', jumpChance: 0.04, expected: [] }),
  waterspeed: Object.assign({}, legitBase, {
    code: 'wspeed', legit: false, arena: 'lake', jumpChance: 0.04, cheat: { speed: 1.25, speedInWaterOnly: true },
    expected: ['Simulation/Offset']
  }),
  velocity_lake: Object.assign({}, legitBase, {
    code: 'vlake', legit: false, arena: 'lake', jumpChance: 0.04,
    velocity: { horizontal: 0.4, vertical: 1.0 }, velocityInWaterOnly: true,
    expected: ['Simulation/Offset', 'Velocity/Horizontal']
  }),

  // ---- chest looting ----
  legit_loot: Object.assign({}, legitBase, {
    code: 'lloot', task: 'loot', arena: 'chest', opponent: 'opponent_passive', expected: []
  }),
  stealer: Object.assign({}, legitBase, {
    code: 'steal', legit: false, task: 'loot', arena: 'chest', opponent: 'opponent_passive',
    cheat: { stealer: true }, expected: ['ChestStealer/Burst', 'ChestStealer/Reaction', 'Inventory/Unseen']
  }),

  // ---- inventory pacing (0.13.0): Fitts's law ----
  // A hand needs longer to reach a slot further away; "humanised" stealers wait a fixed or random
  // delay whatever the distance. Slow evidence (about 18 scattered chests): run with the probes.
  legit_fitts: Object.assign({}, legitBase, {
    code: 'lfitts', task: 'loot', arena: 'loot', opponent: 'opponent_passive', fittsHand: true,
    lootCooldown: [20, 40], expected: []
  }),
  stealer_tick: Object.assign({}, legitBase, {
    // A public client's default: StartDelay 1-2 ticks, ClickDelay 2-4 ticks, random order.
    code: 'stealt', legit: false, task: 'loot', arena: 'loot', opponent: 'opponent_passive', lootCooldown: [20, 30],
    cheat: { stealTicks: [2, 4], stealOrder: 'random' }, expected: ['Inventory/Fitts']
  }),
  stealer_ms: Object.assign({}, legitBase, {
    // Sleep-based stealers: 100 ms plus a random 0-100 ms, slot order.
    code: 'stealm', legit: false, task: 'loot', arena: 'loot', opponent: 'opponent_passive', lootCooldown: [20, 30],
    cheat: { stealMs: [100, 100], stealOrder: 'slot' }, expected: ['Inventory/Fitts']
  }),

  // ---- sprint resets ----
  legit_wtap: Object.assign({}, legitBase, {
    code: 'lwtap', wtap: true, clickerOptions: { cps: 3.0 }, spacing: [1.7, 2.5],
    spacingControl: { forward: 0.1, back: 0.6, sprint: 0.1 }, jumpChance: 0.03, expected: []
  }),
  sprintreset: Object.assign({}, legitBase, {
    code: 'sreset', legit: false, clickerOptions: { cps: 3.0 }, spacing: [1.7, 2.5],
    spacingControl: { forward: 0.1, back: 0.6, sprint: 0.1 }, jumpChance: 0.03,
    cheat: { sprintReset: true }, expected: ['SprintReset/Order']
  }),

  // ---- elytra (teleported up every few seconds, glides down in circles) ----
  legit_elytra: Object.assign({}, legitBase, {
    code: 'lelytra', task: 'elytra', arena: 'flat', opponent: 'opponent_passive', items: 'elytra', expected: []
  }),
  legit_rocket: Object.assign({}, legitBase, {
    // 0.14.0: gliding with a firework rocket every 1.5-3 s (vanilla boosts, vanilla order).
    code: 'lrocket', task: 'elytra', arena: 'flat', opponent: 'opponent_passive', items: 'elytra_rockets',
    rockets: true, expected: []
  }),
  fireworkbox: Object.assign({}, legitBase, {
    // 0.14.0: a public bypass report (2026-11-29): rocket boost cancelled, velocity chosen inside a
    // box around an unboosted glide (1.68 b/t on both axes, or a dead stop in mid-air).
    code: 'fwbox', legit: false, task: 'elytra', arena: 'flat', opponent: 'opponent_passive',
    items: 'elytra_rockets', rockets: true, cheat: { fireworkBox: true }, expected: ['Simulation/Offset']
  }),
  elytrafly: Object.assign({}, legitBase, {
    code: 'efly', legit: false, task: 'elytra', arena: 'flat', opponent: 'opponent_passive', items: 'elytra',
    cheat: { elytraFly: true }, expected: ['Simulation/Offset']
  }),

  // ---- transaction withholding ----
  // 0.11.0: fake lag that holds everything while a player is 2-5 blocks away (a public client's
  // Dynamic mode); it keeps its distance (4-7 blocks), so the real opponent is often out of range.
  fakelag: Object.assign({}, legitBase, {
    code: 'flag', legit: false, spacing: [6.0, 10.0],
    cheat: { fakeLag: { min: 2.0, max: 5.0, delayMin: 300, delayMax: 600, recoil: 250 } },
    expected: ['Probe/Lag']
  }),
  legit_kite: Object.assign({}, legitBase, { code: 'lkite', spacing: [6.0, 10.0], expected: [] }),
  pingspoof: Object.assign({}, legitBase, {
    code: 'pspoof', legit: false, cheat: { pingSpoof: 1500 }, expected: ['Disabler/Transaction']
  }),

  // ---- techniques from open-source clients' anticheat bypass modes (docs/research) ----
  // Each reproduces what one published mode sends; names describe the technique.
  legit_crowd: Object.assign({}, legitBase, {
    // Fights body to body: hitboxes overlap and vanilla entity pushing applies every tick.
    code: 'lcrowd', spacing: [0.2, 0.9], spacingControl: { forward: 0.05, back: 0.1, sprint: 0.8 }, expected: []
  }),
  collidespeed: Object.assign({}, legitBase, {
    // Speed "collide" mode: +0.08 b/t along the look direction per nearby entity.
    code: 'collide', legit: false, spacing: [0.2, 0.9], spacingControl: { forward: 0.05, back: 0.1, sprint: 0.8 },
    cheat: { collideSpeed: true }, expected: ['Simulation/Offset']
  }),
  velocity_dig: Object.assign({}, legitBase, {
    // Velocity "duplicate exempt" mode: drop knockback, resend the position 4x, STOP at the feet.
    code: 'veldig', legit: false, cheat: { velocityDig: true },
    expected: ['Dig/Sequence', 'BadPackets/DuplicateRotation', 'Velocity/Horizontal', 'Simulation/Offset']
  }),
  noslow_reuse: Object.assign({}, legitBase, {
    // NoSlow "re-use" mode: re-send USE_ITEM every 2 ticks while blocking, no 0.2x slowdown.
    code: 'nsreuse', legit: false, task: 'shield', arena: 'flat', items: 'shield',
    cheat: { noSlowReuse: true }, expected: ['BadPackets/UseWhileUsing', 'NoSlow/ItemUse']
  }),
  noslow_switch: Object.assign({}, legitBase, {
    // NoSlow "slot switch" mode with an offhand shield: three slot packets per tick.
    code: 'nsswitch', legit: false, task: 'shield', arena: 'flat', items: 'shield',
    cheat: { noSlowSwitch: true }, expected: ['BadPackets/SlotBurst', 'NoSlow/ItemUse']
  }),
  noslow_lag: Object.assign({}, legitBase, {
    // A public bypass report (2026-09): NoSlow while transaction answers are held back, so the server's "using"
    // flag stays unacknowledged; full speed while blocking. 350 ms is an ordinary ping, so the hold
    // itself is not evidence (round 11).
    code: 'nslag', legit: false, task: 'shield', arena: 'flat', items: 'shield',
    cheat: { noSlowLag: true, pingSpoof: 350 }, expected: ['NoSlow/ItemUse']
  }),
  legit_fall: Object.assign({}, legitBase, {
    // Dropped from 8 blocks every 10 s: plain landings (fall damage taken).
    code: 'lfall', arena: 'flat', drop: 8, expected: []
  }),
  nofall_status: Object.assign({}, legitBase, {
    // NoFall "status" mode: the landing tick sends a ground-status packet without its position.
    code: 'nfstat', legit: false, arena: 'flat', drop: 8, cheat: { noFallStatus: true },
    expected: ['Simulation/Offset', 'GroundSpoof/NoFall']
  }),
  noweb_dig: Object.assign({}, legitBase, {
    // NoWeb "dig" mode: START + ABORT + STOP on the web every tick, web ignored.
    code: 'nwdig', legit: false, arena: 'web', jumpChance: 0.04, cheat: { noWebDig: true },
    expected: ['Dig/Sequence', 'NoWeb/Stuck', 'Simulation/Offset']
  }),
  rebreak: Object.assign({}, legitBase, {
    // SpeedMine "instant" mode: re-place a mined block and finish it with a lone STOP.
    code: 'rebreak', legit: false, task: 'build', arena: 'build', opponent: 'opponent_passive', items: 'build',
    cheat: { rebreak: true }, expected: ['Dig/Sequence']
  }),
  elytra_spam: Object.assign({}, legitBase, {
    // Elytra fly mode: START_FALL_FLYING twice per airborne tick without an elytra, slow descent.
    code: 'espam', legit: false, arena: 'flat', jumpChance: 0.25, cheat: { elytraSpam: true },
    expected: ['BadPackets/FallFlying', 'Simulation/Offset']
  }),
  tickbase: Object.assign({}, legitBase, {
    // Tick base: bank up to 3 ticks at 0.9x while out of reach, spend them at once on approach.
    code: 'tbase', legit: false, spacing: [2.6, 4.4], cheat: { tickBase: { max: 3 } },
    expected: ['Timer/Balance', 'Timer/Clock']
  }),
  invmove_swap: Object.assign({}, legitBase, {
    // Inventory move "close swap": click and close the inventory in the same tick, while moving.
    code: 'invswap', legit: false, cheat: { invSwap: true }, expected: ['Inventory/Instant']
  }),
  clicker_lognormal: Object.assign({}, legitBase, {
    // "Human" autoclicker: i.i.d. log-normal intervals (sigma 0.45) at 11-14 CPS, human aim.
    code: 'lnclick', legit: false, clicker: 'lognormal', cps: [11, 14], expected: ['AutoClicker/Distribution']
  }),
  // ---- beyond simulation (0.6.0) ----
  aimlock: Object.assign({}, legitBase, {
    code: 'alock', legit: false, aim: 'lock', expected: ['Probe/Aim', 'Aim/Smooth']
  }),
  movefix: Object.assign({}, legitBase, {
    code: 'mfix',
    legit: false,
    cheat: { moveFix: true },
    // The camera of a silent-aura user lags behind; the aura does the aiming.
    humanAim: { gain: 0.15, reactionTicks: 4.5, noise: 0.3 },
    expected: ['Input/MoveFix', 'Probe/Aim', 'Aim/Smooth', 'Aim/Snap', 'Aim/Sensitivity']
  }),
  tolerance_speed: Object.assign({}, legitBase, {
    code: 'tspeed', legit: false, cheat: { toleranceSpeed: 0.0025 }, expected: ['Simulation/Drift']
  }),
  tolerance_glide: Object.assign({}, legitBase, {
    code: 'tglide', legit: false, jumpChance: 0.1, cheat: { toleranceGlide: 0.0025 }, expected: ['Simulation/Drift']
  }),
  legit_miner: Object.assign({}, legitBase, {
    code: 'lminer', task: 'mine', arena: 'mine', opponent: 'opponent_passive', items: 'mine', expected: []
  }),
  xray: Object.assign({}, legitBase, {
    code: 'xray', legit: false, task: 'mine', arena: 'mine', opponent: 'opponent_passive', items: 'mine',
    cheat: { xray: true }, expected: ['Probe/Ore']
  }),
  // ---- round 7: public bypass reports (2026-08..11) ----
  keepsprint_swap: Object.assign({}, legitBase, {
    // KeepSprint with LiquidBounce's KeepSprint disabler: slot+1 and back before every hit.
    code: 'kswap', legit: false, cheat: { keepSprint: true, slotSwap: true }, clickerOptions: { cps: 3.0 },
    spacing: [1.7, 2.5], spacingControl: { forward: 0.1, back: 0.6, sprint: 0.1 }, jumpChance: 0.03,
    expected: ['KeepSprint/Slowdown']
  }),
  legit_tp: Object.assign({}, legitBase, {
    // Teleported in place every 6 s (plugin teleports); confirms like vanilla.
    code: 'ltp', tpEvery: 6, expected: []
  }),
  tpskip: Object.assign({}, legitBase, {
    // Teleport-confirm cancel (a public bypass report): keeps moving and fighting with the confirm held 3 s.
    code: 'tpskip', legit: false, tpEvery: 6, cheat: { tpSkip: true }, expected: ['BadPackets/Teleport']
  }),
  legit_webbreak: Object.assign({}, legitBase, {
    // Fights in the cobweb arena with a sword and breaks the webs it walks into (slowed until done).
    code: 'lwbreak', arena: 'web', items: 'sword', jumpChance: 0.04, webBreak: true, expected: []
  }),
  noweb_break: Object.assign({}, legitBase, {
    // NoWeb "break" (a public bypass report): the same correctly timed digs, but the web is ignored from START.
    code: 'nwbreak', legit: false, arena: 'web', items: 'sword', jumpChance: 0.04, cheat: { noWebBreak: true },
    expected: ['NoWeb/Stuck', 'Simulation/Offset']
  }),
  // ---- round 9: mace PvP (lib/mace.js; open-source mace mods, 2026) ----
  legit_mace: Object.assign({}, legitBase, {
    // Dropped above the opponent every 5 s: mace smashes (Wind Burst), human-paced attribute swaps,
    // wind-charge jumps with the camera turned down by hand.
    code: 'lmace', arena: 'flat', items: 'mace', maceDrop: true, expected: []
  }),
  mace_spoof: Object.assign({}, legitBase, {
    // Wurst MaceDMG / LiquidBounce MaceKill: fake fall height (4 unchanged positions, +22.4, back).
    code: 'mspoof', legit: false, arena: 'flat', items: 'mace', maceDrop: true, cheat: { maceSpoof: true },
    expected: ['Simulation/Offset', 'BadPackets/Position']
  }),
  stunslam: Object.assign({}, legitBase, {
    // "0-tick" auto stun slam: axe hit, swap, mace hit inside one tick.
    code: 'sslam', legit: false, arena: 'flat', items: 'mace', maceDrop: true, cheat: { stunSlamInstant: true },
    expected: ['ActionOrder/Tick']
  }),
  stunslam_post: Object.assign({}, legitBase, {
    // BetterMaceSwap auto stun slam: the mace swap and hit from END_CLIENT_TICK.
    code: 'sslamp', legit: false, arena: 'flat', items: 'mace', maceDrop: true, cheat: { stunSlamPost: true },
    expected: ['PacketOrder/Post', 'ActionOrder/Tick']
  }),
  breachswap_silent: Object.assign({}, legitBase, {
    // Silent breach swap: mace in, hit, sword back, one tick.
    code: 'bswap', legit: false, arena: 'flat', items: 'mace', maceDrop: true, cheat: { breachSilent: true },
    expected: ['ActionOrder/Tick', 'AttributeSwap/RoundTrip']
  }),
  instacart: Object.assign({}, legitBase, {
    // Cart PvP InstaCart (0.10.0): rail, cart key, cart on the rail, back, in one tick.
    code: 'icart', legit: false, arena: 'flat', items: 'mace', maceDrop: true, cheat: { instaCart: true },
    expected: ['ActionOrder/Tick', 'Place/Multi']
  }),
  pearlcatch: Object.assign({}, legitBase, {
    // Instant pearl catch macro: pearl (snowball), wind charge, swap back, one tick.
    code: 'pcatch', legit: false, arena: 'flat', items: 'mace', maceDrop: true, cheat: { pearlCatch: true },
    expected: ['ActionOrder/Tick', 'HotbarMacro/Interact']
  }),
  windcharge_macro: Object.assign({}, legitBase, {
    // Wind-charge macro: silent pitch 90 on the use, slot round trip in one tick.
    code: 'wmacro', legit: false, arena: 'flat', items: 'mace', maceDrop: true, cheat: { windMacro: true },
    expected: ['UseRotation/Mismatch', 'ActionOrder/Tick', 'HotbarMacro/Interact']
  }),
  elytraswap: Object.assign({}, legitBase, {
    // Elytra / chestplate swapper: equip by right-click and swap back in one tick near the target.
    code: 'eswap', legit: false, arena: 'flat', items: 'mace', maceDrop: true, cheat: { elytraSwap: true },
    expected: ['ActionOrder/Tick', 'HotbarMacro/Interact']
  }),
  criticals_packet: Object.assign({}, legitBase, {
    // Packet criticals ("rewound" style): +0.003 / +0.001 hops with onGround=false while standing.
    code: 'crit', legit: false, cheat: { critRewound: true },
    expected: ['Simulation/Offset', 'GroundSpoof/NoGround']
  })
}

module.exports = { PROFILES }
