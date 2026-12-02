"""
Augur real-client runner: real vanilla Minecraft clients (1.21.1, or 1.21.4 through ViaVersion;
Fabric, headless via HeadlessMC) against the harness's local Paper 1.21.1 server.

Where run_tests.py uses scripted Mineflayer bots (prismarine physics, close to but not exactly
vanilla), this runner starts the real game. Its movement, packet order and rotation pipeline are
the vanilla client's own. A small input-driver mod (client/driver) presses keys and moves the mouse
like hardware does. It can replay recorded real players' inputs (VPT), fight another client with
human-like aim and clicking, or wander an obstacle course. With --third-party, official releases
of open-source client mods can be loaded into a client for detection tests (localhost only).

  python real_clients.py --accept-eula --scenario duel,wander,replay --duration 120

Each client writes its log to results/real-clients/<name>.log. Alerts come from the plugin's
alerts.jsonl and are summarised per player. Every client is legit unless its scenario says
otherwise, so any alert on a legit client is a false positive.
"""

from __future__ import annotations

import argparse
import glob
import json
import os
import random
import secrets
import shutil
import subprocess
import sys
import threading
import time
from pathlib import Path

import run_tests as rt
sys.path.insert(0, str(Path(__file__).resolve().parent / "client"))
from netjail import NetJail  # noqa: E402

CLIENT_DIR = rt.HARNESS / "client"
CLIENT_RUNTIME = CLIENT_DIR / "runtime"
CLIENT_CACHE = CLIENT_DIR / "cache"
DRIVER_DIR = CLIENT_DIR / "driver"
HMC_VERSION = "2.10.0"
HMC_JAR = CLIENT_CACHE / f"headlessmc-launcher-{HMC_VERSION}.jar"
HMC_SHA256 = "52bd5006f478377b3893011d458562977d38c65ead6d2b31089beb4d614f13cd"
HMC_URL = f"https://github.com/headlesshq/headlessmc/releases/download/{HMC_VERSION}/headlessmc-launcher-{HMC_VERSION}.jar"
VERSION = "fabric:1.21.1"
OUT_DIR = rt.RESULTS_DIR / "real-clients"
REPLAY_DIR = rt.HARNESS / "human-data" / "ticks"

# Options every client starts with: VPT players' settings (sensitivity 0.5, raw input), no pause
# on focus loss (headless windows are never focused), no first-launch screens.
OPTIONS = {
    "mouseSensitivity": "0.5",
    "rawMouseInput": "true",
    "pauseOnLostFocus": "false",
    "autoJump": "false",
    "toggleCrouch": "false",
    "toggleSprint": "false",
    "renderDistance": "4",
    "simulationDistance": "5",
    "maxFps": "60",
    "enableVsync": "false",
    "narrator": "0",
    "tutorialStep": "none",
    "onboardAccessibility": "false",
    "skipMultiplayerWarning": "true",
    "joinedFirstServer": "true",
    "soundCategory_master": "0.0",
    "fullscreen": "false",
}


def ensure_headlessmc() -> None:
    CLIENT_CACHE.mkdir(parents=True, exist_ok=True)
    if HMC_JAR.exists() and rt.sha256(HMC_JAR) == HMC_SHA256:
        return
    rt.log(f"downloading HeadlessMC {HMC_VERSION}")
    import urllib.request
    req = urllib.request.Request(HMC_URL, headers={"User-Agent": rt.USER_AGENT})
    tmp = HMC_JAR.with_suffix(".part")
    with urllib.request.urlopen(req, timeout=120) as r, tmp.open("wb") as f:
        shutil.copyfileobj(r, f)
    if rt.sha256(tmp) != HMC_SHA256:
        tmp.unlink()
        sys.exit("HeadlessMC jar failed SHA-256 verification")
    tmp.replace(HMC_JAR)


def write_hmc_config(java: Path, workdir: Path, mcdir: Path | None = None) -> None:
    """Each client gets its own HeadlessMC working directory: launches stage their files there and
    clean up after themselves, so parallel launches must not share it. Libraries and assets are
    shared (read-only after the first download)."""
    cfg = workdir / "HeadlessMC"
    cfg.mkdir(parents=True, exist_ok=True)
    (cfg / "config.properties").write_text("\n".join([
        "hmc.offline=true",
        f"hmc.java.versions={java.as_posix()}",
        "hmc.auto.download.java=false",
        f"hmc.mcdir={(mcdir or CLIENT_RUNTIME / 'mc').as_posix()}",
        "hmc.assets.dummy=true",
        "hmc.jline.enabled=false",
        "hmc.loglevel=WARNING",
    ]) + "\n", encoding="utf-8")


DRIVER_VERSION = "0.6.0"


def driver_jar(mc: str) -> Path:
    if mc == "1.21.1":
        return DRIVER_DIR / "build" / "libs" / f"augur-driver-{DRIVER_VERSION}.jar"
    tag = mc.replace(".", "")
    return DRIVER_DIR / f"build-mc{tag}" / "libs" / f"augur-driver-mc{tag}-{DRIVER_VERSION}.jar"


def build_driver(java: Path, mc: str = "1.21.1") -> Path:
    gradlew = DRIVER_DIR / ("gradlew.bat" if rt.IS_WINDOWS else "gradlew")
    env = dict(os.environ, JAVA_HOME=str(java.parent.parent))
    rt.log(f"building the input-driver mod for {mc}")
    if subprocess.run([str(gradlew), "build", f"-Pmc={mc}", "--console=plain", "-q"], cwd=DRIVER_DIR,
                      env=env).returncode != 0:
        sys.exit("driver mod build failed")
    return driver_jar(mc)


def jvm_value(v) -> str:
    """A system property value for the launcher's JVM argument string: spaces as "~", double quotes as
    %22, non-ASCII characters as %uXXXX (the driver decodes all three; 0.15.0)."""
    s = str(v).replace(" ", "~").replace(chr(34), "%22")
    return "".join(c if ord(c) < 128 else f"%u{ord(c):04x}" for c in s)


class JailSetup:
    """One client's process jail (client/appjail.py, Windows): an AppContainer with no network
    capability, inside a job object, working on the jail drive (read-only copies of the JDK, the
    launcher and the Minecraft libraries, plus a folder of its own that only its container may
    open), with a named-pipe relay as its only way to the game server. Every other connection is
    dropped by the operating system (and logged when it goes through Java's proxy settings)."""

    drive = None  # appjail.JailDrive, shared by every client of a run
    ro_java: Path
    ro_hmc: Path
    ro_mc: Path
    ro_relay: Path

    @classmethod
    def prepare(cls, java: Path) -> None:
        import appjail
        t0 = time.time()
        cls.drive = appjail.JailDrive()
        cls.ro_java = cls.drive.sync(java.parent.parent, "jdk") / "bin" / "java.exe"
        cls.ro_hmc = cls.drive.sync(HMC_JAR, "hmc.jar")
        cls.ro_mc = cls.drive.sync(CLIENT_RUNTIME / "mc", "mc")
        cls.ro_relay = cls.drive.sync(CLIENT_DIR / "jail" / "JailRelay.java", "relay/JailRelay.java")
        # Fabric remaps the vanilla game jar on first launch, and its remapper refuses a target that
        # Files.isWritable reports unwritable, which is what the JDK reports to an AppContainer
        # process (its access check reads the ACL without the integrity label, so the file counts as
        # medium integrity). The remapped vanilla jar from a client that only ever ran the input
        # driver is copied in instead; nothing else in .fabric needs that check.
        seed = CLIENT_RUNTIME / "game-wander_0"
        mods = sorted(p.name for p in (seed / "mods").glob("*.jar")) if (seed / "mods").exists() else []
        remapped = seed / ".fabric" / "remappedJars"
        if mods and all(m.startswith("augur-driver") for m in mods) and remapped.exists():
            cls.ro_remapped = cls.drive.sync(remapped, "fabric/remappedJars")
        else:
            cls.ro_remapped = None
            rt.log("jail: no vanilla remapped game jar to seed (run one unjailed vanilla client first)")
        rt.log(f"jail drive {cls.drive.root} ready in {time.time() - t0:.1f}s")

    @classmethod
    def finish(cls) -> None:
        if cls.drive is not None:
            cls.drive.close()

    def __init__(self, name: str, server_port: int):
        import appjail
        self.jail_module = appjail
        self.name = name
        self.java = self.ro_java
        self.jail = appjail.Jail(name)
        self.base = self.drive.client_dir(name)
        self.gamedir = self.base / "game"
        self.workdir = self.base / "hmc"
        self.tmpdir = self.base / "tmp"
        for d in (self.gamedir, self.workdir, self.tmpdir):
            d.mkdir(parents=True, exist_ok=True)
        if self.ro_remapped is not None:
            shutil.copytree(self.ro_remapped, self.gamedir / ".fabric" / "remappedJars", dirs_exist_ok=True)
        self.relay = appjail.PipeRelay(self.jail.sid, server_port)
        self.game_port = rt.free_port(26700 + (sum(map(ord, name)) % 400) * 2)
        self.proxy_port = rt.free_port(self.game_port + 1)
        self.relay_proc = None

    def grant(self) -> None:
        t0 = time.time()
        self.jail.allow(self.base, "F")
        rt.log(f"[{self.name}] jail {self.jail.name}: {self.base} granted in {time.time() - t0:.1f}s")

    def env(self) -> dict[str, str]:
        # System and profile variables only: tokens and credentials in the harness's environment
        # must not be readable inside the jail.
        return self.jail_module.minimal_env(self.tmpdir)

    def start_relay(self) -> None:
        self.relay_proc = self.jail.spawn(
            [str(self.java), "-XX:-UsePerfData", "-Xmx48m", f"-Djava.io.tmpdir={self.tmpdir}",
             f"-Duser.home={self.tmpdir}", str(self.ro_relay), self.relay.base, str(self.game_port),
             str(self.proxy_port), str(self.gamedir / "jail-net.jsonl")],
            cwd=self.tmpdir, env=self.env(), memory_mb=256, max_processes=2)
        ready = threading.Event()

        def pump() -> None:
            for line in self.relay_proc.stdout:
                if "ready" in line:
                    ready.set()
                if "stopped" in line or "Exception" in line:
                    rt.log(f"[{self.name}] {line.rstrip()}")

        threading.Thread(target=pump, daemon=True).start()
        if not ready.wait(60):
            rt.log(f"[{self.name}] jail relay did not start")

    def close(self) -> None:
        if self.relay_proc is not None:
            self.relay_proc.close()
        self.relay.close()
        self.jail.release()


