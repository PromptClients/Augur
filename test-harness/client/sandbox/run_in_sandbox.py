"""
Runs real_clients.py inside Windows Sandbox: a disposable Hyper-V virtual machine with no network
adapter, for third-party (cheat) client tests that must not run on the host at all, with a
behaviour monitor that reports what each client did to the machine.

  python client/sandbox/run_in_sandbox.py -- --scenario duel --third-party thirdparty/x.json
  python client/sandbox/run_in_sandbox.py --selftest           # monitor check (stealer-like canary)

Everything after "--" is passed to real_clients.py (with --accept-eula --skip-build added).

The VM gets
* no network adapter: the Paper server and the clients talk over the VM's own loopback; nothing can
  reach the host, the LAN or the internet;
* no vGPU, clipboard, printer, audio or camera redirection, protected-client mode;
* read-only mapped folders: a staged subset of the harness (scripts, launcher, game libraries,
  Paper, the plugin, the spec's client jars; hard links, no copies of anything else), the monitor
  tools, the JDK and the Python install;
* one writable mapped folder for the results. Everything in it is untrusted data on the host: it is
  parsed (analyze_sandbox.py), never executed.

The monitor (inside.ps1, vmmonitor.py, sysmon-augur.xml, netsink/): Sysmon logs process starts,
DLL loads, file creation, registry writes, network, DNS, process access and dropped executables;
fake credentials (honeytokens) with file-read auditing sit where token stealers look; the netsink
agent in every client JVM logs each host-name lookup with the calling stack and points it at a
fake internet on 127.0.0.2 that records TLS server names and plain-HTTP requests; file system and
autorun snapshots before and after. analyze_sandbox.py turns that into a per-client report
(results/sandbox-<run>/report.md): anything a third-party client did that the vanilla clients of
the same run did not, plus hard findings (honeytoken reads, canary exfiltration, processes,
persistence, dropped executables).

Windows Sandbox must be enabled once by an administrator (then reboot):

  Enable-WindowsOptionalFeature -Online -FeatureName Containers-DisposableClientVM -All

Only one sandbox can run at a time.
"""
from __future__ import annotations

import argparse
import json
import os
import secrets
import shutil
import subprocess
import sys
import time
from pathlib import Path
from xml.sax.saxutils import escape

HERE = Path(__file__).resolve().parent
HARNESS = HERE.parent.parent
ROOT = HARNESS.parent
ANTICHEAT = ROOT / "anticheat"
TOOLS = HARNESS / "client" / "cache" / "tools"
SANDBOX_EXE = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32" / "WindowsSandbox.exe"
SYSMON_SHA256 = "83D31F2478DC6716CFDBF69E5C384BF043072B5F0D8D7B2EEA365F709FDA4352"  # Sysmon64.exe 15.22
SELFTEST_SPEC = "thirdparty/sandbox-selftest.json"
# Windows 11 24H2: the window, the session and the server process (the VM itself is vmmemWindowsSandbox).
SANDBOX_PROCESSES = ["windowssandbox.exe", "windowssandboxremotesession.exe", "windowssandboxserver.exe",
                     "windowssandboxclient.exe"]

sys.path.insert(0, str(HARNESS))
import run_tests as rt  # noqa: E402


def javac_jar(java: Path, src: Path, out: Path, manifest: dict[str, str] | None = None,
              extra_files: dict[str, Path] | None = None, classpath: list[Path] | None = None) -> Path:
    """Compiles our own small Java sources into a jar (no build tool)."""
    sources = sorted(src.rglob("*.java"))
    newest = max(p.stat().st_mtime for p in sources + list((extra_files or {}).values()))
    if out.exists() and out.stat().st_mtime > newest:
        return out
    bin_dir = java.parent
    work = out.with_suffix(".build")
    shutil.rmtree(work, ignore_errors=True)
    classes = work / "classes"
    classes.mkdir(parents=True)
    cmd = [str(bin_dir / "javac"), "--release", "21", "-d", str(classes)]
    if classpath:
        cmd += ["-cp", os.pathsep.join(str(c) for c in classpath)]
    if subprocess.run(cmd + [str(s) for s in sources]).returncode != 0:
        sys.exit(f"javac failed for {src}")
    for name, path in (extra_files or {}).items():
        dest = classes / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(path, dest)
    mf = work / "MANIFEST.MF"
    mf.write_text("".join(f"{k}: {v}\n" for k, v in (manifest or {}).items()), encoding="ascii")
    out.parent.mkdir(parents=True, exist_ok=True)
    out.unlink(missing_ok=True)
    if subprocess.run([str(bin_dir / "jar"), "--create", "--file", str(out), "--manifest", str(mf),
                       "-C", str(classes), "."]).returncode != 0:
        sys.exit(f"jar failed for {out}")
    shutil.rmtree(work, ignore_errors=True)
    return out


