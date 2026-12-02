#!/usr/bin/env python3
"""
Augur end-to-end verification runner.

One command:
  1. builds the anticheat (unit tests + shaded jar) with the Gradle wrapper,
  2. provisions a local Paper 1.21.1 server (pinned build, SHA-256 verified) with a flat arena
     world, no spawn protection, RCON on localhost and the freshly built plugin,
  3. runs one combat phase per simulated network condition (50/120/200 ms RTT with jitter): every
     bot profile fights a legit opponent for --duration seconds,
  4. scrapes plugins/Augur/alerts.jsonl and prints a scorecard: detection rate, time-to-flag and
     false-positive rate. Exit code 0 only if every cheat profile is detected within --max-ttf
     seconds and no legit session raised an alert.

Running a Minecraft server requires accepting the Minecraft EULA
(https://aka.ms/MinecraftEULA); pass --accept-eula once (it is remembered in eula.txt).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import secrets
import shutil
import socket
import statistics
import subprocess
import sys
import threading
import time
import urllib.request
from pathlib import Path

HARNESS = Path(__file__).resolve().parent
ROOT = HARNESS.parent
ANTICHEAT = ROOT / "anticheat"
BOTS = HARNESS / "bots"
SERVER_DIR = HARNESS / "server" / "runtime"
CACHE_DIR = HARNESS / "server" / "cache"
RESULTS_DIR = HARNESS / "results"

PAPER_VERSION = "1.21.1"
PAPER_BUILD = 133
PAPER_SHA256 = "39bd8c00b9e18de91dcabd3cc3dcfa5328685a53b7187a2f63280c22e2d287b9"
PAPER_BUILD_API = "https://fill.papermc.io/v3/projects/paper/versions/{version}/builds/{build}"
# ViaVersion lets newer clients join the 1.21.1 server, as on most real servers (official release,
# pinned by the SHA-256 digest GitHub publishes for the asset).
VIAVERSION_VERSION = "5.12.3"
VIAVERSION_SHA256 = "f7ee2e4f5bc9fd3fa93f4f5ae7e8a2292eb8adf8a0fbdbffbf880833bb4d7259"
VIAVERSION_URL = ("https://github.com/ViaVersion/ViaVersion/releases/download/"
                  f"{VIAVERSION_VERSION}/ViaVersion-{VIAVERSION_VERSION}.jar")
USER_AGENT = "augur-anticheat-test-harness/0.1"

DEFAULT_LATENCIES = [50, 120, 200]
DEFAULT_PROFILES = ["legit", "legit_timed", "reach", "aimassist", "aimassist_strong", "silentaim",
                    "speed", "fly", "nofall", "timer", "keepsprint", "killaura", "silentaim2",
                    "triggerbot", "backtrack", "legit_inv", "invmove", "autototem",
                    # world interaction, environments, packet-level modules
                    "legit_build", "scaffold", "surround", "fastplace", "fastbreak",
                    "legit_crystal", "crystalaura", "legit_shield", "autoblock",
                    "legit_web", "noweb", "legit_water", "jesus", "legit_loot", "stealer",
                    "legit_wtap", "sprintreset", "pingspoof", "legit_elytra", "elytrafly",
                    # techniques from open-source clients' bypass modes (docs/research)
                    "legit_crowd", "collidespeed", "velocity_dig", "noslow_reuse", "noslow_switch",
                    "legit_fall", "nofall_status", "noweb_dig", "rebreak", "elytra_spam", "tickbase",
                    "invmove_swap", "criticals_packet",
                    # fluids (vanilla 1.21.1 water physics since 0.5.0)
                    "legit_lake", "waterspeed", "velocity_lake",
                    # beyond simulation (0.6.0): probes, movement correction, tolerance riding
                    "aimlock", "movefix", "tolerance_speed", "tolerance_glide",
                    # public bypass reports, 2026 (0.7.0): KeepSprint slot-swap disabler,
                    # teleport-confirm cancel, cobweb breaking NoWeb
                    "keepsprint_swap", "legit_tp", "tpskip", "legit_webbreak", "noweb_break",
                    # crystal and totem automation (0.8.0)
                    "crystalaura_exact", "crystalaura_norot", "autototem_delay", "autodoublehand",
                    # mace PvP automation (0.9.0)
                    "legit_mace", "mace_spoof", "stunslam", "stunslam_post", "breachswap_silent",
                    "pearlcatch", "windcharge_macro", "elytraswap",
                    # cart PvP automation (0.10.0)
                    "instacart",
                    # round 11: NoSlow behind an ordinary-looking transaction delay (a public bypass report)
                    "noslow_lag",
                    # 0.11.0: plants with a render offset (exempt before 0.11.0)
                    "legit_meadow", "speed_meadow", "fly_meadow",
                    # 0.14.0: rocket gliding, and a firework-box bypass report (2026-11-29)
                    "legit_rocket", "fireworkbox"]
# Probe sessions: the randomized probes (and Inventory/Fitts) collect evidence over minutes, not seconds. Run them on
# their own with a longer duration (--profiles legit,aimlock,aimassist_strong,legit_miner,xray
# --duration 240); not part of the 60 s pass/fail gate.
PROBE_PROFILES = ["legit_miner", "xray", "autototem_still", "legit_totemswap", "killaura_nearest", "fakelag", "legit_kite",
                  # 0.13.0: Inventory/Fitts needs about 18 scattered chests of evidence
                  "legit_fitts", "stealer_tick", "stealer_ms",
                  # 0.14.0: Probe/Ghost (an aim assist that keeps its distance, and its legit twin)
                  "assist_wander", "legit_distant"]
# Run on request only (not part of the pass/fail gate): techniques Augur does not separate reliably.
RESEARCH_PROFILES = ["clicker_lognormal", "jumpreset"]
IS_WINDOWS = os.name == "nt"


def log(msg: str) -> None:
    print(f"[harness] {msg}", flush=True)


# --------------------------------------------------------------------------------------------
# Toolchain discovery
# --------------------------------------------------------------------------------------------

def java_major(java: Path) -> int | None:
    try:
        out = subprocess.run([str(java), "-version"], capture_output=True, text=True, timeout=30)
    except (OSError, subprocess.TimeoutExpired):
        return None
    m = re.search(r'version "(\d+)(?:\.(\d+))?', out.stderr + out.stdout)
    if not m:
        return None
    major = int(m.group(1))
    return int(m.group(2)) if major == 1 and m.group(2) else major


def find_java21() -> Path:
    exe = "java.exe" if IS_WINDOWS else "java"
    candidates: list[Path] = []
    if os.environ.get("AUGUR_JAVA"):
        candidates.append(Path(os.environ["AUGUR_JAVA"]))
    for var in ("JAVA21_HOME", "JAVA_HOME"):
        if os.environ.get(var):
            candidates.append(Path(os.environ[var]) / "bin" / exe)
    on_path = shutil.which("java")
    if on_path:
        candidates.append(Path(on_path))
    search_roots = [Path.home() / ".gradle" / "jdks", Path.home() / ".jdks", Path("/usr/lib/jvm"),
                    Path("/Library/Java/JavaVirtualMachines")]
    if IS_WINDOWS:
        for base in ("C:/Program Files/Java", "C:/Program Files/Eclipse Adoptium", "C:/Program Files/Microsoft",
                     "C:/Program Files/Zulu", "C:/Program Files/Amazon Corretto"):
            search_roots.append(Path(base))
    for root in search_roots:
        if root.is_dir():
            for java in sorted(root.glob(f"*/bin/{exe}")) + sorted(root.glob(f"*/Contents/Home/bin/{exe}")):
                candidates.append(java)
    best: tuple[int, Path] | None = None
    for c in candidates:
        if not c.exists():
            continue
        major = java_major(c)
        if major is not None and major >= 21 and (best is None or major > best[0]):
            best = (major, c)
    if best is None:
        sys.exit("No Java 21+ runtime found. Install a JDK 21 or set AUGUR_JAVA to its java executable.")
    log(f"using Java {best[0]}: {best[1]}")
    return best[1]


def free_port(preferred: int) -> int:
    for port in (preferred, 0):
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            try:
                s.bind(("127.0.0.1", port))
                return s.getsockname()[1]
            except OSError:
                continue
    raise RuntimeError("no free port")


# --------------------------------------------------------------------------------------------
# Build
# --------------------------------------------------------------------------------------------

def build_plugin(java: Path, run_unit_tests: bool) -> Path:
    gradlew = ANTICHEAT / ("gradlew.bat" if IS_WINDOWS else "gradlew")
    tasks = (["test"] if run_unit_tests else []) + ["shadowJar"]
    java_home = java.parent.parent
    cmd = [str(gradlew), *tasks, "--console=plain", f"-Dorg.gradle.java.installations.paths={java_home}"]
    log(f"building anticheat: {' '.join(tasks)}")
    result = subprocess.run(cmd, cwd=ANTICHEAT)
    if result.returncode != 0:
        sys.exit("anticheat build failed")
    jars = sorted((ANTICHEAT / "build" / "libs").glob("Augur-*.jar"))
    jars = [j for j in jars if not j.name.endswith("-thin.jar")]
    if not jars:
        sys.exit("shaded plugin jar not found")
    return jars[-1]


def ensure_node_modules() -> None:
    if (HARNESS / "node_modules" / "mineflayer").is_dir():
        return
    npm = shutil.which("npm")
    if not npm:
        sys.exit("npm not found; install Node.js 18+")
    log("installing bot dependencies (npm install)")
    if subprocess.run([npm, "install", "--no-audit", "--no-fund"], cwd=HARNESS).returncode != 0:
        sys.exit("npm install failed")


# --------------------------------------------------------------------------------------------
# Server provisioning
# --------------------------------------------------------------------------------------------

def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def ensure_paper() -> Path:
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    jar = CACHE_DIR / f"paper-{PAPER_VERSION}-{PAPER_BUILD}.jar"
    if jar.exists() and sha256(jar) == PAPER_SHA256:
        return jar
    log(f"downloading Paper {PAPER_VERSION} build {PAPER_BUILD} from PaperMC")
    req = urllib.request.Request(PAPER_BUILD_API.format(version=PAPER_VERSION, build=PAPER_BUILD),
                                 headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=60) as r:
        meta = json.load(r)
    download = meta["downloads"]["server:default"]
    if download["checksums"]["sha256"] != PAPER_SHA256:
        sys.exit("PaperMC metadata checksum does not match the pinned SHA-256; refusing to continue")
    tmp = jar.with_suffix(".part")
    req = urllib.request.Request(download["url"], headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=300) as r, tmp.open("wb") as f:
        shutil.copyfileobj(r, f)
    if sha256(tmp) != PAPER_SHA256:
        tmp.unlink()
        sys.exit("downloaded Paper jar failed SHA-256 verification")
    tmp.replace(jar)
    return jar


def ensure_viaversion() -> Path:
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    jar = CACHE_DIR / f"ViaVersion-{VIAVERSION_VERSION}.jar"
    if jar.exists() and sha256(jar) == VIAVERSION_SHA256:
        return jar
    log(f"downloading ViaVersion {VIAVERSION_VERSION}")
    tmp = jar.with_suffix(".part")
    req = urllib.request.Request(VIAVERSION_URL, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=120) as r, tmp.open("wb") as f:
        shutil.copyfileobj(r, f)
    if sha256(tmp) != VIAVERSION_SHA256:
        tmp.unlink()
        sys.exit("downloaded ViaVersion jar failed SHA-256 verification")
    tmp.replace(jar)
    return jar


def harness_plugin_config() -> str:
    text = (ANTICHEAT / "src" / "main" / "resources" / "config.yml").read_text(encoding="utf-8")
    text = re.sub(r"(telemetry:\s*\n\s*enabled:\s*)false", r"\1true", text)
    text = re.sub(r"(alerts:\s*\n\s*console:\s*\w+\s*\n\s*staff:\s*)true", r"\1false", text)
    text = text.replace("performance-log: false", "performance-log: true")
    if os.environ.get("AUGUR_NO_PROBES") == "1":
        # A/B runs: the same scenario without the randomized probes.
        text = re.sub(r"(\n  probe-aim:[^\n]*\n\s*enabled:\s*)true", r"\1false", text)
        text = re.sub(r"(\n  probe-ore:[^\n]*\n\s*enabled:\s*)true", r"\1false", text)
        text = re.sub(r"(\n  probe-totem:[^\n]*\n\s*enabled:\s*)true", r"\1false", text)
    if os.environ.get("AUGUR_NO_PROBES") == "1" or os.environ.get("AUGUR_NO_DECOY") == "1":
        # 0.10.0: Probe/Decoy runs for everyone by default.
        text = re.sub(r"(\n  probe-decoy:[^\n]*\n\s*enabled:\s*)true", r"\1false", text)
    if os.environ.get("AUGUR_PROBE_ALWAYS") == "1":
        # Probe sessions: probe every fight, not only players another check alerted on.
        text = text.replace("    mode: suspects          #", "    mode: always            #")
    if os.environ.get("AUGUR_TOTEM_PROBE_ALWAYS") == "1":
        # Totem probe sessions: run Probe/Totem on every eligible player (Probe/Aim stays on suspects).
        text = re.sub(r"(\n  probe-totem:[^\n]*\n[^\n]*\n    mode: )suspects", r"\1always  ", text)
    if os.environ.get("AUGUR_RECORD") == "1":
        # Full-precision recordings of every bot (dev.augur.record), for offline replays.
        text = text.replace("recorder:\n  enabled: false\n  all-players: false",
                            "recorder:\n  enabled: true\n  all-players: true")
    if os.environ.get("AUGUR_TRACE") == "1":
        # Per-tick aim traces for offline analysis (large).
        text = re.sub(r"(\n\s*trace:\s*)false", r"\1true", text)
    return text


def prepare_server(paper: Path, plugin: Path, port: int, rcon_port: int, rcon_password: str,
                   accept_eula: bool, viaversion: Path | None = None) -> None:
    SERVER_DIR.mkdir(parents=True, exist_ok=True)
    eula = SERVER_DIR / "eula.txt"
    if accept_eula:
        eula.write_text("# Accepted via run_tests.py --accept-eula (https://aka.ms/MinecraftEULA)\neula=true\n")
    elif not (eula.exists() and "eula=true" in eula.read_text()):
        sys.exit("Running the Paper server requires accepting the Minecraft EULA "
                 "(https://aka.ms/MinecraftEULA). Re-run with --accept-eula.")

    shutil.copy2(paper, SERVER_DIR / "paper.jar")
    for world in ("world", "world_nether", "world_the_end"):
        shutil.rmtree(SERVER_DIR / world, ignore_errors=True)

    properties = {
        "online-mode": "false",
        "enforce-secure-profile": "false",
        "server-ip": "127.0.0.1",
        "server-port": str(port),
        "level-name": "world",
        "level-type": "minecraft\\:flat",
        "generate-structures": "false",
        "spawn-protection": "0",
        "difficulty": "peaceful",
        "gamemode": "survival",
        "pvp": "true",
        "view-distance": "4",
        "simulation-distance": "4",
        "max-players": "128",
        "enable-rcon": "true",
        "rcon.port": str(rcon_port),
        "rcon.password": rcon_password,
        "broadcast-rcon-to-ops": "false",
        "spawn-monsters": "false",
        "spawn-animals": "false",
        "spawn-npcs": "false",
        "allow-flight": "true",
        "allow-nether": "false",
        "network-compression-threshold": "-1",
        "sync-chunk-writes": "false",
        "max-tick-time": "-1",
        "player-idle-timeout": "0",
        "enable-command-block": "false",
        "motd": "Augur anticheat test harness",
    }
    (SERVER_DIR / "server.properties").write_text(
        "\n".join(f"{k}={v}" for k, v in properties.items()) + "\n", encoding="utf-8")
    # Bots share one IP; keep Spigot's movement sanity checks from rubber-banding prismarine physics.
    (SERVER_DIR / "bukkit.yml").write_text(
        "settings:\n  connection-throttle: -1\nspawn-limits:\n  monsters: 0\n  animals: 0\n"
        "  water-animals: 0\n  water-ambient: 0\n  water-underground-creature: 0\n  axolotls: 0\n  ambient: 0\n")
    (SERVER_DIR / "spigot.yml").write_text(
        "settings:\n  moved-wrongly-threshold: 100.0\n  moved-too-quickly-multiplier: 100.0\n")

    plugins = SERVER_DIR / "plugins"
    plugins.mkdir(exist_ok=True)
    # Also remove jars from before the Vigil -> Augur rename so two copies never load.
    for pattern in ("Augur*.jar", "Vigil*.jar"):
        for old in plugins.glob(pattern):
            old.unlink()
    shutil.copy2(plugin, plugins / "Augur.jar")
    for old_via in plugins.glob("ViaVersion*.jar"):
        old_via.unlink()
    if viaversion is not None:
        shutil.copy2(viaversion, plugins / viaversion.name)
    data = plugins / "Augur"
    data.mkdir(exist_ok=True)
    (data / "config.yml").write_text(harness_plugin_config(), encoding="utf-8")
    for f in ("alerts.jsonl", "telemetry.jsonl"):
        (data / f).unlink(missing_ok=True)


class Server:
    def __init__(self, java: Path, memory: str):
        self.java = java
        self.memory = memory
        self.proc: subprocess.Popen | None = None
        self.ready = threading.Event()
        self.plugin_enabled = threading.Event()
        self.failed = threading.Event()
        self.log_path = SERVER_DIR / "harness-server.log"

    def start(self) -> None:
        cmd = [str(self.java), f"-Xms{self.memory}", f"-Xmx{self.memory}", "-XX:+UseG1GC",
               "-Dpaper.disableChannelLimit=true", "-jar", "paper.jar", "--nogui"]
        log("starting Paper server")
        self.proc = subprocess.Popen(cmd, cwd=SERVER_DIR, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                     stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace",
                                     bufsize=1)
        threading.Thread(target=self._pump, daemon=True).start()

    def _pump(self) -> None:
        assert self.proc and self.proc.stdout
        with self.log_path.open("w", encoding="utf-8") as out:
            for line in self.proc.stdout:
                out.write(line)
                out.flush()
                if "Done (" in line and "For help" in line:
                    self.ready.set()
                if "Augur enabled" in line:
                    self.plugin_enabled.set()
                if "[ALERT]" in line:
                    print(f"[server] {line.rstrip()}", flush=True)
                if "Failed to start" in line or "Error occurred while enabling Augur" in line:
                    print(f"[server] {line.rstrip()}", flush=True)
                    self.failed.set()
        self.failed.set()

    def wait_ready(self, timeout: float) -> None:
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.ready.wait(1.0):
                break
            if self.failed.is_set() or (self.proc and self.proc.poll() is not None):
                sys.exit(f"server failed to start; see {self.log_path}")
        else:
            sys.exit(f"server did not become ready within {timeout:.0f}s; see {self.log_path}")
        if not self.plugin_enabled.wait(5.0):
            sys.exit(f"Augur did not enable; see {self.log_path}")
        log("server ready, Augur enabled")

    def command(self, cmd: str) -> None:
        if self.proc and self.proc.stdin and self.proc.poll() is None:
            self.proc.stdin.write(cmd + "\n")
            self.proc.stdin.flush()

    def stop(self) -> None:
        if not self.proc or self.proc.poll() is not None:
            return
        log("stopping server")
        try:
            self.command("stop")
            self.proc.wait(timeout=60)
        except (subprocess.TimeoutExpired, OSError, ValueError):
            self.proc.kill()
            self.proc.wait(timeout=10)


# --------------------------------------------------------------------------------------------
# Phases
# --------------------------------------------------------------------------------------------

def run_phase(latency: int, jitter: int, args, port: int, rcon_port: int, rcon_password: str,
              index: int, profiles: list[str] | None = None, batch: int = 0, batches: int = 1) -> Path:
    suffix = f"-{batch}" if batches > 1 else ""
    manifest = RESULTS_DIR / f"phase-{latency}ms{suffix}.json"
    manifest.unlink(missing_ok=True)
    profiles = profiles if profiles is not None else args.profiles
    slot = index * batches + batch
    node = shutil.which("node")
    if not node:
        sys.exit("node not found; install Node.js 18+")
    cmd = [node, str(BOTS / "run-scenario.js"),
           "--port", str(port), "--rcon-port", str(rcon_port), "--rcon-password", rcon_password,
           "--latency", str(latency), "--jitter", str(jitter), "--duration", str(args.duration),
           "--profiles", ",".join(profiles), "--arena-z", str(slot * 400),
           "--seed", str(args.seed + slot), "--out", str(manifest)]
    log(f"phase {index + 1}{f' batch {batch + 1}/{batches}' if batches > 1 else ''}: {latency}ms RTT, "
        f"{jitter}ms jitter, {args.duration}s combat, {len(profiles)} profiles")
    result = subprocess.run(cmd, cwd=HARNESS)
    if result.returncode != 0 or not manifest.exists():
        raise RuntimeError(f"scenario at {latency}ms failed (exit {result.returncode})")
    return manifest


# --------------------------------------------------------------------------------------------
# Scoring
# --------------------------------------------------------------------------------------------

def load_jsonl(path: Path) -> list[dict]:
    if not path.exists():
        return []
    rows = []
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line:
            try:
                rows.append(json.loads(line))
            except json.JSONDecodeError:
                pass
    return rows


def check_key(event: dict) -> str:
    return f"{event['check']}/{event['type']}"


def telemetry_summary(rows: list[dict], player: str) -> dict:
    """Compact per-source summaries of the diagnostic metrics for one player."""
    out: dict[str, dict] = {}
    by_source: dict[str, list[dict]] = {}
    for r in rows:
        if r.get("player") == player:
            by_source.setdefault(r["source"], []).append(r["data"])
    for source, items in by_source.items():
        summary: dict = {"n": len(items)}
        keys = {"Reach/A": ["distance"], "Aim/Smooth": ["r0", "t", "r4", "self0", "smoothness"],
                "AutoClicker/Distribution": ["cps", "kurtosis", "varianceRatio", "drops", "doubleClicks"],
                "Velocity/Horizontal": ["bestK", "fullResidual"], "Aim/Sensitivity": ["onGrid", "sensitivity"],
                "Aim/Snap": ["errPre", "cos"], "Simulation/Offset": ["offset"],
                "Timer/Clock": ["ratio", "excess", "tolerance"]}.get(source, [])
        for k in keys:
            vals = [i[k] for i in items if isinstance(i.get(k), (int, float))]
            if vals:
                summary[k] = {"min": round(min(vals), 3), "median": round(statistics.median(vals), 3),
                              "max": round(max(vals), 3)}
        if source == "Velocity/Horizontal":
            summary["matched"] = sum(1 for i in items if i.get("matched"))
        out[source] = summary
    return out


def score(manifests: list[Path], max_ttf: float) -> dict:
    alerts_path = SERVER_DIR / "plugins" / "Augur" / "alerts.jsonl"
    events = load_jsonl(alerts_path)
    telemetry = load_jsonl(SERVER_DIR / "plugins" / "Augur" / "telemetry.jsonl")
    runs = []
    for mpath in manifests:
        m = json.loads(mpath.read_text(encoding="utf-8"))
        start, end = m["combatStart"], m["combatEnd"]
        for bot in m["bots"]:
            everything = [e for e in events if e.get("player") == bot["name"]]
            mine = [e for e in everything if e.get("event", "violation") == "violation"]
            guards: dict[str, int] = {}
            for e in everything:
                if e.get("event") == "guard":
                    guards[e.get("guard", "?")] = guards.get(e.get("guard", "?"), 0) + 1
            alerts = [e for e in mine if e.get("alert")]
            first_alert: dict[str, float] = {}
            for e in alerts:
                key = check_key(e)
                t = (e["time"] - start) / 1000.0
                first_alert[key] = min(first_alert.get(key, t), t)
            run = {
                "phase": f"{m['latencyMs']}ms",
                "latencyMs": m["latencyMs"],
                "name": bot["name"],
                "role": bot["role"],
                "profile": bot["profile"],
                "legit": bot["legit"],
                "expected": bot["expected"],
                "violations": len(mine),
                "alerts": len(alerts),
                "firstAlert": {k: round(v, 2) for k, v in sorted(first_alert.items())},
                "violationsByCheck": {},
                "guards": guards,
                "stats": bot["stats"],
                "telemetry": telemetry_summary(telemetry, bot["name"]),
            }
            for e in mine:
                key = check_key(e)
                run["violationsByCheck"][key] = run["violationsByCheck"].get(key, 0) + 1
            if bot["legit"]:
                # A guard refusing a legit packet (0.9.0) is a false positive of its own kind.
                run["falsePositive"] = len(alerts) > 0 or sum(guards.values()) > 0
                run["passed"] = not run["falsePositive"]
            else:
                hits = {k: v for k, v in first_alert.items() if k in bot["expected"] and v >= 0}
                ttf = min(hits.values()) if hits else None
                run["detected"] = ttf is not None and ttf <= (end - start) / 1000.0 + 1
                run["timeToFlag"] = round(ttf, 2) if ttf is not None else None
                run["expectedHit"] = sorted(hits)
                run["passed"] = run["detected"] and ttf is not None and ttf <= max_ttf
            runs.append(run)

    cheat = [r for r in runs if not r["legit"]]
    legit = [r for r in runs if r["legit"]]
    ttfs = [r["timeToFlag"] for r in cheat if r.get("timeToFlag") is not None]
    legit_minutes = sum((json.loads(p.read_text())["durationSeconds"]) for p in manifests) / 60.0 * (
        len(legit) / max(1, len(manifests)))
    summary = {
        "cheatRuns": len(cheat),
        "detected": sum(1 for r in cheat if r["detected"]),
        "detectedWithinMaxTtf": sum(1 for r in cheat if r["passed"]),
        "detectionRate": round(sum(1 for r in cheat if r["detected"]) / max(1, len(cheat)), 4),
        "meanTimeToFlag": round(statistics.mean(ttfs), 2) if ttfs else None,
        "maxTimeToFlag": round(max(ttfs), 2) if ttfs else None,
        "legitSessions": len(legit),
        "falsePositiveSessions": sum(1 for r in legit if r["falsePositive"]),
        "falsePositiveRate": round(sum(1 for r in legit if r["falsePositive"]) / max(1, len(legit)), 4),
        "legitAlertsPerMinute": round(sum(r["alerts"] for r in legit) / max(1e-9, legit_minutes), 3),
        "legitViolations": sum(r["violations"] for r in legit),
        "legitGuarded": sum(1 for r in legit if r["guards"]),
        "cheatGuarded": sum(1 for r in cheat if r["guards"]),
        "maxTtfTarget": max_ttf,
    }
    summary["passed"] = (summary["detectedWithinMaxTtf"] == summary["cheatRuns"]
                         and summary["falsePositiveSessions"] == 0 and summary["cheatRuns"] > 0)
    return {"summary": summary, "runs": runs}


def print_scorecard(result: dict) -> str:
    lines = []
    header = f"{'phase':<7} {'bot':<16} {'profile':<16} {'result':<7} {'TTF s':>6}  {'alerts (first, s)':<52} bot stats"
    lines.append(header)
    lines.append("-" * len(header))
    for r in result["runs"]:
        if r["legit"]:
            status = "FP" if r["falsePositive"] else "clean"
            ttf = "-"
        else:
            status = "PASS" if r["passed"] else ("SLOW" if r["detected"] else "MISS")
            ttf = f"{r['timeToFlag']:.1f}" if r["timeToFlag"] is not None else "-"
        alerts = ", ".join(f"{k}@{v:.1f}" for k, v in r["firstAlert"].items()) or "none"
        s = r["stats"]
        stats = f"hits {s['attacks']}, >3.0 {s['hitsOver3']}, kb {s['velocityPackets']}"
        if s.get("spoofs"):
            stats += f", spoofs {s['spoofs']}"
        if s.get("sprintHits"):
            stats += f", sprint-hits {s['sprintHits']}"
        if s.get("cheatTicks") or s.get("extraTicks"):
            stats += f", cheat {s.get('cheatTicks', 0) + s.get('extraTicks', 0)}"
        if s.get("kicked"):
            stats += " KICKED"
        lines.append(f"{r['phase']:<7} {r['name']:<16} {r['profile']:<16} {status:<7} {ttf:>6}  {alerts:<52} {stats}")
    s = result["summary"]
    lines.append("")
    lines.append(f"Detection rate : {s['detected']}/{s['cheatRuns']} ({s['detectionRate'] * 100:.0f}%), "
                 f"{s['detectedWithinMaxTtf']}/{s['cheatRuns']} within {s['maxTtfTarget']:.0f}s")
    if s["meanTimeToFlag"] is not None:
        lines.append(f"Time-to-flag   : mean {s['meanTimeToFlag']:.1f}s, max {s['maxTimeToFlag']:.1f}s")
    lines.append(f"False positives: {s['falsePositiveSessions']}/{s['legitSessions']} legit sessions "
                 f"({s['falsePositiveRate'] * 100:.1f}%), {s['legitAlertsPerMinute']:.2f} alerts/min, "
                 f"{s['legitViolations']} sub-threshold violations")
    lines.append(f"Guards         : {s.get('cheatGuarded', 0)}/{s['cheatRuns']} cheat sessions had packets refused, "
                 f"{s.get('legitGuarded', 0)}/{s['legitSessions']} legit sessions")
    lines.append(f"OVERALL        : {'PASS' if s['passed'] else 'FAIL'}")
    text = "\n".join(lines)
    print("\n" + text + "\n", flush=True)
    return text


# --------------------------------------------------------------------------------------------

def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--accept-eula", action="store_true", help="accept the Minecraft EULA for the test server")
    parser.add_argument("--duration", type=int, default=60, help="combat seconds per phase (default 60)")
    parser.add_argument("--latencies", default=",".join(map(str, DEFAULT_LATENCIES)),
                        help="comma-separated RTTs in ms (default 50,120,200)")
    parser.add_argument("--jitter-fraction", type=float, default=0.2, help="jitter as a fraction of RTT (default 0.2)")
    parser.add_argument("--profiles", default=",".join(DEFAULT_PROFILES), help="bot profiles to run")
    parser.add_argument("--max-ttf", type=float, default=30.0, help="max seconds to flag for a pass (default 30)")
    parser.add_argument("--seed", type=int, default=1337)
    parser.add_argument("--batches", type=int, default=1,
                        help="play each phase's profiles in this many sequential groups (less load per group)")
    parser.add_argument("--memory", default="3G", help="server heap (default 3G)")
    parser.add_argument("--skip-build", action="store_true", help="reuse the existing plugin jar")
    parser.add_argument("--skip-unit-tests", action="store_true")
    parser.add_argument("--score-only", action="store_true", help="re-score the last run without running anything")
    args = parser.parse_args()
    args.profiles = [p.strip() for p in args.profiles.split(",") if p.strip()]
    latencies = [int(x) for x in args.latencies.split(",") if x.strip()]
    RESULTS_DIR.mkdir(parents=True, exist_ok=True)

    if args.score_only:
        manifests = sorted(p for lat in latencies for p in RESULTS_DIR.glob(f"phase-{lat}ms*.json"))
        result = score([m for m in manifests if m.exists()], args.max_ttf)
        print_scorecard(result)
        return 0 if result["summary"]["passed"] else 1

    java = find_java21()
    ensure_node_modules()
    if args.skip_build:
        jars = [j for j in (ANTICHEAT / "build" / "libs").glob("Augur-*.jar") if not j.name.endswith("-thin.jar")]
        if not jars:
            sys.exit("no built plugin jar; run without --skip-build")
        # The newest build (glob order is arbitrary: after a version bump it picked the old jar).
        plugin = max(jars, key=lambda j: j.stat().st_mtime)
        log(f"using {plugin.name}")
    else:
        plugin = build_plugin(java, not args.skip_unit_tests)
    paper = ensure_paper()

    port = free_port(25599)
    rcon_port = free_port(25598)
    rcon_password = secrets.token_hex(12)
    prepare_server(paper, plugin, port, rcon_port, rcon_password, args.accept_eula)

    server = Server(java, args.memory)
    manifests: list[Path] = []
    started = time.time()
    try:
        server.start()
        server.wait_ready(timeout=600)
        for i, latency in enumerate(latencies):
            jitter = max(1, round(latency * args.jitter_fraction))
            for b in range(args.batches):
                # Interleaved groups: every batch gets a mix of profile kinds.
                manifests.append(run_phase(latency, jitter, args, port, rcon_port, rcon_password, i,
                                           args.profiles[b::args.batches], b, args.batches))
    except KeyboardInterrupt:
        log("interrupted")
    except RuntimeError as e:
        log(f"error: {e}")
    finally:
        server.stop()

    time.sleep(1.0)
    result = score(manifests, args.max_ttf)
    result["summary"]["wallSeconds"] = round(time.time() - started, 1)
    text = print_scorecard(result)
    (RESULTS_DIR / "scorecard.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    (RESULTS_DIR / "scorecard.txt").write_text(text + "\n", encoding="utf-8")
    shutil.copy2(SERVER_DIR / "plugins" / "Augur" / "alerts.jsonl", RESULTS_DIR / "alerts.jsonl") \
        if (SERVER_DIR / "plugins" / "Augur" / "alerts.jsonl").exists() else None
    log(f"results in {RESULTS_DIR}")
    if len(manifests) != len(latencies):
        return 2
    return 0 if result["summary"]["passed"] else 1


if __name__ == "__main__":
    sys.exit(main())
