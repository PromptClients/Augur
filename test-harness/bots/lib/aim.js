'use strict'

const { wrapDegrees, yawTo, pitchTo } = require('./geometry')

/**
 * Human aiming model (desired rotation per tick, in degrees, before mouse quantisation).
 *
 * - The target is perceived with a visuomotor delay (~150-230 ms = 3-4.6 ticks): the controller
 *   works from where the target *was*, extrapolated partially along its recent motion.
 * - The player's own movement is compensated immediately (efference copy: you know where you are
 *   going), so aim is computed from the *current* eye position to the delayed target estimate.
 * - Signal-dependent motor noise, physiological tremor and a slowly wandering hand slope add the
 *   tick-level irregularity real mouse traces show.
 * - Large errors trigger a ballistic flick with a minimum-jerk profile that over- or undershoots.
 */
class HumanAim {
  constructor (rng, opts = {}) {
    this.rng = rng
    this.delay = opts.reactionTicks ?? rng.uniform(3.0, 4.6)
    this.gain = opts.gain ?? rng.uniform(0.4, 0.6)
    this.pitchGain = this.gain * rng.uniform(0.45, 0.7)
    this.predict = opts.predict ?? rng.uniform(0.5, 0.9)
    this.noise = opts.noise ?? rng.uniform(0.12, 0.2)
    this.tremorAmp = rng.uniform(0.05, 0.14)
    this.tremorFreq = rng.uniform(0.38, 0.52) // cycles per tick (8-10 Hz aliased at 20 Hz)
    this.tremorPhase = rng.uniform(0, Math.PI * 2)
    this.slope = rng.gaussian(0, 0.06)
    this.flickThreshold = opts.flickThreshold ?? rng.uniform(14, 22)
    this.history = []
    this.flick = null
  }

  _delayed (age) {
    const h = this.history
    return h[Math.max(0, h.length - 1 - age)]
  }

  /**
   * @param cur current camera rotation {yaw, pitch}
   * @param eye current eye position {x, y, z}
   * @param aim world-space aim point on the target as currently rendered {x, y, z}
   * @returns desired {dYaw, dPitch} for this tick
   */
  update (cur, eye, aim) {
    const rng = this.rng
    this.history.push({ x: aim.x, y: aim.y, z: aim.z })
    if (this.history.length > 40) this.history.shift()

    const d = Math.max(2, Math.round(this.delay + rng.gaussian(0, 0.4)))
    const past = this._delayed(d)
    const before = this._delayed(d + 1)
    const k = d * this.predict
    const ex = past.x + (past.x - before.x) * k - eye.x
    const ey = past.y + (past.y - before.y) * k * 0.5 - eye.y
    const ez = past.z + (past.z - before.z) * k - eye.z
    const eYaw = wrapDegrees(yawTo(ex, ez) - cur.yaw)
    const ePitch = pitchTo(ex, ey, ez) - cur.pitch

    let dYaw
    let dPitch
    if (this.flick) {
      const f = this.flick
      f.t++
      const s0 = minJerk((f.t - 1) / f.duration)
      const s1 = minJerk(f.t / f.duration)
      dYaw = f.yaw * (s1 - s0)
      dPitch = f.pitch * (s1 - s0)
      if (f.t >= f.duration) this.flick = null
    } else if (Math.abs(eYaw) > this.flickThreshold) {
      this.flick = {
        yaw: eYaw * rng.uniform(0.82, 1.12),
        pitch: ePitch * rng.uniform(0.5, 1.0),
        duration: rng.int(3, 5),
        t: 1
      }
      const s1 = minJerk(1 / this.flick.duration)
      dYaw = this.flick.yaw * s1
      dPitch = this.flick.pitch * s1
    } else {
      dYaw = this.gain * eYaw
      dPitch = this.pitchGain * ePitch
    }

    // Motor noise grows with speed; tremor and a small base jitter are always there.
    dYaw += rng.gaussian(0, this.noise * Math.abs(dYaw) + 0.05)
    this.tremorPhase += Math.PI * 2 * this.tremorFreq + rng.gaussian(0, 0.25)
    const tremor = this.tremorAmp * Math.sin(this.tremorPhase)
    dYaw += tremor
    this.slope += rng.gaussian(0, 0.01) - this.slope * 0.02
    dPitch += this.slope * dYaw + rng.gaussian(0, 0.03 + this.noise * 0.5 * Math.abs(dPitch)) + tremor * 0.5
    return { dYaw, dPitch }
  }
}