def build_tools(java: Path) -> tuple[Path, Path]:
    services = HERE / "netsink" / "java.net.spi.InetAddressResolverProvider"
    netsink = javac_jar(java, HERE / "netsink" / "src", TOOLS / "netsink.jar",
                        {"Manifest-Version": "1.0", "Premain-Class": "dev.augur.netsink.Agent"},
                        {"META-INF/services/java.net.spi.InetAddressResolverProvider": services})
    loader = sorted((HARNESS / "client" / "runtime" / "mc" / "libraries" / "net" / "fabricmc" / "fabric-loader")
                    .glob("*/fabric-loader-*.jar"))
    canary = javac_jar(java, HERE / "canary" / "src", TOOLS / "augur-canary.jar", {"Manifest-Version": "1.0"},
                       {"fabric.mod.json": HERE / "canary" / "fabric.mod.json"}, loader[-1:])
    return netsink, canary


def link_or_copy(src: Path, dest: Path) -> None:
    if dest.exists():
        return  # specs list shared jars (Fabric API, Meteor) once per client
    dest.parent.mkdir(parents=True, exist_ok=True)
    try:
        os.link(src, dest)
    except OSError:
        shutil.copy2(src, dest)


def stage_tree(src: Path, dest: Path, skip: tuple[str, ...] = ()) -> None:
    for p in src.rglob("*"):
        if p.is_file() and not any(part in skip for part in p.relative_to(src).parts):
            link_or_copy(p, dest / p.relative_to(src))


def stage_inputs(stage_in: Path, passthrough: list[str]) -> None:
    """The harness subset a real_clients.py run needs, at its usual paths under C:\\work."""
    th = stage_in / "test-harness"
    for f in ("real_clients.py", "run_tests.py", "client/netjail.py", "client/appjail.py", "client/vault.py"):
        link_or_copy(HARNESS / f, th / f)
    hmc = sorted((HARNESS / "client" / "cache").glob("headlessmc-launcher-*.jar"))
    for j in hmc:
        link_or_copy(j, th / "client" / "cache" / j.name)
    stage_tree(HARNESS / "client" / "runtime" / "mc", th / "client" / "runtime" / "mc")
    for j in (HARNESS / "client" / "driver" / "build" / "libs").glob("augur-driver-*.jar"):
        link_or_copy(j, th / "client" / "driver" / "build" / "libs" / j.name)
    for j in (HARNESS / "server" / "cache").glob("paper-*.jar"):
        link_or_copy(j, th / "server" / "cache" / j.name)
    for d in ("cache", "libraries", "versions"):
        stage_tree(HARNESS / "server" / "runtime" / d, th / "server" / "runtime" / d)
    plugins = [j for j in sorted((ANTICHEAT / "build" / "libs").glob("Augur-*.jar")) if not j.name.endswith("-thin.jar")]
    if not plugins:
        sys.exit("build the plugin first (gradlew shadowJar in anticheat/)")
    # Copies, not hard links: a rebuild rewrites these files in place while a VM may be reading them.
    for src, dest in ((plugins[-1], stage_in / "anticheat" / "build" / "libs" / plugins[-1].name),
                      (ANTICHEAT / "src" / "main" / "resources" / "config.yml",
                       stage_in / "anticheat" / "src" / "main" / "resources" / "config.yml")):
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dest)
    scenario = passthrough[passthrough.index("--scenario") + 1] if "--scenario" in passthrough else "duel,wander,crowd,replay"
    spec = passthrough[passthrough.index("--third-party") + 1] if "--third-party" in passthrough else ""
    if "replay" in scenario or (spec and '"replay"' in (HARNESS / spec).read_text(encoding="utf-8")):
        stage_tree(HARNESS / "human-data" / "ticks", th / "human-data" / "ticks")
    fitts = HARNESS / "human-data" / "fitts-vpt.json"
    if fitts.exists() and ("loot" in scenario or (spec and '"loot"' in (HARNESS / spec).read_text(encoding="utf-8"))):
        # Real players' inventory move times for the legit looters (0.13.0).
        link_or_copy(fitts, th / "human-data" / "fitts-vpt.json")
    if spec:
        link_or_copy(HARNESS / spec, th / spec)
        for c in json.loads((HARNESS / spec).read_text(encoding="utf-8"))["clients"]:
            for m in c.get("mods", []):
                # Third-party clients live on the host only as sealed vaults (client/vault.py); the VM
                # unseals them next to where the spec expects the jar.
                if (HARNESS / (m + ".vault")).is_file():
                    link_or_copy(HARNESS / (m + ".vault"), th / (m + ".vault"))
                elif (HARNESS / m).is_file():
                    link_or_copy(HARNESS / m, th / m)
                else:
                    sys.exit(f"{spec}: {m} not found (nor {m}.vault; fetch it with sandbox/fetch_in_sandbox.py)")


