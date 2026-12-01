package dev.augur.check;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.alert.AlertSink;
import dev.augur.config.AugurConfig;
import dev.augur.config.CheckConfig;
import dev.augur.data.PlayerData;
import dev.augur.data.TransactionTracker;
import dev.augur.probe.DecoyProbe;
import dev.augur.sim.TestSupport;
import dev.augur.world.BlockTable;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Probe/Lag (0.11.0): a decoy shown near (inside fake-lag ranges) or far by a coin. A client that
 * holds everything it sends while an enemy is within 5 blocks answers late after near decoys only;
 * a client on a bad network answers late at random, whatever the coin said.
 */
class LagProbeTest {
    static final class Sink implements AlertSink {
        int lagAlerts;
        int decoyAlerts;

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            if (alert && check.name().equals("Probe") && check.type().equals("Lag")) {
                lagAlerts++;
            }
            if (alert && check.name().equals("Probe") && check.type().equals("Decoy")) {
                decoyAlerts++;
            }
        }

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
        }

        @Override
        public boolean telemetryEnabled() {
            return false;
        }
    }

    private static final double PX = 0.5;
    private static final double PY = 64.0;
    private static final double PZ = 0.5;
    private BlockTable previous;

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

    private static AugurConfig config(int seed, double alpha) {
        return new AugurConfig(false, false, "augur.alerts", "alerts.jsonl", false, "telemetry.jsonl", Map.of(
                "probe-decoy", new CheckConfig("probe-decoy", Map.of("seed", seed, "mode", "always",
                        "spacing-min-ticks", 20, "spacing-max-ticks", 24)),
                "probe-lag", new CheckConfig("probe-lag", Map.of("alpha", alpha))));
    }

    /** How a client delays what it sends: returns the time until which it holds everything. */
    interface Network {
        long holdUntil(long now, DecoyProbe.Spec visibleDecoy, Random rnd, long currentHold);
    }

    /**
     * Plays {@code ticks} client ticks: the server pings every tick; the client answers and moves
     * every tick, but while holding, its packets queue and are released together at the end.
     */
    private int[] play(int seed, double alpha, int ticks, Network net) {
        Sink sink = new Sink();
        PlayerData d = new PlayerData(UUID.randomUUID(), "t", null, config(seed, alpha), sink);
        d.setTestEntityId(1);
        TestSupport.loadFloor(d.world, 1);
        Random rnd = new Random(seed * 31L + 7);
        long nanos = 1_000_000_000L;
        int pingId = 0;
        long hold = 0L;
        DecoyProbe.Spec shown = null;
        DecoyProbe.Spec pending = null;
        long baseOneWay = 25_000_000L;
        // Outgoing queue: pong ids (positive) and movement packets (0).
        ArrayDeque<long[]> out = new ArrayDeque<>();
        int rounds = 0;
        int shownTicks = 0;
        for (int t = 0; t < ticks; t++) {
            // The server's per-tick ping; the client processes it (and any decoy spawned before it).
            int id = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(id, nanos);
            if (pending != null) {
                shown = pending;
                pending = null;
            }
            long arrive = nanos + 2 * baseOneWay + (long) (rnd.nextGaussian() * 2_000_000L);
            hold = net.holdUntil(arrive, shown, rnd, hold);
            out.add(new long[] {id, arrive});
            out.add(new long[] {0, arrive + 1});
            // Deliver everything not held, in order.
            while (!out.isEmpty()) {
                long[] p = out.peek();
                long at = Math.max(p[1], hold);
                if (at > nanos + 50_000_000L) {
                    break;
                }
                out.poll();
                if (p[0] != 0) {
                    d.handlePong((int) p[0], at);
                } else {
                    d.handleFlying(true, PX, PY, PZ, true, 0F, 0F, true, at);
                }
            }
            if (!d.testDecoys.isEmpty()) {
                pending = d.testDecoys.remove(0);
                shownTicks = 0;
                rounds++;
            }
            if (shown != null && ++shownTicks > 14) {
                shown = null;
            }
            nanos += 50_000_000L;
        }
        // Rounds whose decoy is gone are over: count shown decoys by removal.
        return new int[] {rounds, sink.lagAlerts, sink.decoyAlerts};
    }

    private static double dist(DecoyProbe.Spec s) {
        return Math.hypot(s.x - PX, s.z - PZ);
    }

    /** A fake lag that holds 300-600 ms whenever a decoy (an enemy) is within 5 blocks. */
    private static final Network FAKE_LAG = (now, decoy, rnd, hold) -> {
        if (decoy != null && decoy.kind == DecoyProbe.PLAYER && dist(decoy) <= 5.0 && hold <= now) {
            return now + 300_000_000L + rnd.nextInt(300_000_000);
        }
        return hold;
    };

    /** A bad network: a 200-900 ms stall on 3% of ticks, whatever is on screen. */
    private static final Network SPIKY = (now, decoy, rnd, hold) -> {
        if (hold <= now && rnd.nextDouble() < 0.03) {
            return now + 200_000_000L + rnd.nextInt(700_000_000);
        }
        return hold;
    };

    @Test
    void fakeLagHoldingNearEnemiesIsCaught() {
        int[] r = play(5, 1.0E-6, 8000, FAKE_LAG);
        assertTrue(r[1] >= 1, "lag alerts " + r[1] + " after " + r[0] + " rounds");
    }

    @Test
    void badNetworksAreNotCaught() {
        for (int seed = 1; seed <= 6; seed++) {
            int[] r = play(200 + seed, 1.0E-6, 8000, SPIKY);
            assertTrue(r[1] == 0, "seed " + seed + ": lag alerts " + r[1] + " after " + r[0] + " rounds");
        }
    }

    /** With alpha 0.05 the false-alarm rate over many sessions stays at or below 0.05 (Ville). */
    @Test
    void falseAlarmRateRespectsAlpha() {
        int sessions = 120;
        int alarmed = 0;
        for (int seed = 1; seed <= sessions; seed++) {
            int[] r = play(1000 + seed, 0.05, 3000, SPIKY);
            if (r[1] > 0) {
                alarmed++;
            }
        }
        assertTrue(alarmed <= Math.ceil(0.05 * sessions * 1.8), "alarmed sessions " + alarmed + " of " + sessions);
    }
}
