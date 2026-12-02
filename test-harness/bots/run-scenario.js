'use strict'

/**
 * Runs one test phase against a local test server:
 *   - starts a latency/jitter proxy in front of the server,
 *   - connects one subject bot per profile plus a legit opponent for each,
 *   - places every pair in its own arena via RCON (resistance so nobody dies, knockback still applies),
 *   - lets them fight for --duration seconds,
 *   - writes a manifest (bot roles, expected checks, combat window, bot-side stats) for scoring.
 *
 * Usage:
 *   node bots/run-scenario.js --port 25599 --rcon-port 25598 --rcon-password pw \
 *        --latency 120 --jitter 25 --duration 60 --profiles legit,reach,aimassist,aimassist_strong,silentaim \
 *        --arena-z 0 --seed 1 --out results/phase-120.json
 */

const fs = require('fs')
const path = require('path')
const { Rng, hashSeed } = require('./lib/rng')
const { LatencyProxy } = require('./lib/latency-proxy')
const { Rcon } = require('./lib/rcon')
const { CombatBot } = require('./lib/combat-bot')
const { PROFILES } = require('./profiles')

const LOCAL_HOSTS = new Set(['127.0.0.1', 'localhost', '::1'])

function parseArgs (argv) {
  const out = {}
  for (let i = 2; i < argv.length; i++) {
    const a = argv[i]
    if (!a.startsWith('--')) continue
    const key = a.slice(2)
    const next = argv[i + 1]
    if (next === undefined || next.startsWith('--')) {
      out[key] = true
    } else {
      out[key] = next
      i++
    }
  }
  return out
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

/**
 * A few obstacles around the arena centre so legit movement covers collisions, step-ups onto
 * slabs and jumps onto blocks (the superflat floor alone would only test open-field physics).
 * The spawn points (x-2 / x+2) stay clear.
 */
async function buildObstacles (rcon, cx, groundY, cz, rng) {
  const kinds = ['minecraft:smooth_stone_slab', 'minecraft:smooth_stone_slab', 'minecraft:smooth_stone_slab',
    'minecraft:stone', 'minecraft:stone', 'pillar']
  for (let i = 0; i < 10; i++) {
    let dx = 0
    let dz = 0
    do {
      dx = rng.int(-6, 6)
      dz = rng.int(-5, 5)
    } while (Math.abs(dz) < 1 && Math.abs(Math.abs(dx) - 2) < 2)
    const x = Math.floor(cx) + dx
    const z = Math.floor(cz) + dz
    const kind = kinds[i % kinds.length]
    if (kind === 'pillar') {
      await checked(rcon, `fill ${x} ${groundY} ${z} ${x} ${groundY + 1} ${z} minecraft:stone`)
    } else {
      await checked(rcon, `setblock ${x} ${groundY} ${z} ${kind}`)
    }
  }
}

/** Items each task needs (RCON item replace, re-run periodically for consumables). */
const ITEMS = {
  build: ['hotbar.0 with minecraft:cobblestone 64', 'hotbar.1 with minecraft:stone_pickaxe'],
  crystal: ['hotbar.0 with minecraft:end_crystal 64'],
  shield: ['weapon.offhand with minecraft:shield'],
  elytra: ['armor.chest with minecraft:elytra'],
  // 0.14.0: rockets in the slot the bot holds (hotbar 0, selected at spawn).
  elytra_rockets: ['armor.chest with minecraft:elytra', 'hotbar.0 with minecraft:firework_rocket 64'],
  mine: ['hotbar.1 with minecraft:diamond_pickaxe[minecraft:enchantments={levels:{"minecraft:efficiency":5}}]'],
  sword: ['hotbar.0 with minecraft:iron_sword'],
  // Mace PvP (0.9.0): see lib/mace.js for the hotbar layout. Consumables first (refilled).
  mace: [
    'hotbar.3 with minecraft:wind_charge 64',
    'hotbar.4 with minecraft:snowball 16',
    'hotbar.0 with minecraft:iron_sword',
    'hotbar.1 with minecraft:iron_axe',
    'hotbar.2 with minecraft:mace[minecraft:enchantments={levels:{"minecraft:wind_burst":1}}]',
    'hotbar.5 with minecraft:elytra',
    'hotbar.6 with minecraft:rail 64',
    'hotbar.7 with minecraft:minecart',
    'armor.chest with minecraft:iron_chestplate'
  ]
}

const CHEST_ITEMS = ['diamond', 'iron_ingot', 'gold_ingot', 'emerald', 'apple', 'bread', 'arrow', 'coal']

function chestItems () {
  return CHEST_ITEMS.map((id, i) => `{Slot:${i}b,id:"minecraft:${id}",count:${1 + (i % 4)}}`).join(',')
}

function chestCommand (x, y, z) {
  return `setblock ${x} ${y} ${z} minecraft:chest{Items:[${chestItems()}]} replace`
}

/**
 * 0.13.0: a loot chest as a SkyWars or dungeon chest looks: about 14 items scattered over the 27
 * slots, a new layout on every refill (the Inventory/Fitts profiles need cursor moves of many lengths).
 */
const LOOT_ITEMS = ['diamond', 'iron_ingot', 'gold_ingot', 'emerald', 'apple', 'bread', 'arrow', 'coal',
  'cobblestone', 'oak_planks', 'stick', 'string', 'feather', 'redstone', 'lapis_lazuli', 'egg']
function scatteredItems (rng) {
  const slots = []
  for (let i = 0; i < 27; i++) slots.push(i)
  for (let i = slots.length - 1; i > 0; i--) {
    const j = rng.int(0, i)
    const t = slots[i]
    slots[i] = slots[j]
    slots[j] = t
  }
  const n = rng.int(11, 17)
  return slots.slice(0, n).sort((a, b) => a - b)
    .map((slot, i) => `{Slot:${slot}b,id:"minecraft:${LOOT_ITEMS[(slot + i) % LOOT_ITEMS.length]}",count:${1 + (slot % 5)}}`).join(',')
}

/** Refills an existing chest (setblock fails on an unchanged block, so merge the contents). */
function chestRefill (x, y, z) {
  return `data merge block ${x} ${y} ${z} {Items:[${chestItems()}]}`
}

/** Arena variants beyond the default obstacle course. Returns extra info for the subject bot. */
/** Runs an RCON command and reports responses that indicate failure. */
async function checked (rcon, cmd, log) {
  const res = String(await rcon.command(cmd) || '')
  if (/not loaded|Unknown|Incorrect|Invalid|Expected|No blocks/i.test(res)) {
    (log || console.log)(`rcon: "${cmd.slice(0, 80)}" -> ${res.trim().slice(0, 160)}`)
  }
  return res
}

async function buildArena (rcon, kind, cx, groundY, cz, rng) {
  const bx = Math.floor(cx)
  const bz = Math.floor(cz)
  const info = { waterTop: groundY }
  switch (kind) {
    case undefined:
    case null:
      await buildObstacles(rcon, cx, groundY, cz, rng)
      break
    case 'flat':
    case 'build':
      break
    case 'web': {
      // Cobwebs at feet and head height, the spawn cells (x-2 / x+2) kept clear.
      for (let i = 0; i < 26; i++) {
        const dx = rng.int(-6, 6)
        const dz = rng.int(-5, 5)
        if (dz === 0 && (dx === -2 || dx === 2)) continue
        await checked(rcon, `setblock ${bx + dx} ${groundY + (i % 3 === 0 ? 1 : 0)} ${bz + dz} minecraft:cobweb`)
      }
      break
    }
    case 'water':
      // Two 3x3 pools one block deep in the floor, between and beside the spawns.
      await checked(rcon, `fill ${bx - 1} ${groundY - 1} ${bz - 1} ${bx + 1} ${groundY - 1} ${bz + 1} minecraft:water`)
      await checked(rcon, `fill ${bx - 1} ${groundY - 1} ${bz + 3} ${bx + 1} ${groundY - 1} ${bz + 5} minecraft:water`)
      break
    case 'lake':
      // A shallow lake (one block deep) the fight happens in: legs in water, eyes always above it.
      await checked(rcon, `fill ${bx - 7} ${groundY - 1} ${bz - 5} ${bx + 7} ${groundY - 1} ${bz + 5} minecraft:water`)
      break
    case 'crystal':
      await checked(rcon, `fill ${bx - 10} ${groundY - 1} ${bz - 10} ${bx + 10} ${groundY - 1} ${bz + 10} minecraft:obsidian`)
      break
    case 'mine': {
      // A block of deepslate 20 high just beside the spawn line (41 x 29 blocks), with twelve real
      // diamond ores inside. Ore depth: Augur keeps decoys in it (Probe/Ore).
      const rock = { x0: bx - 20, x1: bx + 20, z0: bz + 2, z1: bz + 30, y0: groundY, y1: groundY + 19 }
      await checked(rcon, `fill ${rock.x0} ${rock.y0} ${rock.z0} ${rock.x1} ${rock.y1} ${rock.z1} minecraft:deepslate`)
      for (let i = 0; i < 12; i++) {
        await checked(rcon, `setblock ${bx + rng.int(-18, 18)} ${groundY + rng.int(0, 2)} ${bz + rng.int(5, 28)} minecraft:deepslate_diamond_ore`)
      }
      info.rock = rock
      break
    }
    case 'meadow': {
      // 0.11.0: plants with a random render offset (short grass, ferns, flowers) over the whole
      // fight area. They have no collision, but up to 0.10.0 their offset marked them "dynamic"
      // and the engine exempted every tick near one (the superflat arenas never had any).
      const plants = ['minecraft:short_grass', 'minecraft:short_grass', 'minecraft:fern', 'minecraft:dandelion',
        'minecraft:poppy', 'minecraft:short_grass', 'minecraft:cornflower', 'minecraft:short_grass']
      await checked(rcon, `fill ${bx - 9} ${groundY} ${bz - 7} ${bx + 9} ${groundY} ${bz + 7} minecraft:short_grass replace minecraft:air`)
      for (let i = 0; i < 40; i++) {
        const dx = rng.int(-9, 9)
        const dz = rng.int(-7, 7)
        await checked(rcon, `setblock ${bx + dx} ${groundY} ${bz + dz} ${plants[i % plants.length]}`)
      }
      if (rng.int(0, 1) === 0) {
        // A few obstacles among the plants (steps and jumps onto blocks next to plants).
        await buildObstacles(rcon, cx, groundY, cz, rng)
      }
      break
    }
    case 'chest': {
      const chest = { x: bx - 2, y: groundY, z: bz + 2 }
      await checked(rcon, chestCommand(chest.x, chest.y, chest.z))
      info.chest = chest
      break
    }
    case 'loot': {
      const chest = { x: bx - 2, y: groundY, z: bz + 2 }
      await checked(rcon, `setblock ${chest.x} ${chest.y} ${chest.z} minecraft:chest{Items:[${scatteredItems(rng)}]} replace`)
      info.chest = chest
      info.scattered = true
      break
    }
    default:
      throw new Error(`unknown arena ${kind}`)
  }
  return info
}

async function main () {
  const args = parseArgs(process.argv)
  const host = args.host || '127.0.0.1'
  if (!LOCAL_HOSTS.has(host)) {
    // The cheat profiles are test fixtures for this harness's own server only.
    throw new Error(`refusing to connect bots to non-local host ${host}`)
  }
  const port = Number(args.port || 25599)
  const rconPort = Number(args['rcon-port'] || 25598)
  const rconPassword = args['rcon-password']
  const latency = Number(args.latency ?? 50)
  const jitter = Number(args.jitter ?? Math.round(latency / 5))
  const duration = Number(args.duration || 60)
  const profiles = String(args.profiles || Object.keys(PROFILES).filter((k) => !k.startsWith('opponent')).join(',')).split(',').map((s) => s.trim()).filter(Boolean)
  const arenaZ = Number(args['arena-z'] || 0)
  const seed = Number(args.seed || 1)
  const out = args.out || path.join(__dirname, '..', 'results', `phase-${latency}.json`)
  const log = (msg) => console.log(`[scenario ${latency}ms] ${msg}`)

  for (const p of profiles) {
    if (!PROFILES[p]) throw new Error(`unknown profile ${p}`)
  }

  const rcon = new Rcon('127.0.0.1', rconPort, rconPassword)
  await rcon.connect()
  const proxy = new LatencyProxy({ targetPort: port, latencyMs: latency, jitterMs: jitter, rng: new Rng(seed ^ 0xabc) })
  const proxyPort = await proxy.start()
  log(`proxy :${proxyPort} -> :${port} (rtt ${latency}ms +/- ${jitter / 2}ms per direction)`)

  const pairs = []
  profiles.forEach((p, i) => {
    const profile = PROFILES[p]
    const subjectName = `${profile.code}_${latency}`.slice(0, 16)
    const oppName = `opp_${profile.code}_${latency}`.slice(0, 16)
    const subject = new CombatBot({
      name: subjectName, host: '127.0.0.1', port: proxyPort, profile, opponentName: oppName,
      rng: new Rng(hashSeed(`${seed}:${subjectName}`)), log
    })
    const opponent = new CombatBot({
      name: oppName, host: '127.0.0.1', port: proxyPort, profile: PROFILES[profile.opponent || 'opponent'], opponentName: subjectName,
      rng: new Rng(hashSeed(`${seed}:${oppName}`)), log
    })
    pairs.push({ profileKey: p, profile, subject, opponent, arena: { x: i * 200 + 0.5, z: arenaZ + 0.5 } })
  })

  const all = pairs.flatMap((p) => [p.subject, p.opponent])
  for (const b of all) {
    await b.connect()
    log(`${b.name} spawned`)
    await sleep(300)
  }

  await rcon.command('gamerule doDaylightCycle false')
  await rcon.command('gamerule doWeatherCycle false')
  await rcon.command('gamerule doImmediateRespawn true')
  await rcon.command('gamerule naturalRegeneration true')
  await rcon.command('time set day')
  const groundY = -60
  // 1) Move every pair to its arena so the server loads the arena chunks (commands on unloaded
  //    chunks fail silently), then 2) build the arenas, then 3) put the bots back on their spawns.
  for (const p of pairs) {
    const { x, z } = p.arena
    await rcon.command(`tp ${p.subject.name} ${x - 2} ${groundY} ${z} -90 0`)
    await rcon.command(`tp ${p.opponent.name} ${x + 2} ${groundY} ${z} 90 0`)
  }
  await Promise.all(all.map((b) => b.bot.waitForChunksToLoad().catch(() => {})))
  await sleep(2500)
  for (const p of pairs) {
    const { x, z } = p.arena
    p.info = await buildArena(rcon, p.profile.arena, x, groundY, z, new Rng(hashSeed(`${seed}:arena:${p.profileKey}`)))
    p.subject.home = { x: x - 2, z }
    p.subject.arenaInfo = p.info
    p.opponent.home = { x: x + 2, z }
    p.opponent.arenaInfo = p.info
    if (p.profile.needsArmorStand) {
      await rcon.command(`summon minecraft:armor_stand ${x} ${groundY} ${z + 1} {Invulnerable:1b,NoGravity:1b}`)
    }
    await rcon.command(`tp ${p.subject.name} ${x - 2} ${groundY} ${z} -90 0`)
    await rcon.command(`tp ${p.opponent.name} ${x + 2} ${groundY} ${z} 90 0`)
    for (const b of [p.subject, p.opponent]) {
      await rcon.command(`gamemode survival ${b.name}`)
      if (!(b === p.subject && p.profile.totem)) {
        await rcon.command(`effect give ${b.name} minecraft:resistance infinite 4 true`)
      }
      await rcon.command(`effect give ${b.name} minecraft:saturation infinite 0 true`)
    }
    for (const item of ITEMS[p.profile.items] || []) {
      await rcon.command(`item replace entity ${p.subject.name} ${item}`)
    }
    if (p.profile.totem) {
      // Vanilla pops a main-hand totem before the offhand one: keep the held slot busy (a stick hits
      // like a fist), so `give` never puts a totem in the hand and every pop empties the offhand.
      if (!ITEMS[p.profile.items]) {
        await rcon.command(`item replace entity ${p.subject.name} hotbar.0 with minecraft:stick`)
      }
      await rcon.command(`give ${p.subject.name} minecraft:totem_of_undying 16`)
      await rcon.command(`item replace entity ${p.subject.name} weapon.offhand with minecraft:totem_of_undying`)
    }
  }
  // Let chunks load, teleports settle and transaction RTT estimates warm up.
  await Promise.all(all.map((b) => b.bot.waitForChunksToLoad().catch(() => {})))
  await sleep(4000)

  const combatStart = Date.now()
  log(`combat start (${duration}s)`)
  for (const b of all) b.setActive(true)
  const totemBots = pairs.filter((p) => p.profile.totem).map((p) => p.subject.name)
  const lootRng = new Rng(seed ^ 0x10075)
  for (let s = 0; s < duration; s++) {
    await sleep(1000)
    if (s % 5 === 2) {
      // Lethal damage every 5 s: the offhand totem pops (EntityStatus 35) and must be refilled.
      for (const name of totemBots) {
        await rcon.command(`damage ${name} 100 minecraft:generic`)
        // One totem back per pop: long (probe) sessions would otherwise run out after 16 pops,
        // and a dead bot respawns at the world spawn while its opponent still swings at it.
        await rcon.command(`give ${name} minecraft:totem_of_undying 1`)
      }
    }
    if (s % 10 === 1) {
      // Elytra bots: launch from 30 blocks up (they glide back down, land, and launch again).
      for (const p of pairs) {
        if (p.profile.task === 'elytra' || p.profile.drop) {
          const { x, z } = p.arena
          const up = p.profile.drop || 30
          await rcon.command(`tp ${p.subject.name} ${x - 2} ${groundY + up} ${z}`)
        }
      }
    }
    if (s % 5 === 1) {
      // Mace bots: put the subject 7-10 blocks above its opponent, so the fall ends in a smash.
      for (const p of pairs) {
        if (!p.profile.maceDrop) continue
        const o = p.opponent.bot && p.opponent.bot.entity
        if (!o) continue
        const up = 7 + (s % 4)
        const dx = ((s * 7) % 5 - 2) * 0.3
        await rcon.command(`tp ${p.subject.name} ${(o.position.x + dx).toFixed(2)} ${(o.position.y + up).toFixed(2)} ${(o.position.z - 0.6).toFixed(2)}`)
      }
    }
    for (const p of pairs) {
      if (p.profile.tpEvery && s % p.profile.tpEvery === 3) {
        // A plugin-style teleport to where the player already is (relative to the player).
        await rcon.command(`execute as ${p.subject.name} at @s run tp @s ~ ~ ~`)
      }
    }
    if (s % 2 === 1) {
      // Loot chests (0.13.0): a new scattered layout every 2 s, so a looter never meets an empty chest.
      for (const p of pairs) {
        if (p.info && p.info.chest && p.info.scattered) {
          await checked(rcon, `data merge block ${p.info.chest.x} ${p.info.chest.y} ${p.info.chest.z} {Items:[${scatteredItems(lootRng)}]}`, log)
        }
      }
    }
    if (s % 5 === 4) {
      // Housekeeping: clear placed cobblestone, refill chests and consumables.
      for (const p of pairs) {
        const bx = Math.floor(p.arena.x)
        const bz = Math.floor(p.arena.z)
        if (p.profile.arena === 'build') {
          await rcon.command(`fill ${bx - 9} ${groundY} ${bz - 8} ${bx + 9} ${groundY + 6} ${bz + 8} minecraft:air replace minecraft:cobblestone`)
        }
        if (p.profile.items === 'build' || p.profile.items === 'crystal') {
          await rcon.command(`item replace entity ${p.subject.name} ${ITEMS[p.profile.items][0]}`)
        }
        if (p.profile.items === 'mace') {
          for (const item of ITEMS.mace.slice(0, 2)) await rcon.command(`item replace entity ${p.subject.name} ${item}`)
        }
        if (p.info && p.info.chest && !p.info.scattered) {
          await checked(rcon, chestRefill(p.info.chest.x, p.info.chest.y, p.info.chest.z), log)
        }
      }
    }
    if (s % 15 === 14) {
      const summary = pairs.map((p) => `${p.subject.name}: hits ${p.subject.stats.attacks}, kb ${p.subject.stats.velocityPackets}`).join(' | ')
      log(`t+${s + 1}s ${summary}`)
    }
  }
  const combatEnd = Date.now()
  for (const b of all) b.setActive(false)
  log('combat end')
  await sleep(1500)

  const manifest = {
    latencyMs: latency,
    jitterMs: jitter,
    seed,
    durationSeconds: duration,
    combatStart,
    combatEnd,
    bots: []
  }
  for (const p of pairs) {
    manifest.bots.push({
      name: p.subject.name,
      role: 'subject',
      profile: p.profileKey,
      legit: p.profile.legit,
      expected: p.profile.expected,
      opponent: p.opponent.name,
      stats: p.subject.stats
    })
    manifest.bots.push({
      name: p.opponent.name,
      role: 'opponent',
      profile: 'opponent',
      legit: true,
      expected: [],
      opponent: p.subject.name,
      stats: p.opponent.stats
    })
  }
  fs.mkdirSync(path.dirname(out), { recursive: true })
  fs.writeFileSync(out, JSON.stringify(manifest, null, 2))
  if (process.env.AUGUR_BOT_TRACE === '1') {
    const traces = {}
    for (const b of all) traces[b.name] = b.trace
    fs.writeFileSync(out.replace(/\.json$/, '.bot-trace.json'), JSON.stringify(traces))
  }
  log(`manifest written to ${out}`)

  for (const b of all) b.quit()
  await sleep(1000)
  await proxy.stop()
  rcon.close()
}

main().then(() => process.exit(0)).catch((e) => {
  console.error(e.stack || e)
  process.exit(1)
})
