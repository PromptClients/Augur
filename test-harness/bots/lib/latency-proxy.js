'use strict'

const net = require('net')

/**
 * Local TCP proxy that adds one-way latency and jitter in both directions.
 *
 * Each direction is a FIFO: a chunk is never delivered before the chunk ahead of it, exactly like
 * a real TCP stream whose packets see variable delay. One-way delay = latency/2 +/- jitter/2, so
 * the round trip averages `latencyMs`.
 */
class LatencyProxy {
  constructor ({ listenPort = 0, targetHost = '127.0.0.1', targetPort, latencyMs, jitterMs, rng }) {
    this.listenPort = listenPort
    this.targetHost = targetHost
    this.targetPort = targetPort
    this.oneWay = latencyMs / 2
    this.jitter = jitterMs / 2
    this.rng = rng
    this.server = null
    this.sockets = new Set()
  }

  start () {
    return new Promise((resolve, reject) => {
      this.server = net.createServer((client) => this._handle(client))
      this.server.on('error', reject)
      this.server.listen(this.listenPort, '127.0.0.1', () => {
        this.listenPort = this.server.address().port
        resolve(this.listenPort)
      })
    })
  }

  _delay () {
    const d = this.oneWay + (this.rng.next() * 2 - 1) * this.jitter
    return Math.max(0, d)
  }

  _pipe (from, to) {
    let lastDeliver = 0
    const queue = []
    let timer = null
    const flush = () => {
      timer = null
      const now = Date.now()
      while (queue.length && queue[0].at <= now) {
        const item = queue.shift()
        if (!to.destroyed) to.write(item.data)
      }
      if (queue.length) timer = setTimeout(flush, Math.max(1, queue[0].at - now))
    }
    from.on('data', (data) => {
      const at = Math.max(lastDeliver, Date.now() + this._delay())
      lastDeliver = at
      queue.push({ at, data })
      if (!timer) timer = setTimeout(flush, Math.max(1, at - Date.now()))
    })
    from.on('close', () => {
      // Deliver what is still queued, then close.
      const wait = queue.length ? Math.max(0, queue[queue.length - 1].at - Date.now()) + 5 : 0
      setTimeout(() => to.end(), wait)
    })
  }

  _handle (client) {
    client.setNoDelay(true)
    const upstream = net.connect(this.targetPort, this.targetHost)
    upstream.setNoDelay(true)
    this.sockets.add(client)
    this.sockets.add(upstream)
    const cleanup = () => {
      this.sockets.delete(client)
      this.sockets.delete(upstream)
    }
    client.on('error', () => upstream.destroy())
    upstream.on('error', () => client.destroy())
    client.on('close', cleanup)
    upstream.on('close', cleanup)
    this._pipe(client, upstream)
    this._pipe(upstream, client)
  }

  stop () {
    for (const s of this.sockets) s.destroy()
    return new Promise((resolve) => (this.server ? this.server.close(() => resolve()) : resolve()))
  }
}

module.exports = { LatencyProxy }
