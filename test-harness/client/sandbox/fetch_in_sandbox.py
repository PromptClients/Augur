"""
Downloads third-party client jars inside Windows Sandbox and brings back only sealed vaults
(client/vault.py), so a plain client jar never exists on the host: no antivirus quarantine mid-round,
nothing on the host that a launcher or mod loader could pick up.

  # pin a GitHub release asset (reads the release's metadata only: size and SHA-256 digest)
  python client/sandbox/fetch_in_sandbox.py --manifest thirdparty/fetch-r14.json \\
      --pin OWNER/REPO TAG ASSET client/thirdparty/jars/name.jar --license GPL-3.0 --note "why"
  # download everything pinned in the manifest that has no vault yet
  python client/sandbox/fetch_in_sandbox.py --manifest thirdparty/fetch-r14.json

The fetch VM gets a network adapter (it is the only sandbox that does) and runs nothing it downloads:
inside_fetch.ps1 switches Defender's real-time, behaviour and cloud protection off inside the VM (no
sample uploads), vault.py downloads each pinned file from release hosts only, checks its size and
SHA-256 against the pin, and writes the sealed copy to the results folder; Defender then scans each
plain file once with remediation disabled, and its verdict is kept (results/fetch-<run>/) as one
more lead for the audit, next to client/jar_audit.py and the behaviour monitor of run_in_sandbox.py.
On the host each vault is decrypted in memory and checked against the pin again before it is filed
next to the path the client specs name (x.jar -> x.jar.vault).
"""
from __future__ import annotations

import argparse
import json
import shutil
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
HARNESS = HERE.parent.parent
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parent))
import vault  # noqa: E402
from run_in_sandbox import SANDBOX_EXE, SANDBOX_PROCESSES, copy_out, sandbox_running, wsb  # noqa: E402


def pin(manifest: Path, repo: str, tag: str, asset: str, dest: str, license_: str, note: str) -> None:
    req = urllib.request.Request(f"https://api.github.com/repos/{repo}/releases/tags/{tag}",
                                 headers={"Accept": "application/vnd.github+json", "User-Agent": "augur-harness"})
    with urllib.request.urlopen(req, timeout=30) as r:
        rel = json.load(r)
    a = next((x for x in rel.get("assets", []) if x["name"] == asset), None)
    if a is None:
        sys.exit(f"{repo} {tag}: no asset {asset!r} ({', '.join(x['name'] for x in rel.get('assets', []))})")
    digest = a.get("digest") or ""
    if not digest.startswith("sha256:"):
        sys.exit(f"{asset}: GitHub lists no SHA-256 digest; pin it by hand from a published checksum")
    item = {"dest": dest, "url": a["browser_download_url"], "size": a["size"], "sha256": digest[7:],
            "source": f"https://github.com/{repo}", "tag": tag, "license": license_,
            "published": rel.get("published_at", ""), "note": note}
    data = json.loads(manifest.read_text(encoding="utf-8")) if manifest.exists() else {"items": []}
    data["items"] = [i for i in data["items"] if i["dest"] != dest] + [item]
    manifest.write_text(json.dumps(data, indent=1) + "\n", encoding="utf-8")
    print(f"pinned {dest}: {a['size']} bytes, sha256 {digest[7:]}")


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--manifest", required=True, help="fetch manifest (harness-relative), e.g. thirdparty/fetch-r14.json")
    p.add_argument("--pin", nargs=4, metavar=("REPO", "TAG", "ASSET", "DEST"))
    p.add_argument("--license", default="")
    p.add_argument("--note", default="")
    p.add_argument("--all", action="store_true", help="fetch items that already have a vault too")
    p.add_argument("--timeout", type=int, default=1500)
    args = p.parse_args()
    manifest = HARNESS / args.manifest
    if args.pin:
        pin(manifest, *args.pin, args.license, args.note)
        return 0
    items = json.loads(manifest.read_text(encoding="utf-8"))["items"]
    todo = [i for i in items if args.all or not (HARNESS / (i["dest"] + vault.SUFFIX)).exists()]
    if not todo:
        print("every pinned file already has a vault")
        return 0
    if not SANDBOX_EXE.exists():
        sys.exit("Windows Sandbox is not enabled (see run_in_sandbox.py)")
    if sandbox_running():
        sys.exit("a Windows Sandbox is already running (only one at a time)")

    run_id = time.strftime("%Y%m%d-%H%M%S")
    stage = HERE / "stage" / f"fetch-{run_id}"
    cfg, out = stage / "cfg", stage / "out"
    cfg.mkdir(parents=True)
    out.mkdir(parents=True)
    for f in (HERE / "inside_fetch.ps1", HERE / "defender.ps1", HERE.parent / "vault.py"):
        shutil.copy2(f, cfg / f.name)
    (cfg / "manifest.json").write_text(json.dumps({"items": todo}, indent=1), encoding="utf-8")
    config = wsb(4096, [(cfg, r"C:\augur\cfg"), (Path(sys.base_prefix), r"C:\augur\python")], out,
                 r"powershell.exe -NoProfile -ExecutionPolicy Bypass -File C:\augur\cfg\inside_fetch.ps1", networking=True)
    (stage / "fetch.wsb").write_text(config, encoding="utf-8")
    print(f"starting the fetch VM for {len(todo)} file(s) (network on, Defender off inside, nothing downloaded is run)")
    subprocess.Popen([str(SANDBOX_EXE), str(stage / "fetch.wsb")])
    deadline = time.time() + args.timeout
    while time.time() < deadline and not (out / "done.flag").exists():
        time.sleep(5)
    finished = (out / "done.flag").exists()
    for _ in range(30):
        if not sandbox_running():
            break
        time.sleep(2)
    if sandbox_running():
        for name in SANDBOX_PROCESSES:
            subprocess.run(["taskkill", "/F", "/IM", name], capture_output=True)
    dest_dir = HARNESS / "results" / f"fetch-{run_id}"
    copy_out(out, dest_dir)
    shutil.rmtree(stage, ignore_errors=True)
    if not finished:
        print("the fetch VM did not finish in time", file=sys.stderr)

    filed = 0
    for it in todo:
        v = dest_dir / "vault" / (it["dest"] + vault.SUFFIX)
        if not v.is_file():
            print(f"MISSING {it['dest']}")
            continue
        try:
            header, data = vault.read(v)  # in memory only
        except ValueError as e:
            print(f"BAD {it['dest']}: {e}")
            continue
        if header["sha256"] != it["sha256"].lower() or header["size"] != it["size"]:
            print(f"BAD {it['dest']}: the vault does not hold the pinned file")
            continue
        target = HARNESS / (it["dest"] + vault.SUFFIX)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(v, target)
        filed += 1
        print(f"filed {target.relative_to(HARNESS)}")
    verdicts = dest_dir / "defender-verdicts.json"
    if verdicts.exists():
        for v in json.loads(verdicts.read_text(encoding="utf-8-sig")):
            text = " ".join(str(v.get("output", "")).split())
            # Text from the VM: printable characters only.
            text = "".join(ch for ch in text if ch.isprintable())
            print(f"Defender on {Path(str(v.get('file'))).name}: exit {v.get('exit')} - {text[-160:]}")
    print(f"results: {dest_dir}")
    return 0 if finished and filed == len(todo) else 1


if __name__ == "__main__":
    sys.exit(main())