class Client:
    def __init__(self, name: str, java: Path, driver: Path, port: int, props: dict[str, str],
                 extra_mods: list[Path], memory: str = "1200M", extra_jvm: list[str] | tuple = (),
                 jail: JailSetup | None = None):
        self.name = name
        self.jail = jail
        hmc_jar = HMC_JAR
        if jail is not None:
            # Everything the jailed launcher and game touch lives on the jail drive.
            java = jail.java
            hmc_jar = jail.ro_hmc
            self.gamedir = jail.gamedir
            self.workdir = jail.workdir
            write_hmc_config(java, self.workdir, jail.ro_mc)
        else:
            self.gamedir = CLIENT_RUNTIME / f"game-{name}"
            self.workdir = CLIENT_RUNTIME / f"hmc-{name}"
            write_hmc_config(java, self.workdir)
        # The game splits JVM arguments on spaces, so file arguments are relative to the game dir
        # (the game's working directory) and copied there.
        self.gamedir.mkdir(parents=True, exist_ok=True)
        props = dict(props)
        if "augur.driver.replay" in props:
            shutil.copy2(props["augur.driver.replay"], self.gamedir / "replay.csv")
            props["augur.driver.replay"] = "replay.csv"
        props.setdefault("augur.driver.trace", "augur-trace.log")
        self.proc: subprocess.Popen | None = None
        self.joined = threading.Event()
        self.log_path = OUT_DIR / f"{name}.log"
        mods = self.gamedir / "mods"
        shutil.rmtree(mods, ignore_errors=True)
        mods.mkdir(parents=True)
        # Clients keep their switched-on modules between runs (Wurst: wurst/enabled-hacks.json,
        # Meteor: meteor-client/ profiles): start every run with all of them off, so a chat
        # toggle switches a module on rather than off.
        (self.gamedir / "wurst" / "enabled-hacks.json").unlink(missing_ok=True)
        shutil.rmtree(self.gamedir / "meteor-client", ignore_errors=True)
        shutil.copy2(driver, mods / driver.name)
        self.has_mods = bool(extra_mods)
        for m in extra_mods:
            shutil.copy2(m, mods / m.name)
        (self.gamedir / "options.txt").write_text(
            "".join(f"{k}:{v}\n" for k, v in OPTIONS.items()), encoding="utf-8")
        self.tmpdir = jail.tmpdir if jail is not None else CLIENT_RUNTIME / f"tmp-{name}"
        self.tmpdir.mkdir(parents=True, exist_ok=True)
        (self.gamedir / "jail-net.jsonl").unlink(missing_ok=True)
        (self.gamedir / "netsink.jsonl").unlink(missing_ok=True)
        monitor_jvm: list[str] = []
        if os.environ.get("AUGUR_NETSINK"):
            # Windows Sandbox runs (client/sandbox): the netsink agent logs every host-name lookup and
            # connection target in the game JVM with the calling stack and points them at the VM's
            # fake internet. Relative paths: the game splits JVM arguments on spaces.
            shutil.copy2(os.environ["AUGUR_NETSINK"], self.gamedir / "netsink.jar")
            monitor_jvm = ["-javaagent:netsink.jar", "-Daugur.netsink.log=netsink.jsonl"]
        jail_jvm: list[str] = []
        launcher_jvm: list[str] = []
        game_port = port
        if jail is not None:
            # Inside the jail: the game reaches the server through the relay's loopback port, its
            # Java networking goes to the relay's refusing proxy, home and temp are its own (paths
            # relative to the game directory, since the game splits JVM arguments on spaces).
            game_port = jail.game_port
            jail_jvm = ["-XX:-UsePerfData", "-Duser.home=.", f"-Djava.io.tmpdir={self.tmpdir.as_posix()}",
                        "-Dhttp.proxyHost=127.0.0.1", f"-Dhttp.proxyPort={jail.proxy_port}",
                        "-Dhttps.proxyHost=127.0.0.1", f"-Dhttps.proxyPort={jail.proxy_port}",
                        "-DsocksProxyHost=127.0.0.1", f"-DsocksProxyPort={jail.proxy_port}",
                        "-Djava.net.useSystemProxies=false"]
            launcher_jvm = ["-XX:-UsePerfData", f"-Duser.home={self.workdir}", f"-Djava.io.tmpdir={self.tmpdir}"]
            jail.grant()
        # JVM arguments are split on spaces: encode spaces in values (the driver decodes "~"), and
        # double quotes (module names with spaces, 0.12.0) as %22 inside the launcher's quoted string.
        jvm = " ".join([f"-Xmx{memory}", "-Djava.awt.headless=true"] + list(extra_jvm) + jail_jvm + monitor_jvm +
                       [f"-D{k}={jvm_value(v)}" for k, v in props.items()])
        self.cmd = [str(java)] + launcher_jvm + [f"-Dhmc.offline.username={name}", f"-Dhmc.gamedir={self.gamedir.as_posix()}",
                    "-jar", str(hmc_jar), "--command",
                    f'launch {VERSION} -lwjgl --jvm "{jvm}" --game-args "--quickPlayMultiplayer 127.0.0.1:{game_port}"']

    def start(self) -> None:
        if self.jail is not None:
            self.jail.start_relay()
            self.proc = self.jail.jail.spawn(self.cmd, cwd=self.workdir, env=self.jail.env(),
                                             memory_mb=4096, max_processes=6)
        else:
            self.proc = subprocess.Popen(self.cmd, cwd=self.workdir, stdout=subprocess.PIPE,
                                         stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, text=True,
                                         encoding="utf-8", errors="replace", bufsize=1)
        threading.Thread(target=self._pump, daemon=True).start()

    def _pump(self) -> None:
        assert self.proc and self.proc.stdout
        with self.log_path.open("w", encoding="utf-8") as out:
            for line in self.proc.stdout:
                out.write(line)
                out.flush()
                if "[augur-driver] joined" in line:
                    self.joined.set()
                if "[augur-driver] refusing" in line or "Exception in thread" in line:
                    print(f"[{self.name}] {line.rstrip()}", flush=True)

    def collect(self) -> None:
        trace = self.gamedir / "augur-trace.log"
        if trace.exists():
            shutil.copy2(trace, OUT_DIR / f"{self.name}.trace")
        net = self.gamedir / "jail-net.jsonl"
        if net.exists():
            shutil.copy2(net, OUT_DIR / f"{self.name}.jail-net.jsonl")
        sink = self.gamedir / "netsink.jsonl"
        if sink.exists():
            shutil.copy2(sink, OUT_DIR / f"{self.name}.netsink.jsonl")
        if self.has_mods and (self.gamedir / "config").is_dir():
            # Third-party clients: the configuration they ended with (which options were on).
            shutil.copytree(self.gamedir / "config", OUT_DIR / f"{self.name}.config", dirs_exist_ok=True,
                            ignore=shutil.ignore_patterns("*.jar", "*.dll", "*.so", "*.dylib", "*.exe"))

    def stop(self) -> None:
        if self.jail is not None:
            if self.proc is not None:
                self.proc.close()  # ends every process in the client's job
            return
        if self.proc and self.proc.poll() is None:
            if rt.IS_WINDOWS:
                subprocess.run(["taskkill", "/T", "/F", "/PID", str(self.proc.pid)],
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            else:
                self.proc.kill()
            try:
                self.proc.wait(timeout=20)
            except subprocess.TimeoutExpired:
                pass


LOOT_ITEMS = ["diamond", "iron_ingot", "gold_ingot", "emerald", "apple", "bread", "arrow", "coal", "cobblestone",
              "oak_planks", "stick", "string", "feather", "redstone", "lapis_lazuli", "egg"]
FITTS_DATA = rt.HARNESS / "human-data" / "fitts-vpt.json"


def loot_items(r: random.Random) -> str:
    """0.13.0: a loot chest as SkyWars or dungeon chests look: 11-17 items scattered over 27 slots."""
    slots = sorted(r.sample(range(27), r.randint(11, 17)))
    return ",".join(f'{{Slot:{s}b,id:"minecraft:{LOOT_ITEMS[(s + i) % len(LOOT_ITEMS)]}",count:{1 + s % 5}}}'
                    for i, s in enumerate(slots))


def loot_chest(index: int) -> tuple[int, int, int]:
    return index * 200 + 2, -60, 2


def arena_commands(index: int, kind: str) -> list[str]:
    """Obstacles for an arena centred at x = index*200, z = 0 (flat world, ground at y = -61)."""
    x0 = index * 200
    y = -60
    cmds = [f"fill {x0 - 20} {y} {-20} {x0 + 20} {y + 8} {20} air"]
    if kind == "mine":
        # A large block of deepslate north of the spawn line with real diamond ores in it, for mining
        # tests (Probe/Ore keeps decoys in it: ore depth).
        # 49 x 40 x 49, filled in three slices (a fill is limited to 32768 blocks).
        r = random.Random(index)
        for z0 in (3, 19, 35):
            cmds += [f"fill {x0 - 24} {y} {z0} {x0 + 24} {y + 39} {z0 + 15} deepslate"]
        cmds += [f"setblock {x0 + r.randint(-22, 22)} {y + r.randint(0, 37)} {r.randint(5, 49)} deepslate_diamond_ore"
                 for _ in range(30)]
    if kind == "blocks":
        # A field of dirt around the spawn for block-breaking modules (two layers, a gap to stand in).
        cmds += [f"fill {x0 - 6} {y} {-6} {x0 + 6} {y + 1} {6} dirt",
                 f"fill {x0 - 1} {y} {-1} {x0 + 1} {y + 1} {1} air"]
    if kind == "pool":
        # Still water three deep, flowing water from a stream and a waterfall, waterlogged slabs and
        # kelp at the edge, an underwater ladder, and a shallow lava pool.
        cmds += [
            f"fill {x0 - 6} {y - 3} {-6} {x0 + 6} {y - 1} {6} water",
            f"fill {x0 - 6} {y - 1} {6} {x0 + 6} {y - 1} {6} oak_slab[waterlogged=true]",
            f"fill {x0 - 6} {y - 3} {-6} {x0 - 6} {y - 1} {-2} stone",
            f"fill {x0 - 5} {y - 3} {-6} {x0 - 5} {y - 1} {-2} ladder[facing=east,waterlogged=true]",
            f"fill {x0 + 2} {y - 3} {2} {x0 + 3} {y - 3} {3} kelp",
            f"fill {x0 + 8} {y} {-1} {x0 + 8} {y + 2} {1} stone",
            f"setblock {x0 + 8} {y + 3} {0} water",
            f"setblock {x0 - 9} {y} {-9} water",
            f"fill {x0 + 9} {y - 1} {7} {x0 + 11} {y - 1} {9} lava",
        ]
    if kind == "ride":
        # Mount course: a step row, slabs, a fence line, ice / packed ice / blue ice strips, soul
        # sand, a slime pad and a two-block pit to fall into (horses jump and step 1 block).
        cmds += [
            f"fill {x0 + 3} {y} {-8} {x0 + 3} {y} {8} stone",
            f"fill {x0 - 8} {y} {4} {x0 - 4} {y} {7} smooth_stone_slab",
            f"fill {x0 - 3} {y} {-10} {x0 + 3} {y} {-10} oak_fence",
            f"fill {x0 - 12} {y - 1} {-6} {x0 - 6} {y - 1} {-3} ice",
            f"fill {x0 - 12} {y - 1} {-2} {x0 - 6} {y - 1} {0} packed_ice",
            f"fill {x0 - 12} {y - 1} {1} {x0 - 6} {y - 1} {2} blue_ice",
            f"fill {x0 + 6} {y - 1} {4} {x0 + 9} {y - 1} {7} soul_sand",
            f"fill {x0 + 6} {y - 1} {-7} {x0 + 7} {y - 1} {-6} slime_block",
            f"fill {x0 + 9} {y - 2} {-3} {x0 + 12} {y - 1} {0} air",
        ]
    if kind == "crystal":
        # Crystal PvP: the ground layer of the arena is obsidian (crystals can be placed anywhere).
        cmds += [f"fill {x0 - 20} {y - 1} {-20} {x0 + 20} {y - 1} {20} obsidian"]
    if kind == "boat":
        # Boating: an ice field with blue ice lanes, a raised packed-ice deck to drive off (the boat
        # falls two blocks), and a water channel.
        cmds += [
            f"fill {x0 - 18} {y - 1} {-18} {x0 + 18} {y - 1} {18} ice",
            f"fill {x0 - 18} {y - 1} {-2} {x0 + 18} {y - 1} {2} blue_ice",
            f"fill {x0 + 6} {y} {6} {x0 + 14} {y + 1} {14} packed_ice",
            f"fill {x0 - 14} {y - 2} {6} {x0 - 6} {y - 1} {14} water",
        ]
    if kind == "riptide":
        # Riptide (0.10.0): open sky (rain), a pool three deep, a wall and a roofed corner (a ceiling
        # stops the 1.2-block lift; under a roof there is no rain).
        cmds += [
            f"fill {x0 + 4} {y - 3} {-5} {x0 + 12} {y - 1} {5} water",
            f"fill {x0 - 12} {y} {-12} {x0 - 12} {y + 5} {12} stone",
            f"fill {x0 - 8} {y + 2} {6} {x0 - 3} {y + 2} {11} stone",
        ]
    if kind == "tunnel":
        # Crawling (0.10.0): a field with a ceiling one block above the floor (only the 0.6-high
        # swimming pose fits), openings to stand up in, a 1.5-high strip (forced crouch), and slabs.
        cmds += [
            f"fill {x0 - 14} {y + 1} {-14} {x0 + 14} {y + 1} {14} stone",
            f"fill {x0 - 14} {y + 1} {-3} {x0 - 6} {y + 1} {-1} smooth_stone_slab[type=top]",
            f"fill {x0 + 3} {y + 1} {3} {x0 + 4} {y + 1} {4} air",
            f"fill {x0 - 9} {y + 1} {7} {x0 - 8} {y + 1} {8} air",
            f"fill {x0 + 8} {y} {-9} {x0 + 10} {y} {-7} smooth_stone_slab",
        ]
    if kind == "shallow":
        # 0.11.0: natural shallow water (a lake one block deep over dirt, a two-deep channel, grass
        # banks with plants), where real survival players wade with the sprint key held.
        # Staircases (cobblestone stairs, four blocks up, supported) to a platform, carpets at the
        # foot: survival players sprint up these into their houses.
        for sx, facing, step in ((10, "north", -1), (-10, "south", 1)):
            for i in range(4):
                z = step * i
                if i > 0:
                    cmds += [f"fill {x0 + sx - 1} {y} {z} {x0 + sx + 1} {y + i - 1} {z} cobblestone"]
                cmds += [f"fill {x0 + sx - 1} {y + i} {z} {x0 + sx + 1} {y + i} {z} cobblestone_stairs[facing={facing}]"]
            cmds += [f"fill {x0 + sx - 1} {y} {step * 4} {x0 + sx + 1} {y + 3} {step * 7} oak_planks",
                     f"fill {x0 + sx - 1} {y} {-step} {x0 + sx + 1} {y} {-step * 3} white_carpet"]
        cmds += [
            f"fill {x0 - 14} {y - 1} {-14} {x0 + 14} {y - 1} {14} water",
            f"fill {x0 - 14} {y - 2} {-14} {x0 + 14} {y - 2} {14} dirt",
            f"fill {x0 - 4} {y - 2} {-14} {x0 - 2} {y - 2} {14} water",
            f"fill {x0 - 4} {y - 3} {-14} {x0 - 2} {y - 3} {14} dirt",
            f"fill {x0 + 6} {y - 1} {-6} {x0 + 9} {y - 1} {6} grass_block",
            f"fill {x0 + 6} {y} {-6} {x0 + 9} {y} {6} short_grass",
            f"setblock {x0 + 3} {y - 1} {4} seagrass",
            f"setblock {x0 - 6} {y - 1} {-4} seagrass",
        ]
    if kind == "env":
        # 0.11.0: environments the engine exempted up to 0.10.0. Plants with a render offset over
        # the whole floor (short grass, ferns, flowers, tall grass), a bamboo grove and pointed
        # dripstone; a scaffolding tower with a bridge hanging over air (bottom scaffolding: sneaking
        # on it drops onto its bottom slab); a down (magma) and an up (soul sand) bubble-column
        # elevator in glass; a powder snow pit two deep.
        r = random.Random(index * 7 + 1)
        cmds += [f"fill {x0 - 16} {y} {-16} {x0 + 16} {y} {16} short_grass replace air"]
        for _ in range(60):
            cmds += [f"setblock {x0 + r.randint(-15, 15)} {y} {r.randint(-15, 15)} "
                     f"{r.choice(['fern', 'dandelion', 'poppy', 'cornflower', 'oxeye_daisy', 'azure_bluet'])}"]
        for _ in range(12):
            tx, tz = x0 + r.randint(-14, 14), r.randint(-14, 14)
            cmds += [f"setblock {tx} {y} {tz} tall_grass[half=lower]", f"setblock {tx} {y + 1} {tz} tall_grass[half=upper]"]
        for bx in range(10, 13):
            for bz in range(-11, -8):
                if (bx + bz) % 2 == 0:
                    cmds += [f"fill {x0 + bx} {y} {bz} {x0 + bx} {y + 3} {bz} bamboo[age=1]"]
        cmds += [f"fill {x0 - 12} {y - 1} {10} {x0 - 10} {y - 1} {12} dripstone_block",
                 f"setblock {x0 - 12} {y} {10} pointed_dripstone[vertical_direction=up,thickness=tip]",
                 f"setblock {x0 - 10} {y} {12} pointed_dripstone[vertical_direction=up,thickness=tip]",
                 f"setblock {x0 - 11} {y} {11} pointed_dripstone[vertical_direction=up,thickness=frustum]",
                 f"setblock {x0 - 11} {y + 1} {11} pointed_dripstone[vertical_direction=up,thickness=tip]"]
        # Scaffolding: a tower at (5, 5) six high and a three-long bridge east at its top.
        cmds += [f"fill {x0 + 5} {y} {5} {x0 + 5} {y + 5} {5} scaffolding",
                 f"fill {x0 + 6} {y + 5} {5} {x0 + 8} {y + 5} {5} scaffolding",
                 f"fill {x0 + 4} {y} {7} {x0 + 4} {y + 2} {7} scaffolding",
                 f"fill {x0 + 3} {y + 2} {7} {x0 + 2} {y + 2} {7} scaffolding"]
        # Bubble columns: glass shafts eight high at (-5, -5) (magma: drags down) and (-9, -5) (soul sand: up).
        for cx, floor in ((-5, "magma_block"), (-9, "soul_sand")):
            cmds += [f"fill {x0 + cx - 1} {y - 1} {-6} {x0 + cx + 1} {y + 7} {-4} glass",
                     f"setblock {x0 + cx} {y - 1} {-5} {floor}",
                     f"fill {x0 + cx} {y} {-5} {x0 + cx} {y + 7} {-5} water"]
        # Powder snow: a 5x5 pit two deep at (-10..-6, 4..8).
        cmds += [f"fill {x0 - 10} {y - 2} {4} {x0 - 6} {y - 1} {8} powder_snow"]
    if kind == "solid":
        # 0.12.0: what the engine skipped or could not see before. Trapdoor ladders (a wall with
        # ladders facing north and open trapdoors facing north above them: climbable), the same
        # with a trapdoor facing east (not climbable: players fall off the top); closed shulker
        # boxes as a one-high step and a two-high wall (exempt before, whether open or shut);
        # parked boats and a chest boat (not modelled before: standing on one was unexplained;
        # players push them, and a boat beside a player pushes it back); a shulker with no AI.
        cmds += [f"kill @e[type={t},x={x0 - 20},y={y - 2},z=-20,dx=40,dy=12,dz=40]"
                 for t in ("minecraft:boat", "minecraft:chest_boat", "minecraft:shulker")]
        cmds += [f"fill {x0 - 8} {y} {10} {x0 - 4} {y + 6} {10} stone",
                 f"fill {x0 - 8} {y} {9} {x0 - 4} {y + 3} {9} ladder[facing=north]",
                 f"fill {x0 - 8} {y + 4} {9} {x0 - 4} {y + 4} {9} oak_trapdoor[facing=north,open=true,half=bottom]",
                 f"fill {x0 - 2} {y} {10} {x0 - 1} {y + 6} {10} stone",
                 f"fill {x0 - 2} {y} {9} {x0 - 1} {y + 3} {9} ladder[facing=north]",
                 f"fill {x0 - 2} {y + 4} {9} {x0 - 1} {y + 4} {9} spruce_trapdoor[facing=east,open=true,half=bottom]",
                 f"fill {x0 + 4} {y} {4} {x0 + 8} {y} {4} shulker_box[facing=up]",
                 f"fill {x0 + 4} {y} {-4} {x0 + 8} {y + 1} {-4} white_shulker_box[facing=north]",
                 f"setblock {x0 + 10} {y} {-8} purple_shulker_box[facing=east]",
                 f"summon minecraft:boat {x0 + 3}.0 {y} -9.0 {{Type:\"oak\"}}",
                 f"summon minecraft:boat {x0 - 3}.0 {y} -9.0 {{Type:\"birch\"}}",
                 f"summon minecraft:chest_boat {x0}.5 {y} 13.5 {{Type:\"spruce\"}}",
                 f"summon minecraft:shulker {x0 + 11} {y} 8 {{NoAI:1b,Peek:0b}}"]
    if kind == "mobs":
        # 0.14.0: mobs push players on the client exactly as players do (every living entity's
        # aiStep pushes the players its box overlaps); the engine modelled only players before.
        # A fenced pen with wandering animals (two-wide openings), a packed villager hall (no AI),
        # standing mobs of other sizes (a size-2 slime, an iron golem, a horse, a baby zombie), and
        # a parrot and an armor stand, which never push.
        r = random.Random(index * 13 + 5)
        cmds += [f"kill @e[type=!minecraft:player,x={x0 - 22},y={y - 2},z=-22,dx=44,dy=14,dz=44]"]
        cmds += [f"fill {x0 + 2} {y} {2} {x0 + 14} {y} {2} oak_fence",
                 f"fill {x0 + 2} {y} {14} {x0 + 14} {y} {14} oak_fence",
                 f"fill {x0 + 2} {y} {2} {x0 + 2} {y} {14} oak_fence",
                 f"fill {x0 + 14} {y} {2} {x0 + 14} {y} {14} oak_fence",
                 f"fill {x0 + 7} {y} {2} {x0 + 8} {y} {2} air",
                 f"fill {x0 + 2} {y} {7} {x0 + 2} {y} {8} air",
                 f"fill {x0 + 14} {y} {9} {x0 + 14} {y} {10} air"]
        for i in range(14):
            t = ["cow", "sheep", "pig", "chicken", "goat", "llama", "mooshroom"][i % 7]
            cmds += [f"summon minecraft:{t} {x0 + r.uniform(3.5, 13.5):.2f} {y} {r.uniform(3.5, 13.5):.2f}"]
        # Villager hall: 3 x 3 of villagers 0.7 apart (crowd pushes), west of the spawn.
        for i in range(3):
            for j in range(3):
                cmds += [f"summon minecraft:villager {x0 - 8 + i * 0.7:.2f} {y} {-6 + j * 0.7:.2f} {{NoAI:1b}}"]
        cmds += [f"summon minecraft:slime {x0 - 4.5} {y} {6.5} {{NoAI:1b,Size:1}}",
                 f"summon minecraft:iron_golem {x0 - 9.5} {y} {6.5} {{NoAI:1b}}",
                 f"summon minecraft:horse {x0 + 5.5} {y} {-8.5} {{NoAI:1b}}",
                 f"summon minecraft:zombie {x0 + 9.5} {y} {-5.5} {{NoAI:1b,IsBaby:1b}}",
                 f"summon minecraft:husk {x0 + 11.5} {y} {-9.5} {{NoAI:1b}}",
                 f"summon minecraft:parrot {x0 - 12.5} {y} {-10.5} {{NoAI:1b}}",
                 f"summon minecraft:armor_stand {x0 - 14.5} {y} {-10.5}"]
    if kind == "loot":
        x, y0, z = loot_chest(index)
        cmds += [f"setblock {x} {y0} {z} chest{{Items:[{loot_items(random.Random(index))}]}} replace"]
    if kind in ("course", "replay"):
        cmds += [
            # stairs up to a platform, slabs, a step, a ladder wall, a 2-block gap
            f"fill {x0 + 4} {y} {-6} {x0 + 6} {y} {-6} oak_stairs[facing=south]",
            f"fill {x0 + 4} {y} {-7} {x0 + 6} {y + 1} {-9} stone",
            f"fill {x0 - 8} {y} {4} {x0 - 4} {y} {6} smooth_stone_slab",
            f"fill {x0 - 2} {y} {8} {x0 + 2} {y} {8} stone",
            f"fill {x0 + 8} {y} {2} {x0 + 8} {y + 4} {4} stone",
            f"fill {x0 + 7} {y} {2} {x0 + 7} {y + 4} {4} ladder[facing=west]",
            f"fill {x0 - 10} {y} {-4} {x0 - 9} {y + 1} {-2} cobblestone",
            f"fill {x0 + 12} {y - 1} {-3} {x0 + 13} {y - 1} {3} air",
        ]
    return cmds


def clickcrystals_config(gamedir: Path, enabled: list[str]) -> None:
    """ClickCrystals keeps module states in .clickcrystals/config.json (moduleEntries.<id>
    .booleanEntries.module-enabled). Its chat commands did not reach it headless (its command hook
    never saw the driver's messages), so modules are switched on here before launch, and every
    other module off, as Wurst's and Meteor's states are reset."""
    path = gamedir / ".clickcrystals" / "config.json"
    if not path.exists() and not enabled:
        return
    cfg = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}
    entries = cfg.setdefault("moduleEntries", {})
    for mid, entry in entries.items():
        entry.setdefault("booleanEntries", {})["module-enabled"] = mid in enabled
    for mid in enabled:
        entry = entries.setdefault(mid, {"id": mid, "objectEntries": {}, "integerEntries": {},
                                         "doubleEntries": {}, "booleanEntries": {}, "stringEntries": {}})
        entry["booleanEntries"]["module-enabled"] = True
        entry["booleanEntries"]["module-game-join-disable"] = False
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(cfg), encoding="utf-8")


