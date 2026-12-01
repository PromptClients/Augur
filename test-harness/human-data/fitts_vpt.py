"""
Fitts's law in real players' inventory clicks (OpenAI VPT contractor recordings, raw/*.jsonl).

A server sees an inventory click as a slot id and an arrival time. A hand needs longer to reach a slot
further away (Fitts: T = a + b * log2(D/W + 1)); a stealer or cleaner that waits a fixed or random
delay between clicks does not. This script measures what real hands do, as the server would see it:
each GUI click is snapped to the nearest slot centre of the common 176-pixel screens (player
inventory, crafting table, furnace, three-row chest: their inventory parts share positions) and paired
with the previous click on a different slot in the same screen session.

VPT records at 1280x720 with GUI scale 2 (checked per episode in the -options.json), the cursor in
window pixels and real-time milliseconds per 20 Hz tick, so intervals have 50 ms resolution, like the
server's tick-grained arrival times.

  python -I human-data/fitts_vpt.py [--limit N] [--out human-data/fitts-vpt.json]
"""
from __future__ import annotations

import argparse
import glob
import json
import math
import statistics
from pathlib import Path

HERE = Path(__file__).resolve().parent
W = 16.0  # slot size in GUI pixels (the target width)
MAX_T = 1500  # ms: longer gaps are pauses (reading, deciding), not a movement


def slot_centres() -> list[tuple[float, float]]:
    """Slot centres (GUI-local pixels) of the 176x166 screens whose inventory parts coincide."""
    c = set()
    for row in range(3):
        for col in range(9):
            c.add((8 + col * 18 + 8, 84 + row * 18 + 8))
    for col in range(9):
        c.add((8 + col * 18 + 8, 142 + 8))
    for i in range(4):  # inventory: armour, 2x2 crafting
        c.add((8 + 8, 8 + i * 18 + 8))
    for row in range(2):
        for col in range(2):
            c.add((98 + col * 18 + 8, 18 + row * 18 + 8))
    c.add((154 + 8, 28 + 8))  # inventory crafting result
    c.add((77 + 8, 62 + 8))  # offhand
    for row in range(3):  # crafting table grid + result
        for col in range(3):
            c.add((30 + col * 18 + 8, 17 + row * 18 + 8))
    c.add((124 + 8, 35 + 8))
    c.update({(56 + 8, 17 + 8), (56 + 8, 53 + 8), (116 + 8, 35 + 8)})  # furnace
    for row in range(3):  # three-row chest (its top edge is one pixel higher, same absolute rows)
        for col in range(9):
            c.add((8 + col * 18 + 8, 18 + row * 18 + 8 - 1))
    return sorted(c)


CENTRES = slot_centres()


def snap(x: float, y: float, scale: int, width: int, height: int):
    gx = x / scale - (width / scale - 176) / 2
    gy = y / scale - (height / scale - 166) / 2
    best, bd = None, 1e9
    for cx, cy in CENTRES:
        d = (gx - cx) ** 2 + (gy - cy) ** 2
        if d < bd:
            best, bd = (cx, cy), d
    return best if bd <= 9.0 ** 2 else None


def episode_pairs(path: str) -> list[tuple[float, float, int]]:
    opts = path[:-len(".jsonl")] + "-options.json"
    try:
        o = json.loads(Path(opts).read_text(encoding="utf-8"))
        scale, width, height = int(o.get("guiScale", 2)), int(o.get("windowWidth", 1280)), int(o.get("windowHeight", 720))
    except (OSError, ValueError):
        scale, width, height = 2, 1280, 720
    if scale == 0:
        scale = max(1, min(width // 320, height // 240))
    pairs = []
    prev = None  # (slot centre, ms)
    gui = False
    for line in open(path, encoding="utf-8", errors="replace"):
        line = line.strip()
        if not line:
            continue
        try:
            r = json.loads(line)
        except ValueError:
            continue
        if not r.get("isGuiOpen"):
            gui, prev = False, None
            continue
        if not gui:
            gui, prev = True, None
        m = r.get("mouse") or {}
        if not (m.get("newButtons") or []):
            continue
        s = snap(m.get("x", 0.0), m.get("y", 0.0), scale, width, height)
        ms = r.get("milli")
        if s is None or ms is None:
            continue
        if prev is not None and s != prev[0]:
            t = ms - prev[1]
            if 0 < t <= MAX_T:
                d = math.dist(s, prev[0])
                pairs.append((d, t, 1 if (m.get("newButtons") or [0])[0] == 1 else 0))
        prev = (s, ms)
    return pairs


def ols(xs: list[float], ys: list[float]) -> tuple[float, float, float]:
    mx, my = statistics.fmean(xs), statistics.fmean(ys)
    sxx = sum((x - mx) ** 2 for x in xs)
    if sxx == 0:
        return float("nan"), my, float("nan")
    b = sum((x - mx) * (y - my) for x, y in zip(xs, ys)) / sxx
    a = my - b * mx
    res = [y - a - b * x for x, y in zip(xs, ys)]
    se = math.sqrt(sum(r * r for r in res) / max(1, len(xs) - 2) / sxx)
    return b, a, se


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--out", default=str(HERE / "fitts-vpt.json"))
    args = ap.parse_args()
    files = sorted(glob.glob(str(HERE / "raw" / "*.jsonl")))
    if args.limit:
        files = files[:args.limit]
    allp, per, seqs = [], [], []
    for f in files:
        p = episode_pairs(f)
        allp += p
        if len(p) >= 10:
            ids = [math.log2(d / W + 1) for d, _, _ in p]
            b, a, se = ols(ids, [t for _, t, _ in p])
            per.append({"episode": Path(f).stem, "pairs": len(p), "slope_ms_per_bit": b, "se": se, "intercept": a})
        seqs.append({"episode": Path(f).stem, "player": Path(f).stem.split("-")[0].split("__")[-1] + "-" + "-".join(Path(f).stem.split("-")[1:3]),
                     "pairs": [[round(d, 2), t, k] for d, t, k in p]})
    ids = [math.log2(d / W + 1) for d, _, _ in allp]
    ts = [t for _, t, _ in allp]
    b, a, se = ols(ids, ts)
    print(f"{len(files)} episodes, {len(allp)} click pairs on different slots; pooled slope {b:.1f} ms/bit "
          f"(se {se:.1f}), intercept {a:.0f} ms")
    bins = [(0, 1.3), (1.3, 2.0), (2.0, 2.6), (2.6, 3.2), (3.2, 9)]
    for lo, hi in bins:
        sel = sorted(t for i, t in zip(ids, ts) if lo <= i < hi)
        if sel:
            q = lambda f: sel[min(len(sel) - 1, int(f * len(sel)))]  # noqa: E731
            print(f"  ID {lo:.1f}-{hi:.1f}: n {len(sel):5d}  p10 {q(.1):4.0f}  median {q(.5):4.0f}  p90 {q(.9):4.0f} ms")
    slopes = sorted(e["slope_ms_per_bit"] for e in per if not math.isnan(e["slope_ms_per_bit"]))
    if slopes:
        print(f"per episode (>=10 pairs, {len(slopes)}): slope p5 {slopes[int(.05 * len(slopes))]:.0f}, "
              f"p25 {slopes[int(.25 * len(slopes))]:.0f}, median {slopes[len(slopes) // 2]:.0f}, min {slopes[0]:.0f}")
    Path(args.out).write_text(json.dumps({"episodes": per, "sequences": seqs}), encoding="utf-8")
    print("wrote", args.out)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
