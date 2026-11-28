package dev.augur.check.impl.combat;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.PlayerData;
import dev.augur.util.Stats;

/**
 * Click-interval distribution analysis.
 *
 * <p>Vanilla processes clicks once per client tick, so the exact client-side interval between
 * swings is the number of movement packets between them, which network jitter cannot distort.
 * Arrival-time intervals in milliseconds are computed as well and reported.</p>
 *
 * <p>Human clicking is right-skewed and heavy-tailed: hesitations ("drops") and double-click
 * bursts are routine, and the spread exceeds what tick quantisation alone produces. Randomised
 * autoclickers draw each delay from a bounded distribution: no drops, no bursts, and a spread
 * that barely exceeds the quantisation floor (two adjacent tick counts), which shows up as
 * strongly negative excess kurtosis.</p>
 *
 * <p>Drops are only counted while the player stays engaged (in range of and facing its combat
 * target); pauses caused by disengaging end the click streak instead.</p>
 *
 * <p><b>Stationarity.</b> Recorded real players (Minecraft Mouse Dynamics dataset) click far more
 * regularly than this check was first tuned for: 5-16% spread inside a burst. At tick resolution
 * such a player, clicking without pause at PvP tempo, fills the same two adjacent tick counts as a
 * uniform 11-14 CPS clicker, so one window cannot tell them apart. What differs is the tempo: a
 * player's wanders between combos (4-16% between bursts in the recordings), while an
 * independent-delay clicker draws every delay from the same range, so the mean of every 50-click
 * window lands within about 1% of the last. A consistent window therefore only flags once
 * {@code stationary-windows} disjoint consistent windows in a row have mean intervals within
 * {@code max-tempo-cv} of each other. Any window that is not consistent resets the run.</p>
 */
public final class AutoClicker extends Check {
    private final int window;
    private final int evaluateEvery;
    private final int maxGapTicks;
    private final double minCps;
    private final double maxCps;
    private final double maxKurtosis;
    private final double maxVarianceRatio;
    private final int stationaryWindows;
    private final double maxTempoCv;
    /** Mean interval (ticks) of each disjoint consistent window in the current run. */
    private final double[] tempos;
    private int tempoCount;
    private int intervalsSinceTempo;

    private final double[] ringTicks;
    private final double[] ringMillis;
    private int head;
    private int size;
    private int sinceEvaluate;
    private long lastTick = -1L;
    private long lastNanos;

    private final double[] t;
    private final double[] ms;
    private final double[] scratch;

    public AutoClicker(PlayerData data, CheckConfig config) {
        super(data, "AutoClicker", "Distribution", config, 2.0, 0.02);
        this.window = config.getInt("window", 50);
        this.evaluateEvery = config.getInt("evaluate-every", 25);
        this.maxGapTicks = config.getInt("max-gap-ticks", 10);
        this.minCps = config.getDouble("min-cps", 9.0);
        this.maxCps = config.getDouble("max-cps", 20.0);
        this.maxKurtosis = config.getDouble("max-kurtosis", -1.0);
        this.maxVarianceRatio = config.getDouble("max-variance-ratio", 1.3);
        this.stationaryWindows = Math.max(1, config.getInt("stationary-windows", 8));
        this.maxTempoCv = config.getDouble("max-tempo-cv", 0.016);
        this.tempos = new double[stationaryWindows];
        this.ringTicks = new double[window];
        this.ringMillis = new double[window];
        this.t = new double[window];
        this.ms = new double[window];
        this.scratch = new double[window];
    }

    @Override
    public void onSwing(long tick, long nanos) {
        if (!data.lastSwingWasClick()) {
            return;
        }
        if (lastTick >= 0L) {
            long interval = tick - lastTick;
            // A long pause is a "drop" (hesitation) only if the player stayed engaged with its
            // target throughout; disengaging (target out of range or out of view) ends the streak.
            boolean brokeEngagement = interval >= 3 && data.lastDisengagedTick() > lastTick;
            if (interval <= maxGapTicks && !brokeEngagement) {
                ringTicks[head] = interval;
                ringMillis[head] = (nanos - lastNanos) / 1.0E6;
                head = (head + 1) % window;
                if (size < window) {
                    size++;
                }
                intervalsSinceTempo++;
                if (size >= window && ++sinceEvaluate >= evaluateEvery) {
                    sinceEvaluate = 0;
                    evaluate();
                }
            }
        }
        lastTick = tick;
        lastNanos = nanos;
    }

