'use strict'

/**
 * What a vanilla client renders for another player: each new server position restarts a 3-step
 * interpolation (LivingEntity.lerpTo with steps = 3), advanced once per client tick. Mineflayer
 * itself snaps entities to the raw position, so bots that should "see" like a real client use this.
 */
class TargetView {
  constructor () {
    this.initialised = false
    this.x = 0
    this.y = 0
    this.z = 0
    this.tx = 0
    this.ty = 0
    this.tz = 0
    this.steps = 0
    this.rawX = NaN
    this.rawY = NaN
    this.rawZ = NaN
  }

  tick (entity) {
    const p = entity.position
    if (!this.initialised) {
      this.x = this.tx = this.rawX = p.x
      this.y = this.ty = this.rawY = p.y
      this.z = this.tz = this.rawZ = p.z
      this.initialised = true
      return
    }
    if (p.x !== this.rawX || p.y !== this.rawY || p.z !== this.rawZ) {
      this.rawX = p.x
      this.rawY = p.y
      this.rawZ = p.z
      this.tx = p.x
      this.ty = p.y
      this.tz = p.z
      this.steps = 3
    }
    if (this.steps > 0) {
      this.x += (this.tx - this.x) / this.steps
      this.y += (this.ty - this.y) / this.steps
      this.z += (this.tz - this.z) / this.steps
      this.steps--
    }
  }

  reset () {
    this.initialised = false
  }
}

module.exports = { TargetView }
