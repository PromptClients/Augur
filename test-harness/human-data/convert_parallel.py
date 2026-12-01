"""Converts a folder of .mcpr replays with mcpr_to_augrec.convert in parallel, skipping replays that
already have a journal. Same filters as mcpr_to_augrec.py (--min-attacks drops replays with fewer
inferred attacks).

    python -I convert_parallel.py replaycenter/pvp replay-journals/pvp --min-attacks 10 --workers 3
"""
import argparse
import concurrent.futures
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import mcpr_to_augrec as m  # noqa: E402


def one(args):
    src, out, label, min_attacks = args
    target = Path(out) / (Path(src).stem + '.augrec.gz')
    if target.exists():
        return 'kept', Path(src).name
    path, msg = m.convert(src, out, label)
    if path is not None and min_attacks:
        a = re.search(r'attacks=(\d+)', msg)
        if a and int(a.group(1)) < min_attacks:
            path.unlink()
            path = None
    return ('converted' if path is not None else 'skipped'), f'{Path(src).name}: {msg}'


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('src')
    ap.add_argument('out')
    ap.add_argument('--label', default='legit')
    ap.add_argument('--min-attacks', type=int, default=0)
    ap.add_argument('--workers', type=int, default=3)
    a = ap.parse_args()
    Path(a.out).mkdir(parents=True, exist_ok=True)
    files = sorted(Path(a.src).glob('*.mcpr'))
    counts = {}
    with concurrent.futures.ProcessPoolExecutor(max_workers=a.workers) as ex:
        for kind, msg in ex.map(one, [(str(f), a.out, a.label, a.min_attacks) for f in files], chunksize=8):
            counts[kind] = counts.get(kind, 0) + 1
    print(counts, flush=True)


if __name__ == '__main__':
    main()
