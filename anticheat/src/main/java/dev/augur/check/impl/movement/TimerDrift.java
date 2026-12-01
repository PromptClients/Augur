package dev.augur.check.impl.movement;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.PacketKind;
import dev.augur.data.PlayerData;

/**
 * Slow timers (round 11): a client clock a fraction of a percent fast, for example Meteor's Timer at
 * 1.005 (a public bypass report). Timer/Clock allows a catch-up burst of 11 ticks inside windows of at most 45 s
 * and so stops seeing clocks below about 1.015; Timer/Balance looks for bursts inside 2 s.
 *
 * <p>The quantity is Timer/Balance's: movement packets minus the answer arrival time in ticks,
 * {@code B = moves - (S + RTT) / 50 ms}, which stays level for any legitimate client (a stall dips
 * and then recovers with its catch-up ticks; a dropped tick only lowers it). A clock running at
 * {@code 1 + e} makes it climb by {@code 20 e} ticks per second for as long as the module is on:
 * one tick every 10 s at 1.005. Real clocks are off by parts per million.</p>
 *
 * <p>Answers are grouped into one-second buckets (median balance and median RTT per bucket); the
 * judgement compares the median of the last five buckets with five-bucket blocks 30 to 150 s
 * earlier. A rise counts after subtracting what a shorter RTT explains (an answer that arrives
 * earlier raises B by exactly the time it saved, as when a full network queue drains) plus the
 * RTT spread inside both blocks, and only when it is both large ({@code drift-tolerance} ticks) and
 * steady ({@code drift-min-rate} ticks per second over the whole span), so a single burst inside
 * the span is Timer/Balance's, not this check's.</p>
 */
public final class TimerDrift extends Check {
    private static final double TICK_NANOS = 50_000_000.0;
    private static final int BUCKETS = 200;
    private static final int BLOCK = 5;
    private static final int PER_BUCKET = 64;
    private static final long WARMUP_FLYING = 60;

    private final double[] bucketBalance = new double[BUCKETS];
    private final double[] bucketRtt = new double[BUCKETS];
    private final double[] bucketRttMin = new double[BUCKETS];
    private final double[] bucketRttMax = new double[BUCKETS];
    private final long[] bucketSecond = new long[BUCKETS];
    private int buckets;
    private int head;
    private long currentSecond = Long.MIN_VALUE;
    private final double[] curBalance = new double[PER_BUCKET];
    private final double[] curRtt = new double[PER_BUCKET];
    private int curCount;
    private final double[] scratch = new double[Math.max(PER_BUCKET, BLOCK)];
    private long flying;
    private long windowStartFlying;
    private long lastFlagSecond = Long.MIN_VALUE / 2;

    private final int minSeconds;
    private final int maxSeconds;
    private final double tolerance;
    private final double minRate;

    public TimerDrift(PlayerData data, CheckConfig config) {
        super(data, "Timer", "Drift", config, 3.0, 0.004);
        this.minSeconds = Math.max(15, config.getInt("drift-min-seconds", 30));
        this.maxSeconds = Math.min(BUCKETS - BLOCK - 1, Math.max(minSeconds + BLOCK, config.getInt("drift-max-seconds", 150)));
        this.tolerance = config.getDouble("drift-tolerance", 3.0);
        this.minRate = config.getDouble("drift-min-rate", 0.05);
    }

    @Override
    public void onPacketOrder(int kind) {
        if (kind == PacketKind.FLYING) {
            flying++;
        }
    }

    @Override
    public void onReset() {
        // Teleport, respawn, world change: the balance itself carries on (a loading freeze can only
        // lower it, by the ticks the client drops), so the history is kept and only the answers of
        // the warm-up that follows are left out.
        closeBucket();
        windowStartFlying = flying;
    }

    private void clear() {
        buckets = 0;
        curCount = 0;
        currentSecond = Long.MIN_VALUE;
        windowStartFlying = flying;
    }