function minJerk (s) {
  const t = Math.max(0, Math.min(1, s))
  return t * t * t * (10 - 15 * t + 6 * t * t)
}

/**
 * FOV-limited aim assist with cubic-Bezier smoothing, in the style of commercial "legit" clients.
 *
 * While active and the target is inside the FOV cone, it plans a Bezier curve from the current
 * rotation to the target rotation over a few ticks (randomised control points bend the path like a
 * hand would), keeps the curve's end point glued to the moving target every tick, and steps along
 * it with an ease-in-out progression. The output is added to the player's own (lazy) input and the
 * sum still goes through mouse quantisation, i.e. it is "GCD-fixed".
 */
class BezierAimAssist {
  constructor (rng, opts = {}) {
    this.rng = rng
    this.fov = opts.fov ?? 70
    this.strength = opts.strength ?? [0.55, 0.8]
    this.minTicks = opts.minTicks ?? 3
    this.maxTicks = opts.maxTicks ?? 6
    this.replanDegrees = opts.replanDegrees ?? 6
    this.vertical = opts.vertical ?? true
    this.plan = null
  }

  update (cur, target, active) {
    if (!active) {
      this.plan = null
      return { dYaw: 0, dPitch: 0 }
    }
    const eYaw = wrapDegrees(target.yaw - cur.yaw)
    const ePitch = target.pitch - cur.pitch
    if (Math.hypot(eYaw, ePitch) > this.fov / 2) {
      this.plan = null
      return { dYaw: 0, dPitch: 0 }
    }
    const rng = this.rng
    let p = this.plan
    const drift = p ? Math.hypot(wrapDegrees(target.yaw - p.endYaw), target.pitch - p.endPitch) : Infinity
    if (!p || p.u >= 1 || drift > this.replanDegrees) {
      const mag = Math.hypot(eYaw, ePitch)
      p = this.plan = {
        startYaw: cur.yaw,
        startPitch: cur.pitch,
        endYaw: cur.yaw + eYaw,
        endPitch: target.pitch,
        c1: rng.uniform(0.2, 0.4),
        c2: rng.uniform(0.6, 0.85),
        bend1: rng.gaussian(0, 0.12),
        bend2: rng.gaussian(0, 0.08),
        duration: rng.int(this.minTicks, this.maxTicks) + Math.floor(mag / 15),
        u: 0
      }
    } else {
      // Keep the curve's end on the target as it moves.
      p.endYaw = cur.yaw + eYaw
      p.endPitch = target.pitch
    }
    p.u = Math.min(1, p.u + 1 / p.duration)
    const s = p.u * p.u * (3 - 2 * p.u) // smoothstep easing
    const point = bezier(p, s)
    const k = rng.uniform(this.strength[0], this.strength[1])
    return {
      dYaw: wrapDegrees(point.yaw - cur.yaw) * k,
      dPitch: this.vertical ? (point.pitch - cur.pitch) * k : 0
    }
  }
}

function bezier (p, s) {
  const dy = p.endYaw - p.startYaw
  const dp = p.endPitch - p.startPitch
  // Control points along the chord, bent perpendicular to it.
  const p1y = p.startYaw + dy * p.c1 - dp * p.bend1
  const p1p = p.startPitch + dp * p.c1 + dy * p.bend1
  const p2y = p.startYaw + dy * p.c2 - dp * p.bend2
  const p2p = p.startPitch + dp * p.c2 + dy * p.bend2
  const u = 1 - s
  const b0 = u * u * u
  const b1 = 3 * u * u * s
  const b2 = 3 * u * s * s
  const b3 = s * s * s
  return {
    yaw: b0 * p.startYaw + b1 * p1y + b2 * p2y + b3 * p.endYaw,
    pitch: b0 * p.startPitch + b1 * p1p + b2 * p2p + b3 * p.endPitch
  }
}

module.exports = { HumanAim, BezierAimAssist }
