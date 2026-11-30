"""
Line up Augur's per-tick predictions (telemetry with simulation.trace, from real_clients.py
--sim-trace) with the client's own trace (results/real-clients/<name>.trace) around every
violation, to see what the real client did where the engine disagreed.

  python analyze_real_clients.py [--check Simulation] [--context 6] [--player duel_a]
"""
from __future__ import annotations

import argparse
import json
import re
from pathlib import Path

HARNESS = Path(__file__).resolve().parent
OUT = HARNESS / "results" / "real-clients"
TELEMETRY = HARNESS / "server" / "runtime" / "plugins" / "Augur" / "telemetry.jsonl"
MOVE = re.compile(r"^(\S+) OUT Move pos=true look=\w+ (\S+) (\S+) (\S+)")


def load_jsonl(path: Path) -> list[dict]:
    rows = []
    if path.exists():
        for line in path.open(encoding="utf-8", errors="replace"):
            try:
                rows.append(json.loads(line))
            except json.JSONDecodeError:
                pass
    return rows


def sim_rows(telemetry: list[dict], player: str) -> list[dict]:
    out = []
    for r in telemetry:
        if r.get("player") == player and str(r.get("source", "")).startswith("Simulation"):
            d = r.get("data") or r.get("details") or {}
            if "tick" in d:
                out.append(d)
    return out


def fmt_engine(d: dict) -> str:
    return (f"  aug tick={d.get('tick')} ex={d.get('exempt') or '-':9s} alt={d.get('alt')} sg={int(bool(d.get('startGround')))} "
            f"in={d.get('input'):28s} sv=({d.get('svx'):+.4f},{d.get('svy'):+.4f},{d.get('svz'):+.4f}) "
            f"a=({d.get('ax'):+.4f},{d.get('ay'):+.4f},{d.get('az'):+.4f}) p=({d.get('px'):+.4f},{d.get('py'):+.4f},{d.get('pz'):+.4f}) "
            f"off={d.get('offset'):.5f} g={int(bool(d.get('ground')))}/{int(bool(d.get('predGround')))}")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", default="Simulation")
    ap.add_argument("--context", type=int, default=6)
    ap.add_argument("--player", default="")
    ap.add_argument("--limit", type=int, default=50)
    ap.add_argument("--dir", default="", help="a saved run folder (alerts.jsonl, telemetry.jsonl, <name>.trace)")
    args = ap.parse_args()
    out = Path(args.dir) if args.dir else OUT
    alerts = load_jsonl(out / "alerts.jsonl")
    telemetry = load_jsonl(out / "telemetry.jsonl" if args.dir else TELEMETRY)
    shown = 0
    cache: dict[str, tuple[list[dict], list[str]]] = {}
    for v in alerts:
        if v.get("event") != "violation" or v.get("check") != args.check:
            continue
        player = v["player"]
        if args.player and player != args.player:
            continue
        if player not in cache:
            trace = out / f"{player}.trace"
            cache[player] = (sim_rows(telemetry, player),
                             trace.read_text(encoding="utf-8", errors="replace").splitlines() if trace.exists() else [])
        rows, lines = cache[player]
        d = v.get("details") or {}
        print("=" * 30, player, v["check"], v["type"], json.dumps(d)[:200])
        # engine rows: match the violating tick by actual movement
        idx = None
        for i, r in enumerate(rows):
            if all(abs((r.get(k) or 0.0) - (d.get(k) or 0.0)) < 2e-4 for k in ("ax", "ay", "az")) and r.get("offset", 0) > 0:
                idx = i
        if idx is not None:
            for r in rows[max(0, idx - args.context): idx + 2]:
                print(fmt_engine(r))
            target = rows[idx]
            # client trace: the packet at the same position
            for li, l in enumerate(lines):
                m = MOVE.match(l)
                if m and abs(float(m.group(2)) - target["x"]) < 1e-4 and abs(float(m.group(3)) - target["y"]) < 1e-4 \
                        and abs(float(m.group(4)) - target["z"]) < 1e-4:
                    print("  client trace:")
                    for cl in lines[max(0, li - 4 * args.context): li + 3]:
                        if " OUT Pong " in cl or " IN Ping " in cl:
                            continue
                        print("    " + cl[:240])
                    break
        else:
            print("  (no engine trace row matched)")
        shown += 1
        if shown >= args.limit:
            break
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
