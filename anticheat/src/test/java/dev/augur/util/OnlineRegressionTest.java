package dev.augur.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class OnlineRegressionTest {

    @Test
    void recoversCoefficientsAndStandardErrors() {
        Random rng = new Random(5);
        OnlineRegression reg = new OnlineRegression(4, 1.0, 1.0E-9);
        double[] x = new double[4];
        int n = 20_000;
        for (int i = 0; i < n; i++) {
            x[0] = rng.nextGaussian();
            x[1] = rng.nextGaussian();
            x[2] = 0.5 * x[0] + rng.nextGaussian();   // correlated regressor
            x[3] = 1.0;
            double y = 0.7 * x[0] - 0.3 * x[1] + 0.2 * x[2] + 1.5 + 0.5 * rng.nextGaussian();
            reg.add(x, y);
        }
        assertTrue(reg.solve());
        assertEquals(0.7, reg.coefficient(0), 0.02);
        assertEquals(-0.3, reg.coefficient(1), 0.02);
        assertEquals(0.2, reg.coefficient(2), 0.02);
        assertEquals(1.5, reg.coefficient(3), 0.02);
        assertEquals(0.25, reg.residualVariance(), 0.01);
        // SE of a single coefficient ~ sigma / sqrt(n * var(x)) with var(x0 | x2) reducing precision.
        double se = reg.standardErrorOfSum(1, 1);
        assertEquals(0.5 / Math.sqrt(n), se, 0.001);
        assertTrue(reg.standardErrorOfSum(0, 1) > 0.0);
    }

    @Test
    void forgettingTracksAChange() {
        Random rng = new Random(6);
        OnlineRegression reg = new OnlineRegression(2, 1.0 - 1.0 / 200, 1.0E-9);
        double[] x = new double[2];
        for (int i = 0; i < 3000; i++) {
            x[0] = rng.nextGaussian();
            x[1] = 1.0;
            double slope = i < 1500 ? 1.0 : -2.0;
            reg.add(x, slope * x[0] + 0.1 * rng.nextGaussian());
        }
        assertTrue(reg.solve());
        assertEquals(-2.0, reg.coefficient(0), 0.05);
        assertEquals(200.0, reg.weight(), 1.0);
    }
}