MAX_OUT_BYTES = 8 << 30


def copy_out(src: Path, dest: Path) -> None:
    """Copies the VM's results folder: regular files only. Anything the VM made a link or junction
    (code inside runs as an administrator) is skipped, never followed to wherever it points on the
    host, and the total is capped."""
    total = 0
    stack = [(src, dest)]
    while stack:
        s, d = stack.pop()
        d.mkdir(parents=True, exist_ok=True)
        with os.scandir(s) as it:
            for e in it:
                if e.is_symlink() or (hasattr(e, "is_junction") and e.is_junction()):
                    print(f"skipped a link in the VM's results: {e.name!r}", file=sys.stderr)
                    continue
                if e.is_dir(follow_symlinks=False):
                    stack.append((Path(e.path), d / e.name))
                elif e.is_file(follow_symlinks=False):
                    size = e.stat(follow_symlinks=False).st_size
                    if total + size > MAX_OUT_BYTES:
                        print(f"results over {MAX_OUT_BYTES >> 30} GB: {e.name!r} not copied", file=sys.stderr)
                        continue
                    total += size
                    shutil.copyfile(e.path, d / e.name, follow_symlinks=False)


def wsb(memory_mb: int, ro: list[tuple[Path, str]], out: Path, logon: str, networking: bool = False) -> str:
    """The sandbox configuration. Test runs never get a network adapter; only fetch_in_sandbox.py
    asks for one (it downloads pinned release files and runs nothing it downloads)."""
    folders = "".join(
        f"<MappedFolder><HostFolder>{escape(str(h))}</HostFolder><SandboxFolder>{escape(s)}</SandboxFolder>"
        f"<ReadOnly>true</ReadOnly></MappedFolder>" for h, s in ro)
    folders += (f"<MappedFolder><HostFolder>{escape(str(out))}</HostFolder><SandboxFolder>C:\\augur\\out"
                f"</SandboxFolder><ReadOnly>false</ReadOnly></MappedFolder>")
    return ("<Configuration>"
            f"<VGpu>Disable</VGpu><Networking>{'Enable' if networking else 'Disable'}</Networking><AudioInput>Disable</AudioInput>"
            "<VideoInput>Disable</VideoInput><ClipboardRedirection>Disable</ClipboardRedirection>"
            "<PrinterRedirection>Disable</PrinterRedirection><ProtectedClient>Enable</ProtectedClient>"
            f"<MemoryInMB>{memory_mb}</MemoryInMB><MappedFolders>{folders}</MappedFolders>"
            f"<LogonCommand><Command>{escape(logon)}</Command></LogonCommand>"
            "</Configuration>")


def sandbox_running() -> bool:
    out = subprocess.run(["tasklist", "/FO", "CSV", "/NH"], capture_output=True, text=True).stdout.lower()
    return any(f'"{n}"' in out for n in SANDBOX_PROCESSES)


