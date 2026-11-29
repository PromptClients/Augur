# Mace PvP automation (round 9)

Round 9 (v0.9.0) looked at how mace PvP is automated: attribute swapping, auto stun slam, breach
swap, pearl catch, wind-charge macros, elytra/chestplate swappers, smash assists and fall-height
spoofing ("MaceKill"). It added a check built on the exact order of a vanilla client tick
(**ActionOrder/Tick**), a mitigation layer that refuses single impossible packets (**Guard**),
recalibrated AttributeSwap/RoundTrip with the first public data of real players' hotbar-key timing,
and tested everything against harness bots, real vanilla clients playing mace PvP, and real Wurst
and Meteor modules.

**Sources** (read with the `forum-research` server, the GitHub API and Brave and web search,
2026-11-29): Meteor, Wurst and LiquidBounce source, issues and PRs about mace modules; the source
of eleven open-source mace mods; GrimAC, Intave, Spartan and Matrix issues about maces, wind
charges and attribute swaps; and the vanilla 1.21.1 client and server, decompiled from Loom's
mapped jar with Vineflower (`MinecraftClient.handleInputEvents`, `ClientPlayerInteractionManager`,
`MaceItem`, `Explosion`). Forum and README claims are unverified unless a harness run below says
otherwise. Meteor, Wurst and LiquidBounce are GPL-3.0; most mace mods are MIT; nothing was copied.

## How mace PvP works, and what gets automated

The vanilla mechanics (1.21.1, `MaceItem`): a mace hit is a *smash* when the attacker's server-side
fall distance exceeds 1.5 blocks and it is not gliding. The server tracks that fall distance from
the movement packets, adds damage per block fallen (Density adds more, Breach ignores armour), and
after a smash sets the attacker's vertical velocity to 0.01 and sends it a velocity packet; nearby
players are knocked back. Wind Burst launches the attacker with a wind explosion. Players gain height
with wind charges thrown at their feet, ender pearls, elytras and fireworks.

