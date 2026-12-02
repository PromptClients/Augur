'use strict'

const { Physics: VanillaPhysics } = require('./vanilla-physics')
const mineflayer = require('mineflayer')
const { once } = require('events')
const geo = require('./geometry')
const { Vec3 } = require('vec3')
const { MouseRotation } = require('./mouse')
const { TargetView } = require('./target-view')
const { HumanAim, BezierAimAssist } = require('./aim')
const { HumanClicker, RandomizedClicker, LogNormalClicker } = require('./clicker')
const { Tasks } = require('./tasks')
const { Mace } = require('./mace')

const EYE = 1.62
/** Fist attack speed 4.0 -> strength delay 5 ticks; a hit is "charged" when (ticks + 0.5) / 5 > 0.9. */
const ATTACK_DELAY_TICKS = 5

function withTimeout (promise, ms, what) {
  let timer
  return Promise.race([
    promise.finally(() => clearTimeout(timer)),
    new Promise((resolve, reject) => {
      timer = setTimeout(() => reject(new Error(`timeout waiting for ${what}`)), ms)
    })
  ])
}

/**
 * One PvP bot. Mineflayer supplies the protocol, world and prismarine physics; this class
 * replaces the parts that shape the packet signature:
 *
 * - tick order: the bot acts *before* its physics step (wrapping prismarine's simulatePlayer), in
 *   vanilla order: aim -> clicks/attacks -> sprint/sneak/keys -> movement -> movement packet;
 * - rotations: exact float yaw/pitch from the vanilla mouse pipeline (or a spoof) are written into
 *   every rotation-carrying movement packet, and used for this tick's movement;
 * - clicks: once per tick before the tick's movement packet; a charged sprint-hit on a player slows
 *   the attacker to 0.6x like vanilla's client-side Player.attack;
 * - reach: hits are decided by ray-casting from the last *sent* eye position against the vanilla
 *   interpolated view of the target, with the profile's reach;
 * - knockback: the profile can scale the velocity the server sends before physics applies it.
 *
 * Cheat profiles additionally tamper with movement, packets or clicks (see profiles.js). The
 * harness only connects these bots to the local test server (see run-scenario.js).
 */
/** Key combinations (forward, left) in sector order around the yaw. */
const MOVE_SECTORS = [[1, 0], [1, -1], [0, -1], [-1, -1], [-1, 0], [-1, 1], [0, 1], [1, 1]]

class CombatBot {
  constructor ({ name, host, port, profile, rng, opponentName, log }) {
    this.name = name
    this.host = host
    this.port = port
    this.profile = profile
    this.rng = rng
    this.opponentName = opponentName
    this.log = log || (() => {})
    this.bot = null
    this.mouse = null
    this.view = new TargetView()
    this.active = false
    this.tickCount = 0
    this.lastSentPos = null
    this.teleportPending = false
    this.pendingSilent = false
    this.sendYaw = 0
    this.sendPitch = 0
    this.ended = false
    this.trace = process.env.AUGUR_BOT_TRACE === '1' ? [] : null
    this.cheat = profile.cheat || {}
    this.ticksSinceReset = 100
    this.sprinting = false
    this.hover = 0
    this.postQueue = []
    this.oppHistory = []
    this.kbPending = false
    this.inv = null              // inventory session: { ticks, refill }
    this.popPending = false
    this.popWaitTicks = 0
    this.tasks = null            // world tasks (build, loot, shield, crystal), created on spawn
    this.home = null             // arena spawn point (set by the scenario)
    this.arenaInfo = null        // arena extras (chest position, ...)
    this.wtapTicks = 0
    this.usingItem = false
    // technique switches (see profiles.js / docs/research/open-source-clients.md)
    this.balance = 0             // tick-base: banked ticks
    this.tbCounter = 0
    this.velDigPending = false   // velocity "dig" bypass: duplicates + STOP next tick
    this.digSeq = 5000
    this.airTopY = null          // highest point of the current fall (status-packet NoFall)
    this.statusLandPending = false
    this.forceJump = false
    this.critTicks = 0
    this.critPrevY = null

    const hp = profile.humanAim || {}
    this.humanAim = new HumanAim(rng, hp)
    this.humanWeight = profile.aim === 'assist' ? 0.6 : 1.0
    this.assist = profile.aim === 'assist' ? new BezierAimAssist(rng, profile.assist) : null
    this.clicker = profile.clicker === 'random'
      ? new RandomizedClicker(rng, { minCps: profile.cps[0], maxCps: profile.cps[1] })
      : profile.clicker === 'lognormal'
        ? new LogNormalClicker(rng, { minCps: profile.cps[0], maxCps: profile.cps[1] })
        : new HumanClicker(rng, profile.clickerOptions)
    this.aimHeight = rng.uniform(1.05, 1.5)
    this.aimOffsetX = rng.gaussian(0, 0.08)
    this.aimOffsetZ = rng.gaussian(0, 0.08)
    this.assistAimY = rng.uniform(-0.1, 0.3)

    this.spacing = rng.uniform(profile.spacing[0], profile.spacing[1])
    this.spacingTimer = 0
    this.strafe = 0
    this.strafeTimer = 0
    this.moveHistory = []
    this.moveDelay = rng.int(3, 5)

    this.stats = {
      clicks: 0,
      attacks: 0,
      hitsOver3: 0,
      maxHitDistance: 0,
      hitDistances: [],
      spoofs: 0,
      velocityPackets: 0,
      teleports: 0,
      sprintHits: 0,
      cheatTicks: 0,
      extraTicks: 0,
      kicked: null
    }
  }

  async connect (timeoutMs = 45000) {
    const bot = mineflayer.createBot({
      host: this.host,
      port: this.port,
      username: this.name,
      version: '1.21.1',
      auth: 'offline',
      viewDistance: 'tiny',
      checkTimeoutInterval: 120000,
      hideErrors: true
    })
    this.bot = bot
    this._hookWrites()
    bot.on('kicked', (reason) => {
      this.stats.kicked = typeof reason === 'string' ? reason : JSON.stringify(reason)
      this.log(`${this.name} kicked: ${this.stats.kicked}`)
    })
    bot.on('error', (e) => this.log(`${this.name} error: ${e.message}`))
    bot.on('end', () => {
      this.ended = true
    })
    bot.on('death', () => {
      // A vanilla client gets a fresh LocalPlayer on respawn (sprint/sneak off, nothing to send);
      // mineflayer keeps its control states, so reset them without sending packets.
      if (this.controlRef) {
        for (const k of Object.keys(this.controlRef)) this.controlRef[k] = false
      }
      this.sprinting = false
      this.stats.deaths = (this.stats.deaths || 0) + 1
    })
    await withTimeout(once(bot, 'spawn'), timeoutMs, `${this.name} spawn`)
    bot.physics.yawSpeed = 1e9
    bot.physics.pitchSpeed = 1e9
    this.mouse = new MouseRotation({
      yaw: geo.fromMineflayerYaw(bot.entity.yaw),
      pitch: geo.fromMineflayerPitch(bot.entity.pitch),
      sensitivity: this.rng.uniform(0.25, 0.75)
    })
    this.sendYaw = this.mouse.yaw
    this.sendPitch = this.mouse.pitch
    this._installVelocityModifier()
    this._installTickDriver()
    this.Item = require('prismarine-item')(bot.registry)
    if (this.profile.task) this.tasks = new Tasks(this)
    if (this.profile.items === 'mace') this.mace = new Mace(this)
    bot._client.on('entity_status', (packet) => {
      if (bot.entity && packet.entityId === bot.entity.id && packet.entityStatus === 35) {
        this.stats.totemPops = (this.stats.totemPops || 0) + 1
        this.popPending = true
      }
    })
    // Vanilla applies a slot update for window -2 straight to the player's inventory (vanilla
    // Inventory index: 0-8 hotbar, 9-35 main, 36-39 armour, 40 offhand); Mineflayer ignores it.
    if (process.env.AUGUR_BOT_DEBUG === '1') {
      bot._client.on('set_slot', (p) => {
        if (p.slot === 45 || p.slot === 40) this.log(`${this.name} set_slot w=${p.windowId} s=${p.slot} item=${JSON.stringify(p.item).slice(0, 60)} model45=${bot.inventory.slots[45] && bot.inventory.slots[45].name}`)
      })
      bot._client.on('window_items', (p) => this.log(`${this.name} window_items w=${p.windowId} n=${p.items.length}`))
      bot._client.on('entity_status', (p) => {
        if (bot.entity && p.entityId === bot.entity.id && p.entityStatus === 35) this.log(`${this.name} pop model45=${bot.inventory.slots[45] && bot.inventory.slots[45].name}`)
      })
    }
    bot._client.on('set_slot', (packet) => {
      // minecraft-data types the 1.21.1 container id as u8; vanilla reads a signed byte (-2).
      if (packet.windowId !== -2 && packet.windowId !== 254) return
      const s = packet.slot
      const slot = s <= 8 ? s + 36 : s === 40 ? 45 : (s >= 36 && s <= 39 ? 44 - s : s)
      bot.inventory.updateSlot(slot, this.Item.fromNotch(packet.item))
    })
    // Vanilla removes an explosion's blocks only for the destroying types: wind charges and Wind
    // Burst (TRIGGER_BLOCK = 3) and KEEP (0) leave them (AbstractBlock.onExploded); Mineflayer
    // cleared them all, so bots fell through ground that still existed on the server.
    bot._client.prependListener('explosion', (packet) => {
      const type = packet.block_interaction_type
      if ((type === 0 || type === 3) && packet.affectedBlockOffsets) packet.affectedBlockOffsets = []
    })
    bot.on('physicsTick', () => this._afterPhysics())
    // 0.14.0: firework rockets attached to this bot (Mineflayer detects them from the rocket's
    // metadata); they boost a glide until the server removes them.
    this.rockets = new Set()
    this.prevRockets = 0
    this.prevLook = null
    bot.on('usedFirework', (id) => this.rockets.add(id))
    bot.on('entityGone', (e) => { if (e) this.rockets.delete(e.id) })
  }

