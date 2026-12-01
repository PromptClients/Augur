"""
Static malware triage for Minecraft client/mod jars: reads the jar as data (never extracts, loads or
runs it), walks nested jars (Fabric jar-in-jar), parses every class file's constant pool and reports
indicators that Minecraft stealers and loaders show.

  python -I client/jar_audit.py some-client.jar [more.jar ...] [--json out.json]

What it looks for (each hit lists the classes it came from):
* exfiltration endpoints: Discord webhooks, Telegram bot API, paste sites, tunnels, IP loggers,
  raw IP addresses, every URL and host name in string constants;
* credential theft: Discord token stores and token regexes, the encrypted-token prefix, browser
  login/cookie stores, os_crypt keys and DPAPI, launcher account files, wallets, Telegram tdata;
* the game session: Session.getAccessToken / MinecraftClient.getSession (intermediary names), which
  alt managers use legitimately and token loggers use to steal the account;
* execution: Runtime.exec, ProcessBuilder, shell names; persistence strings (Run keys, Startup,
  schtasks);
* code loading: URLClassLoader, defineClass, Lookup.defineClass, Unsafe, Instrumentation, Base64 plus
  defineClass (stage-2 loaders such as fractureiser's), nested executables and native libraries;
* anti-analysis: sandbox/VM/debugger names (WDAGUtilityAccount, VirtualBox, Procmon, Wireshark ...).
  A loader that checks for these may behave innocently inside Windows Sandbox: a clean sandbox run
  does not clear a jar that has them;
* obfuscation: share of one- or two-letter class names, long Base64/hex blobs, non-printable strings.

Limits: zip entries 200k, one entry 64 MB, nested depth 4. Findings are leads for a human reading
the source, not verdicts: many legitimate clients fetch from GitHub, read their own config, or use
the session for an alt manager.
"""
from __future__ import annotations

import io
import json
import re
import struct
import sys
import zipfile
from collections import defaultdict
from pathlib import Path

MAX_ENTRIES = 200_000
MAX_ENTRY = 64 << 20
MAX_DEPTH = 4

RULES: list[tuple[str, str, re.Pattern]] = [
    ("critical", "exfil: Discord webhook", re.compile(r"discord(app)?\.com/api/(v\d+/)?webhooks", re.I)),
    ("critical", "exfil: Telegram bot API", re.compile(r"api\.telegram\.org/bot", re.I)),
    ("critical", "token store: Discord leveldb", re.compile(r"local storage[\\/]+leveldb|discord(canary|ptb)?[\\/]", re.I)),
    ("critical", "token: Discord encrypted-token prefix", re.compile(r"dQw4w9WgXcQ")),
    ("critical", "token: Discord token regex", re.compile(r"\[\\w-\]\{24\}|mfa\\\.|\[\\w-\]\{84\}")),
    ("critical", "browser: login/cookie store", re.compile(r"login data|web data|cookies\.sqlite|logins\.json|key4\.db", re.I)),
    ("critical", "browser: os_crypt key / DPAPI", re.compile(r"os_crypt|encrypted_key|CryptUnprotectData|Crypt32", re.I)),
    ("high", "launcher account files", re.compile(r"launcher_accounts|launcher_profiles\.json|lunarclient[\\/]+settings|"
                                                   r"\.feather|prismlauncher[\\/]+accounts|essential[\\/]+microsoft_accounts|"
                                                   r"tlauncherprofiles|accounts\.dat", re.I)),
    ("critical", "wallets / messengers", re.compile(r"exodus\.wallet|electrum[\\/]+wallets|metamask|nkbihfbeogaeaoehlefnkodbefgpgknn|"
                                                     r"atomic[\\/]+local storage|telegram desktop|(^|[\\/])tdata([\\/]|$)", re.I)),
    ("high", "token store path parts (Local Storage / leveldb)", re.compile(r"^(local storage|leveldb|discord(canary|ptb)?)$", re.I)),
    ("high", "exfil: paste / tunnel / IP logger host", re.compile(r"pastebin\.com|paste\.ee|hastebin|rentry\.co|ngrok\.io|"
                                                                   r"ngrok-free|trycloudflare|workers\.dev|pages\.dev|glitch\.me|"
                                                                   r"iplogger|grabify|ipify\.org|ip-api\.com|ipinfo\.io|"
                                                                   r"checkip|transfer\.sh|anonfiles|gofile\.io|duckdns|no-ip", re.I)),
    ("high", "persistence strings", re.compile(r"currentversion\\\\run|start menu\\\\programs\\\\startup|schtasks|"
                                               r"/create /sc|reg add|winlogon", re.I)),
    ("high", "shell / LOLBin names", re.compile(r"(^|[\\/ \"])(cmd\.exe|powershell(\.exe)?|pwsh|rundll32|regsvr32|mshta|"
                                                r"wscript|cscript|bitsadmin|certutil|curl\.exe)\b", re.I)),
    ("high", "anti-analysis: sandbox / VM / debugger names", re.compile(
        r"WDAGUtilityAccount|sandboxie|SbieDll|vboxservice|vboxtray|VirtualBox|vmware|vmtoolsd|qemu-ga|"
        r"wireshark|procmon|processhacker|x64dbg|ollydbg|ida64|fiddler|httpdebugger|dnspy|"
        r"-agentlib:jdwp|isDebuggerPresent", re.I)),
]
URL_RE = re.compile(r"(?:https?|wss?|ftp)://[^\s\"'<>]{3,300}", re.I)
IP_RE = re.compile(r"\b(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)(?::\d{2,5})?\b")
B64_RE = re.compile(r"^[A-Za-z0-9+/=_-]{200,}$")

