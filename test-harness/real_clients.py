"""
Augur real-client runner: real vanilla Minecraft 1.21.1 clients (Fabric, headless via HeadlessMC)
against the harness's local Paper server.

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


def write_hmc_config(java: Path, workdir: Path) -> None:
    """Each client gets its own HeadlessMC working directory: launches stage their files there and
    clean up after themselves, so parallel launches must not share it. Libraries and assets are
    shared (read-only after the first download)."""
    cfg = workdir / "HeadlessMC"
    cfg.mkdir(parents=True, exist_ok=True)
    (cfg / "config.properties").write_text("\n".join([
        "hmc.offline=true",
        f"hmc.java.versions={java.as_posix()}",
        "hmc.auto.download.java=false",
        f"hmc.mcdir={(CLIENT_RUNTIME / 'mc').as_posix()}",
        "hmc.assets.dummy=true",
        "hmc.jline.enabled=false",
        "hmc.loglevel=WARNING",
    ]) + "\n", encoding="utf-8")


def build_driver(java: Path) -> Path:
    gradlew = DRIVER_DIR / ("gradlew.bat" if rt.IS_WINDOWS else "gradlew")
    env = dict(os.environ, JAVA_HOME=str(java.parent.parent))
    rt.log("building the input-driver mod")
    if subprocess.run([str(gradlew), "build", "--console=plain", "-q"], cwd=DRIVER_DIR, env=env).returncode != 0:
        sys.exit("driver mod build failed")
    return DRIVER_DIR / "build" / "libs" / "augur-driver-0.5.0.jar"


class Client:
    def __init__(self, name: str, java: Path, driver: Path, port: int, props: dict[str, str],
                 extra_mods: list[Path], memory: str = "1200M", extra_jvm: list[str] | tuple = ()):
        self.name = name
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
        for m in extra_mods:
            shutil.copy2(m, mods / m.name)
        (self.gamedir / "options.txt").write_text(
            "".join(f"{k}:{v}\n" for k, v in OPTIONS.items()), encoding="utf-8")
        # JVM arguments are split on spaces: encode spaces in values (the driver decodes "~").
        jvm = " ".join([f"-Xmx{memory}", "-Djava.awt.headless=true"] + list(extra_jvm) +
                       [f"-D{k}={str(v).replace(' ', '~')}" for k, v in props.items()])
        self.cmd = [str(java), f"-Dhmc.offline.username={name}", f"-Dhmc.gamedir={self.gamedir.as_posix()}",
                    "-jar", str(HMC_JAR), "--command",
                    f'launch {VERSION} -lwjgl --jvm "{jvm}" --game-args "--quickPlayMultiplayer 127.0.0.1:{port}"']

    def start(self) -> None:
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

    def stop(self) -> None:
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
                return t.timestamp()
    return None


def summarize(alerts_path: Path, clients: dict[str, dict]) -> dict:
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
                     "guards": guards,
                     "alerted": bool(alerts), "first_alert": alerts[0] if alerts else None,
                     "first_alert_check": f"{alerts[0].get('check')}/{alerts[0].get('type')}" if alerts else None,
                     "seconds_to_alert": ttf}
    return out


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--accept-eula", action="store_true")
    p.add_argument("--scenario", default="duel,wander,crowd,replay",
                   help="comma list: duel, wander, crowd, replay, swim, crystal, mace")
    p.add_argument("--duration", type=int, default=120, help="seconds every client plays")
    p.add_argument("--replays", type=int, default=4, help="clients replaying recorded players")
    p.add_argument("--seed", type=int, default=1)
    p.add_argument("--skip-build", action="store_true")
    p.add_argument("--third-party", default="", help="json file describing third-party client tests")
    p.add_argument("--memory", default="3G")
    p.add_argument("--sim-trace", action="store_true", help="log every movement packet's prediction to telemetry")
    p.add_argument("--netjail", action="store_true",
                   help="route every client's Java networking into a local jail that logs and refuses it")
    p.add_argument("--vehicle-trace", action="store_true", help="log every VEHICLE_MOVE the vehicle checks see")
    p.add_argument("--animals", action="store_true", help="allow animals (mounts for ride scenarios); natural spawning stays off")
    p.add_argument("--teleport-every", type=int, default=20, help="seconds between test teleports (0 = off)")
    p.add_argument("--join-timeout", type=int, default=240, help="seconds to wait for every client to join")
    p.add_argument("--record", action="store_true",
                   help="turn on Augur's gameplay recorder for every client (results/real-clients/recordings)")
    args = p.parse_args()

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    java = rt.find_java21()
    ensure_headlessmc()
    write_hmc_config(java, CLIENT_RUNTIME)
    if args.skip_build:
        jars = sorted((rt.ANTICHEAT / "build" / "libs").glob("Augur-*.jar"))
        plugin = [j for j in jars if not j.name.endswith("-thin.jar")][-1]
        driver = DRIVER_DIR / "build" / "libs" / "augur-driver-0.5.0.jar"
    else:
        plugin = rt.build_plugin(java, False)
        driver = build_driver(java)
    paper = rt.ensure_paper()
    port = rt.free_port(25599)
    rcon_port = rt.free_port(25598)
    rt.prepare_server(paper, plugin, port, rcon_port, secrets.token_hex(12), args.accept_eula)
    if args.sim_trace:
        cfg = rt.SERVER_DIR / "plugins" / "Augur" / "config.yml"
        text = cfg.read_text(encoding="utf-8")
        text = text.replace("    trace: false            # every movement packet", "    trace: true             # every movement packet")
        cfg.write_text(text, encoding="utf-8")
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
    if args.animals:
        # Mounts are animals: vanilla discards every animal each tick while spawn-animals is off.
        props = rt.SERVER_DIR / "server.properties"
        props.write_text(props.read_text(encoding="utf-8").replace("spawn-animals=false", "spawn-animals=true"),
                         encoding="utf-8")
    server = rt.Server(java, args.memory)
    server.start()
    server.wait_ready(240)
    if args.animals:
        server.command("gamerule doMobSpawning false")
        server.command("kill @e[type=!minecraft:player]")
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

    cc_modules = {}
    if args.third_party:
        for t in json.loads(Path(args.third_party).read_text(encoding="utf-8"))["clients"]:
            cc_modules[t["name"]] = t.get("clickcrystals_modules", [])

    jail = NetJail(OUT_DIR / "netjail.jsonl") if args.netjail else None
    if jail is not None:
        (OUT_DIR / "netjail.jsonl").unlink(missing_ok=True)
    clients: list[Client] = []
    meta: dict[str, dict] = {}
    for name, props, mods, m in specs:
        jail_args = NetJail.jvm_args(jail.listen(name)) if jail is not None else []
        c = Client(name, java, driver, port, props, mods, extra_jvm=jail_args)
        clickcrystals_config(c.gamedir, cc_modules.get(name, []))
        clients.append(c)
        meta[name] = m
        c.start()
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
        server.stop()

    rec = rt.SERVER_DIR / "plugins" / "Augur" / "recordings"
    if args.record and rec.exists():
        shutil.rmtree(OUT_DIR / "recordings", ignore_errors=True)
        shutil.copytree(rec, OUT_DIR / "recordings", ignore=shutil.ignore_patterns("salt.txt"))
    alerts = rt.SERVER_DIR / "plugins" / "Augur" / "alerts.jsonl"
    shutil.copy2(alerts, OUT_DIR / "alerts.jsonl") if alerts.exists() else None
    result = summarize(OUT_DIR / "alerts.jsonl", meta)
    (OUT_DIR / "summary.json").write_text(json.dumps(result, indent=1), encoding="utf-8")
    legit_flagged = [n for n, r in result.items() if r["legit"] and r["alerted"]]
    for n, r in result.items():
        first = f" first={r['first_alert_check']}@{r['seconds_to_alert']}s" if r.get("first_alert_check") and not r["legit"] else ""
        print(f"{n:16s} {'legit' if r['legit'] else 'CHEAT'} {r['scenario'][:40]:40s} "
              f"{'ALERT' if r['alerted'] else 'clean'}{first} {r['violations']}")
    print(f"legit clients with an alert: {len(legit_flagged)} of {sum(1 for r in result.values() if r['legit'])}")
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
