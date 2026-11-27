# Research

How Augur's detections were found, and against what.

| note | what it covers |
|---|---|
| [open-source-clients.md](open-source-clients.md) | Every anticheat-bypass mode in LiquidBounce, Meteor, ThunderHack and FDPClient that targets Grim, tested against Augur: what it sends, whether it beat Augur 0.2.0, what catches it now. |
| [vape.md](vape.md) | Static analysis of Vape V4 (launcher only, client downloaded after login) and Vape Lite (Themida-packed). Why neither yields server-side signatures. |
| [human-data.md](human-data.md) | 8.2 hours of recorded real players replayed through the rotation checks: real sensitivity recovery, worst-case false-positive counts, what humans do that looks robotic. |

## Ground rules

- **Concepts, not code.** Grim and the four clients are GPL-3.0. Their source was read to
  understand techniques. Nothing is copied, and every detection is written from vanilla behaviour
  (decompiled from the Paper 1.21.1 server jar) and from first principles.
- **Closed-source binaries are only read, never run.** No cheat binary was executed, unpacked at
  runtime, or authenticated against its vendor. No client was downloaded from unofficial sources.
- **Cheat behaviour exists only as harness bots.** Every technique is reproduced as a scripted
  Mineflayer profile, and the scenario runner refuses any host other than localhost. There is no
  Fabric/Forge cheat mod in this repository.

## Other anticheats

- **Grim** (GPL-3.0) was studied for concepts only. Shared ideas: a per-player world replica,
  transaction-based lag compensation, a prediction engine with uncertainty, and packet-order
  checks. Because the architectures match, Grim bypasses are the first thing to test Augur
  against.
- **Polar** is closed source and cloud-based (packets are analysed off-server, with mitigation
  before punishment). Only its public description was available.

## Methods that are Augur's own

- Stream-order timer accounting (Timer/Clock) instead of wall-clock time.
- **Tick-banking detection**: stream-order ticks against answer arrival times, crediting catch-up only
  in the interval right after the answer batch a real frame stall produces (Timer/Balance).
- Aim-assist detection through visuomotor reaction latency (Aim/Smooth).
- The sprint-modifier desync model.
- Targeted relaxations that name the cheat.
- Backtrack as "explained only by an older snapshot".
- Crosshair-entry latency with miss rate for TriggerBot.
- Upper-bound reaction times from transaction tags (AutoTotem, ChestStealer, AutoFish).
- A block table read from the running server.
- **Entity visibility by transaction tag** (crystal ID prediction without any threshold).
- **Keepalive/ping ordering**: keepalives are answered on the network thread, so they prove the
  pings are waiting.
- **Swing-counted mining ticks** against the server's own break speed.
- Single-tick proof for in-tick order checks from the prediction engine.
- Modelling the client's block predictions until the server's sequence acknowledgement.
- **An over-approximated client dig model**: any STOP or ABORT it rejects is impossible, with no
  threshold.
- **Exact entity pushing** instead of a tolerance.
- **Verified position-less packets**: vanilla's 2e-4 send threshold is a constraint.
- **Real-player replay** of recorded human input as a calibration step.
