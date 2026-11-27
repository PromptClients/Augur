'use strict'

/**
 * Seeded PRNG (mulberry32) so every scenario is reproducible from its seed.
 */
class Rng {
  constructor (seed) {
    this.state = (seed >>> 0) || 0x9e3779b9
    this.spare = null
  }

  next () {
    let t = (this.state = (this.state + 0x6d2b79f5) >>> 0)
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }

  uniform (min, max) {
    return min + (max - min) * this.next()
  }

  int (min, maxInclusive) {
    return Math.floor(this.uniform(min, maxInclusive + 1))
  }

  chance (p) {
    return this.next() < p
  }

  gaussian (mean = 0, sd = 1) {
    if (this.spare !== null) {
      const s = this.spare
      this.spare = null
      return mean + sd * s
    }
    let u, v, s
    do {
      u = this.next() * 2 - 1
      v = this.next() * 2 - 1
      s = u * u + v * v
    } while (s >= 1 || s === 0)
    const m = Math.sqrt(-2 * Math.log(s) / s)
    this.spare = v * m
    return mean + sd * u * m
  }

  logNormal (median, sigma) {
    return median * Math.exp(this.gaussian(0, sigma))
  }

  pick (array) {
    return array[Math.floor(this.next() * array.length)]
  }
}

function hashSeed (str) {
  let h = 2166136261
  for (let i = 0; i < str.length; i++) {
    h ^= str.charCodeAt(i)
    h = Math.imul(h, 16777619)
  }
  return h >>> 0
}

module.exports = { Rng, hashSeed }
