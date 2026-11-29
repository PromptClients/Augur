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

- ThunderHack Recode 1.7 for 1.21 (accepts 1.21.x), commit 49c76bc of
  github.com/Pan4ur/ThunderHack-Recode (GPL-3.0), after a source audit (docs/research/real-clients.md):
  the repo's Gradle wrapper jar is checked against Gradle's published checksum, the Gradle
  distribution checksum is pinned, and the bundled prebuilt discord-rpc native libraries are
  removed (their JNA loader is replaced by a no-op proxy, the only source change). Run it only behind real_clients.py --netjail (it sends the username to its telemetry
  API and fetches capes and configs from GitHub).

  python client/build_thirdparty.py thunderhack

- ClickCrystals 1.2.9 for 1.21/1.21.1, tag v1.2.9 (commit ed2d15a) of
  github.com/clickcrystals-development/ClickCrystals (MIT), after a source audit: wrapper jar
  checked, Gradle distribution pinned, the unrelated prebuilt utils jar deleted. Run it only
  behind real_clients.py --netjail.

  python client/build_thirdparty.py clickcrystals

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


THUNDERHACK_COMMIT = "49c76bcc5a5e4fbd12b06305c09f0c8fb76c510b"  # main, 2024-11-06 (mod version 1.7)
# The repo's gradle-wrapper.jar is Gradle 8.1.1's (checksum published by Gradle); its properties
# fetch Gradle 8.8, whose distribution checksum the build pins before running anything.
GRADLE_WRAPPER_8_1_1 = "ed2c26eba7cfb93cc2b7785d05e534f07b5b48b5e7fc941921cd098628abca58"
GRADLE_8_8_BIN = "a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612"


def thunderhack(java_home: str) -> None:
    """ThunderHack Recode 1.7 (GPL-3.0) from a pinned commit, after the checks in
    docs/research/real-clients.md: wrapper jar checksum, pinned Gradle distribution, and the
    bundled prebuilt discord-rpc native libraries removed (they cannot be checked against source;
    without them the DiscordRPC module just fails to load)."""
    dst = TP / "thunderhack"
    if not dst.exists():
        run(["git", "clone", "https://github.com/Pan4ur/ThunderHack-Recode.git", str(dst)], TP)
    run(["git", "checkout", "--quiet", THUNDERHACK_COMMIT], dst)
    if sha256(dst / "gradle" / "wrapper" / "gradle-wrapper.jar") != GRADLE_WRAPPER_8_1_1:
        sys.exit("ThunderHack's gradle-wrapper.jar is not Gradle's official wrapper; not building")
    props = dst / "gradle" / "wrapper" / "gradle-wrapper.properties"
    text = props.read_text(encoding="utf-8")
    if "distributionSha256Sum" not in text:
        props.write_text(text.rstrip("\n") + f"\ndistributionSha256Sum={GRADLE_8_8_BIN}\n", encoding="utf-8")
    for lib in ("win32-x86-64/discord-rpc.dll", "linux-x86-64/libdiscord-rpc.so", "darwin/libdiscord-rpc.dylib"):
        (dst / "src" / "main" / "resources" / lib).unlink(missing_ok=True)
    # Without the library its eager Native.load fails in a static initializer and the client does
    # not start; replace it with a no-op proxy, so no native library is ever looked up (not even a
    # discord-rpc.dll that happens to be on the PATH). The only source change.
    rpc = dst / "src" / "main" / "java" / "thunder" / "hack" / "utility" / "discord" / "DiscordRPC.java"
    text = rpc.read_text(encoding="utf-8")
    load = 'DiscordRPC INSTANCE = Native.load("discord-rpc", DiscordRPC.class);'
    if load in text:
        stub = ("DiscordRPC INSTANCE = (DiscordRPC) java.lang.reflect.Proxy.newProxyInstance("
                "DiscordRPC.class.getClassLoader(), new Class<?>[] {DiscordRPC.class}, (p, m, a) -> null);"
                " // augur harness: native discord-rpc removed")
        rpc.write_text(text.replace(load, stub), encoding="utf-8")
    gradle(dst, java_home)
    shutil.copy2(dst / "build" / "libs" / "thunderhack-1.7.jar", JARS)


