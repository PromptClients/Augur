'use strict'

/**
 * Mace PvP behaviour (0.9.0) for harness bots: weapon swaps, smashes, wind charges, a pearl
 * stand-in and an elytra. Hotbar (run-scenario ITEMS.mace): 0 sword, 1 axe, 2 mace, 3 wind
 * charges, 4 snowballs (the pearl of a pearl catch, without the teleport), 5 elytra; chest slot:
 * an iron chestplate.
 *
 * Legit timing follows recorded players (markov-ai gaming dataset, Lunar Client 1.21.11 PvP
 * practice; test-harness/human-data/markov_timing.py): a hotbar key lands in the click's own tick
 * ~18% of the time; the swap back follows 1 tick later ~13% of the time and 2-6 ticks later
 * otherwise; a hit, a swap and a second hit take at least 134 ms (3 ticks).
 *
 * Cheat switches (profile.cheat), each the packet pattern of a real module:
 *   maceSpoof        Wurst MaceDMG: four unchanged positions, sqrt(500) up, back down, then the hit.
 *   stunSlamInstant  axe hit, swap to the mace, mace hit, all inside one tick ("0-tick burst").
 *   stunSlamPost     BetterMaceSwap: the axe hit in the tick, the mace swap and hit from
 *                    END_CLIENT_TICK (after the movement packet), the swap back 5 ticks later.
 *   breachSilent     swap to the mace, hit, swap back to the sword inside one tick.
 *   pearlCatch       pearl (snowball), swap to the wind charge, wind charge, swap back: one tick.
 *   windMacro        swap to the wind charge, use it with a silent pitch of 90 (the tick's movement
 *                    packet keeps the camera), swap back: one tick.
 *   elytraSwap       swap to the elytra slot, right-click (equip swap), swap back: one tick.
 */
const SWORD = 0
const AXE = 1
const MACE = 2
const WIND = 3
const SNOW = 4
const ELYTRA = 5
// Cart PvP (0.10.0): rails and a minecart (plain, so nothing explodes in the arena).
const RAIL = 6
const CART = 7

class Mace {
  constructor (cb) {
    this.cb = cb
    this.rng = cb.rng
    this.cheat = cb.cheat || {}
    this.seq = 1000
    this.airTicks = 0
    this.groundTicks = 0
    this.wantMaceAt = -1
    this.backAt = -1
    this.windPlan = null
    this.nextWindTick = this.rng.int(80, 160)
    this.nextMacroTick = this.rng.int(40, 80)
    this.postSlamBack = -1
    this.ticks = 0
  }

  slot () {
    return this.cb.bot.quickBarSlot || 0
  }

  select (slot) {
    if (this.slot() !== slot) this.cb.bot.setQuickBarSlot(slot)
  }

  /** Raw slot packet (cheats), keeping Mineflayer's own idea of the held slot in step. */
  rawSlot (slot) {
    this.cb._write('held_item_slot', { slotId: slot })
    this.cb.bot.quickBarSlot = slot
  }

  use (yaw, pitch) {
    this.cb._write('use_item', { hand: 0, sequence: ++this.seq, rotation: { x: Math.fround(yaw), y: Math.fround(pitch) } })
    this.cb._write('arm_animation', { hand: 0 })
  }

  /**
   * Camera override for the legit wind-charge jump (look down, throw, look back), or null.
   * @returns {{dYaw: number, dPitch: number}|null}
   */
  aim (state, cur) {
    const w = this.windPlan
    if (!w) return null
    if (w.phase === 'down') {
      const err = w.pitch - cur.pitch
      return { dYaw: this.rng.gaussian(0, 0.3), dPitch: Math.sign(err) * Math.min(Math.abs(err), this.rng.uniform(12, 22)) }
    }
    if (w.phase === 'up') {
      const err = w.backPitch - cur.pitch
      return { dYaw: this.rng.gaussian(0, 0.4), dPitch: Math.sign(err) * Math.min(Math.abs(err), this.rng.uniform(8, 16)) }
    }
    return { dYaw: 0, dPitch: 0 }
  }

  /** Slot choices before this tick's clicks (vanilla applies hotbar keys first). */
  preClicks (state, opp, clicks) {
    this.ticks++
    const cb = this.cb
    if (state.onGround) {
      this.groundTicks++
      this.airTicks = 0
    } else {
      this.airTicks++
      this.groundTicks = 0
    }
    if (this.cheat.maceSpoof) {
      this.select(MACE)
      return
    }
    if (this.postSlamBack > 0 && --this.postSlamBack === 0) {
      // BetterMaceSwap returns the slot from END_CLIENT_TICK as well.
      cb.postQueue.push(() => this.rawSlot(SWORD))
    }
    if (this.windPlan) return
    // Falling onto the opponent: a human reaches for the mace a few ticks after the fall starts.
    const falling = !state.onGround && state.vel.y < -0.15
    if (falling && this.slot() !== MACE && this.wantMaceAt < 0) this.wantMaceAt = this.ticks + this.rng.int(2, 6)
    if (this.wantMaceAt >= 0 && this.ticks >= this.wantMaceAt) {
      this.wantMaceAt = -1
      if (!state.onGround) {
        this.select(MACE)
        this.backAt = -1
      }
    }
    if (state.onGround && this.slot() === MACE && this.backAt < 0 && this.groundTicks >= 2) {
      this.backAt = this.ticks + this.rng.int(3, 10)
    }
    // Manual attribute swap on the ground: the mace key pressed in the click's tick now and then.
    if (clicks > 0 && state.onGround && this.slot() === SWORD && !this.anyCheat() && this.rng.chance(0.2)) {
      this.select(MACE)
      this.backAt = this.ticks + (this.rng.chance(0.13) ? 1 : this.rng.int(2, 6))
    }
    if (this.backAt >= 0 && this.ticks >= this.backAt && this.slot() !== SWORD) {
      this.backAt = -1
      this.select(SWORD)
    }
  }

