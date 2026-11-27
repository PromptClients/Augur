package dev.augur.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class StatsTest {
    private static final int N = 200_000;

    @Test
    void basicMoments() {
        double[] a = {2, 4, 4, 4, 5, 5, 7, 9};
        assertEquals(5.0, Stats.mean(a, a.length), 1.0E-12);
        assertEquals(4.0, Stats.variance(a, a.length), 1.0E-12);
        assertEquals(2.0, Stats.stdDev(a, a.length), 1.0E-12);
        assertEquals(4.5, Stats.median(a, a.length, new double[a.length]), 1.0E-12);
    }

    @Test
    void uniformIsPlatykurtic() {
        Random rng = new Random(1);
        double[] a = new double[N];
        for (int i = 0; i < N; i++) {
            a[i] = rng.nextDouble();
        }
        assertEquals(0.0, Stats.skewness(a, N), 0.02);
        assertEquals(-1.2, Stats.excessKurtosis(a, N), 0.03);
    }

    @Test
    void normalIsMesokurtic() {
        Random rng = new Random(2);
        double[] a = new double[N];
        for (int i = 0; i < N; i++) {
            a[i] = rng.nextGaussian();
        }
        assertEquals(0.0, Stats.skewness(a, N), 0.02);
        assertEquals(0.0, Stats.excessKurtosis(a, N), 0.05);
    }

    @Test
    void exponentialIsSkewedAndHeavyTailed() {
        Random rng = new Random(3);
        double[] a = new double[N];
        for (int i = 0; i < N; i++) {
            a[i] = -Math.log(1.0 - rng.nextDouble());
        }
        assertEquals(2.0, Stats.skewness(a, N), 0.1);
        assertEquals(6.0, Stats.excessKurtosis(a, N), 0.6);
    }

    @Test
    void degenerateSeriesHaveUndefinedShape() {
        double[] a = {3, 3, 3, 3, 3};
        assertTrue(Double.isNaN(Stats.skewness(a, a.length)));
        assertTrue(Double.isNaN(Stats.excessKurtosis(a, a.length)));
    }

    @Test
    void crossCorrelationFindsLag() {
        Random rng = new Random(4);
        int n = 400;
        int delay = 4;
        double[] driver = new double[n];
        double[] response = new double[n];
        for (int i = 0; i < n; i++) {
            driver[i] = rng.nextGaussian();
        }
        for (int i = 0; i < n; i++) {
            response[i] = (i >= delay ? driver[i - delay] : 0.0) + 0.3 * rng.nextGaussian();
        }
        int bestLag = 0;
        double best = -2.0;
        for (int lag = -3; lag <= 10; lag++) {
            double c = Stats.crossCorrelation(response, driver, n, lag);
            if (c > best) {
                best = c;
                bestLag = lag;
            }
        }
        assertEquals(delay, bestLag);
        assertTrue(best > 0.9);
        assertEquals(1.0, Stats.pearson(driver, driver, n), 1.0E-12);
    }

    @Test
    void entropy() {
        double[] a = {0, 0, 1, 1, 2, 2, 3, 3};
        assertEquals(2.0, Stats.binnedEntropy(a, a.length, 1.0, new double[a.length]), 1.0E-12);
        double[] b = {5, 5, 5, 5};
        assertEquals(0.0, Stats.binnedEntropy(b, b.length, 1.0, new double[b.length]), 1.0E-12);
    }
}
