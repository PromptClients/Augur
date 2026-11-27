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
    expected: ['Aim/Smooth', 'AutoClicker/Distribution']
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
    expected: ['Aim/Smooth']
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
  })
}

module.exports = { PROFILES }