  /** Runs the bot's per-tick logic before prismarine's physics step, like a vanilla client tick. */
  _installTickDriver () {
    const physics = this.bot.physics
    // Vanilla 1.21.1 fluid physics (prismarine's water is pre-1.13): see vanilla-physics.js.
    const forked = VanillaPhysics(this.bot.registry, this.bot.world)
    const simulate = forked.simulatePlayer.bind(forked)
    physics.simulatePlayer = (state, world) => {
      this.controlRef = state.control
      if (this.active && this.cheat.tickBase && this._tickBaseSkip(state)) {
        // Tick base charging: this client tick never happens (a slowed game timer). Nothing moves
        // and nothing is sent; pings are still answered on time.
        this.stats.cheatTicks++
        return state
      }
      // Vanilla Entity.push: once from our own aiStep (the target as rendered last tick) ...
      const pushA = this.active ? this._pushVector(state.pos) : null
      try {
        this._preTick(state)
      } catch (e) {
        this.log(`${this.name} tick error: ${e.stack}`)
      }
      if (this.active) {
        // ... and once from the other player's aiStep (after this tick's interpolation step).
        const pushB = this._pushVector(state.pos)
        for (const p of [pushA, pushB]) {
          if (p) {
            state.vel.x += p.x
            state.vel.z += p.z
          }
        }
        if (this.cheat.collideSpeed) this._collideBoost(state)
        if (this.cheat.elytraSpam && !state.onGround) {
          // START_FALL_FLYING before the movement packet (and again after it), without an elytra.
          this._write('entity_action', { entityId: this.bot.entity.id, actionId: 8, jumpBoost: 0 })
          this.stats.cheatTicks++
        }
      }
      const before = state.pos.clone()
      if (this.active && (this.cheat.noWeb || this.cheat.noWebDig || this.cheat.noWebBreak) && state.isInWeb) {
        // NoWeb: ignore the cobweb multiplier the last tick left behind.
        state.isInWeb = false
        this.stats.cheatTicks++
        if (this.cheat.noWebDig) this._webDigSpam(state)
      }
      if (this.active && (this.cheat.noWebBreak || this.profile.webBreak)) this._webBreak(state)
      // Vanilla scales movement impulses by 0.2 while an item is in use (prismarine does not);
      // reuse prismarine's sneak multiplier for that one step (arenas without edges).
      const slow = this.usingItem && !state.control.sneak
      const sneakSpeed = forked.sneakSpeed
      if (slow) {
        forked.sneakSpeed = 0.2
        state.control.sneak = true
      }
      // Rockets that existed at the end of last tick boost with last tick's look (vanilla order);
      // FireworkBox (a public bypass report) cancels the boost and picks its own velocity.
      state.rocketBoosts = this.active && this.cheat.fireworkBox ? 0 : this.prevRockets
      state.rocketLook = this.prevLook
      let result
      try {
        result = simulate(state, world)
      } finally {
        if (slow) {
          forked.sneakSpeed = sneakSpeed
          state.control.sneak = false
        }
      }
      this.prevRockets = state.elytraFlying ? this.rockets.size : 0
      this.prevLook = geo.lookVector(this.sendYaw, this.sendPitch)
      try {
        this._tamperMovement(state, world, before, simulate)
        if (this.active) this._afterSimulate(state, before)
      } catch (e) {
        this.log(`${this.name} tamper error: ${e.stack}`)
      }
      return result
    }
  }

  /** Push on us from the opponent as this client renders it (vanilla Entity.push), or null. */
  _pushVector (pos) {
    const v = this.view
    if (!v.initialised) return null
    let dx = v.x - pos.x
    let dz = v.z - pos.z
    if (Math.abs(dx) >= 0.6 || Math.abs(dz) >= 0.6 || v.y >= pos.y + 1.8 || v.y + 1.8 <= pos.y) return null
    let m = Math.max(Math.abs(dx), Math.abs(dz))
    if (m < Math.fround(0.01)) return null
    m = Math.sqrt(m)
    dx /= m
    dz /= m
    const g = Math.min(1, 1 / m)
    return { x: -dx * g * 0.05000000074505806, z: -dz * g * 0.05000000074505806 }
  }

  /** "Collide" speed: 0.08 b/t per entity within a 0.5-inflated box, along the look direction. */
  _collideBoost (state) {
    const c = state.control
    if (!(c.forward || c.back || c.left || c.right)) return
    const v = this.view
    if (!v.initialised) return
    const reach = 0.3 + 0.5 + 0.3
    if (Math.abs(v.x - state.pos.x) < reach && Math.abs(v.z - state.pos.z) < reach && Math.abs(v.y - state.pos.y) < 1.8 + 1.0) {
      const l = geo.lookVector(this.sendYaw, 0)
      state.vel.x += l.x * 0.08
      state.vel.z += l.z * 0.08
      this.stats.cheatTicks++
    }
  }

  /** NoWeb "dig" mode: START + ABORT + STOP on the cobweb every tick it touches one. */
  _webDigSpam (state) {
    for (const dy of [0, 1]) {
      const pos = new Vec3(Math.floor(state.pos.x), Math.floor(state.pos.y) + dy, Math.floor(state.pos.z))
      const b = this.bot.blockAt(pos)
      if (b && b.name === 'cobweb') {
        const loc = { x: pos.x, y: pos.y, z: pos.z }
        this._write('block_dig', { status: 0, location: loc, face: 0, sequence: ++this.digSeq })
        this._write('block_dig', { status: 1, location: loc, face: 0, sequence: 0 })
        this._write('block_dig', { status: 2, location: loc, face: 0, sequence: ++this.digSeq })
        return
      }
    }
  }

