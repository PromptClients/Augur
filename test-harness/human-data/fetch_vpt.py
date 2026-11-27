"""Download a sample of OpenAI VPT contractor recordings (action .jsonl + -options.json, no video).

Real players recorded at 20 Hz: raw mouse counts, keys, and the client's own yaw/pitch per tick.
One episode per distinct player id, from the "diamond pickaxe" (10.x) and "early game" (7.x)
indexes. Data only: nothing downloaded is executed.

usage: python -I fetch_vpt.py <index-dir> <out-dir> <episodes-per-index>
       (index files: https://openaipublic.blob.core.windows.net/minecraft-rl/snapshots/all_10xx_Jun_29.json
        and all_7xx_Apr_6.json, saved into <index-dir>)
"""
import json, os, random, sys, urllib.request
idx_dir, out_dir, per_index = sys.argv[1], sys.argv[2], int(sys.argv[3])
random.seed(7)
def get(url, path):
    if os.path.exists(path) and os.path.getsize(path) > 0:
        return True
    try:
        req = urllib.request.Request(url, headers={'User-Agent': 'dataset-fetch'})
        with urllib.request.urlopen(req, timeout=120) as r, open(path + '.part', 'wb') as f:
            f.write(r.read())
        os.replace(path + '.part', path)
        return True
    except Exception as e:
        print('fail', url, e, flush=True)
        return False
for name in ['all_10xx_Jun_29', 'all_7xx_Apr_6']:
    d = json.load(open(os.path.join(idx_dir, name + '.json')))
    by_player = {}
    for rel in d['relpaths']:
        base = rel.rsplit('/', 1)[1]
        pid = '-'.join(base.split('-')[:4])  # e.g. bumpy-pumpkin-dunker-5c7c23a408bf
        by_player.setdefault(pid, []).append(rel)
    players = sorted(by_player)
    random.shuffle(players)
    got = 0
    for pid in players:
        if got >= per_index:
            break
        rel = random.choice(by_player[pid])
        stem = rel[:-4]
        local = os.path.join(out_dir, name.split('_')[1] + '__' + stem.rsplit('/', 1)[1])
        if get(d['basedir'] + stem + '.jsonl', local + '.jsonl'):
            get(d['basedir'] + stem + '-options.json', local + '-options.json')
            got += 1
            print(name, got, pid, os.path.getsize(local + '.jsonl'), flush=True)
