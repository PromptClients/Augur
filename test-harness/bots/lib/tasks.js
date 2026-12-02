'use strict'

const { Vec3 } = require('vec3')
const geo = require('./geometry')
const fs = require('fs')
const path = require('path')

/**
 * 0.13.0: real players' inventory moves (human-data/fitts_vpt.py: cursor travel in GUI pixels and the
 * time it took, from OpenAI's VPT recordings). The Fitts legit looter takes each move's time from a
 * real move of about the same length. Loaded lazily; absent data falls back to a Fitts model.
 */
let VPT_MOVES = null
function vptMoves () {
  if (VPT_MOVES !== null) return VPT_MOVES
  VPT_MOVES = []
  try {
    const f = path.join(__dirname, '..', '..', 'human-data', 'fitts-vpt.json')
    const d = JSON.parse(fs.readFileSync(f, 'utf8'))
    for (const e of d.sequences) for (const [dist, ms] of e.pairs) if (ms <= 1500) VPT_MOVES.push([dist, ms])
    VPT_MOVES.sort((a, b) => a[0] - b[0])
  } catch (e) {
    VPT_MOVES = []
  }
  return VPT_MOVES
}

/** Centre of a chest slot (three-row chest screen, GUI pixels). */
function slotPos (slot) {
  return [8 + (slot % 9) * 18 + 8, 18 + Math.floor(slot / 9) * 18 + 8]
}
function slotDist (a, b) {
  const pa = slotPos(a)
  const pb = slotPos(b)
  return Math.hypot(pa[0] - pb[0], pa[1] - pb[1])
}

const EYE = 1.62
const REACH = 4.4

/** Float32 break progress per tick: tool speed / hardness / (correct tool ? 30 : 100), like BlockState.getDestroyProgress. */
function destroyProgress (toolSpeed, hardness, correctTool) {
  return Math.fround(Math.fround(Math.fround(toolSpeed) / Math.fround(hardness)) / (correctTool ? 30 : 100))
}

const HARDNESS = { cobblestone: 2.0, stone: 1.5, deepslate: 3.0, deepslate_diamond_ore: 4.5, diamond_ore: 3.0 }
/** Diamond pickaxe with Efficiency V (8 + 5^2 + 1), the tool of the mining profiles. */
const MINE_TOOL_SPEED = 34.0

/**
 * World tasks for harness bots: building, mining, end-crystal PvP, shield blocking and chest
 * looting, each in a legit (vanilla packet order, aimed with the mouse pipeline, human timing)
 * and a cheating variant selected by the profile's `cheat` switches. Everything is written as raw
 * packets in the client-tick order the vanilla client uses.
 */
class Tasks {
  constructor (cb) {
    this.cb = cb
    this.bot = cb.bot
    this.rng = cb.rng
    this.profile = cb.profile
    this.cheat = cb.cheat
    this.kind = cb.profile.task
    this.seq = 1000
    this.cooldown = this.rng.int(20, 40)
    this.aimPoint = null
    this.dig = null
    this.crystal = null
    this.loot = null
    this.blocking = false
    this.blockTicks = 0
    this.wander = { ticks: 0, forward: false, strafe: 0 }
    this.maxEntityId = 0
    this.fastPlaceTicks = 0
    this.stats = cb.stats
    this.stats.placed = 0
    this.stats.digs = 0
    this.stats.crystals = 0
    this.stats.loots = 0
    this.stats.blocks = 0
    this._listen()
  }

  _listen () {
    const client = this.bot._client
    client.on('spawn_entity', (p) => {
      if (p.entityId > this.maxEntityId) this.maxEntityId = p.entityId
    })
    if (this.kind === 'loot') {
      client.on('window_items', (p) => this._onWindowItems(p))
      client.on('close_window', () => { this.loot = null })
    }
  }

  // -------------------------------------------------------------------------------------------
  // shared helpers
  // -------------------------------------------------------------------------------------------

  _eye (state) {
    return new Vec3(state.pos.x, state.pos.y + EYE, state.pos.z)
  }

  /** Human-ish mouse movement toward a world point; returns the remaining angular error (deg). */
  _aim (state, point, gain = 0.45) {
    const m = this.cb.mouse
    const e = this._eye(state)
    const tYaw = m.yaw + geo.wrapDegrees(geo.yawTo(point.x - e.x, point.z - e.z) - m.yaw)
    const tPitch = geo.pitchTo(point.x - e.x, point.y - e.y, point.z - e.z)
    const eyaw = tYaw - m.yaw
    const epitch = tPitch - m.pitch
    const g = gain * this.rng.uniform(0.8, 1.2)
    m.move(eyaw * g + this.rng.gaussian(0, 0.15), epitch * g + this.rng.gaussian(0, 0.12), this.rng.int(3, 7), this.rng)
    return Math.hypot(eyaw, epitch)
  }

  /** Block hit by the crosshair (vanilla pick from the tick-start eye, this tick's rotation). */
  _ray (state, yaw, pitch, range = REACH) {
    const l = geo.lookVector(yaw, pitch)
    return this.bot.world.raycast(this._eye(state), new Vec3(l.x, l.y, l.z), range)
  }

  _select (slot) {
    if (this.bot.quickBarSlot !== slot) this.bot.setQuickBarSlot(slot)
  }

  _swing () {
    this.cb._write('arm_animation', { hand: 0 })
  }

  _placeAt (hit) {
    const ix = hit.intersect
    const b = hit.position
    this.cb._write('block_place', {
      hand: 0,
      location: { x: b.x, y: b.y, z: b.z },
      direction: hit.face,
      cursorX: Math.fround(ix.x - b.x),
      cursorY: Math.fround(ix.y - b.y),
      cursorZ: Math.fround(ix.z - b.z),
      insideBlock: false,
      sequence: ++this.seq
    })
    this._swing()
    this.stats.placed++
  }

