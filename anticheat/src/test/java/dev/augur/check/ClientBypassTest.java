package dev.augur.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.alert.AlertSink;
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
 * Bypass techniques taken from open-source clients (docs/research/open-source-clients.md), each
 * against its vanilla counterpart. The client walks with exact vanilla physics so the engine
 * explains every legitimate tick.
 */
class ClientBypassTest {

    static final class Sink implements AlertSink {
        final List<String> violations = new ArrayList<>();
        final List<String> details = new ArrayList<>();

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            violations.add(check.name() + "/" + check.type());
            details.add(check.name() + "/" + check.type() + " " + detailsJson);
        }

        final List<String> telemetry = new ArrayList<>();

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
            if (source.startsWith("Timer/Balance")) {
                telemetry.add(detailsJson);
            }
        }

        @Override
        public boolean telemetryEnabled() {
            return true;
        }

        long count(String key) {
            return violations.stream().filter(v -> v.equals(key)).count();
        }
    }

    private BlockTable previous;
    private long nanos = 1_000_000_000L;
    private int pingId;

    private final SimState s = new SimState();
    private final TickInput in = new TickInput();
    private final Simulator sim = new Simulator();
    private final CollisionSpace cs = new CollisionSpace();
    /** Extra velocity added before each simulated tick (vanilla entity push, or a cheat's boost). */
    private double addVx;
    private double addVz;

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

    private void tick(PlayerData d, Runnable actions) {
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.handlePong(id, nanos + 1);
        actions.run();
        nanos += 50_000_000L;
        cs.gather(d.world, BlockTable.get(), false, s.x - 3, s.y - 3, s.z - 3, s.x + 3, s.y + 5, s.z + 3,
                s.x - 1, s.y - 1, s.z - 1, s.x + 1, s.y + 2, s.z + 1);
        if (s.z > 20.0) {
            in.yaw = 180.0F;
        } else if (s.z < -20.0) {
            in.yaw = 0.0F;
        }
        s.vx += addVx;
        s.vz += addVz;
        sim.tick(s, in, PhysicsParams.DEFAULT, cs, Simulator.HEIGHT_STANDING);
        d.handleFlying(true, s.x, s.y, s.z, true, in.yaw, 0F, s.onGround, nanos);
    }

    /** One client tick (physics + movement packet) at the current time, no ping. */
    private void move(PlayerData d) {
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

    /** Server sends a ping now; the answer arrives {@code rttMillis} later (in stream order now). */
    private void pingAnswered(PlayerData d, long rttMillis) {
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.handlePong(id, nanos + rttMillis * 1_000_000L);
    }

    private void walk(PlayerData d, int ticks) {
        for (int i = 0; i < ticks; i++) {
            tick(d);
        }
    }

    // ---- Dig/Sequence ----------------------------------------------------------------------

    @Test
    void vanillaDigSequencesPass() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 10);
        tick(d, () -> d.handleDig(Actions.DIG_START, 3, 64, 3, 1, 1));
        tick(d);
        tick(d, () -> d.handleDig(Actions.DIG_FINISH, 3, 64, 3, 1, 2));
        tick(d, () -> d.handleDig(Actions.DIG_START, 4, 64, 3, 1, 3));
        tick(d, () -> d.handleDig(Actions.DIG_CANCEL, 4, 64, 3, 0, 0));
        // A dig that ended silently on the client (block gone) is followed by a new START only.
        tick(d, () -> d.handleDig(Actions.DIG_START, 5, 64, 3, 1, 4));
        tick(d, () -> d.handleDig(Actions.DIG_START, 6, 64, 3, 1, 5));
        tick(d, () -> d.handleDig(Actions.DIG_FINISH, 6, 64, 3, 1, 6));
        assertEquals(0, sink.count("Dig/Sequence"), sink.details.toString());
    }

    @Test
    void finishingPacketsWithoutAnOpenDigFlag() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 10);
        int predicted = d.world.predictedCount();
        // Velocity "duplicate exempt": STOP at the own feet block, never started.
        tick(d, () -> d.handleDig(Actions.DIG_FINISH, 0, 64, 1, 0, 1));
        assertEquals(predicted, d.world.predictedCount(), "an invalid STOP must not predict air");
        // NoWeb: START + ABORT + STOP on the same block in one tick.
        tick(d, () -> {
            d.handleDig(Actions.DIG_START, 2, 64, 2, 0, 2);
            d.handleDig(Actions.DIG_CANCEL, 2, 64, 2, 0, 0);
            d.handleDig(Actions.DIG_FINISH, 2, 64, 2, 0, 3);
        });
        // Speed-mine "bypass": ABORT for the block above the one being finished.
        tick(d, () -> {
            d.handleDig(Actions.DIG_START, 3, 64, 3, 1, 4);
            d.handleDig(Actions.DIG_FINISH, 3, 64, 3, 1, 5);
            d.handleDig(Actions.DIG_CANCEL, 3, 65, 3, 1, 0);
        });
        assertEquals(3, sink.count("Dig/Sequence"), sink.details.toString());
    }

    // ---- no-position packets -----------------------------------------------------------------

    @Test
    void statusPacketWhileMovingFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 20);
        assertEquals(0, sink.count("Simulation/Offset"), sink.details.toString());
        for (int i = 0; i < 3; i++) {
            // The client keeps walking but claims it did not move (cancelled movement packet).
            int id = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(id, nanos);
            d.handlePong(id, nanos + 1);
            nanos += 50_000_000L;
            d.handleFlying(false, 0, 0, 0, false, 0F, 0F, true, nanos);
            walk(d, 6);
        }
        assertTrue(sink.details.stream().anyMatch(v -> v.contains("no-position")), sink.details.toString());
    }

    @Test
    void statusPacketWhileStandingPasses() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        in.forward = 0;
        walk(d, 10);
        for (int i = 0; i < 20; i++) {
            int id = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(id, nanos);
            d.handlePong(id, nanos + 1);
            nanos += 50_000_000L;
            d.handleFlying(false, 0, 0, 0, i % 2 == 0, (float) i, 0F, true, nanos);
        }
        assertEquals(0, sink.count("Simulation/Offset"), sink.details.toString());
    }

    // ---- BadPackets/UseWhileUsing -----------------------------------------------------------

    private static void serverUse(PlayerData d, boolean raised, int remaining, boolean mainHand) {
        d.refreshBukkitState(false, null, false, 0.1, false, 0.6, 3.0, 4.0, 0, raised, 20,
                remaining, mainHand, false);
    }

    @Test
    void reSentUseWhileBlockingFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 10);
        tick(d, () -> d.handleUseItem(false, 1, 0F, 0F));
        serverUse(d, true, 71990, false);
        for (int i = 0; i < 4; i++) {
            walk(d, 1);
            // Re-sent every two ticks to restart the anticheat's slowdown clock.
            tick(d, () -> d.handleUseItem(false, 2, 0F, 0F));
        }
        assertTrue(sink.count("BadPackets/UseWhileUsing") >= 3, sink.details.toString());
    }

    @Test
    void offhandUseSurvivesSlotSwitchingAndStillFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 10);
        tick(d, () -> d.handleUseItem(false, 1, 0F, 0F));
        serverUse(d, true, 71990, false);
        // Slot-switch NoSlow: a main-hand slot change does not end an offhand use.
        tick(d, () -> {
            d.handleHeldSlot(1);
            d.handleHeldSlot(2);
            d.handleHeldSlot(0);
        });
        tick(d, () -> d.handleUseItem(false, 2, 0F, 0F));
        assertEquals(1, sink.count("BadPackets/UseWhileUsing"), sink.details.toString());
    }

    @Test
    void releasedOrFinishedUsesPass() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 10);
        // Shield: release, then raise again.
        tick(d, () -> d.handleUseItem(false, 1, 0F, 0F));
        serverUse(d, true, 71990, false);
        tick(d, () -> d.handleDig(Actions.DIG_RELEASE_USE, 0, 0, 0, 0, 0));
        tick(d, () -> d.handleUseItem(false, 2, 0F, 0F));
        tick(d, () -> d.handleDig(Actions.DIG_RELEASE_USE, 0, 0, 0, 0, 0));
        serverUse(d, false, 0, true);
        // Food: the client finishes a round trip before the server and starts the next bite.
        tick(d, () -> d.handleUseItem(true, 3, 0F, 0F));
        serverUse(d, true, 1, true);
        tick(d, () -> d.handleUseItem(true, 4, 0F, 0F));
        // Main-hand use ended by a slot change.
        serverUse(d, true, 30, true);
        tick(d, () -> d.handleHeldSlot(4));
        tick(d, () -> d.handleUseItem(true, 5, 0F, 0F));
        assertEquals(0, sink.count("BadPackets/UseWhileUsing"), sink.details.toString());
    }

    // ---- BadPackets/SlotBurst ---------------------------------------------------------------

    @Test
    void threeSlotChangesInOneTickFlag() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 10);
        for (int i = 0; i < 4; i++) {
            tick(d, () -> {
                d.handleHeldSlot(1);
                d.handleHeldSlot(2);
                d.handleHeldSlot(0);
            });
        }
        tick(d);
        assertTrue(sink.count("BadPackets/SlotBurst") >= 3, sink.details.toString());
    }

    @Test
    void twoSlotChangesInOneTickPass() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 10);
        for (int i = 0; i < 6; i++) {
            final int slot = i % 2 == 0 ? 3 : 0;
            tick(d, () -> {
                d.handleHeldSlot(slot + 1);
                d.handleHeldSlot(slot);
            });
        }
        tick(d);
        assertEquals(0, sink.count("BadPackets/SlotBurst"), sink.details.toString());
    }

    // ---- BadPackets/FallFlying --------------------------------------------------------------

    @Test
    void fallFlyingWithoutElytraOrEveryTickFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 30);
        serverUse(d, false, 0, true);  // no elytra on the server
        d.handleStartFallFlying();
        assertEquals(1, sink.count("BadPackets/FallFlying"), sink.details.toString());

        Sink sink2 = new Sink();
        PlayerData e = player(sink2);
        walk(e, 30);
        e.refreshBukkitState(false, null, false, 0.1, false, 0.6, 3.0, 4.0, 0, false, 20, 0, true, true);
        e.handleFlying(true, s.x, s.y + 1.0, s.z, false, 0F, 0F, false, nanos += 50_000_000L);
        e.handleStartFallFlying();
        e.handleFlying(true, s.x, s.y + 0.9, s.z, false, 0F, 0F, false, nanos += 50_000_000L);
        e.handleStartFallFlying();   // the very next tick: no jump-key press in between
        assertEquals(1, sink2.count("BadPackets/FallFlying"), sink2.details.toString());

        // 0.12.0: an elytra the server just put into the chest slot (a command or kit) is usable
        // before the main thread's next inventory snapshot (real clients glided at once).
        Sink sink3 = new Sink();
        PlayerData f = player(sink3);
        walk(f, 30);
        serverUse(f, false, 0, true);  // the last snapshot: no elytra yet
        f.onElytraSent();
        f.handleFlying(true, s.x, s.y + 1.0, s.z, false, 0F, 0F, false, nanos += 50_000_000L);
        f.handleStartFallFlying();
        assertEquals(0, sink3.count("BadPackets/FallFlying"), sink3.details.toString());
    }

    // ---- Timer/Balance ----------------------------------------------------------------------

    @Test
    void frameStallWithCatchUpPasses() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        for (int stall = 0; stall < 4; stall++) {
            for (int i = 0; i < 60; i++) {
                pingAnswered(d, 60);
                nanos += 50_000_000L;
                move(d);
            }
            // The client freezes for 300 ms: six pings queue up, unanswered.
            int[] ids = new int[6];
            for (int k = 0; k < 6; k++) {
                ids[k] = TransactionTracker.TAG | (++pingId);
                d.onTransactionSent(ids[k], nanos);
                nanos += 50_000_000L;
            }
            // Vanilla order: the queued pings are answered at the next frame, then 6 catch-up ticks.
            for (int id : ids) {
                d.handlePong(id, nanos + 30_000_000L);
            }
            for (int k = 0; k < 6; k++) {
                move(d);
            }
        }
        assertEquals(0, sink.count("Timer/Balance"), sink.telemetry.toString());
    }

    @Test
    void serverFreezeWithQueuedPacketsPasses() {
        // Real clients on an overloaded server: the server freezes (GC, CPU starvation) for
        // 1.4 s. It sends no pings meanwhile, and everything the client sent during the freeze is
        // read at its end, in order: an answer delayed by the whole freeze, then the 28 ticks
        // queued behind it. The answer's RTT carries the freeze; the median-smoothed balance only
        // shows the jump a few answers later.
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 20);
        long base = nanos;
        long freezeFrom = base + 4_000_000_000L;
        long freezeTo = freezeFrom + 1_400_000_000L;
        java.util.List<long[]> events = new java.util.ArrayList<>(); // {arrival, kind, id, sent}
        for (int k = 0; k < 400; k++) {
            long sent = base + k * 50_000_000L + 10_000_000L;
            boolean frozen = sent >= freezeFrom && sent < freezeTo;
            if (!frozen) {
                int id = TransactionTracker.TAG | (++pingId);
                events.add(new long[] {sent, 0, id, sent});                 // server sends a ping
                events.add(new long[] {sent + 60_000_000L, 2, id, sent});   // its answer arrives
            }
            events.add(new long[] {base + k * 50_000_000L + 25_000_000L, 1, 0, 0}); // client tick
        }
        events.sort(java.util.Comparator.comparingLong(e -> e[0]));
        // Then a read backlog (the event loop busy with other players): reading falls behind by up
        // to 1.4 s over 2 s and catches up within 0.3 s, so the balance dips for dozens of answers
        // and recovers within a median's length.
        long lagFrom = base + 10_000_000_000L;
        long lagPeak = lagFrom + 2_000_000_000L;
        long lagEnd = lagPeak + 300_000_000L;
        long last = 0;
        for (long[] e : events) {
            long lag = 0;
            if (e[0] >= lagFrom && e[0] < lagPeak) {
                lag = (long) (1_400_000_000L * (double) (e[0] - lagFrom) / (lagPeak - lagFrom));
            } else if (e[0] >= lagPeak && e[0] < lagEnd) {
                lag = (long) (1_400_000_000L * (double) (lagEnd - e[0]) / (lagEnd - lagPeak));
            }
            long t = e[0] >= freezeFrom && e[0] < freezeTo ? freezeTo : e[0] + (e[1] == 0 ? 0 : lag);
            t = Math.max(t, last + 1000L); // read in order, a microsecond apart
            last = t;
            nanos = t;
            if (e[1] == 0) {
                d.transactions.markCreated((int) e[2], e[3]); // main thread, on time
                d.onTransactionSent((int) e[2], t);           // encoder, on the busy netty thread
            } else if (e[1] == 2) {
                d.handlePong((int) e[2], t);
            } else {
                move(d);
            }
        }
        assertEquals(0, sink.count("Timer/Balance"), sink.details.toString());
    }

    @Test
    void bankedTicksSpentInABurstFlag() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 20);
        for (int cycle = 0; cycle < 6; cycle++) {
            // Charge: 0.9x for 30 ticks (every 10th client tick never happens), pings answered on time.
            for (int i = 0; i < 30; i++) {
                pingAnswered(d, 60);
                nanos += 50_000_000L;
                if (i % 10 != 9) {
                    move(d);
                }
            }
            // Bank full: normal speed until the opponent is in reach (as the module does).
            for (int i = 0; i < 12; i++) {
                pingAnswered(d, 60);
                nanos += 50_000_000L;
                move(d);
            }
            // Burst: the three banked ticks at once.
            pingAnswered(d, 60);
            nanos += 50_000_000L;
            for (int k = 0; k < 4; k++) {
                move(d);
            }
            for (int i = 0; i < 10; i++) {
                pingAnswered(d, 60);
                nanos += 50_000_000L;
                move(d);
            }
        }
        assertTrue(sink.count("Timer/Balance") >= 3, sink.telemetry.toString());
    }

    @Test
    void bankedTicksStillFlagWhenAnswersBunchAfterSkippedTicks() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 20);
        for (int cycle = 0; cycle < 6; cycle++) {
            for (int i = 0; i < 30; i++) {
                // Network jitter: the answer after each skipped tick arrives right behind the
                // previous one (a "batch" of one with no movement between).
                boolean afterSkip = i % 10 == 0 && i > 0;
                pingAnswered(d, afterSkip ? 15 : 60);
                nanos += 50_000_000L;
                if (i % 10 != 9) {
                    move(d);
                }
            }
            for (int i = 0; i < 12; i++) {
                pingAnswered(d, 60);
                nanos += 50_000_000L;
                move(d);
            }
            pingAnswered(d, 60);
            nanos += 50_000_000L;
            for (int k = 0; k < 4; k++) {
                move(d);
            }
            for (int i = 0; i < 10; i++) {
                pingAnswered(d, 60);
                nanos += 50_000_000L;
                move(d);
            }
        }
        assertTrue(sink.count("Timer/Balance") >= 3, sink.telemetry.toString());
    }

    // ---- Timer/Drift (round 11) ---------------------------------------------------------------

    /** One client tick with a ping answered after {@code rttMillis}; {@code extra} more moves (a fast clock). */
    private void clockTick(PlayerData d, long rttMillis, int extra) {
        pingAnswered(d, rttMillis);
        nanos += 50_000_000L;
        for (int k = 0; k <= extra; k++) {
            move(d);
        }
    }

    @Test
    void slowTimerFlagsOnlyOnDrift() {
        // Meteor Timer at 1.005: one extra tick every 200, for three minutes.
        Sink sink = new Sink();
        PlayerData d = player(sink);
        java.util.Random rnd = new java.util.Random(11);
        walk(d, 20);
        for (int i = 0; i < 3600; i++) {
            clockTick(d, 50 + rnd.nextInt(60), i % 200 == 199 ? 1 : 0);
        }
        assertTrue(sink.count("Timer/Drift") >= 3, sink.details.toString());
        assertEquals(0, sink.count("Timer/Balance"), sink.details.toString());
    }

    @Test
    void legitClockWithJitterStallsAndQueueDrainPasses() {
        // Four minutes: RTT jitter, a 300 ms frame stall every 20 s (vanilla catch-up), and twice a
        // network queue that fills over 20 s (RTT to 900 ms) and drains in 5 s.
        Sink sink = new Sink();
        PlayerData d = player(sink);
        java.util.Random rnd = new java.util.Random(12);
        walk(d, 20);
        for (int i = 0; i < 4800; i++) {
            long rtt = 40 + rnd.nextInt(100);
            int phase = i % 2400;
            if (phase >= 600 && phase < 1000) {
                rtt += (phase - 600) * 2;           // filling: +100 ms per second
            } else if (phase >= 1000 && phase < 1100) {
                rtt += (1100 - phase) * 8;          // draining
            }
            if (i % 400 == 399) {
                int[] ids = new int[6];
                for (int k = 0; k < 6; k++) {
                    ids[k] = TransactionTracker.TAG | (++pingId);
                    d.onTransactionSent(ids[k], nanos);
                    nanos += 50_000_000L;
                }
                for (int id : ids) {
                    d.handlePong(id, nanos + rtt * 1_000_000L);
                }
                for (int k = 0; k < 6; k++) {
                    move(d);
                }
                continue;
            }
            clockTick(d, rtt, 0);
        }
        assertEquals(0, sink.count("Timer/Drift"), sink.details.toString());
    }

    @Test
    void slowTimerStillFlagsAcrossTeleports() {
        // Servers teleport players (spawn, warps; the real-client harness every 20 s): the balance
        // history is kept across them.
        Sink sink = new Sink();
        PlayerData d = player(sink);
        java.util.Random rnd = new java.util.Random(14);
        walk(d, 20);
        for (int i = 0; i < 3600; i++) {
            if (i % 400 == 0) {
                d.onServerTeleport(false, false, false);
            }
            clockTick(d, 50 + rnd.nextInt(60), i % 200 == 199 ? 1 : 0);
        }
        assertTrue(sink.count("Timer/Drift") >= 2, sink.details.toString());
    }

    @Test
    void onePercentTimerFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        java.util.Random rnd = new java.util.Random(13);
        walk(d, 20);
        for (int i = 0; i < 2400; i++) {
            clockTick(d, 50 + rnd.nextInt(60), i % 100 == 99 ? 1 : 0);
        }
        assertTrue(sink.count("Timer/Drift") >= 3, sink.details.toString());
    }

    // ---- Inventory/Instant ------------------------------------------------------------------

    @Test
    void clickAndCloseInsideAWalkingTickFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 10);
        for (int i = 0; i < 4; i++) {
            tick(d, () -> {
                d.handleClick(0, 36, 0, 1, false, 0, nanos);
                d.handleCloseWindow(0);
            });
            walk(d, 8);
        }
        assertTrue(sink.count("Inventory/Instant") >= 3, sink.details.toString());
    }

    @Test
    void inventoryOpenedTheVanillaWayPasses() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 10);
        for (int i = 0; i < 4; i++) {
            in.forward = 0;            // the screen opens: every key is released
            walk(d, 5);
            tick(d, () -> d.handleClick(0, 36, 0, 1, false, 0, nanos));
            walk(d, 2);
            tick(d, () -> d.handleCloseWindow(0));
            in.forward = 1;
            walk(d, 8);
        }
        assertEquals(0, sink.count("Inventory/Instant"), sink.details.toString());
    }

    // ---- entity push ------------------------------------------------------------------------

    /** Vanilla Entity.push on the local player from a player at (ox, oz), applied twice per tick. */
    private void vanillaPush(double ox, double oz) {
        double dx = ox - s.x;
        double dz = oz - s.z;
        addVx = 0.0;
        addVz = 0.0;
        if (Math.abs(dx) >= 0.6 || Math.abs(dz) >= 0.6) {
            return;
        }
        double m = Math.max(Math.abs(dx), Math.abs(dz));
        if (m < (double) 0.01F) {
            return;
        }
        m = Math.sqrt(m);
        dx /= m;
        dz /= m;
        double g = Math.min(1.0, 1.0 / m);
        addVx = -2.0 * dx * g * 0.05000000074505806;
        addVz = -2.0 * dz * g * 0.05000000074505806;
    }

    /** Vanilla pushes from several overlapping players add up (spawn crowds, real clients). */
    private void vanillaCrowdPush(double[][] others) {
        double sx = 0.0;
        double sz = 0.0;
        for (double[] o : others) {
            vanillaPush(o[0], o[1]);
            sx += addVx;
            sz += addVz;
        }
        addVx = sx;
        addVz = sz;
    }

    @Test
    void crowdPushIsExplained() {
        // Real clients teleported onto one spot: every overlapping player pushes, and the pushes
        // add up to more than any single one.
        Sink sink = new Sink();
        PlayerData d = player(sink);
        double[][] others = {{0.95, 0.6}, {0.3, 0.95}, {0.65, 0.2}};
        for (int i = 0; i < others.length; i++) {
            d.entities.spawnPlayer(7 + i, others[i][0], 64.0, others[i][1]);
        }
        in.forward = 0;
        walk(d, 10);
        for (int i = 0; i < 30; i++) {
            vanillaCrowdPush(others);
            tick(d);
        }
        addVx = 0.0;
        addVz = 0.0;
        assertEquals(0, sink.count("Simulation/Offset"),
                sink.details.stream().filter(v -> v.startsWith("Simulation")).toList().toString());
    }

    @Test
    void vanillaPushIsExplainedAndCollideSpeedIsNot() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.entities.spawnPlayer(7, 0.75, 64.0, 0.5);
        in.forward = 0;
        walk(d, 10);
        // Standing next to a player whose box overlaps ours: pushed away from it each tick.
        for (int i = 0; i < 30; i++) {
            vanillaPush(0.75, 0.5);
            tick(d);
        }
        addVx = 0.0;
        addVz = 0.0;
        assertEquals(0, sink.count("Simulation/Offset"), sink.details.toString());

        // "Collide" speed: 0.08 per nearby entity along the look direction while overlapping.
        Sink sink2 = new Sink();
        PlayerData e = player(sink2);
        e.entities.spawnPlayer(7, 0.9, 64.0, 0.5);
        in.forward = 1;
        walk(e, 10);
        for (int i = 0; i < 12; i++) {
            e.entities.get(7).setPosition(s.x + 0.4, 64.0, s.z);
            vanillaPush(s.x + 0.4, s.z);
            addVz += 0.08;  // yaw 0 looks along +z
            tick(e);
        }
        addVx = 0.0;
        addVz = 0.0;
        assertTrue(sink2.count("Simulation/Offset") >= 3, sink2.details.toString());
    }

    /** Vanilla Entity.push from a mob of half width {@code hw} at (ox, oz), applied once per tick (the mob's aiStep). */
    private void vanillaMobPush(double ox, double oz, double hw) {
        double dx = ox - s.x;
        double dz = oz - s.z;
        addVx = 0.0;
        addVz = 0.0;
        if (Math.abs(dx) >= 0.3 + hw || Math.abs(dz) >= 0.3 + hw) {
            return;
        }
        double m = Math.max(Math.abs(dx), Math.abs(dz));
        if (m < (double) 0.01F) {
            return;
        }
        m = Math.sqrt(m);
        dx /= m;
        dz /= m;
        double g = Math.min(1.0, 1.0 / m);
        addVx = -dx * g * 0.05000000074505806;
        addVz = -dz * g * 0.05000000074505806;
    }

    @Test
    void mobPushIsExplained() {
        // 0.14.0: on the client every living mob pushes the local player (LivingEntity.pushEntities
        // finds the players its box overlaps); a player beside a cow was unexplained before.
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.entities.spawn(7, "cow", false, 0.9, 1.4, 1.1, 64.0, 0.5);
        in.forward = 0;
        walk(d, 10);
        for (int i = 0; i < 40; i++) {
            vanillaMobPush(1.1, 0.5, 0.45);
            tick(d);
        }
        addVx = 0.0;
        addVz = 0.0;
        assertEquals(0, sink.count("Simulation/Offset"),
                sink.details.stream().filter(v -> v.startsWith("Simulation")).toList().toString());
    }

    @Test
    void batsDoNotPushAndSpeedNearACowIsCaught() {
        // A bat never pushes a player (Bat.doPush and pushEntities do nothing): no candidate for it.
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.entities.spawn(7, "bat", false, 0.5, 0.9, 0.9, 64.0, 0.5);
        in.forward = 0;
        walk(d, 10);
        for (int i = 0; i < 20; i++) {
            vanillaMobPush(0.9, 0.5, 0.25);
            tick(d);
        }
        addVx = 0.0;
        addVz = 0.0;
        assertTrue(sink.count("Simulation/Offset") >= 3, sink.details.toString());

        // "Collide" speed beside a cow: the cow's push is a candidate, the extra 0.08 is not.
        Sink sink2 = new Sink();
        PlayerData e = player(sink2);
        e.entities.spawn(7, "cow", false, 0.9, 1.4, 1.2, 64.0, 0.5);
        in.forward = 1;
        walk(e, 10);
        for (int i = 0; i < 12; i++) {
            e.entities.get(7).setPosition(s.x + 0.6, 64.0, s.z);
            vanillaMobPush(s.x + 0.6, s.z, 0.45);
            addVz += 0.08;
            tick(e);
        }
        addVx = 0.0;
        addVz = 0.0;
        assertTrue(sink2.count("Simulation/Offset") >= 3, sink2.details.toString());
    }

    // ---- BadPackets/Teleport: cancelled teleport confirms (a public bypass report) -------------

    @Test
    void teleportConfirmedBeforeLaterPingsPasses() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 10);
        int before = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(before, nanos);
        d.onServerTeleport();
        // The ping sent before the teleport may be answered first; the confirm follows.
        d.handlePong(before, nanos + 30_000_000L);
        d.handleTeleportConfirm();
        d.handleFlying(true, s.x, s.y, s.z, true, in.yaw, 0F, s.onGround, nanos);
        walk(d, 10);
        assertEquals(0, sink.count("BadPackets/Teleport"), sink.details.toString());
    }

    @Test
    void pingAnsweredAfterAnUnconfirmedTeleportFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        walk(d, 10);
        d.onServerTeleport();
        // The client keeps moving and answering pings without confirming the teleport.
        walk(d, 5);
        assertEquals(1, sink.count("BadPackets/Teleport"), sink.details.toString());
        d.handleTeleportConfirm();
        walk(d, 5);
        assertEquals(1, sink.count("BadPackets/Teleport"), sink.details.toString());
    }
}