  /**
   * Breaks the cobweb it touches with a correctly timed dig: START, a swing every tick, STOP once
   * a sword's progress (15 / hardness 4 / 30 per tick) reaches 1. The legit variant stays slowed
   * by the web until the STOP; the NoWeb "break" cheat (a public bypass report) ignores the web from
   * the START on, as if the web were already gone.
   */
  _webBreak (state) {
    if (this.webDig) {
      this.webDig.ticks++
      // Vanilla's progress per tick: a sword on cobweb 15 / hardness 4 / 30, a fifth of it off
      // the ground (PlayerEntity.getBlockBreakingSpeed).
      this.webDig.progress += state.onGround ? 0.125 : 0.025
      this._write('arm_animation', { hand: 0 })
      if (this.webDig.progress >= 1.0 - 1e-9) {
        const loc = this.webDig.loc
        this._write('block_dig', { status: 2, location: loc, face: 1, sequence: ++this.digSeq })
        // Vanilla's client removes the block it finished breaking at once (and the server's
        // update confirms it); without this the bot stayed slowed by a web it had broken.
        try {
          this.bot.world.setBlockStateId(new Vec3(loc.x, loc.y, loc.z), 0)
        } catch (e) {
          this.log(`${this.name} web prediction: ${e.message}`)
        }
        this.webDig = null
        this.stats.cheatTicks += this.cheat.noWebBreak ? 1 : 0
      }
      return
    }
    for (const dy of [0, 1]) {
      const pos = new Vec3(Math.floor(state.pos.x), Math.floor(state.pos.y) + dy, Math.floor(state.pos.z))
      const b = this.bot.blockAt(pos)
      if (b && b.name === 'cobweb') {
        const loc = { x: pos.x, y: pos.y, z: pos.z }
        this._write('block_dig', { status: 0, location: loc, face: 1, sequence: ++this.digSeq })
        this._write('arm_animation', { hand: 0 })
        this.webDig = { loc, ticks: 0, progress: state.onGround ? 0.125 : 0.025 }
        return
      }
    }
  }

  _oppDistance (pos) {
    const v = this.view
    if (!v.initialised) return Infinity
    return Math.hypot(v.x - pos.x, v.z - pos.z)
  }

  /** Tick base: skip every 10th tick (0.9x) while the opponent is near but out of reach. */
  _tickBaseSkip (state) {
    const d = this._oppDistance(state.pos)
    const max = this.cheat.tickBase.max || 3
    if (d > 3.4 && d < 8 && this.balance < max && ++this.tbCounter % 10 === 0) {
      this.balance++
      return true
    }
    return false
  }

  /** Landing / air effects that act on the physics result. */
  _afterSimulate (state, before) {
    const c = this.cheat
    if (c.elytraSpam && !state.onGround) {
      // Glide-like slow descent the client claims elytra physics for.
      if (state.pos.y - before.y < -0.15) {
        state.pos.y = before.y - 0.15
        state.vel.y = -0.15
      }
      this._write('entity_action', { entityId: this.bot.entity.id, actionId: 8, jumpBoost: 0 })
    }
    if (!state.onGround) {
      this.airTopY = this.airTopY === null ? Math.max(before.y, state.pos.y) : Math.max(this.airTopY, state.pos.y)
    } else {
      if (c.noFallStatus && this.airTopY !== null && this.airTopY - state.pos.y >= 2.5) {
        // NoFall (status packet): the landing tick's movement packet becomes a ground-status
        // packet without a position, then jump off the landing spot next tick.
        this.statusLandPending = true
        this.forceJump = true
        this.stats.cheatTicks++
      }
      this.airTopY = null
    }
  }

  /**
   * Fake lag (0.11.0 harness fixture, after a public client's documented "Dynamic" mode): while a
   * player is 2-5 blocks away, everything this bot sends is queued for 300-600 ms and then sent at
   * once; attacks, block actions and teleport confirms flush the queue first; 250 ms of recoil
   * between holds. Returns true when the packet was queued.
   */
  _fakeLagWrite (name, params, write) {
    const fl = this.cheat.fakeLag
    const now = Date.now()
    if (!this.flQueue) {
      this.flQueue = []
      this.flStart = 0
      this.flDelay = 0
      this.flLastFlush = 0
    }
    const flush = () => {
      const q = this.flQueue
      this.flQueue = []
      this.flLastFlush = now
      for (const [n, p] of q) write(n, p)
    }
    if (name === 'use_entity' || name === 'block_place' || name === 'block_dig' || name === 'teleport_confirm') {
      if (this.flQueue.length) flush()
      return false
    }
    if (this.flQueue.length && now - this.flStart >= this.flDelay) {
      flush()
      return false
    }
    if (!this.flQueue.length && now - this.flLastFlush < fl.recoil) return false
    if (!this._playerInRange(fl.min, fl.max)) {
      if (this.flQueue.length) flush()
      return false
    }
    if (!this.flQueue.length) {
      this.flStart = now
      this.flDelay = fl.delayMin + Math.random() * (fl.delayMax - fl.delayMin)
      this.stats.cheatTicks++
    }
    this.flQueue.push([name, params])
    return true
  }

  /** Some other player (real or not) whose box is between min and max blocks from this bot's eyes. */
  _playerInRange (min, max) {
    const me = this.bot.entity
    if (!me) return false
    const ex = me.position.x
    const ey = me.position.y + 1.62
    const ez = me.position.z
    for (const e of Object.values(this.bot.entities)) {
      if (!e || e === me || e.type !== 'player' || !e.position) continue
      // Distance from the eye to the nearest point of the other player's box.
      const cx = Math.max(e.position.x - 0.3, Math.min(ex, e.position.x + 0.3))
      const cy = Math.max(e.position.y, Math.min(ey, e.position.y + 1.8))
      const cz = Math.max(e.position.z - 0.3, Math.min(ez, e.position.z + 0.3))
      const d = Math.hypot(ex - cx, ey - cy, ez - cz)
      if (d >= min && d <= max) return true
    }
    return false
  }

  _hookWrites () {
    const client = this.bot._client
    const write = client.write.bind(client)
    client.write = (name, params) => {
      if (process.env.AUGUR_BOT_DEBUG === '1' && (name === 'window_click' || name === 'close_window' || name === 'held_item_slot')) {
        this.log(`${this.name} OUT ${name} ${JSON.stringify(params).slice(0, 120)}`)
      }
      if (name === 'pong' && this.cheat.pingSpoof && this.active) {
        // Ping spoof / disabler: hold transaction answers back while keepalives flow normally.
        this.stats.cheatTicks++
        setTimeout(() => write(name, params), this.cheat.pingSpoof)
        return
      }
      if (name === 'teleport_confirm') {
        this.teleportPending = true
        this.stats.teleports++
        if (this.cheat.tpSkip && this.active) {
          // Teleport-confirm cancel (a public bypass report): keep moving without confirming, so the
          // server ignores the movement and others see the player frozen; confirm 3 s later.
          this.stats.cheatTicks++
          setTimeout(() => write(name, params), 3000)
          return
        }
      } else if (name === 'position_look' || name === 'look') {
        if (this.teleportPending) {
          // Answer to a server teleport: adopt the server's rotation as the new camera rotation.
          this.teleportPending = false
          if (this.mouse) {
            this.mouse.set(params.yaw, params.pitch)
            this.sendYaw = this.mouse.yaw
            this.sendPitch = this.mouse.pitch
          }
        } else if (this.mouse) {
          params = Object.assign({}, params, { yaw: this.sendYaw, pitch: this.sendPitch })
        }
      }
      if ((name === 'position' || name === 'position_look' || name === 'flying') && this.active &&
          this.cheat.noFall && this.bot.entity && !this.bot.entity.onGround && this.bot.entity.velocity.y < 0) {
        // NoFall: claim to be on the ground while falling.
        params = Object.assign({}, params, { onGround: true, flags: { onGround: true } })
        this.stats.cheatTicks++
      }
      if (this.active && this.cheat.critRewound && (name === 'position' || name === 'position_look' || name === 'look' || name === 'flying') && this.bot.entity) {
        // Packet criticals ("rewound" style): after two ground ticks, report tiny hops of
        // +0.003 then about +0.001 with onGround=false while actually standing.
        const hasPos = name === 'position' || name === 'position_look'
        const y = hasPos ? params.y : this.critPrevY
        this.critTicks = this.bot.entity.onGround && this.critPrevY !== null && y <= this.critPrevY ? this.critTicks + 1 : 0
        if (hasPos) this.critPrevY = params.y
        if (this.critTicks >= 2) {
          params = Object.assign({}, params, { onGround: false, flags: { onGround: false } })
          if (hasPos) params.y += this.critTicks === 2 ? 0.003 : Math.max(0, 0.001 - 1e-10 * this.critTicks)
          this.stats.cheatTicks++
        }
      }
      if (this.statusLandPending && (name === 'position' || name === 'position_look')) {
        this.statusLandPending = false
        return write('flying', { onGround: true, flags: { onGround: true } })
      }
      if (name === 'position' || name === 'position_look') {
        this.lastSentPos = { x: params.x, y: params.y, z: params.z }
      }
      // Fake lag holds the packets exactly as they would have been sent.
      if (this.cheat.fakeLag && this.active && this._fakeLagWrite(name, params, write)) {
        return
      }
      return write(name, params)
    }
    // Direct writes (sprint and sneak actions...) queue behind held packets too, in order.
    this._write = (name, params) => {
      if (this.cheat.fakeLag && this.active && this._fakeLagWrite(name, params, write)) return
      return write(name, params)
    }
  }