  /** USE_ITEM_ON without a matching view ray (scaffold / surround style). */
  _placeBlind (x, y, z, face) {
    this.cb._write('block_place', {
      hand: 0,
      location: { x, y, z },
      direction: face,
      cursorX: 0.5,
      cursorY: face === 1 ? 1.0 : 0.5,
      cursorZ: 0.5,
      insideBlock: false,
      sequence: ++this.seq
    })
    this._swing()
    this.stats.placed++
  }

  _digPacket (status, pos, face) {
    this.cb._write('block_dig', { status, location: { x: pos.x, y: pos.y, z: pos.z }, face, sequence: status === 5 ? 0 : ++this.seq })
  }

  _stand () {
    const bot = this.bot
    for (const k of ['forward', 'back', 'left', 'right', 'sprint', 'jump']) {
      if (bot.getControlState(k)) bot.setControlState(k, false)
    }
  }

  /** Short random walks around the home position between actions. */
  _wanderTick (state) {
    const bot = this.bot
    const home = this.cb.home
    const w = this.wander
    if (--w.ticks <= 0) {
      w.ticks = this.rng.int(8, 20)
      w.forward = this.rng.chance(0.5)
      w.strafe = this.rng.pick([-1, 0, 0, 1])
    }
    const far = home && Math.hypot(state.pos.x - home.x, state.pos.z - home.z) > 2.5
    if (far) {
      // turn the walk back home (rotate the camera, keep walking)
      this._aim(state, new Vec3(home.x, state.pos.y + EYE, home.z), 0.25)
      w.forward = true
      w.strafe = 0
    }
    bot.setControlState('forward', w.forward)
    bot.setControlState('back', false)
    bot.setControlState('left', w.strafe < 0)
    bot.setControlState('right', w.strafe > 0)
    bot.setControlState('sprint', false)
    bot.setControlState('jump', false)
  }

  // -------------------------------------------------------------------------------------------
  // tick entry points
  // -------------------------------------------------------------------------------------------

  /** Whole-tick tasks (no melee). Returns true when the task drove this tick. */
  tick (state, opp) {
    switch (this.kind) {
      case 'build': return this._buildTick(state)
      case 'elytra': return this._elytraTick(state)
      case 'loot': return this._lootTick(state)
      case 'mine': return this._mineTick(state)
      default: return false
    }
  }

  // -------------------------------------------------------------------------------------------
  // build + mine (legit builder, scaffold, surround, fastplace, fastbreak)
  // -------------------------------------------------------------------------------------------

  _buildTick (state) {
    const c = this.cheat
    if (this.dig) return this._digTick(state)
    if (this.rebreak && !this.aimPoint) return this._rebreakTick(state)
    if (c.surround) return this._surroundTick(state)
    if (c.scaffold) return this._scaffoldTick(state)
    if (c.fastPlace) return this._fastPlaceTick(state)
    if (this.aimPoint) return this._aimAndAct(state)
    if (--this.cooldown > 0) {
      this._wanderTick(state)
      this.cb._applyRotation(state, this.cb.mouse.yaw, this.cb.mouse.pitch)
      return true
    }
    this.cooldown = this.rng.int(15, 35)
    this._stand()
    // Alternate: mine a cobblestone nearby if there is one, otherwise place one.
    const target = this._findCobble(state)
    if (target && this.rng.chance(0.6)) {
      this.aimPoint = { kind: 'dig', block: target, point: target.offset(0.5, 0.5 + this.rng.uniform(-0.3, 0.3), 0.5), ticks: 0 }
    } else {
      const spot = this._placeSpot(state)
      if (spot) this.aimPoint = { kind: 'place', block: spot, point: spot.offset(0.5 + this.rng.uniform(-0.3, 0.3), 1.0, 0.5 + this.rng.uniform(-0.3, 0.3)), ticks: 0 }
    }
    this.cb._applyRotation(state, this.cb.mouse.yaw, this.cb.mouse.pitch)
    return true
  }

  /** A floor block 1.6-3.2 blocks away whose top is free (place target). */
  _placeSpot (state) {
    const p = state.pos
    for (let i = 0; i < 12; i++) {
      const a = this.rng.uniform(0, Math.PI * 2)
      const r = this.rng.uniform(1.6, 3.2)
      const x = Math.floor(p.x + Math.cos(a) * r)
      const z = Math.floor(p.z + Math.sin(a) * r)
      const floorY = Math.floor(p.y) - 1
      const below = this.bot.blockAt(new Vec3(x, floorY, z))
      const above = this.bot.blockAt(new Vec3(x, floorY + 1, z))
      const above2 = this.bot.blockAt(new Vec3(x, floorY + 2, z))
      if (!below || !above || !above2 || below.boundingBox !== 'block' || above.name !== 'air' || above2.name !== 'air') continue
      if (this._playerNear(x + 0.5, z + 0.5, 1.0)) continue
      return new Vec3(x, floorY, z)
    }
    return null
  }

  _playerNear (x, z, r) {
    for (const name of Object.keys(this.bot.players)) {
      const e = this.bot.players[name].entity
      if (e && Math.abs(e.position.x - x) < r && Math.abs(e.position.z - z) < r) return true
    }
    return false
  }

  _findCobble (state) {
    const p = state.pos
    const found = this.bot.findBlocks({ matching: (b) => b && b.name === 'cobblestone', maxDistance: 4, count: 8, point: p })
    const eye = this._eye(state)
    for (const v of found) {
      const centre = v.offset(0.5, 0.5, 0.5)
      if (centre.distanceTo(eye) < 3.8 && centre.distanceTo(eye) > 1.2) return v
    }
    return null
  }

