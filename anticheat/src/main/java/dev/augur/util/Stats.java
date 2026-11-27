package dev.augur.util;

import java.util.Arrays;

/**
 * Descriptive statistics over the first {@code n} elements of primitive arrays. Nothing here
 * allocates; methods that need ordering take a caller-owned scratch array.
 */
public final class Stats {

    private Stats() {
    }

    public static double mean(double[] a, int n) {
        if (n <= 0) {
            return Double.NaN;
        }
        double sum = 0.0;
        for (int i = 0; i < n; i++) {
            sum += a[i];
        }
        return sum / n;
    }

    /** Population variance. */
    public static double variance(double[] a, int n) {
        if (n <= 0) {
            return Double.NaN;
        }
        double m = mean(a, n);
        double sum = 0.0;
        for (int i = 0; i < n; i++) {
            double d = a[i] - m;
            sum += d * d;
        }
        return sum / n;
    }

    public static double stdDev(double[] a, int n) {
        return Math.sqrt(variance(a, n));
    }

    /** Population skewness g1 = m3 / m2^1.5. NaN when the variance is zero. */
    public static double skewness(double[] a, int n) {
        if (n < 3) {
            return Double.NaN;
        }
        double m = mean(a, n);
        double m2 = 0.0;
        double m3 = 0.0;
        for (int i = 0; i < n; i++) {
            double d = a[i] - m;
            double d2 = d * d;
            m2 += d2;
            m3 += d2 * d;
        }
        m2 /= n;
        m3 /= n;
        if (m2 <= 1.0E-15) {
            return Double.NaN;
        }
        return m3 / Math.pow(m2, 1.5);
    }

    /** Population excess kurtosis g2 = m4 / m2^2 - 3. NaN when the variance is zero. */
    public static double excessKurtosis(double[] a, int n) {
        if (n < 4) {
            return Double.NaN;
        }
        double m = mean(a, n);
        double m2 = 0.0;
        double m4 = 0.0;
        for (int i = 0; i < n; i++) {
            double d = a[i] - m;
            double d2 = d * d;
            m2 += d2;
            m4 += d2 * d2;
        }
        m2 /= n;
        m4 /= n;
        if (m2 <= 1.0E-15) {
            return Double.NaN;
        }
        return m4 / (m2 * m2) - 3.0;
    }

    /** Median; copies into {@code scratch} (length >= n) and sorts it there. */
    public static double median(double[] a, int n, double[] scratch) {
        if (n <= 0) {
            return Double.NaN;
        }
        System.arraycopy(a, 0, scratch, 0, n);
        Arrays.sort(scratch, 0, n);
        if ((n & 1) == 1) {
            return scratch[n / 2];
        }
        return (scratch[n / 2 - 1] + scratch[n / 2]) * 0.5;
    }

    /** Pearson correlation. Returns 0 when either series has no variance. */
    public static double pearson(double[] x, double[] y, int n) {
        return crossCorrelation(x, y, n, 0);
    }

    /**
     * Normalised cross-correlation {@code corr(x[t], y[t - lag])} over the overlapping region.
     * A positive lag means {@code x} responds to {@code y} {@code lag} samples later.
     */
    public static double crossCorrelation(double[] x, double[] y, int n, int lag) {
        int start = Math.max(0, lag);
        int end = Math.min(n, n + lag);
        int count = end - start;
        if (count < 3) {
            return 0.0;
        }
        double mx = 0.0;
        double my = 0.0;
        for (int t = start; t < end; t++) {
            mx += x[t];
            my += y[t - lag];
        }
        mx /= count;
        my /= count;
        double sxy = 0.0;
        double sxx = 0.0;
        double syy = 0.0;
        for (int t = start; t < end; t++) {
            double dx = x[t] - mx;
            double dy = y[t - lag] - my;
            sxy += dx * dy;
            sxx += dx * dx;
            syy += dy * dy;
        }
        if (sxx <= 1.0E-15 || syy <= 1.0E-15) {
            return 0.0;
        }
        return sxy / Math.sqrt(sxx * syy);
    }

    /**
     * Shannon entropy (bits) of the values after binning to {@code binWidth}. Uses {@code scratch}
     * for sorting.
     */
    public static double binnedEntropy(double[] a, int n, double binWidth, double[] scratch) {
        if (n <= 0) {
            return 0.0;
        }
        for (int i = 0; i < n; i++) {
            scratch[i] = Math.floor(a[i] / binWidth);
        }
        Arrays.sort(scratch, 0, n);
        double entropy = 0.0;
        int run = 1;
        for (int i = 1; i <= n; i++) {
            if (i < n && scratch[i] == scratch[i - 1]) {
                run++;
            } else {
                double p = (double) run / n;
                entropy -= p * (Math.log(p) / Math.log(2.0));
                run = 1;
            }
        }
        return entropy;
    }

    /** Mean of absolute values. */
    public static double meanAbs(double[] a, int n) {
        if (n <= 0) {
            return Double.NaN;
        }
        double sum = 0.0;
        for (int i = 0; i < n; i++) {
            sum += Math.abs(a[i]);
        }
        return sum / n;
    }

    /** Counts values strictly greater than {@code threshold}. */
    public static int countAbove(double[] a, int n, double threshold) {
        int c = 0;
        for (int i = 0; i < n; i++) {
            if (a[i] > threshold) {
                c++;
            }
        }
        return c;
    }

    /** Counts values strictly below {@code threshold}. */
    public static int countBelow(double[] a, int n, double threshold) {
        int c = 0;
        for (int i = 0; i < n; i++) {
            if (a[i] < threshold) {
                c++;
            }
        }
        return c;
    }
}