CLICKCRYSTALS_TAG = "v1.2.9"
CLICKCRYSTALS_COMMIT = "ed2d15ac710b9beef256b3f748872aa42ea5c4d1"


def clickcrystals(java_home: str) -> None:
    """ClickCrystals 1.2.9 for 1.21/1.21.1 (MIT, github.com/clickcrystals-development/ClickCrystals),
    a crystal PvP "assist" mod (swap macros, crystal optimizer, AutoReplenish, GuiCursor), after a
    source audit (docs/research/real-clients.md): it reads an info/ban JSON and a bulletin from
    itzispyder.github.io at start (and configs/scripts only from GUI screens), reads the session's
    username and UUID for a ban-list check, never the token; no native code, no process launches
    besides GUI "open URL" buttons. The repo's wrapper jar is Gradle 8.1.1's official one; the
    unrelated prebuilt ClickCrystalsUtils jar and its .bat are deleted before building and never
    run. Run it only behind real_clients.py --netjail."""
    dst = TP / "clickcrystals"
    if not dst.exists():
        run(["git", "clone", "--depth", "1", "--branch", CLICKCRYSTALS_TAG,
             "https://github.com/clickcrystals-development/ClickCrystals.git", str(dst)], TP)
    head = subprocess.run(["git", "rev-parse", "HEAD"], cwd=dst, capture_output=True, text=True).stdout.strip()
    if head != CLICKCRYSTALS_COMMIT:
        sys.exit(f"ClickCrystals checkout is {head}, expected {CLICKCRYSTALS_COMMIT}; not building")
    if sha256(dst / "gradle" / "wrapper" / "gradle-wrapper.jar") != GRADLE_WRAPPER_8_1_1:
        sys.exit("ClickCrystals' gradle-wrapper.jar is not Gradle's official wrapper; not building")
    for f in dst.glob("ClickCrystalsUtils*.jar"):
        f.unlink()
    (dst / "UTILS.bat").unlink(missing_ok=True)
    props = dst / "gradle" / "wrapper" / "gradle-wrapper.properties"
    text = props.read_text(encoding="utf-8")
    if "gradle-8.8-bin.zip" not in text:
        sys.exit("ClickCrystals' wrapper no longer fetches Gradle 8.8; review before building")
    if "distributionSha256Sum" not in text:
        props.write_text(text.rstrip("\n") + f"\ndistributionSha256Sum={GRADLE_8_8_BIN}\n", encoding="utf-8")
    # Its gradle.properties pins a Windows JDK path of the author's machine; use ours.
    gp = dst / "gradle.properties"
    gp.write_text("\n".join(l for l in gp.read_text(encoding="utf-8").splitlines()
                            if not l.strip().startswith("org.gradle.java.home")) + "\n", encoding="utf-8")
    gradle(dst, java_home)
    jar = next(p for p in (dst / "build" / "libs").glob("ClickCrystals-*.jar") if "sources" not in p.name)
    shutil.copy2(jar, JARS / "clickcrystals-1.2.9.jar")


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main() -> int:
    if len(sys.argv) > 1 and sys.argv[1] == "thunderhack":
        sys.path.insert(0, str(HERE.parent))
        import run_tests as rt
        TP.mkdir(exist_ok=True)
        JARS.mkdir(exist_ok=True)
        thunderhack(str(rt.find_java21().parent.parent))
        return 0
    if len(sys.argv) > 1 and sys.argv[1] == "clickcrystals":
        sys.path.insert(0, str(HERE.parent))
        import run_tests as rt
        TP.mkdir(exist_ok=True)
        JARS.mkdir(exist_ok=True)
        clickcrystals(str(rt.find_java21().parent.parent))
        return 0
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
