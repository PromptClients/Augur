# Devlog

How Augur got built, round by round: what was tried, what broke, and what the numbers said. The
[changelog](../CHANGELOG.md) lists the changes; this file explains them.

## Round 16: 2026-12-01, the clients real servers actually get (v0.15.0)

**Goal.** Keep improving toward 0.15: new clients and modules, ideas against bypasses, more data, the
limitations list; download new clients into the VM; commit and push at the end. The user mentioned
Windows Defender might need turning off: it did not (round 14 showed it never removed an open-source
client on the host, and it does not run inside Windows Sandbox, where the clients are fetched).

**The limitation nobody had measured.** Augur runs on Paper 1.21.1, and real servers on an older
version run ViaVersion so newer players can join. Every one of those players was judged with 1.21.1
physics, and the limitations list said so: no newer client had ever been tested. The recent public
bypass reports were all already covered, and the open-source addon index mostly offered builds for
newer versions, which pointed the same way. So the harness learned to launch 1.21.4 clients through
ViaVersion (the input driver now builds per game version), and a survey of every real-client arena
followed: the environment arena (bubble columns, powder snow, slime, honey) alerted all four 1.21.4
clients, 528 violations, and a riptide client got a SprintReset/Order alert. Everything else looked
like 1.21.1.

**Reading the diff.** Fabric Loom decompiled both clients with the same names, and the movement path
was diffed method by method. Travel in air, water, lava and while gliding is unchanged. What changed
in 1.21.2: a jump keeps a larger upward speed; tiny moves are applied; the client no longer tracks its
own fall distance at all (the server does it from the packets), which removes powder snow's falling
shape and the post-move water check; and block effects moved from the end of the move to the end of
the tick, after friction and gravity. Mojang compensated honey for the new order (it undoes and
redoes gravity and drag), but not bubble columns or slime. The shift key is now sent before the
sprint state. Each rule became a branch in the simulator for clients the translator reports at
1.21.2 or newer, with a unit test that checks it both ways.

**Back on real clients.** With the new rules every 1.21.4 client in every arena was clean, 0 of 33,
at the per-tick rate of 1.21.1 clients run the same way as a regression check (0 of 29): swimming
alone went from 31 ticks over the threshold to 2, the environment arena from 523 to 2. One arena
stayed high, Ely Bounce, and the clients' own traces explained it: a 0.0294 extra push on landing
jumps, exactly 0.1 x 0.3 x 0.98, and a glide that switched off for one tick right after it started.
Both are vanilla rules that hold in 1.21.1 too. A pose left over from gliding counts as crawling
(0.3x input) until it updates at the tick end, and the engine offered that box unslowed; newer
clients also drop sprint on that tick, which makes the landing jump lose its boost and brings a
sprint restart, whose flags echo then crosses the next elytra start and clears the client's own
glide flag for a tick. The engine only tracked echoes sent while it knew the client glided. Both
fixed: 12 ticks over the threshold became 1 in 9,000.

**New addons.** An index of 940 open-source Meteor addons gave three for 1.21.1 worth running:
meteor_tianyi (a PvP addon with Chinese module names, written with AI assistants per its authors),
CapyAddon and PathSeeker. All were fetched, sealed and audited in the networked sandbox. Typing the
Chinese module names needed one more harness fix (non-ASCII text survives the Windows command line
only as escapes), and two more after the run (the runner and the batch summary crashed printing it,
skipping the monitor report). Six tianyi modules and CapyAddon's HitboxDesync were caught in 0.7-44
s; the crit spoof is the interesting one, two position packets 0.00042 blocks down and back, which
Timer/Drift catches by their count. AutoBurrow turned out to do nothing at all (its handler is
never registered), PathSeeker needs a Baritone build the store does not have, and the monitor's one
"malicious-looking" verdict was Baritone extracting its own pathfinding library.

**Numbers.** The bot gate, which only has 1.21.1 clients, is where 0.14.0 left it: 189/189 caught
on both seeds (186 within 30 s, the slower three the known `aimassist`) and 0/303 legit sessions
alerted on either. The 360 s slow group caught the stealers and the nearest-target aura again and had
one legit alert in each of two runs, both bot artifacts this round did not touch: a hit along a
grazing ray at 3.30 blocks (bots attack by closest-point distance), and a looting bot's duplicate
rotation packets on a seed the group had never run. Real 1.21.4 clients through ViaVersion: 0 of 33
alerted (5 of 33 before). 224 unit tests.

**Left open.** Clients from 1.21.5 on: their input vector, collision epsilons, trigonometry and
velocity precision change again, judging by another anticheat's version branches; not run, not
modelled. PathSeeker with Baritone's API build. The weak ThunderHack responses to Probe/Ghost: its
Aura's ray test only counts hits on its current target, so a removed ghost blocks the next one for
two ticks, which does not explain them all.

## Round 15: 2026-12-01, a ghost nobody can see, and the mobs nobody modelled (v0.14.0)

**Goal.** Keep improving: new clients and modules, new ideas against bypasses, more data, the
limitations list; commit and push at the end. The user also asked what the "approval" their phone
had been waiting on was: not a commit, but Git Credential Manager's account picker (two GitHub
accounts are stored) for the v0.13.0 tag push. The repository now names its account, and the tag
went out without a window.

**A decoy in front, invisible.** Probe/Decoy only reaches auras that look behind the player, and
only within ~100 ms, because the player could see the decoy. An invisible player that wears nothing
is drawn by nothing in vanilla: not its model, name, shadow, cape or debug hitbox. So a decoy can
stand in front of the player, where FOV-limited auras and aim assists look, for as long as needed:
a human's camera path cannot depend on where it stands. Reading the open-source clients' target
filters showed most auras and assists target invisible players by default (Wurst's AimAssist is the
exception). The round ends on a stopping rule that treats both mirror spots alike, before the view
comes near either, so a human never meets the ghost by chance.

**A scare in the null.** The first bot runs averaged +0.08 on the legit bots (z = 2.8 over 532
rounds), where an exact null says zero. Nothing in the bots reads other entities, so a leak looked
impossible, but an experiment is cheaper than an argument: 1,608 rounds of six legit profiles at
three latencies averaged -0.0045 (z = -0.25). It was chance. The real-client driver, though, *would*
have leaked: its fight mode notices any player inside a 70-degree cone, invisible or not. It now
ignores what the game does not draw.

**Mobs push.** On the client every living mob's tick pushes the players it overlaps with the same
formula as a player push. The engine modelled players only, and the harness had never had a mob. A
real-client arena with an animal pen and a villager hall settled it: with the 0.13.0 engine all four
legit clients were flagged (92-163 alerts each); with mobs as pushers, none. A first version gave
mobs the player's candidates (two pushes per tick) and left 27 crowd ticks over the threshold; a mob
pushes once, from its own tick, and that left 2.

