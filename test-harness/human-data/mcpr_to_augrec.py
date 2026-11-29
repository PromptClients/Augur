"""Convert ReplayMod recordings (.mcpr) into Augur recorder journals (.augrec.gz).

A .mcpr is a zip holding recording.tmcpr: every packet the recording client *received*, as
[int32 ms][int32 length][packet], in the play-state protocol of its version. ReplayMod adds the
recording player itself as an ordinary entity: a spawn packet at the start, then one movement
packet per client tick (relative moves, look, teleports every ~100 ticks), plus its arm swings.
So a replay holds, at the client's own timing, the recording player's tick-by-tick position and
rotation and every other player's position as the client received it: real players' rotations
paired with their targets' positions, which no other public dataset has.

What the format loses, and how the journal deals with it:
  * Rotations are bytes (360/256 = 1.40625 degrees). The journal carries the byte angles; checks
    that test the rotation grid (sensitivity, linear steps, duplicate rotations) are meaningless on
    it and the replay test drops them.
  * 1.8 positions are 1/32-block fixed point (1.9+: 1/4096 relative moves, exact teleports).
  * Attack packets are not recorded. An attack is inferred from an own arm swing followed within
    600 ms by a hurt status (entity status 2) of a player in front of the recording player within
    4.5 blocks, assigned to that swing's tick.
  * Pings are not recorded. Before each own tick, a synthetic ping and its answer mark every
    entity packet received before that tick as processed (the earliest moment it could have been
    rendered, which is the conservative choice for latency-based aim checks).

    python -I mcpr_to_augrec.py <in.mcpr or dir> <out dir> [--label legit]
"""
import argparse
import gzip
import io
import json
import math
import struct
import sys
import zipfile
from pathlib import Path

MAX_UNCOMPRESSED = 600_000_000  # zip-bomb guard for recording.tmcpr
FAKE_SELF = -2147483648 + 9001
PING_TAG = 0x41000000  # TransactionTracker.TAG

# Clientbound play packet ids per protocol (PrismarineJS minecraft-data names in comments).
IDS = {
    47: dict(login=0x01, position=0x08, animation=0x0B, named_entity_spawn=0x0C, entity_velocity=0x12,
             entity_destroy=0x13, rel_entity_move=0x15, entity_look=0x16, entity_move_look=0x17,
             entity_teleport=0x18, entity_status=0x1A, entity_metadata=0x1C, respawn=0x07),
    340: dict(login=0x23, position=0x2F, animation=0x06, named_entity_spawn=0x05, entity_velocity=0x3E,
              entity_destroy=0x32, rel_entity_move=0x26, entity_look=0x28, entity_move_look=0x27,
              entity_teleport=0x4C, entity_status=0x1B, entity_metadata=0x3C, respawn=0x35),
}
IDS[338] = IDS[340]
VERSIONS = {'1.8': 47, '1.8.8': 47, '1.8.9': 47, '1.12.1': 338, '1.12.2': 340}


class Buf:
    __slots__ = ('b', 'i')

    def __init__(self, b):
        self.b = b
        self.i = 0

    def varint(self):
        r = 0
        for s in range(0, 35, 7):
            c = self.b[self.i]
            self.i += 1
            r |= (c & 0x7F) << s
            if not c & 0x80:
                break
        if r >= 1 << 31:
            r -= 1 << 32
        return r

    def fmt(self, f):
        v = struct.unpack_from(f, self.b, self.i)
        self.i += struct.calcsize(f)
        return v


def angle(b):
    """Signed byte angle to degrees."""
    return b * 360.0 / 256.0


