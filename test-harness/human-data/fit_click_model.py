"""Fit a human click-timing model to the real clicking bursts of the Minecraft Mouse Dynamics
dataset and write synthetic *sustained* click streams from it (for HumanClickReplayTest).

The recorded players never click more than about 30 times without a pause, but PvP players click
for many seconds. This script measures, per burst (12+ presses, all gaps under 250 ms), the spread
(coefficient of variation), the lag-1 autocorrelation of intervals and the drift between the two
halves, then fits an AR(1)-tempo + white-noise model to the measured ranges and generates
pause-free combos at PvP tempos (10-16 CPS). That is the worst case for an "is it too consistent"
check: no hesitations, no double clicks.

Players' tempo also shifts between bursts. For players with 3+ bursts, the excess of the
between-burst tempo spread over what independent intervals would give is measured and each
synthetic player draws one of the measured excess values (0 where there was no excess); every combo
then gets its own tempo with that spread.

usage: python -I fit_click_model.py <clicks-dir from extract_mmd.py> <out-dir> [streams]
"""
import glob, math, os, random, statistics as st, sys

src, out = sys.argv[1], sys.argv[2]
n_streams = int(sys.argv[3]) if len(sys.argv) > 3 else 40
os.makedirs(out, exist_ok=True)


def ac1(x):
    m = st.mean(x)
    v = sum((a - m) ** 2 for a in x)
    return sum((x[i] - m) * (x[i + 1] - m) for i in range(len(x) - 1)) / v if v > 0 else 0.0


def drift_z(x):
    h = len(x) // 2
    return (st.mean(x[h:]) - st.mean(x[:h])) / (st.pstdev(x) * math.sqrt(2.0 / h) + 1e-12)


bursts = []
excess = []
for path in sorted(glob.glob(os.path.join(src, '*.txt'))):
    ts = [float(l) for l in open(path) if l.strip()]
    cur = [ts[0]] if ts else []
    for a, b in zip(ts, ts[1:]):
        if b - a < 0.25:
            cur.append(b)
        else:
            if len(cur) >= 12:
                bursts.append(cur)
            cur = [b]
    if len(cur) >= 12:
        bursts.append(cur)
    # between-burst tempo spread (bursts of 8+) against the independent-interval expectation
    mine, cur = [], [ts[0]] if ts else []
    for a, b in zip(ts, ts[1:]):
        if b - a < 0.25:
            cur.append(b)
        else:
            if len(cur) >= 8:
                mine.append(cur)
            cur = [b]
    if len(cur) >= 8:
        mine.append(cur)
    if len(mine) >= 3:
        ds = [[y - x for x, y in zip(b, b[1:])] for b in mine]
        means = [st.mean(d) for d in ds]
        m = st.mean(means)
        between = st.pstdev(means) / m
        iid = math.sqrt(st.mean([st.pvariance(d) / len(d) for d in ds])) / m
        excess.append(math.sqrt(max(0.0, between * between - iid * iid)))
stats = []
for b in bursts:
    d = [y - x for x, y in zip(b, b[1:])]
    stats.append((st.pstdev(d) / st.mean(d), ac1(d), drift_z(d), len(d), st.mean(d)))
cvs = sorted(s[0] for s in stats)
acs = sorted(s[1] for s in stats)
print('bursts', len(stats), 'intervals', sum(s[3] for s in stats))
print('CV  min %.3f median %.3f max %.3f' % (cvs[0], st.median(cvs), cvs[-1]))
print('ac1 min %.2f median %.2f max %.2f' % (acs[0], st.median(acs), acs[-1]))
print('|drift z| mean %.2f (independent intervals: about 0.8)' % st.mean(abs(s[2]) for s in stats))
print('between-burst tempo excess per player', ['%.3f' % e for e in excess])


def simulate(rng, n, cv, rho):
    """Intervals (relative to a tempo of 1) with total CV cv and lag-1 autocorrelation about rho:
    an AR(1) tempo (phi 0.9) carries the correlated share, white noise the rest."""
    phi = 0.9
    share = max(0.0, min(0.95, rho / phi))
    var_m = share * cv * cv
    var_e = (1.0 - share) * cv * cv
    sd_eta = math.sqrt(var_m * (1 - phi * phi))
    m = rng.gauss(0.0, math.sqrt(var_m))
    xs = []
    for _ in range(n):
        m = phi * m + rng.gauss(0.0, sd_eta)
        xs.append(max(0.2, 1.0 + m + rng.gauss(0.0, math.sqrt(var_e))))
    return xs


rng = random.Random(23)
# Check the model reproduces the measured statistics at the measured burst lengths.
sim = [simulate(rng, s[3], s[0], max(0.0, s[1])) for s in stats]
print('model check: ac1 median %.2f, |drift z| mean %.2f' % (st.median(ac1(x) for x in sim),
                                                             st.mean(abs(drift_z(x)) for x in sim)))
for k in range(n_streams):
    cv = rng.choice(stats)[0]
    rho = max(0.0, rng.choice(stats)[1])
    shift = rng.choice(excess) if excess else 0.0
    cps = rng.uniform(10.0, 16.0)
    now = 0.0
    times = []
    while now < 600.0:
        combo = rng.randint(60, 160)  # 4-16 s of continuous clicking
        combo_cps = cps / max(0.5, 1.0 + rng.gauss(0.0, shift))
        for x in simulate(rng, combo, cv, rho):
            times.append(now)
            now += x / combo_cps
        now += rng.uniform(1.0, 3.0)
    with open(os.path.join(out, 'model%02d.txt' % k), 'w') as g:
        g.write('\n'.join('%.6f' % t for t in times) + '\n')
print('wrote', n_streams, 'sustained streams to', out)
