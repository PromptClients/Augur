# Crystal PvP automation (round 8)

Round 8 (v0.8.0) looked at what crystal-PvP players actually cheat with (AutoTotem, crystal auras,
anchor and swap macros) and at another anticheat that went source-available in 2026. It added a totem probe,
geometry checks that use the fact that an end crystal never moves, and an exact-cursor check for
placements, and tested all of it against harness bots, real vanilla clients playing crystal PvP,
and eleven configurations of eight real modules of three open-source clients (Meteor, ThunderHack,
ClickCrystals).

**Sources** (read with the `forum-research` and `unknowncheat` research servers and Brave search,
2026-11-28): that anticheat's repository and documentation, Meteor Client and ThunderHack source
(AutoTotem, CrystalAura / AutoCrystal, Offhand), LiquidBounce issues and PRs about its Offhand
module, ClickCrystals 1.2.9's source, another anticheat's public issues about crystal PvP, and product pages of
commercial "ghost" clients. Forum and product claims are unverified. Meteor, ThunderHack and
LiquidBounce are GPL-3.0, ClickCrystals is MIT, the source-available anticheat is PolyForm
Perimeter: only ideas were taken, no code.

## A source-available anticheat: its ideas, and the licence

[This anticheat](https://github.com/intave/intave) is an enterprise anticheat in development since 2016
that was made source-available in 2026. Its licence is the
[PolyForm Perimeter License 1.0.0](https://polyformproject.org/licenses/perimeter/1.0.0/): use and
modification are allowed for any purpose *except providing a product that competes with it*, and
the README forbids mixing it "into their own product or project". Augur is a competing anticheat,
so none of its code may be used in it, in any form. Its source was read for concepts only (ideas
are not covered by copyright); nothing below is a port of its code.

Its [check documentation](https://docs.intave.ac/mechanics/checks-01-overview.html) lists eleven
checks (Physics, Timer, AttackRaytrace, InteractionRaytrace, PlacementAnalysis, InventoryClickAnalysis,
ClickPatterns, ClickSpeedLimiter, Heuristics, ProtocolScanner, BreakSpeedLimiter) and keeps the
combat heuristics secret. The source shows these ideas, and what Augur did with each:

| idea | what it does | Augur |
|---|---|---|
| AutoTotem challenge (`inventoryclickanalysis/AutoTotem`) | After a totem goes from cursor to offhand within 100 ms, the server moves the offhand totem back into the inventory and watches whether the client re-equips it within 100 ms; undone after 8 ticks if not. | **Probe/Totem** keeps the idea of an active challenge and changes the stimulus: only the *client* is told its offhand is empty (nothing moves on the server, so no player can lose a totem to the probe), a coin decides stimulus or placebo, and the verdict has a proven false-positive bound instead of a VL. |
| Click delay against slot distance (`RegrDelayAnalyzer`) | Inventory clicks of a human take longer the farther the cursor travels (Fitts' law); stealers and sorters with random delays are "indifferent to distance". | Not adopted yet: needs human slot-to-slot timing data (VPT has GUI sessions with cursor positions; a candidate for later). |
| Micro-lag aligned with combat (`timer/MicroBlink`) | A contingency test of movement-packet gaps against "approaching an entity at 2.7-3.8 blocks": fake-lag modules lag exactly when they enter reach. | Not adopted yet (see limitations): crystal explosions stall real clients' frames during fights, so the null needs real network data. |
| Release face (`protocolscanner/InvalidRelease`) | RELEASE_USE_ITEM must carry face DOWN (a NoSlow mode marked its releases). | **BadPackets/Action**, generalised: release, drop and swap-hands carry position 0,0,0, face DOWN and sequence 0 in vanilla. |
| Skin-layer toggles while moving (`SkinBlinker`) | Client settings packets sent while walking are cancelled. | Not adopted (cosmetic). |
| Inventory open via CLIENT_COMMAND, rotations in inventory, click while walking | Old-version inventory tracking. | Augur already had Inventory/Rotate, /Move, /Instant (round 2-3). |
| Civ-break, sprint toggles per tick, swing order, tool switch | Packet heuristics. | Already covered by Dig/Sequence, SprintReset/Order, NoSwing/Attack; AutoTool is not a target. |

## How the modules work

**AutoTotem.** [Meteor's AutoTotem](https://github.com/MeteorDevelopment/meteor-client/blob/master/src/main/java/meteordevelopment/meteorclient/systems/modules/combat/AutoTotem.java)
runs at the start of every client tick: if the offhand does not hold a totem (Strict, or Smart below
a health threshold that includes predicted explosion damage), it moves one there with window clicks
on the player's own inventory, without opening a screen. Its `delay` setting only counts after a pop
packet, so an offhand that empties for any other reason is refilled on the next tick whatever the
delay. ThunderHack's AutoTotem (default mode) swaps the totem into the held hotbar slot with
a window click and then sends the swap-hands action; other modes click and close at once.
LiquidBounce's Offhand has "requires no movement / no rotation" options (issue
[#8219](https://github.com/CCBlueX/LiquidBounce/issues/8219), 2026-04-17, asks for a "silent
inventory open" on top), and [PR #9620](https://github.com/CCBlueX/LiquidBounce/pull/9620)
(2026-11-15) shortens its totem delay with the danger. Ghost clients sell "humanized" auto totems
and AutoDoubleHand (hold a hotbar totem the moment the offhand one is used).

**Crystal auras.** [Meteor's CrystalAura](https://github.com/MeteorDevelopment/meteor-client/blob/master/src/main/java/meteordevelopment/meteorclient/systems/modules/combat/CrystalAura.java)
defaults: rotate on, place and break range 4.5 (also through walls), break delay 0, "fast break"
(attack a crystal from the entity-added event, i.e. while the client processes the spawn packet).
It rotates to the exact point it targets: the face centre of the obsidian it places on, and the
crystal's feet when it breaks; the placement's hit vector is that face centre. ThunderHack's
AutoCrystal defaults to range 5 with rotation mode CC, and has rotation modes named after three anticheats and a
"strict" interact mode.

**Macros.** [ClickCrystals](https://github.com/clickcrystals-development/ClickCrystals) (MIT,
"crystal PvP assistance") does not aim: its modules rewrite the player's own clicks. ClickCrystal and
CrystalSwitch cancel the dig packet of a left click on obsidian and send a crystal placement instead
(after switching to crystals); AnchorSwitch switches to glowstone after an anchor is placed and back
after it is charged; GuiCursor moves the mouse onto a totem when the inventory opens; AutoReplenish
refills the hotbar; ClientCrystals removes a punched crystal client-side at once. Its own README
lists the servers that ban it.

**Ghost clients** (commercial, closed source, product pages only, not run): Prestige, Apexx ("Undetected
bypasses for Mace, Crystal, Anchor, Cart, and Sword combat" on three named anticheats), Xiu, 22qq,
Achilles (AutoCrystal, AutoAnchor, AutoHitCrystal, AutoDoubleHand, OffhandTotem, ...), Scrim, Virgin.
Open-source ones and Meteor add-ons for crystal PvP: Crystalline, Lithium-Client, marlowwwclient,
OnyxV2 (1.19.2), WraithMC GhostClient.

**Another anticheat's public tracker** has crystal-PvP false positives in its simulation (explosions, "hit crystal",
[#2565](https://github.com/GrimAnticheat/Grim/issues/2565), [#2344](https://github.com/GrimAnticheat/Grim/issues/2344))
and feature requests for crystal aura and auto totem detection
([#2604](https://github.com/GrimAnticheat/Grim/issues/2604), [#799](https://github.com/GrimAnticheat/Grim/issues/799)),
and an old report that it does not detect Meteor's crystal aura ([#515](https://github.com/GrimAnticheat/Grim/issues/515), 2022).

## What Augur 0.8.0 adds

**Crystals never move.** A player target moves and is interpolated, so the server only knows a
range of boxes the client could have rendered. An end crystal is spawned with its position as
doubles and never moves, so the server knows its box and its centre line *exactly*. That makes two
things possible that are impossible for players:

- **Hitbox/Aim on crystals**: an attack whose every possible view ray misses the crystal's box
  (a crystal aura with rotations off, or one that rotates in a later packet) is impossible.
- **AutoCrystal/Exact**: crystal auras compute their rotation from the eye straight to a fixed
  point (Meteor: yaw to the crystal, pitch to its feet), so the view ray passes through that point
  to float precision. A hand puts the crosshair somewhere on a 2 x 2 x 2 box. The check tries the
  base, centre and top points, three eye positions (before the tick's move, after it, and the
  packet that closes the tick), two eye heights and the rotations on both sides of the attack, and
  counts an attack as exact within 0.02 degrees: about 4e-5 per attack for a hand, so three exact
  attacks among the last 20 are ~7e-11. Auras that round to the mouse grid ("GCD fix") miss by up
  to half a grid step and are not counted.

**Face-centre cursors (Place/Exact).** The cursor in USE_ITEM_ON is where the client's ray hit the
face, as floats. Modules that place without a crosshair build their click from the block
(`pos + 0.5 + normal * 0.5`), exactly the face centre. The null was measured on real players: for
each of 12,271 VPT placements, the view ray of the placement tick and the two ticks before it from
both eye heights, against every grid plane it crosses within 5 blocks (528,761 candidate face
hits): none within 1e-4 of a face centre, the closest at 4.8e-4 (uniform would expect 4e-8 per
crossing at 1e-4; humans aim near centres a little more than uniform at the 1e-3 scale, and never
at 1e-4). The harness's surround and scaffold bots, which build their clicks the same way, are now
caught by it first.

**Probe/Totem.** The source-available anticheat's AutoTotem check takes the offhand totem away *on the server* and watches
for an instant re-equip. Augur keeps the idea of an experiment and changes three things:

1. *The stimulus is client-only.* A slot update for inventory slot 40 (container -2, so the menu's
   state id is untouched) shows the client an empty offhand; the server's inventory never changes,
   so no player can die because of a probe.
2. *A coin and a placebo.* Each round is a stimulus with probability 0.25 and a placebo otherwise;
   both arms send the same probe ping and measure the same response (a totem moved into the
   offhand by a click or a hand swap before the third movement packet after that ping's answer).
   For a human, the response does not depend on the coin, so given a response the round was a
   stimulus with probability exactly 0.25, whatever the player's habits. A likelihood-ratio
   martingale over responding rounds (the alternative's rate estimated from earlier rounds only)
   has expectation one under that null; Ville's inequality bounds the probability it ever reaches
   10^6 by 10^-6.
3. *No side effects.* While a stimulus shows, window-0 clicks and hand swaps are cancelled (the
   server's offhand still has its totem, so a refill click would only put the other totem on the
   cursor), and the real inventory is re-sent from the main thread right after the window. Rounds
   are dropped, without an observation, when something outside the experiment happens: a real
   totem pop, a teleport, a container opening, a respawn. None of these depends on the coin.

The probe catches the property that makes an AutoTotem useful (it refills an empty offhand on its
next tick) independently of how it moves the item: Meteor's clicks without a screen, ThunderHack's
slot-swap-then-hand-swap, or a "legit" mode that pauses movement first. Meteor's `delay` setting
only counts after a pop packet, so an offhand that empties without a pop is refilled at once.

**AutoTotem/Reaction, AutoDoubleHand.** A switch of the held hotbar slot to a slot holding a totem,
timed from the pop's transaction like the offhand refill, with one tick less allowed (a single key
press). Totem positions are sampled on the main thread every tick.

**BadPackets/Action.** Release, drop and swap-hands with block fields, from that anticheat's
release-face idea, generalised to every item action vanilla builds with `BlockPos.ZERO`,
`Direction.DOWN` and sequence 0.

## Results

**Bots** (60 s per phase, three latencies, two batches): 153/153 cheat sessions caught on both
seeds. The new profiles: `crystalaura_exact` 3.7-5.7 s (Place/Exact, AutoCrystal/Exact),
`crystalaura_norot` 2.9-7.0 s (Place/Rotation, then Hitbox/Aim on crystals), `autototem_delay`
3.5-3.7 s (Inventory/*: it clicks without a screen while moving), `autodoublehand` 18-23 s
(AutoTotem/Reaction on its fourth pop); `surround` and `scaffold` are now caught first by
Place/Exact (1.4-4.2 s). Totem probe sessions (300 s, every eligible player probed): the
`autototem_still` bot, which refills like a person opening the inventory and is invisible to
every other check, answered 52 of 57 stimuli and was caught by Probe/Totem at 140-150 s;
`autototem_delay` answered 49 of 53 (Probe/Totem at 171-236 s). The legit bot that swaps totems
into its offhand at random every ~2 s responded in 30 rounds, 4 of them stimuli (a quarter is
what any hand gives), and its wealth never rose above 1.

**Real clients** (details in [real-clients.md](real-clients.md#round-8-crystal-pvp)): ThunderHack
AutoCrystal 3.2 s in its bypass rotation mode and at its first crystal in the default one; ThunderHack
AutoTotem 17.8 s; Meteor Surround 0.7 s; Meteor AutoTotem 24-43 s by its clicks without a screen,
with Probe/Totem confirming at 208-304 s (with a 5-tick delay AutoTotem/Reaction never fires, the
probe does); Meteor CrystalAura within 0.3 s of the first crystal it fired; ClickCrystals'
macros 22-56 s by Dig/Sequence (they cancel the client's own dig packet). Not caught in the final
run: Meteor AnchorAura (it placed few anchors; an earlier run: Place/Exact at 1.1 s). 0 of 19
legit vanilla clients alerted, every one of them playing or fighting crystal PvP for 4-5 minutes
through dozens of probe rounds.

**What the real clients changed.** Three false-positive classes no bot could show, all fixed with
regression tests: reaction times of a player standing still (no movement packets, so a slow refill
looked instant: fast now also needs few answered pings), Reach during explosion knockback (rays
now from the eye segment vanilla picks from), and phantom blocks from crystal placements (only
block items predict a block).

## Looking for crystal PvP recordings

Real crystal PvP recordings would calibrate AutoCrystal/Timing (how soon real players break a
crystal and how often they swing at air) and AutoTotem/Reaction (how soon they refill), and
ReplayMod's format records exactly the moments needed: the crystal's spawn as the client received
it and the recording player's own swings and equipment changes. None was found this round:

| where | what was there |
|---|---|
| Internet Archive search for `mcpr`, "replay mod", "crystal pvp" (136 items) | Besides the Replay Center archives used in round 7: two 2025 items of ReplayMod recordings (`2025-08-15-16-42-26_202510`, 52 files, 1.21.7-1.21.8, and one 1.21.10 world). Their metadata (read over HTTP range requests, nothing else downloaded) shows private Aternos survival sessions with one or two players, no PvP. A 2021 Mineteria hub archive (idle in a lobby) and a 2017 Total Freedom set (1.12, freedom server). |
| Replay Center metadata (15,274 replays) | 70 matches for crystal / totem / anarchy / 2b2t terms, mostly 1.8 minigames; 1,420 multiplayer replays from 1.11 on (14.2 GB), mostly Hypixel. Scanning them for crystal fights was not worth the download. |
| YouTube (six searches such as "crystal pvp replay file", "mcpr download", "cpvp replay mod", about 60 videos, read from the public pages) | No video links an `.mcpr` file. The file-host links in descriptions were resource packs and mods, which were not opened. |
| Reddit (two MCP servers) | Both refused (403 / 404) during this round. |
| Brave web search | ReplayMod documentation and `.mcpr` readers, no shared crystal PvP recordings. |

Crystal PvP communities share replays in Discord servers, which are out of reach. The real-client
harness stands in: two vanilla clients play crystal PvP through the real key and mouse path
(`--scenario crystal`, driver mode `crystal`), and every third-party test has such a client as its
opponent. Their timing is modelled, not human, so AutoCrystal/Timing and AutoTotem/Reaction stay
calibrated by reasoning and bots only (see [limitations](../limitations.md)).
