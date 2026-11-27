# Vape (V4 and Lite): what static analysis shows

Vape is a closed-source, paid client. Two samples were examined **statically only**: neither file
was run, unpacked at runtime, or authenticated against Vape's servers. Tools: [REA](https://github.com/morluto/rea)
6.10.1 (PE imports, certificates, resources, hardening, entropy) and small PE/string scripts.

## Vape V4: the launcher

Sample: 7,630,800 bytes, built 2026-08-10. Detailed loader notes live with the screenshare tool;
this is the part that matters for a server.

- **It is only the loader.** It authenticates the user, finds a running Minecraft, downloads the
  client over a WebSocket after login, and injects it into the game process with reflective DLL
  injection. The launcher and its injected client talk over a named pipe (`vapeclient.v4.<pid>`).
- **The cheat code is not in the file.** The only resources are UI textures; nothing is embedded.
  The injected client exists only in memory, after a successful login.
- **Protection.** Most of the launcher is plain MSVC code. One section is virtualised with Oreans
  Code Virtualizer.

## Vape Lite

Sample: 11,360,987 bytes, PE32+ x64, header timestamp 2019-05-01. **Packed with Themida:**

- sections `.themida` (10.6 MB virtual, no raw data) and `.boot`, with every code and data section
  at 7.75–7.99 bits/byte of entropy;
- an import table that is a single decoy function per DLL (`kernel32!GetModuleHandleA`,
  `OPENGL32!glGetString`, `WINHTTP!WinHttpConnect`, `IPHLPAPI!GetAdaptersInfo`, ...), with the real
  imports resolved at runtime;
- resources filled with generated Delphi form definitions (random class and event names), a decoy;
- no readable strings beyond the DOS stub. The one "vape" match sits inside encrypted bytes and
  is a coincidence;
- unsigned.

The decoy imports still hint at what runs: an OpenGL overlay, WinHTTP/WinINet for licensing, MAC
address and user name for a hardware ID, and DWM for a transparent window.

## What this means for Augur

1. **There are no server-side signatures to extract.** V4 ships no payload, and Lite's code only
   exists decrypted in memory at runtime. Getting further means running them (in a disposable VM,
   with a licence) and dumping the game process. That was out of scope here: the binaries are
   untrusted, and running them on a development machine is not acceptable.
2. **The server sees module behaviour, not branding.** Whatever Vape's internals look like, its
   advertised ghost modules reach the server as packets: an autoclicker, reach, velocity
   reduction, aim assist, bridging assist. The harness already has generic profiles for each, and
   the same checks apply to every client that offers them: AutoClicker, Reach/A, Velocity, Aim/*,
   Place/*.
3. **Client-side detection is the screenshare tool's job.** Signer, pipe name, `%APPDATA%` folder,
   prefetch and USN traces, and hidden PE images in the game's memory catch injected clients on
   the PC. The Themida layout above was added to the screenshare tool's rules as a low-weight
   heuristic (Themida also protects legitimate software).

The open-source clients ([open-source-clients.md](open-source-clients.md)) were far more useful:
their bypass modes are readable, and several of them beat Augur 0.2.0.
