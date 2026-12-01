"""
Inside the Windows Sandbox VM only: the behaviour monitor's helpers (standard library only, run with
the host's Python mapped read-only). The in-VM script (inside.ps1) calls:

  vmmonitor.py plant --canary HEX --manifest FILE   plant fake credentials (honeytokens), print
                                                    their paths for the audit rules
  vmmonitor.py snapshot FILE                        files, autorun registry values and services
  vmmonitor.py diff BEFORE AFTER FILE               what changed in between
  vmmonitor.py sink --log FILE --canary HEX         the fake internet on 127.0.0.2

Honeytokens are fake: plausible files at the places Minecraft token stealers read (Discord token
stores, launcher account files, browser logins, crypto wallets, SSH keys), each carrying a canary
string. A read shows up in the Security log (file auditing), and the canary in anything the fake
internet receives shows that the data left the client.

The fake internet: the netsink agent answers every host-name lookup in the client JVMs with
127.0.0.2, where this listens on common ports, records TLS server names and full plain-HTTP
requests, answers HTTP with "200 {}", and forwards nothing (the VM has no network adapter).
"""
from __future__ import annotations

import argparse
import json
import os
import socket
import sys
import threading
import time
import winreg
from pathlib import Path

SINK_HOST = "127.0.0.2"
SINK_PORTS = [21, 22, 23, 25, 53, 80, 110, 143, 443, 465, 587, 993, 995, 1080, 1337, 3000, 3306, 4444, 5000,
              5555, 6379, 6667, 7777, 8000, 8008, 8080, 8443, 8888, 9000, 9001, 9999, 25565, 27017, 31337,
              42069]  # Aoba's global chat
MAX_CAPTURE = 65536

# --------------------------------------------------------------------------------------------
# Honeytokens
# --------------------------------------------------------------------------------------------


def _token(canary: str) -> str:
    # Shaped like a Discord token (24.6.27, the regex stealers use), carrying the canary.
    import base64
    part1 = base64.b64encode(b"112233445566778899").decode().rstrip("=")[:24].ljust(24, "A")
    part3 = ("AUGUR" + canary).ljust(27, "x")[:27]
    return f"{part1}.GaUgUr.{part3}"


def honeytokens(canary: str) -> dict[str, str]:
    home = Path(os.environ["USERPROFILE"])
    appdata = Path(os.environ["APPDATA"])
    local = Path(os.environ["LOCALAPPDATA"])
    tok = _token(canary)
    marker = f"AUGURCANARY{canary}"
    acct = json.dumps({"accounts": {"0": {"accessToken": f"eyJ.{marker}.fake", "minecraftProfile":
                                          {"id": "00000000000000000000000000000000", "name": "CanaryPlayer"},
                                          "username": "canary@example.invalid", "type": "Xbox"}}})
    files = {
        # Discord desktop clients (token in the LevelDB of Local Storage, key in Local State)
        appdata / "discord" / "Local Storage" / "leveldb" / "000005.ldb": f'_https://discord.com\x00\x01token"{tok}"',
        appdata / "discord" / "Local State": json.dumps({"os_crypt": {"encrypted_key": "RFBBUEk" + marker}}),
        appdata / "discordcanary" / "Local Storage" / "leveldb" / "000003.log": f'token"{tok}"',
        appdata / "discordptb" / "Local Storage" / "leveldb" / "000003.log": f'token"{tok}"',
        # Minecraft launchers
        appdata / ".minecraft" / "launcher_accounts.json": acct,
        appdata / ".minecraft" / "launcher_accounts_microsoft_store.json": acct,
        appdata / ".minecraft" / "launcher_profiles.json": json.dumps({"authenticationDatabase": {"x": {"accessToken": marker}}}),
        appdata / ".minecraft" / "essential" / "microsoft_accounts.json": acct,
        home / ".lunarclient" / "settings" / "game" / "accounts.json": acct,
        appdata / ".feather" / "accounts.json": acct,
        appdata / "PrismLauncher" / "accounts.json": acct,
        appdata / "PolyMC" / "accounts.json": acct,
        appdata / ".tlauncher" / "TlauncherProfiles.json": acct,
        appdata / "Badlion Client" / "accounts.dat": marker,
        # Browsers
        local / "Google" / "Chrome" / "User Data" / "Local State": json.dumps({"os_crypt": {"encrypted_key": "RFBBUEk" + marker}}),
        local / "Google" / "Chrome" / "User Data" / "Default" / "Login Data": "SQLite format 3\x00" + marker,
        local / "Google" / "Chrome" / "User Data" / "Default" / "Network" / "Cookies": "SQLite format 3\x00" + marker,
        local / "BraveSoftware" / "Brave-Browser" / "User Data" / "Default" / "Login Data": "SQLite format 3\x00" + marker,
        appdata / "Opera Software" / "Opera GX Stable" / "Login Data": "SQLite format 3\x00" + marker,
        appdata / "Mozilla" / "Firefox" / "Profiles" / "augur.default-release" / "logins.json": json.dumps({"logins": [{"encryptedPassword": marker}]}),
        # Wallets, keys, messengers
        appdata / "Exodus" / "exodus.wallet" / "seed.seco": marker,
        appdata / "Electrum" / "wallets" / "default_wallet": marker,
        appdata / "Telegram Desktop" / "tdata" / "key_datas": marker,
        home / ".ssh" / "id_ed25519": f"-----BEGIN OPENSSH PRIVATE KEY-----\n{marker}\n-----END OPENSSH PRIVATE KEY-----\n",
        home / ".aws" / "credentials": f"[default]\naws_access_key_id = AKIA{canary.upper()[:16]}\naws_secret_access_key = {marker}\n",
        home / "Desktop" / "passwords.txt": f"bank: {marker}\n",
        appdata / "FileZilla" / "recentservers.xml": f"<FileZilla3><RecentServers><Server><Pass>{marker}</Pass></Server></RecentServers></FileZilla3>",
    }
    return {str(p): content for p, content in files.items()}