**A rocket report.** A public report (2026-11-29) about moving anywhere inside a box allowed around an
unboosted elytra glide does not apply to an engine that simulates the rocket formula; reproducing it
needed rockets in the bots, whose library boosted with the wrong look for a guessed duration. Fixed
in the bots' physics fork; `fireworkbox` is caught in seconds and `legit_rocket` is clean.

**Numbers.** Seed 1337: 189/189 cheat sessions, 0/303 legit alerted; seed 9001: 188/189 (the slow
`aimassist` once), 1/303 legit (an opponent bot standing on ground only its own world had: the
world-desync class of rounds 3 and 5). Probe/Ghost caught the nearest-target aura bot at every
latency (79-153 s) and six real modules in Windows Sandbox (121-198 s), and stayed silent on Wurst's
AimAssist, which filters invisible entities, as predicted. The weak `assist_wander` bot matched three
rounds in four and was not caught within 360 s: Probe/Ghost needs a hundred rounds at that rate.
217 unit tests.

## Round 14: 2026-12-01, Fitts's law, scaled players and a sealed client store (v0.13.0)

**Goal.** Keep improving: new clients and modules, new ideas against bypasses, more data, the
limitations list. The user also asked whether downloaded clients were being deleted by Windows
Defender, and suggested downloading them in the VM with Defender off. Commit and push at the end.

**What Defender had deleted.** Its detection history answered the question: Vape loader downloads,
files derived from them, and a test DLL of an unrelated tool, all from earlier rounds. None of the
open-source clients the harness runs had been touched. The suggestion was still a good one, and it
became a design: clients are now kept on the host only as sealed vaults (inert at rest; read in memory
for static audits) and fetched inside a networked Windows Sandbox that runs nothing it downloads, then
unsealed only inside the test VM. A surprise on the way: Defender does not run inside Windows Sandbox
on this machine at all.

**A check from the hand, not the network.** Humanised stealers (random 2-4 ticks, 100 ms plus a
random part) pass every pacing check, because their delays are as irregular as a hand's. What a hand
also does is take longer to reach a slot further away. OpenAI's VPT recordings have the cursor on every
GUI tick: 10,750 real inventory moves give 150 ms per bit of Fitts difficulty. Inventory/Fitts compares
consecutive moves of different length and bets, anytime-valid, that the click pace does not follow the
distance. The first null (mean 0.2) held on the first 240 episodes; with 1,110 episodes the slowest,
noisiest player came in at 0.21, and the null moved to 0.15.

**A false positive found by real timing.** The bot that loots with real players' move times tripped
Inventory/ClickSpeed. Augur counts client ticks by movement packets, and a client standing still with
a screen open sends one only every 20 ticks, so a hand clicking about once a second looked like a
click on every tick. ClickSpeed now also wants the clicks within 80 ms of each other.

**Scale.** The player's own `scale` attribute was the last attribute that exempted movement outright.
In vanilla it changes nothing but dimensions (box width, height, eye height of every pose), so the
simulator takes the scale per tick and every dimension follows it; only a change in flight is exempt.
A control test runs a scaled client against an engine at the wrong size and must mispredict.

**Optimizers that clip.** HCsCR's source says what crystal optimizers do with anchors and beds: the
player's collision with a detonated anchor or bed goes on the click, a round trip before the server's
explosion. Augur now treats such a block as possibly air for that client until the server has answered
the click (the block is about to be air anyway).

**Clients.** LeavesHack 1.11.0 (a Meteor addon built against another prediction anticheat),
WaveXinAddon 1.8.0 (made for a server running one) and HCsCR 2.1.14, pinned by GitHub's digests,
fetched and sealed in the VM, audited in memory and cross-checked against their sources. Every
LeavesHack and WaveXin module that ran was caught (an elytra fly built around swapping the chestplate
for an elytra and back every three ticks gave itself away through inventory clicks under a spoofed
rotation), and HCsCR was clean. Four real stealers, one of them set up to look human, were all
caught by Inventory/Fitts; two looters clicking at real players' pace were not.

**Scale, found by a real client.** The first traced scale run had one tick 0.095 off, the instant
the server shrank a client from 1.6x to 0.6x: the client had moved one more tick with its old box.
The bytecode says why: `LivingEntity.tick` runs `aiStep` before `refreshDirtyAttributes`. The engine
now leaves that tick out, Reach waits a tick longer, and other players keep their larger box a tick
longer too.

**Numbers.** 186/186 on both seeds with 0/294 legit sessions alerted (the first seed-1337 run had one
Aim/Smooth alert on a bot opponent, the margin known since round 11, and one slow aim assist; a
superseded run before the last two engine changes had a cobweb-arena Velocity alert, which led to the
Velocity change). Inventory/Fitts: bots caught at 83-146 s, real stealers in 70-240 s, no legit
looter ever alerted. 210 unit tests.

## Round 13: 2026-12-01, solid things, a NaN and a crystal-PvP addon (v0.12.0)

**Goal.** Keep going toward 0.12: new clients and modules, new bypasses, more PvP data, the
limitations list; commit and push at the end.

**What was still skipped.** After round 12 the exemption list looked short, but two items on it were
wide: every tick with a trapdoor and *any* climbable block near the player was exempt (meant for
trapdoor ladders, it covered every ladder with any trapdoor near it), and every tick beside a
shulker box, open or shut. A third gap was not on the list at all: boats and shulkers are the
entities a player collides with, and the engine did not know about them, so standing on a parked boat
could not be explained. Trapdoor ladders now follow vanilla's rule (open trapdoor, ladder below,
same facing); a shulker box is a cube unless its lid may be moving, which comes from the block events
each client was sent; boats and shulkers are exact boxes once the client's interpolation has
finished, and ticks near a moving one are left out.

**The boat pushes back.** Building a real-client arena around parked boats turned up a detail no
bot would show: a boat's own tick pushes a player standing beside it (`pushAwayFrom`, 0.05 per tick)
when the player's feet are not above the boat's bottom. Without it, walking into a parked boat would
have been flagged; it is now one of the engine's push candidates. The first real-client run also
showed the server re-sending a parked boat's unchanged position every few seconds, which counted as
movement: a boat is now still when both interpolation bounds have converged on its position.

**Reports from the week.** A horse-fly addon sends NaN steering input to break prediction maths
(BadPackets/Steer refuses anything a vanilla client cannot send); "Ely Bounce" chains legal jumps
and glides (a false-positive test on real clients); a cobweb-breaking NoSlow was already covered by
the round 7 bot. Scaled opponents were a false-positive risk Augur had missed: their hitboxes were
always the unscaled 0.6 by 1.8.

**Wurst's AimAssist, explained.** The one aim cheat no round has caught on a real client turned out
not to be "too weak" so much as shaped differently: it aims at the closest point of the hitbox and
does nothing within a degree of it, so the aim probe's shifts of up to 1.2 degrees often land in
its dead band, and its pull scales with the frame rate the headless harness lacks. Aim/Reaction,
built for it in round 4, cannot be switched on: real players in 247 hours of replays reach a higher
early response than the assist did.

