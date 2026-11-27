package dev.augur.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class SensitivityEstimatorTest {

    /** Reproduces vanilla MouseHandler.turnPlayer + Entity.turn float arithmetic for one frame. */
    static float turn(float angle, double counts, double sensitivity) {
        double f = sensitivity * 0.6 + 0.2;
        double d4 = f * f * f * 8.0;
        float delta = (float) (counts * d4) * 0.15F;
        return angle + delta;
    }

    @Test
    void recoversSensitivityFromVanillaMouseInput() {
        Random rng = new Random(42);
        for (double sens : new double[] {0.12, 0.35, 0.5, 0.73, 0.95}) {
            SensitivityEstimator est = new SensitivityEstimator(100);
            float pitch = 10.0F;
            for (int tick = 0; tick < 100; tick++) {
                float before = pitch;
                int frames = 2 + rng.nextInt(6);
                for (int frame = 0; frame < frames; frame++) {
                    double counts = Math.round(rng.nextGaussian() * 6.0);
                    pitch = Math.max(-89.0F, Math.min(89.0F, turn(pitch, counts, sens)));
                }
                est.add(Math.abs((double) pitch - (double) before));
            }
            assertTrue(est.evaluate(50));
            double expected = MathUtil.stepForSensitivity(sens);
            assertEquals(expected, est.step(), expected * 0.01, "step for sens " + sens);
            assertEquals(sens, est.sensitivity(), 0.01, "sensitivity " + sens);
            assertTrue(est.onGridFraction() > 0.95, "on-grid " + est.onGridFraction());
            assertTrue(est.isConfident());
        }
    }

    @Test
    void trigonometricRotationsAreOffGrid() {
        Random rng = new Random(7);
        SensitivityEstimator est = new SensitivityEstimator(100);
        double pitch = 5.0;
        for (int i = 0; i < 100; i++) {
            // Aimbot-style: exact angle to a moving target, cast to float like a packet.
            double next = 5.0 + 8.0 * Math.sin(i * 0.37) + rng.nextDouble();
            float a = (float) pitch;
            float b = (float) next;
            est.add(Math.abs((double) b - (double) a));
            pitch = next;
        }
        assertTrue(est.evaluate(50));
        assertTrue(est.onGridFraction() < 0.3, "on-grid " + est.onGridFraction());
        assertFalse(est.isConfident());
    }

    @Test
    void notEnoughSamples() {
        SensitivityEstimator est = new SensitivityEstimator(100);
        est.add(0.3);
        assertFalse(est.evaluate(10));
    }
}
