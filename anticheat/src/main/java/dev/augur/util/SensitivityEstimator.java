package dev.augur.util;

import java.util.Arrays;

/**
 * Recovers the client's mouse-sensitivity grid step from observed pitch deltas.
 *
 * <p>Pairwise tolerant GCDs of real mouse-driven deltas collapse onto the grid step (two random
 * integers are coprime ~61% of the time), so the densest GCD cluster is the step. Rotations
 * produced by trigonometry (aimbots, silent aim without a "GCD fix") have no common divisor and
 * leave most deltas off any plausible grid.</p>
 *
 * <p>Pitch is used rather than yaw because pitch is clamped to [-90, 90], keeping float ULP (and
 * therefore rounding noise) below ~8e-6 degrees, whereas yaw is unbounded.</p>
 */
public final class SensitivityEstimator {

    /** Euclid stops once the remainder is below this (absorbs per-frame float rounding). */
    public static final double GCD_EPSILON = 2.0E-4;
    /** Max distance from the grid, in degrees, for a delta to count as on-grid. */
    public static final double GRID_TOLERANCE = 2.5E-4;

    private final double[] samples;
    private final double[] gcds;
    private final double[] scratch;
    private int head;
    private int size;

    private double step = Double.NaN;
    private double onGridFraction = Double.NaN;
    private double support = 0.0;

    public SensitivityEstimator(int capacity) {
        this.samples = new double[capacity];
        this.gcds = new double[capacity];
        this.scratch = new double[capacity];
    }

    /** Records an absolute pitch delta. Callers should skip deltas at the ±90° clamp. */
    public void add(double absDelta) {
        if (absDelta < 0.005 || absDelta > 40.0) {
            return;
        }
        samples[head] = absDelta;
        head = (head + 1) % samples.length;
        if (size < samples.length) {
            size++;
        }
    }

    public int size() {
        return size;
    }

    public void clear() {
        size = 0;
        head = 0;
        step = Double.NaN;
        onGridFraction = Double.NaN;
        support = 0.0;
    }

    /** Recomputes the estimate. Returns false when there are too few samples. */
    public boolean evaluate(int minSamples) {
        if (size < minSamples) {
            return false;
        }
        int n = size;
        // Chronological copy into scratch.
        int start = (head - n + samples.length) % samples.length;
        for (int i = 0; i < n; i++) {
            scratch[i] = samples[(start + i) % samples.length];
        }

        int g = 0;
        double minStep = MathUtil.MIN_SENSITIVITY_STEP * 0.9;
        double maxStep = MathUtil.MAX_SENSITIVITY_STEP * 1.1;
        for (int i = 1; i < n; i++) {
            double v = MathUtil.gcd(scratch[i], scratch[i - 1], GCD_EPSILON);
            if (v >= minStep && v <= maxStep) {
                gcds[g++] = v;
            }
        }

        double best = Double.NaN;
        int bestCount = 0;
        if (g > 0) {
            Arrays.sort(gcds, 0, g);
            int lo = 0;
            for (int hi = 0; hi < g; hi++) {
                while (gcds[hi] - gcds[lo] > gcds[lo] * 0.01) {
                    lo++;
                }
                int count = hi - lo + 1;
                if (count > bestCount) {
                    bestCount = count;
                    best = gcds[lo + (count / 2)];
                }
            }
        }
        support = (double) bestCount / Math.max(1, n - 1);
        step = (bestCount >= 3) ? refine(best, n) : Double.NaN;

        if (Double.isNaN(step)) {
            onGridFraction = 0.0;
            return true;
        }
        int onGrid = 0;
        for (int i = 0; i < n; i++) {
            if (MathUtil.gridResidual(scratch[i], step) <= tolerance(scratch[i])) {
                onGrid++;
            }
        }
        onGridFraction = (double) onGrid / n;
        return true;
    }

    /**
     * Tolerant Euclid accumulates the inputs' rounding noise multiplied by the quotients, so the
     * cluster value can be off by ~0.1%. Refit the step by least squares over the deltas that
     * are near-multiples of it: step = sum(d * q) / sum(q^2) with q = round(d / step).
     */
    private double refine(double initial, int n) {
        double s = initial;
        for (int iter = 0; iter < 3; iter++) {
            double num = 0.0;
            double den = 0.0;
            for (int i = 0; i < n; i++) {
                double d = scratch[i];
                double q = Math.rint(d / s);
                if (q < 1.0 || Math.abs(d - q * s) > s * 0.15) {
                    continue;
                }
                num += d * q;
                den += q * q;
            }
            if (den <= 0.0) {
                break;
            }
            s = num / den;
        }
        return s;
    }

    private static double tolerance(double delta) {
        return GRID_TOLERANCE + 2.0E-6 * delta;
    }

    /** True if a pitch delta sits on the current grid; false if no grid is established. */
    public boolean isOnGrid(double absDelta) {
        return !Double.isNaN(step) && MathUtil.gridResidual(absDelta, step) <= tolerance(absDelta);
    }

    /** Residual of a delta against the grid, or NaN if no grid is established. */
    public double residual(double absDelta) {
        return Double.isNaN(step) ? Double.NaN : MathUtil.gridResidual(absDelta, step);
    }

    /** True once a grid is established with good support. */
    public boolean isConfident() {
        return !Double.isNaN(step) && onGridFraction >= 0.9 && support >= 0.3;
    }

    public double step() {
        return step;
    }

    /** Options-file sensitivity (0.5 == 100%) implied by the step, or NaN. */
    public double sensitivity() {
        return Double.isNaN(step) ? Double.NaN : MathUtil.sensitivityForStep(step);
    }

    public double onGridFraction() {
        return onGridFraction;
    }

    public double support() {
        return support;
    }
}
