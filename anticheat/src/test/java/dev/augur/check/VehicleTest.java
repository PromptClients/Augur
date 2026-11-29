package dev.augur.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.alert.AlertSink;
import dev.augur.config.AugurConfig;
import dev.augur.data.PlayerData;
import dev.augur.sim.TestSupport;
import dev.augur.world.BlockTable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Vehicle/Speed and Vehicle/Fly against a horse moved the way the rider's client moves it
 * ({@code LivingEntity.tickMovement} then {@code travelControlled}: the client's 0.98 for a mob it
 * controls, the jump on the first ground tick after START_RIDING_JUMP, ground acceleration
 * {@code speed * 0.216 / slip^3} and friction {@code slip * 0.91}, air acceleration
 * {@code speed * 0.1} and friction 0.91, gravity 0.08 with 0.98 drag) on a flat floor at y = 64.
 */
class VehicleTest {
    static final class Sink implements AlertSink {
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

        long count(String key) {
            return violations.stream().filter(v -> v.startsWith(key + " ")).count();
        }
    }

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

    /** A vanilla horse: speed 0.3, jump strength 0.9. */
    private static final class Horse {
        double x = 0.5;
        double y = 64.0;
        double z = 0.5;
        double vx;
        double vy;
        double vz;
        boolean onGround = true;
        float yaw;
        int jumpPower = -1;
        /** Extra horizontal speed per tick along the facing (a speed cheat). */
        double boost;
        /** Holds the height in the air (a fly cheat). */
        boolean hover;

        void tick(PlayerData d) {
            vx *= 0.98;
            vy *= 0.98;
            vz *= 0.98;
            double fx = -Math.sin(Math.toRadians(yaw));
            double fz = Math.cos(Math.toRadians(yaw));
            if (onGround && jumpPower >= 0) {
                double strength = jumpPower >= 90 ? 1.0 : 0.4F + 0.4F * jumpPower / 90.0F;
                vy = 0.9 * strength;
                vx += 0.4 * fx * strength;
                vz += 0.4 * fz * strength;
                jumpPower = -1;
            }
            float slip = 0.6F;
            float f = onGround ? slip * 0.91F : 0.91F;
            float accel = onGround ? 0.3F * (0.21600002F / (slip * slip * slip)) : 0.3F * 0.1F;
            vx += fx * accel + fx * boost;
            vz += fz * accel + fz * boost;
            x += vx;
            z += vz;
            if (hover && !onGround) {
                vy = 0.0;
            }
            if (y + vy <= 64.0) {
                y = 64.0;
                vy = 0.0;
                onGround = true;
            } else {
                y += vy;
                onGround = false;
            }
            vy = (vy - 0.08) * 0.98F;
            vx *= f;
            vz *= f;
            if (z > 30.0) {
                yaw = 180.0F;
            } else if (z < -25.0) {
                yaw = 0.0F;
            }
            d.handleVehicleMove(x, y, z);
        }
    }

    private PlayerData rider(Sink sink) {
        PlayerData d = new PlayerData(UUID.randomUUID(), "t", null, AugurConfig.defaults(), sink);
        d.setTestEntityId(1);
        TestSupport.loadFloor(d.world, 1);
        d.setTestVehicle(50, "horse");
        d.setVehicleState(50, 0.3, 0.9, 0, 1.0, false);
        return d;
    }

    @Test
    void vanillaHorseRidingAndJumpingPasses() {
        Sink sink = new Sink();
        PlayerData d = rider(sink);
        Horse h = new Horse();
        for (int t = 0; t < 600; t++) {
            if (t % 40 == 20) {
                // The rider releases the jump bar during its tick, after the mount moved.
                int power = (t / 40) % 3 == 0 ? 0 : (t / 40) % 3 == 1 ? 50 : 100;
                d.handleRidingJump(power);
                h.tick(d);
                h.jumpPower = power;
            } else {
                h.tick(d);
            }
        }
        assertEquals(0, sink.violations.size(), sink.violations.toString());
    }

    @Test
    void mountSpeedFlags() {
        Sink sink = new Sink();
        PlayerData d = rider(sink);
        Horse h = new Horse();
        h.boost = 0.05;
        for (int t = 0; t < 200; t++) {
            if (t % 40 == 20) {
                d.handleRidingJump(100);
                h.tick(d);
                h.jumpPower = 100;
            } else {
                h.tick(d);
            }
        }
        assertTrue(sink.count("Vehicle/Speed") >= 10, sink.violations.toString());
    }

    @Test
    void jumpWithoutTheRidingJumpPacketAndHoverFlag() {
        Sink sink = new Sink();
        PlayerData d = rider(sink);
        Horse h = new Horse();
        for (int t = 0; t < 100; t++) {
            if (t == 30) {
                h.jumpPower = 100;  // jumps, but never sent START_RIDING_JUMP
            }
            if (t == 60) {
                d.handleRidingJump(100);
                h.jumpPower = 100;
                h.hover = true;     // then hangs in the air
            }
            h.tick(d);
        }
        assertTrue(sink.violations.stream().anyMatch(v -> v.startsWith("Vehicle/Fly") && v.contains("\"bound\":\"ground\"")),
                sink.violations.toString());
        assertTrue(sink.violations.stream().anyMatch(v -> v.startsWith("Vehicle/Fly") && v.contains("\"bound\":\"gravity\"")),
                sink.violations.toString());
    }
}
