package dev.augur.util;

/**
 * An anytime-valid sequential test (a "testing by betting" martingale).
 *
 * <p>Each observation {@code x} lies in [-1, 1] and has conditional mean zero under the null
 * hypothesis given everything before it. The wealth {@code K = prod(1 + lambda_i * x_i)} is then a
 * non-negative martingale with {@code K_0 = 1}, and Ville's inequality bounds the chance that it
 * <em>ever</em> reaches {@code 1/alpha} by {@code alpha}, however long the test runs and however often
 * it is looked at. No calibration data is needed for that bound: it follows from the null alone.</p>
 *
 * <p>The bet {@code lambda_i} must be chosen before {@code x_i} is seen. It follows the aGRAPA rule
 * (Waudby-Smith and Ramdas, 2023): the running mean over the running second moment of the earlier
 * observations, clipped to [0, {@code maxBet}]. Only positive means are bet on (the alternative is a
 * positive response), so under the null the bets shrink toward zero and the wealth does not
 * accumulate debt that would slow down a later detection.</p>
 */
public final class BettingMartingale {
    private final double maxBet;
    private final int warmup;
    private final double warmupBet;

    private double logWealth;
    private double maxLogWealth;
    private int n;
    private double sum;
    private double sumSq;

    /**
     * @param maxBet    largest bet (< 1 keeps every factor positive)
     * @param warmup    observations before the adaptive bet is used
     * @param warmupBet bet during the warm-up
     */
    public BettingMartingale(double maxBet, int warmup, double warmupBet) {
        this.maxBet = Math.min(0.95, Math.max(0.0, maxBet));
        this.warmup = Math.max(0, warmup);
        this.warmupBet = Math.min(this.maxBet, Math.max(0.0, warmupBet));
    }

    /** The bet the next observation will be weighted with (predictable: depends on the past only). */
    public double nextBet() {
        if (n < warmup) {
            return warmupBet;
        }
        double mean = sum / n;
        double second = sumSq / n;
        if (mean <= 0.0 || second <= 0.0) {
            return 0.0;
        }
        return Math.min(maxBet, mean / second);
    }

    /** Adds one observation, clipped to [-1, 1]. Returns the new log-wealth. */
    public double observe(double x) {
        double v = Math.max(-1.0, Math.min(1.0, x));
        double bet = nextBet();
        logWealth += Math.log1p(bet * v);
        if (logWealth > maxLogWealth) {
            maxLogWealth = logWealth;
        }
        n++;
        sum += v;
        sumSq += v * v;
        return logWealth;
    }

    public double logWealth() {
        return logWealth;
    }

    public double maxLogWealth() {
        return maxLogWealth;
    }

    public int count() {
        return n;
    }

    public double mean() {
        return n == 0 ? 0.0 : sum / n;
    }

    /** Starts a new test (after an alert, or when the subject changes). */
    public void reset() {
        logWealth = 0.0;
        maxLogWealth = 0.0;
        n = 0;
        sum = 0.0;
        sumSq = 0.0;
    }

    /** Log-wealth needed for an anytime-valid false-positive bound {@code alpha}. */
    public static double threshold(double alpha) {
        return Math.log(1.0 / Math.max(1.0E-300, Math.min(1.0, alpha)));
    }

    /** A likelihood-ratio bet for a Bernoulli outcome: probability {@code q} under the null, {@code p1} under the alternative. */
    public static double bernoulliLogFactor(boolean outcome, double q, double p1) {
        return outcome ? Math.log(p1 / q) : Math.log((1.0 - p1) / (1.0 - q));
    }
}