**BlackOut.** A Meteor addon for crystal PvP and anarchy servers, built for exactly the harness's
Meteor and game version, audited (its jar matches its source class for class, no network code) and
run only in Windows Sandbox. Twelve of its modules were caught, most within seconds; two findings
were about the test rather than Augur: Tick Shift banks a tick only when the client sends no movement
packet at all, which never happens while the driver nudges the mouse (a new stand-still-then-sprint
mode caught it in 4-5 s), and Sprint+ Rage sets a flag that 1.21.1's own movement code clears in
the same tick. Ping Spoof was caught by the transaction ordering itself: a client that holds its
pongs but acts on newer packets takes knockback before it could have, by its own answers. Marlow's
Crystal Optimizer, which most crystal-PvP servers allow, played crystal PvP without an alert.

**Numbers.** 186/186 cheat sessions on both seeds with 0/294 legit sessions alerted and none
refused. A first seed-1337 run had one legit alert, the bots' cobweb Velocity class of round 8 in a
part of the engine this round did not touch; the rerun was clean. Real clients: no alert on trapdoor
ladders, shulker boxes, boats or Ely Bounce once the elytra fix was in (a server-given elytra used
within the round trip had drawn a FallFlying violation).

## Round 12: 2026-11-30, where the engine was not looking, and fake lag (v0.11.0)

**Goal.** Keep improving toward 0.11: new clients and modules, new ideas against bypasses, more PvP
data, and the limitations list.

**The exemption surface.** The limitations list said powder snow, scaffolding and bubble columns
were exempt. Reading the code showed how wide that was: any "dynamic" block within about 0.7 blocks
of the player exempted the whole tick, and "dynamic" included every block with a random render
offset, which is every short grass, fern and flower. The harness world is a superflat, so no test
had ever stood in grass. A meadow arena confirmed it: an 8% speed module took 32.5 s to flag among
plants against 1.0 s on the bare floor, and a legit bot drew an alert there (knockback that arrived
in an exempt tick was dropped).

**Closing it.** The render offset is a pure function of the position; Augur now computes it as
vanilla does and checks it against the server's own shapes when it loads (it caught a protected
method and the fact that short grass keeps its outline in place while flowers move theirs).
Scaffolding and powder snow get the collision their context gives the player (feet height, sneaking,
fall distance, leather boots); powder snow's slowdown, climb and freezing, and bubble columns' pushes
are simulated cell by cell. One trap: the shapes recorded with vanilla's empty context include
scaffolding's full stable shape, so real clients walked into ghost legs until that was removed.

**Real clients as the reference.** A new `env` scenario teleports four vanilla clients through
plants, bamboo, dripstone, a scaffolding tower with a hanging bridge, both kinds of bubble shaft and
a powder snow pit. Each alert in the first runs was a real gap: a jump held during the jump delay
still climbs; sneaking on a scaffolding bridge makes all nine key combinations fit with different
velocities (the engine kept two); a swimmer teleported into a bubble shaft fits two box heights that
overlap a different number of bubble cells; the first tick after a teleport is ambiguous between
resting and hovering; and a powder-snow slowdown survives a teleport. The final run: 23,057 movement
packets, none over the threshold.

**Fake lag.** A dynamic fake lag (hold everything while an enemy is 2-5 blocks away) looks like a lag
spike to the server, so it had been left out: telling it from real network trouble seemed to need
real network data. A probe needs none. Probe/Lag puts the decoy of a decoy round near or far by a
coin and measures how late the next ten ping answers come: a network cannot know where an unseen
entity stands, so lateness that follows the coin is evidence with an exact false-positive bound.
Lag rounds only run while no real player is close (a real enemy triggers the module by itself).

**Data.** The user asked for more PvP data; the one new candidate turned out to be survival, not
PvP, but better than expected: GamingDatasets' ten hours record every client tick's exact position
and keys plus the chunks around the player. Replayed through the engine in the players' own worlds,
92.4% of ticks were exact; the misses clustered in water and on stairs, which real 1.21.1 clients
did not reproduce (a later 1.21 client, most likely), and the replay's own "wading under a carpet"
geometry found a real gap (a forced swimming pose is not crouching). The same ticks through the
rotation checks: no alert in 363,288 rotations.

**Numbers.** 186/186 cheat sessions caught on both seeds (182 and 183 within 30 s), 0/294 legit
sessions alerted and 0/294 with a refused packet on both. Real clients: no alert in the env,
shallow-water and probes-always runs. Meteor in Windows Sandbox: Jesus on powder snow, Collisions,
Spider and Speed caught in the new arena; FastClimb caught once its climbs are long enough.

## Round 11: 2026-11-30, the virtual machine, closet settings, malware (v0.10.0 continued)

**Goal.** The user enabled Windows Sandbox and asked to keep expanding 0.10 rather than push it:
run new free clients in the VM at closet, medium and blatant settings, make the VM a sandbox that
shows whether a client is malware (files, network), read the clients' sources before running them,
run legit clients, find more real PvP data, and research bypasses.

**The VM as a malware lab.** The round-10 runner became a test bench with a monitor: Sysmon,
fake credentials with read auditing where token stealers look, a JVM agent that sends every
host-name lookup in the client to a fake internet inside the VM (127.0.0.2, which records TLS
server names and plain HTTP), and snapshots. The first self-test failed in an instructive way:
Java picks its resolver through the thread's context class loader, and Fabric's loader cannot see
the agent, so every client died on its first lookup. Then the report called every vanilla client
MALICIOUS-LOOKING (BAM bookkeeping, conhost, a launcher querying its own game), which is why every
finding is now compared with vanilla clients of the same run. After that, a canary mod that acts
like a stealer was caught on all eight of its actions, the vanilla clients on none.

**Clients.** Real open-source projects with 1.21.1 builds were audited from source and from the
released jar (a new static scanner, and a class-by-class comparison with the tagged source):
Meteor Rejects, MeteorPlus, glazed, Trouser-Streak, Asteroide and Aoba. None steals anything; Aoba
sends usernames to its chat server and registers a Discord URL handler that outlives it; Asteroide
lets its author's server disconnect its users. Next to them on GitHub are dozens of "free client"
repositories with no code, password-protected archives and bought stars; 22 were triaged from their
metadata and none was downloaded.

**Closet settings.** Augur caught the closet modules within seconds to minutes (reach +0.2,
hitboxes +0.05, velocity 85%, a 3.0-range aura, jump criticals, TriggerBot, glazed's macros). One
legit client alerted in 57 legit sessions, and it was a bug: a vanilla opponent kept clicking a
player it had just killed while the server respawned that player (same entity id) 28 blocks away,
which read as 28-block reach. Attacks are now judged by the target's position only once the client
has seen its latest spawn. The misses were instructive: Meteor's Timer at 1.005 sits below Timer/Clock's
catch-up allowance (new check Timer/Drift), an S-tap macro and NoJumpDelay use only legal inputs,
and a low-gain mouse aim assist (Wurst AimAssist at 120 degrees/s) looked human. Several first
results were not results at all: a closet aura that barely attacked, Aoba's commands (its prefix is
`.aoba`) going to the server as chat, a TriggerBot whose driver never aimed, and Sodium refusing
HeadlessMC's stub LWJGL, which the harness had been reporting as "clean". It now says NOT JOINED.