  _aimAndAct (state) {
    const a = this.aimPoint
    a.ticks++
    const err = this._aim(state, a.point, 0.5)
    const yaw = this.cb.mouse.yaw
    const pitch = this.cb.mouse.pitch
    this.cb._applyRotation(state, yaw, pitch)
    if (a.ticks > 40) {
      this.aimPoint = null
      return true
    }
    if (err > 6 || a.ticks < 4) return true
    const hit = this._ray(state, yaw, pitch)
    if (!hit || !hit.position.equals(a.block)) return true
    if (a.kind === 'place') {
      this._select(0)
      this._placeAt(hit)
      this.aimPoint = null
    } else {
      this._select(1)
      this._startDig(state, hit)
      this.aimPoint = null
    }
    return true
  }

  /** Vanilla mining: START + 2 swings in the first tick, one swing per tick, STOP in the tick progress reaches 1. */
  _startDig (state, hit, toolSpeed = 4.0) {
    const block = this.bot.blockAt(hit.position)
    if (!block) return
    const hardness = HARDNESS[block.name] || 1.5
    const per = destroyProgress(toolSpeed, hardness, true) // stone pickaxe on stone/cobblestone by default
    this._digPacket(0, hit.position, hit.face)
    this._swing()
    const progress = per
    this.dig = { pos: hit.position, face: hit.face, per, progress, ticks: 1 }
    this.stats.digs++
    this._swing()
  }

  _digTick (state) {
    const d = this.dig
    this.cb._applyRotation(state, this.cb.mouse.yaw, this.cb.mouse.pitch)
    this._stand()
    d.ticks++
    d.progress = Math.fround(d.progress + d.per)
    const finishAt = this.cheat.fastBreak ? 0.7 : 1.0
    if (d.progress >= finishAt) {
      this._digPacket(2, d.pos, d.face)
      this._swing()
      this.dig = null
      this.stats.blocks++
      if (this.cheat.rebreak) this.rebreak = { pos: d.pos.clone(), stage: 'place', ticks: 0, left: 4 }
      return true
    }
    this._swing()
    return true
  }

  // -------------------------------------------------------------------------------------------
  // mining in a block of deepslate: a legit strip miner, and x-ray (tunnels to the diamond ores
  // its world shows, decoys included, which no visible face reveals)
  // -------------------------------------------------------------------------------------------

  _mineTick (state) {
    if (this.dig) return this._digTick(state)
    const rock = this.cb.arenaInfo && this.cb.arenaInfo.rock
    const bot = this.bot
    const p = state.pos
    const fx = Math.floor(p.x)
    const fy = Math.floor(p.y)
    const fz = Math.floor(p.z)
    if (!this.mine) this.mine = { dir: [0, 1], walk: 0, retarget: 0, goal: null, turned: false, stuck: 0, n: 0 }
    const m = this.mine
    if (process.env.AUGUR_MINE_DEBUG === '1' && ++m.n % 40 === 0) {
      const nb = (dx, dy, dz) => { const b = bot.blockAt(new Vec3(fx + dx, fy + dy, fz + dz)); return b ? b.name : '?' }
      this.cb.log(`${this.cb.name} mine pos ${p.x.toFixed(2)},${p.y.toFixed(2)},${p.z.toFixed(2)} dir ${m.dir} walk ${m.walk} stuck ${m.stuck} goal ${m.goal ? m.goal.toString() : '-'} next ${nb(m.dir[0], 0, m.dir[1])}/${nb(m.dir[0], 1, m.dir[1])} digs ${this.stats.digs}`)
    }
    // Pick the tunnel direction at the centre of a cell.
    const centred = Math.abs(p.x - (fx + 0.5)) < 0.3 && Math.abs(p.z - (fz + 0.5)) < 0.3
    if (centred && m.walk === 0) {
      if (this.cheat.xray) {
        if (--m.retarget <= 0 || !m.goal || !this._isOre(m.goal)) {
          m.retarget = 10
          m.goal = this._nearestOre(p)
        }
        if (m.goal) {
          const gx = m.goal.x - fx
          const gz = m.goal.z - fz
          if (Math.abs(gx) + Math.abs(gz) > 1) {
            m.dir = Math.abs(gx) >= Math.abs(gz) ? [Math.sign(gx), 0] : [0, Math.sign(gz)]
          }
        }
      } else if (rock && fz < rock.z0) {
        // In front of the rock: walk into it.
        m.dir = [0, 1]
      } else if (!m.turned && this.rng.chance(0.08)) {
        m.dir = this.rng.pick([[1, 0], [-1, 0], [0, 1], [0, -1]])
        m.turned = true
      }
      if (rock) {
        // Inside the rock, turn back at its sides and far end, and never leave it again through
        // the front (the strip in front, where the bots spawn, is free to cross).
        const nx = fx + m.dir[0]
        const nz = fz + m.dir[1]
        if (nx < rock.x0 + 1 || nx > rock.x1 - 1) m.dir = [-m.dir[0], 0]
        if (nz > rock.z1 - 1) m.dir = [0, -1]
        if (fz >= rock.z0 && nz < rock.z0) m.dir = this.rng.pick([[1, 0], [-1, 0]])
      }
    }
    const nx = fx + m.dir[0]
    const nz = fz + m.dir[1]
    // X-ray: the goal itself is mined when it is next to the tunnel.
    // Head height first: from the eye, the ray to the lower block would hit the upper one.
    const blocks = [new Vec3(nx, fy + 1, nz), new Vec3(nx, fy, nz)]
    if (this.cheat.xray && m.goal && Math.abs(m.goal.x - fx) + Math.abs(m.goal.z - fz) <= 1 && m.goal.y >= fy - 1 && m.goal.y <= fy + 2) {
      blocks.unshift(m.goal)
    }
    for (const b of blocks) {
      const block = bot.blockAt(b)
      if (!block || block.name === 'air' || block.name === 'cave_air') continue
      if (b.y < fy) continue
      this._stand()
      const err = this._aim(state, b.offset(0.5, 0.5, 0.5), 0.5)
      this.cb._applyRotation(state, this.cb.mouse.yaw, this.cb.mouse.pitch)
      if (err < 8) {
        // Dig what the crosshair is on if it is the block or rock right next to it on the way.
        const hit = this._ray(state, this.cb.mouse.yaw, this.cb.mouse.pitch)
        if (hit && hit.position.y >= fy && Math.max(Math.abs(hit.position.x - b.x), Math.abs(hit.position.y - b.y), Math.abs(hit.position.z - b.z)) <= 1) {
          this._select(1)
          this._startDig(state, hit, MINE_TOOL_SPEED)
          m.walk = 0
          m.stuck = 0
        } else if (++m.stuck > 40) {
          m.stuck = 0
          m.dir = this.rng.pick([[1, 0], [-1, 0], [0, 1], [0, -1]])
          m.goal = null
        }
      }
      return true
    }
    // Both cells clear: walk into the next cell.
    m.turned = false
    const target = new Vec3(nx + 0.5, fy + EYE, nz + 0.5)
    const err = this._aim(state, target, 0.45)
    this.cb._applyRotation(state, this.cb.mouse.yaw, this.cb.mouse.pitch)
    const onTarget = err < 20
    bot.setControlState('forward', onTarget)
    bot.setControlState('sprint', false)
    bot.setControlState('left', false)
    bot.setControlState('right', false)
    bot.setControlState('back', false)
    bot.setControlState('jump', false)
    m.walk = onTarget ? m.walk + 1 : m.walk
    if (m.walk > 12 || (Math.abs(p.x - (nx + 0.5)) < 0.25 && Math.abs(p.z - (nz + 0.5)) < 0.25)) {
      m.walk = 0
      this._stand()
    }
    return true
  }

