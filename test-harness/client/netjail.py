"""Network jail for third-party clients: log and refuse every outbound connection they try.

real_clients.py --netjail starts one listener per client on 127.0.0.1 and launches the client's
JVM with http(s).proxyHost/Port and socksProxyHost/Port pointing at it. Java's URL connections,
java.net.http.HttpClient and plain java.net.Socket then reach the jail instead of the internet.
The jail answers HTTP proxy requests (CONNECT for https, absolute-URI requests for http) with
403 and SOCKS4/SOCKS5 CONNECTs with a failure code, and writes one JSON line per attempt
(client, protocol, target host:port, time) to results/real-clients/netjail.jsonl.

Not a sandbox: code that opens raw sockets through its own networking stack (netty bootstraps,
JNI) bypasses Java's proxy settings. The game's own connection to the localhost server is such a
netty connection, which is why the game still plays. Combine with a source audit.
"""
from __future__ import annotations

import json
import socket
import socketserver
import threading
import time
from pathlib import Path


class _Handler(socketserver.BaseRequestHandler):
    def handle(self) -> None:
        jail: "NetJail" = self.server.jail  # type: ignore[attr-defined]
        name: str = self.server.client_name  # type: ignore[attr-defined]
        s: socket.socket = self.request
        s.settimeout(10)
        try:
            first = s.recv(1, socket.MSG_PEEK)
            if not first:
                return
            if first[0] == 5:
                self._socks5(s, jail, name)
            elif first[0] == 4:
                self._socks4(s, jail, name)
            else:
                self._http(s, jail, name)
        except (OSError, ValueError, IndexError, UnicodeError):
            pass

    @staticmethod
    def _recv(s: socket.socket, n: int) -> bytes:
        out = b""
        while len(out) < n:
            chunk = s.recv(n - len(out))
            if not chunk:
                raise ValueError("closed")
            out += chunk
        return out

    def _socks5(self, s, jail, name) -> None:
        ver, nmethods = self._recv(s, 2)
        self._recv(s, nmethods)
        s.sendall(b"\x05\x00")  # no authentication
        ver, cmd, _, atyp = self._recv(s, 4)
        if atyp == 1:
            host = socket.inet_ntoa(self._recv(s, 4))
        elif atyp == 3:
            host = self._recv(s, self._recv(s, 1)[0]).decode("latin-1")
        elif atyp == 4:
            host = socket.inet_ntop(socket.AF_INET6, self._recv(s, 16))
        else:
            host = "?"
        port = int.from_bytes(self._recv(s, 2), "big")
        jail.log(name, "socks5", f"{host}:{port}", {1: "connect", 2: "bind", 3: "udp"}.get(cmd, str(cmd)))
        s.sendall(b"\x05\x02\x00\x01" + b"\x00" * 6)  # connection not allowed by ruleset

    def _socks4(self, s, jail, name) -> None:
        _, cmd = self._recv(s, 2)
        port = int.from_bytes(self._recv(s, 2), "big")
        ip = self._recv(s, 4)
        user = b""
        while (c := self._recv(s, 1)) != b"\x00":
            user += c
        host = socket.inet_ntoa(ip)
        if ip[:3] == b"\x00\x00\x00":
            h = b""
            while (c := self._recv(s, 1)) != b"\x00":
                h += c
            host = h.decode("latin-1")
        jail.log(name, "socks4", f"{host}:{port}", "connect")
        s.sendall(b"\x00\x5b" + b"\x00" * 6)  # rejected

    def _http(self, s, jail, name) -> None:
        data = b""
        while b"\r\n\r\n" not in data and len(data) < 65536:
            chunk = s.recv(4096)
            if not chunk:
                break
            data += chunk
        line = data.split(b"\r\n", 1)[0].decode("latin-1", "replace")
        parts = line.split(" ")
        method, target = (parts[0], parts[1]) if len(parts) >= 2 else ("?", line)
        jail.log(name, "http", target[:300], method)
        s.sendall(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")


class _Server(socketserver.ThreadingTCPServer):
    daemon_threads = True
    allow_reuse_address = True


class NetJail:
    def __init__(self, log_path: Path) -> None:
        self.log_path = log_path
        self._lock = threading.Lock()
        self._servers: list[_Server] = []
        self.counts: dict[str, dict[str, int]] = {}

    def listen(self, client_name: str) -> int:
        srv = _Server(("127.0.0.1", 0), _Handler)
        srv.jail = self  # type: ignore[attr-defined]
        srv.client_name = client_name  # type: ignore[attr-defined]
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        self._servers.append(srv)
        return srv.server_address[1]

    def log(self, client: str, protocol: str, target: str, kind: str) -> None:
        with self._lock:
            host = target.split("//")[-1].split("/")[0]
            self.counts.setdefault(client, {}).setdefault(host, 0)
            self.counts[client][host] += 1
            with self.log_path.open("a", encoding="utf-8") as f:
                f.write(json.dumps({"time": time.time(), "client": client, "protocol": protocol, "kind": kind,
                                    "target": target}) + "\n")

    def close(self) -> None:
        for srv in self._servers:
            srv.shutdown()
            srv.server_close()

    @staticmethod
    def jvm_args(port: int) -> list[str]:
        # Empty nonProxyHosts would also send localhost through the proxy; keep the default
        # loopback exemption explicit so nothing aimed at the test server is affected.
        return [f"-Dhttp.proxyHost=127.0.0.1", f"-Dhttp.proxyPort={port}",
                f"-Dhttps.proxyHost=127.0.0.1", f"-Dhttps.proxyPort={port}",
                f"-DsocksProxyHost=127.0.0.1", f"-DsocksProxyPort={port}",
                "-Djava.net.useSystemProxies=false"]
