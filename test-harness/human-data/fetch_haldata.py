"""FrozenOrb's HALData: 30-second clips of real PvP recorded server-side on a Minecraft 1.8 PvP
server in May 2016, with labelled cheat-client clips. Input for HalReplayTest.

The repository (https://github.com/FrozenOrb/HALData, no license file) is downloaded at a pinned
commit, its CSV files are checked against the digest below and extracted. Nothing is executed and
nothing is redistributed: the files stay in git-ignored folders.

  Vanilla/            62 clips of five legit players fighting (Eddythepro, itsjhalt, Storey, Stimpay, Tryhard)
  Hacks/              76 clips of 2016 cheat clients (Huzuni, Wolfram, Wurst, ...) named by module
  UnidentifiedHacks/  19 clips of players caught cheating with unknown clients
  Advantages/         2 clips of an external autoclicker at 10 and 100 CPS

Each row: EVENT (move / animation / attack / attackInfo / jump / serverInfo), XZ_DELTA, Y_DELTA,
PITCH_DELTA, YAW_DELTA, SPEED_LEVEL, ON_GROUND, ANGLE_DOT, DISTANCE, PING, TPS, TIMESTAMP (ms).

usage: python -I fetch_haldata.py <download-dir> <out-dir>
"""
import hashlib
import os
import sys
import urllib.request
import zipfile

COMMIT = "1d7642b17fce0a62fc72262023dabd3215da94e7"
URL = f"https://codeload.github.com/FrozenOrb/HALData/zip/{COMMIT}"
# SHA-256 over every CSV (sorted by path: path, NUL, content), so the zip's own bytes may differ.
CONTENT_SHA256 = "489ca63944fb3cb3e45e1dd590809639b5ff2a3d90e4b53fdc1a96468a8aa0c5"


def main() -> int:
    raw, out = sys.argv[1], sys.argv[2]
    os.makedirs(raw, exist_ok=True)
    zpath = os.path.join(raw, f"haldata-{COMMIT[:12]}.zip")
    if not os.path.exists(zpath):
        req = urllib.request.Request(URL, headers={"User-Agent": "augur-harness"})
        with urllib.request.urlopen(req, timeout=120) as r, open(zpath, "wb") as f:
            f.write(r.read())
    z = zipfile.ZipFile(zpath)
    entries = [i for i in z.infolist() if i.filename.endswith(".csv")]
    entries.sort(key=lambda i: i.filename.split("/", 1)[1])
    h = hashlib.sha256()
    for i in entries:
        rel = i.filename.split("/", 1)[1]
        h.update(rel.encode() + b"\0" + z.read(i))
    digest = h.hexdigest()
    if CONTENT_SHA256 != "see-first-run" and digest != CONTENT_SHA256:
        sys.exit(f"content digest mismatch: {digest}")
    for i in entries:
        rel = i.filename.split("/", 1)[1]
        if ".." in rel or rel.startswith("/"):
            continue
        dest = os.path.join(out, rel)
        os.makedirs(os.path.dirname(dest), exist_ok=True)
        with open(dest, "wb") as f:
            f.write(z.read(i))
    print(f"{len(entries)} clips extracted to {out} (content sha256 {digest})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
