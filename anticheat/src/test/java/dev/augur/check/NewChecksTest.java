package dev.augur.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.alert.AlertSink;
import dev.augur.check.impl.world.FastBreak;
import dev.augur.config.AugurConfig;
import dev.augur.data.Actions;
import dev.augur.data.PlayerData;
import dev.augur.data.TransactionTracker;
import dev.augur.sim.CollisionSpace;
import dev.augur.sim.PhysicsParams;
import dev.augur.sim.SimState;
import dev.augur.sim.Simulator;
import dev.augur.sim.TestSupport;
import dev.augur.sim.TickInput;
import dev.augur.world.BlockTable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The checks added for packet-order, entity-visibility, transaction, interaction and container
 * invariants. The client walks with exact vanilla physics so the prediction engine explains every
 * tick (same-tick checks only flag provably single-tick segments).
 */
class NewChecksTest {

    static final class Sink implements AlertSink {
        final List<String> violations = new ArrayList<>();

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            violations.add(check.name() + "/" + check.type());
        }

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
        }

        @Override
        public boolean telemetryEnabled() {
            return false;
        }

        long count(String key) {
            return violations.stream().filter(v -> v.equals(key)).count();
        }
    }

    private BlockTable previous;
    private long nanos = 1_000_000_000L;
    private int pingId;

    // exact walking client
    private final SimState s = new SimState();
    private final TickInput in = new TickInput();
    private final Simulator sim = new Simulator();
    private final CollisionSpace cs = new CollisionSpace();

    @BeforeEach
    void installTable() {
        previous = BlockTable.get();
        BlockTable.Builder b = BlockTable.builder(2, "test");
        b.air(0);
        b.solid(1, 0.6F);
        BlockTable.install(b.build());
    }

    @AfterEach
    void restoreTable() {
        BlockTable.install(previous);
    }

    private PlayerData player(Sink sink) {
        PlayerData d = new PlayerData(UUID.randomUUID(), "t", null, AugurConfig.defaults(), sink);
        d.setTestEntityId(1);
        TestSupport.loadFloor(d.world, 1);
        s.x = 0.5;
        s.y = 64.0;
        s.z = 0.5;
        s.vx = 0.0;
        s.vy = -0.0784000015258789;
        s.vz = 0.0;
        s.onGround = true;
        in.forward = 1;
        in.yaw = 0.0F;
        d.handleFlying(true, s.x, s.y, s.z, true, 0F, 0F, true, nanos);
        return d;
    }

    private void tick(PlayerData d) {
        tick(d, () -> { });
    }

    /** Ping + pong, then one client tick with {@code actions} before its movement packet. */
    private void tick(PlayerData d, Runnable actions) {
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.handlePong(id, nanos + 1);
        actions.run();
        step(d);
    }

    /** One client tick (movement packet) without a ping in front of it. */
    private void step(PlayerData d) {
        nanos += 50_000_000L;
        cs.gather(d.world, BlockTable.get(), false, s.x - 3, s.y - 3, s.z - 3, s.x + 3, s.y + 5, s.z + 3,
                s.x - 1, s.y - 1, s.z - 1, s.x + 1, s.y + 2, s.z + 1);
        if (s.z > 20.0) {
            in.yaw = 180.0F;
        } else if (s.z < -20.0) {
            in.yaw = 0.0F;
        }
        sim.tick(s, in, PhysicsParams.DEFAULT, cs, Simulator.HEIGHT_STANDING);
        d.handleFlying(true, s.x, s.y, s.z, true, in.yaw, 0F, s.onGround, nanos);
    }

    private void warmUp(PlayerData d) {
        for (int i = 0; i < 6; i++) {
            tick(d);
        }
    }

    @Test
    void attackingEntitiesTheClientCannotKnowFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.onJoinGame();
        warmUp(d);
        // ID-predict: an id the server never sent.
        tick(d, () -> {
            d.handleAttack(500, nanos);
            d.handleSwing(nanos);
        });
        assertEquals(1, sink.count("BadPackets/Entity"));
        // Spawned after the last ping, attacked before that ping is answered.
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.onEntitySpawn(501);
        d.handleAttack(501, nanos);
        assertEquals(2, sink.count("BadPackets/Entity"));
        d.handlePong(id, nanos + 1);
        d.handleAttack(501, nanos);
        assertEquals(2, sink.count("BadPackets/Entity"));
        // Removed, the removal processed long ago, attacked again.
        d.onEntityDestroy(501);
        for (int i = 0; i < 4; i++) {
            tick(d);
        }
        d.handleAttack(501, nanos);
        assertEquals(3, sink.count("BadPackets/Entity"));
    }

    @Test
    void withheldTransactionsAfterKeepAliveFlag() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        warmUp(d);
        // Legit: ping and keepalive arrive together; the ping is answered within a frame.
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.onKeepAliveSent(77L);
        d.handleKeepAliveReply(77L);
        step(d);
        step(d);
        d.handlePong(id, nanos);
        for (int i = 0; i < 30; i++) {
            tick(d);
        }
        assertEquals(0, sink.count("Disabler/Transaction"));
        // Cheat: answers keepalives, holds the pings back.
        int held = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(held, nanos);
        d.onKeepAliveSent(78L);
        d.handleKeepAliveReply(78L);
        for (int i = 0; i < 30; i++) {
            step(d);
        }
        assertEquals(1, sink.count("Disabler/Transaction"));
    }

    @Test
    void sprintToggleBeforeAttackInOneTickFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.entities.spawnPlayer(7, 0.5, 64.0, 30.0);
        warmUp(d);
        // Vanilla order: attack and swing, then the tick's sprint packet.
        tick(d, () -> {
            d.handleAttack(7, nanos);
            d.handleSwing(nanos);
        });
        assertEquals(0, sink.count("SprintReset/Order"));
        // Packet W-tap: STOP + START sprinting, then the hit, all inside one tick.
        tick(d, () -> {
            d.handleSprint(true);
            d.handleSprint(false);
            d.handleAttack(7, nanos);
            d.handleSwing(nanos);
        });
        tick(d);
        assertEquals(1, sink.count("SprintReset/Order"), sink.violations.toString());
    }

    /**
     * 0.15.0: 1.21.2+ clients send the shift key from {@code LocalPlayer.tick}, before
     * {@code sendPosition} sends the sprint state. Real 1.21.4 clients through ViaVersion got
     * SprintReset/Order violations (and one alert) for that order under the 1.21.1 rule.
     */
    @Test
    void newerClientsSendShiftBeforeSprint() {
        for (int protocol : new int[] {767, 769}) {
            Sink sink = new Sink();
            PlayerData d = player(sink);
            d.setClientProtocol(protocol);
            warmUp(d);
            for (int i = 0; i < 8; i++) {
                tick(d, () -> {
                    d.handleSneak(true);
                    d.handleSprint(true);
                });
                tick(d, () -> {
                    d.handleSneak(false);
                    d.handleSprint(false);
                });
            }
            int expected = protocol >= 768 ? 0 : 1;
            assertEquals(expected > 0, sink.count("SprintReset/Order") > 0, "protocol " + protocol + ": " + sink.violations);
            // And the reverse order is the one a 1.21.2+ client never produces.
            Sink sink2 = new Sink();
            PlayerData d2 = player(sink2);
            d2.setClientProtocol(protocol);
            warmUp(d2);
            for (int i = 0; i < 8; i++) {
                tick(d2, () -> {
                    d2.handleSprint(true);
                    d2.handleSneak(true);
                });
                tick(d2, () -> {
                    d2.handleSprint(false);
                    d2.handleSneak(false);
                });
            }
            assertEquals(protocol >= 768, sink2.count("SprintReset/Order") > 0, "protocol " + protocol + ": " + sink2.violations);
        }
    }

    @Test
    void attackInTheTickTheShieldIsLoweredFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.entities.spawnPlayer(7, 0.5, 64.0, 30.0);
        warmUp(d);
        // Legit: release in one tick, attack in the next.
        tick(d, () -> d.handleDig(Actions.DIG_RELEASE_USE, 0, 0, 0, 0, 0));
        tick(d, () -> {
            d.handleAttack(7, nanos);
            d.handleSwing(nanos);
        });
        assertEquals(0, sink.count("AutoBlock/Release"));
        tick(d, () -> {
            d.handleDig(Actions.DIG_RELEASE_USE, 0, 0, 0, 0, 0);
            d.handleAttack(7, nanos);
            d.handleSwing(nanos);
        });
        tick(d);
        assertEquals(1, sink.count("AutoBlock/Release"));
        // Server-side evidence: the attack was processed with the shield raised.
        d.postBlockingAttack(7, 12);
        assertEquals(1, sink.count("AutoBlock/Shield"));
        d.handleClick(0, 45, 40, 2, false, 0, nanos);  // inventory activity right before: suppressed
        d.postBlockingAttack(7, 12);
        assertEquals(1, sink.count("AutoBlock/Shield"));
    }

    @Test
    void placingTwoDifferentBlocksInOneTickFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        warmUp(d);
        // Drag clicking: two placements in one tick against the same block face.
        tick(d, () -> {
            d.handlePlace(3, 63, 3, 1, 0.5F, 1.0F, 0.5F, true, false, 1, nanos);
            d.handlePlace(3, 63, 3, 1, 0.5F, 1.0F, 0.5F, true, false, 2, nanos);
        });
        tick(d);
        assertEquals(0, sink.count("Place/Multi"));
        // Surround: four blocks around the feet in one tick.
        tick(d, () -> {
            d.handlePlace(1, 63, 2, 1, 0.5F, 1.0F, 0.5F, true, false, 3, nanos);
            d.handlePlace(-1, 63, 2, 1, 0.5F, 1.0F, 0.5F, true, false, 4, nanos);
            d.handlePlace(0, 63, 3, 1, 0.5F, 1.0F, 0.5F, true, false, 5, nanos);
        });
        tick(d);
        assertEquals(1, sink.count("Place/Multi"));
    }

    @Test
    void placingOnEverySingleTickFlagsFastPlace() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        warmUp(d);
        // Holding the key: every 4 ticks.
        for (int i = 0; i < 120; i++) {
            int k = i;
            tick(d, () -> {
                if (k % 4 == 0) {
                    d.handlePlace(0, 63, 0, 1, 0.5F, 1.0F, 0.5F, true, false, k, nanos);
                }
            });
        }
        assertEquals(0, sink.count("FastPlace/Interval"));
        // Zeroed delay: every tick.
        for (int i = 0; i < 45; i++) {
            int k = i;
            tick(d, () -> d.handlePlace(0, 63, 0, 1, 0.5F, 1.0F, 0.5F, true, false, 200 + k, nanos));
        }
        assertEquals(1, sink.count("FastPlace/Interval"));
    }

    @Test
    void ticksNeededMatchesFloatAccumulation() {
        assertEquals(1, FastBreak.ticksNeeded(1.0F));
        assertEquals(2, FastBreak.ticksNeeded(0.5F));
        // stone with fists: 1 / 1.5 / 100 per tick. Nominally 150 ticks, but the client's float
        // progress sum is still just below 1 after 150 additions.
        assertEquals(151, FastBreak.ticksNeeded(1.0F / 1.5F / 100.0F));
        // stone with a wooden pickaxe: 2 / 1.5 / 30
        assertEquals(23, FastBreak.ticksNeeded(2.0F / 1.5F / 30.0F));
    }

    @Test
    void finishingADigEarlyFlagsFastBreak() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        warmUp(d);
        float speed = 2.0F / 1.5F / 30.0F;  // 23 ticks
        // Legit: two swings in the first tick, one in each following tick, STOP in tick 23.
        dig(d, 10, 63, 10, speed, 23, true);
        assertEquals(0, sink.count("FastBreak/Ticks"), sink.violations.toString());
        // SpeedMine at 70%: STOP after 16 ticks; speed relayed late by the main thread.
        dig(d, 11, 63, 10, speed, 16, false);
        d.postBreakSpeed(11, 63, 10, speed, true);
        assertEquals(1, sink.count("FastBreak/Ticks"));
    }

    /** Mines with the vanilla swing pattern, sending STOP in tick {@code ticks}. */
    private void dig(PlayerData d, int x, int y, int z, float speed, int ticks, boolean speedFirst) {
        int[] tick = {1};
        tick(d, () -> {
            d.handleDig(Actions.DIG_START, x, y, z, 1, 1);
            if (speedFirst) {
                d.postBreakSpeed(x, y, z, speed, true);
            }
            d.handleSwing(nanos);
            d.handleSwing(nanos);
        });
        for (tick[0] = 2; tick[0] <= ticks; tick[0]++) {
            boolean last = tick[0] == ticks;
            tick(d, () -> {
                if (last) {
                    d.handleDig(Actions.DIG_FINISH, x, y, z, 1, 2);
                }
                d.handleSwing(nanos);
            });
        }
    }

    @Test
    void containerClicksBeforeOpeningAndInstantStealingFlag() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        warmUp(d);
        // Click in a container before the ping preceding OPEN_WINDOW is answered.
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.onOpenWindow(3);
        d.onWindowItems(3, new int[] {11, 12, 13, 14, 15, 0, 0, 0, 0});
        d.handleClick(3, 0, 0, 1, false, 0, nanos);
        assertEquals(1, sink.count("Inventory/Unseen"));
        d.handlePong(id, nanos + 1);

        // Five openings, each emptied in one frame right after it became visible.
        for (int open = 0; open < 5; open++) {
            int wid = 4 + open;
            int pid = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(pid, nanos);
            d.onOpenWindow(wid);
            d.onWindowItems(wid, new int[] {11, 12, 13, 14, 15, 16, 0, 0, 0});
            d.handlePong(pid, nanos);
            for (int slot = 0; slot < 6; slot++) {
                d.handleClick(wid, slot, 0, 1, false, 2, nanos + 2_000_000L + slot * 100_000L);
            }
            d.handleCloseWindow(wid);
            nanos += 1_000_000_000L;
            tick(d);
        }
        assertTrue(sink.count("ChestStealer/Burst") >= 5, sink.violations.toString());
        assertTrue(sink.count("ChestStealer/Reaction") >= 3, sink.violations.toString());
    }

    @Test
    void humanLootingIsClean() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        warmUp(d);
        for (int open = 0; open < 5; open++) {
            int wid = 10 + open;
            int pid = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(pid, nanos);
            d.onOpenWindow(wid);
            d.onWindowItems(wid, new int[] {11, 12, 13, 14, 15, 16, 0, 0, 0});
            d.handlePong(pid, nanos);
            long t = nanos + 350_000_000L;
            for (int slot = 0; slot < 6; slot++) {
                // a ping is answered between clicks ~150 ms apart
                int p2 = TransactionTracker.TAG | (++pingId);
                d.onTransactionSent(p2, t - 20_000_000L);
                d.handlePong(p2, t - 5_000_000L);
                d.handleClick(wid, slot, 0, 1, false, 2, t);
                t += 150_000_000L;
            }
            // vanilla shift + double-click: one frame, same item type everywhere
            d.onWindowItems(wid, new int[] {20, 20, 20, 20, 20, 20, 0, 0, 0});
            for (int slot = 0; slot < 6; slot++) {
                d.handleClick(wid, slot, 0, 1, false, 2, t + slot * 10_000L);
            }
            d.handleCloseWindow(wid);
            nanos = t + 1_000_000_000L;
            tick(d);
        }
        assertEquals(0, sink.count("ChestStealer/Burst"), sink.violations.toString());
        assertEquals(0, sink.count("ChestStealer/Reaction"), sink.violations.toString());
        assertEquals(0, sink.count("Inventory/Unseen"), sink.violations.toString());
    }

    /** Loots three-row chests: each move takes {@code ms(bits)} milliseconds; returns Inventory/Fitts flags. */
    private long lootChests(Sink sink, PlayerData d, int chests, java.util.Random rng,
                            java.util.function.DoubleUnaryOperator ms, boolean slotOrder) {
        for (int open = 0; open < chests; open++) {
            int wid = 1 + open % 99;
            int pid = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(pid, nanos);
            d.onOpenWindow(wid, 2); // generic_9x3
            d.handlePong(pid, nanos);
            long t = nanos + 400_000_000L;
            java.util.List<Integer> slots = new java.util.ArrayList<>();
            for (int s0 = 0; s0 < 27; s0++) {
                if (rng.nextDouble() < 0.45) {
                    slots.add(s0); // a scattered loot chest
                }
            }
            if (!slotOrder) {
                java.util.Collections.shuffle(slots, rng);
            }
            int last = -1;
            for (int slot : slots) {
                if (last >= 0) {
                    double dist = dev.augur.data.SlotLayout.distance(dev.augur.data.SlotLayout.position(2, slot),
                            dev.augur.data.SlotLayout.position(2, last));
                    double bits = Math.log(dist / 16.0 + 1) / Math.log(2);
                    t += (long) (ms.applyAsDouble(bits) * 1.0E6);
                }
                d.handleClick(wid, slot, 0, 1, false, 2, t);
                last = slot;
            }
            d.handleCloseWindow(wid);
            nanos = t + 2_000_000_000L;
            tick(d);
        }
        return sink.count("Inventory/Fitts");
    }

    private static java.util.Random rngFor(String key) {
        return new java.util.Random(key.hashCode());
    }

    @Test
    void handsThatObeyFittsAreNotFlagged() {
        for (int seed = 0; seed < 20; seed++) {
            Sink sink = new Sink();
            PlayerData d = player(sink);
            warmUp(d);
            java.util.Random rng = new java.util.Random(seed);
            // A fast looter: 120 ms + 90 ms per bit (half the slope real players showed), log-normal noise.
            long flags = lootChests(sink, d, 60, rng,
                    bits -> (120 + 90 * bits) * Math.exp(0.35 * rng.nextGaussian()), seed % 2 == 0);
            assertEquals(0, flags, "seed " + seed + ": " + sink.violations);
        }
    }

    @Test
    void distanceBlindDelaysAreFlagged() {
        int caught = 0;
        long chestsNeeded = 0;
        for (int seed = 0; seed < 10; seed++) {
            Sink sink = new Sink();
            PlayerData d = player(sink);
            warmUp(d);
            java.util.Random rng = new java.util.Random(100 + seed);
            int chests = 0;
            while (chests < 60 && sink.count("Inventory/Fitts") == 0) {
                // 2-4 ticks like a public client's "humanised" stealer, plus network jitter
                lootChests(sink, d, 1, rng, bits -> 100 + 100 * rng.nextDouble() + 12 * rng.nextGaussian(), seed % 2 == 0);
                chests++;
            }
            if (sink.count("Inventory/Fitts") > 0) {
                caught++;
                chestsNeeded += chests;
            }
        }
        assertEquals(10, caught);
        assertTrue(chestsNeeded / 10.0 <= 30, "mean chests " + chestsNeeded / 10.0);
    }

    /**
     * Real players' inventory click pairs (human-data/fitts_vpt.py output), replayed per player
     * through the check: none may alert. Runs with -Daugur.fittsReplay=human-data/fitts-vpt.json.
     */
    @Test
    void realPlayersInventoryClicksAreClean() throws Exception {
        String path = System.getProperty("augur.fittsReplay");
        org.junit.jupiter.api.Assumptions.assumeTrue(path != null && new java.io.File(path).isFile(), "no replay file");
        String text = java.nio.file.Files.readString(java.nio.file.Path.of(path));
        // Minimal parse of {"sequences": [{"player": "...", "pairs": [[d, t, k], ...]}, ...]}
        java.util.Map<String, java.util.List<double[]>> perPlayer = new java.util.LinkedHashMap<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "\"player\":\\s*\"([^\"]+)\",\\s*\"pairs\":\\s*\\[(.*?)\\]\\s*\\}").matcher(text);
        java.util.regex.Pattern pair = java.util.regex.Pattern.compile("\\[([0-9.]+),\\s*([0-9.]+),\\s*[0-9]+\\]");
        while (m.find()) {
            java.util.List<double[]> list = perPlayer.computeIfAbsent(m.group(1), k -> new java.util.ArrayList<>());
            java.util.regex.Matcher p = pair.matcher(m.group(2));
            while (p.find()) {
                list.add(new double[] {Double.parseDouble(p.group(1)), Double.parseDouble(p.group(2))});
            }
            list.add(null); // episode boundary
        }
        assertTrue(perPlayer.size() > 20, "parsed " + perPlayer.size() + " players");
        int judged = 0;
        for (var e : perPlayer.entrySet()) {
            Sink sink = new Sink();
            PlayerData d = player(sink);
            warmUp(d);
            // Lay each recorded move out on the player inventory: the next slot is the one whose distance
            // from the current slot best matches the recorded travel.
            int inv = dev.augur.data.SlotLayout.PLAYER_INVENTORY;
            long t = nanos;
            int cur = -1;
            for (double[] mv : e.getValue()) {
                if (mv == null) {
                    d.handleCloseWindow(0);
                    cur = -1;
                    t += 5_000_000_000L;
                    continue;
                }
                if (cur < 0) {
                    cur = 9 + rngFor(e.getKey()).nextInt(36);
                    d.handleClick(0, cur, 0, 0, false, 1, t);
                }
                int best = -1;
                double bestErr = 1e9;
                for (int s0 = 9; s0 <= 44; s0++) {
                    if (s0 == cur) {
                        continue;
                    }
                    double err = Math.abs(dev.augur.data.SlotLayout.distance(dev.augur.data.SlotLayout.position(inv, s0),
                            dev.augur.data.SlotLayout.position(inv, cur)) - mv[0]);
                    if (err < bestErr) {
                        bestErr = err;
                        best = s0;
                    }
                }
                t += (long) (mv[1] * 1.0E6);
                d.handleClick(0, best, 0, 0, false, 1, t);
                cur = best;
                judged++;
            }
            assertEquals(0, sink.count("Inventory/Fitts"), e.getKey() + ": " + sink.violations);
            nanos = t + 1_000_000_000L;
        }
        assertTrue(judged > 1000, "judged " + judged);
    }

    /**
     * 0.13.0: an idle client sends a movement packet only every 20 ticks, so a hand clicking about
     * once a second can land each click just after a new counted tick. Not a per-tick clicker.
     */
    @Test
    void slowClicksBetweenIdleMovementPacketsAreNotAClickRun() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        warmUp(d);
        for (int i = 0; i < 12; i++) {
            tick(d);
            nanos += 950_000_000L;
            d.handleClick(0, 9 + i, 0, 1, false, 1, nanos);
        }
        assertEquals(0, sink.count("Inventory/ClickSpeed"), sink.violations.toString());
        for (int i = 0; i < 12; i++) {
            tick(d);
            d.handleClick(0, 9 + i, 0, 1, false, 1, nanos);
        }
        assertTrue(sink.count("Inventory/ClickSpeed") >= 1, sink.violations.toString());
    }

    /** 0.13.0: a click that detonates an anchor or bed may already have removed it for the client (optimizers). */
    @Test
    void detonatingAnAnchorOrABedPredictsAirUntilTheServerAnswers() {
        BlockTable.Builder b = BlockTable.builder(6, "detonate");
        b.air(0);
        b.solid(1, 0.6F);
        b.solid(2, 0.6F);
        b.anchor(2, 1); // charged
        b.solid(3, 0.6F);
        b.anchor(3, 0); // empty: using it does nothing
        double[] bedBox = {0, 0, 0, 1, 0.5625, 1};
        b.set(4, 0, 0.6F, 1.0F, 1.0F, bedBox.clone(), bedBox.clone());
        b.bed(4, 3); // foot, head to the south
        b.set(5, 0, 0.6F, 1.0F, 1.0F, bedBox.clone(), bedBox.clone());
        b.bed(5, 2); // head, foot to the north
        BlockTable.install(b.build());
        Sink sink = new Sink();
        PlayerData d = player(sink);
        warmUp(d);
        d.world.setBlock(2, 64, 2, 2, 0);
        d.world.setBlock(-2, 64, 2, 3, 0);
        d.world.setBlock(4, 64, 2, 4, 0);
        d.world.setBlock(4, 64, 3, 5, 0);
        d.world.setBlock(-4, 64, 2, 2, 0);
        d.world.acknowledge(Long.MAX_VALUE / 2);
        // The Overworld: anchors explode, beds work.
        d.world.setSpawnBlocks(true, false);
        d.handlePlace(2, 64, 2, 1, 0.5F, 1.0F, 0.5F, true, false, 5, nanos);
        assertEquals(0, d.world.id(2, 64, 2));
        assertEquals(2, d.world.idLate(2, 64, 2));
        d.handlePlace(-2, 64, 2, 1, 0.5F, 1.0F, 0.5F, true, false, 6, nanos);
        assertEquals(3, d.world.id(-2, 64, 2));
        d.handlePlace(4, 64, 2, 1, 0.5F, 0.5F, 0.5F, true, false, 7, nanos);
        assertEquals(4, d.world.id(4, 64, 2));
        // The Nether: beds explode (both halves go), anchors work.
        d.world.setSpawnBlocks(false, true);
        d.handlePlace(4, 64, 2, 1, 0.5F, 0.5F, 0.5F, true, false, 8, nanos);
        assertEquals(0, d.world.id(4, 64, 2));
        assertEquals(0, d.world.id(4, 64, 3));
        d.handlePlace(-4, 64, 2, 1, 0.5F, 1.0F, 0.5F, true, false, 9, nanos);
        assertEquals(2, d.world.id(-4, 64, 2));
    }

    @Test
    void packetFloodFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        long t = nanos;
        for (int i = 0; i < 1000; i++) {
            d.countInbound(t + i * 1_000_000L);
        }
        d.countInbound(t + 1_001_000_000L);
        assertEquals(1, sink.count("BadPackets/Flood"));
        assertEquals(null, d.takeKickRequest(), "no kick below 2500/s");
        for (int i = 0; i < 3000; i++) {
            d.countInbound(t + 1_001_000_000L + i * 300_000L);
        }
        d.countInbound(t + 2_100_000_000L);
        assertEquals("Too many packets", d.takeKickRequest());
    }
    @Test
    void placementInAnIdleTickUsesThePreviousRotation() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        // Stand still at (0.5, 64, 0.5), looking down-forward.
        for (int i = 0; i < 4; i++) {
            int id = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(id, nanos);
            d.handlePong(id, nanos + 1);
            nanos += 50_000_000L;
            d.handleFlying(true, 0.5, 64.0, 0.5, true, 0F, 60F + i * 0.01F, true, nanos);
        }
        // Exact vanilla hit point of the view ray (yaw 0, pitch 60.03) on the floor's top face.
        double pitch = Math.toRadians(60.03F);
        double t = (65.62F - 64.0) / Math.sin(pitch);
        float cz = (float) (0.5 + Math.cos(pitch) * t - 1.0);
        // Idle tick: no movement packet; the place uses the unchanged rotation. 200 ms later the
        // mouse moves and the next packet carries a new rotation.
        nanos += 50_000_000L;
        d.handlePlace(0, 63, 1, 1, 0.5F, 1.0F, cz, true, false, 1, nanos);
        d.handleSwing(nanos);
        nanos += 200_000_000L;
        d.handleFlying(false, 0, 0, 0, true, 40F, 10F, true, nanos);
        assertEquals(0, sink.count("Place/Rotation"), sink.violations.toString());
        // The same rotation swap one tick later is a silent rotation: flagged.
        nanos += 50_000_000L;
        d.handleFlying(false, 0, 0, 0, true, 0F, 60.03F, true, nanos);
        d.handlePlace(0, 63, 1, 1, 0.5F, 1.0F, cz, true, false, 2, nanos);
        nanos += 50_000_000L;
        d.handleFlying(false, 0, 0, 0, true, 40F, 10F, true, nanos);
        assertEquals(1, sink.count("Place/Rotation"), sink.violations.toString());
    }
    @Test
    void idleBuilderIsJudgedAgainstTheWorldBeforeItsPlacement() {
        // Real clients (recorded builders replayed): standing still, the player places a block and
        // sends no movement packet that tick. The server places the block, and only the next
        // position packet (up to a second later) resolves the placement: by then the new block sits
        // in front of the old view ray.
        Sink sink = new Sink();
        PlayerData d = player(sink);
        for (int i = 0; i < 4; i++) {
            int id = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(id, nanos);
            d.handlePong(id, nanos + 1);
            nanos += 50_000_000L;
            d.handleFlying(true, 0.5, 64.0, 0.5, true, 0F, 60F + i * 0.01F, true, nanos);
        }
        double pitch = Math.toRadians(60.03F);
        double t = (65.62F - 64.0) / Math.sin(pitch);
        float cz = (float) (0.5 + Math.cos(pitch) * t - 1.0);
        nanos += 50_000_000L;
        d.handlePlace(0, 63, 1, 1, 0.5F, 1.0F, cz, true, false, 1, nanos);
        d.handleSwing(nanos);
        // The server places the block and the client processes it.
        d.world.setBlock(0, 64, 1, 1, d.transactions.sentSeq());
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.handlePong(id, nanos + 1);
        d.world.acknowledge(d.transactions.ackedSeq());
        nanos += 1_000_000_000L;
        d.handleFlying(true, 0.5, 64.0, 0.5, false, 0F, 60.03F, true, nanos);
        assertEquals(0, sink.count("Place/Rotation"), sink.violations.toString());
    }

    @Test
    void instantReelInsFlagAutoFishAndHumanOnesDoNot() throws InterruptedException {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        warmUp(d);
        for (int i = 0; i < 6; i++) {
            int id = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(id, nanos);
            d.postFishBite();
            d.handlePong(id, nanos);
            d.handleUseItem(true, i, 0F, 0F);
        }
        assertTrue(sink.count("AutoFish/Reaction") >= 1, sink.violations.toString());

        Sink human = new Sink();
        PlayerData h = player(human);
        warmUp(h);
        for (int i = 0; i < 6; i++) {
            int id = TransactionTracker.TAG | (++pingId);
            h.onTransactionSent(id, nanos);
            h.postFishBite();
            h.handlePong(id, nanos);
            Thread.sleep(160);
            h.handleUseItem(true, i, 0F, 0F);
        }
        assertEquals(0, human.count("AutoFish/Reaction"), human.violations.toString());
    }
    @Test
    void hoveringBoatFlagsAndFallingBoatDoesNot() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.setTestVehicle(300, "boat");
        // Free fall from y=100 (floor at 63): dy shrinks by 0.04 every tick.
        double y = 100.0;
        double vy = 0.0;
        for (int i = 0; i < 40; i++) {
            vy -= 0.04;
            y += vy;
            d.handleVehicleMove(5.5, y, 5.5);
        }
        assertEquals(0, sink.count("BoatFly/Gravity"), sink.violations.toString());
        d.onServerVehicleMove();
        // BoatFly: hovering, then climbing.
        for (int i = 0; i < 30; i++) {
            d.handleVehicleMove(5.5, 90.0 + (i > 15 ? (i - 15) * 0.2 : 0.0), 5.5 + i * 0.3);
        }
        assertTrue(sink.count("BoatFly/Gravity") >= 20, sink.violations.toString());
    }
    @Test
    void knockbackAndExplosionInTheSameFrameAreBothApplied() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        warmUp(d);
        for (int round = 0; round < 3; round++) {
            // Both packets follow the same ping; the client processes them in one frame.
            int id = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(id, nanos);
            d.onSelfVelocity(0.3, 0.4, 0.0);
            d.onExplosion(0.2, 0.1, 0.15);
            d.handlePong(id, nanos + 1);
            s.vx = 0.3 + 0.2;
            s.vy = 0.4 + 0.1;
            s.vz = 0.0 + 0.15;
            for (int i = 0; i < 25; i++) {
                tick(d);
            }
        }
        assertEquals(0, sink.count("Simulation/Offset"), sink.violations.toString());
    }
}
