# The client sandbox and the malware monitor (0.10.0, round 11)

Round 10 built a process jail (Windows AppContainer, [jail.md](jail.md)) and wrote a runner for a
disposable virtual machine, but no cheat client ran: the policy was that third-party cheat code
runs only once the machine has Hyper-V isolation. Round 11 enabled Windows Sandbox and turned the
runner into a test bench that also answers a second question: **is this client malware?**

```
python client/sandbox/run_in_sandbox.py --selftest                       # check the monitor
python client/sandbox/run_in_sandbox.py -- --third-party thirdparty/x.json --scenario none
python client/sandbox/run_batch.py thirdparty/a.json thirdparty/b.json   # one fresh VM per spec
```

## The virtual machine

Windows Sandbox is a disposable Hyper-V virtual machine: every start is a clean Windows, and
everything written inside is thrown away when it shuts down. The runner writes its `.wsb`
configuration with:

| setting | value | why |
|---|---|---|
| networking | off (no network adapter at all) | the Paper server and the clients talk over the VM's own loopback; nothing reaches the host, the LAN or the internet |
| vGPU, clipboard, printer, audio, camera | off | no shared device; the clients are headless anyway |
| protected client | on | the VM's session runs in an AppContainer on the host |
| read-only maps | a staged subset of the harness, the monitor tools, the JDK, Python | the VM cannot change anything of the host's |
| writable map | one empty results folder | the only way out |
| memory | 20 GB | eight clients and the server |

The harness subset is staged with hard links: the runner scripts, the launcher, the game
libraries, Paper's cached jars, the plugin, its default configuration, the replay CSVs when a
scenario needs them, and the client jars the spec names. The VM never sees `human-data/`, old
results, other clients' sources, `.git` or anything else on the machine.

**Everything that comes back is untrusted data.** The results folder is parsed by the host
(`analyze_sandbox.py`) and never executed; event XML with a DTD or an entity declaration is
refused, every list is capped, and nothing in it is run or opened by another program. The copy out
of the VM's folder takes regular files only: a link or junction made inside the VM (its logon
script runs as an administrator) is skipped, never followed to a host path, and the total is capped
at 8 GB. Text from the VM is stripped of control characters before it reaches the console or the
report, so no terminal escape sequence gets through.

## The monitor

A client run inside the VM is watched at three levels.

| level | what | how |
|---|---|---|
| operating system | process starts (with command lines and hashes), DLL loads, file creation and deletion, registry writes, named pipes, network connections, DNS queries, access to other processes, remote threads, raw disk reads, dropped executables, WMI persistence | Sysmon 15.22 (Microsoft-signed, SHA-256 pinned, installed inside the VM only) with our configuration `sysmon-augur.xml` |
| credentials | fake files where Minecraft token stealers look: Discord, Discord Canary and PTB token stores (a token-shaped string), launcher account files (vanilla, Microsoft Store, Essential, Lunar, Feather, Prism, PolyMC, TLauncher, Badlion), Chrome, Brave, Opera GX and Firefox login and cookie stores with their `os_crypt` keys, Exodus and Electrum wallets, Telegram `tdata`, SSH and AWS keys, a `passwords.txt` on the Desktop | every file and folder carries a file-read audit rule; a read lands in the Security log (event 4663) with the process; each file holds a per-run canary string |
| the JVM | every host name the game or a mod looks up, and every URL or socket target, with the calling stack (which mod asked) | the netsink agent (`-javaagent`, our code): it becomes the JVM's resolver and answers every name with 127.0.0.2; a wrapped `ProxySelector` sees URL connections and plain sockets, IP literals included |
| the "internet" | what the client tries to send | a listener on 127.0.0.2 (35 common ports) records TLS server names and full plain-HTTP requests, answers HTTP with `200 {}` so a stealer goes on to the next step, and forwards nothing |
| the machine | anything else | snapshots before and after (files under the user profile, ProgramData, temp, Program Files, scheduled tasks, drivers; autorun registry values, services, IFEO, Active Setup), the Defender log, WMI subscriptions |

