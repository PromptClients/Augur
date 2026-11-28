"""
Builds the open-source client mods used by real_clients.py --third-party, from their official
source tags, into client/thirdparty/jars (git-ignored; nothing here is committed or redistributed).

  python client/build_thirdparty.py            # Wurst + Meteor + Fabric API

- Wurst 7.51.2 for 1.21.1, tag v7.51.2-MC1.21.1 of github.com/Wurst-Imperium/Wurst7 (GPL-3.0).
  Its Spotless licence-header check fails once the year changes; it does not affect the jar, so it
  is skipped.
- Meteor Client 0.5.8 for 1.21.1, tag v0.5.8 of github.com/MeteorDevelopment/meteor-client
  (GPL-3.0). Its compile-only Lithium beta is only on a dead mirror now; the build pins the same
  beta under Modrinth's current version name. (Meteor does not start headless: its font
  pre-initialisation needs STB, which HeadlessMC's LWJGL stub disables.)
- Fabric API 0.116.18+1.21.1 from Modrinth's CDN, SHA-512 checked against Modrinth's API.
- Baritone 1.11.3 for 1.21/1.21.1 (github.com/cabaletta/baritone, LGPL-3.0): the official
  standalone Fabric release jar, SHA-256 checked against the digest GitHub publishes. Its
  "#mine <ore>" walks to ores it knows from the loaded chunks, including ones behind rock, which is
  how X-ray mining looks to a server; with "legitMine" on it only mines ores it has seen.

  python client/build_thirdparty.py baritone   # Baritone only

Requires git and JDK 21. Only run this for localhost testing of your own server's anticheat.
"""
from __future__ import annotations

import hashlib
import json
import os
import shutil
import subprocess
import sys
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
TP = HERE / "thirdparty"
JARS = TP / "jars"
UA = "augur-anticheat-test-harness/0.4"
FABRIC_API = ("fabric-api", "0.116.18+1.21.1")


def run(cmd, cwd, env=None):
    print("+", " ".join(cmd), flush=True)
    if subprocess.run(cmd, cwd=cwd, env=env).returncode != 0:
        sys.exit(f"failed: {' '.join(cmd)}")


def clone(url: str, tag: str, name: str) -> Path:
    dst = TP / name
    if not dst.exists():
        run(["git", "clone", "--depth", "1", "--branch", tag, url, str(dst)], TP)
    return dst


def gradle(project: Path, java_home: str, *args: str) -> None:
    gradlew = project / ("gradlew.bat" if os.name == "nt" else "gradlew")
    run([str(gradlew), "build", "-x", "test", "--no-daemon", "-q", *args], project, dict(os.environ, JAVA_HOME=java_home))


def fabric_api() -> None:
    slug, version = FABRIC_API
    with urllib.request.urlopen(urllib.request.Request(
            f"https://api.modrinth.com/v2/project/{slug}/version", headers={"User-Agent": UA}), timeout=60) as r:
        versions = json.load(r)
    v = next(x for x in versions if x["version_number"] == version)
    f = v["files"][0]
    out = JARS / f["filename"]
    if not out.exists():
        with urllib.request.urlopen(urllib.request.Request(f["url"], headers={"User-Agent": UA}), timeout=120) as r:
            data = r.read()
        if hashlib.sha512(data).hexdigest() != f["hashes"]["sha512"]:
            sys.exit("Fabric API failed SHA-512 verification")
        out.write_bytes(data)
    print("fabric api:", out.name)


BARITONE = ("v1.11.3", "baritone-standalone-fabric-1.11.3.jar",
            "e9d555e53e2bbef4b3f39ae31effd9970763aee6e870e815d6a3e268f34e73f6")


def baritone() -> None:
    tag, name, digest = BARITONE
    out = JARS / name
    if not out.exists():
        url = f"https://github.com/cabaletta/baritone/releases/download/{tag}/{name}"
        with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": UA}), timeout=120) as r:
            data = r.read()
        if hashlib.sha256(data).hexdigest() != digest:
            sys.exit("Baritone failed SHA-256 verification")
        out.write_bytes(data)
    print("baritone:", out.name)


def main() -> int:
    if len(sys.argv) > 1 and sys.argv[1] == "baritone":
        TP.mkdir(exist_ok=True)
        JARS.mkdir(exist_ok=True)
        baritone()
        return 0
    sys.path.insert(0, str(HERE.parent))
    import run_tests as rt
    java_home = str(rt.find_java21().parent.parent)
    TP.mkdir(exist_ok=True)
    JARS.mkdir(exist_ok=True)
    fabric_api()

    wurst = clone("https://github.com/Wurst-Imperium/Wurst7.git", "v7.51.2-MC1.21.1", "wurst")
    gradle(wurst, java_home, "-x", "spotlessCheck", "-x", "spotlessJavaCheck")
    shutil.copy2(wurst / "build" / "libs" / "Wurst-Client-v7.51.2-MC1.21.1.jar", JARS)

    meteor = clone("https://github.com/MeteorDevelopment/meteor-client.git", "v0.5.8", "meteor")
    props = meteor / "gradle.properties"
    text = props.read_text(encoding="utf-8")
    props.write_text(text.replace("lithium_version=mc1.21.1-0.14.0-beta.1\n",
                                  "lithium_version=mc1.21.1-0.14.0-beta.1-fabric\n"), encoding="utf-8")
    gradle(meteor, java_home)
    shutil.copy2(meteor / "build" / "libs" / "meteor-client-0.5.8.jar", JARS)
    baritone()
    print("jars in", JARS)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
