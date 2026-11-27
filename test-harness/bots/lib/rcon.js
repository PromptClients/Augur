'use strict'

const net = require('net')

/** Minimal Source RCON client (the protocol Minecraft servers speak on rcon.port). */
class Rcon {
  constructor (host, port, password) {
    this.host = host
    this.port = port
    this.password = password
    this.socket = null
    this.nextId = 1
    this.pending = new Map()
    this.buffer = Buffer.alloc(0)
  }

  connect () {
    return new Promise((resolve, reject) => {
      this.socket = net.connect(this.port, this.host, async () => {
        try {
          await this._send(3, this.password)
          resolve()
        } catch (e) {
          reject(e)
        }
      })
      this.socket.on('data', (d) => this._onData(d))
      this.socket.on('error', (e) => {
        for (const p of this.pending.values()) p.reject(e)
        this.pending.clear()
        reject(e)
      })
    })
  }

  _onData (data) {
    this.buffer = Buffer.concat([this.buffer, data])
    while (this.buffer.length >= 4) {
      const len = this.buffer.readInt32LE(0)
      if (this.buffer.length < 4 + len) return
      const id = this.buffer.readInt32LE(4)
      const body = this.buffer.toString('utf8', 12, 4 + len - 2)
      this.buffer = this.buffer.subarray(4 + len)
      if (id === -1) {
        for (const p of this.pending.values()) p.reject(new Error('RCON authentication failed'))
        this.pending.clear()
        continue
      }
      const p = this.pending.get(id)
      if (p) {
        this.pending.delete(id)
        p.resolve(body)
      }
    }
  }

  _send (type, body) {
    const id = this.nextId++
    const payload = Buffer.from(body, 'utf8')
    const packet = Buffer.alloc(14 + payload.length)
    packet.writeInt32LE(10 + payload.length, 0)
    packet.writeInt32LE(id, 4)
    packet.writeInt32LE(type, 8)
    payload.copy(packet, 12)
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject })
      this.socket.write(packet)
    })
  }

  command (cmd) {
    return this._send(2, cmd)
  }

  close () {
    if (this.socket) this.socket.end()
  }
}

module.exports = { Rcon }