METHOD_RULES = [
    ("info", "session access (Session.getAccessToken)", {"net/minecraft/class_320.method_1674", "net/minecraft/client/session/Session.getAccessToken"}),
    ("info", "session access (MinecraftClient.getSession)", {"net/minecraft/class_310.method_1548", "net/minecraft/client/MinecraftClient.getSession"}),
    ("high", "process execution", {"java/lang/Runtime.exec", "java/lang/ProcessBuilder.start", "java/lang/ProcessBuilder.<init>"}),
    ("high", "runtime class loading", {"java/net/URLClassLoader.<init>", "java/lang/ClassLoader.defineClass",
                                       "java/lang/invoke/MethodHandles$Lookup.defineClass",
                                       "java/lang/invoke/MethodHandles$Lookup.defineHiddenClass",
                                       "sun/misc/Unsafe.defineAnonymousClass", "java/security/SecureClassLoader.defineClass"}),
    ("info", "native library load", {"java/lang/System.load", "java/lang/System.loadLibrary", "java/lang/Runtime.load",
                                     "java/lang/Runtime.loadLibrary", "com/sun/jna/Native.load", "com/sun/jna/Native.loadLibrary"}),
    ("info", "Base64 decoding", {"java/util/Base64$Decoder.decode"}),
    ("info", "network (URL/HTTP/socket)", {"java/net/URL.openConnection", "java/net/URL.openStream", "java/net/http/HttpClient.send",
                                           "java/net/http/HttpClient.sendAsync", "java/net/Socket.<init>",
                                           "java/net/URI.toURL"}),
    ("info", "Instrumentation / attach", {"java/lang/instrument/Instrumentation.redefineClasses",
                                          "com/sun/tools/attach/VirtualMachine.attach"}),
    ("info", "reflection by name", {"java/lang/Class.forName"}),
]