  _installVelocityModifier () {
    const { horizontal, vertical } = this.profile.velocity
    this.bot._client.prependListener('entity_velocity', (packet) => {
      if (!this.bot.entity || packet.entityId !== this.bot.entity.id) return
      this.stats.velocityPackets++
      this.kbPending = true
      if (this.cheat.velocityDig && this.active) {
        // Velocity "duplicate exempt" bypass: drop the knockback (keep the current motion), then
        // next tick resend the position 4x and a STOP_DESTROY_BLOCK at the feet.
        const v = this.bot.entity.velocity
        packet.velocity = { x: v.x * 8000, y: v.y * 8000, z: v.z * 8000 }
        this.velDigPending = true
        this.stats.cheatTicks++
        return
      }
      const inWater = this.bot.entity.isInWater
      if ((horizontal !== 1 || vertical !== 1) && (!this.profile.velocityInWaterOnly || inWater)) {
        if (this.profile.velocityInWaterOnly) this.stats.cheatTicks++
        packet.velocity = {
          x: packet.velocity.x * horizontal,
          y: packet.velocity.y * vertical,
          z: packet.velocity.z * horizontal
        }
      }
    })
  }

  setActive (active) {
    this.active = active
    // Controls are released inside the next tick: vanilla never sends sprint/sneak changes
    // outside a client tick.
    if (!active) this.pendingClear = true
  }

  _applyRotation (state, yaw, pitch) {
    this.sendYaw = yaw
    this.sendPitch = pitch
    const my = geo.toMineflayerYaw(yaw)
    const mp = geo.toMineflayerPitch(pitch)
    this.bot.entity.yaw = my
    this.bot.entity.pitch = mp
    if (state) {
      state.yaw = my
      state.pitch = mp
    }
  }