class Converter:
    def __init__(self, proto):
        self.proto = proto
        self.ids = {v: k for k, v in IDS[proto].items()}
        self.lines = []
        self.self_id = None
        self.ents = {}          # player entity id -> [x, y, z]
        self.own = None         # [x, y, z]
        self.own_rot = None     # [yaw unwrapped, pitch]
        self.own_ground = True
        self.own_flags = 0
        self.pending_entity = False
        self.ping = 0
        self.swings = []        # (t, own x, y, z, yaw, pitch)
        self.hurts = []         # (t, id, x, y, z)
        self.ticks = 0
        self.attacks = 0
        self.last_own_t = None
        self.last_own_idx = None
        self.used_self = None
        self.ticks_seen = False

    def emit(self, *parts):
        self.lines.append(','.join(str(p) for p in parts))

    @staticmethod
    def f(v):
        return f'{v:.5f}'

    def own_tick(self, t, moved, rotated):
        """One own-entity packet. ReplayMod 2.x writes two per client tick (tick start, with the
        rotation from the frames before it and no movement, and tick end with the move) within a
        few ms of each other: they are merged into one movement packet."""
        if self.own is None or self.own_rot is None:
            return
        self.ticks_seen = True
        x, y, z = self.own
        line = ','.join(['F', self.f(t), '1', self.f(x), self.f(y), self.f(z), '1',
                         self.f(self.own_rot[0]), self.f(self.own_rot[1]), '1' if self.own_ground else '0'])
        if self.last_own_t is not None and t - self.last_own_t < 4.0 and self.last_own_idx is not None:
            # same tick: keep the first packet's time, take the later state
            prev_t = self.lines[self.last_own_idx].split(',')[1]
            self.lines[self.last_own_idx] = line.replace('F,' + self.f(t), 'F,' + prev_t, 1)
            self.last_own_t = t
            return
        if self.pending_entity:
            self.ping += 1
            pid = PING_TAG | (self.ping & 0xFFFFFF)  # Augur's own ping ids carry this tag
            self.emit('T', self.f(t - 0.002), pid)
            self.emit('P', self.f(t - 0.001), pid)
            self.pending_entity = False
        self.lines.append(line)
        self.last_own_idx = len(self.lines) - 1
        self.ticks += 1
        self.last_own_t = t

    def is_self(self, eid):
        # ReplayMod 1.0.x recorded the player under a fixed fake id (Integer.MIN_VALUE + 9001).
        return eid == self.self_id or eid == FAKE_SELF

    def set_own_rot(self, yb, pb):
        yaw = angle(yb)
        pitch = angle(pb)
        if self.own_rot is None:
            self.own_rot = [yaw, pitch]
        else:
            d = (yaw - self.own_rot[0] + 180.0) % 360.0 - 180.0
            self.own_rot = [self.own_rot[0] + d, pitch]

    def packet(self, t, data):
        b = Buf(data)
        pid = b.varint()
        name = self.ids.get(pid)
        if name is None:
            return
        p47 = self.proto == 47
        if name == 'login':
            self.self_id = b.fmt('>i')[0]
        elif name == 'respawn':
            for eid in list(self.ents):
                self.emit('D', self.f(t), eid)
            self.ents.clear()
            self.own = None
            self.own_rot = None
        elif name == 'named_entity_spawn':
            eid = b.varint()
            b.i += 16
            if p47:
                x, y, z = (v / 32.0 for v in b.fmt('>iii'))
            else:
                x, y, z = b.fmt('>ddd')
            yb, pb = b.fmt('>bb')
            if self.is_self(eid):
                self.own = [x, y, z]
                self.set_own_rot(yb, pb)
                self.emit('Q', self.f(t), 0, 0, 0)
                self.emit('C', self.f(t))
            else:
                self.ents[eid] = [x, y, z]
                self.emit('N', self.f(t), eid, self.f(x), self.f(y), self.f(z))
                self.pending_entity = True
        elif name in ('rel_entity_move', 'entity_move_look', 'entity_look', 'entity_teleport'):
            eid = b.varint()
            mv = None
            tp = None
            rot = None
            if name == 'entity_teleport':
                tp = [v / 32.0 for v in b.fmt('>iii')] if p47 else list(b.fmt('>ddd'))
                rot = b.fmt('>bb')
            else:
                if name != 'entity_look':
                    mv = [v / 32.0 for v in b.fmt('>bbb')] if p47 else [v / 4096.0 for v in b.fmt('>hhh')]
                if name != 'rel_entity_move':
                    rot = b.fmt('>bb')
            ground = b.fmt('>?')[0]
            if self.is_self(eid):
                self.used_self = eid
                if tp is not None:
                    self.own = tp
                elif mv is not None and self.own is not None:
                    self.own = [self.own[0] + mv[0], self.own[1] + mv[1], self.own[2] + mv[2]]
                if rot is not None:
                    self.set_own_rot(*rot)
                self.own_ground = ground
                self.own_tick(t, mv is not None or tp is not None, rot is not None)
            elif eid in self.ents:
                e = self.ents[eid]
                if tp is not None:
                    e[:] = tp
                    self.emit('X', self.f(t), eid, self.f(tp[0]), self.f(tp[1]), self.f(tp[2]))
                    self.pending_entity = True
                elif mv is not None:
                    e[0] += mv[0]
                    e[1] += mv[1]
                    e[2] += mv[2]
                    self.emit('M', self.f(t), eid, self.f(mv[0]), self.f(mv[1]), self.f(mv[2]))
                    self.pending_entity = True
        elif name == 'entity_velocity':
            eid = b.varint()
            if eid in self.ents:
                # Knockback on another player as this client received it (K lines).
                self.emit('K', self.f(t), eid)
                self.pending_entity = True
        elif name == 'entity_destroy':
            for _ in range(b.varint()):
                eid = b.varint()
                if self.ents.pop(eid, None) is not None:
                    self.emit('D', self.f(t), eid)
        elif name == 'animation':
            eid = b.varint()
            anim = b.fmt('>B')[0]
            if self.is_self(eid) and anim == 0 and self.own is not None and self.own_rot is not None:
                self.swings.append((t, len(self.lines), *self.own, *self.own_rot))
                self.emit('S', self.f(t))
        elif name == 'entity_status':
            eid, status = b.fmt('>ib')
            if status == 2 and eid in self.ents:
                self.hurts.append((t, eid, *self.ents[eid]))
        elif name == 'entity_metadata':
            eid = b.varint()
            if not self.is_self(eid):
                return
            flags = self.read_flags(b)
            if flags is None:
                return
            for bit, on, off in ((0x08, 1, 2), (0x02, 3, 4)):
                if (flags ^ self.own_flags) & bit:
                    self.emit('E', self.f(t), on if flags & bit else off)
            self.own_flags = flags

    def read_flags(self, b):
        """Entity flags byte (metadata index 0), or None if this update lacks it."""
        try:
            if self.proto == 47:
                while True:
                    item = b.fmt('>B')[0]
                    if item == 0x7F:
                        return None
                    idx, typ = item & 0x1F, item >> 5
                    if idx == 0 and typ == 0:
                        return b.fmt('>B')[0]
                    return None  # only index 0 first is handled; other layouts are skipped
            idx = b.fmt('>B')[0]
            if idx == 0xFF:
                return None
            typ = b.varint()
            if idx == 0 and typ == 0:
                return b.fmt('>B')[0]
        except (struct.error, IndexError):
            return None
        return None

    def infer_attacks(self):
        """Insert A lines: own swing -> hurt of a player in front within 4.5 blocks, <= 600 ms later."""
        inserts = {}
        used = set()
        si = 0
        for th, eid, hx, hy, hz in self.hurts:
            best = None
            for s in self.swings:
                ts, line_idx, x, y, z, yaw, pitch = s
                if ts > th or th - ts > 600 or line_idx in used:
                    continue
                dx, dy, dz = hx - x, (hy + 0.9) - (y + 1.62), hz - z
                dist = math.sqrt(dx * dx + dy * dy + dz * dz)
                if dist > 4.5:
                    continue
                bearing = math.degrees(math.atan2(-dx, dz))
                off = abs((bearing - yaw + 180.0) % 360.0 - 180.0)
                if off > 45.0:
                    continue
                if best is None or ts > best[0]:
                    best = (ts, line_idx)
            if best:
                used.add(best[1])
                inserts[best[1]] = (best[0], eid)
        out = []
        for i, line in enumerate(self.lines):
            if i in inserts:
                ts, eid = inserts[i]
                out.append(f'A,{ts:.5f},{eid}')  # 1.9+ order: attack, then its swing
                self.attacks += 1
            out.append(line)
        self.lines = out