**Attribute swapping** is a legitimate technique in 1.21: the server recomputes the held item's
attribute modifiers only once per tick, so a hotbar key pressed in the same tick as the click mixes
one item's attack damage with another's enchantments (sword damage plus a Breach or Density mace,
spear reach plus mace damage in 1.21.11, the "triple swap" of
[Grim #3040](https://github.com/GrimAnticheat/Grim/issues/3040), 2026-11-23). Paper has an
`update-equipment-on-player-actions` option that removes it
([Grim #2601](https://github.com/GrimAnticheat/Grim/issues/2601), 2026-04-15). The legit packet
order is `SLOT, (SLOT,) ATTACK, SWING` inside one tick. Anticheats got false-positive reports from
it: Grim #2601 (Reach on a sword-spear-mace swap), [Intave #210](https://github.com/intave/intave/issues/210)
(spear attribute swap), [Matrix #2561](https://github.com/re-ovo/Matrix-Issues/issues/2561) (wind
charges), [Spartan #44](https://github.com/Vagdedes/Spartan-AntiCheat-Rewritten/issues/44) (Wind Burst).

**The automation.** The mace ecosystem moved to small Fabric mods (2025-2026), almost all for
1.21.11 and 26.x, most MIT:

| mod / client | what it automates | packet pattern (from source) |
|---|---|---|
| [BetterMaceSwap](https://github.com/thatzritesh911/BetterMaceSwap) 5.0.0 (MIT, 73,000+ CurseForge downloads) | attribute swap, smart Density/Breach pick, auto stun slam (normal/safe/unsafe), pearl catch (also "experimental": simulates the pearl's flight), right-click wind charge, auto jump wind charge, air pots, aim assist, a falling-only trigger bot, auto chestplate (elytra off 4-5 blocks from the target), gear-up kits | Its own hit (an `attackEntity` mixin) swaps to the axe and hits first; the mace swap and hit, wind charges and every slot return run from `END_CLIENT_TICK`, i.e. *after* the tick's movement packet. Pearl catch also sends its own look packets (pitch -90). |
| [duelkit](https://github.com/PointOfPressure/duelkit) (MIT), [combat-control](https://github.com/elyaginnings-cell/combat-control) (MIT), [auto-shield-stunslam](https://github.com/D3f4ul1/auto-shield-stunslam-shield-breaker) (MIT), [stun-slam-personal](https://github.com/tha1shyt/stun-slam-personal) (MIT, 1.21.4), [MaceUtils](https://github.com/CCPCT/MaceUtils) (1.21.4) | same-tick attribute swaps, stun slams, shield breaking, lunge swaps | stun-slam-personal advertises an "Instant (0-tick burst)" mode and a "1-tick delay for anti-cheat safety (GrimAC/Vulcan)" mode. |
| [auto-stun-slam](https://github.com/lizereride90/auto-stun-slam) (1.21.1, no licence) | axe hit on a blocking target, then the mace | The only 1.21.1 mace mod found; unlicensed, so studied but not run. |
| [Meteor AttributeSwap](https://github.com/MeteorDevelopment/meteor-client/blob/master/src/main/java/meteordevelopment/meteorclient/systems/modules/combat/AttributeSwap.java) (1.21.11+, GPL) | simple or smart swap (shield break with an axe, Density when falling, Breach, spears) | `InvUtils.swap` sends the slot from the attack event, the swap back from `TickEvent.Post` (after the movement packet). Issues ask for stun slam ([#6535](https://github.com/MeteorDevelopment/meteor-client/issues/6535)). |
| Wurst `MaceDMG` (7.43+, in our 7.51.2 for 1.21.1) | fake fall height | four unchanged position packets (each raises vanilla's move allowance), `+sqrt(500)` up, back down, then the hit: a 22.4-block "fall". |
| LiquidBounce `MaceKill` ([PR #3751](https://github.com/CCBlueX/LiquidBounce/pull/3751), 2024-08-22) | fake fall height | `ceil(h/10)` status packets, then `+h` and back. LiquidBounce [#9113](https://github.com/CCBlueX/LiquidBounce/issues/9113) asks for a bypass of the "MaceGuard" anti-macekill plugin. |
| Meteor `Criticals`, smash-attack option (on by default, in 0.5.8) | every mace hit a smash | `+1.501` up and back before the hit. |
| LiquidBounce requests | AutoPearlCatch ([#8717](https://github.com/CCBlueX/LiquidBounce/issues/8717)), auto stun slam ([#7867](https://github.com/CCBlueX/LiquidBounce/issues/7867)), auto dodge mace ([#9199](https://github.com/CCBlueX/LiquidBounce/issues/9199)), Offhand totem against mace dives ([PR #9619](https://github.com/CCBlueX/LiquidBounce/pull/9619)) | |
| Ghost clients ([Mace Client](https://maceclient.com/modules), [Marlow Client](https://github.com/nxghtCry0/marlowwwclient), flick, OwnTheSkies) | breach swap, auto mace, smash assist, wind-charge macro, elytra glide, key pearl | product pages; not run. |

## What a vanilla tick allows

Every detection below comes from one fact of the 1.21.1 client (`MinecraftClient.tick`, decompiled):
inside one tick, `interactionManager.tick()` syncs the held slot; `handleInputEvents` applies the
hotbar keys (no packet), sends the offhand swap and drops, then *either* releases the item in use
*or* runs every attack click, then every use click, then pick-block (which may change the selected
slot), then the held use key (only if no use click ran: `doItemUse` sets a 4-tick cooldown), then
block breaking; sprint, sneak and the movement packet follow. The slot is only sent by
`syncSelectedSlot`, which `attackEntity`, `interactItem`, `interactBlock`, `interactEntity*`,
`updateBlockBreakingProgress` and `stopUsingItem` call right before their packet (not
`attackBlock`). The crosshair target is picked once per tick.

So the hand's speed does not matter: hotbar keys are applied before any attack of the same tick,
and no human can make a client send `ATTACK, SLOT, ATTACK` inside one tick. **ActionOrder/Tick**
flags these orders, in segments the engine proves hold a single tick (`SameTickCheck`; since 0.9.0
vertical motion counts as moving too, so a player dropping straight onto a target is judged):

| order | what sends it |
|---|---|
| attack-slot-attack | instant stun slam (axe hit, swap, mace hit), instant double-weapon combos |
| attack-then-slot | silent breach swap (mace in, hit, sword back in the same tick) |
| use-slot-use | instant pearl catch (pearl, swap, wind charge) |
| use-then-slot | silent wind-charge and elytra macros (swap, use, swap back) |
| use-then-attack, entity-and-block | crystal auras that break and place in one tick, aura plus scaffold or surround |
| abort-then-attack, action-then-swap, action-then-drop | modules acting after the input phase (offhand and drop come first) |
| release-and-use, attack-then-release | NoSlow re-use modes, AutoBlock that hits and then lowers the shield |

Modules that act from `END_CLIENT_TICK` (BetterMaceSwap, Meteor's swap back) send after the movement
packet, which PacketOrder/Post already flagged while the player moves; ActionOrder sees them too
when the post-tick packets and the next tick's merge.

## Real players' hotkey timing (new data)

`markov-ai/gaming-500-hours` on Hugging Face ([dataset](https://huggingface.co/datasets/markov-ai/gaming-500-hours),
CC BY-NC 4.0, 2026-11-08) is a 495-hour collection of desktop gameplay with the raw OS input
events (key and mouse button down/up, scroll, cursor) at about 17 ms resolution. Its 75 Minecraft
sessions (41.3 h) include about twenty PvP sessions on Lunar Client 1.21.11 practice servers
(GamerTee, OPHCRACK, OPPractice, FlowPvP, Hypixel; one session is labelled as cheat-client use).
`test-harness/human-data/markov_timing.py` measures, in the 34 sessions whose description mentions PvP, combat, duels or practice:

| interval | n | result |
|---|---:|---|
| hotbar key -> next left click | 329 | 19% under 50 ms (the key lands in the click's tick: legit attribute swapping is common) |
| left click -> hotbar key | 227 | 13% under 50 ms |
| hotbar A, click, hotbar B: the whole round trip | 100 | **none under 50 ms**, minimum 63 ms, 6% under 100 ms |
| left, hotbar, left (hit, swap, hit) | 87 | minimum 134 ms, 5th percentile 199 ms |
| scroll -> left click | 43 | minimum 332 ms |
| fastest one-second window | | 9 clicks |

Two consequences. A swap back within the attack's tick is out of reach for a hand (and impossible
anyway, see above). But AttributeSwap/RoundTrip (0.3.0) flagged a swap-in on the attack tick with
the swap back *within one tick* at every occurrence (alert at 3): a Monte Carlo over the tick phase
of the 74 recorded swap-hit-swap sequences gives **2.3% of human swap-hit-swaps flagged**, enough
for a fast attribute swapper to reach the alert line in a long mace fight. Since 0.9.0 RoundTrip is
a rate test: 7 of the last 10 swap-ins on an action's tick must have gone straight back (a human's
13% gives about 5e-5; an automatic swap back is 100%). HotbarMacro/Interact uses the same rule.

Other data found: [ranked-minecraft-pvp-review-sample](https://huggingface.co/datasets/minecraftrankeddataset/ranked-minecraft-pvp-review-sample)
(CC BY 4.0, 2026-10-20) holds 6,000 ranked FlowPvP UHC matches with per-match hits, combos, crits
and damage (the full 2.6 million matches in eight kits will be gated); match statistics, no
packets. [GamingDatasets/minecraft-10hr-mcap-actions](https://huggingface.co/datasets/GamingDatasets/minecraft-10hr-mcap-actions)
(2026-11-24, evaluation licence) has 10 hours with frame-aligned inputs and the client's
observed state in MCAP (camera, ticks, actions, chunks); its channels list no entities or targets,
so it was not downloaded (65 GiB). Web and YouTube searches for downloadable mace PvP replays
(`.mcpr`) found only practice maps, practice-bot mods and replay tools.

## Mitigation: Guard

Checks only score evidence. Since 0.9.0 a **Guard** layer refuses single packets that no vanilla
client could have sent, before the server processes them, the way the vanilla server refuses a break
below 70% progress. Each guard is a switch in `config.yml` (`guard:`), and every refusal is a
`"event":"guard"` line in the alert file. Intave's public check list has "limiter" checks
(BreakSpeedLimiter, ClickSpeedLimiter); these are Augur's own versions:

| guard | refuses |
|---|---|
| move | an attack in the tick of a movement the engine could not explain by at least 1 block, or the tick after it: Wurst MaceDMG, LiquidBounce MaceKill and Meteor's mace Criticals send a fake fall of more than 1.5 blocks right before the hit, so the smash never lands. A first threshold of 0.02 refused five legit bots' hits after single weak engine flags (0.04-0.40 blocks) in the full runs; real clients peaked at 0.51 |
| reach | an attack (or, for entity interactions, a right-click) whose closest point on every hitbox the client could have rendered is beyond the player's reach + 0.3 from every eye position it could have used |
| entity | attacks and interactions on entities the client cannot know (ID-predict crystal auras) |
| break | a block finished at least 10% faster than its break speed allows (FastBreak's exact swing count); the dig's sequence is acknowledged to the client, so its predicted break is undone and the block reappears |
| clicks | attacks beyond 30 per second in any one-second window |

## Results

**Harness bots** (three latencies, two batches, both seeds; [../results.md](../results.md)):
174/174 cheat sessions caught on both seeds (the seven mace cheats in 0.4-16.7 s), `legit_mace` and
its opponents clean in every phase, 0 legit sessions with a refused packet in the confirmation run
with the final guard threshold (the full runs had five, all from the first, too-low `move-offset`).

**Real vanilla clients** ([real-clients.md](real-clients.md#round-9-mace-pvp-the-tick-order-and-the-guards)):
22 legit clients in the final runs (duels, crystal PvP, mace PvP with about 20 wind-charge jumps
each, wanderers, a crowd, replays, and the legit opponents of every module below): **0 alerted, 0
ActionOrder violations, 0 refused packets**.

**Real modules**: Wurst MaceDMG caught 14-16 s after it was switched on (its first mace hit after a
drop) and 108-125 of its hits refused; Meteor's Criticals smash option caught in 2.7-18.5 s, 115-193
hits refused. ThunderHack's AutoCrystal, which breaks a crystal and places the next one in the same
tick, was the first real client ActionOrder/Tick caught (1.3 s after its first crystal, next to the
placement and hitbox checks), with 41 out-of-reach hits refused.

## Pitfalls found

- **Mineflayer cleared wind-charge explosion blocks.** Explosion packets list the blocks in range for
  every destruction type; vanilla removes them only for the destroying types (`AbstractBlock.onExploded`
  skips `TRIGGER_BLOCK`, which wind charges and Wind Burst use, and `KEEP`), Mineflayer for all of them.
  Bots then fell through ground that still existed on the server, and Simulation correctly flagged the
  legit opponents of wind-charge bots. The bots now keep the blocks.
- **Punching a wind charge read as reach.** The vanilla client moves projectiles itself from their
  velocity, so a wind charge a real client deflected was 3.26 blocks from Augur's interpolated view of
  it. Projectiles are no longer judged by the attack geometry checks or the reach guard, and are not
  a combat target for the aim checks.
- **Only one 1.21.1 mace mod exists**, and it has no licence: the mace ecosystem moved to 1.21.11 and
  26.x, while Augur and its harness are 1.21.1. Their techniques are reproduced as harness bots.
