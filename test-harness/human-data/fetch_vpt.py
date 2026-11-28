"""Download a sample of OpenAI VPT contractor recordings (action .jsonl + -options.json, no video).

Real players recorded at 20 Hz: raw mouse counts, keys, GUI state, the client's own yaw/pitch,
position and cumulative statistics (blocks placed, damage dealt) per tick. One episode segment per
distinct player id and index. Data only: nothing downloaded is executed.

usage: python -I fetch_vpt.py <index-dir> <out-dir> <index>=<count> [<index>=<count> ...]

Index files live at https://openaipublic.blob.core.windows.net/minecraft-rl/snapshots/<index>.json:
  all_6xx_Jun_29   early game, first recorder versions
  all_7xx_Apr_6    early game (first 30 minutes of a world)
  all_8xx_Jun_29   build a house from scratch (10 minutes)
  all_9xx_Jun_29   build a house from random starting materials (10 minutes)
  all_10xx_Jun_29  obtain a diamond pickaxe (20 minutes)
The BASALT indexes (find-cave, waterfall, ...) are stripped of rotation, position and statistics,
so they are not useful here.
"""
import json, os, random, sys, urllib.request
from concurrent.futures import ThreadPoolExecutor

idx_dir, out_dir = sys.argv[1], sys.argv[2]
wanted = [(a.split('=')[0], int(a.split('=')[1])) for a in sys.argv[3:]]
os.makedirs(out_dir, exist_ok=True)


def get(url, path):
    if os.path.exists(path) and os.path.getsize(path) > 0:
        return True
    try:
        req = urllib.request.Request(url, headers={'User-Agent': 'dataset-fetch'})
        with urllib.request.urlopen(req, timeout=180) as r, open(path + '.part', 'wb') as f:
            f.write(r.read())
        os.replace(path + '.part', path)
        return True
    except Exception as e:
        print('fail', url, e, flush=True)
        return False


def fetch_one(job):
    name, basedir, stem = job
    local = os.path.join(out_dir, name.split('_')[1] + '__' + stem.rsplit('/', 1)[1])
    if get(basedir + stem + '.jsonl', local + '.jsonl'):
        get(basedir + stem + '-options.json', local + '-options.json')
        return local
    return None


for name, count in wanted:
    d = json.load(open(os.path.join(idx_dir, name + '.json')))
    rng = random.Random(name)  # str seeds are stable across runs
    by_player = {}
    for rel in d['relpaths']:
        base = rel.rsplit('/', 1)[1]
        pid = '-'.join(base.split('-')[:-2])  # alias + machine hash, without date and time
        by_player.setdefault(pid, []).append(rel)
    players = sorted(by_player)
    rng.shuffle(players)
    jobs = [(name, d['basedir'], rng.choice(by_player[p])[:-4]) for p in players[:count]]
    with ThreadPoolExecutor(6) as ex:
        done = [p for p in ex.map(fetch_one, jobs) if p]
    print(name, 'segments', len(done), 'of', len(jobs), flush=True)