**Legit mods.** Lithium, Tweakeroo, Xaero's Minimap and Freelook were clean. Inventory Profiles
Next was not: its Auto Refill refilled popped totems in 3.3 ms, clicked slots while the player moved,
and refilled the fake empty offhand of Probe/Totem in 12 of 12 rounds. That is an AutoTotem, and the
detection stands; server owners get a note.

**Data.** The user was right that real PvP data exists: Replay Center's archive holds 1,529
PvP-tagged replays and rounds 7-10 had used 304. All of them (965 usable players, 247 hours)
recalibrated Aim/Smooth's early-response bar from 0.75 to 0.85 (four real players reached 0.80), and
ReplayMod's own motion records gave the first real jump-reset rate: 1.4% of 2,956 knockbacks.

**The gate took three runs.** The first had one legit alert: an elytra bot at 120 ms that stopped
gliding when Augur expected a glide. The cause was in the bots, not Augur: prismarine's physics end a
glide on touch-down, the vanilla client never does (only the server's entity data ends it), and the
landing had fallen inside a pending teleport, where the server ignores movement and so never ended
the glide. The second run, with the bots fixed, had a legit opponent reach Aim/Smooth's lag-0
verdict; what separated it from every assist was persistence into the next tick, so that bar went
from 0.5 to 0.6. The third run then missed one `aimassist_strong` session, which looked like the
new bar's fault and was not: the telemetry showed that fight never reached the other conditions, and
a 240 s run found 297 qualifying evaluations of the assist, none below 0.65. Final: 180/180 and
179/180 caught, 0/282 legit alerts on both seeds; Timer/Drift never touched a legit session.

## Round 10: 2026-11-29, a real jail, riptide and crawling, decoys (v0.10.0)

**Goal.** Keep researching bypasses, test more clients "verified and kept in a jail, not just a
network jail, like a VM", find PvP data for more modes, and go beyond simulation and the existing
probes: new detections for minigames (bed wars), mace and crystal PvP.

**The jail.** The network jail of round 7 only redirected Java's proxy settings. The new jail runs
every client as a Windows AppContainer inside a job object, without administrator rights: the
processes inside could not read the repository, the Desktop or `.ssh`, could not reach the internet,
DNS, the host's own server port, other processes, the registry or the clipboard. The game reaches the
server only through a relay over two named pipes that only its container may open. Getting a real
game to run inside took three fixes: Java's `toRealPath` lists every parent folder and an
AppContainer may not list `C:\` (so the jail has its own `subst` drive), the JDK's `Files.isWritable`
lies to low-integrity processes (Fabric's remapper believed it), and an environment block without the
profile variables makes `CreateProcess` fail. It also exposed that the jailed process inherited the
harness's whole environment; it now gets system variables only. Two vanilla clients played jailed,
and the jail log shows what an offline vanilla client tries to reach by itself (Mojang's session and
services hosts). The user wants a virtual machine before any cheat client runs, so a Windows Sandbox
runner (Hyper-V, networking off) is ready for when that feature is enabled, and Meteor Rejects was
only audited this round.

**Two exemptions turned out to be holes.** Riptide had been fully exempt since round 5, and every tick
in which not even a crouch fits was exempt as "crawl". A public bypass report about GSit's `/crawl` (a
client-side barrier carried over the player's head) showed what the second one means: a crawl that a
plugin forces in open air made every tick of movement exempt. Both are now simulated from the
decompiled client. Riptide is a hypothesis in the tick of a release (vanilla's own enchantment strength
and rain test, the 1.2-block lift on the ground with collision); crawling is the 0.6 box with the
sneak slowdown. On real clients the boost was exact from the first run; the misses were a spin attack
hitting another player (the attack's sprint-hit slowdown comes before the bounce) and teleports into
chunks the client had not loaded yet, now exempt as `embedded`.

**Decoys.** Probe/Aim needs a fight; most kill auras target in every direction. Probe/Decoy shows one
client a player standing behind it (or a fireball flying in, for bed wars' AntiFireball), at one of
two mirror spots a coin picks after both were checked, and reads the direction of the first turn in
the ~100 ms after the client could first draw it. A human cannot see it, so the direction matches
the coin half of the time whatever the player does; an aura matches every time. The legit test
driver turned out to be an aura in this sense: it switched to any nearer player at once. It now
notices players only after they have been in view for 300 ms, as a person does.

**What the gate said.** Run for every player, the decoy probe gave the bot harness bursts of Timer
alerts: 41 legit sessions in the first full run, 102 in the second (after the probe's own ping was
removed, which was the first suspect), 0 of 93 in an A/B with the probe off. All bots flagged in the
same minute, the signature of the one Node process that runs them stalling and catching up. Real
vanilla clients had shown nothing in 835 rounds. The cause was not found, so the probe now runs on
suspects only, as the other probes do.

**Numbers.** Seed 1337: 176/177 cheat sessions caught, 0/279 legit flagged; seed 9001: 177/177, 1/279 (a bot desync). Real vanilla clients: no legit alert in the final runs, two new false-positive classes found and fixed (clicks from a 0.6-high pose, the spin-pose window). No cheat client ran: the virtual-machine layer waits for the user.

## Round 9: 2026-11-29, mace PvP automation and mitigation (v0.9.0)

**Goal.** Keep expanding and optimizing: research anticheats, bypasses and clients with the research
servers, find PvP data nobody has looked at yet, and cover mace PvP (auto mace and smash assist,
breach swap, stun slam, wind-charge and pearl macros, elytra swappers). Take ideas from another
anticheat's public check list (its "limiters" among them) under Augur's own names.

**Where the mace cheats are.** Not in the big clients: in about a dozen small open-source Fabric
mods (BetterMaceSwap alone has 73,000 downloads), almost all for 1.21.11 and 26.x. Their source shows
two packet patterns: everything inside the attack event (an axe hit, a slot change and a mace hit in
the same tick) or everything from `END_CLIENT_TICK`, after the tick's movement packet. The fake-fall
"MaceKill" family (Wurst MaceDMG, LiquidBounce MaceKill, Meteor's mace Criticals) moves the player up
and back down in packets right before the hit.

**The vanilla tick is the check.** Decompiling `MinecraftClient.handleInputEvents` gave a strict
order: hotbar keys before attacks, attacks before uses, the slot synced only right before an
action's packet, one crosshair target per tick. A hand, however fast, cannot make the client send
`ATTACK, SLOT, ATTACK` inside a tick. **ActionOrder/Tick** turns that into ten rules with no
threshold, judged only where the engine proves a single tick. It caught every same-tick mace macro
bot within 11 s, and the real vanilla clients (duel, crystal and mace PvP, wander, crowd, replays)
never tripped it.

**Data that changed a check.** The markov-ai gaming dataset on Hugging Face has raw keyboard and
mouse events from Lunar Client 1.21.11 PvP practice. It showed that humans press the hotbar key in
the click's own tick 19% of the time, so manual attribute swapping is normal and the swap-in alone is
no evidence, and that the old AttributeSwap rule (swap in on the hit, back within a tick, alert at
three) would flag about 2.3% of a fast swapper's swaps. It is now a rate test.

**Mitigation.** Augur only alerted until now. The **Guard** layer refuses single impossible packets
before the server sees them: a hit right after an unexplained move (every fake-fall smash), a hit or
right-click beyond any possible reach, an attack on an entity the client cannot know, a block broken
too early (the client's prediction is undone through its sequence number), more than 30 attacks a
second. Real Wurst MaceDMG and Meteor Criticals were caught and their smashes refused; no legit bot
or real client ever had a packet refused.

**What broke.** Mineflayer removes the blocks listed in every explosion packet, also for wind
charges, which vanilla never lets break blocks: bots fell through ground that still existed, and
Simulation flagged their legit opponents. And a real client punched a wind charge (vanilla lets you
deflect them): the client moves projectiles itself, so the hit looked like 3.26 blocks of reach.

**Optimization.** A per-packet benchmark and a JFR profile pointed at Timer/Clock's window scan on
every ping answer and chunk-map lookups during collision gathering; ping answers got 25% cheaper.

**The guard's first threshold was wrong.** The full runs refused hits of five legit bots: the
move guard reacted to *any* Simulation flag, and single weak engine flags (0.04-0.40 blocks, never
an alert on their own) sometimes come right before a hit. A fake smash needs more than 1.5 blocks
of fake fall, so the threshold is 1 block now; the confirmation run had no legit refusal.

**Numbers.** 174/174 cheat sessions caught on both seeds, legit alerts 0/276 and 3/276 (the 200 ms
bot desync class), 0/63 in the confirmation run with the final build. Real clients: 0 of 22 legit
alerted, the two real mace-spoof modules caught and refused, ThunderHack AutoCrystal caught by the
new tick-order check.

## Round 8: 2026-11-29, crystal PvP automation (v0.8.0)

**Goal.** Keep improving with the research servers, run new clients in the network jail, find more
PvP data (YouTube links to `.mcpr` files, public `.mcpr` archives), study another anticheat's published checks for ideas, and
above all deal with what the user sees most on servers: AutoTotem and AutoCrystal.

**That anticheat** turned out to be source-available under a noncompete licence: Augur
may not use its code at all, so it was read for ideas only. The one that changed Augur is its
AutoTotem challenge (take the offhand totem away and watch for an instant re-equip). Augur's
version, **Probe/Totem**, shows the empty offhand to the client only, with a coin and a placebo arm
and a likelihood-ratio martingale over the responding rounds, so its false-positive bound needs no
calibration and no player can lose a totem to it ([research/crystal-pvp.md](research/crystal-pvp.md)).

**Crystals never move.** That makes exact geometry possible: Hitbox on crystals (auras that do not
rotate), AutoCrystal/Exact (auras' rotations point exactly at the crystal's base, centre or top),
and Place/Exact for the face-centre cursors that crystal auras, Surround, AutoTrap and AnchorAura
build from the block. The null for Place/Exact was measured on 12,271 real placements: none came
within 1e-4 of a face centre.

**What the real clients taught, again.** The first real crystal-PvP runs alerted on three legit
clients: a player standing still sends no movement packets, so a slow totem refill looked instant
to a check that counted ticks by packets. Then a legit Reach alert (Reach cast from the latest eye
only; an explosion had knocked the attacker back a block), and phantom blocks (every placement
predicted a block, also crystals on obsidian). None of the three could show up with bots, which send
a packet every tick, never get blown back by their own crystals, and do not place crystals and
blocks in the same arena. The harness had its own share: the server ran on peaceful, so every
crystal aura computed zero damage and never fired; ClickCrystals' chat commands never reached it
headless; and the per-pop totem resupply landed in the bots' main hand, which vanilla pops first,
so the offhand watchers had nothing to do.

**Clients.** ClickCrystals 1.2.9 (MIT) was source-audited and built without its unrelated prebuilt
utility jar; Meteor's CrystalAura, AnchorAura, AutoTotem and Surround, ThunderHack's AutoCrystal and
AutoTotem and ClickCrystals' two crystal macros ran against vanilla crystal-PvP opponents.

**Data.** No public crystal-PvP recordings exist that this round could find (archive.org, Replay
Center metadata, YouTube descriptions, Reddit); the real-client crystal scenario stands in for the
legit side.

**Numbers.** Bot harness: 153/153 cheat sessions on both seeds (150 within 30 s; `aimassist` 37-43 s
by design), 0/249 legit on seed 1337 and 2/249 on seed 9001 (the cobweb-arena knockback class
0.7.0 showed below the line). Totem probe sessions: both offhand watchers caught by Probe/Totem
(140-236 s), the legit random swapper clean. Real clients: 0/19 legit, 10/11 module
configurations caught. 80 checks; 141 unit tests (`CrystalTotemTest` new).

## Round 7: 2026-11-28, the 2026 bypass reports, mounts and real PvP (v0.7.0)

**Goal.** Use the new research tools (the `forum-research` server: GitHub issues of anticheats and
clients, MPGH, elitepvpers; UnknownCheats) to find what gets past Augur now, try new clients after
verifying them, mine the ReplayMod replay archives the user found on the Internet Archive for real
player data, and keep improving.

**What the reports found.** 2026's public bypass reports and LiquidBounce's new mode table, each
reproduced against Augur ([research/bypass-reports-2026.md](research/bypass-reports-2026.md)):
- *KeepSprint with a slot-swap disabler* beat Augur 0.6.0 outright: two slot packets before every
  hit made each sprint-hit "uncertain". Vanilla compares the held item once per tick, so Augur now
  does too (A/B against 0.6.0: no alert before, 6.6 s after).
- *Cancelling the teleport confirm* freezes the player on the server while the client moves and
  hits. Vanilla confirms before it handles any later packet, so a ping answered first is proof:
  BadPackets/Teleport, deterministic.
- *Cobweb breaking* (NoWeb by digging the webs) was already caught.
- *Mount speed and mount fly* were not checked at all, and **BoatFly/Gravity had never run**:
  riding set Augur's general exemption and the check returned on it.

**Mounts.** Vehicle/Speed and Vehicle/Fly bound a ridden mob by vanilla's `travel` using the mount's
own attributes. The first version flagged every vanilla rider; real clients riding horses, donkeys,
camels and pigs showed the four places it was wrong (the client's extra 0.98 for a mob it
controls, Y-first collision at edges, 1.21's swept step-up, the supporting block's slipperiness),
and the final version holds real riders to the bound exactly (largest excess 0.0) while Meteor's
EntitySpeed and both BoatFly modules are caught. The same runs found a duplicate-rotation false
positive for riders, and that the harness server had been discarding every animal.

**Real PvP with targets, at last.** Every earlier round reported that no public data pairs real
players' rotations with their targets. ReplayMod's Replay Center does: 15,083 uploaded replays on
the Internet Archive, packed in yearly tars that archive.org serves member by member. A converter
turns a replay into an Augur recording (attacks inferred from swings and hurt statuses, the
client's receive order standing in for pings), and a quantization test on full-precision harness
recordings showed the replays' 1.4-degree rotations neither create nor hide what Aim/Smooth
measures. Over 205 replays (52.7 h) real players couple their aim to the target in the same tick
far more than the bots' modelled hands; one replay reached Aim/Smooth's verdict at t 3.11, so the
cutoff moved to t >= 4, which every cheat bot clears.

**A new client, verified first.** ThunderHack Recode was source-audited (telemetry of the username,
remote capes and configs, no credential access), built from a pinned commit with Gradle's wrapper
checksum verified and its prebuilt native library removed, and run behind a new network jail that
logs and refuses every outbound Java connection. Its anticheat-bypass modes were caught in 1.4-13.6 s; its
AimAssist, like Wurst's, was not separated.

**Numbers.** With five new profiles a phase runs 126 bots, and the single-batch runs got slower and
let three bot-side desync classes cross the alert line (4/237 and 3/237 legit). Playing each phase
in two batches (`--batches 2`) removed all of it: 141/141 and 140/141 cheat sessions caught (one
`tickbase` session at 200 ms ended at VL 2.4 of 3.0), 0/237 legit on both seeds, only `aimassist`
over 30 s. Real clients: 0 of 12 legit vanilla clients, 0 of 5 riders, 0 of 4 ThunderHack opponents
and the ThunderHack control alerted.

## Round 6: 2026-11-28, "better than simulation" (v0.6.0)

**Goal.** Some clients already get past simulation-based anticheats: find a method that
is better than simulation, keep expanding Augur, and keep looking for real player and PvP data.

**Why simulation can be bypassed.** A prediction engine proves that *some* legal input explains a
movement. A cheat can ride whatever tolerance it allows, choose the most favourable reading
wherever the server is uncertain, cheat with perfectly legal inputs (silent rotations with
movement correction), or cheat with information (kill aura, X-ray), which leaves no movement
anomaly at all. The second class Augur's engine already closes; the other three need different
evidence ([research/beyond-simulation.md](research/beyond-simulation.md)).

**Randomized probes.** The idea that carried the round: instead of watching and comparing with
humans (which needs human data that does not exist for PvP), run an experiment. A cryptographic
coin decides a small stimulus the client cannot tell from normal play; for a human the response
is independent of the coin, so a betting martingale bounds the probability of ever alerting by
alpha, whatever the player does. Probe/Aim shifts the opponent sideways by ±1.2° in one player's
packets; Probe/Ore keeps hidden decoy ores, 10% of them sent and 90% kept on the server as a
placebo. Most of the round went into making them *detect* without touching that bound:
- the window first opened on the ping before the shift, up to 50 ms before the shift arrived; an
  extra ping right behind each shifted packet now pins it;
- the response is measured against the opponent's *unshifted* rendered position (the client's
  interpolation is linear, so the probe's share of every view is tracked exactly), with the
  estimator chosen per player from earlier probes only;
- the probe broke Aim/Smooth on the first try: its sharp shifts are followed within a tick, which
  removed the lag-1 persistence Aim/Smooth requires. Passive aim statistics now regress on the
  unshifted view;
- a 4-minute A/B run with probes on and off gave the same reach distribution over 2,600+ legit
  hits each; Reach and Hitbox still also accept the unshifted view while a shift is active;
- decoys passed on the way count for the player, so in a small built block of stone they swamped
  the signal; decoy density now follows each column's hidden rock, and only digs that open a
  decoy's face count (a head-on rule was tried and dropped: it rejected the X-ray's own approach).

**Real clients.** Baritone 1.11.3's `#mine` (it walks to every ore it knows from the loaded chunks,
hidden ones included) was caught by Probe/Ore after 2.8 minutes of mining; Baritone with
`legitMine` stayed clean. Meteor KillAura was caught by Probe/Aim after 169 probes. Wurst's
low-gain AimAssist was not separated, as expected. Every legit real client went through roughly a
thousand probes or more without an alert.