def crystal_loadout(n: str) -> list[str]:
    """Crystal PvP inventory: crystals (hotbar 1), obsidian, a sword, hotbar totems for double-hand
    modules, ten totems in the inventory and one in the offhand."""
    cmds = [f"clear {n}",
            f"item replace entity {n} hotbar.0 with minecraft:end_crystal 64",
            f"item replace entity {n} hotbar.1 with minecraft:obsidian 64",
            f"item replace entity {n} hotbar.2 with minecraft:diamond_sword",
            f"item replace entity {n} hotbar.3 with minecraft:totem_of_undying",
            f"item replace entity {n} hotbar.4 with minecraft:totem_of_undying",
            f"item replace entity {n} hotbar.5 with minecraft:respawn_anchor 16",
            f"item replace entity {n} hotbar.6 with minecraft:glowstone 64",
            f"item replace entity {n} weapon.offhand with minecraft:totem_of_undying"]
    cmds += [f"item replace entity {n} inventory.{i} with minecraft:totem_of_undying" for i in range(10)]
    return cmds


def mace_loadout(n: str) -> list[str]:
    """Mace PvP inventory (0.9.0): sword, axe, a Wind Burst mace, wind charges, an elytra, an iron
    chestplate worn."""
    return [f"clear {n}",
            f"item replace entity {n} hotbar.0 with minecraft:iron_sword",
            f"item replace entity {n} hotbar.1 with minecraft:iron_axe",
            f"item replace entity {n} hotbar.2 with minecraft:mace[minecraft:enchantments={{levels:{{\"minecraft:wind_burst\":1}}}}]",
            f"item replace entity {n} hotbar.3 with minecraft:wind_charge 64",
            f"item replace entity {n} hotbar.4 with minecraft:snowball 16",
            f"item replace entity {n} hotbar.5 with minecraft:elytra",
            f"item replace entity {n} armor.chest with minecraft:iron_chestplate"]


