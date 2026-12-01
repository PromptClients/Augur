# /// script
# dependencies = ["mcap", "mcap-protobuf-support", "protobuf"]
# ///
"""Per-tick CSVs in the VPT layout (extract_vpt.py) from the GamingDatasets streams
(gamecrate_convert.py), so HumanReplayTest and the other human replays can read them.

Columns: tick, yaw, pitch, dx, dy (here the tick's yaw and pitch deltas from the mouse), attack,
use, newAttack, newUse, gui, W, S, A, D, space, shift, ctrl, x, y, z, hotbar, placed (0), dealt (0),
inventory (0), millis. manifest.json carries each session's real mouse sensitivity from its
recorded game options.

Run:  uv run human-data/gamecrate_to_ticks.py human-data/gamingdatasets human-data/gamingdatasets/ticks
"""
import csv
import glob
import gzip
import json
import os
import struct
import sys


def sensitivity(session_dir):
    from mcap.reader import make_reader
    from mcap_protobuf.decoder import DecoderFactory
    for seg in sorted(glob.glob(os.path.join(session_dir, 'seg-*.mcap'))):
        with open(seg, 'rb') as f:
            r = make_reader(f, decoder_factories=[DecoderFactory()])
            for _, _, _, d in r.iter_decoded_messages(topics=['minecraft/options']):
                v = getattr(d, 'sensitivity', None)
                if v:
                    return float(v)
    return None


def read_string(f):
    (n,) = struct.unpack('>H', f.read(2))
    return f.read(n).decode('utf-8')


def main():
    root, out = sys.argv[1], sys.argv[2]
    os.makedirs(out, exist_ok=True)
    manifest = []
    for sess_dir in sorted(glob.glob(os.path.join(root, 'sessions', '*'))):
        sess = os.path.basename(sess_dir)[:8]
        sens = sensitivity(sess_dir)
        episode = f'gc__{sess}'
        rows = 0
        with open(os.path.join(out, episode + '.csv'), 'w', newline='') as g:
            w = csv.writer(g)
            for stream in sorted(glob.glob(os.path.join(root, 'streams', f'{sess}-seg-*.bin.gz'))):
                pending = None
                prev_attack = prev_use = False
                with gzip.open(stream, 'rb') as f:
                    while True:
                        b = f.read(1)
                        if not b:
                            break
                        t = b[0]
                        if t == 1:
                            tick, tns, x, y, z, yaw, pitch, dim, flags = struct.unpack('>iqdddffBB', f.read(46))
                            pending = (tick, tns, x, y, z, yaw, pitch, flags)
                        elif t == 2:
                            tick, fwd, strafe, af, ydel, pdel, hotbar = struct.unpack('>ibbBffb', f.read(16))
                            if pending is None or pending[0] != tick:
                                continue
                            _, tns, x, y, z, yaw, pitch, flags = pending
                            pending = None
                            if flags & 1:
                                continue
                            attack = bool(af & 8)
                            use = bool(af & 16)
                            w.writerow([tick, yaw, pitch, ydel, pdel, int(attack), int(use), int(attack and not prev_attack),
                                        int(use and not prev_use), int(bool(flags & 2)), int(fwd > 0), int(fwd < 0),
                                        int(strafe > 0), int(strafe < 0), int(bool(af & 1)), int(bool(af & 2)),
                                        int(bool(af & 4)), x, y, z, hotbar, 0, 0, 0, tns // 1_000_000])
                            prev_attack, prev_use = attack, use
                            rows += 1
                        elif t == 3:
                            tick, cx, cz, n = struct.unpack('>iiiH', f.read(14))
                            for _ in range(n):
                                f.read(1)
                                (pal,) = struct.unpack('>H', f.read(2))
                                for _ in range(pal):
                                    read_string(f)
                                f.read(8192)
                        elif t == 4:
                            f.read(12)
                        elif t == 5:
                            f.read(16)
                            read_string(f)
                        else:
                            raise ValueError(f'bad record {t} in {stream}')
        manifest.append({'episode': episode, 'sensitivity': sens, 'rawMouseInput': None, 'task': 'survival',
                         'ticks': rows, 'placed': 0})
        print(episode, sens, rows, flush=True)
    json.dump(manifest, open(os.path.join(out, 'manifest.json'), 'w'), indent=1)


if __name__ == '__main__':
    main()