**Input forensics that did not work.** Movement correction re-chooses the keys every tick relative
to the sent yaw, which is what lets silent auras pass a prediction engine. Real players (VPT) do
change keys in step with fast turns (61-78% "against the turn" above 15° per tick), so a sign
test would have flagged them; a sharper re-chosen-key test is safe on them (5%, worst session
17%), but neither separated a movement-correction client whose camera follows the same target as
its silent rotation. The keys follow the camera, which the server never sees. Input/MoveFix ships
experimental and off; such a client is caught through its rotations.

**The last envelope.** Simulation/Drift sums sub-threshold residuals that point the way the player
gains; tolerance-riding speed and glide bots (+0.0025 blocks per tick, under the 0.003 threshold)
are caught in 2-11 s.

**Data.** PLAICraft's public bucket is gone, the 2026 cheating dataset is an Unreal shooter, and
the ML anticheats publish no data. VPT's per-tick keys calibrated the key analysis.

**What the full runs said.** With every fight probed, legit opponents picked up rare Reach/A and
WallHit alerts (4 and 2 in 216 sessions per seed): a probe must not make another check wrong, so
Probe/Aim now only probes players another aim or combat check alerted on, and Reach, Hitbox and
WallHit take one shift of margin while it does. The new `aimlock` bot exposed a gap in Aim/Smooth
(a lock leaves nothing to correct 200 ms later, which Aim/Smooth required); a lock verdict closed
it.

