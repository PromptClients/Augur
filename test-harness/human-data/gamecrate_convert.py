# /// script
# dependencies = ["mcap", "mcap-protobuf-support", "protobuf"]
# ///
"""Converts GamingDatasets' "10 hours of Minecraft with world state" MCAP segments into compact
streams for Augur's offline movement replay (dev.augur.tools.GamecrateReplayTest).

The dataset (huggingface.co/datasets/GamingDatasets/minecraft-10hr-mcap-actions, gated, open
evaluation licence: internal inspection and pipeline tests only, no redistribution) records every
client tick of real players (position, rotation, inventory, target) with the input of that tick,
the chunks around the player and every block change, in survival worlds. Download it into
human-data/gamingdatasets/ (git-ignored) with `hf download ... --include "sessions/*/seg-*.mcap"`.

Output: human-data/gamingdatasets/streams/<session>-seg-NNN.bin.gz, big-endian records:
  1 tick:   int tick, long t_ns, double x y z, float yaw pitch, byte dimension (0 overworld,
            1 nether, 2 end, 3 other), byte flags (1 paused, 2 screen open, 4 target entity,
            8 breaking)
  2 action: int tick (the last tick message before it), byte forward, byte strafe, byte flags
            (1 jump, 2 sneak, 4 sprint, 8 attack, 16 use, 32 drop, 64 swap hands), float yaw delta,
            float pitch delta, byte hotbar (-1 none)
  3 chunk:  int tick, int cx, int cz, short sections, then per section: byte y, short palette
            size, palette strings (2-byte length + UTF-8), 4096 unsigned shorts (index y<<8|z<<4|x)
  4 unload: int tick, int cx, int cz
  5 block:  int tick, int x y z, string new state

Run:  uv run human-data/gamecrate_convert.py human-data/gamingdatasets [--jobs 6]
"""
import glob
import gzip
import os
import struct
import sys
from multiprocessing import Pool

DIMS = {'minecraft:overworld': 0, 'minecraft:the_nether': 1, 'minecraft:the_end': 2}


def s16(b):
    return struct.pack('>H', len(b)) + b


def convert(args):
    src, dst = args
    from mcap.reader import make_reader
    from mcap_protobuf.decoder import DecoderFactory
    if os.path.exists(dst) and os.path.getsize(dst) > 0:
        return dst, 'exists'
    tmp = dst + '.tmp'
    counts = {'tick': 0, 'action': 0, 'chunk': 0, 'unload': 0, 'block': 0}
    order_checked = None
    last_tick = 0
    topics = ['minecraft/tick', 'minecraft/action', 'minecraft/chunk', 'minecraft/block']
    with open(src, 'rb') as f, gzip.open(tmp, 'wb', compresslevel=5) as out:
        reader = make_reader(f, decoder_factories=[DecoderFactory()])
        for schema, channel, message, d in reader.iter_decoded_messages(topics=topics, log_time_order=True):
            t = channel.topic
            if t == 'minecraft/tick':
                last_tick = d.client_tick
                flags = (1 if d.paused else 0) | (2 if d.screen else 0) | (4 if d.target_entity else 0) | (8 if d.breaking else 0)
                out.write(struct.pack('>BiqdddffBB', 1, d.client_tick, d.t_ns, d.x, d.y, d.z, d.yaw, d.pitch,
                                      DIMS.get(d.dimension, 3), flags))
                counts['tick'] += 1
            elif t == 'minecraft/action':
                flags = ((1 if d.jump else 0) | (2 if d.sneak else 0) | (4 if d.sprint else 0) | (8 if d.attack else 0)
                         | (16 if d.use else 0) | (32 if d.drop else 0) | (64 if d.swap_hands else 0))
                hotbar = d.hotbar
                out.write(struct.pack('>BibbBffb', 2, last_tick, d.forward, d.strafe, flags, d.yaw_delta, d.pitch_delta,
                                      hotbar))
                counts['action'] += 1
            elif t == 'minecraft/chunk':
                if d.reason == 'unload':
                    out.write(struct.pack('>Biii', 4, d.client_tick, d.x, d.z))
                    counts['unload'] += 1
                    continue
                parts = [struct.pack('>BiiiH', 3, d.client_tick, d.x, d.z, len(d.section))]
                for sec in d.section:
                    idx = sec.indices
                    if len(idx) != 8192:
                        raise ValueError(f'{src}: section index length {len(idx)}')
                    if order_checked is None and sec.y == -4:
                        # Bedrock fills the bottom layer of the lowest section: y<<8|z<<4|x puts it in
                        # entries 0..255; check which byte order makes that true.
                        pal = list(sec.palette)
                        bed = [i for i, p in enumerate(pal) if 'minecraft:bedrock' in p]
                        if bed:
                            le = struct.unpack('<256H', idx[:512])
                            order_checked = sum(1 for v in le if v in bed) / 256.0
                    parts.append(struct.pack('>bH', sec.y, len(sec.palette)))
                    for p in sec.palette:
                        parts.append(s16(p.encode('utf-8')))
                    # Store as big-endian for Java's DataInputStream.
                    vals = struct.unpack('<4096H', idx)
                    parts.append(struct.pack('>4096H', *vals))
                out.write(b''.join(parts))
                counts['chunk'] += 1
            elif t == 'minecraft/block':
                out.write(struct.pack('>Biiii', 5, d.client_tick, d.x, d.y, d.z) + s16(d.new_state.encode('utf-8')))
                counts['block'] += 1
    os.replace(tmp, dst)
    return dst, f'{counts} bedrock-bottom={order_checked}'


def main():
    root = sys.argv[1]
    jobs = int(sys.argv[sys.argv.index('--jobs') + 1]) if '--jobs' in sys.argv else 4
    out_dir = os.path.join(root, 'streams')
    os.makedirs(out_dir, exist_ok=True)
    work = []
    for src in sorted(glob.glob(os.path.join(root, 'sessions', '*', 'seg-*.mcap'))):
        sess = os.path.basename(os.path.dirname(src))[:8]
        seg = os.path.basename(src)[:-5]
        work.append((src, os.path.join(out_dir, f'{sess}-{seg}.bin.gz')))
    if '--one' in sys.argv:
        work = work[:1]
    with Pool(jobs) as pool:
        for dst, info in pool.imap_unordered(convert, work):
            print(os.path.basename(dst), info, flush=True)


if __name__ == '__main__':
    main()
