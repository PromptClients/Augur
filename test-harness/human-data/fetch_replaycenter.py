"""Fetch real-player replays from the Internet Archive copy of ReplayMod's Replay Center.

The archive (https://archive.org/details/replay_center_archive) holds ~15,000 .mcpr replays that
players uploaded to Replay Center between 2015 and 2021, packed into one tar per year (87 GB).
archive.org serves single members of a tar, so this script never downloads a whole tar: it reads
the item's replay metadata (Metadata/replay_metadata.zip) and the tar listings, picks replays by
version, server, length and the uploader's title and tags, and downloads only those.

The replays are third-party data with no stated license: they stay in human-data/replaycenter/
(git-ignored), are only parsed (never opened with ReplayMod or any other program), and nothing
derived from them that identifies a player is committed.

    python -I fetch_replaycenter.py --select pvp --limit 300
    python -I fetch_replaycenter.py --select hack --limit 150
"""
import argparse
import concurrent.futures
import html
import json
import random
import re
import sys
import time
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path

ITEM = 'https://archive.org/download/replay_center_archive'
UA = {'User-Agent': 'augur-research/1.0 (replay calibration data)'}
OUT = Path(__file__).resolve().parent / 'replaycenter'

PVP = re.compile(r'\b(pvp|duel|duels|uhc|potpvp|combo|sumo|bridge|bedwars|bed wars|skywars|sky wars|hcf|kohi|'
                 r'minemen|kit ?pvp|1v1|2v2|fight|sword|clutch|blitz|survival games|ffa|tryhard|sweat)', re.I)
HACK = re.compile(r'\b(hacker|hackers|hacks|hacking|hax|cheat|cheater|cheating|killaura|kill aura|aimbot|forcefield|'
                  r'reach|anti ?knockback|antikb|autoclick)', re.I)


def get(url, retries=4):
    for attempt in range(retries):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=120) as r:
                return r.read()
        except Exception as e:  # noqa: BLE001 - network errors are retried
            if attempt == retries - 1:
                raise
            print(f'  retry {url}: {e}', file=sys.stderr)
            time.sleep(5 * (attempt + 1))


def metadata():
    """id -> Replay Center metadata row."""
    cache = OUT / 'replay_metadata.zip'
    if not cache.exists():
        cache.write_bytes(get(ITEM + '/Metadata/replay_metadata.zip'))
    rows = {}
    with zipfile.ZipFile(cache) as z:
        for info in z.infolist():
            if info.is_dir() or info.file_size > 5_000_000:
                continue
            try:
                d = json.loads(z.read(info))
            except ValueError:
                continue
            for r in d if isinstance(d, list) else [d]:
                if isinstance(r, dict) and isinstance(r.get('id'), int):
                    rows[r['id']] = r
    return rows


def members():
    """Every .mcpr member of the yearly tars with its size."""
    cache = OUT / 'members.json'
    if cache.exists():
        return json.loads(cache.read_text())
    out = []
    pat = re.compile(r'<a href="//archive.org/download/replay_center_archive/Replays/(\d+)\.tar/([^"]+)">'
                     r'[^<]*</a><td><td>[^<]*<td id="size">(\d+)')
    for year in range(2015, 2022):
        page = get(f'{ITEM}/Replays/{year}.tar/').decode('utf-8', 'replace')
        for y, quoted, size in pat.findall(page):
            name = urllib.parse.unquote(html.unescape(quoted))
            m = re.match(r'(\d+) - ', name)
            if m and name.lower().endswith('.mcpr'):
                out.append({'year': int(y), 'name': name, 'id': int(m.group(1)), 'bytes': int(size)})
    cache.write_text(json.dumps(out))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--select', choices=['pvp', 'hack'], default='pvp')
    ap.add_argument('--versions', default='1.8,1.8.8,1.8.9,1.9.4,1.10.2,1.11,1.11.2,1.12,1.12.1,1.12.2')
    ap.add_argument('--limit', type=int, default=200)
    ap.add_argument('--max-mb', type=float, default=40.0)
    ap.add_argument('--seed', type=int, default=7)
    ap.add_argument('--workers', type=int, default=4)
    args = ap.parse_args()
    OUT.mkdir(exist_ok=True)
    rows = metadata()
    versions = set(args.versions.split(','))
    pool = []
    for m in members():
        r = rows.get(m['id'])
        if not r:
            continue
        md = r.get('metadata') or {}
        text = ' '.join([r.get('name') or '', ' '.join(r.get('tags') or []), r.get('description') or ''])
        if md.get('singleplayer') or md.get('mcversion') not in versions or len(md.get('players') or []) < 2:
            continue
        if m['bytes'] > args.max_mb * 1e6 or (md.get('duration') or 0) < 30_000:
            continue
        if not (PVP if args.select == 'pvp' else HACK).search(text):
            continue
        if args.select == 'pvp' and HACK.search(text):
            continue  # keep the legit set free of replays uploaded as cheating evidence
        pool.append((m, r))
    random.Random(args.seed).shuffle(pool)
    dest = OUT / args.select
    dest.mkdir(exist_ok=True)
    index_path = dest / 'index.json'
    index = json.loads(index_path.read_text()) if index_path.exists() else {}
    chosen = pool[:args.limit]

    def fetch(item):
        m, r = item
        target = dest / f"{m['id']:05d}.mcpr"
        if target.exists():
            return item, True
        url = f"{ITEM}/Replays/{m['year']}.tar/{urllib.parse.quote(m['name'])}"
        try:
            data = get(url)
        except Exception as e:  # noqa: BLE001
            print(f'skip {m["id"]}: {e}', file=sys.stderr)
            return item, False
        if not data.startswith(b'PK'):
            print(f'skip {m["id"]}: not a zip', file=sys.stderr)
            return item, False
        tmp = target.with_suffix('.part')
        tmp.write_bytes(data)
        tmp.replace(target)
        return item, True

    done = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as ex:
        for (m, r), ok in ex.map(fetch, chosen):
            if not ok:
                continue
            md = r.get('metadata') or {}
            index[f"{m['id']:05d}.mcpr"] = {
                'id': m['id'], 'title': r.get('name'), 'tags': r.get('tags'), 'server': md.get('serverName'),
                'mcversion': md.get('mcversion'), 'duration_s': (md.get('duration') or 0) / 1000.0,
                'description': (r.get('description') or '')[:300]}
            done += 1
            if done % 20 == 0:
                index_path.write_text(json.dumps(index, indent=1))
                print(f'{done}/{len(chosen)}', flush=True)
    index_path.write_text(json.dumps(index, indent=1))
    print(f'{done} replays in {dest} (pool {len(pool)})')


if __name__ == '__main__':
    main()