  /** Vanilla order inside one client tick: aim, clicks, keys; physics runs right after this. */
  _preTick (state) {
    const bot = this.bot
    if (!this.mouse || !bot.entity) return
    this.tickCount++
    this.ticksSinceReset++
    const now = this.tickCount * 50
    const opp = bot.players[this.opponentName] && bot.players[this.opponentName].entity
    if (this.pendingClear) {
      this.pendingClear = false
      bot.clearControlStates()
      this.sprinting = false
    }
    if (!this.active || !opp) {
      this.view.reset()
      this._applyRotation(state, this.mouse.yaw, this.mouse.pitch)
      return
    }
    if (this.velDigPending) {
      this.velDigPending = false
      const p = this.lastSentPos || state.pos
      for (let i = 0; i < 4; i++) {
        this._write('position_look', {
          x: p.x, y: p.y, z: p.z, yaw: this.sendYaw, pitch: this.sendPitch,
          onGround: state.onGround, flags: { onGround: state.onGround }
        })
      }
      this._write('block_dig', {
        status: 2,
        location: { x: Math.floor(p.x), y: Math.floor(p.y), z: Math.floor(p.z) },
        face: 0,
        sequence: ++this.digSeq
      })
    }
    if (this._inventoryTick(state)) {
      // The world keeps ticking behind the screen: entities still interpolate.
      this.view.tick(this._seenTarget(opp))
      return
    }
    if (this.tasks && this.tasks.tick(state, opp)) {
      this.view.tick(this._seenTarget(opp))
      return
    }
    // Vanilla: process packets -> attack (against entities as they were left by the previous
    // tick's interpolation step) -> tick entities (interpolate) -> move -> send movement.
    const seen = this._seenTarget(opp)
    if (!this.view.initialised) this.view.tick(seen)
    const v = this.view
    const pos = state.pos
    const ex = pos.x
    const ey = pos.y + EYE
    const ez = pos.z

    // ---- aim ----
    const ax = v.x + this.aimOffsetX
    const ay = v.y + this.aimHeight
    const az = v.z + this.aimOffsetZ
    const cur = { yaw: this.mouse.yaw, pitch: this.mouse.pitch }
    const centreDist = Math.hypot(v.x - ex, v.y + 0.9 - ey, v.z - ez)
    const offAngle = geo.angleTo(cur.yaw, cur.pitch, ex, ey, ez, v.x, v.y + 0.9, v.z)
    const engaged = centreDist < 4.5 && offAngle < 60

    const human = this.humanAim.update(cur, { x: ex, y: ey, z: ez }, { x: ax, y: ay, z: az })
    let dYaw = human.dYaw * this.humanWeight
    let dPitch = human.dPitch * this.humanWeight
    // Crystal PvP replaces melee: the crystal routine drives the mouse while it aims.
    const crystalAim = this.tasks && this.profile.task === 'crystal' ? this.tasks.crystalTick(state, opp) : null
    if (crystalAim) {
      dYaw = 0
      dPitch = 0
    }
    let assistYaw = 0
    if (this.assist) {
      const ty = v.y + 1.0 + this.assistAimY
      let target = { yaw: geo.yawTo(v.x - ex, v.z - ez), pitch: geo.pitchTo(v.x - ex, ty - ey, v.z - ez) }
      let assistActive = engaged
      if (this.profile.assist.pickAngle) {
        // 0.14.0: like real aim assists, aim at the player in range closest to the crosshair among
        // every player the client knows (no invisibility filter); the opponent is one of them.
        const picked = this._pickAssistTarget(cur, ex, ey, ez, opp)
        assistActive = picked !== null
        if (picked && picked !== opp) {
          const p = picked.position
          target = { yaw: geo.yawTo(p.x - ex, p.z - ez), pitch: geo.pitchTo(p.x - ex, p.y + 1.0 - ey, p.z - ez) }
          this.stats.cheatTicks++
        }
      }
      const a = this.assist.update(cur, target, assistActive)
      dYaw += a.dYaw
      dPitch += a.dPitch
      assistYaw = a.dYaw
    }
    if (this.profile.aim === 'lock' && engaged) {
      // Aim lock: the camera follows the rendered target (as this client draws it) almost exactly,
      // through the mouse pipeline (GCD-fixed), with a little noise.
      const ty = v.y + 1.0 + this.assistAimY
      const lockYaw = geo.yawTo(v.x - ex, v.z - ez)
      const lockPitch = geo.pitchTo(v.x - ex, ty - ey, v.z - ez)
      dYaw = geo.wrapDegrees(lockYaw - cur.yaw) * 0.9 + this.rng.gaussian(0, 0.12)
      dPitch = (lockPitch - cur.pitch) * 0.9 + this.rng.gaussian(0, 0.08)
    }
    const maceAim = this.mace ? this.mace.aim(state, cur) : null
    if (maceAim) {
      dYaw = maceAim.dYaw
      dPitch = maceAim.dPitch
    }
    if (!crystalAim) this.mouse.move(dYaw, dPitch, this.rng.int(3, 7), this.rng)
    let sendYaw = this.mouse.yaw
    let sendPitch = this.mouse.pitch
    if (crystalAim && crystalAim.override) {
      // Crystal aura rotation: only this tick's packet carries it (the camera stays).
      sendYaw = this.mouse.yaw + geo.wrapDegrees(crystalAim.yaw - this.mouse.yaw)
      sendPitch = crystalAim.pitch
    }
    if (this.cheat.moveFix) {
      // Silent kill aura: the server gets rotations at the target (randomised like the clients'
      // rotation noise, kept on the sensitivity grid by a second mouse), the camera stays lazy.
      if (!this.auraMouse) {
        this.auraMouse = new MouseRotation({ yaw: this.mouse.yaw, pitch: this.mouse.pitch, sensitivity: this.mouse.sensitivity })
      }
      const ty = v.y + 1.0 + this.assistAimY
      const auraYaw = geo.yawTo(v.x - ex, v.z - ez) + this.rng.gaussian(0, 2.5)
      const auraPitch = geo.pitchTo(v.x - ex, ty - ey, v.z - ez) + this.rng.gaussian(0, 1.0)
      const am = this.auraMouse
      am.move(geo.wrapDegrees(auraYaw - am.yaw), auraPitch - am.pitch, 1, this.rng)
      sendYaw = am.yaw
      sendPitch = am.pitch
      this.stats.cheatTicks++
    }
    if (this.cheat.nearestAura) {
      // A kill aura with 360-degree targeting: the nearest player in reach, the opponent or a
      // newcomer behind us, gets the rotation this tick and an attack on cooldown.
      const extra = this.bot.nearestEntity((e) => e.type === 'player' && e !== this.bot.entity &&
        e.position.distanceTo(pos) < 3.6)
      if (extra) {
        sendYaw = this.mouse.yaw + geo.wrapDegrees(geo.yawTo(extra.position.x - ex, extra.position.z - ez) - this.mouse.yaw)
        sendPitch = geo.pitchTo(extra.position.x - ex, extra.position.y + 1.0 - ey, extra.position.z - ez)
        if (this.tickCount - (this.nearestAuraHit || 0) >= 10) {
          this.nearestAuraHit = this.tickCount
          this.bot.attack(extra, true)
        }
        this.stats.cheatTicks++
      }
    }

    // ---- clicks (written now, i.e. before this tick's movement packet) ----
    let clicks = this.clicker.tick(now, engaged)
    if (this.profile.passive || (this.tasks && this.profile.task === 'crystal')) clicks = 0
    let shield = null
    if (this.tasks && this.profile.task === 'shield') {
      shield = this.tasks.shieldTick(state, engaged)
      // NoSlow modes keep blocking server-side without the 0.2x slowdown.
      this.usingItem = this.tasks.blocking && !this.cheat.noSlowReuse && !this.cheat.noSlowSwitch && !this.cheat.noSlowLag
      if (!shield.allowClicks) clicks = 0
      if (shield.releaseAround && clicks > 0) {
        // AutoBlock: lower the shield, hit, raise it again, all in this tick.
        this.tasks.releaseForHit()
        this.stats.cheatTicks++
      }
    }
    if (this.cheat.trigger) {
      // TriggerBot: click exactly when the crosshair is on the target, never at air.
      const d = this._rayDistance(sendYaw, sendPitch)
      clicks = d >= 0 && d <= this.profile.reach && this.ticksSinceReset >= 2 ? 1 : 0
    }
    if (this.mace) this.mace.preClicks(state, opp, clicks)
    let silentThisTick = false
    if (this.pendingSilent) {
      // Last tick's movement packet carried the spoofed rotation: attack now; this tick's packet
      // restores the camera rotation (the snap-back).
      this.pendingSilent = false
      this._attackSilent(opp, state)
      for (let i = 0; i < clicks; i++) this._swingOnly()
    } else if (clicks > 0) {
      if (this.profile.aim === 'silent2' && this._silentEligible(pos, cur)) {
        // Spoof inside the attack tick: this tick's packet carries the aimed rotation, the next
        // one restores the camera.
        const s = this._spoofRotation(pos)
        sendYaw = s.yaw
        sendPitch = s.pitch
        this.stats.spoofs++
        this._attackSilentWith(opp, state, sendYaw, sendPitch)
        for (let i = 1; i < clicks; i++) this._swingOnly()
      } else if (this.profile.aim === 'silent' && this._silentEligible(pos, cur)) {
        const s = this._spoofRotation(pos)
        sendYaw = s.yaw
        sendPitch = s.pitch
        this.pendingSilent = true
        silentThisTick = true
        this.stats.spoofs++
        for (let i = 1; i < clicks; i++) this._swingOnly()
      } else {
        for (let i = 0; i < clicks; i++) this._click(opp, sendYaw, sendPitch, state)
      }
    }
    if (this.cheat.multiAura && clicks > 0) this._auraExtraTarget(state)
    if (this.cheat.badPitch && this.tickCount % 100 === 0) {
      sendPitch = 90.5
      this.stats.cheatTicks++
    }
    this._applyRotation(state, sendYaw, sendPitch)
    if (this.tasks) this.tasks.flushUse(sendYaw, sendPitch)
    if (this.mace) this.mace.uses(state, sendYaw, sendPitch, opp)
    if (!silentThisTick) this._move(pos, state)
    if (this.cheat.moveFix) this._correctMovement(sendYaw)
    if (this.trace) {
      this.trace.push({
        t: this.tickCount,
        yaw: sendYaw,
        tYaw: geo.yawTo(v.x - ex, v.z - ez),
        rawYaw: geo.yawTo(opp.position.x - ex, opp.position.z - ez),
        engaged,
        assist: this.assist ? (this.assist.plan !== null) : false,
        ad: assistYaw,
        hd: human.dYaw * this.humanWeight,
        flick: this.humanAim.flick !== null
      })
    }
    this.view.tick(seen)
  }