    @Override
    public void onPong(boolean known, boolean inOrder) {
        if (!known || data.transactions.lastAckProbe()) {
            return;
        }
        if (!inOrder) {
            clear();  // skipped answers are BadPackets/Transaction's
            return;
        }
        if (flying - windowStartFlying < WARMUP_FLYING || data.isExempt()) {
            return;
        }
        long created = data.transactions.lastAckCreatedNanos();
        long rtt = data.transactions.lastAckNanos() - created;
        long arrival = created + rtt;
        long second = Math.floorDiv(arrival, 1_000_000_000L);
        if (second != currentSecond) {
            closeBucket();
            currentSecond = second;
        }
        if (curCount < PER_BUCKET) {
            curBalance[curCount] = flying - arrival / TICK_NANOS;
            curRtt[curCount] = rtt / TICK_NANOS;
            curCount++;
        }
    }

    private void closeBucket() {
        if (curCount == 0) {
            return;
        }
        int slot = (head + buckets) % BUCKETS;
        if (buckets == BUCKETS) {
            head = (head + 1) % BUCKETS;
            buckets--;
            slot = (head + buckets) % BUCKETS;
        }
        bucketBalance[slot] = median(curBalance, curCount);
        bucketRtt[slot] = median(curRtt, curCount);
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < curCount; i++) {
            lo = Math.min(lo, curRtt[i]);
            hi = Math.max(hi, curRtt[i]);
        }
        bucketRttMin[slot] = lo;
        bucketRttMax[slot] = hi;
        bucketSecond[slot] = currentSecond;
        buckets++;
        curCount = 0;
        evaluate();
    }

    private double median(double[] values, int n) {
        System.arraycopy(values, 0, scratch, 0, n);
        java.util.Arrays.sort(scratch, 0, n);
        return n % 2 == 1 ? scratch[n / 2] : 0.5 * (scratch[n / 2 - 1] + scratch[n / 2]);
    }

    /** Median balance, median RTT and RTT range of the five buckets ending {@code age} buckets ago. */
    private double[] block(int age) {
        double[] bal = new double[BLOCK];
        double[] rtt = new double[BLOCK];
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        for (int k = 0; k < BLOCK; k++) {
            int i = (head + buckets - 1 - age - k) % BUCKETS;
            bal[k] = bucketBalance[i];
            rtt[k] = bucketRtt[i];
            lo = Math.min(lo, bucketRttMin[i]);
            hi = Math.max(hi, bucketRttMax[i]);
        }
        return new double[] {median(bal, BLOCK), median(rtt, BLOCK), hi - lo};
    }

    private void evaluate() {
        if (buckets < minSeconds + BLOCK) {
            return;
        }
        double[] now = block(0);
        long nowSecond = bucketSecond[(head + buckets - 1) % BUCKETS];
        double worst = 0.0;
        double worstRise = 0.0;
        double worstTol = 0.0;
        long worstAge = 0;
        for (int back = BLOCK; back + BLOCK <= buckets; back += BLOCK) {
            // Buckets can have gaps (warm-ups after teleports): ages are in seconds.
            long age = nowSecond - bucketSecond[(head + buckets - 1 - back) % BUCKETS];
            if (age < minSeconds) {
                continue;
            }
            if (age > maxSeconds) {
                break;
            }
            double[] old = block(back);
            // An answer that arrives earlier raises the balance by the time it saved.
            double rttGain = Math.max(0.0, old[1] - now[1]);
            double rise = now[0] - old[0] - rttGain;
            double tol = tolerance + 0.5 * (now[2] + old[2]);
            double score = Math.min(rise - tol, rise - minRate * age);
            if (score > worst) {
                worst = score;
                worstRise = rise;
                worstTol = tol;
                worstAge = age;
            }
        }
        if (worst > 0.0 && currentSecond - lastFlagSecond >= 5) {
            lastFlagSecond = currentSecond;
            flag(Math.min(1.0, 0.4 + 0.2 * worst), json.begin()
                    .put("rise", worstRise, 2)
                    .put("seconds", worstAge)
                    .put("ticksPerSecond", worstRise / worstAge, 3)
                    .put("clock", 1.0 + worstRise / (20.0 * worstAge), 4)
                    .put("tolerance", worstTol, 2)
                    .end());
        }
    }
}