  anyCheat () {
    const c = this.cheat
    return !!(c.stunSlamInstant || c.stunSlamPost || c.breachSilent || c.pearlCatch || c.windMacro || c.elytraSwap ||
      c.instaCart)
  }

  /** Called right before an attack packet. */
  beforeAttack (state) {
    const cb = this.cb
    const c = this.cheat
    if (c.maceSpoof) {
      const p = cb.lastSentPos || state.pos
      const fake = (dy) => cb._write('position', { x: p.x, y: p.y + dy, z: p.z, onGround: false, flags: { onGround: false } })
      for (let i = 0; i < 4; i++) fake(0)
      fake(Math.sqrt(500))
      fake(0)
      cb.stats.cheatTicks++
    } else if (c.stunSlamInstant || c.stunSlamPost) {
      this.rawSlot(AXE)
    } else if (c.breachSilent) {
      this.rawSlot(MACE)
    }
  }

  /** Called right after an attack packet. */
  afterAttack (state, opp) {
    const cb = this.cb
    const c = this.cheat
    if (c.stunSlamInstant) {
      this.rawSlot(MACE)
      cb.bot.attack(opp, true)
      this.backAt = this.ticks + this.rng.int(3, 6)
      cb.stats.cheatTicks++
    } else if (c.stunSlamPost) {
      cb.postQueue.push(() => {
        this.rawSlot(MACE)
        cb.bot.attack(opp, true)
      })
      this.postSlamBack = 5
      cb.stats.cheatTicks++
    } else if (c.breachSilent) {
      this.rawSlot(SWORD)
      cb.stats.cheatTicks++
    }
  }

  /** Item uses after the clicks of this tick, with the rotation the movement packet will carry. */
  uses (state, yaw, pitch, opp) {
    const cb = this.cb
    const c = this.cheat
    const near = opp && Math.hypot(opp.position.x - state.pos.x, opp.position.z - state.pos.z) < 6
    if (this.anyCheat() && this.ticks >= this.nextMacroTick && state.onGround) {
      this.nextMacroTick = this.ticks + this.rng.int(40, 70)
      const back = this.slot()
      if (c.pearlCatch) {
        this.rawSlot(SNOW)
        this.use(yaw, pitch)
        this.rawSlot(WIND)
        this.use(yaw, pitch)
        this.rawSlot(back)
        cb.stats.cheatTicks++
      } else if (c.windMacro) {
        this.rawSlot(WIND)
        this.use(yaw, 90)
        this.rawSlot(back)
        cb.stats.cheatTicks++
      } else if (c.instaCart && near) {
        // InstaCart (cart PvP): a rail on the ground in front, the cart key, the cart on that
        // rail, back to the weapon, all inside one tick.
        const r = yaw * Math.PI / 180
        const gx = Math.floor(state.pos.x - Math.sin(r) * 2)
        const gz = Math.floor(state.pos.z + Math.cos(r) * 2)
        const gy = Math.floor(state.pos.y) - 1
        const place = (y) => cb._write('block_place', {
          hand: 0, location: { x: gx, y, z: gz }, direction: 1, cursorX: 0.5, cursorY: 1.0, cursorZ: 0.5,
          insideBlock: false, sequence: ++this.seq
        })
        this.rawSlot(RAIL)
        place(gy)
        cb._write('arm_animation', { hand: 0 })
        this.rawSlot(CART)
        place(gy + 1)
        cb._write('arm_animation', { hand: 0 })
        this.rawSlot(back)
        cb.stats.cheatTicks++
      } else if (c.elytraSwap && near) {
        this.rawSlot(ELYTRA)
        this.use(yaw, pitch)
        this.rawSlot(back)
        cb.stats.cheatTicks++
      }
    }
    // Legit wind-charge jump: look down over a few ticks, press the wind charge key, jump and
    // throw, look back up; the weapon key a few ticks later.
    if (!this.anyCheat() && !c.maceSpoof) {
      const w = this.windPlan
      if (!w && this.ticks >= this.nextWindTick && state.onGround && !near) {
        this.windPlan = { phase: 'down', pitch: this.rng.uniform(78, 89), backPitch: this.cb.mouse.pitch, t: 0 }
        this.nextWindTick = this.ticks + this.rng.int(120, 220)
      } else if (w) {
        w.t++
        if (w.phase === 'down' && Math.abs(cb.mouse.pitch - w.pitch) < 2) {
          w.phase = 'key'
          w.keyAt = w.t + this.rng.int(1, 3)
        } else if (w.phase === 'key' && w.t >= w.keyAt) {
          this.select(WIND)
          w.phase = 'throw'
          w.throwAt = w.t + this.rng.int(2, 4)
        } else if (w.phase === 'throw' && w.t >= w.throwAt) {
          cb.forceJump = true
          this.use(yaw, pitch)
          cb.stats.windCharges = (cb.stats.windCharges || 0) + 1
          w.phase = 'up'
          w.weaponAt = w.t + this.rng.int(3, 7)
        } else if (w.phase === 'up') {
          if (w.t >= w.weaponAt && this.slot() === WIND) this.select(SWORD)
          if (Math.abs(cb.mouse.pitch - w.backPitch) < 3 || w.t > 60) {
            if (this.slot() === WIND) this.select(SWORD)
            this.windPlan = null
          }
        }
        if (w && w.t > 120) this.windPlan = null
      }
    }
  }
}

module.exports = { Mace, SWORD, AXE, MACE, WIND, SNOW, ELYTRA }
