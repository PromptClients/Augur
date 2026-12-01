"""
The third-party client store: every client jar the harness tests is kept on the host only as a sealed
".vault" file, never as a runnable jar. A vault is the jar XORed with a SHAKE-256 keystream, behind a
small JSON header (name, size, SHA-256 of the jar, where it came from). That is not secrecy (the key is
in this file); it makes the file inert at rest: no launcher, mod loader or double click can run it, and
antivirus signatures cannot match it, so a scanner cannot quarantine a test client half way through a
round. The plain jar exists only inside the Windows Sandbox VM (sandbox/fetch_in_sandbox.py downloads
and seals there; sandbox/inside.ps1 unseals there before a run), or in this process's memory for a
static audit.

  python -I client/vault.py info   <x.jar.vault> ...           # header only
  python -I client/vault.py verify <x.jar.vault> ...           # decrypt in memory, check size and hash
  python -I client/vault.py audit  <x.jar.vault> ... [--json out.json]   # jar_audit.py on the bytes
  python -I client/vault.py seal   <x.jar> ... [--delete]      # migrate a plain jar (writes x.jar.vault)

Inside the VM only (the sandbox user is WDAGUtilityAccount; refused anywhere else):

  python -I client/vault.py unseal-tree <dir> [--report out.json]
  python -I client/vault.py fetch --manifest m.json --work <dir> --out <dir> --report r.json
"""
from __future__ import annotations

import hashlib
import json
import os
import secrets
import ssl
import struct
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

MAGIC = b"AUGURVAULT1\n"
KEY = b"augur-client-vault/1 (inert at rest, not a secret)"
SUFFIX = ".vault"
MAX_SIZE = 256 << 20
# Release assets only: GitHub releases (and the CDN they redirect to), Modrinth, Fabric's maven.
FETCH_HOSTS = {"github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com",
               "cdn.modrinth.com", "maven.fabricmc.net"}


def _xor(data: bytes, nonce: bytes) -> bytes:
    if not data:
        return b""
    stream = hashlib.shake_256(KEY + nonce).digest(len(data))
    return (int.from_bytes(data, "little") ^ int.from_bytes(stream, "little")).to_bytes(len(data), "little")


def seal(data: bytes, name: str, meta: dict | None = None) -> bytes:
    nonce = secrets.token_bytes(16)
    header = {"v": 1, "name": name, "size": len(data), "sha256": hashlib.sha256(data).hexdigest(),
              "nonce": nonce.hex(), "sealed": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
              "meta": meta or {}}
    h = json.dumps(header, sort_keys=True).encode("utf-8")
    return MAGIC + struct.pack(">I", len(h)) + h + _xor(data, nonce)


def header_of(blob: bytes) -> tuple[dict, int]:
    if not blob.startswith(MAGIC) or len(blob) < len(MAGIC) + 4:
        raise ValueError("not an Augur vault")
    (n,) = struct.unpack(">I", blob[len(MAGIC):len(MAGIC) + 4])
    start = len(MAGIC) + 4
    if n > 1 << 20 or start + n > len(blob):
        raise ValueError("vault header is damaged")
    return json.loads(blob[start:start + n].decode("utf-8")), start + n


def unseal(blob: bytes) -> tuple[dict, bytes]:
    header, body = header_of(blob)
    data = _xor(blob[body:], bytes.fromhex(header["nonce"]))
    if len(data) != header["size"] or hashlib.sha256(data).hexdigest() != header["sha256"]:
        raise ValueError(f"vault {header.get('name')!r} does not match its hash")
    return header, data


def read(path: Path) -> tuple[dict, bytes]:
    return unseal(path.read_bytes())


def in_sandbox_vm() -> bool:
    """Plain jars may only be written inside Windows Sandbox (its only user is WDAGUtilityAccount)."""
    return os.environ.get("USERNAME", "").lower() == "wdagutilityaccount" and os.environ.get("AUGUR_SANDBOX") == "1"


def _require_vm(what: str) -> None:
    if not in_sandbox_vm():
        sys.exit(f"{what} writes plain client jars and runs only inside the Windows Sandbox VM")


def unseal_tree(root: Path, report: Path | None) -> int:
    _require_vm("unseal-tree")
    done = []
    for v in sorted(root.rglob("*" + SUFFIX)):
        header, data = read(v)
        dest = v.with_name(v.name[:-len(SUFFIX)])
        dest.write_bytes(data)
        done.append({"path": str(dest), "sha256": header["sha256"], "size": header["size"], "meta": header["meta"]})
        print(f"unsealed {dest.name} ({header['size']} bytes)")
    if report:
        report.write_text(json.dumps(done, indent=1), encoding="utf-8")
    return 0


