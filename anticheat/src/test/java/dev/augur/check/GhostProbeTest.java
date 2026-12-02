package dev.augur.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.alert.AlertSink;
import dev.augur.config.AugurConfig;
import dev.augur.config.CheckConfig;
import dev.augur.data.PlayerData;
import dev.augur.data.TransactionTracker;
import dev.augur.probe.GhostProbe;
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
 * Probe/Ghost (0.14.0): an invisible player in front of the client at a coin-chosen mirror spot.
 * Auras and aim assists without an invisibility filter turn to it; a human's camera path does not
 * depend on the coin, so no rotation habit can make the martingale grow.
 */
class GhostProbeTest {
    static final class Sink implements AlertSink {
        int alerts;

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            if (check.name().equals("Probe") && check.type().equals("Ghost") && alert) {
                alerts++;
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

    private static AugurConfig config(int seed, double alpha) {
        return new AugurConfig(false, false, "augur.alerts", "alerts.jsonl", false, "telemetry.jsonl", Map.of(
                "probe-ghost", new CheckConfig("probe-ghost", Map.of("seed", seed, "mode", "always",
                        "spacing-min-ticks", 20, "spacing-max-ticks", 24, "alpha", alpha))));
    }

    private PlayerData player(Sink sink, int seed, double alpha) {
        PlayerData d = new PlayerData(UUID.randomUUID(), "t", null, config(seed, alpha), sink);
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
        /** Next yaw; {@code ghost} is the ghost on the client (null if none), {@code since} ticks since its spawn. */
        float next(float yaw, double[] ghost, int since, PlayerData d, int ghostId);
    }

    /** Plays the probe for {@code ticks} client ticks; returns {rounds, alerts}. */
    private int[] play(PlayerData d, Sink sink, int ticks, Hand hand) {
        float yaw = 0F;
        double[] ghost = null;
        int ghostId = 0;
        int since = -1;
        int rounds = 0;
        for (int t = 0; t < ticks; t++) {
            tick(d, yaw);
            if (!d.testGhosts.isEmpty()) {
                GhostProbe.Spec s = d.testGhosts.remove(0);
                ghost = new double[] {s.x, s.y, s.z};
                ghostId = s.entityId;
                rounds++;
                since = 0;
            } else if (since >= 0) {
                since++;
                if (d.ghostProbe.idle()) {
                    ghost = null;
                    since = -1;
                }
            }
            yaw = hand.next(yaw, ghost, since, d, ghostId);
        }
        return new int[] {rounds, sink.alerts};
    }

    private static float yawTo(double[] p) {
        return (float) MathUtil.yawTowards(p[0] - PX, p[2] - PZ);
    }

    private static float wrap(double d) {
        return (float) dev.augur.probe.DecoyProbe.wrap(d);
    }

    @Test
    void killAuraTurningToTheGhostIsCaught() {
        Sink sink = new Sink();
        PlayerData d = player(sink, 7, 1.0E-6);
        int[] r = play(d, sink, 2400, (yaw, ghost, since, pd, id) -> ghost != null && since >= 1 ? yawTo(ghost) : yaw);
        System.out.println("aura: rounds " + r[0] + " alerts " + r[1]);
        assertTrue(r[1] >= 1, "rounds " + r[0]);
        assertTrue(r[0] <= 110, "rounds " + r[0]);
    }

    @Test
    void auraAttackingWithoutTurningIsCaught() {
        Sink sink = new Sink();
        PlayerData d = player(sink, 8, 1.0E-6);
        int[] r = play(d, sink, 2400, (yaw, ghost, since, pd, id) -> {
            if (ghost != null && since == 1) {
                pd.ghostProbe.onGhostHit(id);
            }
            return yaw;
        });
        assertTrue(r[1] >= 1, "rounds " + r[0]);
    }

    @Test
    void slowAimAssistUnderAHumanHandIsCaught() {
        // 12% of the error per tick toward the ghost, under a hand that keeps moving the mouse.
        Sink sink = new Sink();
        PlayerData d = player(sink, 9, 1.0E-6);
        Random rnd = new Random(3);
        int[] r = play(d, sink, 12000, (yaw, ghost, since, pd, id) -> {
            float y = yaw + (float) (rnd.nextGaussian() * 2.5);
            if (ghost != null && since >= 1) {
                y += 0.12F * wrap(yawTo(ghost) - yaw);
            }
            return y;
        });
        System.out.println("slow assist: rounds " + r[0] + " alerts " + r[1]);
        assertTrue(r[1] >= 1, "rounds " + r[0]);
    }

    @Test
    void humansCannotGrowTheWealthWhateverTheirHabits() {
        // The null holds for any camera path that ignores the ghost: biased turns, sweeps, flicks,
        // standing still. At alpha 0.05 at most about 5% of sessions may ever alarm.
        int sessions = 0;
        int alarms = 0;
        for (int style = 0; style < 5; style++) {
            for (int k = 0; k < 16; k++) {
                Sink sink = new Sink();
                PlayerData d = player(sink, 1000 + style * 100 + k, 0.05);
                Random rnd = new Random(style * 7919L + k);
                final int st = style;
                final float[] state = {0F, 0F};
                int[] r = play(d, sink, 1500, (yaw, ghost, since, pd, id) -> switch (st) {
                    case 0 -> yaw + (float) (rnd.nextGaussian() * 4.0);
                    case 1 -> yaw - 1.5F + (float) (rnd.nextGaussian() * 1.0); // always drifting left
                    case 2 -> {
                        state[0] += 0.08F;
                        yield (float) (Math.sin(state[0]) * 60.0);
                    }
                    case 3 -> rnd.nextInt(40) == 0 ? yaw + (rnd.nextBoolean() ? 70F : -45F) : yaw;
                    default -> yaw;
                });
                sessions++;
                if (r[1] > 0) {
                    alarms++;
                }
                assertTrue(r[0] >= 20, "style " + style + " rounds " + r[0]);
            }
        }
        System.out.println("null: " + alarms + " of " + sessions + " sessions alarmed at alpha 0.05");
        assertTrue(alarms <= 10, alarms + " of " + sessions + " sessions alarmed");
    }

    @Test
    void arcZonesAndSpots() {
        GhostProbe g = new GhostProbe(new CheckConfig("probe-ghost", Map.of("seed", 5, "spacing-min-ticks", 20,
                "spacing-max-ticks", 20)), () -> 4242);
        final GhostProbe.Spec[] sent = new GhostProbe.Spec[1];
        GhostProbe.Sender out = new GhostProbe.Sender() {
            @Override
            public void spawn(GhostProbe.Spec ghost) {
                sent[0] = ghost;
            }

            @Override
            public void remove(GhostProbe.Spec ghost) {
            }
        };
        long tick = 0;
        while (sent[0] == null && tick < 100) {
            g.maybeStart(tick++, true, false, 0.0, 64.0, 0.0, 0F, (x, y, z) -> true, b -> true, () -> 10L, out);
        }
        assertTrue(sent[0] != null);
        // In front of yaw 0 (+z), 35-55 degrees to one side, 2.2-3.2 blocks away.
        double d = Math.hypot(sent[0].x, sent[0].z);
        assertTrue(d >= 2.19 && d <= 3.21, "distance " + d);
        assertTrue(sent[0].z > 0.0);
        double bearing = Math.toDegrees(Math.atan2(-sent[0].x, sent[0].z));
        assertTrue(Math.abs(bearing) >= 34.9 && Math.abs(bearing) <= 55.1, "bearing " + bearing);
        assertTrue(g.isGhost(4242));
        // A quick turn straight past the ghost's zone ends the round on the ghost's side.
        g.onPong(11L, nanos);
        GhostProbe.Round r = g.onMove(0.0, 0.0, (float) (bearing * 1.5));
        assertTrue(r != null);
        assertEquals("zone", r.kind);
        assertEquals(Math.signum(bearing), r.response);
        assertTrue(g.idle());
        // Arc geometry.
        assertTrue(GhostProbe.arcEnters(0.0, 30.0, 40.0, 12.0));
        assertFalse(GhostProbe.arcEnters(0.0, 20.0, 40.0, 12.0));
        assertFalse(GhostProbe.arcEnters(0.0, -60.0, 40.0, 12.0));
        assertTrue(GhostProbe.arcEnters(170.0, 30.0, -160.0, 5.0));
    }
}
