"""Compact per-tick streams from VPT action files: one CSV per episode plus manifest.json
(episode, real mouseSensitivity, rawMouseInput, ticks). Input for HumanReplayTest.

usage: python -I extract_vpt.py <download-dir> <out-dir>

Columns: tick,yaw,pitch,dx,dy,attack,use,newAttack,newUse,gui,fwd,back,left,right,jump,sneak,sprint,x,y,z,hotbar"""
import csv, glob, json, os, sys
src, out = sys.argv[1], sys.argv[2]
os.makedirs(out, exist_ok=True)
manifest = []
for path in sorted(glob.glob(os.path.join(src, '*.jsonl'))):
    stem = os.path.basename(path)[:-6]
    opt_path = os.path.join(src, stem + '-options.json')
    sens = raw = None
    if os.path.exists(opt_path):
        try:
            o = json.load(open(opt_path))
            sens = float(o.get('mouseSensitivity')) if o.get('mouseSensitivity') is not None else None
            raw = o.get('rawMouseInput')
        except Exception:
            pass
    rows = 0
    with open(path, 'r', encoding='utf-8', errors='replace') as f, open(os.path.join(out, stem + '.csv'), 'w', newline='') as g:
        w = csv.writer(g)
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                a = json.loads(line)
            except Exception:
                continue
            m = a.get('mouse', {}); k = a.get('keyboard', {})
            keys = set(k.get('keys', []))
            b = m.get('buttons', []) or []; nb = m.get('newButtons', []) or []
            w.writerow([a.get('tick'), a.get('yaw'), a.get('pitch'), m.get('dx'), m.get('dy'),
                        int(0 in b), int(1 in b), int(0 in nb), int(1 in nb), int(bool(a.get('isGuiOpen'))),
                        int('key.keyboard.w' in keys), int('key.keyboard.s' in keys), int('key.keyboard.a' in keys),
                        int('key.keyboard.d' in keys), int('key.keyboard.space' in keys),
                        int('key.keyboard.left.shift' in keys), int('key.keyboard.left.control' in keys),
                        a.get('xpos'), a.get('ypos'), a.get('zpos'), a.get('hotbar')])
            rows += 1
    manifest.append({'episode': stem, 'sensitivity': sens, 'rawMouseInput': raw, 'ticks': rows})
    print(stem, sens, raw, rows, flush=True)
json.dump(manifest, open(os.path.join(out, 'manifest.json'), 'w'), indent=1)
