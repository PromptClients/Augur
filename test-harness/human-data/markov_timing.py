"""Human input timing from the markov-ai/gaming-500-hours Minecraft sessions (CC BY-NC 4.0).

The dataset has raw OS input events (key down/up, mouse button down/up, scroll, cursor moves)
with millisecond timestamps, recorded while people played Minecraft (mostly Lunar Client 1.21.11
practice-server PvP). There are no game packets, rotations or targets, so this script only
measures timing that Augur's statistics need a human baseline for:

  * hotbar key (1-9) or scroll -> next left click, and the reverse (click -> hotbar key);
  * hotbar key -> hotbar key (swap there and back);
  * left -> right and right -> left click gaps (place / break pairs);
  * left-click intervals and the fastest one-second click windows.

Only events while the Minecraft window is the active app count; gaps across focus changes are
dropped. Usage: python -I markov_timing.py <dir with *.events.json> [--json out.json]
"""
import glob
import json
import os
import sys

HOTBAR = {49 + i: i for i in range(9)}  # Windows virtual key codes '1'..'9'


def load(path):
    out = []
    active = False
    with open(path, encoding="utf-8") as f:
        for line in f:
            try:
                e = json.loads(line)
            except ValueError:
                continue
            t = e.get("type")
            if t == "active_app":
                title = (e.get("windowTitle") or "")
                bundle = (e.get("bundleId") or "").lower()
                active = ("minecraft" in title.lower() or "lunar client" in title.lower()
                          or bundle in ("javaw.exe", "java.exe"))
                out.append((e["timestamp"], "focus", active, title))
                continue
            if t in ("app_hidden", "idle"):
                out.append((e["timestamp"], "focus", False, ""))
                active = False
                continue
            if not active:
                continue
            if t == "key" and not e.get("isRepeat") and e.get("isDown"):
                code = e.get("keyCode")
                if code in HOTBAR:
                    out.append((e["timestamp"], "hotbar", HOTBAR[code], None))
            elif t == "click" and e.get("isDown"):
                out.append((e["timestamp"], "L" if e.get("button") == "left" else "R", None, None))
            elif t == "scroll" and (e.get("deltaY") or 0) != 0:
                out.append((e["timestamp"], "scroll", e.get("deltaY"), None))
    out.sort(key=lambda x: x[0])
    return out


def pct(xs, q):
    if not xs:
        return None
    xs = sorted(xs)
    return xs[min(len(xs) - 1, int(q * (len(xs) - 1) + 0.5))]


def frac_below(xs, v):
    return sum(1 for x in xs if x < v) / len(xs) if xs else None


def summary(name, xs):
    if not xs:
        return {"name": name, "n": 0}
    return {"name": name, "n": len(xs), "p01": pct(xs, 0.01), "p05": pct(xs, 0.05), "p25": pct(xs, 0.25),
            "median": pct(xs, 0.5), "min": min(xs), "lt50": frac_below(xs, 50.0), "lt100": frac_below(xs, 100.0)}


def main():
    src = sys.argv[1]
    out_json = sys.argv[sys.argv.index("--json") + 1] if "--json" in sys.argv else None
    key_to_click = []      # hotbar key -> next left click (within 1 s, no other event between)
    scroll_to_click = []
    click_to_key = []      # left click -> next hotbar key (within 1 s)
    key_to_key = []        # hotbar key -> another hotbar key (different slot) within 1 s
    swap_back = []         # key A, key B, key A (same A), time from B to the second A, if a click between
    l_to_r = []
    r_to_l = []
    l_intervals = []
    best_cps = []
    triple = []            # L, hotbar, L  (hit, swap, hit) total span
    sessions = []
    for path in sorted(glob.glob(os.path.join(src, "*.events.json"))):
        ev = load(path)
        meta_path = path.replace(".events.json", ".meta.json")
        title = ""
        if os.path.exists(meta_path):
            title = json.load(open(meta_path, encoding="utf-8")).get("title") or ""
        versions = sorted({x[3] for x in ev if x[1] == "focus" and x[3] and ("1." in x[3] or "Lunar" in x[3])})
        lefts = [x[0] for x in ev if x[1] == "L"]
        n_hot = sum(1 for x in ev if x[1] == "hotbar")
        sessions.append({"id": os.path.basename(path)[:8], "title": title[:60], "clicks": len(lefts),
                         "rights": sum(1 for x in ev if x[1] == "R"), "hotbar": n_hot,
                         "versions": versions[:3]})
        for a, b in zip(ev, ev[1:]):
            if a[1] == "focus" or b[1] == "focus":
                continue
            dt = b[0] - a[0]
            if dt > 1000.0:
                continue
            if a[1] == "hotbar" and b[1] == "L":
                key_to_click.append(dt)
            elif a[1] == "scroll" and b[1] == "L":
                scroll_to_click.append(dt)
            elif a[1] == "L" and b[1] == "hotbar":
                click_to_key.append(dt)
            elif a[1] == "hotbar" and b[1] == "hotbar" and a[2] != b[2]:
                key_to_key.append(dt)
            elif a[1] == "L" and b[1] == "R":
                l_to_r.append(dt)
            elif a[1] == "R" and b[1] == "L":
                r_to_l.append(dt)
            elif a[1] == "L" and b[1] == "L":
                l_intervals.append(dt)
        for i in range(len(ev) - 2):
            a, b, c = ev[i], ev[i + 1], ev[i + 2]
            if a[1] == "L" and b[1] == "hotbar" and c[1] == "L" and c[0] - a[0] < 1000.0:
                triple.append(c[0] - a[0])
        for i in range(len(ev) - 3):
            a, b, c, d = ev[i], ev[i + 1], ev[i + 2], ev[i + 3]
            if (a[1] == "hotbar" and b[1] == "L" and c[1] == "hotbar" and c[2] != a[2]
                    and d[0] - a[0] < 2000.0):
                swap_back.append(c[0] - b[0])
        j = 0
        for i in range(len(lefts)):
            while lefts[i] - lefts[j] > 1000.0:
                j += 1
            best_cps.append(i - j + 1)
    res = {
        "sessions": sessions,
        "hotbar_to_left_click": summary("hotbar key -> left click", key_to_click),
        "scroll_to_left_click": summary("scroll -> left click", scroll_to_click),
        "left_click_to_hotbar": summary("left click -> hotbar key", click_to_key),
        "hotbar_to_hotbar": summary("hotbar key -> other hotbar key", key_to_key),
        "click_then_swap_back": summary("hotbar A, click, hotbar B: click -> B", swap_back),
        "hit_swap_hit_span": summary("left, hotbar, left: total span", triple),
        "left_to_right": summary("left -> right click", l_to_r),
        "right_to_left": summary("right -> left click", r_to_l),
        "left_intervals": summary("left click intervals", l_intervals),
        "max_clicks_in_1s": max(best_cps) if best_cps else 0,
    }
    for k, v in res.items():
        if k == "sessions":
            for s in v:
                print(s)
        else:
            print(k, v)
    if out_json:
        with open(out_json, "w", encoding="utf-8") as f:
            json.dump(res, f, indent=1)


if __name__ == "__main__":
    main()
