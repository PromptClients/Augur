# The client jail (0.10.0)

Third-party client tests run code we did not write. Up to 0.9.0 they ran behind a *network* jail:
the client JVM's proxy settings pointed at a local listener that logged and refused every
connection. That stops well-behaved Java networking only; a mod opening its own sockets, or a
native library, went straight past it, and nothing kept the code away from the user's files.

0.10.0 replaces it with a process jail built from the operating system's own sandbox, and adds a
runner for a disposable virtual machine. **Policy for this round: no cheat client is built or run
until the virtual machine (Windows Sandbox) is enabled**; the process jail has so far only run
vanilla clients with our input driver.

## Layer 1: AppContainer + job object (`real_clients.py --jail`, `client/appjail.py`)

Every client gets its own Windows AppContainer, the sandbox browsers use for their renderers,
created without administrator rights through `CreateAppContainerProfile` and
`PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES`. The launcher and the game JVM it starts both run
inside it, inside a job object.

| Boundary | How | Verified (probe processes inside the jail) |
|---|---|---|
| User files | AppContainer access checks need the container SID or ALL APPLICATION PACKAGES in the DACL; the profile does not grant them | reading the repo, the Desktop and `.ssh` denied; writing the Desktop denied |
| Network | no network capability: the Windows Filtering Platform drops the container's connections, raw sockets and natives included | internet (1.1.1.1:443) and DNS refused; a direct connection to the host's game server port refused |
| The game server | a named-pipe relay: `client/jail/JailRelay.java` listens on loopback inside the container, crosses to the host over two one-way pipes whose DACL grants that container only (Low integrity label), `PipeRelay` forwards to the server port | 300 KB echoed intact; real clients joined and played (3.2 MB down) |
| Phoning home | Java proxy settings point at the relay's second port, which logs every CONNECT/SOCKS target and refuses it | a vanilla offline client tried `sessionserver.mojang.com` and `api.minecraftservices.com`, both logged and refused |
| Other processes | AppContainer object namespace; job object | the host process is invisible (`GetProcessById` fails); only the job's own processes are listed |
| Registry | low-box token | HKCU and HKLM writes denied |
| Clipboard, desktop, shutdown | job UI restrictions (no clipboard, global atoms, desktop switching, system parameters, display settings, exit-windows) | clipboard read denied |
| Environment | the jailed process gets system and profile variables only | a planted fake secret in the harness environment was visible with the inherited environment and invisible with the scrubbed one (fixed before any client ran) |
| Lifetime | kill-on-close job, memory cap (4 GB), process cap | every process ends with the job |

### Problems found getting a real game to run inside

- **`toRealPath` and the drive root.** Fabric Loader calls `Path.toRealPath()` on every library,
  and the JDK resolves each folder of a path by listing its parent with `FindFirstFile`. An
  AppContainer may not list `C:\` (its ACL has no ALL APPLICATION PACKAGES entry), so every path on
  C: failed. Granting list rights on the user's profile folders would expose file names, so the jail
  works on its own drive instead: `C:\AugurJail` (ACL protected: the user, SYSTEM and
  Administrators only) is mapped to a free drive letter with `subst` (no administrator rights), and
  on that drive the jail folder is the root. `ro\` holds copies of the JDK, the launcher and the
  Minecraft libraries (readable by AppContainers, writable by nobody else); `c\<client>\` is each
  client's folder, recreated empty for every run and granted to that client's container alone.
  Directory opens need SYNCHRONIZE as well as list rights (`(S,RD,RA,X)`).
- **`Files.isWritable` under a low-integrity token.** The JDK checks writability with
  `AccessCheck` against the ACL without its integrity label, which Windows then treats as medium
  integrity, so an AppContainer (low integrity) is told a file it can write is read-only. Fabric's
  remapper aborts on that check when it prepares the game jar on first launch. The jail seeds each
  client with the remapped vanilla jar from a client folder that only ever ran our driver; a
  leftover `.tmp` from a failed attempt makes Fabric delete the seed and remap again, which is one
  more reason every run starts from an empty folder.
- **`CreateProcess` needs the profile variables** when it creates an AppContainer process (it
  redirects them to the container's folders); a minimal environment without them fails with
  error 203.

### What it does not do

It runs on the host's kernel. A kernel exploit or an AppContainer escape (rare, valuable, but
real) would leave the jail. That is the reason for layer 2.

## Layer 2: Windows Sandbox (`client/sandbox/run_in_sandbox.py`)

Windows Sandbox is a disposable Hyper-V virtual machine. The runner writes a `.wsb` configuration
with networking off (no network adapter: server and clients talk over the VM's own loopback), no
vGPU, no clipboard, printer, audio or camera redirection, protected-client mode, read-only mapped
folders for the harness, the built plugin, the JDK and Python, and one writable folder for the
results. Inside, the harness is copied to the VM's own disk and `real_clients.py` runs there
(`--jail` adds an AppContainer inside the VM too). The VM shuts itself down at the end and is
discarded with everything the clients wrote.

It needs the optional feature, which an administrator enables once (then reboots):

```powershell
Enable-WindowsOptionalFeature -Online -FeatureName Containers-DisposableClientVM -All
```

The runner is written but not yet run: the feature is not enabled on the harness PC. Building a
client from source executes its build script, so builds belong in the VM as well (a second,
networked sandbox session that maps only the source folder).

## Static audit of Meteor Rejects (latest-1.21, commit 5049f5f)

Cloned and read, not built or run (see the policy above). GPL-3.0, official AntiCope release for
Meteor 0.5.8 / Minecraft 1.21. Findings:

- bundles **cubiomes JNI natives** for Windows, Linux and macOS (`dev.duti.acheong:cubiomes`, used for
  seed-based biome lookups); to be stripped from the build, as ThunderHack's natives were;
- `.kick shutdown` runs `shutdown.exe /s /t 0` on whatever machine runs it (only when typed);
- `SaveSkinCommand` fetches `sessionserver.mojang.com`; Gradle repositories include JitPack and two
  third-party Maven hosts.

Modules relevant to Augur: AutoPot, AutoSoup, ShieldBypass, KnockbackPlus, BoatPhase, Jetpack,
FullFlight, PacketFly, InstaMine, Confuse, ChestAura, BlockIn, AutoBedTrap and OreSim (seed-based
ore simulation: X-ray that ignores Probe/Ore's decoys, since it computes ores from the world seed).