  /**
   * Inventory sessions. Legit: release every key and hold the camera still (a screen is open), click,
   * then close. Cheats: click without stopping (InventoryMove) or refill the offhand totem on the very
   * tick a pop is processed (AutoTotem).
   * @returns true if the bot spends this tick inside a legit inventory screen
   */
  _inventoryTick (state) {
    const c = this.cheat
    const p = this.profile
    if (c.invSwap) {
      // "Close-swap" inventory move: quick-move a slot and close the inventory in the same tick,
      // every 1.5 s, while walking and fighting normally.
      if (this.tickCount % 30 === 0) {
        this._write('window_click', {
          windowId: 0,
          stateId: this.bot.inventory.stateId ?? 0,
          slot: 35,
          mouseButton: 0,
          mode: 1,
          changedSlots: [],
          cursorItem: this.Item.toNotch(null)
        })
        this._write('close_window', { windowId: 0 })
        this.stats.clicksInv = (this.stats.clicksInv || 0) + 1
        this.stats.cheatTicks++
      }
      return false
    }
    if (c.autoDoubleHand && this.popPending && p.totem) {
      // AutoDoubleHand: the moment the offhand totem pops, hold a hotbar totem in the main hand too;
      // back to the weapon a second later.
      const slot = this._hotbarTotemSlot()
      if (slot >= 0) {
        this.bot.setQuickBarSlot(slot)
        this.doubleHandBack = this.rng.int(15, 25)
        this.stats.cheatTicks++
      }
    }
    if (this.doubleHandBack > 0 && --this.doubleHandBack === 0) this.bot.setQuickBarSlot(0)
    if ((c.autoTotemWatch || c.autoTotemStill) && p.totem) {
      // Offhand watchers (Meteor AutoTotem, LiquidBounce Offhand): refill whenever the client's own
      // inventory shows no totem in the offhand, after a pop only once their delay has passed.
      if (this.popPending) {
        this.popPending = false
        const d = c.autoTotemDelay || [0, 0]
        this.watchDelay = this.rng.int(d[0], d[1])
      }
      if (this.watchDelay > 0) {
        this.watchDelay--
      } else if (!this._offhandTotem() && this._spareTotem() >= 0 && !this.inv) {
        if (c.autoTotemStill) {
          // "Requires no movement / no rotation": pause like a player opening the inventory, refill
          // on the next tick, close a few ticks later.
          this.inv = { ticks: 0, refill: true, closeAt: 4 + this.rng.int(2, 4), refillAt: 2 }
        } else {
          this._refillTotem()
          this.stats.cheatTicks++
        }
      }
    }
    if (this.popPending && p.totem) {
      this.popPending = false
      if (c.autoTotem) {
        this._refillTotem()
      } else {
        this.popWaitTicks = this.rng.int(6, 12)
      }
    }
    if (p.totemSwapEvery && !this.inv && this.tickCount % p.totemSwapEvery === 0 && this.rng.uniform(0, 1) < 0.7) {
      // A busy legit hand: inventory sessions that swap a totem into the offhand at random times.
      this.inv = { ticks: 0, refill: true, closeAt: 4 + this.rng.int(3, 6), refillAt: 4 }
    }
    if (this.popWaitTicks > 0 && --this.popWaitTicks === 0) {
      if (this.inv) {
        // A refill due while another inventory session runs waits for it to end (it used to be
        // dropped, and the bot died at the next lethal hit).
        this.popWaitTicks = 1
      } else {
        this.inv = { ticks: 0, refill: true, closeAt: 4 + this.rng.int(3, 6) }
      }
    }
    if (p.inventory && !this.inv && this.tickCount % p.inventory.every === 0) {
      this.inv = { ticks: 0, refill: false, closeAt: 4 + this.rng.int(3, 6) }
    }
    if (!this.inv) return false
    const inv = this.inv
    inv.ticks++
    if (c.invMove) {
      // Inventory move: click while fighting, close a while later.
      if (inv.ticks === 1) this._clickEmpty()
      if (inv.ticks === 12) {
        this._write('close_window', { windowId: 0 })
        this.inv = null
      }
      this.stats.cheatTicks++
      return false
    }
    // Legit: the opening tick releases keys; then no input and no rotation until closed.
    if (inv.ticks === 1) {
      this.bot.clearControlStates()
      this.sprinting = false
    }
    if (inv.ticks === (inv.refillAt || 4)) {
      if (inv.refill) this._refillTotem()
      else this._clickEmpty()
    }
    if (inv.ticks >= inv.closeAt) {
      this._write('close_window', { windowId: 0 })
      this.inv = null
    }
    this._applyRotation(state, this.sendYaw, this.sendPitch)
    return true
  }

  _clickEmpty () {
    this._write('window_click', {
      windowId: 0,
      stateId: this.bot.inventory.stateId ?? 0,
      slot: 35,
      mouseButton: 0,
      mode: 0,
      changedSlots: [],
      cursorItem: this.Item.toNotch(null)
    })
    this.stats.clicksInv = (this.stats.clicksInv || 0) + 1
  }

  _offhandTotem () {
    const s = this.bot.inventory.slots[45]
    return !!(s && s.name === 'totem_of_undying')
  }

  /** Window slot of a totem outside the offhand, or -1. */
  _spareTotem () {
    const slots = this.bot.inventory.slots
    for (let i = 9; i <= 44; i++) {
      if (slots[i] && slots[i].name === 'totem_of_undying') return i
    }
    return -1
  }

  /** Hotbar index (0-8) of a totem, or -1. */
  _hotbarTotemSlot () {
    const slots = this.bot.inventory.slots
    for (let i = 1; i <= 8; i++) {
      if (slots[36 + i] && slots[36 + i].name === 'totem_of_undying') return i
    }
    return -1
  }

  /** SWAP (mode 2) with button 40: hovered inventory slot <-> offhand, as the F key in a screen does. */
  _refillTotem () {
    const slots = this.bot.inventory.slots
    let from = -1
    for (let i = 9; i <= 44; i++) {
      if (slots[i] && slots[i].name === 'totem_of_undying') {
        from = i
        break
      }
    }
    if (from < 0) return
    const totem = slots[from]
    this._write('window_click', {
      windowId: 0,
      stateId: this.bot.inventory.stateId ?? 0,
      slot: from,
      mouseButton: 40,
      mode: 2,
      changedSlots: [
        { location: from, item: this.Item.toNotch(null) },
        { location: 45, item: this.Item.toNotch(totem) }
      ],
      cursorItem: this.Item.toNotch(null)
    })
    // The client predicts its own click (vanilla applies it locally): the totem and the old offhand
    // item trade places in the model too.
    const old = this.bot.inventory.slots[45]
    this.bot.inventory.updateSlot(45, totem)
    this.bot.inventory.updateSlot(from, old && old.name ? old : null)
    this.stats.refills = (this.stats.refills || 0) + 1
  }

  /** The target as this bot's client renders it: delayed by `cheat.backtrackTicks` for backtrack. */
  _seenTarget (opp) {
    const delay = this.cheat.backtrackTicks || 0
    if (delay <= 0) return opp
    this.oppHistory.push(opp.position.clone())
    if (this.oppHistory.length > delay + 1) this.oppHistory.shift()
    return { position: this.oppHistory[0] }
  }

