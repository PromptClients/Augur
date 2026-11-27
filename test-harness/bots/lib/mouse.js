'use strict'

const F015 = Math.fround(0.15)

/**
 * Camera rotation driven by integer mouse counts through the exact vanilla 1.21.1 float pipeline
 * (MouseHandler.turnPlayer -> Entity.turn):
 *
 *   f  = sensitivity * 0.6 + 0.2
 *   d4 = f^3 * 8
 *   per frame: yRot += (float)((float)(counts * d4) * 0.15F)
 *
 * Every rotation this produces lies on the player's sensitivity grid, just like a real client.
 * Sub-count remainders are carried between ticks (the hand keeps moving; the sensor reports whole
 * counts), and each tick's counts are spread across several render frames.
 */
class MouseRotation {
  constructor ({ yaw, pitch, sensitivity }) {
    this.yaw = Math.fround(yaw)
    this.pitch = Math.fround(pitch)
    this.sensitivity = sensitivity
    const f = sensitivity * 0.6 + 0.2
    this.d4 = f * f * f * 8
    this.step = this.d4 * 0.15
    this.carryX = 0
    this.carryY = 0
  }

  /** Resynchronise after a server teleport. */
  set (yaw, pitch) {
    this.yaw = Math.fround(yaw)
    this.pitch = Math.fround(pitch)
    this.carryX = 0
    this.carryY = 0
  }

  /** Move by roughly (dYaw, dPitch) degrees this tick, split across `frames` render frames. */
  move (dYaw, dPitch, frames, rng) {
    const cx = dYaw / this.step + this.carryX
    const cy = dPitch / this.step + this.carryY
    const nx = Math.round(cx)
    const ny = Math.round(cy)
    this.carryX = cx - nx
    this.carryY = cy - ny
    const fx = split(nx, frames, rng)
    const fy = split(ny, frames, rng)
    for (let i = 0; i < frames; i++) this._frame(fx[i], fy[i])
    return { countsX: nx, countsY: ny }
  }

  _frame (cx, cy) {
    if (cx !== 0) {
      this.yaw = Math.fround(this.yaw + Math.fround(Math.fround(cx * this.d4) * F015))
    }
    if (cy !== 0) {
      let p = Math.fround(this.pitch + Math.fround(Math.fround(cy * this.d4) * F015))
      if (p > 90) p = 90
      if (p < -90) p = -90
      this.pitch = p
    }
  }
}

/** Splits an integer count into `parts` integers with the same sum, unevenly like real frames. */
function split (n, parts, rng) {
  const out = new Array(parts).fill(0)
  if (n === 0) return out
  const weights = []
  let total = 0
  for (let i = 0; i < parts; i++) {
    const w = 0.5 + rng.next()
    weights.push(w)
    total += w
  }
  let assigned = 0
  let carry = 0
  for (let i = 0; i < parts; i++) {
    const exact = n * weights[i] / total + carry
    const v = i === parts - 1 ? n - assigned : Math.round(exact)
    carry = exact - v
    out[i] = v
    assigned += v
  }
  return out
}

module.exports = { MouseRotation }