`analyze_sandbox.py` ties events to clients through the process tree: each client's launcher
process is a root, and everything it started, directly or not, belongs to that client. A client's
behaviour is compared with the vanilla clients of the same run (our input driver only), after
names, numbers and random file names are normalised. The report lists for every client:

* **findings**: honeytoken reads; the canary in anything sent; persistence (Run keys, Startup
  folder, services, IFEO debuggers, Defender exclusions, WMI); executables dropped or started from
  user folders; other processes started; other processes opened with memory, thread or handle
  rights; remote threads; raw disk reads; drivers;
* **new behaviour**: host names, connections, files, DLLs, registry writes and pipes that no
  vanilla client showed;
* a verdict: MALICIOUS-LOOKING (a critical finding), SUSPICIOUS (a high one), PHONES HOME (new host
  names only), CLEAN.

## Verified, both ways

**Positive control.** `--selftest` loads our own canary mod (`client/sandbox/canary`), which
acts like a token stealer and refuses to do anything outside Windows Sandbox. It also stays idle
unless `discord.com` resolves to loopback (the monitor's netsink and fake internet are in place),
and forwards only file text that holds the planted canary marker, so even in some other, networked
sandbox it cannot reach the internet or carry real data. Twenty seconds into
the game it reads the fake Discord store, launcher accounts and Chrome logins, POSTs them to
`discord.com/api/webhooks/...`, opens HTTPS to `api.ipify.org`, connects a socket to an IP
literal, runs `cmd /c whoami`, adds an HKCU Run value with `reg.exe`, copies an executable into
AppData and starts it, and drops a file into the Startup folder. The report shows every one of
them on the canary client (14 findings, among them the webhook POST that carried the canary
string, with the mod's class and line for each lookup).

**Negative control.** The three vanilla clients of the same run: no critical finding. Their only
finding is HeadlessMC extracting its JNA library into the client's own launcher folder (reported
as "high" there; anywhere else on the machine an executable dropped is critical). They look up
`sessionserver.mojang.com` and `api.minecraftservices.com` (an offline-mode client still asks for
profile keys), which the fake internet records as TLS connections.

### Problems found getting there

- **The resolver and Fabric's class loader.** Java picks its host-name resolver once, on the first
  lookup, through the thread's context class loader. In the game that first lookup runs under
  Fabric's Knot loader, which cannot load classes from the agent jar: the service lookup failed
  and every client exited. The agent now does one lookup in `premain`, while the context loader is
  still the system loader; the JVM keeps the resolver from then on.
- **Sysmon loses parents.** Every process the game JVMs started (cmd, reg, the dropped exe) had an
  all-zero `ParentProcessGuid`, and their network events an unknown process GUID: the JVMs' process
  ids had been used before in the run. The report falls back to the process id and start times.
- **Noise that looked like malware.** Before the vanilla comparison, the first report called every
  client MALICIOUS-LOOKING: BAM bookkeeping under `Services\bam`, `Tcpip\Parameters`, the launcher
  querying its own game process (access 0x1400) and `conhost.exe`. Persistence rules now name the
  exact autostart values, process access needs memory, thread or handle rights, and findings a
  vanilla client also shows are not the mod's.
- The first start of Windows Sandbox installs its own updates before the VM boots; Windows
  PowerShell 5.1 redirects to UTF-16; the in-VM logon command runs elevated (Sysmon and the audit
  rules need it).

## What it does not see

- **Anti-analysis.** The sandbox user is always `WDAGUtilityAccount`, a name malware checks for
  to stay dormant in Windows Sandbox. A clean run does not clear a jar that looks for it:
  `client/jar_audit.py` flags sandbox, VM and debugger names in the code.
- **Encrypted payloads.** HTTPS is recorded as the server name only; the request stays encrypted.
  Plain HTTP is recorded in full.
- **Network from native code or NIO to an IP literal** goes past the JVM hooks; with no network
  adapter it fails at once and Sysmon sees only what reaches the loopback.
- **Delayed or conditional behaviour**: code that waits for a real server, a date, a Microsoft
  account or a second stage it cannot download never shows in a 4-minute offline run. That is what
  the source audit and the static jar audit are for.
- A Hyper-V escape would leave the VM. That is the residual risk of running any third-party code,
  and the reason the code is audited first.

## Static checks before anything runs

1. **Source.** Every client is open source; its repository at the released tag is read (module
   list, network code, anything that touches the session or files outside the game folder).
2. **The released jar against the source.** `jar_audit.py` reads the jar as data (never extracted,
   loaded or run), walks nested jars, parses every class's constant pool and reports stealer and
   loader indicators: webhook and paste hosts, token-store paths and regexes, browser stores and
   DPAPI, launcher account files, wallets, the session token, process execution, runtime class
   loading (and Base64 next to it, fractureiser's pattern), native libraries, sandbox/VM/debugger
   names and long encoded blobs. A class-by-class comparison with the tagged source finds code that
   is in the jar but not in the repository.
3. **Lures are not downloaded at all.** `lure_triage.py` scores "free client" repositories from
   their metadata (file list, release asset names, README text, stars) without fetching any asset.

## Results

In round 11's runs no client did anything a stealer does: no honeytoken was read, nothing was sent
with the canary, nothing persisted through autostart, no executable was dropped or started outside
the launcher's own folder. What the monitor did show, per client (verdicts against the vanilla
clients of the same run):

| client | verdict | what it does on the machine |
|---|---|---|
| Meteor 0.5.8 and its addons (Rejects, MeteorPlus, Trouser-Streak) | PHONES HOME | `meteorclient.com` from Meteor's `Http` utility |
| glazed | PHONES HOME | `glazedclient.com` (version check), `meteorclient.com` |
| Wurst 7.51.2 | PHONES HOME | `plausible.wurstclient.net` (`PlausibleAnalytics.sendEvent`), `api.github.com` and `www.wurstclient.net` (update checks) |
| Aoba 1.4.3 | SUSPICIOUS | a raw socket to `chat.aobaclient.com:42069` sending the username at start (`GlobalChat`), and, through its Discord RPC library, an HKCU URL handler `discord-<id>` whose command runs `java.exe`: a registry entry that stays after Aoba is deleted |
| Inventory Profiles Next / Xaero's Minimap | PHONES HOME | `ipn.anti-ad.org` / `data.chocolateminecraft.com` |
| Lithium, Mouse Tweaks, Item Scroller | CLEAN | nothing beyond vanilla |
| the canary (positive control) | MALICIOUS-LOOKING | all eight stealer actions |

See [clients-r11.md](clients-r11.md) for the clients, the audits, the lure triage and how each
module fared against Augur.

## Round 14: a sealed store and a fetch VM

Third-party jars no longer sit on the host as runnable files. `client/vault.py` keeps each one as a
sealed vault (the jar XORed with a SHAKE-256 keystream behind a JSON header: name, size, SHA-256,
source, tag, licence), which no launcher or mod loader can load and no antivirus signature can match;
on the host it is decrypted in memory only (static audits). `client/sandbox/fetch_in_sandbox.py`
downloads in a separate Windows Sandbox VM, the only one with a network adapter, which runs nothing it
downloads: each file is pinned beforehand from the release's own metadata (size and the SHA-256 digest
GitHub publishes), fetched from release hosts only, checked, sealed, and checked again on the host. The
test VM unseals vaults after copying the harness in, before any client starts.

Defender: inside both VMs the scripts turn off real-time, behaviour, download and script scanning, set
cloud reporting off and sample submission to "never send", and ask for a verdict on each unsealed file
with `MpCmdRun -Scan -ScanType 3 -DisableRemediation` (no action, no quarantine). On this Windows 11
24H2 machine Defender's service does not run inside Windows Sandbox at all (`AMServiceEnabled` false,
no signature version), so nothing in the VM was ever scanned or deleted, and the reports record that
there is no verdict. Two details for anyone repeating this: a fresh Windows Sandbox has an almost empty
root certificate store (Windows fetches roots on demand, which Python's TLS never triggers), so the
fetch verifies against the Mozilla bundle that ships with the Python install; and the host's own
Defender history is the place to look before blaming it for missing files (here it had removed only
closed-source loader downloads from earlier rounds, never an open-source release).
