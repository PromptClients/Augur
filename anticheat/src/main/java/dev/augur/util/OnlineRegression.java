package dev.augur.util;

/**
 * Ordinary least squares with exponential forgetting, maintained as sufficient statistics
 * ({@code X'X}, {@code X'y}, {@code y'y}) so no rows are stored. Solving uses Gauss-Jordan
 * elimination on preallocated arrays; nothing allocates after construction.
 */
public final class OnlineRegression {
    private final int p;
    private final double lambda;
    private final double ridge;
    private final double[][] xtx;
    private final double[] xty;
    private double yty;
    private double weight;

    private final double[][] work;
    private final double[] beta;
    private double residualVariance = Double.NaN;

    /**
     * @param parameters number of regressors (include a constant column yourself)
     * @param lambda     forgetting factor per sample, e.g. {@code 1 - 1/400}
     * @param ridge      small diagonal regulariser for numerical stability
     */
    public OnlineRegression(int parameters, double lambda, double ridge) {
        this.p = parameters;
        this.lambda = lambda;
        this.ridge = ridge;
        this.xtx = new double[parameters][parameters];
        this.xty = new double[parameters];
        this.work = new double[parameters][2 * parameters + 1];
        this.beta = new double[parameters];
    }

    public void add(double[] x, double y) {
        for (int i = 0; i < p; i++) {
            double[] row = xtx[i];
            double xi = x[i];
            for (int j = 0; j < p; j++) {
                row[j] = row[j] * lambda + xi * x[j];
            }
            xty[i] = xty[i] * lambda + xi * y;
        }
        yty = yty * lambda + y * y;
        weight = weight * lambda + 1.0;
    }

    /** Effective number of samples currently represented. */
    public double weight() {
        return weight;
    }

    public void clear() {
        for (int i = 0; i < p; i++) {
            java.util.Arrays.fill(xtx[i], 0.0);
        }
        java.util.Arrays.fill(xty, 0.0);
        yty = 0.0;
        weight = 0.0;
    }

    /**
     * Solves for the coefficients and keeps {@code (X'X)^-1} in the work matrix for variance
     * queries. Returns false if the system is singular.
     */
    public boolean solve() {
        int cols = 2 * p + 1;
        for (int i = 0; i < p; i++) {
            double[] w = work[i];
            for (int j = 0; j < p; j++) {
                w[j] = xtx[i][j] + (i == j ? ridge : 0.0);
                w[p + j] = i == j ? 1.0 : 0.0;
            }
            w[2 * p] = xty[i];
        }
        for (int c = 0; c < p; c++) {
            int pivot = c;
            double best = Math.abs(work[c][c]);
            for (int r = c + 1; r < p; r++) {
                double v = Math.abs(work[r][c]);
                if (v > best) {
                    best = v;
                    pivot = r;
                }
            }
            if (best < 1.0E-12) {
                return false;
            }
            if (pivot != c) {
                double[] t = work[c];
                work[c] = work[pivot];
                work[pivot] = t;
            }
            double[] pr = work[c];
            double inv = 1.0 / pr[c];
            for (int j = 0; j < cols; j++) {
                pr[j] *= inv;
            }
            for (int r = 0; r < p; r++) {
                if (r == c) {
                    continue;
                }
                double[] rr = work[r];
                double f = rr[c];
                if (f != 0.0) {
                    for (int j = 0; j < cols; j++) {
                        rr[j] -= f * pr[j];
                    }
                }
            }
        }
        for (int i = 0; i < p; i++) {
            beta[i] = work[i][2 * p];
        }
        // SSE = y'y - 2 b'X'y + b'X'X b
        double bxty = 0.0;
        double bxxb = 0.0;
        for (int i = 0; i < p; i++) {
            bxty += beta[i] * xty[i];
            double s = 0.0;
            for (int j = 0; j < p; j++) {
                s += xtx[i][j] * beta[j];
            }
            bxxb += beta[i] * s;
        }
        double sse = Math.max(0.0, yty - 2.0 * bxty + bxxb);
        double dof = weight - p;
        residualVariance = dof > 1.0 ? sse / dof : Double.NaN;
        return true;
    }

    public double coefficient(int i) {
        return beta[i];
    }

    /** Standard error of {@code beta[i] + beta[j]} (pass i == j for a single coefficient). */
    public double standardErrorOfSum(int i, int j) {
        if (Double.isNaN(residualVariance)) {
            return Double.NaN;
        }
        double v = (i == j) ? inverse(i, i) : inverse(i, i) + inverse(j, j) + 2.0 * inverse(i, j);
        return Math.sqrt(Math.max(0.0, residualVariance * v));
    }

    /** Standard error of {@code sum_k w[k] * coefficient(idx[k])}. */
    public double standardErrorOfCombination(int[] idx, double[] w) {
        if (Double.isNaN(residualVariance)) {
            return Double.NaN;
        }
        double v = 0.0;
        for (int a = 0; a < idx.length; a++) {
            for (int b = 0; b < idx.length; b++) {
                v += w[a] * w[b] * inverse(idx[a], idx[b]);
            }
        }
        return Math.sqrt(Math.max(0.0, residualVariance * v));
    }

    private double inverse(int i, int j) {
        return work[i][p + j];
    }

    public double residualVariance() {
        return residualVariance;
    }
}
