"""
Runs several third-party client specs one after another, each in its own fresh Windows Sandbox VM
(run_in_sandbox.py), and prints one line per client at the end: detection (first alert, seconds
after the module was switched on) and the sandbox monitor's verdict.

  python client/sandbox/run_batch.py thirdparty/a.json thirdparty/b.json --duration 240

Specs whose clients all have "opponent": false also get two vanilla wanderers, so every run has a
vanilla baseline for the monitor.
"""
from __future__ import annotations

import argparse
import json
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
HARNESS = HERE.parent.parent


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("specs", nargs="+")
    p.add_argument("--duration", type=int, default=240)
    p.add_argument("--memory-mb", type=int, default=20480)
    p.add_argument("--scenario", default="", help="vanilla clients beside the spec (default: wander for specs "
                   "without opponents, else none); e.g. loot, scale")
    args = p.parse_args()
    # Scenario names may hold non-ASCII text (module names in Chinese, round 16).
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(errors="replace")
    rows = []
    for spec in args.specs:
        clients = json.loads((HARNESS / spec).read_text(encoding="utf-8"))["clients"]
        scenario = args.scenario or ("wander" if all(c.get("opponent", True) is False for c in clients) else "none")
        before = {d.name for d in (HARNESS / "results").glob("sandbox-*")}
        t0 = time.time()
        print(f"=== {spec} (scenario {scenario})", flush=True)
        subprocess.run([sys.executable, str(HERE / "run_in_sandbox.py"), "--memory-mb", str(args.memory_mb), "--",
                        "--scenario", scenario, "--duration", str(args.duration), "--third-party", spec],
                       cwd=HARNESS)
        new = sorted({d.name for d in (HARNESS / "results").glob("sandbox-*")} - before)
        if not new:
            print(f"    no results for {spec}", flush=True)
            continue
        run = HARNESS / "results" / new[-1]
        summary = run / "real-clients" / "summary.json"
        report = run / "report.json"
        s = json.loads(summary.read_text(encoding="utf-8")) if summary.exists() else {}
        r = json.loads(report.read_text(encoding="utf-8")).get("clients", {}) if report.exists() else {}
        for name, row in s.items():
            rows.append((spec, run.name, name, row.get("legit"), row.get("alerted") if row.get("joined", True) else "NOT JOINED", row.get("first_alert_check"),
                         row.get("seconds_to_alert"), r.get(name, {}).get("verdict"), row.get("scenario")))
        print(f"    done in {time.time() - t0:.0f}s: {run}", flush=True)
    print("\nspec | client | legit | alerted | first alert | seconds | sandbox verdict | scenario")
    for row in rows:
        print(" | ".join(str(x) for x in row))
    (HARNESS / "results" / f"sandbox-batch-{time.strftime('%Y%m%d-%H%M%S')}.json").write_text(
        json.dumps(rows, indent=1), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
