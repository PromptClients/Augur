"""Builds the per-profile results table (markdown) from one or more scorecard JSON files.

usage: python results_table.py results/scorecard-seed1337.json results/scorecard-seed9001.json
"""
import json
import sys
from collections import OrderedDict


def main(paths):
    profiles = OrderedDict()
    summaries = []
    for path in paths:
        with open(path, encoding='utf-8') as f:
            card = json.load(f)
        summaries.append((path, card['summary']))
        for run in card['runs']:
            if run['role'] != 'subject':
                continue
            p = profiles.setdefault(run['profile'], {'legit': run['legit'], 'ttf': [], 'first': {}, 'missed': 0,
                                                     'flagged': 0, 'sessions': 0})
            p['sessions'] += 1
            if run['legit']:
                if run.get('alerts', 0) > 0:
                    p['flagged'] += 1
                continue
            if run.get('detected'):
                p['ttf'].append(run['timeToFlag'])
                hit = run.get('expectedHit') or []
                first = min(hit, key=lambda c: run['firstAlert'].get(c, 1e9)) if hit else None
                if first:
                    p['first'][first] = p['first'].get(first, 0) + 1
            else:
                p['missed'] += 1
    out = ['| profile | caught first by | time to flag (all seeds and latencies) |', '|---|---|---|']
    legit = []
    for name, p in profiles.items():
        if p['legit']:
            legit.append('%s (%d/%d flagged)' % (name, p['flagged'], p['sessions']))
            continue
        first = ', '.join(k for k, _ in sorted(p['first'].items(), key=lambda kv: -kv[1])) or '-'
        if p['ttf']:
            rng = '%.1f–%.1f s' % (min(p['ttf']), max(p['ttf']))
        else:
            rng = 'not caught'
        if p['missed']:
            rng += ' (%d missed)' % p['missed']
        out.append('| %s | %s | %s |' % (name, first, rng))
    out.append('')
    out.append('Legit subjects: ' + ', '.join(legit) + '.')
    print('\n'.join(out))
    print()
    for path, s in summaries:
        print('%s: caught %d/%d, within %ss %d/%d, mean %.1f s, max %.1f s, legit flagged %d/%d (%d sub-threshold violations)'
              % (path, s['detected'], s['cheatRuns'], int(s['maxTtfTarget']), s['detectedWithinMaxTtf'], s['cheatRuns'],
                 s['meanTimeToFlag'], s['maxTimeToFlag'], s['falsePositiveSessions'], s['legitSessions'],
                 s['legitViolations']))


if __name__ == '__main__':
    main(sys.argv[1:])