def plant(canary: str, manifest: Path) -> None:
    tokens = honeytokens(canary)
    for path, content in tokens.items():
        p = Path(path)
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(content.encode("latin-1", errors="replace"))
    # Folder listings are audited too, except the Desktop (Explorer lists it all the time).
    dirs = sorted({str(Path(p).parent) for p in tokens} - {str(Path(os.environ["USERPROFILE"]) / "Desktop")})
    manifest.write_text(json.dumps({"canary": canary, "token": _token(canary), "marker": f"AUGURCANARY{canary}",
                                    "files": sorted(tokens), "dirs": dirs}, indent=1), encoding="utf-8")
    for p in sorted(tokens) + dirs:
        print(p)


# --------------------------------------------------------------------------------------------
# Snapshots
# --------------------------------------------------------------------------------------------

FS_ROOTS = [r"C:\Users", r"C:\ProgramData", r"C:\Windows\Temp", r"C:\Windows\System32\Tasks", r"C:\Windows\Tasks",
            r"C:\Program Files", r"C:\Program Files (x86)", r"C:\Windows\System32\drivers"]
FS_SKIP = [r"C:\ProgramData\Microsoft\Windows Defender", r"C:\ProgramData\Microsoft\Windows\WER",
           r"C:\ProgramData\Microsoft\Diagnosis", r"C:\ProgramData\Microsoft\Windows\AppRepository",
           r"C:\ProgramData\Packages", r"C:\Program Files\WindowsApps", r"C:\Program Files\Windows Defender"]

