"""
Runs real_clients.py inside Windows Sandbox: a disposable Hyper-V virtual machine, for third-party
(cheat) client tests that should not run on the host's kernel at all.

  python client/sandbox/run_in_sandbox.py --memory-mb 12288 -- --scenario duel --third-party thirdparty/x.json

Everything after "--" is passed to real_clients.py (with --accept-eula --skip-build added). The
VM gets:

* networking switched off (no network adapter: the Paper server and the clients talk over the VM's
  own loopback; nothing can reach the host, the LAN or the internet),
* no vGPU, no clipboard, printer, audio or camera redirection, protected-client mode,
* read-only mapped folders: this harness, the built plugin, the JDK and the Python install,
* one writable mapped folder for the results.

Inside, the harness is copied to the VM's own disk and run there; real_clients.py --jail can still
be added for an AppContainer inside the VM. When the run ends the VM shuts itself down and is
discarded with everything the clients wrote, apart from the results folder.

Windows Sandbox must be enabled once by an administrator (then reboot):

  Enable-WindowsOptionalFeature -Online -FeatureName Containers-DisposableClientVM -All

Only one sandbox can run at a time.
"""
from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import time
from pathlib import Path
from xml.sax.saxutils import escape

HERE = Path(__file__).resolve().parent
HARNESS = HERE.parent.parent
ANTICHEAT = HARNESS.parent / "anticheat"
SANDBOX_EXE = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32" / "WindowsSandbox.exe"
# Folders the VM does not need (sources, recorded data, old results, per-client state of earlier runs).
EXCLUDE_DIRS = ["node_modules", "human-data", "results", ".git", "__pycache__", "rejects", "meteor", "wurst",
                "thunderhack", "clickcrystals", "stage", "game-*", "hmc-*", "tmp-*", "runtime\\plugins"]


def find_java() -> Path:
    sys.path.insert(0, str(HARNESS))
    import run_tests as rt  # noqa: E402
    return rt.find_java21()


def wsb(memory_mb: int, ro: list[tuple[Path, str]], out: Path, logon: str) -> str:
    folders = "".join(
        f"<MappedFolder><HostFolder>{escape(str(h))}</HostFolder><SandboxFolder>{escape(s)}</SandboxFolder>"
        f"<ReadOnly>true</ReadOnly></MappedFolder>" for h, s in ro)
    folders += (f"<MappedFolder><HostFolder>{escape(str(out))}</HostFolder><SandboxFolder>C:\\augur\\out"
                f"</SandboxFolder><ReadOnly>false</ReadOnly></MappedFolder>")
    return ("<Configuration>"
            "<VGpu>Disable</VGpu><Networking>Disable</Networking><AudioInput>Disable</AudioInput>"
            "<VideoInput>Disable</VideoInput><ClipboardRedirection>Disable</ClipboardRedirection>"
            "<PrinterRedirection>Disable</PrinterRedirection><ProtectedClient>Enable</ProtectedClient>"
            f"<MemoryInMB>{memory_mb}</MemoryInMB><MappedFolders>{folders}</MappedFolders>"
            f"<LogonCommand><Command>{escape(logon)}</Command></LogonCommand>"
            "</Configuration>")


def main() -> int:
    argv = sys.argv[1:]
    passthrough: list[str] = []
    if "--" in argv:
        i = argv.index("--")
        argv, passthrough = argv[:i], argv[i + 1:]
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--memory-mb", type=int, default=12288)
    p.add_argument("--timeout", type=int, default=3600, help="seconds to wait for the VM to finish")
    args = p.parse_args(argv)
    if not SANDBOX_EXE.exists():
        print("Windows Sandbox is not enabled. As an administrator, run\n"
              "  Enable-WindowsOptionalFeature -Online -FeatureName Containers-DisposableClientVM -All\n"
              "and reboot.", file=sys.stderr)
        return 2
    plugin_dir = ANTICHEAT / "build" / "libs"
    if not any(plugin_dir.glob("Augur-*.jar")):
        print("build the plugin first (gradlew shadowJar in anticheat/)", file=sys.stderr)
        return 2
    java = find_java()
    jdk = java.parent.parent
    python_home = Path(sys.base_prefix)
    run_id = time.strftime("%Y%m%d-%H%M%S")
    stage = HERE / "stage" / run_id
    out = stage / "out"
    out.mkdir(parents=True)
    xd = " ".join(f'"{d}"' for d in EXCLUDE_DIRS)
    rc_args = " ".join(f'"{a}"' for a in ["--accept-eula", "--skip-build"] + passthrough)
    inside = "\r\n".join([
        "@echo off",
        r"set AUGUR_JAVA=C:\augur\jdk\bin\java.exe",
        r"set PYTHONDONTWRITEBYTECODE=1",
        rf"robocopy C:\augur\harness C:\work\test-harness /E /NFL /NDL /NJH /NJS /XD {xd} > nul",
        r"robocopy C:\augur\plugin C:\work\anticheat\build\libs Augur-*.jar /NFL /NDL /NJH /NJS > nul",
        r"cd /d C:\work\test-harness",
        rf"C:\augur\python\python.exe real_clients.py {rc_args} > C:\augur\out\run.log 2>&1",
        r"robocopy C:\work\test-harness\results\real-clients C:\augur\out\real-clients /E /NFL /NDL /NJH /NJS > nul",
        r"echo done> C:\augur\out\done.flag",
        r"shutdown /s /t 5",
    ]) + "\r\n"
    (stage / "inside.cmd").write_text(inside, encoding="ascii")
    config = wsb(args.memory_mb, [(HARNESS, r"C:\augur\harness"), (plugin_dir, r"C:\augur\plugin"),
                                  (jdk, r"C:\augur\jdk"), (python_home, r"C:\augur\python"),
                                  (stage, r"C:\augur\stage")],
                 out, r"cmd.exe /c C:\augur\stage\inside.cmd")
    (stage / "run.wsb").write_text(config, encoding="utf-8")
    print(f"starting Windows Sandbox ({args.memory_mb} MB, no network); stage {stage}", flush=True)
    subprocess.Popen([str(SANDBOX_EXE), str(stage / "run.wsb")])
    deadline = time.time() + args.timeout
    while time.time() < deadline and not (out / "done.flag").exists():
        time.sleep(5)
    if not (out / "done.flag").exists():
        print("the sandbox did not finish in time; close it from its window", file=sys.stderr)
        return 1
    dest = HARNESS / "results" / f"real-clients-sandbox-{run_id}"
    shutil.copytree(out, dest)
    log = (out / "run.log").read_text(encoding="utf-8", errors="replace").splitlines()
    print("\n".join(log[-30:]))
    print(f"results: {dest}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
