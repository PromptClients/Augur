# Round 11: new clients, closet settings, and which "free clients" are malware

Round 11 ran cheat clients for the first time inside a disposable virtual machine with a malware
monitor ([sandbox.md](sandbox.md)), and asked three questions of every client: is it what its source
says, what does it do to the machine, and how do its modules fare against Augur at closet, medium
and blatant settings.

## Rules

- **Open source, official releases only.** A client is considered only if its source is public; the
  jar is the project's own GitHub release (SHA-256 checked against GitHub's published digest where
  there is one) or a Modrinth release (SHA-512 checked). Nothing comes from forums, Discord servers,
  file hosts or issue threads, and nothing closed-source runs.
- **Audit before running.** Source at the released tag, then the jar statically against it
  (`client/jar_audit.py`), then only inside Windows Sandbox with the monitor on.
- **Lures are never downloaded.** Repositories that advertise free clients without source are
  judged from metadata alone (`client/lure_triage.py`).
- **GPL code is read for concepts.** Nothing is copied into Augur.

## The clients (all Minecraft 1.21.1, Fabric)

| client | release | licence | how it was built | jar vs source |
|---|---|---|---|---|
| Meteor Client | 0.5.8 | GPL-3.0 | built from tag in round 5 | ours |
| Meteor Rejects (addon) | `latest-1.21` | GPL-3.0 | GitHub Actions | all own classes have source; shaded SeedFinding, cubiomes (JNI natives for Windows, Linux, macOS), hawtjni |
| MeteorPlus (addon) | 1.21.1_1.0.9.4 | AGPL-3.0 | GitHub Actions, digest OK | 210/210 classes have source |
| glazed (addon, DonutSMP) | v14 | none stated | uploaded by the author, digest OK | 106/106 |
| Trouser-Streak (addon) | 1.4.9 | GPL-3.0 | uploaded by the author, digest OK | 84/84 |
| Asteroide (addon) | 0.2.0 | Apache-2.0 | uploaded by the author, digest OK | 85/85 |
| Aoba | 1.4.3 | GPL-3.0 | uploaded by the author, no digest | own classes match except `AuthCracker` (its window class is in the source); shaded Netty SOCKS codec |
| stardust (addon) | 1.7.0 | GPL-3.0 | uploaded by the author, no digest | 20 classes the tag does not have: the jar was built from a later commit. Not run |
| LiquidBounce | v0.11.1-v0.18.0 support 1.21.1 | GPL-3.0 | no GitHub release assets; downloads a Chromium UI (MCEF) on first start | not tested this round |

### What the audits found

None of them steals anything. What each one does that a player should know:

- **Aoba 1.4.3**: a global chat, on by default, opens a raw socket to `chat.aobaclient.com:42069`
  and sends the player's **username** (not the token) the moment the game starts. It bundles
  Discord RPC as native libraries (loaded through JNA), logs in through MCLeaks
  (`auth.mcleaks.net`) if asked, and ships an **AuthMe password cracker**: a window that tries the
  top million passwords from the SecLists list with `/login` on cracked servers. An attack tool
  against servers, not malware against its user.
- **Asteroide 0.2.0**: reads the session token only to check its length (premium or cracked),
  and connects to its own "RTC" WebSocket server (`rtc.asteroide.cc`) with the username. That
  server can print anything into the player's chat and **disconnect the player from whatever server
  they are on** (`disc` event, with a fake vanilla error message): a remote kill switch run by the
  addon's author. It also ships server crashers (out of Augur's scope).
- **MeteorPlus**: its ChatGPT command sends chat to free GPT proxies (`api.nova-oss.com`,
  `api.naga.ac`).
- **Meteor Rejects**: cubiomes natives (only for its seed-based ore simulation), a `.kick shutdown`
  command that runs `shutdown.exe` on the player's own machine, a port scanner, and account helpers
  that call Mojang's servers.
- **glazed**: network code only in its ESP notifiers (Discord webhooks the player configures) and
  for images; its PvP category is the modern "closet" kit for DonutSMP-style servers.