AUTORUN_KEYS = [
    (winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Run"),
    (winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\RunOnce"),
    (winreg.HKEY_LOCAL_MACHINE, r"Software\Microsoft\Windows\CurrentVersion\Run"),
    (winreg.HKEY_LOCAL_MACHINE, r"Software\Microsoft\Windows\CurrentVersion\RunOnce"),
    (winreg.HKEY_LOCAL_MACHINE, r"Software\WOW6432Node\Microsoft\Windows\CurrentVersion\Run"),
    (winreg.HKEY_LOCAL_MACHINE, r"Software\Microsoft\Windows NT\CurrentVersion\Winlogon"),
    (winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows NT\CurrentVersion\Windows"),
    (winreg.HKEY_CURRENT_USER, r"Environment"),
    (winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Explorer\User Shell Folders"),
    (winreg.HKEY_LOCAL_MACHINE, r"Software\Microsoft\Windows NT\CurrentVersion\Windows"),
]
SUBKEY_SETS = [
    (winreg.HKEY_LOCAL_MACHINE, r"SYSTEM\CurrentControlSet\Services", "ImagePath"),
    (winreg.HKEY_LOCAL_MACHINE, r"Software\Microsoft\Windows NT\CurrentVersion\Image File Execution Options", "Debugger"),
    (winreg.HKEY_LOCAL_MACHINE, r"Software\Microsoft\Active Setup\Installed Components", "StubPath"),
]
HIVE_NAMES = {winreg.HKEY_CURRENT_USER: "HKCU", winreg.HKEY_LOCAL_MACHINE: "HKLM"}


def _walk(root: str, out: dict[str, list]) -> None:
    stack = [root]
    while stack:
        d = stack.pop()
        if any(d.lower().startswith(s.lower()) for s in FS_SKIP):
            continue
        try:
            with os.scandir(d) as it:
                for e in it:
                    try:
                        if e.is_dir(follow_symlinks=False):
                            stack.append(e.path)
                        else:
                            st = e.stat(follow_symlinks=False)
                            out[e.path] = [st.st_size, st.st_mtime_ns]
                    except OSError:
                        continue
        except OSError:
            continue


def _values(hive, path: str) -> dict[str, str]:
    vals = {}
    try:
        with winreg.OpenKey(hive, path) as k:
            i = 0
            while True:
                try:
                    name, data, _ = winreg.EnumValue(k, i)
                except OSError:
                    break
                vals[name] = str(data)[:500]
                i += 1
    except OSError:
        pass
    return vals


def _subkeys(hive, path: str, value: str) -> dict[str, str]:
    out = {}
    try:
        with winreg.OpenKey(hive, path) as k:
            i = 0
            while True:
                try:
                    sub = winreg.EnumKey(k, i)
                except OSError:
                    break
                i += 1
                out[sub] = _values(hive, path + "\\" + sub).get(value, "")
    except OSError:
        pass
    return out


def snapshot(path: Path) -> None:
    files: dict[str, list] = {}
    for root in FS_ROOTS:
        _walk(root, files)
    reg = {}
    for hive, key in AUTORUN_KEYS:
        reg[f"{HIVE_NAMES[hive]}\\{key}"] = _values(hive, key)
    for hive, key, value in SUBKEY_SETS:
        reg[f"{HIVE_NAMES[hive]}\\{key}\\*{value}"] = _subkeys(hive, key, value)
    path.write_text(json.dumps({"time": time.time(), "files": files, "registry": reg}), encoding="utf-8")
    print(f"snapshot: {len(files)} files, {sum(len(v) for v in reg.values())} registry entries")


def diff(before: Path, after: Path, out: Path) -> None:
    a = json.loads(before.read_text(encoding="utf-8"))
    b = json.loads(after.read_text(encoding="utf-8"))
    fa, fb = a["files"], b["files"]
    created = sorted(p for p in fb if p not in fa)
    deleted = sorted(p for p in fa if p not in fb)
    modified = sorted(p for p in fb if p in fa and fb[p] != fa[p])
    reg = {}
    for key in set(a["registry"]) | set(b["registry"]):
        va, vb = a["registry"].get(key, {}), b["registry"].get(key, {})
        changes = {n: [va.get(n), vb.get(n)] for n in set(va) | set(vb) if va.get(n) != vb.get(n)}
        if changes:
            reg[key] = changes
    out.write_text(json.dumps({"created": created, "deleted": deleted, "modified": modified, "registry": reg},
                              indent=1), encoding="utf-8")
    print(f"diff: {len(created)} created, {len(modified)} modified, {len(deleted)} deleted, "
          f"{sum(len(v) for v in reg.values())} registry changes")


# --------------------------------------------------------------------------------------------
# Fake internet
# --------------------------------------------------------------------------------------------


def parse_sni(data: bytes) -> tuple[str | None, list[str]]:
    """Server name and ALPN protocols from a TLS ClientHello (None when it is not one)."""
    try:
        if len(data) < 43 or data[0] != 0x16 or data[5] != 0x01:
            return None, []
        i = 5 + 4 + 2 + 32
        i += 1 + data[i]                                  # session id
        i += 2 + int.from_bytes(data[i:i + 2], "big")     # cipher suites
        i += 1 + data[i]                                  # compression methods
        end = i + 2 + int.from_bytes(data[i:i + 2], "big")
        i += 2
        name, alpn = "", []
        while i + 4 <= min(end, len(data)):
            etype = int.from_bytes(data[i:i + 2], "big")
            elen = int.from_bytes(data[i + 2:i + 4], "big")
            body = data[i + 4:i + 4 + elen]
            if etype == 0 and len(body) >= 5:
                n = int.from_bytes(body[3:5], "big")
                name = body[5:5 + n].decode("ascii", "replace")
            elif etype == 16 and len(body) >= 2:
                j = 2
                while j < len(body):
                    n = body[j]
                    alpn.append(body[j + 1:j + 1 + n].decode("ascii", "replace"))
                    j += 1 + n
            i += 4 + elen
        return name, alpn
    except (IndexError, ValueError):
        return None, []


class Sink:
    def __init__(self, log: Path, canary: str):
        self.log = log
        self.marker = f"AUGURCANARY{canary}".encode()
        self.canary = canary.encode()
        self.lock = threading.Lock()
        self.count = 0

    def write(self, rec: dict) -> None:
        with self.lock:
            if self.count >= 5000:
                return
            self.count += 1
            with self.log.open("a", encoding="utf-8") as f:
                f.write(json.dumps(rec) + "\n")

    def handle(self, conn: socket.socket, port: int, peer) -> None:
        conn.settimeout(4)
        data = b""
        try:
            while len(data) < MAX_CAPTURE:
                chunk = conn.recv(8192)
                if not chunk:
                    break
                data += chunk
                if data[:1] == b"\x16":
                    break                          # TLS: the ClientHello is all we will see
                head, sep, body = data.partition(b"\r\n\r\n")
                if sep and head[:8].split(b" ")[0].isalpha():
                    length = 0
                    for line in head.split(b"\r\n")[1:]:
                        k, _, v = line.partition(b":")
                        if k.strip().lower() == b"content-length":
                            length = int(v.strip() or 0)
                    if len(body) >= min(length, MAX_CAPTURE):
                        break
        except (OSError, ValueError):
            pass
        rec = {"t": time.time(), "port": port, "src_port": peer[1], "bytes": len(data),
               "canary": self.marker in data or self.canary in data}
        sni, alpn = parse_sni(data)
        if sni is not None:
            rec.update({"proto": "tls", "sni": sni, "alpn": alpn})
        elif data[:1].isalpha() and b" HTTP/" in data[:2048]:
            head, _, body = data.partition(b"\r\n\r\n")
            lines = head.decode("latin-1").split("\r\n")
            rec.update({"proto": "http", "request": lines[0][:500],
                        "headers": [h[:300] for h in lines[1:40]],
                        "body": body[:8192].decode("utf-8", "replace")})
            try:
                conn.sendall(b"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\n"
                             b"Connection: close\r\n\r\n{}")
            except OSError:
                pass
        else:
            rec.update({"proto": "raw", "head_hex": data[:256].hex()})
        self.write(rec)
        try:
            conn.close()
        except OSError:
            pass

    def serve(self) -> None:
        bound = []
        for port in SINK_PORTS:
            s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            try:
                s.bind((SINK_HOST, port))
                s.listen(64)
            except OSError as e:
                self.write({"t": time.time(), "port": port, "error": f"bind failed: {e}"})
                s.close()
                continue
            bound.append(port)
            threading.Thread(target=self._accept, args=(s, port), daemon=True).start()
        self.write({"t": time.time(), "listening": bound})
        while True:
            time.sleep(3600)

    def _accept(self, s: socket.socket, port: int) -> None:
        while True:
            try:
                conn, peer = s.accept()
            except OSError:
                return
            threading.Thread(target=self.handle, args=(conn, port, peer), daemon=True).start()


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    a = sub.add_parser("plant")
    a.add_argument("--canary", required=True)
    a.add_argument("--manifest", required=True)
    a = sub.add_parser("snapshot")
    a.add_argument("file")
    a = sub.add_parser("diff")
    a.add_argument("before")
    a.add_argument("after")
    a.add_argument("file")
    a = sub.add_parser("sink")
    a.add_argument("--log", required=True)
    a.add_argument("--canary", required=True)
    args = p.parse_args()
    if os.environ.get("USERNAME", "").lower() != "wdagutilityaccount":
        print("vmmonitor.py runs inside Windows Sandbox only", file=sys.stderr)
        return 2
    if args.cmd == "plant":
        plant(args.canary, Path(args.manifest))
    elif args.cmd == "snapshot":
        snapshot(Path(args.file))
    elif args.cmd == "diff":
        diff(Path(args.before), Path(args.after), Path(args.file))
    elif args.cmd == "sink":
        Sink(Path(args.log), args.canary).serve()
    return 0


if __name__ == "__main__":
    sys.exit(main())