    private void evaluate() {
        int n = size;
        int start = (head - n + window) % window;
        for (int i = 0; i < n; i++) {
            int idx = (start + i) % window;
            t[i] = ringTicks[idx];
            ms[i] = ringMillis[idx];
        }

        double mean = Stats.mean(t, n);
        if (mean <= 0.0) {
            return;
        }
        double variance = Stats.variance(t, n);
        double skew = Stats.skewness(t, n);
        double kurtosis = Stats.excessKurtosis(t, n);
        double median = Stats.median(t, n, scratch);
        double cps = 20.0 / mean;

        int doubleClicks = Stats.countBelow(t, n, 0.5);
        int drops = Stats.countAbove(t, n, median + 1.5);

        // Smallest variance any distribution on whole ticks with this mean can have.
        double frac = mean - Math.floor(mean);
        double quantisationFloor = frac * (1.0 - frac);
        double varianceRatio = variance / Math.max(quantisationFloor, 0.05);

        double msMean = Stats.mean(ms, n);
        double msStd = Stats.stdDev(ms, n);
        double msSkew = Stats.skewness(ms, n);
        double msKurtosis = Stats.excessKurtosis(ms, n);
        double entropy = Stats.binnedEntropy(t, n, 1.0, scratch);

        boolean tooFast = cps > maxCps;
        boolean consistentWindow = cps >= minCps
                && doubleClicks == 0
                && drops == 0
                && (Double.isNaN(kurtosis) || kurtosis <= maxKurtosis)
                && varianceRatio <= maxVarianceRatio;
        double tempoCv = Double.NaN;
        boolean tooConsistent = false;
        if (!consistentWindow) {
            tempoCount = 0;
        } else if (tempoCount == 0 || intervalsSinceTempo >= n) {
            // Only disjoint windows: their means are independent samples of the tempo.
            if (tempoCount == tempos.length) {
                System.arraycopy(tempos, 1, tempos, 0, tempos.length - 1);
                tempoCount--;
            }
            tempos[tempoCount++] = mean;
            intervalsSinceTempo = 0;
            if (tempoCount == tempos.length) {
                tempoCv = Stats.stdDev(tempos, tempoCount) / Stats.mean(tempos, tempoCount);
                tooConsistent = tempoCv <= maxTempoCv;
            }
        }

        if (telemetryEnabled()) {
            telemetry(json.begin()
                    .put("cps", cps, 2)
                    .put("meanTicks", mean, 3)
                    .put("variance", variance, 4)
                    .put("varianceRatio", varianceRatio, 3)
                    .put("skewness", skew, 3)
                    .put("kurtosis", kurtosis, 3)
                    .put("doubleClicks", doubleClicks)
                    .put("drops", drops)
                    .put("entropy", entropy, 3)
                    .put("msMean", msMean, 1)
                    .put("msStd", msStd, 1)
                    .put("msSkewness", msSkew, 3)
                    .put("msKurtosis", msKurtosis, 3)
                    .put("consistentWindow", consistentWindow)
                    .put("stationaryWindows", tempoCount)
                    .put("tempoCv", tempoCv, 4)
                    .put("verdict", tooFast || tooConsistent)
                    .end());
        }

        if (tooFast || tooConsistent) {
            // A stationary verdict already rests on 8 windows (400 clicks): it alerts on its own.
            flag(tooConsistent ? 2.0 : 1.0, json.begin()
                    .put("reason", tooFast ? "cps" : "consistency")
                    .put("cps", cps, 2)
                    .put("varianceRatio", varianceRatio, 3)
                    .put("skewness", skew, 3)
                    .put("kurtosis", kurtosis, 3)
                    .put("doubleClicks", doubleClicks)
                    .put("drops", drops)
                    .put("tempoCv", tempoCv, 4)
                    .put("windows", tempoCount)
                    .put("msStd", msStd, 1)
                    .end());
        }
    }
}
