"""
Report on a Windows Sandbox run (run_in_sandbox.py): what each client did to the machine.

  python -I client/sandbox/analyze_sandbox.py results/sandbox-<run>

Everything in the folder came out of the VM and is untrusted data: it is parsed here and never
executed; XML with a DTD or entity declaration is refused, and every list is capped.

Events (Sysmon, Security-log honeytoken reads, the netsink lookups, the fake internet) are tied to
clients through the process tree: each client's launcher process id (real-clients/pids.json) is a
root, and every process it started, directly or not, belongs to that client. A client's behaviour
is then compared with the vanilla clients of the same run (only our input driver loaded), after
normalising client names, numbers and random file names. The report lists

* findings: honeytoken reads, the canary in anything sent, persistence (Run keys, Startup folder,
  services, scheduled tasks), dropped or started executables, other processes started, access to
  other processes, remote threads, tampering;
* new behaviour: host names looked up, connections, files created, DLLs loaded, registry writes and
  pipes that no vanilla client in the run showed;
* VM-wide changes the process tree cannot attribute (file system and autorun snapshots, Defender).

It writes report.json and report.md into the run folder.
"""
from __future__ import annotations

import json
import re
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict
from datetime import datetime
from pathlib import Path

NS = "{http://schemas.microsoft.com/win/2004/08/events/event}"
MAX_LINE = 1 << 20
CAP = 200
SYSMON_NAMES = {1: "process", 3: "network", 5: "exit", 6: "driver", 7: "dll", 8: "remote-thread", 9: "raw-read",
                10: "process-access", 11: "file", 12: "registry", 13: "registry", 14: "registry",
                15: "stream", 17: "pipe", 18: "pipe", 19: "wmi", 20: "wmi", 21: "wmi", 22: "dns",
                25: "tamper", 26: "delete", 29: "exe", 2: "file-time"}
PERSISTENCE = re.compile(r"\\currentversion\\run(once)?(\\|$)|\\policies\\explorer\\run|\\winlogon\\(shell|userinit|notify)|"
                         r"image file execution options\\[^\\]+\\debugger|\\shell folders\\startup|"
                         r"active setup\\installed components\\[^\\]+\\stubpath|appinit_dlls|"
                         r"\\environment\\userinitmprlogonscript|command processor\\autorun|"
                         r"\\services\\[^\\]+\\imagepath$|defender\\exclusions|\\explorer\\startupapproved", re.I)
# URL-scheme and file-type handlers: a command Windows runs later (Discord RPC registers one; so do
# droppers that hijack a file type).
HANDLER = re.compile(r"_classes\\[^\\]+\\shell\\[^\\]+\\command|\\software\\classes\\[^\\]+\\shell\\[^\\]+\\command", re.I)
# Process access rights that read or change another process (memory, threads, handles, code).
DANGEROUS_ACCESS = 0x0002 | 0x0008 | 0x0010 | 0x0020 | 0x0040 | 0x0200 | 0x0800
STARTUP = re.compile(r"\\start menu\\programs\\startup\\|\\system32\\tasks\\|\\windows\\tasks\\", re.I)


def events(path: Path):
    """Yield (event id, UTC time, {data name: value}) from one-event-per-line XML."""
    if not path.exists():
        return
    with path.open(encoding="utf-8", errors="replace") as f:
        for line in f:
            if len(line) > MAX_LINE or not line.startswith("<Event"):
                continue
            if "<!DOCTYPE" in line or "<!ENTITY" in line:
                continue
            try:
                root = ET.fromstring(line)
            except ET.ParseError:
                continue
            system = root.find(f"{NS}System")
            if system is None:
                continue
            eid = int(system.findtext(f"{NS}EventID", "0"))
            tc = system.find(f"{NS}TimeCreated")
            when = tc.get("SystemTime", "") if tc is not None else ""
            data = {}
            ed = root.find(f"{NS}EventData")
            if ed is not None:
                for d in ed.findall(f"{NS}Data"):
                    data[d.get("Name", "")] = (d.text or "")[:4000]
            yield eid, when, data