  _isOre (v) {
    const b = this.bot.blockAt(v)
    return b && (b.name === 'deepslate_diamond_ore' || b.name === 'diamond_ore')
  }

  _nearestOre (p) {
    const found = this.bot.findBlocks({
      matching: (b) => b && (b.name === 'deepslate_diamond_ore' || b.name === 'diamond_ore'),
      maxDistance: 24,
      count: 16,
      point: p
    })
    let best = null
    let bestD = Infinity
    for (const v of found) {
      if (v.y < Math.floor(p.y) - 1 || v.y > Math.floor(p.y) + 2) continue
      const d = Math.abs(v.x - p.x) + Math.abs(v.z - p.z) + 2 * Math.abs(v.y - p.y)
      if (d < bestD) {
        bestD = d
        best = v
      }
    }
    return best
  }

  /**
   * Instant re-break: after mining a block legitimately, put a block back in the same spot and
   * send a lone STOP_DESTROY_BLOCK for it. The vanilla server still holds the old dig start
   * (destroyPos is never cleared) and breaks it at once.
   */
  _rebreakTick (state) {
    const rb = this.rebreak
    rb.ticks++
    this.cb._applyRotation(state, this.cb.mouse.yaw, this.cb.mouse.pitch)
    this._stand()
    const here = this.bot.blockAt(rb.pos)
    if (rb.stage === 'place') {
      if (rb.ticks > 60 || rb.left <= 0) {
        this.rebreak = null
        return true
      }
      if (here && here.name === 'cobblestone') {
        rb.stage = 'stop'
        rb.ticks = 0
        return true
      }
      if (here && here.name === 'air' && rb.ticks % 10 === 1) {
        const below = rb.pos.offset(0, -1, 0)
        this.aimPoint = { kind: 'place', block: below, point: below.offset(0.5, 1.0, 0.5), ticks: 0 }
      }
      return true
    }
    // stage 'stop': the lone STOP (with the swing a finishing dig sends).
    this._select(1)
    this._digPacket(2, rb.pos, 1)
    this._swing()
    this.stats.cheatTicks++
    rb.left--
    rb.stage = 'place'
    rb.ticks = 0
    return true
  }

  /** Scaffold: places against the floor behind/under it every few ticks without looking. */
  _scaffoldTick (state) {
    this._wanderTick(state)
    this.cb._applyRotation(state, this.cb.mouse.yaw, this.cb.mouse.pitch)
    if (--this.cooldown > 0) return true
    this.cooldown = this.rng.int(6, 12)
    const p = state.pos
    const floorY = Math.floor(p.y) - 1
    const back = geo.lookVector(this.cb.mouse.yaw + 180, 0)
    const x = Math.floor(p.x + back.x * 1.2)
    const z = Math.floor(p.z + back.z * 1.2)
    const above = this.bot.blockAt(new Vec3(x, floorY + 1, z))
    if (above && above.name === 'air' && !this._playerNear(x + 0.5, z + 0.5, 1.0)) {
      this._select(0)
      this._placeBlind(x, floorY, z, 1)
      this.stats.cheatTicks++
    }
    return true
  }

  /** Surround: four obsidian/cobble placements around the feet in one tick. */
  _surroundTick (state) {
    this._wanderTick(state)
    this.cb._applyRotation(state, this.cb.mouse.yaw, this.cb.mouse.pitch)
    if (--this.cooldown > 0) return true
    this.cooldown = this.rng.int(50, 80)
    const p = state.pos
    const fx = Math.floor(p.x)
    const fz = Math.floor(p.z)
    const floorY = Math.floor(p.y) - 1
    this._select(0)
    for (const [dx, dz] of [[1, 0], [-1, 0], [0, 1], [0, -1]]) {
      this._placeBlind(fx + dx, floorY, fz + dz, 1)
    }
    this.stats.cheatTicks++
    return true
  }