def constant_pool(data: bytes) -> tuple[list[str], list[str], set[str]]:
    """(all UTF-8 entries, string literals, referenced owner.method names) of one class file."""
    if data[:4] != b"\xca\xfe\xba\xbe":
        return [], [], set()
    count = struct.unpack(">H", data[8:10])[0]
    i = 10
    utf8: dict[int, str] = {}
    strings, classes, nat, refs = [], {}, {}, []
    idx = 1
    try:
        while idx < count:
            tag = data[i]
            if tag == 1:
                n = struct.unpack(">H", data[i + 1:i + 3])[0]
                utf8[idx] = data[i + 3:i + 3 + n].decode("utf-8", "replace")
                i += 3 + n
            elif tag in (3, 4):
                i += 5
            elif tag in (5, 6):
                i += 9
                idx += 1
            elif tag == 7:
                classes[idx] = struct.unpack(">H", data[i + 1:i + 3])[0]
                i += 3
            elif tag == 8:
                strings.append(struct.unpack(">H", data[i + 1:i + 3])[0])
                i += 3
            elif tag in (9, 10, 11):
                c, nt = struct.unpack(">HH", data[i + 1:i + 5])
                refs.append((c, nt))
                i += 5
            elif tag == 12:
                nat[idx] = struct.unpack(">HH", data[i + 1:i + 5])
                i += 5
            elif tag == 15:
                i += 4
            elif tag in (16, 19, 20):
                i += 3
            elif tag in (17, 18):
                i += 5
            else:
                break
            idx += 1
    except (IndexError, struct.error):
        pass
    literals = [utf8.get(s, "") for s in strings]
    methods = set()
    for c, nt in refs:
        owner = utf8.get(classes.get(c, 0), "")
        name = utf8.get(nat.get(nt, (0, 0))[0], "")
        if owner and name:
            methods.add(f"{owner}.{name}")
    return list(utf8.values()), literals, methods


class Audit:
    def __init__(self, label: str):
        self.label = label
        self.hits: dict[str, dict] = {}
        self.urls: dict[str, set] = defaultdict(set)
        self.ips: dict[str, set] = defaultdict(set)
        self.classes = 0
        self.short_names = 0
        self.blobs = 0
        self.binaries: list[str] = []
        self.nested: list[str] = []
        self.packages: dict[str, int] = defaultdict(int)

    def hit(self, severity: str, what: str, where: str, sample: str = "") -> None:
        h = self.hits.setdefault(what, {"severity": severity, "where": set(), "samples": set()})
        if len(h["where"]) < 12:
            h["where"].add(where)
        if sample and len(h["samples"]) < 6:
            h["samples"].add(sample[:160])

    def scan_class(self, name: str, data: bytes) -> None:
        self.classes += 1
        cls = name[:-6]
        simple = cls.rsplit("/", 1)[-1]
        if len(simple) <= 2 or re.fullmatch(r"[Il1]{4,}|[a-z]{1,2}\$?\w{0,2}", simple):
            self.short_names += 1
        pkg = "/".join(cls.split("/")[:3])
        self.packages[pkg] += 1
        _, literals, methods = constant_pool(data)
        for s in literals:
            for sev, what, rx in RULES:
                if rx.search(s):
                    self.hit(sev, what, cls, s)
            for u in URL_RE.findall(s):
                self.urls[u.rstrip(".,);")].add(cls)
            for ip in IP_RE.findall(s):
                if not ip.startswith(("0.", "127.", "255.", "1.0.", "1.1.", "1.2.", "2.0.")) and ip.count(".") == 3:
                    self.ips[ip].add(cls)
            if B64_RE.match(s):
                self.blobs += 1
                self.hit("info", "long encoded blob in a string constant", cls, s[:60] + "...")
        for sev, what, names in METHOD_RULES:
            found = methods & names
            if found:
                self.hit(sev, what, cls, ", ".join(sorted(found)))
        if {"java/util/Base64$Decoder.decode"} & methods and methods & METHOD_RULES[3][2]:
            self.hit("critical", "Base64 decoding plus runtime class loading in one class", cls)

    def scan_zip(self, data: bytes, label: str, depth: int) -> None:
        try:
            z = zipfile.ZipFile(io.BytesIO(data))
        except zipfile.BadZipFile:
            self.hit("high", "nested archive that is not a valid zip", label)
            return
        infos = z.infolist()
        if len(infos) > MAX_ENTRIES:
            self.hit("high", "zip with too many entries (not scanned)", label)
            return
        for info in infos:
            if info.is_dir():
                continue
            name = info.filename
            if info.file_size > MAX_ENTRY:
                self.hit("high", "oversized zip entry (not scanned)", f"{label}!{name}")
                continue
            try:
                blob = z.read(info)
            except (zipfile.BadZipFile, RuntimeError, OSError, NotImplementedError):
                self.hit("high", "unreadable or encrypted zip entry", f"{label}!{name}")
                continue
            lower = name.lower()
            if lower.endswith(".class"):
                self.scan_class(name, blob)
            elif lower.endswith((".jar", ".zip")) and depth < MAX_DEPTH:
                self.nested.append(f"{label}!{name}")
                self.scan_zip(blob, f"{label}!{name}", depth + 1)
            elif blob[:2] == b"MZ" or blob[:4] in (b"\x7fELF", b"\xcf\xfa\xed\xfe", b"\xca\xfe\xba\xbe") and not lower.endswith(".class"):
                kind = ("Windows executable/DLL" if blob[:2] == b"MZ" else
                        "class file or Mach-O binary under a non-class name" if blob[:4] == bytes.fromhex("cafebabe")
                        else "native binary")
                self.binaries.append(f"{label}!{name} ({kind}, {len(blob)} bytes)")
            elif lower.endswith((".json", ".txt", ".properties", ".cfg", ".yml", ".yaml", ".toml", ".js", ".html")):
                text = blob[:1 << 20].decode("utf-8", "replace")
                for u in URL_RE.findall(text):
                    if not lower.endswith(("fabric.mod.json", "quilt.mod.json")) or "webhook" in u:
                        self.urls[u.rstrip(".,);\"'")].add(f"{name}")
                for sev, what, rx in RULES:
                    if sev == "critical" and rx.search(text):
                        self.hit(sev, what + " (resource file)", f"{label}!{name}")

    def result(self) -> dict:
        hosts: dict[str, int] = defaultdict(int)
        for u in self.urls:
            m = re.match(r"\w+://([^/:?#]+)", u)
            if m:
                hosts[m.group(1).lower()] += 1
        obf = self.short_names / self.classes if self.classes else 0
        sev_rank = {"critical": 0, "high": 1, "info": 2}
        hits = sorted(({"what": k, "severity": v["severity"], "where": sorted(v["where"]), "samples": sorted(v["samples"])}
                       for k, v in self.hits.items()), key=lambda h: (sev_rank[h["severity"]], h["what"]))
        return {"jar": self.label, "classes": self.classes, "nested_jars": self.nested,
                "short_class_name_share": round(obf, 3), "encoded_blobs": self.blobs,
                "native_or_executable_entries": self.binaries, "indicators": hits,
                "hosts": dict(sorted(hosts.items(), key=lambda kv: -kv[1])),
                "urls": sorted(self.urls)[:300], "ip_addresses": {k: sorted(v)[:5] for k, v in self.ips.items()},
                "top_packages": dict(sorted(self.packages.items(), key=lambda kv: -kv[1])[:15])}


