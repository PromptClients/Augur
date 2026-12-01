"""How often do real PvP players jump-reset? Measured on Replay Center replays (round 11).

Velocity/JumpReset alerts when a player jumps on the very tick knockback is applied in at least
jump-rate (0.8) of 16 consecutive knockbacks taken on the ground. That threshold was a guess; this
measures real players.

ReplayMod 1.0.x replays (most 1.8 PvP uploads) hold two kinds of velocity packet for the recording
player: the server's knockback on the player's real entity id, and ReplayMod's own record of the
player's motion under a fixed fake id, twice per client tick, at 1/8000 b/t. After a knockback
with vertical speed v the motion record reads v, then the motion after that tick's move: (v - 0.08)
* 0.98 without a jump, or exactly (0.42 - 0.08) * 0.98 = 0.3332 when the player jumped on that
tick (the jump replaces the vertical speed). A knockback counts when the player stood on the ground
before it (motion -0.0784), it is a melee knockback (0.2 <= v <= 0.5 up, some horizontal push, v
not within 0.01 of 0.42), and the next motion is one of the two values (anything else: a ceiling, a
step, water, lag; skipped).

    python -I jumpreset_replays.py replaycenter/pvp [--out jumpreset.json]

The replays are only parsed (see mcpr_to_augrec.py); nothing identifying a player is written.
"""
import argparse
import concurrent.futures
import json
import struct
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import mcpr_to_augrec as m  # noqa: E402

WINDOW = 16
JUMP_AFTER = (0.42 - 0.08) * 0.98


def analyse(path):
    try:
        z = zipfile.ZipFile(path)
        meta = json.loads(z.read('metaData.json'))
        info = z.getinfo('recording.tmcpr')
    except (zipfile.BadZipFile, KeyError, ValueError, OSError):
        return None
    if info.file_size > m.MAX_UNCOMPRESSED:
        return None
    proto = meta.get('protocol') or m.VERSIONS.get(meta.get('mcversion'))
    if proto not in m.IDS:
        return None
    ids = {v: k for k, v in m.IDS[proto].items()}
    with z.open(info) as raw:
        data = raw.read(m.MAX_UNCOMPRESSED + 1)
    i, n = 0, len(data)
    self_id = None
    ev = []  # (kind, vx, vy, vz): 'K' server knockback, 'm' ReplayMod's own motion record
    while i + 8 <= n:
        t, length = struct.unpack_from('>ii', data, i)
        i += 8
        if length < 0 or i + length > n:
            break
        try:
            b = m.Buf(data[i:i + length])
            name = ids.get(b.varint())
            if name == 'login':
                self_id = b.fmt('>i')[0]
            elif name == 'entity_velocity':
                eid = b.varint()
                v = tuple(x / 8000.0 for x in b.fmt('>hhh'))
                if eid == m.FAKE_SELF:
                    ev.append(('m',) + v)
                elif eid == self_id:
                    ev.append(('K',) + v)
        except (struct.error, IndexError):
            pass
        i += length
    events = []
    for k, e in enumerate(ev):
        if e[0] != 'K':
            continue
        _, vx, vy, vz = e
        if not 0.2 <= vy <= 0.5 or (vx * vx + vz * vz) ** 0.5 < 0.1 or abs(vy - 0.42) < 0.01:
            continue
        before = [x for x in ev[max(0, k - 3):k] if x[0] == 'm']
        after = [x for x in ev[k + 1:k + 6] if x[0] == 'm']
        if len(before) < 2 or len(after) < 2 or any(abs(x[2] + 0.0784) > 0.002 for x in before[-2:]):
            continue  # not standing on the ground before the hit
        if abs(after[0][2] - vy) > 0.002:
            continue
        nxt = after[1][2]
        if abs(nxt - JUMP_AFTER) < 0.002:
            events.append(1)
        elif abs(nxt - (vy - 0.08) * 0.98) < 0.002:
            events.append(0)
    if not events:
        return None
    best = None
    if len(events) >= WINDOW:
        best = max(sum(events[s:s + WINDOW]) / WINDOW for s in range(len(events) - WINDOW + 1))
    return {'replay': Path(path).stem, 'version': meta.get('mcversion'), 'kb_on_ground': len(events),
            'jump_resets': sum(events), 'rate': round(sum(events) / len(events), 3),
            'max_window_rate': round(best, 3) if best is not None else None}


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('src')
    ap.add_argument('--out', default='')
    ap.add_argument('--workers', type=int, default=6)
    args = ap.parse_args()
    files = sorted(Path(args.src).glob('*.mcpr'))
    rows = []
    with concurrent.futures.ProcessPoolExecutor(max_workers=args.workers) as ex:
        for r in ex.map(analyse, files, chunksize=4):
            if r:
                rows.append(r)
    kb = sum(r['kb_on_ground'] for r in rows)
    jr = sum(r['jump_resets'] for r in rows)
    windows = [r['max_window_rate'] for r in rows if r['max_window_rate'] is not None]
    print(f'replays with clean on-ground knockback: {len(rows)} of {len(files)}; knockbacks {kb}, jump resets {jr} '
          f'({jr / max(kb, 1):.1%})')
    print(f'players with 16+ such knockbacks: {len(windows)}; best 16-window rate: max {max(windows, default=0):.3f}, '
          f'>= 0.5 in {sum(w >= 0.5 for w in windows)}, >= 0.8 in {sum(w >= 0.8 for w in windows)}')
    top = sorted(rows, key=lambda r: -(r['max_window_rate'] or 0))[:10]
    for r in top:
        print(f"  {r['version']:7s} kb {r['kb_on_ground']:4d} resets {r['jump_resets']:4d} rate {r['rate']:.2f} best16 {r['max_window_rate']}")
    if args.out:
        Path(args.out).write_text(json.dumps({'rows': rows, 'knockbacks': kb, 'jump_resets': jr}, indent=1))


if __name__ == '__main__':
    main()