- **Trouser-Streak**: nothing outside the game; many modules need operator rights.

## Lures: "free clients" that are malware delivery

Searching GitHub for 1.21 clients finds, next to the real projects, a steady stream of
repositories that only exist to deliver a download. Ten were triaged from metadata only
(`lure_triage.py`, 2026-11-30); none was downloaded.

| repository | score | signs |
|---|---|---|
| TalonLaborerRace/meteorclient | 7 | impersonates Meteor ("Meteor Client 2026 - Best Free Minecraft Hacked Client"), no source, 53 stars with no forks or issues, a download badge |
| uniformdecenc/Minecraft-Killaura | 8 | no source, "Free download ... for Windows", an archive password, a download badge; link to a redirector (`direct-ee.com`) |
| vividphase/minecraft-xray-2026 | 7 | no source, archive password, redirector (`p-csx-5.com`) |
| margaretmilot36004115132/Voil-Client | 6 | no source, generated-looking account, "Ghost Hybrid ... Bypass Enhancement Tool Free" |
| Albert669-wq/crashutils-fabric-mod | 6 | no source, 212 stars with no forks or issues, its own GitHub Pages "download" |
| dincberkadral1286/Shoreline | 5 | impersonates Shoreline, no source; same download host as Voil (`downclient.github.io/<id>/`) |
| usuzicec2693349/Donut-SMP-Meteor-Addon | 5 | no source, generated-looking account, "downloader" GitHub Pages |
| owl663/minecraft-overlay-x64 | 5 | "standalone trainer", no source, 546 stars with no forks or issues |
| MrK1nETic/1.21-1.21.1-CPVP-Cheat-Client | 5 | no client source; a zip of someone else's mod committed |
| adrianfota04-svg/krypton-client | 4 | "Official Krypton Client", one file, generated-looking account |

A second pass the same day:

| repository | score | signs |
|---|---|---|
| warlikekitty/minecraft-combat-hack-2026 | 8 | no source, archive password, "Undetected", download badge |
| trustingenfo/Minecraft-Auto-Build | 8 | no source, archive password, "Free download", download badge |
| untruelongit/minecraft-hack-client-2026 | 7 | no source, archive password, download badge |
| pazlomonte60469338671/Exodar-Client | 6 | no source, generated-looking account, "Injectable Ghost Enhancement ... Bypass Tool"; same wording and date as Voil and Shoreline above |
| cehspo/GRASP-a-minecraft-hack-client-1.21.11 | 5 | no source, download through a file host (gofile) |
| suleimanbelkiber-oss/suleimanclient_fabric_1.21.11.jar | 4 | an empty repository named after a jar |
| St4mpde/Manus, kodekarex/BloodDLC-1.21.8 | 3 | no source |
| Salphex/Frost-Client | 3 | no source, a closed jar as release (not a lure by its signs, but nothing to audit) |
| thatboyo/Lumen-Client-WIP-, notdqz/QuietClient, taezeem14/Cigarette-V1 | 0 | source present (Cigarette's jars are built by GitHub Actions); candidates for a source audit, not for running unaudited |

The pattern matches the 2024-2026 campaigns that distribute stealers as Minecraft cheats: no
code, a release or a link to an archive (often password-protected, which keeps antivirus from
scanning it), bought stars, SEO wording, and shared download pages across "different" clients.
The two that share `downclient.github.io` belong to one operation.

**How to tell:** a real client has its source in the repository and builds it (Gradle files,
`src/`); its releases are jars, not archives or `.exe` "loaders"; it does not ask anyone to
disable antivirus. If a repository has none of the code, it is not a client.

## Results in Windows Sandbox (Augur 0.10.0 + round 11)

Every client against a legit vanilla opponent (combat) or next to two vanilla wanderers
(movement), 240 s with the module switched on after 20 s, the plugin's default configuration, the
monitor on. "Caught" means an alert; the time is from the module's activation. **No legit client
(opponents, wanderers) had an alert in any of these runs.**

### Closet and medium settings (Meteor 0.5.8)

| client | setting | result |
|---|---|---|
| Meteor Reach | closet: +0.2 (3.2 blocks) | caught, 17.6 s (Reach/A) |
| Meteor Hitboxes | closet: +0.05 | caught, 75.8 s (Reach/A) |
| Meteor Velocity | closet: 85% horizontal, full vertical | caught, 4.1 s (Simulation/Offset, Velocity/Horizontal) |
| Meteor closet bundle | velocity 90%, reach +0.15, hitboxes +0.03 | caught, 10.1 s (Simulation/Offset, Velocity/Horizontal, Reach/A) |
| Meteor Criticals | closet: Jump mode | caught, 17.0 s (Reach/A, Backtrack/Stale: the module holds the attack until the fall, so it lands on a stale target position) |
| Meteor KillAura | medium: range 3.5, rotates on hit | caught, 3.3 s (Reach/A, Simulation/Offset, Aim/Sensitivity) |
| Meteor KillAura | closet: range 3.0, only while clicking | not caught in 240 s, but only 45 attacks (only-on-click reads the held attack key, which the driver's clicks barely hold); retested: |
| Meteor KillAura | closet: range 3.0, no walls, the aura does all attacking | caught, 61.6 s (Simulation/Offset, Aim/Sensitivity, TriggerBot/Latency, **Probe/Decoy**) |
| Meteor KillAura | closet: range 3.0 on top of human aim and clicks | caught, 25.0 s (Simulation/Offset, Aim/Sensitivity, Aim/Smooth, Velocity/Horizontal) |
| Wurst TriggerBot | closet: range 3.0 on human aim | caught, 30.1 s (TriggerBot/Latency) |
| Wurst AimAssist | closet: 120 degrees/s, 60-degree FOV, human clicks | **not caught** in 300 s: it moves the mouse (rotations stay on the sensitivity grid) and looked human to the statistics; with every probe on every player (`AUGUR_PROBE_ALWAYS=1`: Probe/Aim, Probe/Decoy, Probe/Totem) at 120 and at 200 degrees/s: **still not caught in 300 s**, legit opponents clean |
| Meteor Timer | closet: 1.005 | **not caught** by 0.10.0 (below Timer/Clock's catch-up allowance); with the new **Timer/Drift**: 1.01 in 39.9 s, 1.005 in 62.9 s, 1.003 in 91.9 s, two vanilla wanderers clean |

Blatant settings of the same modules were covered in rounds 4-9 (docs/results.md): every one
caught within seconds.

### New clients

| client | module | result |
|---|---|---|
| glazed | AimAssist (speed 2) | caught, 8.0 s (Aim/Sensitivity) |
| glazed | HumanTriggerBot (randomised delays) | caught, 78.6 s (Backtrack/Stale, Reach/A: it attacks the target after its delay without a new crosshair check) |
| glazed | JumpResetMacro | caught, 185.4 s (Velocity/JumpReset; real players land the exact tick 1.4% of the time, human-data.md) |
| glazed | BreachSwap | caught, 10.1 s (PacketOrder/Post, AttributeSwap/RoundTrip) |
| glazed | TapResetMacro (S on the attack tick, 2 ticks) | **not caught**: legal inputs, see limitations |
| glazed | HoverTotem, LegitCrystalMacro, StunMace | not exercised (their triggers, a hovered totem, the macro key, a raised shield, never occurred; packet mix identical to the opponent's) |
| Meteor Rejects | AimAssist (speed 3) | caught, 7.6 s (Aim/Sensitivity) |
| Meteor Rejects | KnockbackPlus | caught, 6.9 s (SprintReset/Order, Simulation/Offset, BadPackets/DuplicateAction, Sprint/Omni) |
| Meteor Rejects | Boost (dash) | caught, 5.2 s (Simulation/Offset) |
| Meteor Rejects | PacketFly | caught, 0.4 s (BadPackets/Teleport) |
| Meteor Rejects | Glide / FullFlight / Jetpack | caught, 1.0 / 1.2 / 2.6 s (Simulation/Offset) |
| Meteor Rejects | NoJumpDelay | not caught: not knowable on 1.21.1 (limitations) |
| Meteor Rejects | ShieldBypass | not exercised (needs a raised shield) |
| Trouser-Streak | MaceKill (fall-height spoof) | caught, 0.3 s (BadPackets/Position, Simulation/Offset, Timer) |
| Trouser-Streak | TPFly / FlightAntikick | caught, 0.7 s each |
| MeteorPlus | Freeze (blink) | caught, 1.1 s (Simulation/Offset) |
| MeteorPlus | XrayBruteforce | not exercised (sent no dig packets while on) |
| MeteorPlus | TriggerBot | not exercised in the first run (the driver did not aim: 0 attacks); retested below |
| Aoba | Aimbot, Reach, Fly, Timer | not exercised in the first runs (Aoba's command prefix is `.aoba`; the commands went to the server as chat); retested with `.aoba` and a driver that sends chat as Enter does (Aoba hooks after the chat-history call): |
| Aoba | Fly | caught, 1.1 s (Simulation/Offset) |
| Aoba | Timer 1.1 | caught, 4.2 s (Timer/Balance, Timer/Clock, Timer/Drift) |
| Aoba | Aimbot | caught, 23.3 s (Aim/Sensitivity) |
| Aoba | Reach 3.6 | not caught, correctly: Aoba 1.4.3's Reach does nothing (its only hook, in `ClientPlayerInteractionManagerMixin`, is commented out, "TODO Reach?"); 690 attacks at vanilla reach |
| MeteorPlus | TriggerBot (only-crits off, human aim) | not exercised (switched on, 0 attacks in 300 s) |
| Asteroide | nothing switched on | no alert; the monitor recorded its RTC WebSocket (`GET /asws?version=0.2.0` to `rtc.asteroide.cc`) at start, as the source audit said |

**A false positive these runs found (fixed).** In one run, before the harness gave everyone
Resistance, a legit vanilla opponent killed another player and kept clicking the body; the server
had already respawned that player (same entity id) 28 blocks away, and two of the clicks reached
the server before the client had processed the respawn: Reach/A alerted (28.8 blocks, 163 degrees
behind) and the reach Guard refused the hits. Augur replaced a re-spawned entity at once instead of
when the client could have seen it. An attack is now judged by position only once the client has
answered the first ping sent after the target's (latest) spawn; before that it may be aimed at the
previous body, whose place is gone (unit test with the 28-block respawn; it fails without the fix).

### Legit mods

Real players' everyday mods (Modrinth releases for 1.21.1, SHA-512 checked, audited with
`jar_audit.py`), every client legit, so any alert is a false positive or an automation feature.

| mods | where | result |
|---|---|---|
| Lithium alone (rewrites collision and physics code) | obstacle course | clean |
| Tweakeroo + Xaero's Minimap + Freelook | PvP | clean |
| Mouse Tweaks + Item Scroller + AppleSkin | crystal PvP, totem refills through the inventory | clean |
| **Inventory Profiles Next** (default config) | crystal PvP | **alerted**: AutoTotem/Reaction (a popped totem refilled in 3.3 ms), Probe/Totem (it "refilled" the fake empty offhand only the client sees, 12 of 12 times), Inventory/Move and /Rotate (slot clicks without a screen while moving and turning) |
| Sodium; the rendering mods (ImmediatelyFast, EntityCulling, Dynamic FPS) | - | not run: they need real graphics, and HeadlessMC's stub LWJGL makes Sodium refuse to start and the others stop at the title screen |

The Inventory Profiles Next alerts are its **Auto Refill**, which is on by default: refilling a
popped totem (or any emptied hand) by itself is AutoTotem, which crystal-PvP servers ban, and Augur
should flag it. The same mod set without IPN (Mouse Tweaks, Item Scroller) was clean in the same
scenario. Servers that allow IPN for sorting should tell players to switch Auto Refill off; Augur has
no per-mod exemption.

Monitor verdicts for the legit mods: Lithium clean; Inventory Profiles Next asks `ipn.anti-ad.org`
(its version check) and Xaero's Minimap `data.chocolateminecraft.com`; nothing else.