  /** FastPlace: right-click delay zeroed, a placement on every tick for a few seconds. */
  _fastPlaceTick (state) {
    const m = this.cb.mouse
    if (this.fastPlaceTicks <= 0 && --this.cooldown <= 0) {
      this.cooldown = this.rng.int(60, 100)
      this.fastPlaceTicks = 50
    }
    if (this.fastPlaceTicks > 0) {
      this.fastPlaceTicks--
      this._stand()
      // look down in front, keep the mouse moving a little every tick
      const target = Math.max(40, Math.min(75, m.pitch + this.rng.gaussian(0, 1)))
      m.move(this.rng.pick([-1, 1]) * this.rng.uniform(0.3, 1.2), (target - m.pitch) * 0.3 + this.rng.pick([-0.3, 0.3]), 4, this.rng)
      this.cb._applyRotation(state, m.yaw, m.pitch)
      const hit = this._ray(state, m.yaw, m.pitch)
      if (hit) {
        this._select(0)
        this._placeAt(hit)
        this.stats.cheatTicks++
      }
      return true
    }
    this._wanderTick(state)
    this.cb._applyRotation(state, m.yaw, m.pitch)
    return true
  }

  // -------------------------------------------------------------------------------------------
  // elytra (legit glide / ElytraFly); the scenario teleports the bot up every few seconds
  // -------------------------------------------------------------------------------------------

  _elytraTick (state) {
    const bot = this.bot
    const cb = this.cb
    const m = cb.mouse
    const e = bot.entity
    this._stand()
    if (this.glidePitch === undefined) {
      this.glidePitch = 10
      this.glideDelay = this.rng.int(2, 10)
    }
    const gliding = e.elytraFlying || state.elytraFlying
    if (!gliding && !state.onGround && state.vel.y < -0.25) {
      if (--this.glideDelay <= 0) {
        // Vanilla starts fall flying in aiStep, before moving, and tells the server.
        cb._write('entity_action', { entityId: e.id, actionId: 8, jumpBoost: 0 })
        e.elytraFlying = true
        state.elytraFlying = true
        this.stats.glides = (this.stats.glides || 0) + 1
        this.glideDelay = this.rng.int(2, 10)
      }
    }
    if (gliding || state.elytraFlying) {
      // Steer: circle (constant turn) and let the pitch wander between a dive and a pull-up.
      this.glidePitch = Math.max(-10, Math.min(30, this.glidePitch + this.rng.gaussian(0, 2.5)))
      m.move(3.0 + this.rng.gaussian(0, 0.6), (this.glidePitch - m.pitch) * 0.3 + this.rng.gaussian(0, 0.2), 4, this.rng)
    } else {
      m.move(this.rng.gaussian(0, 0.5), (5 - m.pitch) * 0.2, 4, this.rng)
    }
    cb._applyRotation(state, m.yaw, m.pitch)
    if ((gliding || state.elytraFlying) && this.cb.profile.rockets) {
      // 0.14.0: a rocket every 1.5-3 s while gliding (the rockets are in the selected hotbar slot),
      // used with this tick's rotation (vanilla: the use and the movement packet share it).
      this.rocketWait = (this.rocketWait ?? this.rng.int(10, 30)) - 1
      if (this.rocketWait <= 0) {
        this.rocketWait = this.rng.int(30, 60)
        this.seq = (this.seq || 0) + 1
        cb._write('use_item', { hand: 0, sequence: this.seq, rotation: { x: Math.fround(m.yaw), y: Math.fround(m.pitch) } })
        cb._write('arm_animation', { hand: 0 })
        this.stats.rockets = (this.stats.rockets || 0) + 1
      }
    }
    return true
  }

  // -------------------------------------------------------------------------------------------
  // chest looting (legit / stealer)
  // -------------------------------------------------------------------------------------------

  _lootTick (state) {
    const cb = this.cb
    const chest = cb.arenaInfo && cb.arenaInfo.chest
    if (!chest) return false
    if (this.loot && this.loot.open) {
      // Legit: a screen is open: no keys, no rotation, clicks at human pace, then close.
      const l = this.loot
      l.ticks++
      cb._applyRotation(state, cb.sendYaw, cb.sendPitch)
      if (this.cheat.stealer) {
        if (l.ticks >= 3) this._closeLoot()
        return true
      }
      if (l.mode === 'steal-ticks') {
        // "Humanised" stealer, tick based: a random 2-4 tick delay whatever the distance.
        if (l.slots.length > 0 && l.ticks >= l.nextClick) {
          this._quickMove(l.windowId, l.slots.shift())
          this.stats.cheatTicks++
          const [lo, hi] = this.cheat.stealTicks
          l.nextClick = l.ticks + this.rng.int(lo, hi)
        } else if (l.slots.length === 0 && l.ticks >= l.nextClick) {
          this._closeLoot()
        }
        return true
      }
      if (l.mode === 'steal-ms') {
        // Thread based (sleep between clicks): the timer chain clicks; close once it is done.
        if (l.done && l.ticks >= l.doneTick + 2) this._closeLoot()
        return true
      }
      if (l.mode === 'fitts') {
        const now = Date.now()
        if (l.slots.length > 0 && now >= l.nextAt) {
          const slot = l.slots.shift()
          this._quickMove(l.windowId, slot)
          l.last = slot
          if (l.slots.length > 0) l.nextAt = now + this._humanMoveMs(slotDist(slot, l.slots[0]))
          else l.closeAt = now + this.rng.int(200, 600)
        } else if (l.slots.length === 0 && now >= l.closeAt) {
          this._closeLoot()
        }
        return true
      }
      if (l.ticks >= l.nextClick && l.slots.length > 0 && l.clicked < l.maxClicks) {
        const slot = l.slots.shift()
        this._quickMove(l.windowId, slot)
        l.clicked++
        l.nextClick = l.ticks + this.rng.int(3, 7)
      } else if (l.ticks >= l.nextClick + 6 || l.ticks > 80) {
        this._closeLoot()
      }
      return true
    }
    if (this.loot && !this.loot.open) {
      // waiting for the window after the click
      this.loot.wait++
      cb._applyRotation(state, cb.mouse.yaw, cb.mouse.pitch)
      if (this.loot.wait > 40) this.loot = null
      return true
    }
    if (this.aimPoint) {
      const a = this.aimPoint
      a.ticks++
      const err = this._aim(state, a.point, 0.5)
      cb._applyRotation(state, cb.mouse.yaw, cb.mouse.pitch)
      if (a.ticks > 40) {
        this.aimPoint = null
        return true
      }
      if (err > 6 || a.ticks < 4) return true
      const hit = this._ray(state, cb.mouse.yaw, cb.mouse.pitch)
      if (hit && hit.position.equals(a.block)) {
        this._placeAt(hit) // opens the chest (vanilla swings on a successful interaction)
        this.stats.placed--
        this.aimPoint = null
        this.loot = { open: false, wait: 0 }
      }
      return true
    }
    if (--this.cooldown > 0) {
      this._wanderTick(state)
      cb._applyRotation(state, cb.mouse.yaw, cb.mouse.pitch)
      return true
    }
    const cd = this.profile.lootCooldown || [50, 80]
    this.cooldown = this.rng.int(cd[0], cd[1])
    this._stand()
    const block = new Vec3(chest.x, chest.y, chest.z)
    this.aimPoint = { block, point: block.offset(0.5 + this.rng.uniform(-0.2, 0.2), 0.875, 0.5 + this.rng.uniform(-0.2, 0.2)), ticks: 0 }
    cb._applyRotation(state, cb.mouse.yaw, cb.mouse.pitch)
    return true
  }

