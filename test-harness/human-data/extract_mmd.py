"""Left-button press times from the Minecraft Mouse Dynamics dataset (Siddiqui, Dave, Seliya 2021:
40 real players, about 19 minutes of Minecraft each, mouse events with sub-millisecond time stamps).
Input for HumanClickReplayTest.

Download (about 61 MB, data only, nothing is executed):
  curl -L -o 40raw.zip https://raw.githubusercontent.com/NyleSiddiqui/Minecraft-Mouse-Dynamics-Dataset/master/40raw.zip
  unzip 40raw.zip -d x40        (masterTrain.csv, masterVal.csv, masterTest.csv)

usage: python -I extract_mmd.py <dir with the three csv files> <out-dir>

Columns of the source: index, Timestamp (unix seconds), X, Y, Button Pressed, Time, ..., Subject ID.
Button codes: 0 left press, 5 left release, 2 right press, 6 right release, 3/4 wheel, -1 move.
The three files split each player's session into consecutive parts, so the parts are merged and
sorted by time. Output: one file per player, one press time (seconds since the first event) per line.
"""
import csv, os, sys, collections

src, out = sys.argv[1], sys.argv[2]
os.makedirs(out, exist_ok=True)
presses = collections.defaultdict(list)
first = {}
for name in ('masterTrain.csv', 'masterVal.csv', 'masterTest.csv'):
    path = os.path.join(src, name)
    if not os.path.exists(path):
        continue
    with open(path, newline='') as f:
        r = csv.reader(f)
        next(r)
        for row in r:
            user, t = row[11], float(row[1])
            first[user] = min(first.get(user, t), t)
            if row[4] == '0':
                presses[user].append(t)
for user in sorted(presses, key=int):
    ts = sorted(presses[user])
    with open(os.path.join(out, 'player%02d.txt' % int(user)), 'w') as g:
        for t in ts:
            g.write('%.6f\n' % (t - first[user]))
    print('player', user, 'presses', len(ts))
