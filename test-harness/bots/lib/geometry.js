'use strict'

/** Vanilla rotation conventions: yaw 0 faces +Z, yaw 90 faces -X, positive pitch looks down. */

const RAD = Math.PI / 180

function wrapDegrees (d) {
  d %= 360
  if (d >= 180) d -= 360
  if (d < -180) d += 360
  return d
}

function yawTo (dx, dz) {
  return Math.atan2(dz, dx) / RAD - 90
}

function pitchTo (dx, dy, dz) {
  return -Math.atan2(dy, Math.hypot(dx, dz)) / RAD
}

function lookVector (yaw, pitch) {
  const p = pitch * RAD
  const y = -yaw * RAD
  const cp = Math.cos(p)
  return { x: Math.sin(y) * cp, y: -Math.sin(p), z: Math.cos(y) * cp }
}

/** Mineflayer stores yaw as radians with a different origin; these map vanilla degrees to it. */
function toMineflayerYaw (yawDeg) {
  return Math.PI - yawDeg * RAD
}

function toMineflayerPitch (pitchDeg) {
  return -pitchDeg * RAD
}

function fromMineflayerYaw (yawRad) {
  return (Math.PI - yawRad) / RAD
}

function fromMineflayerPitch (pitchRad) {
  return -pitchRad / RAD
}

/** Player hitbox (0.6 x 1.8) with feet at (x, y, z). */
function playerBox (x, y, z) {
  return { minX: x - 0.3, minY: y, minZ: z - 0.3, maxX: x + 0.3, maxY: y + 1.8, maxZ: z + 0.3 }
}

/** Slab ray/box test; returns entry distance (0 if inside) or -1. */
function rayBox (ox, oy, oz, dx, dy, dz, b) {
  let tMin = -Infinity
  let tMax = Infinity
  const axes = [[ox, dx, b.minX, b.maxX], [oy, dy, b.minY, b.maxY], [oz, dz, b.minZ, b.maxZ]]
  for (const [o, d, mn, mx] of axes) {
    if (Math.abs(d) < 1e-12) {
      if (o < mn || o > mx) return -1
    } else {
      const t1 = (mn - o) / d
      const t2 = (mx - o) / d
      tMin = Math.max(tMin, Math.min(t1, t2))
      tMax = Math.min(tMax, Math.max(t1, t2))
    }
  }
  if (tMax < tMin || tMax < 0) return -1
  return Math.max(tMin, 0)
}

function distanceToBox (px, py, pz, b) {
  const dx = Math.max(b.minX - px, 0, px - b.maxX)
  const dy = Math.max(b.minY - py, 0, py - b.maxY)
  const dz = Math.max(b.minZ - pz, 0, pz - b.maxZ)
  return Math.sqrt(dx * dx + dy * dy + dz * dz)
}

/** Angle (degrees) between a rotation and the direction to a point. */
function angleTo (yaw, pitch, ex, ey, ez, px, py, pz) {
  const l = lookVector(yaw, pitch)
  const dx = px - ex
  const dy = py - ey
  const dz = pz - ez
  const len = Math.hypot(dx, dy, dz)
  if (len < 1e-9) return 0
  const dot = (l.x * dx + l.y * dy + l.z * dz) / len
  return Math.acos(Math.max(-1, Math.min(1, dot))) / RAD
}

module.exports = {
  RAD,
  wrapDegrees,
  yawTo,
  pitchTo,
  lookVector,
  toMineflayerYaw,
  toMineflayerPitch,
  fromMineflayerYaw,
  fromMineflayerPitch,
  playerBox,
  rayBox,
  distanceToBox,
  angleTo
}