  _onWindowItems (p) {
    if (!this.loot || this.loot.open || p.windowId === 0) return
    const filled = []
    const n = Math.min(27, p.items.length - 36)
    for (let i = 0; i < n; i++) {
      if (p.items[i] && p.items[i].itemCount > 0) filled.push(i)
    }
    this.loot = {
      open: true, windowId: p.windowId, stateId: p.stateId, slots: filled, clicked: 0,
      maxClicks: this.rng.int(2, 4), ticks: 0, nextClick: this.rng.int(8, 14)
    }
    this.bot.clearControlStates()
    this.stats.loots++
    const l = this.loot
    if (this.cheat.stealTicks) {
      l.mode = 'steal-ticks'
      l.slots = this.cheat.stealOrder === 'random' ? this._shuffled(filled) : filled.slice()
      l.nextClick = this.rng.int(1, 2) // StartDelay 1-2 ticks
      return
    }
    if (this.cheat.stealMs) {
      // Sleep-based stealer: a fixed delay plus a random part, from its own thread.
      l.mode = 'steal-ms'
      l.slots = this.cheat.stealOrder === 'random' ? this._shuffled(filled) : filled.slice()
      const [base, extra] = this.cheat.stealMs
      const step = () => {
        if (this.loot !== l) return
        if (l.slots.length === 0) {
          l.done = true
          l.doneTick = l.ticks
          return
        }
        this._quickMove(l.windowId, l.slots.shift())
        this.stats.cheatTicks++
        setTimeout(step, base + this.rng.uniform(0, extra))
      }
      setTimeout(step, base + this.rng.uniform(0, extra))
      return
    }
    if (this.profile.fittsHand) {
      // Legit: every item, nearest-first with some hesitation, each move as long as a real one.
      l.mode = 'fitts'
      l.slots = this._humanOrder(filled)
      l.nextAt = Date.now() + this.rng.int(250, 500)
      return
    }
    if (this.cheat.stealer) {
      // ChestStealer (delay 0): everything, the moment the contents arrive.
      for (const slot of filled) this._quickMove(p.windowId, slot)
      this.stats.cheatTicks++
    }
  }

  _shuffled (a) {
    const out = a.slice()
    for (let i = out.length - 1; i > 0; i--) {
      const j = this.rng.int(0, i)
      const t = out[i]
      out[i] = out[j]
      out[j] = t
    }
    return out
  }

  /** Nearest remaining slot next, sometimes the second nearest (a hand sweeping a loot chest). */
  _humanOrder (filled) {
    const left = filled.slice()
    const out = []
    let cur = left.splice(this.rng.int(0, left.length - 1), 1)[0]
    out.push(cur)
    while (left.length > 0) {
      left.sort((a, b) => slotDist(cur, a) - slotDist(cur, b))
      const pick = left.length > 1 && this.rng.chance(0.3) ? 1 : 0
      cur = left.splice(pick, 1)[0]
      out.push(cur)
    }
    return out
  }

  /** A real move of about this length (VPT), or Fitts's law with real players' fit if no data. */
  _humanMoveMs (dist) {
    const m = vptMoves()
    if (m.length > 0) {
      let lo = 0
      let hi = m.length
      while (lo < hi) {
        const mid = (lo + hi) >> 1
        if (m[mid][0] < dist) lo = mid + 1
        else hi = mid
      }
      const tol = Math.max(6, dist * 0.15)
      let a = lo
      let b = lo
      while (a > 0 && dist - m[a - 1][0] <= tol) a--
      while (b < m.length && m[b][0] - dist <= tol) b++
      if (b > a) return m[this.rng.int(a, b - 1)][1]
      return m[Math.min(m.length - 1, lo)][1]
    }
    return (300 + 168 * Math.log2(dist / 16 + 1)) * this.rng.logNormal(1, 0.4)
  }

  _quickMove (windowId, slot) {
    this.cb._write('window_click', {
      windowId,
      stateId: this.loot ? this.loot.stateId : 0,
      slot,
      mouseButton: 0,
      mode: 1,
      changedSlots: [],
      cursorItem: this.cb.Item.toNotch(null)
    })
  }