def main() -> int:
    # Client names and logs may hold non-ASCII text (module names in Chinese, round 16).
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(errors="replace")
    argv = sys.argv[1:]
    passthrough: list[str] = []
    if "--" in argv:
        i = argv.index("--")
        argv, passthrough = argv[:i], argv[i + 1:]
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--memory-mb", type=int, default=20480)
    p.add_argument("--timeout", type=int, default=5400, help="seconds to wait for the VM to finish")
    p.add_argument("--no-monitor", action="store_true", help="skip Sysmon, honeytokens and the fake internet")
    p.add_argument("--env", action="append", default=[], metavar="NAME=VALUE",
                   help="harness switch for the run inside the VM (AUGUR_PROBE_ALWAYS, AUGUR_NO_PROBES, ...)")
    p.add_argument("--selftest", action="store_true",
                   help=f"run the monitor check ({SELFTEST_SPEC}: a stealer-like canary mod and vanilla clients)")
    args = p.parse_args(argv)
    if not SANDBOX_EXE.exists():
        print("Windows Sandbox is not enabled. As an administrator, run\n"
              "  Enable-WindowsOptionalFeature -Online -FeatureName Containers-DisposableClientVM -All\n"
              "and reboot.", file=sys.stderr)
        return 2
    if sandbox_running():
        print("a Windows Sandbox is already running (only one at a time)", file=sys.stderr)
        return 2
    if args.selftest:
        passthrough = ["--scenario", "duel", "--duration", "90", "--teleport-every", "0",
                       "--third-party", SELFTEST_SPEC] + passthrough
    monitor = not args.no_monitor
    java = rt.find_java21()
    netsink, canary = build_tools(java)
    sysmon = TOOLS / "sysmon" / "Sysmon64.exe"
    if monitor and (not sysmon.exists() or rt.sha256(sysmon).upper() != SYSMON_SHA256):
        sys.exit(f"{sysmon} missing or not the pinned Sysmon 15.22 (download Sysmon.zip from "
                 "https://download.sysinternals.com/files/Sysmon.zip, check its Microsoft signature, update the pin)")

    run_id = time.strftime("%Y%m%d-%H%M%S")
    stage = HERE / "stage" / run_id
    stage_in, tools, cfg_dir, out = stage / "in", stage / "tools", stage / "cfg", stage / "out"
    for d in (stage_in, tools, cfg_dir, out):
        d.mkdir(parents=True)
    t0 = time.time()
    stage_inputs(stage_in, passthrough)
    for f in (sysmon, HERE / "sysmon-augur.xml", HERE / "vmmonitor.py", netsink):
        link_or_copy(f, tools / f.name)
    shutil.copy2(HERE / "inside.ps1", cfg_dir / "inside.ps1")
    shutil.copy2(HERE / "defender.ps1", cfg_dir / "defender.ps1")
    canary_hex = secrets.token_hex(8)
    rc_args = ["--accept-eula", "--skip-build"] + passthrough
    env = {}
    for item in args.env:
        name, _, value = item.partition("=")
        if not name.startswith("AUGUR_") or not name.replace("_", "").isalnum() or not value.isalnum():
            sys.exit(f"--env takes AUGUR_* switches with plain values, not {item!r}")
        env[name] = value
    (cfg_dir / "run.json").write_text(json.dumps({"args": rc_args, "canary": canary_hex, "monitor": monitor,
                                                  "env": env}), encoding="utf-8")
    rt.log(f"staged in {time.time() - t0:.0f}s: {stage}")

    jdk = java.parent.parent
    python_home = Path(sys.base_prefix)
    config = wsb(args.memory_mb, [(stage_in, r"C:\augur\in"), (tools, r"C:\augur\tools"), (jdk, r"C:\augur\jdk"),
                                  (python_home, r"C:\augur\python"), (cfg_dir, r"C:\augur\stage")],
                 out, r"powershell.exe -NoProfile -ExecutionPolicy Bypass -File C:\augur\stage\inside.ps1")
    (stage / "run.wsb").write_text(config, encoding="utf-8")
    rt.log(f"starting Windows Sandbox ({args.memory_mb} MB, no network adapter, monitor {'on' if monitor else 'off'})")
    subprocess.Popen([str(SANDBOX_EXE), str(stage / "run.wsb")])
    deadline = time.time() + args.timeout
    while time.time() < deadline and not (out / "done.flag").exists():
        time.sleep(10)
    finished = (out / "done.flag").exists()
    # The VM shuts itself down; give it a moment, then make sure it is gone.
    for _ in range(30):
        if not sandbox_running():
            break
        time.sleep(2)
    if sandbox_running():
        rt.log("the sandbox is still running: closing it")
        for name in SANDBOX_PROCESSES:
            subprocess.run(["taskkill", "/F", "/IM", name], capture_output=True)
    dest = HARNESS / "results" / f"sandbox-{run_id}"
    copy_out(out, dest)
    shutil.copy2(cfg_dir / "run.json", dest / "run.json")
    shutil.rmtree(stage_in, ignore_errors=True)  # hard links only: the host's files stay
    if not finished:
        print("the sandbox did not finish in time (results so far copied)", file=sys.stderr)
    log = dest / "run.log"
    if log.exists():
        # Text from the VM: strip control characters (no terminal escape sequences reach the console).
        lines = log.read_text(encoding="utf-8", errors="replace").splitlines()
        print("\n".join("".join(ch for ch in line if ch.isprintable()) for line in lines[-25:]))
    if monitor:
        subprocess.run([sys.executable, "-I", str(HERE / "analyze_sandbox.py"), str(dest)])
    print(f"results: {dest}")
    return 0 if finished else 1


if __name__ == "__main__":
    sys.exit(main())