def audit(path: Path) -> dict:
    """A plain jar, or a sealed client (client/vault.py), which is decrypted in memory only."""
    data = path.read_bytes()
    name = path.name
    if path.name.endswith(".vault"):
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        import vault  # noqa: E402
        header, data = vault.unseal(data)
        name = header["name"]
    a = Audit(name)
    a.scan_zip(data, name, 0)
    return a.result()


def print_results(results: list[dict]) -> None:
    for r in results:
        print(f"== {r['jar']}: {r['classes']} classes, {len(r['nested_jars'])} nested jars, "
              f"short names {r['short_class_name_share']:.0%}, blobs {r['encoded_blobs']}")
        for b in r["native_or_executable_entries"][:10]:
            print(f"   binary: {b}")
        for h in r["indicators"]:
            print(f"   [{h['severity']}] {h['what']}: {', '.join(h['where'][:4])}"
                  + (f"  e.g. {sorted(h['samples'])[0][:90]!r}" if h["samples"] else ""))
        print(f"   hosts: {', '.join(list(r['hosts'])[:25])}")
        if r["ip_addresses"]:
            print(f"   ip literals: {', '.join(list(r['ip_addresses'])[:10])}")


def main() -> int:
    args = sys.argv[1:]
    out_json = None
    if "--json" in args:
        i = args.index("--json")
        out_json = Path(args[i + 1])
        args = args[:i] + args[i + 2:]
    if not args:
        print(__doc__)
        return 2
    results = [audit(Path(a)) for a in args]
    print_results(results)
    if out_json:
        out_json.write_text(json.dumps(results, indent=1), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