  _closeLoot () {
    if (this.loot) this.cb._write('close_window', { windowId: this.loot.windowId })
    this.loot = null
  }

  // -------------------------------------------------------------------------------------------
  // shield (legit / autoblock): called from the combat tick
  // -------------------------------------------------------------------------------------------

  /**
   * Shield decisions for this tick, before clicks. Returns {blocking, allowClicks}.
   * Vanilla: while using an item, attack clicks are consumed without effect; in the tick the use
   * key is released the client sends RELEASE_USE_ITEM and still drops the clicks.
   */
  shieldTick (state, engaged) {
    const r = this._shieldDecide(state, engaged)
    if (this.blocking && this.cheat.noSlowReuse && this.cb.tickCount % 2 === 0) {
      // NoSlow "re-use": send USE_ITEM again every two ticks while already blocking.
      this.pendingUse = true
      this.stats.cheatTicks++
    }
    if (this.blocking && this.cheat.noSlowSwitch) {
      // NoSlow "slot switch": slot+1, slot+2 and back inside the tick (an offhand use continues).
      const s = this.bot.quickBarSlot || 0
      this.cb._write('held_item_slot', { slotId: s % 8 + 1 })
      this.cb._write('held_item_slot', { slotId: s % 7 + 2 })
      this.cb._write('held_item_slot', { slotId: s })
      this.stats.cheatTicks++
    }
    return r
  }

  _shieldDecide (state, engaged) {
    const cb = this.cb
    if (this.cheat.autoBlock) {
      if (!this.blocking && engaged) this._startBlock()
      return { blocking: this.blocking, allowClicks: true, releaseAround: this.blocking && this.rng.chance(0.3) }
    }
    this.blockTicks--
    if (this.blocking) {
      if (this.blockTicks <= 0 || !engaged) {
        this._digPacket(5, { x: 0, y: 0, z: 0 }, 0)
        this.blocking = false
        this.blockTicks = this.rng.int(15, 40)
        return { blocking: false, allowClicks: false }
      }
      return { blocking: true, allowClicks: false }
    }
    if (engaged && this.blockTicks <= 0 && this.rng.chance(0.08)) {
      // Sprint stops in this tick's movement code, after the use packet (vanilla order).
      this._startBlock()
      this.blockTicks = this.rng.int(10, 30)
      return { blocking: true, allowClicks: false, started: true }
    }
    return { blocking: false, allowClicks: true }
  }

  _startBlock () {
    // The use packet carries this tick's rotation; written after the rotation is chosen.
    this.pendingUse = true
    this.blocking = true
  }

  /** Writes pending use packets (after the tick's rotation is known). */
  flushUse (yaw, pitch) {
    if (this.pendingUse) {
      this.pendingUse = false
      this.cb._write('use_item', { hand: 1, sequence: ++this.seq, rotation: { x: Math.fround(yaw), y: Math.fround(pitch) } })
    }
  }

  /** AutoBlock trick: lower the shield, hit and raise it again inside one tick. */
  releaseForHit () {
    this._digPacket(5, { x: 0, y: 0, z: 0 }, 0)
    this.pendingUse = true
  }

  // -------------------------------------------------------------------------------------------
  // end crystals (legit / crystal aura with ID prediction)
  // -------------------------------------------------------------------------------------------

  /** Crystal PvP in place of melee. Returns true when it handled the clicks of this tick. */
  crystalTick (state, opp) {
    if (this.cheat.crystalExact || this.cheat.crystalNoRot) return this._crystalAuraTick(state, opp)
    const cb = this.cb
    const c = this.crystal
    if (c && c.phase === 'place') {
      c.ticks++
      const err = this._aim(state, c.point, 0.55)
      const yaw = cb.mouse.yaw
      const pitch = cb.mouse.pitch
      if (c.ticks > 30) {
        this.crystal = null
        return { yaw, pitch }
      }
      if (err < 5 && c.ticks >= 3) {
        const hit = this._ray(state, yaw, pitch)
        if (hit && hit.position.equals(c.block) && hit.face === 1) {
          this._select(0)
          this._placeAt(hit)
          this.stats.placed--
          this.stats.crystals++
          c.phase = 'wait'
          c.ticks = 0
          if (this.cheat.crystalAura) {
            // ID predict: hit the entity id the server will give the crystal, before it exists.
            this._attackId(this.maxEntityId + 1)
            this.stats.cheatTicks++
          }
        }
      }
      return { yaw, pitch }
    }
    if (c && c.phase === 'wait') {
      c.ticks++
      const e = this._crystalAt(c.block)
      if (e) {
        if (this.cheat.crystalAura) {
          this._attackId(e.id)
          this.crystal = null
          return null
        }
        c.phase = 'break'
        c.entity = e
        c.ticks = 0
        c.react = this.rng.int(5, 9)
      } else if (c.ticks > 30) {
        this.crystal = null
      }
      return null
    }
    if (c && c.phase === 'break') {
      c.ticks++
      const e = this.bot.entities[c.entity.id]
      if (!e) {
        this.crystal = null
        return null
      }
      const centre = e.position.offset(0, 1.0, 0)
      const err = this._aim(state, centre, 0.5)
      const yaw = cb.mouse.yaw
      const pitch = cb.mouse.pitch
      if (c.ticks >= c.react && err < 20 && this._rayEntity(state, yaw, pitch, e)) {
        this._attackId(e.id)
        this.crystal = null
      } else if (c.ticks > 40) {
        this.crystal = null
      }
      return { yaw, pitch }
    }
    if (--this.cooldown > 0) return null
    this.cooldown = this.rng.int(12, 30)
    const spot = this._crystalSpot(state, opp)
    if (spot) {
      this.crystal = { phase: 'place', block: spot, point: spot.offset(0.5 + this.rng.uniform(-0.25, 0.25), 1.0, 0.5 + this.rng.uniform(-0.25, 0.25)), ticks: 0 }
    }
    return null
  }