class _NoRedirectOffList(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        u = urllib.parse.urlsplit(newurl)
        if u.scheme != "https" or u.hostname not in FETCH_HOSTS:
            raise ValueError(f"redirect to {u.scheme}://{u.hostname} refused")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _tls_context() -> ssl.SSLContext:
    """A fresh Windows Sandbox has an almost empty root store (Windows fetches roots on demand, which
    Python's ssl module never triggers), so verify against the Mozilla CA bundle that ships with the
    Python install's certifi / pip when there is one."""
    base = Path(sys.base_prefix) / "Lib" / "site-packages"
    for bundle in (base / "certifi" / "cacert.pem", base / "pip" / "_vendor" / "certifi" / "cacert.pem"):
        if bundle.is_file():
            return ssl.create_default_context(cafile=str(bundle))
    return ssl.create_default_context()


def _download(url: str, size: int) -> bytes:
    u = urllib.parse.urlsplit(url)
    if u.scheme != "https" or u.hostname not in FETCH_HOSTS:
        raise ValueError(f"{url}: only https release hosts ({', '.join(sorted(FETCH_HOSTS))})")
    opener = urllib.request.build_opener(_NoRedirectOffList(), urllib.request.HTTPSHandler(context=_tls_context()))
    req = urllib.request.Request(url, headers={"User-Agent": "augur-harness-fetch/1", "Accept": "application/octet-stream"})
    with opener.open(req, timeout=120) as r:
        final = urllib.parse.urlsplit(r.geturl())
        if final.scheme != "https" or final.hostname not in FETCH_HOSTS:
            raise ValueError(f"ended at {final.hostname}")
        data = r.read(min(size, MAX_SIZE) + 1)
    if len(data) != size:
        raise ValueError(f"{len(data)} bytes, expected {size}")
    return data


def fetch(manifest: Path, work: Path, out: Path, report: Path) -> int:
    """Downloads every pinned asset of a fetch manifest, checks its size and SHA-256 against the pin
    (taken from the release's own metadata on the host), keeps the plain file in the VM's work folder
    (for the Defender scan) and writes the sealed copy to the mapped results folder."""
    _require_vm("fetch")
    items = json.loads(manifest.read_text(encoding="utf-8"))["items"]
    (work / "files").mkdir(parents=True, exist_ok=True)
    results = []
    for it in items:
        dest = it["dest"]
        if Path(dest).is_absolute() or ".." in Path(dest).parts or not dest.endswith(".jar"):
            results.append({"dest": dest, "ok": False, "error": "bad dest"})
            continue
        try:
            data = _download(it["url"], int(it["size"]))
            got = hashlib.sha256(data).hexdigest()
            if got != it["sha256"].lower():
                raise ValueError(f"sha256 {got} does not match the pin")
            plain = work / "files" / Path(dest).name
            plain.write_bytes(data)
            meta = {k: it[k] for k in ("url", "source", "tag", "license", "note") if k in it}
            meta["fetched"] = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
            sealed = out / (dest + SUFFIX)
            sealed.parent.mkdir(parents=True, exist_ok=True)
            sealed.write_bytes(seal(data, Path(dest).name, meta))
            results.append({"dest": dest, "ok": True, "sha256": got, "size": len(data), "plain": str(plain)})
            print(f"ok {dest} ({len(data)} bytes)")
        except Exception as e:  # noqa: BLE001 - every failure is reported per item
            results.append({"dest": dest, "ok": False, "error": f"{type(e).__name__}: {e}"})
            print(f"FAILED {dest}: {e}")
    report.write_text(json.dumps(results, indent=1), encoding="utf-8")
    return 0 if all(r["ok"] for r in results) else 1


def main() -> int:
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    cmd, args = sys.argv[1], sys.argv[2:]

    def opt(name: str) -> str | None:
        if name in args:
            i = args.index(name)
            v = args[i + 1]
            del args[i:i + 2]
            return v
        return None

    if cmd == "info":
        for a in args:
            blob = Path(a).read_bytes()
            print(a, json.dumps(header_of(blob)[0], indent=1))
        return 0
    if cmd == "verify":
        bad = 0
        for a in args:
            try:
                h, _ = read(Path(a))
                print(f"ok {a} {h['size']} {h['sha256']}")
            except ValueError as e:
                bad += 1
                print(f"BAD {a}: {e}")
        return 1 if bad else 0
    if cmd == "audit":
        out_json = opt("--json")
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        import jar_audit  # noqa: E402
        results = [jar_audit.audit(Path(a)) for a in args]
        jar_audit.print_results(results)
        if out_json:
            Path(out_json).write_text(json.dumps(results, indent=1), encoding="utf-8")
        return 0
    if cmd == "seal":
        delete = "--delete" in args
        args = [a for a in args if a != "--delete"]
        for a in args:
            p = Path(a)
            data = p.read_bytes()
            v = p.with_name(p.name + SUFFIX)
            v.write_bytes(seal(data, p.name, {"migrated-from": "plain jar on the host"}))
            h, back = read(v)
            if back != data:
                sys.exit(f"round trip failed for {p}")
            if delete:
                p.unlink()
            print(f"sealed {p.name} -> {v.name}{' (plain jar removed)' if delete else ''}")
        return 0
    if cmd == "unseal-tree":
        report = opt("--report")
        return unseal_tree(Path(args[0]), Path(report) if report else None)
    if cmd == "fetch":
        m, w, o, r = opt("--manifest"), opt("--work"), opt("--out"), opt("--report")
        return fetch(Path(m), Path(w), Path(o), Path(r))
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main())