**Numbers.** Bot harness with the shipped defaults: 132/132 cheat sessions caught on both seeds
(a first), 128 within 30 s; legit 0/216 on seed 1337 and 3/216 on seed 9001 (none probed: a world
desync, a push from the collide-speed cheater, one Aim/Smooth verdict the probe then refused to
confirm). Real clients: Baritone `#mine` and Meteor KillAura caught by the probes, 0 of 6 legit
clients alerted. The gate still fails on time (`aimassist`, `tickbase`).

## Round 5: 2026-11-28, "simulation, real PvP, recording" (v0.5.0)

**Goal.** Keep extending the simulation (the user pointed at simulation-based detections),
more ways to catch cheats, more tests, real PvP data, and a way to record real gameplay.

**Where the simulation had a hole.** Augur already re-simulated every land tick to 1e-9, but any
tick that started in water or lava was exempted and re-anchored. A cheat could swim at any speed,
fly up through water, ignore knockback while wading or "bob" on the surface. Prismarine's water is
the pre-1.13 model, so the bots could never have validated a fluid model; round 4's real clients
could. The vanilla 1.21.1 classes involved (`Entity`, `LivingEntity`, `PlayerEntity`,
`ClientPlayerEntity`, `FlowableFluid`) were decompiled from the jar Loom had already cached, and
the simulator gained a fluid tick that follows them step by step.