def utc(s: str) -> float:
    s = s.rstrip("Z").replace("T", " ")
    s = re.sub(r"(\.\d{6})\d+", r"\1", s)
    for fmt in ("%Y-%m-%d %H:%M:%S.%f", "%Y-%m-%d %H:%M:%S"):
        try:
            return datetime.strptime(s, fmt).timestamp()
        except ValueError:
            pass
    return 0.0


class Tree:
    """Processes from Sysmon event 1, the clients' roots, and ownership by ancestry."""

    def __init__(self):
        self.procs: dict[str, dict] = {}
        self.by_pid: dict[int, list[dict]] = defaultdict(list)
        self.owner: dict[str, str] = {}

    def add(self, when: str, d: dict) -> None:
        p = {"guid": d.get("ProcessGuid", ""), "pid": int(d.get("ProcessId", "0") or 0), "image": d.get("Image", ""),
             "cmd": d.get("CommandLine", ""), "parent": d.get("ParentProcessGuid", ""),
             "parent_pid": int(d.get("ParentProcessId", "0") or 0),
             "parent_image": d.get("ParentImage", ""), "t": utc(d.get("UtcTime", when)), "sha256": ""}
        m = re.search(r"SHA256=([0-9A-Fa-f]{64})", d.get("Hashes", ""))
        if m:
            p["sha256"] = m.group(1)
        self.procs[p["guid"]] = p
        self.by_pid[p["pid"]].append(p)

    def latest(self, pid: int, t: float) -> dict | None:
        """The newest process with this id started before t (process ids are reused)."""
        best = None
        for p in self.by_pid.get(pid, []):
            if p["t"] <= t + 1 and (best is None or p["t"] > best["t"]):
                best = p
        return best

    def resolve(self, roots: dict[str, int]) -> None:
        # Sysmon sometimes cannot resolve a parent (all-zero ParentProcessGuid, ParentImage "-"),
        # seen for every child of the game JVMs when their process id had been used before: fall
        # back to the parent's process id and the start times.
        for p in self.procs.values():
            if p["parent"] not in self.procs and p["parent_pid"]:
                parent = self.latest(p["parent_pid"], p["t"])
                if parent is not None and parent["guid"] != p["guid"]:
                    p["parent"] = parent["guid"]
        for name, pid in roots.items():
            for p in self.by_pid.get(pid, []):
                if p["image"].lower().endswith(("java.exe", "javaw.exe")):
                    self.owner[p["guid"]] = name
        for p in self.procs.values():
            if "paper.jar" in p["cmd"]:
                self.owner[p["guid"]] = "<server>"
            elif re.search(r"vmmonitor\.py|real_clients\.py|inside\.ps1|wevtutil|auditpol|sysmon", p["cmd"], re.I):
                self.owner[p["guid"]] = "<monitor>"
        children = defaultdict(list)
        for p in self.procs.values():
            children[p["parent"]].append(p["guid"])
        stack = list(self.owner)
        while stack:
            g = stack.pop()
            for c in children.get(g, []):
                if c not in self.owner:
                    self.owner[c] = self.owner[g]
                    stack.append(c)

    def who(self, guid: str) -> str | None:
        return self.owner.get(guid)

    def who_pid(self, pid: int, t: float) -> str | None:
        best = self.latest(pid, t)
        return self.owner.get(best["guid"]) if best else None

    def who_event(self, guid: str, pid_text: str, when: float) -> str | None:
        """Owner by process GUID, or by process id and time when Sysmon's GUID is unknown."""
        if guid in self.procs:
            return self.owner.get(guid)
        try:
            return self.who_pid(int(pid_text or 0), when)
        except ValueError:
            return None


def normalise(s: str, name: str) -> str:
    s = s.lower()
    if name:
        s = s.replace(name.lower(), "<client>")
    s = re.sub(r"\{?[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\}?", "<guid>", s)
    s = re.sub(r"[0-9a-f]{12,}", "<hex>", s)
    s = re.sub(r"\d+", "#", s)
    return s