  /** Movement cheats act on the physics result (speed, hover-fly) or add whole ticks (timer). */
  _tamperMovement (state, world, before, simulate) {
    if (!this.active) return
    const c = this.cheat
    if (c.fireworkBox && state.elytraFlying && this.rockets.size > 0) {
      // FireworkBox (a public bypass report, 2026-11-29): the client cancels the rocket's
      // velocity update and moves anywhere inside a box the targeted anticheat allows around an
      // unboosted glide: 1.68 blocks/tick on both horizontal axes (diagonal speed), or a dead stop.
      const l = geo.lookVector(this.sendYaw, this.sendPitch)
      this.fwPhase = ((this.fwPhase || 0) + 1) % 40
      if (this.fwPhase < 8) {
        state.pos.x = before.x
        state.pos.y = before.y
        state.pos.z = before.z
        state.vel.x = 0
        state.vel.y = 0
        state.vel.z = 0
      } else {
        const sx = l.x >= 0 ? 1 : -1
        const sz = l.z >= 0 ? 1 : -1
        state.vel.x = 1.68 * sx
        state.vel.z = 1.68 * sz
        state.vel.y = Math.max(-1.7, Math.min(1.7, l.y * 1.5))
        state.pos.x = before.x + state.vel.x
        state.pos.y = before.y + state.vel.y
        state.pos.z = before.z + state.vel.z
      }
      this.stats.cheatTicks++
    }
    if (c.elytraFly && state.elytraFlying) {
      // ElytraFly (control mode): no sinking, constant cruise speed along the look direction.
      const l = geo.lookVector(this.sendYaw, 0)
      state.pos.y = before.y
      state.vel.y = 0
      state.pos.x = before.x + l.x * 0.8
      state.pos.z = before.z + l.z * 0.8
      state.vel.x = l.x * 0.8
      state.vel.z = l.z * 0.8
      this.stats.cheatTicks++
    }
    if (c.jesus && this.arenaInfo && this.arenaInfo.waterTop !== undefined) {
      // Jesus (solid water): never sink into a pool, stand on its surface instead.
      const top = this.arenaInfo.waterTop
      const under = this.bot.blockAt(new Vec3(Math.floor(state.pos.x), top - 1, Math.floor(state.pos.z)))
      if (under && under.name === 'water' && state.pos.y < top && before.y >= top - 0.2) {
        state.pos.y = top
        state.vel.y = 0
        state.onGround = true
        this.stats.cheatTicks++
      }
    }
    if (c.toleranceSpeed) {
      // Tolerance riding: a little further along the motion than physics allows, every tick,
      // always below the engine's per-tick threshold.
      const dx = state.pos.x - before.x
      const dz = state.pos.z - before.z
      const h = Math.hypot(dx, dz)
      if (h > 0.05) {
        state.pos.x += dx / h * c.toleranceSpeed
        state.pos.z += dz / h * c.toleranceSpeed
        this.stats.cheatTicks++
      }
    }
    if (c.toleranceGlide && !state.onGround && state.vel.y < 0 && state.pos.y < before.y) {
      // The same upwards while falling: a slow fall that never exceeds the threshold.
      state.pos.y += c.toleranceGlide
      this.stats.cheatTicks++
    }
    if (c.speed && c.speed !== 1 && (!c.speedInWaterOnly || state.isInWater)) {
      state.pos.x = before.x + (state.pos.x - before.x) * c.speed
      state.pos.z = before.z + (state.pos.z - before.z) * c.speed
      this.stats.cheatTicks++
    }
    if (c.fly) {
      // Hover-fly: every few seconds jump, then hold the apex altitude for a second.
      if (this.hover > 0) {
        this.hover--
        state.pos.y = before.y
        state.vel.y = 0
        state.onGround = false
        this.stats.cheatTicks++
      } else if (!state.onGround && state.vel.y < 0 && this.tickCount % 60 < 30 && this.rng.chance(0.5)) {
        this.hover = 20
      }
    }
    if (c.tickBase && this.balance > 0 && this._oppDistance(state.pos) <= 3.4) {
      // Tick base: spend the banked ticks at once to close the gap first.
      const n = this.balance
      this.balance = 0
      for (let i = 0; i < n; i++) {
        const p = state.pos
        this._write('position', { x: p.x, y: p.y, z: p.z, onGround: state.onGround, flags: { onGround: state.onGround } })
        this.lastSentPos = { x: p.x, y: p.y, z: p.z }
        simulate(state, world)
        this.stats.extraTicks++
      }
    }
    if (c.timer && c.timer > 1 && this.tickCount % Math.round(1 / (c.timer - 1)) === 0) {
      // Timer: run an extra full client tick this frame. Its movement is physically consistent,
      // so only the tick rate is wrong.
      // No mouse movement between the two ticks of one frame: a position-only packet.
      const p = state.pos
      this._write('position', {
        x: p.x, y: p.y, z: p.z, onGround: state.onGround, flags: { onGround: state.onGround }
      })
      this.lastSentPos = { x: p.x, y: p.y, z: p.z }
      simulate(state, world)
      this.stats.extraTicks++
    }
  }

  _afterPhysics () {
    // Post-tick attacks (killaura acting on the post-motion event): sent after the movement packet.
    if (this.postQueue.length > 0) {
      const queued = this.postQueue
      this.postQueue = []
      queueMicrotask(() => {
        for (const fn of queued) fn()
      })
    }
  }

  _eyeAtLastSent () {
    const p = this.lastSentPos || this.bot.entity.position
    return { x: p.x, y: p.y + EYE, z: p.z }
  }

  _rayDistance (yaw, pitch) {
    const e = this._eyeAtLastSent()
    const box = geo.playerBox(this.view.x, this.view.y, this.view.z)
    const l = geo.lookVector(yaw, pitch)
    const d = geo.rayBox(e.x, e.y, e.z, l.x, l.y, l.z, box)
    if (d < 0) return d
    // Vanilla picks the block if one is closer than the entity: no hits through walls.
    const block = this.bot.world.raycast(new Vec3(e.x, e.y, e.z), new Vec3(l.x, l.y, l.z), d)
    if (block && block.intersect && Math.hypot(block.intersect.x - e.x, block.intersect.y - e.y, block.intersect.z - e.z) < d) {
      return -1
    }
    // Cobwebs have no collision but a full outline, which vanilla's pick also stops at. Every
    // cell the ray crosses counts (exact voxel traversal: sampling every 0.05 blocks used to step
    // over a web's corner and let the bot hit through it).
    if (this._rayCrossesBlock(e, l, d, 'cobweb')) return -1
    return d
  }

  /** Amanatides-Woo traversal of the cells from e along unit vector l up to distance d. */
  _rayCrossesBlock (e, l, d, name) {
    let x = Math.floor(e.x)
    let y = Math.floor(e.y)
    let z = Math.floor(e.z)
    const sx = Math.sign(l.x)
    const sy = Math.sign(l.y)
    const sz = Math.sign(l.z)
    const next = (p, c, s) => (s > 0 ? c + 1 - p : p - c)
    const tdx = sx !== 0 ? Math.abs(1 / l.x) : Infinity
    const tdy = sy !== 0 ? Math.abs(1 / l.y) : Infinity
    const tdz = sz !== 0 ? Math.abs(1 / l.z) : Infinity
    let tx = sx !== 0 ? next(e.x, x, sx) * tdx : Infinity
    let ty = sy !== 0 ? next(e.y, y, sy) * tdy : Infinity
    let tz = sz !== 0 ? next(e.z, z, sz) * tdz : Infinity
    for (let i = 0; i < 64; i++) {
      const b = this.bot.blockAt(new Vec3(x, y, z))
      if (b && b.name === name) return true
      const t = Math.min(tx, ty, tz)
      if (t > d) return false
      if (t === tx) {
        x += sx
        tx += tdx
      } else if (t === ty) {
        y += sy
        ty += tdy
      } else {
        z += sz
        tz += tdz
      }
    }
    return false
  }

  /** Vanilla Player.attack on a RemotePlayer: a charged sprint-hit slows the attacker to 0.6x. */
  _attackPlayer (opp, state, distance) {
    const charged = (this.ticksSinceReset + 0.5) / ATTACK_DELAY_TICKS > 0.9
    if (this.cheat.sprintReset && this.sprinting) {
      // Packet sprint reset (W-tap / SuperKnockback module): STOP + START right before the hit.
      this._write('entity_action', { entityId: this.bot.entity.id, actionId: 4, jumpBoost: 0 })
      this._write('entity_action', { entityId: this.bot.entity.id, actionId: 3, jumpBoost: 0 })
      this.stats.cheatTicks++
    }
    if (this.profile.wtap && this.sprinting && charged) {
      // Real W-tap: let go of forward for a few ticks after the hit.
      this.wtapTicks = this.rng.int(2, 4)
    }
    if (this.cheat.slotSwap) {
      // KeepSprint disabler (LiquidBounce): switch away and back right before the
      // hit, so an anticheat that resets the attack cooldown per slot packet thinks the hit was
      // not charged. Vanilla compares the held item once per tick, so nothing changed.
      const slot = this.bot.quickBarSlot || 0
      this._write('held_item_slot', { slotId: (slot + 1) % 9 })
      this._write('held_item_slot', { slotId: slot })
      this.stats.cheatTicks++
    }
    const doAttack = () => this.bot.attack(opp, !this.cheat.noSwing)
    if (this.cheat.post) {
      this.postQueue.push(doAttack)
    } else {
      if (this.mace) this.mace.beforeAttack(state)
      doAttack()
      if (this.mace) this.mace.afterAttack(state, opp)
    }
    this.ticksSinceReset = 0
    if (this.sprinting && charged) {
      this.stats.sprintHits++
      if (!this.cheat.keepSprint && state) {
        state.vel.x *= 0.6
        state.vel.z *= 0.6
      }
    }
    this.stats.attacks++
    if (distance > 3.0) this.stats.hitsOver3++
    if (distance > this.stats.maxHitDistance) this.stats.maxHitDistance = distance
    this.stats.hitDistances.push(Math.round(distance * 1000) / 1000)
  }

