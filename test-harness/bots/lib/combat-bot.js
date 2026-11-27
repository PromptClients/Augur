'use strict'

const mineflayer = require('mineflayer')
const { once } = require('events')
const geo = require('./geometry')
const { Vec3 } = require('vec3')
const { MouseRotation } = require('./mouse')
const { TargetView } = require('./target-view')
const { HumanAim, BezierAimAssist } = require('./aim')
const { HumanClicker, RandomizedClicker } = require('./clicker')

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

    const hp = profile.humanAim || {}
    this.humanAim = new HumanAim(rng, hp)
    this.humanWeight = profile.aim === 'assist' ? 0.6 : 1.0
    this.assist = profile.aim === 'assist' ? new BezierAimAssist(rng, profile.assist) : null
    this.clicker = profile.clicker === 'random'
      ? new RandomizedClicker(rng, { minCps: profile.cps[0], maxCps: profile.cps[1] })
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
    bot._client.on('entity_status', (packet) => {
      if (bot.entity && packet.entityId === bot.entity.id && packet.entityStatus === 35) {
        this.stats.totemPops = (this.stats.totemPops || 0) + 1
        this.popPending = true
      }
    })
    bot.on('physicsTick', () => this._afterPhysics())
  }

  /** Runs the bot's per-tick logic before prismarine's physics step, like a vanilla client tick. */
  _installTickDriver () {
    const physics = this.bot.physics
    const simulate = physics.simulatePlayer.bind(physics)
    physics.simulatePlayer = (state, world) => {
      this.controlRef = state.control
      try {
        this._preTick(state)
      } catch (e) {
        this.log(`${this.name} tick error: ${e.stack}`)
      }
      const before = state.pos.clone()
      const result = simulate(state, world)
      try {
        this._tamperMovement(state, world, before, simulate)
      } catch (e) {
        this.log(`${this.name} tamper error: ${e.stack}`)
      }
      return result
    }
  }

  _hookWrites () {
    const client = this.bot._client
    const write = client.write.bind(client)
    client.write = (name, params) => {
      if (name === 'teleport_confirm') {
        this.teleportPending = true
        this.stats.teleports++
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
      if (name === 'position' || name === 'position_look') {
        this.lastSentPos = { x: params.x, y: params.y, z: params.z }
      }
      return write(name, params)
    }
    this._write = write
  }

  _installVelocityModifier () {
    const { horizontal, vertical } = this.profile.velocity
    this.bot._client.prependListener('entity_velocity', (packet) => {
      if (!this.bot.entity || packet.entityId !== this.bot.entity.id) return
      this.stats.velocityPackets++
      this.kbPending = true
      if (horizontal !== 1 || vertical !== 1) {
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
    if (this._inventoryTick(state)) {
      // The world keeps ticking behind the screen: entities still interpolate.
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
    let assistYaw = 0
    if (this.assist) {
      const ty = v.y + 1.0 + this.assistAimY
      const target = { yaw: geo.yawTo(v.x - ex, v.z - ez), pitch: geo.pitchTo(v.x - ex, ty - ey, v.z - ez) }
      const a = this.assist.update(cur, target, engaged)
      dYaw += a.dYaw
      dPitch += a.dPitch
      assistYaw = a.dYaw
    }
    this.mouse.move(dYaw, dPitch, this.rng.int(3, 7), this.rng)
    let sendYaw = this.mouse.yaw
    let sendPitch = this.mouse.pitch

    // ---- clicks (written now, i.e. before this tick's movement packet) ----
    let clicks = this.clicker.tick(now, engaged)
    if (this.cheat.trigger) {
      // TriggerBot: click exactly when the crosshair is on the target, never at air.
      const d = this._rayDistance(sendYaw, sendPitch)
      clicks = d >= 0 && d <= this.profile.reach && this.ticksSinceReset >= 2 ? 1 : 0
    }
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
    if (!silentThisTick) this._move(pos, state)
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
    if (this.popPending && p.totem) {
      this.popPending = false
      if (c.autoTotem) {
        this._refillTotem()
      } else {
        this.popWaitTicks = this.rng.int(6, 12)
      }
    }
    if (this.popWaitTicks > 0 && --this.popWaitTicks === 0 && !this.inv) {
      this.inv = { ticks: 0, refill: true, closeAt: 4 + this.rng.int(3, 6) }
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
    if (inv.ticks === 4) {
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
    if (c.speed && c.speed !== 1) {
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
    return d
  }

  /** Vanilla Player.attack on a RemotePlayer: a charged sprint-hit slows the attacker to 0.6x. */
  _attackPlayer (opp, state, distance) {
    const charged = (this.ticksSinceReset + 0.5) / ATTACK_DELAY_TICKS > 0.9
    const doAttack = () => this.bot.attack(opp, !this.cheat.noSwing)
    if (this.cheat.post) {
      this.postQueue.push(doAttack)
    } else {
      doAttack()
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
    const forward = horiz > this.spacing + ctl.forward
    const back = !forward && horiz < this.spacing - ctl.back
    const sprint = forward && horiz > this.spacing + ctl.sprint
    // Vanilla stops sprinting as soon as forward input stops; the sprint packet is sent in the tick.
    bot.setControlState('forward', forward)
    bot.setControlState('back', back)
    bot.setControlState('sprint', sprint)
    this.sprinting = sprint
    bot.setControlState('left', this.strafe < 0)
    bot.setControlState('right', this.strafe > 0)
    const jumpChance = this.profile.jumpChance ?? 0.02
    let jump = state.onGround && rng.chance(jumpChance)
    if (this.cheat.jumpReset && this.kbPending) {
      // Jump on exactly the tick knockback is applied (prismarine applied it on receipt).
      jump = state.onGround
      if (jump) this.stats.cheatTicks++
    }
    this.kbPending = false
    bot.setControlState('jump', jump)
    if (jump && state) state.jumpQueued = true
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