**Real clients as the oracle.** A pool arena (still water, a stream, a waterfall, waterlogged
slabs, kelp, a submerged ladder, lava), four real clients swimming at random (one with Depth
Strider, one with Dolphin's Grace), and the driver logging vanilla's own fluid state next to
Augur's per-tick prediction. The first run alerted within seconds. Each mismatch had a cause in
vanilla's code the first model had missed:
- a held jump in mid-air is how one swims up, so the search must try it;
- `LivingEntity.fall` re-checks water inside `Entity.move`, so the tick you step into water already
  gets the flow push;
- leaving the water in the swimming pose counts as crawling for a tick (the sneak slowdown);
- resting on the pool floor and floating still end at the same position with different ground
  states, and Depth Strider halves off the ground;
- pressing into a lava pool's corner triggers the 0.3 jump out, not pressing does not, and the
  difference only shows a tick later;
- the server sends the player its own shared flags when its swimming state changes, which
  overwrites the client's sprint and swimming bits for a tick without any packet back.

After those, all 554 water cells the clients touched got the same surface height and flow vector
in Augur as in the client, and 6 legit real clients (four swimmers, two duelists) played five
minutes without an alert. The bots got the same fluid code, as a fork of their physics library.

**Real PvP data.** A search for real Minecraft PvP data found ML anticheat projects that keep
their data private and one public set: FrozenOrb's HALData (2016, 1.8 PvP server, legit players and
named cheat clients, rotation deltas and click times). Its legit players click far less regularly
than round 4's survival recordings suggested. At tick resolution they look like the
log-normal "human" autoclicker, so the planned "too irregular" check was dropped: it would have
flagged real players. The sensitivity-grid check held up: no legit alert, and 61 of 75 cheat clips
caught on rotations alone.

**Recording.** No public dataset pairs real players' rotations with their targets' positions,
which is what Aim/Smooth, Aim/Reaction and TriggerBot need. Augur now has an opt-in, anonymised
recorder for server owners, and a replay test that re-runs recordings through the current checks.
The harness records its own real clients to check that a replay reproduces the live results.

**Meteor.** Meteor 0.5.8 needs STB for fonts, GUI icons and its HUD layout, which the headless
launcher stubs. Four small compatibility mixins in the driver (skip the font scan and the icon
atlas, vanilla text in its HUD) let it start. At default settings, Jesus in both its Solid and Bob modes (invisible before, since water ticks were exempt), Speed, Flight, NoFall, Step, KillAura, Velocity, Criticals and AutoClicker were caught; the wandering client never pressed into a plain wall long enough for Spider.

