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
      await rcon.command(`fill ${x} ${groundY} ${z} ${x} ${groundY + 1} ${z} minecraft:stone`)
    } else {
      await rcon.command(`setblock ${x} ${groundY} ${z} ${kind}`)
    }
  }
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
  const profiles = String(args.profiles || 'legit,legit_timed,reach,aimassist,aimassist_strong,silentaim,speed,fly,nofall,timer,keepsprint,killaura,silentaim2,triggerbot,jumpreset,backtrack,legit_inv,invmove,autototem').split(',').map((s) => s.trim()).filter(Boolean)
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
      name: oppName, host: '127.0.0.1', port: proxyPort, profile: PROFILES.opponent, opponentName: subjectName,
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
  for (const p of pairs) {
    const { x, z } = p.arena
    await buildObstacles(rcon, x, groundY, z, new Rng(hashSeed(`${seed}:arena:${p.profileKey}`)))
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
    if (p.profile.totem) {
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
  for (let s = 0; s < duration; s++) {
    await sleep(1000)
    if (s % 5 === 2) {
      // Lethal damage every 5 s: the offhand totem pops (EntityStatus 35) and must be refilled.
      for (const name of totemBots) await rcon.command(`damage ${name} 100 minecraft:generic`)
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
