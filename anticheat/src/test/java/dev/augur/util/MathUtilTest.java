package dev.augur.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MathUtilTest {

    @Test
    void sensitivityStepRoundTrips() {
        for (double sens = 0.0; sens <= 1.0; sens += 0.05) {
            double step = MathUtil.stepForSensitivity(sens);
            assertEquals(sens, MathUtil.sensitivityForStep(step), 1.0E-9);
        }
        // 100% in the options menu is 0.5 -> f = 0.5 -> 0.125 * 8 * 0.15 = 0.15 degrees per count.
        assertEquals(0.15, MathUtil.stepForSensitivity(0.5), 1.0E-12);
        assertEquals(0.0096, MathUtil.MIN_SENSITIVITY_STEP, 1.0E-12);
        assertEquals(0.6144, MathUtil.MAX_SENSITIVITY_STEP, 1.0E-12);
    }

    @Test
    void wrapDegreesStaysInRange() {
        assertEquals(0.0, MathUtil.wrapDegrees(360.0), 1.0E-12);
        assertEquals(-170.0, MathUtil.wrapDegrees(190.0), 1.0E-12);
        assertEquals(170.0, MathUtil.wrapDegrees(-190.0), 1.0E-12);
        assertEquals(-180.0, MathUtil.wrapDegrees(180.0), 1.0E-12);
        assertEquals(10.0, MathUtil.wrapDegrees(3610.0), 1.0E-9);
    }

    @Test
    void gcdRecoversCommonStepDespiteNoise() {
        double step = 0.15;
        double a = 37 * step + 3.0E-6;
        double b = 22 * step - 2.0E-6;
        assertEquals(step, MathUtil.gcd(a, b, 2.0E-4), step * 2.0E-3);
        // Non-coprime multiples give the shared multiple.
        assertEquals(2 * step, MathUtil.gcd(8 * step, 6 * step, 2.0E-4), 1.0E-4);
    }

    @Test
    void gridResidualMeasuresDistanceToNearestMultiple() {
        assertEquals(0.0, MathUtil.gridResidual(0.45, 0.15), 1.0E-12);
        assertEquals(0.05, MathUtil.gridResidual(0.50, 0.15), 1.0E-12);
        assertEquals(0.02, MathUtil.gridResidual(-0.32, 0.15), 1.0E-12);
    }

    @Test
    void yawPitchTowardsMatchesLookVector() {
        Vec3 look = new Vec3();
        double[][] dirs = {{1, 0, 0}, {0, 0, 1}, {-1, 0, 0}, {0, 0, -1}, {1, 1, 1}, {-2, -1, 3}};
        for (double[] d : dirs) {
            double yaw = MathUtil.yawTowards(d[0], d[2]);
            double pitch = MathUtil.pitchTowards(d[0], d[1], d[2]);
            MathUtil.lookVector(yaw, pitch, look);
            double len = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]);
            assertEquals(d[0] / len, look.x, 1.0E-9);
            assertEquals(d[1] / len, look.y, 1.0E-9);
            assertEquals(d[2] / len, look.z, 1.0E-9);
            assertEquals(0.0, MathUtil.angleTo(yaw, pitch, 0, 0, 0, d[0], d[1], d[2]), 1.0E-5);
        }
        // Vanilla: yaw 0 faces +Z, yaw 90 faces -X, positive pitch looks down.
        MathUtil.lookVector(0.0, 0.0, look);
        assertEquals(1.0, look.z, 1.0E-12);
        MathUtil.lookVector(90.0, 0.0, look);
        assertEquals(-1.0, look.x, 1.0E-12);
        MathUtil.lookVector(0.0, 90.0, look);
        assertEquals(-1.0, look.y, 1.0E-12);
    }

    @Test
    void angleToMeasuresOffset() {
        double angle = MathUtil.angleTo(0.0, 0.0, 0, 0, 0, 1, 0, 1);
        assertTrue(Math.abs(angle - 45.0) < 1.0E-9);
    }
}