MACE_RESUPPLY = ["item replace entity {n} hotbar.3 with minecraft:wind_charge 64"]


CRYSTAL_RESUPPLY = ["item replace entity {n} hotbar.0 with minecraft:end_crystal 64",
                    "item replace entity {n} hotbar.1 with minecraft:obsidian 64",
                    "give {n} minecraft:totem_of_undying 2"]


def activation_time(name: str) -> float | None:
    """Epoch seconds of the client's first driver chat command (a third-party module switched on)."""
    log_path = OUT_DIR / f"{name}.log"
    if not log_path.exists():
        return None
    import datetime
    import re
    for line in log_path.open(encoding="utf-8", errors="replace"):
        if "[augur-driver] chat " in line:
            m = re.match(r"\[(\d\d):(\d\d):(\d\d)\]", line)
            if m:
                now = datetime.datetime.now()
                t = now.replace(hour=int(m.group(1)), minute=int(m.group(2)), second=int(m.group(3)), microsecond=0)
                if t > now + datetime.timedelta(minutes=5):
                    # The log line is from before midnight and the run ended after it (round 16).
                    t -= datetime.timedelta(days=1)
                return t.timestamp()
    return None


def summarize(alerts_path: Path, clients: dict[str, dict], joined: dict[str, bool] | None = None) -> dict:
    rows = rt.load_jsonl(alerts_path)
    out = {}
    for name, meta in clients.items():
        mine = [r for r in rows if r.get("player") == name and r.get("event") == "violation"]
        alerts = [r for r in mine if r.get("alert")]
        counts: dict[str, int] = {}
        for r in mine:
            k = f"{r.get('check')}/{r.get('type')}" + (" (alert)" if r.get("alert") else "")
            counts[k] = counts.get(k, 0) + 1
        on = activation_time(name) if not meta["legit"] else None
        ttf = None
        if alerts and on is not None:
            ttf = round(alerts[0]["time"] / 1000.0 - on, 1)
        guards: dict[str, int] = {}
        for r in rows:
            if r.get("player") == name and r.get("event") == "guard":
                guards[r.get("guard", "?")] = guards.get(r.get("guard", "?"), 0) + 1
        out[name] = {"legit": meta["legit"], "scenario": meta["scenario"], "violations": counts,
                     "joined": True if joined is None else joined.get(name, False),
                     "guards": guards,
                     "alerted": bool(alerts), "first_alert": alerts[0] if alerts else None,
                     "first_alert_check": f"{alerts[0].get('check')}/{alerts[0].get('type')}" if alerts else None,
                     "seconds_to_alert": ttf}
    return out


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--accept-eula", action="store_true")
    p.add_argument("--scenario", default="duel,wander,crowd,replay",
                   help="comma list: duel, wander, crowd, replay, swim, crystal, mace, riptide, crawl, env, solid, ely")
    p.add_argument("--duration", type=int, default=120, help="seconds every client plays")
    p.add_argument("--replays", type=int, default=4, help="clients replaying recorded players")
    p.add_argument("--seed", type=int, default=1)
    p.add_argument("--skip-build", action="store_true")
    p.add_argument("--third-party", default="", help="json file describing third-party client tests")
    p.add_argument("--mc-version", default="1.21.1",
                   help="game version of the clients (1.21.1, or 1.21.4 through ViaVersion on the 1.21.1 server)")
    p.add_argument("--memory", default="3G")
    p.add_argument("--sim-trace", action="store_true", help="log every movement packet's prediction to telemetry")
    p.add_argument("--no-mob-pushes", action="store_true", help="the 0.13.0 engine's pushes (players only), for comparisons")
    p.add_argument("--jail", action="store_true",
                   help="run every client inside its own AppContainer and job object (files, network, "
                        "clipboard, processes); the game reaches the server only through a pipe relay")
    p.add_argument("--netjail", action="store_true",
                   help="route every client's Java networking into a local jail that logs and refuses it")
    p.add_argument("--vehicle-trace", action="store_true", help="log every VEHICLE_MOVE the vehicle checks see")
    p.add_argument("--animals", action="store_true", help="allow animals (mounts for ride scenarios); natural spawning stays off")
    p.add_argument("--teleport-every", type=int, default=20, help="seconds between test teleports (0 = off)")
    p.add_argument("--join-timeout", type=int, default=240, help="seconds to wait for every client to join")
    p.add_argument("--record", action="store_true",
                   help="turn on Augur's gameplay recorder for every client (results/real-clients/recordings)")
    args = p.parse_args()
    global VERSION
    VERSION = f"fabric:{args.mc_version}"

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    java = rt.find_java21()
    ensure_headlessmc()
    write_hmc_config(java, CLIENT_RUNTIME)
    if args.skip_build:
        jars = sorted((rt.ANTICHEAT / "build" / "libs").glob("Augur-*.jar"))
        plugin = [j for j in jars if not j.name.endswith("-thin.jar")][-1]
        driver = driver_jar(args.mc_version)
    else:
        plugin = rt.build_plugin(java, False)
        driver = build_driver(java, args.mc_version)
    paper = rt.ensure_paper()
    port = rt.free_port(25599)
    rcon_port = rt.free_port(25598)
    # A newer client joins through ViaVersion, as it would on a real 1.21.1 server.
    via = rt.ensure_viaversion() if args.mc_version != "1.21.1" else None
    rt.prepare_server(paper, plugin, port, rcon_port, secrets.token_hex(12), args.accept_eula, via)
    if args.sim_trace:
        cfg = rt.SERVER_DIR / "plugins" / "Augur" / "config.yml"
        text = cfg.read_text(encoding="utf-8")
        text = text.replace("    trace: false            # every movement packet", "    trace: true             # every movement packet")
        cfg.write_text(text, encoding="utf-8")
    if args.no_mob_pushes:
        cfg = rt.SERVER_DIR / "plugins" / "Augur" / "config.yml"
        text = cfg.read_text(encoding="utf-8")
        assert "    mob-pushes: true" in text
        cfg.write_text(text.replace("    mob-pushes: true", "    mob-pushes: false", 1), encoding="utf-8")
    if args.record:
        cfg = rt.SERVER_DIR / "plugins" / "Augur" / "config.yml"
        text = cfg.read_text(encoding="utf-8")
        text = text.replace("recorder:\n  enabled: false\n  all-players: false",
                            "recorder:\n  enabled: true\n  all-players: true")
        cfg.write_text(text, encoding="utf-8")
        shutil.rmtree(rt.SERVER_DIR / "plugins" / "Augur" / "recordings", ignore_errors=True)
    if args.vehicle_trace:
        cfg = rt.SERVER_DIR / "plugins" / "Augur" / "config.yml"
        text = cfg.read_text(encoding="utf-8")
        for key in ("vehicle-speed:", "vehicle-fly:"):
            text = text.replace(f"  {key}", f"  {key}\n    trace: true", 1)
        cfg.write_text(text, encoding="utf-8")
    mobs = "mobs" in args.scenario
    if args.animals or mobs:
        # Mounts are animals: vanilla discards every animal each tick while spawn-animals is off
        # (and every villager while spawn-npcs is off: the mobs scenario's hall).
        props = rt.SERVER_DIR / "server.properties"
        text = props.read_text(encoding="utf-8").replace("spawn-animals=false", "spawn-animals=true")
        if mobs:
            text = text.replace("spawn-npcs=false", "spawn-npcs=true")
        props.write_text(text, encoding="utf-8")
    server = rt.Server(java, args.memory)
    server.start()
    server.wait_ready(240)
    if args.animals or mobs:
        server.command("gamerule doMobSpawning false")
        server.command("gamerule doTraderSpawning false")
        server.command("gamerule doPatrolSpawning false")
        server.command("kill @e[type=!minecraft:player]")
    if mobs:
        # Peaceful removes hostile mobs (the scenario's zombie, husk and slime have no AI).
        server.command("difficulty normal")
    if "riptide" in args.scenario:
        server.command("weather rain 1000000")
    if "crystal" in args.scenario or args.third_party:
        # Explosions do no damage on peaceful, and crystal auras compute the damage before they
        # act (Meteor's min-damage): crystal PvP needs a real difficulty. No hostile mobs spawn
        # (spawn-monsters=false).
        server.command("difficulty normal")

    rng = random.Random(args.seed)
    specs: list[tuple[str, dict[str, str], list[Path], dict]] = []
    arena = 0
    scenarios = [s for s in args.scenario.split(",") if s]
    if "duel" in scenarios:
        for side in ("a", "b"):
            specs.append((f"duel_{side}", {"augur.driver.mode": "fight", "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": "duel", "arena": arena, "kind": "flat"}))
        arena += 1
    if "wander" in scenarios:
        for i in range(2):
            specs.append((f"wander_{i}", {"augur.driver.mode": "wander", "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": "wander", "arena": arena, "kind": "course"}))
            arena += 1
    if "crowd" in scenarios:
        # Spawn crowds: several players teleported onto one spot push each other apart.
        for i in range(4):
            specs.append((f"crowd_{i}", {"augur.driver.mode": "wander", "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": "crowd", "arena": arena, "kind": "flat", "stack": True}))
        arena += 1
    if "crystal" in scenarios:
        # Legit crystal PvP: two people placing and breaking crystals at each other on obsidian, with
        # lethal damage every 15 s (totem pops, refilled through the inventory screen).
        for side in ("a", "b"):
            specs.append((f"crystal_{side}", {"augur.driver.mode": "crystal", "augur.driver.seed": str(rng.randrange(1 << 30)),
                                              "augur.driver.spacing": "3.2"},
                          [], {"legit": True, "scenario": "crystal", "arena": arena, "kind": "crystal",
                               "loadout": "crystal", "pops": True}))
        arena += 1
    if "mace" in scenarios:
        # Legit mace PvP (0.9.0): dropped above each other in turn every 6 s (smashes, Wind Burst),
        # manual attribute swaps at recorded players' timing, wind-charge jumps by mouse.
        for side in ("a", "b"):
            specs.append((f"mace_{side}", {"augur.driver.mode": "mace", "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": "mace", "arena": arena, "kind": "mace", "loadout": "mace"}))
        arena += 1
    if "swim" in scenarios:
        # Swimmers in and around a pool: plain, Depth Strider III, Dolphin's Grace, and plain again.
        extras = [[], ["item replace entity {n} armor.feet with minecraft:diamond_boots"
                       "[enchantments={levels:{depth_strider:3}}]"],
                  ["effect give {n} minecraft:dolphins_grace infinite 0 true"], []]
        for i, extra in enumerate(extras):
            specs.append((f"swim_{i}", {"augur.driver.mode": "swim", "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": "swim" + ("+strider" if i == 1 else "+dolphin" if i == 2 else ""),
                               "arena": arena, "kind": "pool", "extra": extra}))
        arena += 1
    if "riptide" in scenarios:
        # Riptide (0.10.0) in rain and water: riptide I and III, charged 11-20 ticks at random looks.
        for i, level in enumerate((3, 1, 3)):
            specs.append((f"riptide_{i}", {"augur.driver.mode": "riptide", "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": f"riptide{level}", "arena": arena, "kind": "riptide",
                               "extra": [f"item replace entity {{n}} hotbar.0 with minecraft:trident"
                                         f"[enchantments={{levels:{{riptide:{level},unbreaking:3}}}}]"]}))
        arena += 1
    if "shallow" in scenarios:
        # Wading and sprint-swimming in water one and two blocks deep (survival players' lakes).
        for i in range(3):
            specs.append((f"shallow_{i}", {"augur.driver.mode": "swim" if i < 2 else "wander",
                                           "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": "shallow", "arena": arena, "kind": "shallow"}))
        arena += 1
    if "env" in scenarios:
        # 0.11.0: plants, bamboo, dripstone, scaffolding, bubble columns and powder snow (simulated
        # since 0.11.0, exempt before). Teleports rotate through the features; two of the four
        # wear leather boots (they walk on powder snow), two sink in and freeze.
        for i in range(4):
            boots = i % 2 == 0
            specs.append((f"env_{i}", {"augur.driver.mode": "swim" if i == 3 else "wander",
                                       "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": "env" + ("+boots" if boots else ""), "arena": arena,
                               "kind": "env",
                               "extra": ["item replace entity {n} armor.feet with minecraft:leather_boots"] if boots else []}))
        arena += 1
    if "ely" in scenarios:
        # 0.12.0: "Ely Bounce" (a public bypass report): chained sprint jumps and elytra glides with
        # vanilla inputs, which build up speed legally. Legit: any alert is a false positive.
        for i in range(2):
            specs.append((f"ely_{i}", {"augur.driver.mode": "elybounce", "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": "ely bounce", "arena": arena + i, "kind": "flat",
                               "extra": ["item replace entity {n} armor.chest with minecraft:elytra"]}))
        arena += 2
    if "solid" in scenarios:
        # 0.12.0: trapdoor ladders, closed shulker boxes, parked boats and a shulker (exempt or not
        # modelled before 0.12.0). Teleports rotate through them.
        for i in range(4):
            specs.append((f"solid_{i}", {"augur.driver.mode": "wander", "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": "solid", "arena": arena, "kind": "solid"}))
        arena += 1
    if "mobs" in scenarios:
        # 0.14.0: mob pushes (see arena_commands). Teleports rotate through the pen, the villager
        # hall and the standing mobs.
        for i in range(4):
            specs.append((f"mobs_{i}", {"augur.driver.mode": "wander", "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": "mobs", "arena": arena, "kind": "mobs"}))
        arena += 1
    if "loot" in scenarios:
        # 0.13.0: Inventory/Fitts. Legit hands take every item of a scattered loot chest, each move
        # as long as a real player's move of the same length (VPT recordings). One chest per client.
        for i in range(2):
            specs.append((f"loot_{i}", {"augur.driver.mode": "loot", "augur.driver.fitts": str(FITTS_DATA),
                                        "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": "loot (real hands' timing)", "arena": arena + i, "kind": "loot"}))
        arena += 2
    if "scale" in scenarios:
        # 0.13.0: the player's own scale attribute is simulated (exempt before). Small players on the
        # obstacle course, large ones among the trapdoor ladders, shulker boxes and boats, and one whose
        # scale the server keeps changing.
        for i, (scale, kind) in enumerate(((0.5, "course"), (0.75, "course"), (1.5, "solid"), (2.0, "solid"), (1.0, "course"))):
            specs.append((f"scale_{i}", {"augur.driver.mode": "wander", "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": f"scale {scale}" if i < 4 else "scale changing", "arena": arena + (i // 2),
                               "kind": kind, "scale_cycle": i == 4,
                               "extra": [f"attribute {{n}} minecraft:generic.scale base set {scale}"]}))
        arena += 3
    if "crawl" in scenarios:
        # Crawling (0.10.0): walking, strafing, jumping and sprint attempts in a one-block gap.
        for i in range(2):
            specs.append((f"crawl_{i}", {"augur.driver.mode": "wander", "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": "crawl", "arena": arena, "kind": "tunnel"}))
        arena += 1
    if "replay" in scenarios:
        csvs = sorted(glob.glob(str(REPLAY_DIR / "*.csv")))
        if not csvs:
            sys.exit(f"no replay CSVs in {REPLAY_DIR}; see human-data/README.md")
        for i, path in enumerate(rng.sample(csvs, min(args.replays, len(csvs)))):
            specs.append((f"replay_{i}", {"augur.driver.mode": "replay", "augur.driver.replay": path,
                                          "augur.driver.seed": str(rng.randrange(1 << 30))},
                          [], {"legit": True, "scenario": "replay:" + Path(path).stem, "arena": arena, "kind": "replay"}))
            arena += 1
    if args.third_party:
        tp = json.loads(Path(args.third_party).read_text(encoding="utf-8"))
        for t in tp["clients"]:
            mods = [Path(m) for m in t.get("mods", [])]
            for m in mods:
                if not m.is_file() and Path(str(m) + ".vault").is_file():
                    sys.exit(f"{m} is a sealed third-party client (client/vault.py): it runs only inside "
                             f"Windows Sandbox, through client/sandbox/run_in_sandbox.py")
            props = {"augur.driver.mode": t.get("mode", "approach"), "augur.driver.chat": ";".join(t.get("chat", [])),
                     "augur.driver.seed": str(rng.randrange(1 << 30))}
            props.update({f"augur.driver.{k}": str(v) for k, v in t.get("driver", {}).items()})
            if t.get("mode") == "replay":
                csvs = sorted(glob.glob(str(REPLAY_DIR / t.get("replay_glob", "8xx__*.csv"))))
                props["augur.driver.replay"] = rng.choice(csvs)
            specs.append((t["name"], props, mods, {"legit": bool(t.get("legit", False)),
                                                   "scenario": t.get("scenario", "third-party"),
                                                   "arena": arena, "kind": t.get("arena", "flat"),
                                                   "expected": t.get("expected", []),
                                                   "extra": t.get("extra", []),
                                                   "loadout": t.get("loadout"), "pops": bool(t.get("pops", False))}))
            if t.get("opponent", True):
                crystal_opp = t.get("arena") == "crystal"
                mace_opp = t.get("arena") == "mace"
                specs.append((f"opp_{t['name']}"[:16], {"augur.driver.mode": "crystal" if crystal_opp else "mace" if mace_opp else "fight",
                                                         "augur.driver.seed": str(rng.randrange(1 << 30))},
                              [], {"legit": True, "scenario": "opponent", "arena": arena,
                                   "kind": "crystal" if crystal_opp else "mace" if mace_opp else "flat",
                                   "loadout": "crystal" if crystal_opp else "mace" if mace_opp else None,
                                   "pops": crystal_opp}))
            arena += 1

    # Which mods every client loads (the sandbox report's vanilla baseline = clients with none).
    (OUT_DIR / "clients.json").write_text(json.dumps(
        {name: {"mods": [Path(jar).name for jar in mods], "legit": info["legit"], "scenario": info["scenario"]}
         for name, _, mods, info in specs}, indent=1), encoding="utf-8")
    cc_modules = {}
    if args.third_party:
        for t in json.loads(Path(args.third_party).read_text(encoding="utf-8"))["clients"]:
            cc_modules[t["name"]] = t.get("clickcrystals_modules", [])

    jail = NetJail(OUT_DIR / "netjail.jsonl") if args.netjail else None
    if jail is not None:
        (OUT_DIR / "netjail.jsonl").unlink(missing_ok=True)
    clients: list[Client] = []
    meta: dict[str, dict] = {}
    if args.jail and jail is not None:
        sys.exit("--jail and --netjail are exclusive: the AppContainer jail has its own refusing proxy")
    for name, props, mods, m in specs:
        jail_args = NetJail.jvm_args(jail.listen(name)) if jail is not None else []
        if args.jail and JailSetup.drive is None:
            JailSetup.prepare(java)
        setup = JailSetup(name, port) if args.jail else None
        c = Client(name, java, driver, port, props, mods, extra_jvm=jail_args, jail=setup)
        clickcrystals_config(c.gamedir, cc_modules.get(name, []))
        clients.append(c)
        meta[name] = m
        c.start()
        if c.jail is None and c.proc is not None:
            # Launcher process ids, for the sandbox report's process tree (client/sandbox).
            pids = {x.name: x.proc.pid for x in clients if x.proc is not None and x.jail is None}
            (OUT_DIR / "pids.json").write_text(json.dumps(pids), encoding="utf-8")
        time.sleep(4)  # stagger launches

    try:
        deadline = time.time() + args.join_timeout
        for c in clients:
            if not c.joined.wait(max(1.0, deadline - time.time())):
                rt.log(f"{c.name} did not join; see {c.log_path}")
        # Arenas: teleport, wait for chunks, build, teleport again (chunks must be loaded to fill).
        by_arena: dict[int, list[str]] = {}
        for name, m in meta.items():
            by_arena.setdefault(m["arena"], []).append(name)
        for a, names in by_arena.items():
            for k, n in enumerate(names):
                server.command(f"tp {n} {a * 200 + (k * 4 - 2) + 0.5} -60 0.5")
        time.sleep(5)
        for a, names in by_arena.items():
            for cmd in arena_commands(a, meta[names[0]]["kind"]):
                server.command(cmd)
            for k, n in enumerate(names):
                spread = 0 if meta[n].get("stack") else k * 4 - 2
                server.command(f"tp {n} {a * 200 + spread + 0.5} -60 0.5")
                server.command(f"gamemode survival {n}")
                crystal = meta[n].get("loadout") == "crystal"
                # Crystal PvP loadouts keep 80% resistance (not 100%), so lethal damage pops totems.
                server.command(f"effect give {n} minecraft:resistance infinite {3 if crystal else 255} true")
                server.command(f"effect give {n} minecraft:saturation infinite 255 true")
                server.command(f"effect give {n} minecraft:water_breathing infinite 0 true")
                server.command(f"effect give {n} minecraft:fire_resistance infinite 0 true")
                if crystal:
                    server.command(f"effect give {n} minecraft:regeneration infinite 2 true")
                    for cmd in crystal_loadout(n):
                        server.command(cmd)
                elif meta[n].get("loadout") == "mace":
                    for cmd in mace_loadout(n):
                        server.command(cmd)
                else:
                    server.command(f"item replace entity {n} hotbar.0 with minecraft:iron_sword")
                    for slot in range(1, 9):
                        server.command(f"item replace entity {n} hotbar.{slot} with minecraft:dirt 64")
                for extra in meta[n].get("extra", []):
                    server.command(extra.replace("{n}", n))
        rt.log(f"{len(clients)} clients playing for {args.duration}s")
        end = time.time() + args.duration
        next_tp = time.time() + args.teleport_every if args.teleport_every else float("inf")
        kind = 0
        next_pop = time.time() + 15
        next_supply = time.time() + 20
        next_drop = time.time() + 8
        drop_turn = 0
        next_loot = time.time() + 2
        next_scale = time.time() + 12
        loot_rng = random.Random(args.seed ^ 0x10075)
        mace_arenas = {}
        for name, m in meta.items():
            if m.get("kind") == "mace":
                mace_arenas.setdefault(m["arena"], []).append(name)
        while time.time() < end:
            time.sleep(1)
            if mace_arenas and time.time() >= next_drop:
                # Mace arenas: one player is put 7-10 blocks above the other (alternating), so the
                # fall ends in a smash.
                for a, names in mace_arenas.items():
                    if len(names) >= 2:
                        faller, target = names[drop_turn % 2], names[(drop_turn + 1) % 2]
                        server.command(f"execute at {target} run tp {faller} ~{rng.uniform(-0.6, 0.6):.2f} ~{rng.randint(7, 10)} ~-0.6")
                drop_turn += 1
                next_drop = time.time() + 6
            if time.time() >= next_loot:
                # Loot chests: a new scattered layout every 2 s; looters' inventories emptied.
                for a in sorted({m["arena"] for m in meta.values() if m.get("kind") == "loot"}):
                    x, y0, z = loot_chest(a)
                    server.command(f"data merge block {x} {y0} {z} {{Items:[{loot_items(loot_rng)}]}}")
                for name, m in meta.items():
                    if m.get("kind") == "loot":
                        server.command(f"clear {name}")
                next_loot = time.time() + 2
            if time.time() >= next_scale:
                # A server that keeps resizing a player (size plugins, minigames).
                for name, m in meta.items():
                    if m.get("scale_cycle"):
                        server.command(f"attribute {name} minecraft:generic.scale base set {rng.choice([0.6, 0.8, 1.0, 1.25, 1.6])}")
                next_scale = time.time() + 6
            if time.time() >= next_pop:
                # Lethal damage through 80% resistance: the offhand totem pops (EntityStatus 35).
                for name, m in meta.items():
                    if m.get("pops"):
                        server.command(f"damage {name} 150 minecraft:generic")
                next_pop = time.time() + 15
            if time.time() >= next_supply:
                for name, m in meta.items():
                    if m.get("loadout") == "crystal":
                        for cmd in CRYSTAL_RESUPPLY:
                            server.command(cmd.replace("{n}", name))
                    elif m.get("loadout") == "mace":
                        for cmd in MACE_RESUPPLY:
                            server.command(cmd.replace("{n}", name))
                next_supply = time.time() + 20
            if time.time() >= next_tp:
                # Plugins teleport players all the time (spawn, warps, setbacks): relative, absolute
                # position, absolute position and rotation.
                for name, m in meta.items():
                    x = m["arena"] * 200 + (0.5 if m.get("stack") else rng.uniform(-3, 3))
                    z = 0.5 if m.get("stack") else rng.uniform(-3, 3)
                    if m.get("kind") == "shallow":
                        x0 = m["arena"] * 200
                        spots = [(x0 + 10.5, 2.5, 180.0), (x0 - 10.5, -2.5, 0.0),
                                 (x0 + rng.uniform(-12, 4), rng.uniform(-12, 12), rng.uniform(-180, 180))]
                        sx, sz, syaw = spots[(kind + sum(map(ord, name))) % len(spots)]
                        server.command(f"tp {name} {sx:.3f} -60 {sz:.3f} {syaw:.1f} 10")
                        continue
                    if m.get("kind") == "env":
                        # Into one of the features: meadow, scaffolding tower top or bridge, inside a
                        # bubble shaft, onto the powder snow, into the bamboo.
                        x0 = m["arena"] * 200
                        spots = [(x0 + rng.uniform(-12, 12), -60, rng.uniform(-12, 12)), (x0 + 5.5, -54, 5.5),
                                 (x0 + 7.5, -54, 5.5), (x0 - 4.5, -56, -4.5), (x0 - 8.5, -56, -4.5),
                                 (x0 + rng.uniform(-9.7, -5.3), -60, rng.uniform(4.3, 8.7)),
                                 (x0 + 11.0, -60, -9.0), (x0 + 4.5, -60, 6.0)]
                        sx, sy, sz = spots[(kind + sum(map(ord, name))) % len(spots)]
                        server.command(f"tp {name} {sx:.3f} {sy} {sz:.3f}")
                        continue
                    if m.get("kind") == "solid":
                        # Onto the trapdoor ladders (top, foot), the mismatched one, a boat, the
                        # shulker box step, beside the shulker, or anywhere in the arena.
                        x0 = m["arena"] * 200
                        spots = [(x0 - 6.5, -56, 9.45), (x0 - 5.5, -60, 8.4), (x0 - 1.5, -56, 9.45),
                                 (x0 + 3.0, -59, -9.0), (x0 - 3.0, -59, -9.0), (x0 + 6.5, -58, 4.5),
                                 (x0 + 10.5, -60, 6.6), (x0 + rng.uniform(-12, 12), -60, rng.uniform(-12, 12))]
                        sx, sy, sz = spots[(kind + sum(map(ord, name))) % len(spots)]
                        server.command(f"tp {name} {sx:.3f} {sy} {sz:.3f}")
                        continue
                    if m.get("kind") == "mobs":
                        # Into the pen, onto the villager hall, beside the slime, golem, horse or
                        # husk, beside the parrot, or anywhere in the arena.
                        x0 = m["arena"] * 200
                        spots = [(x0 + rng.uniform(4, 12), -60, rng.uniform(4, 12)), (x0 - 7.3, -60, -5.3),
                                 (x0 - 7.6, -60, -4.6), (x0 - 4.5, -60, 5.6), (x0 - 9.5, -60, 5.4),
                                 (x0 + 5.5, -60, -7.3), (x0 + 11.5, -60, -9.0), (x0 - 12.5, -60, -10.0),
                                 (x0 + rng.uniform(-12, 12), -60, rng.uniform(-12, 12))]
                        sx, sy, sz = spots[(kind + sum(map(ord, name))) % len(spots)]
                        server.command(f"tp {name} {sx:.3f} {sy} {sz:.3f}")
                        continue
                    if m.get("kind") == "loot":
                        continue  # looters walk to their chest themselves
                    if m.get("kind") == "tunnel":
                        # Back into the one-block gap (players walk out at the openings).
                        server.command(f"tp {name} {m['arena'] * 200 + rng.uniform(-12, 12):.3f} -60 {rng.uniform(-12, 12):.3f}")
                        continue
                    # (a console "tp name ~ ~ ~" is relative to the console's origin, not the player)
                    cmd = [f"execute as {name} at @s run tp @s ~ ~ ~", f"tp {name} {x:.3f} -60 {z:.3f}",
                           f"tp {name} {x:.3f} -60 {z:.3f} {rng.uniform(-180, 180):.2f} {rng.uniform(-30, 30):.2f}"][kind % 3]
                    server.command(cmd)
                kind += 1
                next_tp = time.time() + args.teleport_every
            if all(c.proc and c.proc.poll() is not None for c in clients):
                rt.log("all clients exited early")
                break
    finally:
        for c in clients:
            c.stop()
            c.collect()
            if c.jail is not None:
                c.jail.close()
        server.stop()
        JailSetup.finish()

    rec = rt.SERVER_DIR / "plugins" / "Augur" / "recordings"
    if args.record and rec.exists():
        shutil.rmtree(OUT_DIR / "recordings", ignore_errors=True)
        shutil.copytree(rec, OUT_DIR / "recordings", ignore=shutil.ignore_patterns("salt.txt"))
    alerts = rt.SERVER_DIR / "plugins" / "Augur" / "alerts.jsonl"
    shutil.copy2(alerts, OUT_DIR / "alerts.jsonl") if alerts.exists() else None
    telemetry = rt.SERVER_DIR / "plugins" / "Augur" / "telemetry.jsonl"
    if telemetry.exists():
        # 0.14.0: the probes' rounds (Probe/Ghost match rates on real clients); the rest is too large.
        with open(telemetry, encoding="utf-8", errors="replace") as src, \
                open(OUT_DIR / "probe-telemetry.jsonl", "w", encoding="utf-8") as dst:
            for line in src:
                if '"source":"Probe/' in line:
                    dst.write(line)
    result = summarize(OUT_DIR / "alerts.jsonl", meta, {c.name: c.joined.is_set() for c in clients})
    (OUT_DIR / "summary.json").write_text(json.dumps(result, indent=1), encoding="utf-8")
    legit_flagged = [n for n, r in result.items() if r["legit"] and r["alerted"]]
    for n, r in result.items():
        first = f" first={r['first_alert_check']}@{r['seconds_to_alert']}s" if r.get("first_alert_check") and not r["legit"] else ""
        # A client that never joined proves nothing either way.
        state = "ALERT" if r["alerted"] else "clean" if r["joined"] else "NOT JOINED"
        print(f"{n:16s} {'legit' if r['legit'] else 'CHEAT'} {r['scenario'][:40]:40s} "
              f"{state}{first} {r['violations']}")
    print(f"legit clients with an alert: {len(legit_flagged)} of {sum(1 for r in result.values() if r['legit'])}")
    if args.jail:
        print("process jail (AppContainer): outbound attempts refused through the proxy, per client:")
        for c in clients:
            path = OUT_DIR / f"{c.name}.jail-net.jsonl"
            lines = path.read_text(encoding="utf-8").splitlines() if path.exists() else []
            targets: dict[str, int] = {}
            for line in lines:
                try:
                    t = json.loads(line)["target"]
                except (ValueError, KeyError):
                    continue
                targets[t] = targets.get(t, 0) + 1
            relay = c.jail.relay
            print(f"  {c.name:16s} relay connections {relay.connections}, up {relay.bytes_up} B, "
                  f"down {relay.bytes_down} B; refused: {', '.join(f'{t} x{n}' for t, n in sorted(targets.items())) or 'none'}")
    if jail is not None:
        jail.close()
        print("network jail (outbound attempts refused, per client and host):")
        for name in sorted(meta):
            hosts = jail.counts.get(name, {})
            print(f"  {name:16s} {', '.join(f'{h} x{n}' for h, n in sorted(hosts.items())) or 'none'}")
        (OUT_DIR / "netjail-summary.json").write_text(json.dumps(jail.counts, indent=1), encoding="utf-8")
    return 1 if legit_flagged else 0


if __name__ == "__main__":
    sys.exit(main())