**Numbers.** Bot harness: 0/204 legit sessions flagged on seed 1337 and 1/204 on seed 9001 (an opponent bot whose world disagreed with the server's, the 0.3.0 class); 118/120 and 120/120 cheat sessions caught, all water cheats in 1-12 s. The gate still fails on time (`aimassist`, `tickbase`). Real clients: 0 of 18 legit clients alerted in the final runs; Meteor 10 of 11 modules. Real PvP: 0 of 53 legit HALData clips alert.

## Round 4: 2026-11-27, "more real data, real clients" (v0.4.0)

**Goal.** More real-player data from more kinds of play, real click data, more detections, and
tests against real clients instead of only bots.

**Data first.** Of the sources a search summary suggested, two existed and were usable: more of
OpenAI's VPT recordings (now with house building) and the Minecraft Mouse Dynamics dataset (40
players' raw mouse events). BEACON is gated, osu! replays need an account, the PvP replay archive
did not exist. The VPT replay grew to 14.7 h with no alerts. Placements and inventory clicks
showed huge margins. The click data did not: real hands click as regularly as a uniform
autoclicker. A fitted model of them, clicking without pause at PvP tempo, alerted on 145 of 160
streams under the old AutoClicker rule. What separates them is that their tempo shifts between
combos, so AutoClicker now wants 400 clicks of stationary tempo before it counts consistency.

**Real clients.** The bots are prismarine, not vanilla. HeadlessMC runs the real game without a
window, and a 300-line driver mod presses keys and moves the mouse like hardware. It can replay
the VPT players' inputs, fight like a hand, or wander an obstacle course. The first two-minute run
already produced violations real vanilla should never cause, and the driver's packet trace
explained each one:
- a duplicate rotation after teleports;
- the ground state and the velocity on relative axes after teleports;
- a held jump on ladders that only matters in the next tick;
- eight players stacked on one spot pushing each other (an accidental test: a console
  `tp name ~ ~ ~` is relative to the console);
- builders whose idle placement tick was judged a second later, against a world that already
  held the block.

**The overload.** Twelve clients and the server on one PC brought Timer/Balance alerts for 11 of 12
legit clients. The clients ticked at exactly 20.01/s; the server did not keep up. The netty thread
that reads a player's packets also stamped the pings it encoded, so a backlog moved both stamps
together and its drain looked like banked ticks. Pings are now timed from their creation on the
main thread. A profiler added on the way shows Augur's own cost: about 50 µs per movement packet
once warmed up.

**Wurst.** Built from its official 1.21.1 tag and run at default settings on localhost: 16 of 19
modules caught, most within 10 s. The miss that matters is AimAssist. It moves the mouse, closes
15% of the error per tick, and never snaps, so Aim/Smooth's regression sees a slightly early
human. Locked to strafe reversals it does differ: a hand cannot respond within two ticks, the
assist does. That became Aim/Reaction, shipped off by default because real fights gave only 5-10
clean reversals per player in 150 s. Meteor built too, but its font loading needs a real
renderer.

**Numbers.** Bot harness: 0/192 legit sessions flagged on both seeds (0.3.0 had one), 113/114
cheat sessions caught on each. The gate fails on time: the uniform clicker of the `aimassist` bot
is now caught in 35-51 s (AutoClicker's 400-click stationarity), and a `jesus` bot that barely
touched water was missed at 120 ms on both seeds. Real clients: 0 of 14 legit clients alerted in
the final runs, against 11 of 12 before the fixes.

## Round 3: 2026-11-27, "how do real clients bypass anticheats?" (v0.3.0)

**Goal.** Find out how real cheat clients get past prediction anticheats, make Augur catch those
techniques, and check the statistical checks against real players instead of only bots.

**Open-source clients were the gold mine.** LiquidBounce, Meteor, ThunderHack and FDPClient name
their bypass modes after the anticheat and version they target, and the comments often say
why. Augur's architecture is the common one for prediction anticheats, so every such mode was
tested against Augur. Twelve of
them beat or weakened Augur 0.2.0:

- **"Collide" speed** adds 0.08 b/t near other players. Augur tolerated 0.1 b/t in *any*
  direction near players, so this passed. The fix replaced the tolerance with vanilla's
  `Entity.push`, read from the server jar's bytecode: away from the other player, at most ~0.07
  per application, applied by both players' `aiStep`. A first version computed the push from the
  *new* position instead of the start-of-tick position, and the unit test caught it. A legit bot
  that fights body to body (`legit_crowd`) gets real vanilla pushes and stays clean. The first
  full run still flagged two legit opponents, and legit Simulation offsets had doubled. The cause
  was players *brushing past* each other: both of Augur's interpolation bounds were outside the
  0.6 overlap while the client's real view between them overlapped. Adding the segment's closest
  point as a candidate brought the offsets back to the 0.2.0 level.
- **NoSlow "re-use"** re-sends USE_ITEM every two ticks. Each one restarted Augur's item-use
  clock, so NoSlow never became certain. **NoSlow "slot switch"** spams slot changes during an
  *offhand* use. Augur ended the use on any slot change, but vanilla only ends main-hand uses.
  Both are fixed, and both are now also flagged directly: vanilla can't start a use while one
  runs, and never sends three slot changes per tick.
- **NoFall "status"** turns the landing packet into a status-only packet. Augur exempted every
  packet without a position. Vanilla only omits the position below 2e-4 of movement, so that's
  now a constraint the engine checks.
- **"Dig" tricks**: STOP_DESTROY_BLOCK at the feet after cancelling knockback; START+ABORT+STOP
  on cobwebs; a lone STOP to instantly re-break a re-placed block (the vanilla server never
  clears `destroyPos`); ABORTs for unrelated blocks. One over-approximated model of the client's
  dig state catches all of them deterministically. It also stops Augur from believing the client
  broke a web it never could have.
- **Elytra fly spam** sends START_FALL_FLYING every tick without an elytra. Augur granted glide
  physics for it. Now that needs a possible elytra, and the packet itself is checked: a jump-key
  edge, airborne, with an elytra.
- **TickBase** banks ticks at 0.9× and spends them in a burst. The long-run rate is exactly 1.0×,
  invisible to Timer/Clock by design. The new Timer/Balance compares ticks with answer
  *arrival* times. Its first version flagged 7 legit bots: single delayed answers looked like
  deficits. A running median over 5 answers fixed that. Then a unit test of a real vanilla
  300 ms freeze failed, which disproved the assumption that stalls cancel through the RTT. Vanilla
  answers the queued pings first and only then runs its catch-up ticks, so the balance jumps right
  after the batch. The harness bots never showed it, because Node runs its timers before reading
  sockets (the opposite order). A stall leaves a fingerprint, a batch of answers with no ticks
  between them. A first fix gave each batched answer a tick of allowance for the next second,
  and the full run promptly missed TickBase: its skipped ticks plus network bunching earned the
  bot its own allowance. The final rule credits catch-up only in the interval *right after* a
  batch, which is exactly where vanilla puts it.
- **Close-swap InventoryMove** closes the inventory right after every click, so "click…close"
  windows are empty. Inventory/Instant flags a screen open for under one tick while the keys
  stay held.

**Real players.** OpenAI's VPT dataset has real players' per-tick client rotations and raw mouse
counts: 8.2 hours were replayed through the rotation checks with every tick judged as combat.
- **Sensitivity grid**: recovered the true setting 97.7% of the time.
- **Alerts**: zero.
- **Behaviour bots don't have**: 11% of fast turns have exactly zero pitch change; boats turn
  their rider at a perfectly constant rate. Neither is covered by the bot models.
- **A bug the bots missed**: BadPackets/DuplicateRotation fired on the first rotation of every
  session. ([human-data.md](research/human-data.md))

**Last calibration pass.** The first full run with every fix in caught all 114 cheat sessions
within 30 s, but two legit sessions alerted, both on tails of 0.2.0 checks.
- **Aim/Smooth in water.** A legit bot in water showed a large same-tick "response" with a
  *negative* response at 200 ms. Real tracking always responds at 200 ms, so that is now required. The next run turned up a
  legit falling bot whose lag-0 response was cancelled one tick later. An assist re-aims every
  tick, so its response persists, and that is required too.
- **Crystal aura.** One session placed only two crystals. Both were proven ID predictions, but
  VL decayed just short of the 2.0 alert. Two proofs now alert (1.75).
- **Backtrack.** Four attacks arrived in the same millisecond after the bot process stalled, all
  aimed at one frozen view. Catch-up bursts now count once.

**Numbers.**
- **Cheat sessions**: 114/114 caught within 30 s on both seeds.
- **Legit sessions**: 0/192 flagged on seed 9001 and 1/192 on seed 1337. That one is a bot moving
  through a block face its world copy apparently lacked.
- **Slow cases**: the strong aim assist went from up to 41 s to 17–23 s.
- **Effort**: six full runs on seed 1337 to get there.

**What didn't work.** LiquidBounce's "human" clicker (independent log-normal intervals) does
differ from the bots' human clicker, but there's no real PvP click data to set a safe line, so
AutoClicker was left alone and the profile is documented as undetected. The Aim/Smooth "early
response" verdict flagged a legit falling bot at the first cutoff (0.65). It now also needs a
real same-tick component.

## Round 2: 2026-11-27, transaction-ordered invariants (v0.2.0)

**Goal.** Cover a long cheat list without thresholds wherever possible.

Facts the client provably could or could not know, from where its ping answers sit in the
packet stream:
- **Attacking an entity before seeing its spawn** catches crystal ID prediction.
- **Holding pings while answering keepalives** catches ping spoof and transaction disablers.
- **Clicking a container before it could have opened.**

Same-tick packet order became its own check family (SprintReset/Order, AutoBlock, Place/Multi).
It only flags when the prediction engine proves the segment is one tick. The engine learned
cobwebs, berry bushes, honey, the exact water boundary (Jesus), forced crouching and elytra with
rockets.

**The embarrassing bug.** RCON `fill`/`setblock` on unloaded chunks fails silently. The harness
built its arenas before the bots arrived, so only the first arena ever had obstacles, and round
1's "obstacle" results were mostly on flat ground. Arenas are now built after the chunks load,
and failures are logged.

**Numbers.** 81/81 cheat sessions caught on both seeds, 0/147 legit flagged. Two seed-9001
detections took longer than 30 s (strong aim assist 40.6 s, fastplace 37.5 s), and round 3
fixed both.

## Round 1: 2026-11-26, the engine (v0.1.0)

**Goal.** An original prediction anticheat, not a copy of an existing one.

- **The engine.** Vigil became Augur. The core is a movement engine that reproduces vanilla 1.21.1
  to 1e-9: the 65,536-entry sine table, float friction, `collideX` epsilons, the 1.21 step-up
  algorithm (Paper's server still uses the old one).
- **Hypotheses.** It searches every input a player could have pressed, under every server-state
  version the client could have seen, with transaction-tagged uncertainty.
- **First checks.** 47 checks on top.
- **The harness.** Mineflayer bots driven in vanilla tick order, with exact float rotations from
  the mouse pipeline and a FIFO latency proxy. Prismarine physics differ from vanilla (Math.sin,
  collision order), so the engine's tolerance is bot-calibrated at 0.003.

**Numbers.** 45/45 cheat sessions, 0/63 legit flagged. One 47 s detection (strong aim assist).