  _click (opp, yaw, pitch, state) {
    this.stats.clicks++
    const d = this._rayDistance(yaw, pitch)
    if (d >= 0 && d <= this.profile.reach) {
      this._attackPlayer(opp, state, d)
    } else {
      this.ticksSinceReset = 0
      this.bot.swingArm()
    }
  }

  _swingOnly () {
    this.stats.clicks++
    this.ticksSinceReset = 0
    this.bot.swingArm()
  }

  /** Aim-assist target: the player within range closest to the crosshair, inside the assist's FOV. */
  _pickAssistTarget (cur, ex, ey, ez, opp) {
    const range = this.profile.assist.range ?? 4.5
    let best = null
    let bestAngle = (this.profile.assist.fov ?? 70) / 2
    for (const id in this.bot.entities) {
      const e = this.bot.entities[id]
      if (e === this.bot.entity || e.type !== 'player') continue
      const p = e === opp ? this.view : e.position
      if (Math.hypot(p.x - ex, p.y + 0.9 - ey, p.z - ez) > range) continue
      const angle = geo.angleTo(cur.yaw, cur.pitch, ex, ey, ez, p.x, p.y + 0.9, p.z)
      if (angle < bestAngle) {
        bestAngle = angle
        best = e
      }
    }
    return best
  }

  /** Multi-aura: also hit the nearest other entity (the arena's armor stand) in the same tick. */
  _auraExtraTarget (state) {
    const me = state.pos
    const other = this.bot.nearestEntity((e) => e.name === 'armor_stand' &&
      e.position.distanceTo(me) < 3.5)
    if (other) {
      this.bot.attack(other, !this.cheat.noSwing)
      this.stats.cheatTicks++
    }
  }

  _silentEligible (pos, cur) {
    const v = this.view
    const ex = pos.x
    const ey = pos.y + EYE
    const ez = pos.z
    const box = geo.playerBox(v.x, v.y, v.z)
    const close = geo.distanceToBox(ex, ey, ez, box) <= this.profile.silent.reach - 0.1
    const inFov = geo.angleTo(cur.yaw, cur.pitch, ex, ey, ez, v.x, v.y + 0.9, v.z) <= this.profile.silent.fov / 2
    return close && inFov
  }

  /** Exact (non-GCD) rotation at the target's centre from the eye position sent this tick. */
  _spoofRotation (pos) {
    const v = this.view
    const dx = v.x - pos.x
    const dy = v.y + 0.9 - (pos.y + EYE)
    const dz = v.z - pos.z
    const base = this.mouse.yaw
    const yaw = base + geo.wrapDegrees(geo.yawTo(dx, dz) - base)
    return { yaw: Math.fround(yaw), pitch: Math.fround(geo.pitchTo(dx, dy, dz)) }
  }

  _attackSilentWith (opp, state, yaw, pitch) {
    this.stats.clicks++
    const d = this._rayDistance(yaw, pitch)
    if (d >= 0 && d <= this.profile.silent.reach) {
      this._attackPlayer(opp, state, d)
    } else {
      this.ticksSinceReset = 0
      this.bot.swingArm()
    }
  }

  _attackSilent (opp, state) {
    this.stats.clicks++
    const d = this._rayDistance(this.sendYaw, this.sendPitch)
    if (d >= 0 && d <= this.profile.silent.reach) {
      this._attackPlayer(opp, state, d)
    } else {
      this.ticksSinceReset = 0
      this.bot.swingArm()
    }
  }

  _move (pos, state) {
    const bot = this.bot
    const rng = this.rng
    // Movement decisions use a delayed percept too: players react to spacing changes after the
    // same ~150-250 ms visuomotor delay as their aim, not on the tick they happen.
    this.moveHistory.push({ x: this.view.x, z: this.view.z })
    if (this.moveHistory.length > 8) this.moveHistory.shift()
    const v = this.moveHistory[Math.max(0, this.moveHistory.length - 1 - this.moveDelay)]
    const horiz = Math.hypot(v.x - pos.x, v.z - pos.z)
    if (--this.spacingTimer <= 0) {
      this.spacing = rng.uniform(this.profile.spacing[0], this.profile.spacing[1])
      this.spacingTimer = rng.int(20, 60)
    }
    if (--this.strafeTimer <= 0) {
      this.strafe = rng.pick([-1, -1, 0, 1, 1])
      this.strafeTimer = rng.int(8, 30)
    }
    const ctl = this.profile.spacingControl || { forward: 0.25, back: 0.45, sprint: 0.9 }
    let forward = horiz > this.spacing + ctl.forward
    const back = !forward && horiz < this.spacing - ctl.back
    if (this.wtapTicks > 0) {
      this.wtapTicks--
      forward = false
    }
    const sprint = forward && horiz > this.spacing + ctl.sprint && !this.usingItem
    // Vanilla stops sprinting as soon as forward input stops; the sprint packet is sent in the tick.
    bot.setControlState('forward', forward)
    bot.setControlState('back', back)
    // Movement correction decides the sprint key itself (a second toggle in the tick would be a
    // packet of its own).
    this.intendedSprint = sprint
    if (!this.cheat.moveFix) {
      bot.setControlState('sprint', sprint)
      this.sprinting = sprint
    }
    bot.setControlState('left', this.strafe < 0)
    bot.setControlState('right', this.strafe > 0)
    const jumpChance = this.profile.jumpChance ?? 0.02
    let jump = state.onGround && rng.chance(jumpChance)
    // In water, hold jump to swim up and climb out over the pool edge (like a player would).
    if (state.isInWater && this.profile.arena === 'water') jump = true
    if (this.cheat.jumpReset && this.kbPending) {
      // Jump on exactly the tick knockback is applied (prismarine applied it on receipt).
      jump = state.onGround
      if (jump) this.stats.cheatTicks++
    }
    this.kbPending = false
    if (this.forceJump) {
      this.forceJump = false
      jump = state.onGround
    }
    bot.setControlState('jump', jump)
    if (jump && state) state.jumpQueued = true
  }

  /**
   * Movement correction: the keys _move chose are meant relative to the camera; re-choose them
   * relative to the yaw actually sent, so the player still goes where it intended (the physics
   * runs on the sent yaw). Sprint stays only with forward input, as vanilla requires.
   */
  _correctMovement (sentYaw) {
    const bot = this.bot
    const f = (bot.getControlState('forward') ? 1 : 0) - (bot.getControlState('back') ? 1 : 0)
    const s = (bot.getControlState('left') ? 1 : 0) - (bot.getControlState('right') ? 1 : 0)
    if (f === 0 && s === 0) {
      if (bot.getControlState('sprint')) bot.setControlState('sprint', false)
      this.sprinting = false
      return
    }
    const intended = this.mouse.yaw + Math.atan2(-s, f) * 180 / Math.PI
    const rel = geo.wrapDegrees(intended - sentYaw)
    let best = null
    let bestErr = Infinity
    for (const k of MOVE_SECTORS) {
      const err = Math.abs(geo.wrapDegrees(Math.atan2(-k[1], k[0]) * 180 / Math.PI - rel))
      if (err < bestErr) {
        bestErr = err
        best = k
      }
    }
    const sprint = !!this.intendedSprint && best[0] === 1
    bot.setControlState('forward', best[0] === 1)
    bot.setControlState('back', best[0] === -1)
    bot.setControlState('left', best[1] === 1)
    bot.setControlState('right', best[1] === -1)
    if (bot.getControlState('sprint') !== sprint) bot.setControlState('sprint', sprint)
    this.sprinting = sprint
  }

  quit () {
    if (this.bot && !this.ended) {
      try {
        this.bot.quit('scenario finished')
      } catch (e) {
        // already closed
      }
    }
  }
}

module.exports = { CombatBot }