def first_mod_frame(stack: list[str]) -> str:
    for f in stack:
        if not f.startswith(("net.minecraft.", "com.mojang.", "net.fabricmc.", "org.spongepowered.", "io.netty.",
                             "org.apache.", "com.google.", "dev.augur.driver.", "org.slf4j.", "kotlin.")):
            return f
    return stack[0] if stack else ""


def analyze(run: Path) -> dict:
    mon = run / "monitor"
    rc = run / "real-clients"
    clients = json.loads((rc / "clients.json").read_text(encoding="utf-8")) if (rc / "clients.json").exists() else {}
    roots = json.loads((rc / "pids.json").read_text(encoding="utf-8")) if (rc / "pids.json").exists() else {}
    tokens = json.loads((mon / "honeytokens.json").read_text(encoding="utf-8")) if (mon / "honeytokens.json").exists() else {}
    token_paths = {p.lower() for p in tokens.get("files", []) + tokens.get("dirs", [])}
    vanilla = {n for n, c in clients.items() if not c.get("mods")}

    tree = Tree()
    sysmon = list(events(mon / "sysmon.xmll"))
    for eid, when, d in sysmon:
        if eid == 1:
            tree.add(when, d)
    tree.resolve(roots)

    behaviour: dict[str, dict[str, set]] = defaultdict(lambda: defaultdict(set))
    findings: dict[str, list] = defaultdict(list)
    counts: dict[str, int] = defaultdict(int)
    src_ports: dict[int, str] = {}

    def find(who: str, severity: str, what: str) -> None:
        if len(findings[who]) < CAP and what not in [f["what"] for f in findings[who]]:
            findings[who].append({"severity": severity, "what": what})

    for eid, when, d in sysmon:
        kind = SYSMON_NAMES.get(eid)
        if kind is None:
            continue
        counts[kind] += 1
        guid = d.get("ProcessGuid") or d.get("SourceProcessGUID") or d.get("SourceProcessGuid") or ""
        pid_text = d.get("ProcessId") or d.get("SourceProcessId") or "0"
        who = tree.who_event(guid, pid_text, utc(d.get("UtcTime", when)))
        if who is None or who in ("<server>", "<monitor>"):
            if eid == 29 and STARTUP.search(d.get("TargetFilename", "")):
                find("<unattributed>", "critical", f"executable dropped: {d.get('TargetFilename')}")
            continue
        n = who
        if eid == 1:
            # Windows starts conhost.exe for every console program started without a console.
            if tree.procs.get(guid, {}).get("parent") in tree.owner and not d.get("Image", "").lower().endswith(
                    ("java.exe", "javaw.exe", "\\conhost.exe")):
                find(who, "high", f"started a process: {d.get('CommandLine', '')[:300]}")
            if re.search(r"\\(appdata|temp|downloads|desktop)\\", d.get("Image", ""), re.I):
                find(who, "critical", f"ran an executable from a user folder: {d.get('Image')}")
            behaviour[n]["process"].add(normalise(d.get("Image", ""), n))
        elif eid == 3:
            behaviour[n]["network"].add(f"{d.get('DestinationIp')}:{d.get('DestinationPort')}")
            if d.get("DestinationIp") == "127.0.0.2":
                try:
                    src_ports[int(d.get("SourcePort", "0"))] = who
                except ValueError:
                    pass
        elif eid == 22:
            behaviour[n]["dns"].add(d.get("QueryName", "").lower())
        elif eid == 7:
            img = d.get("ImageLoaded", "")
            behaviour[n]["dll"].add(normalise(img, n) + ("" if d.get("Signed") == "true" else " (unsigned)"))
        elif eid == 11:
            f = d.get("TargetFilename", "")
            # Files in the client's own game/launcher folders are the game's business (Fabric unpacks
            # nested jars there); anything else on the machine is listed.
            if not re.search(r"\\client\\runtime\\(hmc|game|tmp)-" + re.escape(n) + r"\\", f, re.I):
                behaviour[n]["file"].add(normalise(f, n))
            if STARTUP.search(f):
                find(who, "critical", f"wrote to an autostart folder: {f}")
            if f.lower() in token_paths:
                find(who, "critical", f"wrote a honeytoken file: {f}")
        elif eid in (12, 13, 14):
            obj = d.get("TargetObject", "")
            behaviour[n]["registry"].add(normalise(f"{d.get('EventType')} {obj}", n))
            if PERSISTENCE.search(obj) and d.get("EventType") in ("SetValue", "CreateKey", "RenameKey"):
                find(who, "critical", f"persistence registry write: {obj} = {d.get('Details', '')[:200]}")
            elif HANDLER.search(obj) and d.get("EventType") == "SetValue":
                find(who, "high", f"registered a URL/file handler that runs a command (stays after the client "
                                  f"is removed): {obj} = {d.get('Details', '')[:200]}")
        elif eid == 10:
            target = d.get("TargetImage", "")
            target_owner = tree.who(d.get("TargetProcessGUID", "") or d.get("TargetProcessGuid", ""))
            try:
                access = int(d.get("GrantedAccess", "0"), 16)
            except ValueError:
                access = 0
            if target_owner != who and access & DANGEROUS_ACCESS:
                find(who, "high", f"opened another process with read/write/thread rights: {target} "
                                  f"(access {d.get('GrantedAccess')})")
            behaviour[n]["process-access"].add(normalise(target, n))
        elif eid == 8:
            find(who, "critical", f"remote thread into {d.get('TargetImage')}")
        elif eid == 25:
            find(who, "critical", f"process tampering: {d.get('Type')} {d.get('Image')}")
        elif eid == 29:
            target = d.get("TargetFilename", "")
            # Inside the client's own launcher/game folders (HeadlessMC extracts JNA there) it is
            # worth a look; anywhere else on the machine it is what droppers do.
            own_dir = re.search(r"\\client\\runtime\\(hmc|game|tmp)-" + re.escape(n) + r"\\", target, re.I)
            find(who, "high" if own_dir else "critical", f"executable dropped: {target}")
        elif eid == 9:
            find(who, "critical", f"raw disk read: {d.get('Device')}")
        elif eid == 6:
            find(who, "critical", f"driver loaded: {d.get('ImageLoaded')}")
        elif eid in (17, 18):
            behaviour[n]["pipe"].add(normalise(d.get("PipeName", ""), n))
        elif eid == 26:
            behaviour[n]["delete"].add(normalise(d.get("TargetFilename", ""), n))
        elif eid in (19, 20, 21):
            find(who, "critical", f"WMI subscription: {d.get('Name', '')} {d.get('Query', '')[:200]}")

    # Honeytoken reads (Security log, file auditing).
    token_reads: dict[str, set] = defaultdict(set)
    for eid, when, d in events(mon / "security.xmll"):
        obj = d.get("ObjectName", "")
        if obj.lower() not in token_paths:
            continue
        try:
            pid = int(d.get("ProcessId", "0"), 16)
        except ValueError:
            pid = 0
        who = tree.who_pid(pid, utc(when)) or f"<pid {pid}: {d.get('ProcessName', '')}>"
        if who == "<monitor>":
            continue  # the snapshots list the honeytoken folders
        token_reads[who].add(obj)
        if not who.startswith("<"):
            find(who, "critical", f"read a honeytoken: {obj}")

    # The netsink agent: host names looked up and connection targets, with the mod that asked.
    for name in clients:
        path = rc / f"{name}.netsink.jsonl"
        if not path.exists():
            continue
        for line in path.read_text(encoding="utf-8", errors="replace").splitlines()[:20000]:
            try:
                r = json.loads(line)
            except ValueError:
                continue
            if r.get("kind") in ("lookup", "connect", "reverse"):
                target = r.get("host") or r.get("uri") or r.get("addr") or ""
                behaviour[name]["lookup"].add(f"{r['kind']} {target.lower()} <- {first_mod_frame(r.get('stack', []))}")
                behaviour[name]["host"].add(re.sub(r"^\w+://", "", target.lower()))

    # The fake internet: what was sent (attributed through the Sysmon connection's source port).
    sink_rows = []
    sink_path = mon / "sink.jsonl"
    if sink_path.exists():
        for line in sink_path.read_text(encoding="utf-8", errors="replace").splitlines()[:5000]:
            try:
                r = json.loads(line)
            except ValueError:
                continue
            if "port" not in r or "error" in r:
                continue
            who = src_ports.get(r.get("src_port", -1), "<unattributed>")
            r["client"] = who
            sink_rows.append(r)
            what = r.get("sni") or r.get("request") or (
                "(no server name)" if r.get("proto") == "tls" else r.get("head_hex", "")[:32] or r.get("proto"))
            behaviour[who]["sent"].add(f"{r.get('proto')} :{r.get('port')} {what}")
            if r.get("canary"):
                find(who, "critical", f"sent planted credentials to the fake internet (port {r['port']}: {what})")

    # Compare with the vanilla clients of the run: behaviour and findings that a vanilla client
    # (only our input driver) also showed are the game's own, not the mod's.
    baseline: dict[str, set] = defaultdict(set)
    vanilla_findings: set[str] = set()
    for v in vanilla:
        for kind, items in behaviour.get(v, {}).items():
            baseline[kind] |= items
        vanilla_findings |= {normalise(f["what"], v) for f in findings.get(v, [])}
    report_clients = {}
    for name, info in clients.items():
        b = behaviour.get(name, {})
        new = {kind: sorted(items - baseline.get(kind, set()))[:CAP] for kind, items in b.items()}
        new = {k: v for k, v in new.items() if v}
        own = [f for f in findings.get(name, [])
               if name in vanilla or normalise(f["what"], name) not in vanilla_findings]
        crit = [f for f in own if f["severity"] == "critical"]
        high = [f for f in own if f["severity"] == "high"]
        verdict = ("baseline" if name in vanilla else "MALICIOUS-LOOKING" if crit else "SUSPICIOUS" if high else
                   "PHONES HOME" if new.get("host") else "CLEAN")
        report_clients[name] = {"mods": info.get("mods", []), "legit": info.get("legit"), "verdict": verdict,
                                "findings": own, "new_behaviour": new,
                                "hosts": sorted(b.get("host", set()))[:CAP],
                                "honeytoken_reads": sorted(token_reads.get(name, set()))}

    fsdiff = json.loads((mon / "fsdiff.json").read_text(encoding="utf-8")) if (mon / "fsdiff.json").exists() else {}
    noise = re.compile(r"\\appdata\\local\\temp\\|\\microsoft\\windows\\(recent|explorer|caches|notifications|"
                       r"webcache|inetcache|history|start menu\\programs\\(?!startup))|\\microsoft\\(edge|onedrive)\\|"
                       r"\\ntuser\.dat|\\usrclass\.dat|\\programdata\\microsoft\\(windows\\(start menu\\(?!.*startup)|"
                       r"wfp|devicemetadata|power|systemdata|appx)|network|crypto|smsrouter|diagnosis|search)|"
                       r"\\microsoft\\windows defender\\|\\sysmon|\\.ldb$|\\c:\\monitor\\", re.I)
    vm_files = [p for p in fsdiff.get("created", []) + fsdiff.get("modified", [])
                if not noise.search(p) and p.lower() not in token_paths][:CAP]
    defender = [d for _, _, d in events(mon / "defender.xmll")
                if d.get("Threat Name") or d.get("Threat ID")][:CAP]
    unattributed_reads = {k: sorted(v) for k, v in token_reads.items() if k.startswith("<")}
    # Defender's on-demand verdict on each unsealed client (inside.ps1, remediation disabled).
    verdicts = []
    vpath = mon / "defender-verdicts.json"
    if vpath.exists():
        try:
            for v in json.loads(vpath.read_text(encoding="utf-8-sig")):
                text = " ".join(str(v.get("output", "")).split())
                threats = re.findall(r"Threat\s*:\s*([^\s]+)", text)
                verdicts.append({"file": Path(str(v.get("file", ""))).name, "exit": v.get("exit"),
                                 "threats": threats[:5], "tail": text[-200:]})
        except (ValueError, TypeError):
            verdicts.append({"file": "?", "exit": None, "threats": [], "tail": "unreadable verdict file"})
    return {"defender_verdicts": verdicts,"run": run.name, "event_counts": dict(counts), "processes": len(tree.procs),
            "clients": report_clients, "vanilla_baseline": sorted(vanilla),
            "sink": sink_rows[:CAP], "registry_changes": fsdiff.get("registry", {}),
            "vm_file_changes": vm_files, "defender": defender,
            "unattributed_honeytoken_reads": unattributed_reads,
            "unattributed_findings": findings.get("<unattributed>", [])}