  /**
   * Crystal aura without ID prediction, in two styles of Meteor's CrystalAura (concepts from its
   * source, no code): `crystalExact` rotates exactly at the point it targets (the face centre of the
   * obsidian it places on, the crystal's feet when it breaks) and sends that face centre as the
   * cursor; `crystalNoRot` does not rotate at all (rotate=false) and places with a random cursor.
   * Both break any crystal near the opponent on the first tick it is in the world. The rotation of
   * the exact style goes out in this tick's movement packet only (silent: the camera stays).
   * Returns { override, yaw, pitch } for a silent rotation, or null.
   */
  _crystalAuraTick (state, opp) {
    if (!opp) return null
    const exact = !!this.cheat.crystalExact
    const eye = this._eye(state)
    this._select(0)
    let best = null
    let bestD = Infinity
    for (const id of Object.keys(this.bot.entities)) {
      const e = this.bot.entities[id]
      if (e.name !== 'end_crystal') continue
      const box = { minX: e.position.x - 1, minY: e.position.y, minZ: e.position.z - 1, maxX: e.position.x + 1, maxY: e.position.y + 2, maxZ: e.position.z + 1 }
      const d = geo.distanceToBox(eye.x, eye.y, eye.z, box)
      if (d > 2.9 || e.position.distanceTo(opp.position) > 4.5) continue
      if (this.auraHit && this.auraHit[e.id] && this.auraHit[e.id] > 2) continue
      if (d < bestD) {
        bestD = d
        best = e
      }
    }
    if (best) {
      this.auraHit = this.auraHit || {}
      this.auraHit[best.id] = (this.auraHit[best.id] || 0) + 1
      this._attackId(best.id)
      this.stats.crystals++
      this.stats.cheatTicks++
      if (!exact) return null
      const p = best.position
      return { override: true, yaw: geo.yawTo(p.x - eye.x, p.z - eye.z), pitch: geo.pitchTo(p.x - eye.x, p.y - eye.y, p.z - eye.z) }
    }
    if (--this.cooldown > 0) return null
    this.cooldown = this.rng.int(3, 5)
    const spot = this._crystalSpot(state, opp)
    if (!spot) return null
    const top = new Vec3(spot.x + 0.5, spot.y + 1, spot.z + 0.5)
    if (top.distanceTo(eye) > 3.3) return null
    const cx = exact ? 0.5 : this.rng.uniform(0.15, 0.85)
    const cz = exact ? 0.5 : this.rng.uniform(0.15, 0.85)
    this.cb._write('block_place', {
      hand: 0,
      location: { x: spot.x, y: spot.y, z: spot.z },
      direction: 1,
      cursorX: Math.fround(cx),
      cursorY: 1.0,
      cursorZ: Math.fround(cz),
      insideBlock: false,
      sequence: ++this.seq
    })
    this._swing()
    this.stats.cheatTicks++
    if (!exact) return null
    return { override: true, yaw: geo.yawTo(top.x - eye.x, top.z - eye.z), pitch: geo.pitchTo(top.x - eye.x, top.y - eye.y, top.z - eye.z) }
  }

  _attackId (id) {
    this.cb._write('use_entity', { target: id, mouse: 1, sneaking: false })
    this._swing()
    this.cb.ticksSinceReset = 0
  }

  _crystalAt (block) {
    for (const id of Object.keys(this.bot.entities)) {
      const e = this.bot.entities[id]
      if (e.name === 'end_crystal' && Math.abs(e.position.x - (block.x + 0.5)) < 0.1 &&
          Math.abs(e.position.z - (block.z + 0.5)) < 0.1 && Math.abs(e.position.y - (block.y + 1)) < 0.1) return e
    }
    return null
  }

  _rayEntity (state, yaw, pitch, e) {
    const eye = this._eye(state)
    const l = geo.lookVector(yaw, pitch)
    const box = { minX: e.position.x - 1, minY: e.position.y, minZ: e.position.z - 1, maxX: e.position.x + 1, maxY: e.position.y + 2, maxZ: e.position.z + 1 }
    const d = geo.rayBox(eye.x, eye.y, eye.z, l.x, l.y, l.z, box)
    if (d < 0 || d > 3.0) return false
    const block = this.bot.world.raycast(eye, new Vec3(l.x, l.y, l.z), d)
    return !(block && block.intersect && block.intersect.distanceTo(eye) < d)
  }

  /** An obsidian floor block next to the opponent, in reach, with room for a crystal. */
  _crystalSpot (state, opp) {
    if (!opp) return null
    const eye = this._eye(state)
    for (let i = 0; i < 12; i++) {
      const x = Math.floor(opp.position.x + this.rng.uniform(-1.8, 1.8))
      const z = Math.floor(opp.position.z + this.rng.uniform(-1.8, 1.8))
      const floorY = Math.floor(state.pos.y) - 1
      const b = this.bot.blockAt(new Vec3(x, floorY, z))
      const a1 = this.bot.blockAt(new Vec3(x, floorY + 1, z))
      const a2 = this.bot.blockAt(new Vec3(x, floorY + 2, z))
      if (!b || b.name !== 'obsidian' || !a1 || a1.name !== 'air' || !a2 || a2.name !== 'air') continue
      if (this._playerNear(x + 0.5, z + 0.5, 0.95)) continue
      if (this._crystalAt(new Vec3(x, floorY, z))) continue
      const top = new Vec3(x + 0.5, floorY + 1, z + 0.5)
      if (top.distanceTo(eye) > 4.0 || top.distanceTo(eye) < 1.5) continue
      return new Vec3(x, floorY, z)
    }
    return null
  }
}

module.exports = { Tasks, destroyProgress }
