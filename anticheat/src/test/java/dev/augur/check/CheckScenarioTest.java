package dev.augur.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.alert.AlertSink;
import dev.augur.config.AugurConfig;
import dev.augur.data.PlayerData;
import dev.augur.data.TrackedEntity;
import dev.augur.data.TransactionTracker;
import dev.augur.util.MathUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Drives PlayerData with synthetic packet sequences and checks which checks fire. */
class CheckScenarioTest {

    static final class CapturingSink implements AlertSink {
        final List<String> violations = new ArrayList<>();

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            violations.add(check.name() + "/" + check.type() + " " + detailsJson);
        }

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
        }

        @Override
        public boolean telemetryEnabled() {
            return false;
        }

        long count(String prefix) {
            return violations.stream().filter(v -> v.startsWith(prefix)).count();
        }
    }

    private static final int TARGET = 99;
    private long nanos;
    private int pingId;

    private PlayerData newPlayer(CapturingSink sink) {
        PlayerData d = new PlayerData(UUID.randomUUID(), "test", null, AugurConfig.defaults(), sink);
        d.setTestEntityId(1);
        return d;
    }

    /** One server tick + one client tick: ping sent, acknowledged immediately, movement packet. */
    private void tick(PlayerData d, double x, double z, float yaw, float pitch) {
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.handlePong(id, nanos + 1);
        nanos += 50_000_000L;
        d.handleFlying(true, x, 64.0, z, true, yaw, pitch, true, nanos);
    }

    private static float yawAt(double fromX, double fromZ, TrackedEntity t) {
        return (float) MathUtil.yawTowards(t.x() - fromX, t.z() - fromZ);
    }

    @Test
    void reachFlagsOnlyBeyondThreshold() {
        for (double distance : new double[] {2.85, 3.20}) {
            CapturingSink sink = new CapturingSink();
            PlayerData d = newPlayer(sink);
            TrackedEntity t = d.entities.spawnPlayer(TARGET, 0.0, 64.0, distance + 0.3);
            tick(d, 0, 0, 0F, 10F);
            for (int i = 0; i < 20; i++) {
                tick(d, 0, 0, yawAt(0, 0, t), 10F);
                d.handleAttack(TARGET, nanos);
                d.handleSwing(nanos);
            }
            tick(d, 0, 0, 0F, 10F);
            long reach = sink.count("Reach/A");
            if (distance < 3.0) {
                assertEquals(0, reach, sink.violations.toString());
            } else {
                assertTrue(reach >= 15, "expected reach flags, got " + sink.violations);
            }
        }
    }

    @Test
    void scaledTargetsAreJudgedWithTheirScaledHitbox() {
        // 0.12.0: a player scaled to 2x (generic.scale) is 1.2 wide. A hit on its near face 2.9 blocks
        // from the attacker (centre 3.5 away) is legal; with the unscaled 0.6 box (3.2) it read
        // as Reach/A, and the reach guard refused it.
        CapturingSink sink = new CapturingSink();
        PlayerData d = newPlayer(sink);
        TrackedEntity t = d.entities.spawnPlayer(TARGET, 0.0, 64.0, 2.9 + 0.6);
        t.setScale(2.0, d.transactions.sentSeq());
        tick(d, 0, 0, 0F, 10F);
        tick(d, 0, 0, 0F, 10F);
        for (int i = 0; i < 20; i++) {
            tick(d, 0, 0, yawAt(0, 0, t), 2F);
            d.handleAttack(TARGET, nanos);
            d.handleSwing(nanos);
        }
        tick(d, 0, 0, 0F, 10F);
        assertEquals(1.2, t.width, 1.0E-9);
        assertEquals(0, sink.count("Reach/A"), sink.violations.toString());
        assertEquals(0, d.guard.count(dev.augur.guard.Guard.REACH), "reach guard refusals");
        // Back to scale 1: the same hits are 3.2 blocks away.
        t.setScale(1.0, d.transactions.sentSeq());
        tick(d, 0, 0, 0F, 10F);
        tick(d, 0, 0, 0F, 10F);
        for (int i = 0; i < 20; i++) {
            tick(d, 0, 0, yawAt(0, 0, t), 2F);
            d.handleAttack(TARGET, nanos);
            d.handleSwing(nanos);
        }
        tick(d, 0, 0, 0F, 10F);
        assertTrue(sink.count("Reach/A") >= 15, "expected reach flags, got " + sink.violations);
    }

    @Test
    void steeringInputsOutsideVanillaRangeAreRefused() {
        CapturingSink sink = new CapturingSink();
        PlayerData d = newPlayer(sink);
        tick(d, 0, 0, 0F, 10F);
        assertTrue(!d.handleSteer(0.98F, -0.98F), "full keys are vanilla");
        assertTrue(!d.handleSteer(0.294F, 0.0F), "sneak-slowed keys are vanilla");
        assertTrue(d.handleSteer(Float.NaN, 0.0F), "NaN refused");
        assertTrue(d.handleSteer(0.0F, Float.POSITIVE_INFINITY), "infinity refused");
        assertTrue(d.handleSteer(0.0F, 1.0F), "1.0 is never sent (0.98 damping)");
        assertEquals(3, sink.count("BadPackets/Steer"), sink.violations.toString());
    }

    @Test
    void hitsOnAPlayerWhoJustRespawnedAreJudgedOnlyOnceTheClientSawTheRespawn() {
        // Round 11, a real vanilla client: it kept clicking an opponent it had just killed while the
        // server respawned that player (same entity id) 28 blocks away.
        CapturingSink sink = new CapturingSink();
        PlayerData d = newPlayer(sink);
        TrackedEntity t = d.entities.spawnPlayer(TARGET, 0.0, 64.0, 2.5);
        tick(d, 0, 0, 0F, 10F);
        for (int i = 0; i < 5; i++) {
            tick(d, 0, 0, yawAt(0, 0, t), 10F);
            d.handleAttack(TARGET, nanos);
            d.handleSwing(nanos);
        }
        // Death and respawn: the server destroys the body and spawns the same id at the spawn point.
        long seq = d.transactions.sentSeq();
        d.entities.remove(TARGET);
        d.entities.spawnPlayer(TARGET, 0.0, 64.0, -28.0).spawnSeq = seq;
        // The client has not processed that yet (the next ping is still unanswered): its clicks
        // land on the dying body in front of it.
        int pending = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(pending, nanos);
        for (int i = 0; i < 3; i++) {
            nanos += 50_000_000L;
            d.handleFlying(true, 0.0, 64.0, 0.0, true, 0F, 10F, true, nanos);
            d.handleAttack(TARGET, nanos);
            d.handleSwing(nanos);
        }
        assertEquals(0, sink.count("Reach/A"), sink.violations.toString());
        // Once it answered, the respawned player is where the server says: hitting it from 28 blocks
        // is reach again.
        d.handlePong(pending, nanos + 1);
        for (int i = 0; i < 3; i++) {
            tick(d, 0, 0, 180F, 10F);
            d.handleAttack(TARGET, nanos);
            d.handleSwing(nanos);
        }
        assertTrue(sink.count("Reach/A") >= 2, sink.violations.toString());
    }

    @Test
    void velocityReductionIsFlaggedAndFullVelocityIsNot() {
        for (double taken : new double[] {1.0, 0.9}) {
            CapturingSink sink = new CapturingSink();
            PlayerData d = newPlayer(sink);
            double x = 0;
            double z = 0;
            tick(d, x, z, 0F, 0F);
            for (int hit = 0; hit < 6; hit++) {
                d.onSelfVelocity(0.35, 0.0, -0.25);  // horizontal knockback, no vertical
                // Velocity applied on the next client tick: movement = taken * V (no input).
                x += 0.35 * taken;
                z += -0.25 * taken;
                tick(d, x, z, 0F, 0F);
                for (int i = 0; i < 5; i++) {
                    tick(d, x, z, 0F, 0F);
                }
            }
            long flags = sink.count("Velocity/Horizontal");
            if (taken == 1.0) {
                assertEquals(0, flags, sink.violations.toString());
            } else {
                assertEquals(6, flags, sink.violations.toString());
            }
        }
    }

    @Test
    void silentAimSnapBackIsFlagged() {
        CapturingSink sink = new CapturingSink();
        PlayerData d = newPlayer(sink);
        TrackedEntity t = d.entities.spawnPlayer(TARGET, 0.0, 64.0, 3.0);
        float camYaw = 30F;  // visible aim is well off-target
        tick(d, 0, 0, camYaw, 5F);
        for (int i = 0; i < 6; i++) {
            tick(d, 0, 0, camYaw, 5F);
            float spoof = yawAt(0, 0, t);
            tick(d, 0, 0, spoof, 12F);            // single-tick spoof towards the target
            d.handleAttack(TARGET, nanos);
            d.handleSwing(nanos);
            tick(d, 0, 0, camYaw, 5F);            // snap back
        }
        assertTrue(sink.count("Aim/Snap") >= 5, sink.violations.toString());
    }

    @Test
    void humanLikeFlickIsNotSnapBack() {
        CapturingSink sink = new CapturingSink();
        PlayerData d = newPlayer(sink);
        TrackedEntity t = d.entities.spawnPlayer(TARGET, 0.0, 64.0, 3.0);
        tick(d, 0, 0, 40F, 5F);
        for (int i = 0; i < 6; i++) {
            float onTarget = yawAt(0, 0, t);
            tick(d, 0, 0, 40F, 5F);
            tick(d, 0, 0, onTarget + 3F, 6F);     // flick with overshoot
            d.handleAttack(TARGET, nanos);
            tick(d, 0, 0, onTarget + 1F, 6F);     // settle, no reversal
            tick(d, 0, 0, 40F, 5F);
        }
        assertEquals(0, sink.count("Aim/Snap"), sink.violations.toString());
    }

    /**
     * A target strafes with random reversals 3 blocks away. One tracker reacts to the target with
     * a 4-tick visuomotor delay (human), the other recomputes from the current position each tick
     * (aim assist). Both are mouse-noisy; only the immediate responder should be flagged.
     */
    @Test
    void aimSmoothSeparatesImmediateFromDelayedResponse() {
        for (boolean assisted : new boolean[] {false, true}) {
            Random rng = new Random(assisted ? 21 : 22);
            CapturingSink sink = new CapturingSink();
            PlayerData d = newPlayer(sink);
            TrackedEntity t = d.entities.spawnPlayer(TARGET, 0.0, 64.0, 3.0);
            double tx = 0.0;
            double dir = 1.0;
            int timer = 10;
            double[] seen = new double[64];
            float yaw = 0F;
            tick(d, 0, 0, yaw, 0F);
            for (int i = 0; i < 1400; i++) {
                if (--timer <= 0) {
                    dir = -dir;
                    timer = 6 + rng.nextInt(20);
                }
                tx += dir * 0.22;
                if (Math.abs(tx) > 2.5) {
                    dir = -Math.signum(tx);
                }
                t.setPosition(tx, 64.0, 3.0);
                seen[i % 64] = tx;
                double perceivedX = assisted ? tx : seen[Math.floorMod(i - 4, 64)];
                double desired = MathUtil.yawTowards(perceivedX, 3.0);
                double gain = assisted ? 0.6 : 0.5;
                double delta = gain * MathUtil.wrapDegrees(desired - yaw) + rng.nextGaussian() * 0.4;
                yaw = (float) (yaw + Math.round(delta / 0.15) * 0.15);
                tick(d, 0, 0, yaw, 0F);
                if (i % 8 == 0) {
                    d.handleAttack(TARGET, nanos);
                }
            }
            long flags = sink.count("Aim/Smooth");
            if (assisted) {
                assertTrue(flags >= 2, "assisted tracking should be flagged: " + sink.violations);
            } else {
                assertEquals(0, flags, "delayed (human) tracking must not be flagged: " + sink.violations);
            }
        }
    }

    @Test
    void uniformAutoclickerFlaggedHumanClickingNot() {
        Random rng = new Random(11);
        // Autoclicker: uniform 11-14 CPS, processed on tick boundaries.
        CapturingSink bot = new CapturingSink();
        PlayerData d = newPlayer(bot);
        tick(d, 0, 0, 0F, 0F);
        double next = 0;
        // 400 clicks of stationary tempo are needed before a consistent window counts (~33 s).
        for (int ms = 0; ms < 45_000; ms += 50) {
            tick(d, 0, 0, 0F, 0F);
            while (next <= ms) {
                d.handleSwing(nanos);
                next += 1000.0 / (11.0 + rng.nextDouble() * 3.0);
            }
        }
        assertTrue(bot.count("AutoClicker") >= 1, bot.violations.toString());

        // Human: log-normal intervals around ~10.5 CPS with occasional hesitations and double clicks.
        CapturingSink human = new CapturingSink();
        PlayerData h = newPlayer(human);
        tick(h, 0, 0, 0F, 0F);
        next = 0;
        for (int ms = 0; ms < 30_000; ms += 50) {
            tick(h, 0, 0, 0F, 0F);
            while (next <= ms) {
                h.handleSwing(nanos);
                double interval = 95.0 * Math.exp(0.25 * rng.nextGaussian());
                double r = rng.nextDouble();
                if (r < 0.06) {
                    interval += 120 + rng.nextDouble() * 150;   // hesitation
                } else if (r < 0.10) {
                    interval = 15 + rng.nextDouble() * 25;      // double click
                }
                next += interval;
            }
        }
        assertEquals(0, human.count("AutoClicker"), human.violations.toString());
    }

    @Test
    void regularHumanClickingIsNotFlagged() {
        // Recorded players click with only 5-16% spread and no double clicks; at 12 CPS that fills
        // the same two tick counts as a uniform clicker. Their tempo differs between combos.
        Random rng = new Random(29);
        CapturingSink human = new CapturingSink();
        PlayerData h = newPlayer(human);
        tick(h, 0, 0, 0F, 0F);
        double next = 0;
        double comboEnd = 0;
        double tempo = 80;
        for (int ms = 0; ms < 180_000; ms += 50) {
            tick(h, 0, 0, 0F, 0F);
            while (next <= ms) {
                h.handleSwing(nanos);
                if (next >= comboEnd) {
                    tempo = 1000.0 / (10.5 + rng.nextDouble() * 3.0);
                    comboEnd = next + 5_000 + rng.nextDouble() * 5_000;
                    next += 600 + rng.nextDouble() * 400; // short break between combos
                }
                next += tempo * (1.0 + 0.08 * rng.nextGaussian());
            }
        }
        assertEquals(0, human.count("AutoClicker"), human.violations.toString());
    }
}