def convert(path, out_dir, label):
    try:
        z = zipfile.ZipFile(path)
        meta = json.loads(z.read('metaData.json'))
        info = z.getinfo('recording.tmcpr')
    except (zipfile.BadZipFile, KeyError, ValueError) as e:
        return None, f'unreadable: {e}'
    if info.file_size > MAX_UNCOMPRESSED:
        return None, 'too large'
    proto = meta.get('protocol') or VERSIONS.get(meta.get('mcversion'))
    if proto not in IDS:
        return None, f'unsupported version {meta.get("mcversion")} / {meta.get("protocol")}'
    if (meta.get('fileFormatVersion') or 1) >= 14:
        return None, 'login-phase format not supported'
    c = Converter(proto)
    with z.open(info) as raw:
        data = raw.read(MAX_UNCOMPRESSED + 1)
    i = 0
    n = len(data)
    bad = 0
    while i + 8 <= n:
        t, length = struct.unpack_from('>ii', data, i)
        i += 8
        if length < 0 or i + length > n:
            break
        try:
            c.packet(float(t), data[i:i + length])
        except (struct.error, IndexError):
            bad += 1
        i += length
    if c.self_id is None or c.ticks < 200:
        return None, f'no own movement (ticks {c.ticks}, self {c.self_id})'
    c.infer_attacks()
    header = {'selfId': c.used_self if c.used_self is not None else c.self_id, 'label': label, 'player': Path(path).stem, 'source': 'replaycenter',
              'mcversion': meta.get('mcversion'), 'server': (meta.get('serverName') or '')[:40],
              'rotationGrid': 1.40625, 'positionGrid': 1 / 32 if proto == 47 else 1 / 4096}
    out = Path(out_dir) / (Path(path).stem + '.augrec.gz')
    with gzip.open(out, 'wt', encoding='utf-8') as w:
        w.write('# ' + json.dumps(header, separators=(',', ':')) + '\n')
        w.write('B,0.000,0.1,0,0.6,3.0,1024.0,0,0,20,0,1\n')
        for line in c.lines:
            w.write(line + '\n')
    return out, f'ticks={c.ticks} swings={len(c.swings)} hurts={len(c.hurts)} attacks={c.attacks} bad={bad}'


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('src')
    ap.add_argument('out')
    ap.add_argument('--label', default='legit')
    ap.add_argument('--min-attacks', type=int, default=0)
    args = ap.parse_args()
    Path(args.out).mkdir(parents=True, exist_ok=True)
    src = Path(args.src)
    files = sorted(src.glob('*.mcpr')) if src.is_dir() else [src]
    kept = 0
    for f in files:
        out, msg = convert(f, args.out, args.label)
        if out is not None and args.min_attacks:
            import re
            m = re.search(r'attacks=(\d+)', msg)
            if m and int(m.group(1)) < args.min_attacks:
                out.unlink()
                out = None
                msg += ' (too few attacks, dropped)'
        kept += out is not None
        print(f'{f.name}: {msg}', flush=True)
    print(f'{kept}/{len(files)} converted')


if __name__ == '__main__':
    main()
