package dev.augur.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.alert.AlertSink;
import dev.augur.config.AugurConfig;
import dev.augur.config.CheckConfig;
import dev.augur.data.PlayerData;
import dev.augur.data.TransactionTracker;
import dev.augur.probe.DecoyProbe;
import dev.augur.sim.TestSupport;
import dev.augur.util.MathUtil;
import dev.augur.world.BlockTable;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Probe/Decoy (0.10.0): a decoy player behind the client's back at a coin-chosen mirror spot. Auras
 * turn to it or attack it at once; a human's turns are independent of the coin, so no rotation
 * habit can make the martingale grow.
 */
class DecoyProbeTest {
    static final class Sink implements AlertSink {
        int alerts;
        int violations;

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            if (check.name().equals("Probe") && check.type().equals("Decoy")) {
                violations++;
                if (alert) {
                    alerts++;
                }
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
    private long nanos = 1_000_000_000L;
    private int pingId;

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

    private static AugurConfig config(int seed) {
        return new AugurConfig(false, false, "augur.alerts", "alerts.jsonl", false, "telemetry.jsonl", Map.of(
                "probe-decoy", new CheckConfig("probe-decoy", Map.of("seed", seed, "mode", "always",
                        "spacing-min-ticks", 20, "spacing-max-ticks", 24))));
    }

    private PlayerData player(Sink sink, int seed) {
        PlayerData d = new PlayerData(UUID.randomUUID(), "t", null, config(seed), sink);
        d.setTestEntityId(1);
        TestSupport.loadFloor(d.world, 1);
        return d;
    }

    private void tick(PlayerData d, float yaw) {
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.handlePong(id, nanos + 1);
        nanos += 50_000_000L;
        d.handleFlying(true, PX, PY, PZ, true, yaw, 0F, true, nanos);
    }

    interface Hand {
        /** Next yaw; {@code decoy} is the decoy shown (null outside a round), {@code sinceAnswer} ticks since the answer. */
        float next(float yaw, double[] decoy, int sinceAnswer, PlayerData d, int decoyId);
    }

    /** Plays the probe for {@code ticks} client ticks; returns {rounds, alerts}. */
    private int[] play(PlayerData d, Sink sink, int ticks, Hand hand) {
        float yaw = 0F;
        double[] decoy = null;
        int decoyId = 0;
        int sinceAnswer = -1;
        int rounds = 0;
        for (int t = 0; t < ticks; t++) {
            tick(d, yaw);
            if (!d.testDecoys.isEmpty()) {
                DecoyProbe.Spec s = d.testDecoys.remove(0);
                decoy = new double[] {s.x, s.y, s.z, s.kind};
                decoyId = s.entityId;
                rounds++;
                // The next tick's ping (sent after the spawn) proves the client processed it.
                sinceAnswer = 0;
            } else if (sinceAnswer >= 0) {
                sinceAnswer++;
                if (sinceAnswer > 4) {
                    decoy = null;
                    sinceAnswer = -1;
                }
            }
            yaw = hand.next(yaw, decoy, sinceAnswer, d, decoyId);
        }
        return new int[] {rounds, sink.alerts};
    }

    private static float yawTo(double[] p) {
        return (float) MathUtil.yawTowards(p[0] - PX, p[2] - PZ);
    }

    @Test
    void killAuraTurningToTheDecoyIsCaught() {
        Sink sink = new Sink();
        PlayerData d = player(sink, 7);
        int[] r = play(d, sink, 2400, (yaw, decoy, since, pd, id) ->
                decoy != null && since == 0 ? yawTo(decoy) : yaw);
        assertTrue(sink.alerts >= 1, "rounds " + r[0]);
        assertTrue(r[0] <= 120, "rounds " + r[0]);
    }

    @Test
    void smoothedAuraTurningPartWayIsCaught() {
        Sink sink = new Sink();
        PlayerData d = player(sink, 8);
        // 40 degrees per tick toward the target (rotation smoothing), plus a little noise.
        Random rnd = new Random(3);
        play(d, sink, 4000, (yaw, decoy, since, pd, id) -> {
            if (decoy == null || since < 0) {
                return yaw + (float) (rnd.nextGaussian() * 2.0);
            }
            float target = yawTo(decoy);
            float delta = (float) MathUtil.wrapDegrees(target - yaw);
            return yaw + Math.max(-40F, Math.min(40F, delta));
        });
        assertTrue(sink.alerts >= 1);
    }

    @Test
    void antiFireballTurningOnlyToFireballsIsCaught() {
        Sink sink = new Sink();
        PlayerData d = player(sink, 12);
        int[] fireballs = new int[1];
        play(d, sink, 6000, (yaw, decoy, since, pd, id) -> {
            if (decoy != null && since == 0 && decoy[3] == DecoyProbe.FIREBALL) {
                fireballs[0]++;
                return yawTo(decoy);
            }
            return yaw;
        });
        assertTrue(fireballs[0] > 0);
        assertTrue(sink.alerts >= 1, "fireball rounds " + fireballs[0]);
    }

    @Test
    void packetAuraAttackingWithoutTurningIsCaught() {
        Sink sink = new Sink();
        PlayerData d = player(sink, 9);
        play(d, sink, 2400, (yaw, decoy, since, pd, id) -> {
            if (decoy != null && since == 0) {
                assertTrue(pd.decoyProbe.isDecoy(id));
                pd.decoyProbe.onDecoyHit(id);
            }
            return yaw;
        });
        assertTrue(sink.alerts >= 1);
    }

    @Test
    void humansTurningAtRandomAreNeverCaught() {
        for (int seed = 1; seed <= 12; seed++) {
            Sink sink = new Sink();
            PlayerData d = player(sink, 100 + seed);
            Random rnd = new Random(seed);
            final int mode = seed % 3;
            // Big random flicks, constant spinning one way, and fast PvP-like turns: all independent
            // of where the decoy is.
            int[] r = play(d, sink, 6000, (yaw, decoy, since, pd, id) -> switch (mode) {
                case 0 -> yaw + (float) (rnd.nextGaussian() * 25.0);
                case 1 -> yaw + 14F;
                default -> rnd.nextInt(6) == 0 ? yaw + (float) ((rnd.nextBoolean() ? 1 : -1) * (60 + rnd.nextInt(120))) : yaw;
            });
            assertEquals(0, sink.alerts, "seed " + seed + " rounds " + r[0]);
            assertTrue(r[0] >= 50, "rounds " + r[0]);
        }
    }

    @Test
    void decoyIdsAreCancelledAfterTheRoundToo() {
        Sink sink = new Sink();
        PlayerData d = player(sink, 11);
        int[] ids = new int[1];
        play(d, sink, 200, (yaw, decoy, since, pd, id) -> {
            if (id != 0) {
                ids[0] = id;
            }
            return yaw;
        });
        assertTrue(ids[0] != 0);
        assertTrue(d.decoyProbe.isDecoy(ids[0]));
        assertTrue(!d.decoyProbe.isDecoy(ids[0] + 12345));
    }
}