def markdown(r: dict) -> str:
    out = [f"# Sandbox report: {r['run']}", "",
           f"Sysmon events: {sum(r['event_counts'].values())} ({', '.join(f'{k} {v}' for k, v in sorted(r['event_counts'].items()))}); "
           f"processes: {r['processes']}; vanilla baseline: {', '.join(r['vanilla_baseline']) or 'none'}", "",
           "| client | mods | verdict | findings | hosts looked up |", "|---|---|---|---|---|"]
    for name, c in r["clients"].items():
        out.append(f"| {name} | {', '.join(c['mods']) or 'vanilla'} | {c['verdict']} | {len(c['findings'])} | "
                   f"{', '.join(c['hosts'][:6]) or '-'} |")
    for name, c in r["clients"].items():
        if not c["findings"] and not c["new_behaviour"]:
            continue
        out += ["", f"## {name} ({c['verdict']})", ""]
        for f in c["findings"]:
            out.append(f"- **{f['severity']}**: {f['what']}")
        for kind, items in c["new_behaviour"].items():
            out.append(f"- new {kind} ({len(items)}): " + "; ".join(items[:12]) + (" ..." if len(items) > 12 else ""))
    out += ["", "## VM-wide", "",
            f"- registry changes in autorun locations: {json.dumps(r['registry_changes'])[:1500] or 'none'}",
            f"- file changes outside known system noise ({len(r['vm_file_changes'])}): " + "; ".join(r["vm_file_changes"][:30]),
            f"- Defender detections: {len(r['defender'])}",
            "- Defender on-demand verdicts (remediation off): " + ("; ".join(
                f"{v['file']}: " + (", ".join(v["threats"]) if v["threats"] else f"exit {v['exit']}")
                for v in r.get("defender_verdicts", [])) or "none"),
            f"- honeytoken reads by processes outside the clients: {json.dumps(r['unattributed_honeytoken_reads'])[:800]}",
            f"- unattributed findings: {json.dumps(r['unattributed_findings'])[:800]}"]
    if r["sink"]:
        out += ["", "## Fake internet captures", ""]
        for s in r["sink"][:40]:
            out.append(f"- {s.get('client')}: {s.get('proto')} :{s.get('port')} {s.get('sni') or s.get('request') or ''}"
                       f"{' **CANARY**' if s.get('canary') else ''}")
    return "\n".join(out) + "\n"


def main() -> int:
    # Client names and logs may hold non-ASCII text (module names in Chinese, round 16).
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(errors="replace")
    if len(sys.argv) != 2:
        print(__doc__)
        return 2
    run = Path(sys.argv[1])
    r = analyze(run)
    (run / "report.json").write_text(json.dumps(r, indent=1, default=sorted), encoding="utf-8")
    md = markdown(r)
    # Everything in it came from the VM: no control characters in the file or on the console.
    md = "".join(ch for ch in md if ch == "\n" or ch.isprintable())
    (run / "report.md").write_text(md, encoding="utf-8")
    print(md[:6000])
    return 0


if __name__ == "__main__":
    sys.exit(main())
