'use strict'

/**
 * Click timing models. Both are polled once per client tick with a virtual clock, and every click
 * due by then fires on that tick, which is how vanilla consumes mouse clicks
 * (KeyMapping.consumeClick in handleKeybinds).
 */

/**
 * Human clicking: right-skewed (log-normal) intervals around a tempo that wanders and slows with
 * fatigue, with occasional hesitations ("drops") and double-click bursts.
 *
 * The spread follows recorded real players (Minecraft Mouse Dynamics dataset): 5-16% inside a
 * burst (10th-90th percentile), median 8.5%, and each combo starts at a tempo about 6% away from
 * the last (median between-burst excess in the recordings). Before 0.4.0 the bots used 16-24%,
 * noisier than real hands.
 */
class HumanClicker {
  constructor (rng, opts = {}) {
    this.rng = rng
    this.homeCps = opts.cps ?? rng.uniform(7.5, 10.5)
    this.baseCps = this.homeCps
    this.comboShift = opts.comboShift ?? rng.uniform(0.03, 0.09)
    this.tempo = 1000 / this.baseCps
    this.sigma = opts.sigma ?? rng.uniform(0.06, 0.16)
    this.dropChance = opts.dropChance ?? rng.uniform(0.05, 0.09)
    this.burstChance = opts.burstChance ?? rng.uniform(0.03, 0.06)
    this.fatigue = rng.uniform(0.001, 0.003) // fractional slowdown per second of clicking
    this.next = null
    this.lastEngaged = -Infinity
    this.clickingSince = null
  }

  _interval (now) {
    const rng = this.rng
    const seconds = this.clickingSince === null ? 0 : (now - this.clickingSince) / 1000
    const target = (1000 / this.baseCps) * (1 + this.fatigue * seconds)
    this.tempo += (target - this.tempo) * 0.05 + rng.gaussian(0, 1.5)
    let interval = rng.logNormal(this.tempo, this.sigma)
    const r = rng.next()
    if (r < this.dropChance) {
      interval += rng.uniform(120, 350)
    } else if (r < this.dropChance + this.burstChance) {
      interval = rng.uniform(15, 45)
    }
    return Math.max(10, interval)
  }

  /** @returns number of clicks that fire this tick */
  tick (now, engaged) {
    if (!engaged) {
      if (now - this.lastEngaged > 400) {
        this.next = null
        this.clickingSince = null
      }
      return 0
    }
    this.lastEngaged = now
    if (this.next === null) {
      this.next = now + this.rng.uniform(60, 220) // reaction before starting to click
      if (this.clickingSince === null) {
        this.clickingSince = now
        // a new combo: tempo shifts against the last one
        this.baseCps = this.homeCps * Math.max(0.7, 1 + this.rng.gaussian(0, this.comboShift))
        this.tempo = 1000 / this.baseCps
      }
    }
    let clicks = 0
    while (this.next <= now) {
      clicks++
      this.next += this._interval(now)
    }
    return clicks
  }
}

/** Randomised autoclicker: every delay drawn uniformly from a CPS range (e.g. 11-14 CPS). */
class RandomizedClicker {
  constructor (rng, { minCps = 11, maxCps = 14 } = {}) {
    this.rng = rng
    this.minCps = minCps
    this.maxCps = maxCps
    this.next = null
  }

  tick (now, engaged) {
    if (!engaged) {
      this.next = null
      return 0
    }
    if (this.next === null) this.next = now
    let clicks = 0
    while (this.next <= now) {
      clicks++
      this.next += 1000 / this.rng.uniform(this.minCps, this.maxCps)
    }
    return clicks
  }
}

/**
 * Log-normal "human" autoclicker in the style of public clients' human click timing: independent
 * log-normal intervals (sigma 0.45, mean on a CPS drawn per combo from a range), at most two clicks
 * per tick, a combo ends after 250 ms without engagement. Unlike a human, intervals are i.i.d.:
 * no tempo drift, no fatigue, no serial structure.
 */
class LogNormalClicker {
  constructor (rng, { minCps = 11, maxCps = 14, sigma = 0.45, maxPerTick = 2 } = {}) {
    this.rng = rng
    this.minCps = minCps
    this.maxCps = maxCps
    this.sigma = sigma
    this.maxPerTick = maxPerTick
    this.next = null
    this.cps = minCps
    this.lastEngaged = -Infinity
  }

  _interval () {
    const mu = Math.log(1000 / this.cps) - this.sigma * this.sigma / 2
    return Math.min(1000, Math.max(10, Math.exp(mu + this.sigma * this.rng.gaussian(0, 1))))
  }

  tick (now, engaged) {
    if (!engaged) {
      if (now - this.lastEngaged > 250) this.next = null
      return 0
    }
    this.lastEngaged = now
    if (this.next === null) {
      this.cps = this.rng.uniform(this.minCps, this.maxCps)
      this.next = now
    }
    let clicks = 0
    while (this.next <= now) {
      clicks++
      this.next += this._interval()
    }
    return Math.min(clicks, this.maxPerTick)
  }
}

module.exports = { HumanClicker, RandomizedClicker, LogNormalClicker }
