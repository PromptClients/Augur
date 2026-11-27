package dev.augur.check.impl.movement;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.PacketKind;
import dev.augur.data.PlayerData;

/**
 * Tick banking (TickBase / "timer range" / timer-shift modules): slow the game down for a while to
 * save up ticks, then spend them in a burst to reach or hit an opponent first. The long-run tick
 * rate stays at exactly 20/s, so {@link Timer}'s windows cannot see it by design.
 *
 * <p>A client runs ticks in real time and answers each ping at the start of the next frame, so
 * between its answers to pings {@code a} and {@code b} it sent about {@code (A_b - A_a) / 50 ms}
 * tick packets, where {@code A} is the moment it answered. The server knows when each answer
 * <em>arrived</em> ({@code S + RTT}), which differs from the answering moment only by the upstream
 * delay. Hence the corrected balance</p>
 * <pre>  C = movement packets - (S + RTT) / 50 ms</pre>
 * <p>moves only with upstream jitter (and one tick of quantisation) for any legitimate client:
 * a frame stall delays the answers by exactly the ticks it later catches up, which the RTT term
 * cancels, in either packet order (vanilla answers before catching up, other clients after).
 * Banking is the opposite: answers keep flowing on time while the tick rate changes, so C sinks
 * during charging and rises by the whole balance within about a tick during the burst. A window
 * flags when C rose by more than its tolerance: 1.25 ticks plus the RTT spread inside the window
 * (an upper bound for the upstream jitter it can hide).</p>
 *
 * <p><b>Frame stalls.</b> A stalled vanilla client answers the pings that queued up during the
 * stall all at once, at the start of the next frame, and only then runs its catch-up ticks (up to
 * 10). In arrival order that is a batch of answers with no tick between them, followed by a rise
 * of about one tick per batched answer, <em>in the very next interval</em>. A batched answer is
 * one with no movement since the previous answer, arriving within 25 ms of it. The excess ticks of
 * the interval right after a batch (beyond the time that passed) are credited as catch-up, up to
 * the batch size and vanilla's limit of 10. A burst anywhere else gets no credit, so banking
 * modules (whose answers keep flowing on time) are judged in full. A client that really holds its
 * answers back to fake a stall is indistinguishable from lag, and is limited to the 10 ticks
 * vanilla itself can catch up.</p>
 *
 * <p>Upstream jitter on a single answer makes one balance value an outlier (a delayed answer
 * looks like a deficit). Banked ticks really happened, so their rise persists. The balance is
 * therefore smoothed with a running median of {@code smooth} answers before the rise is taken.</p>
 */
public final class TimerBalance extends Check {
    private static final int RING = 128;
    private static final double TICK_NANOS = 50_000_000.0;

    private final long[] sentAt = new long[RING];
    private final long[] rtt = new long[RING];
    private final long[] flyingAt = new long[RING];
    /** Corrected balance per answer, and its running median. */
    private final double[] balance = new double[RING];
    /** Consecutive batched answers so far, and catch-up ticks credited in total. */
    private int batchRun;
    private double credit;
    private final double[] smoothed = new double[RING];
    private final double[] medianScratch = new double[16];
    private int head;
    private int size;
    private long flying;
    private long lastFlagNanos = Long.MIN_VALUE / 2;

    private final int maxPongs;
    private final double baseTolerance;
    private final double minRise;
    private final int smooth;

    public TimerBalance(PlayerData data, CheckConfig config) {
        super(data, "Timer", "Balance", config, 3.0, 0.03);
        this.maxPongs = config.getInt("balance-window-pongs", 40);
        this.baseTolerance = config.getDouble("balance-tolerance", 1.25);
        this.minRise = config.getDouble("balance-min-rise", 2.5);
        this.smooth = Math.max(1, Math.min(15, config.getInt("balance-smooth", 5)));
    }

    @Override
    public void onPacketOrder(int kind) {
        if (kind == PacketKind.FLYING) {
            flying++;
        }
    }

    @Override
    public void onPong(boolean known, boolean inOrder) {
        if (!known) {
            return;
        }
        if (!inOrder) {
            // Skipped answers are BadPackets/Transaction's; restart the window.
            size = 0;
        }
        int slot = (head + size) % RING;
        if (size == RING) {
            head = (head + 1) % RING;
            size--;
            slot = (head + size) % RING;
        }
        sentAt[slot] = data.transactions.lastAckSentNanos();
        rtt[slot] = (long) (data.transactions.lastRttMillis() * 1.0E6);
        flyingAt[slot] = flying;
        if (size > 0) {
            int prevSlot = (slot - 1 + RING) % RING;
            long moves = flyingAt[slot] - flyingAt[prevSlot];
            long gap = (sentAt[slot] + rtt[slot]) - (sentAt[prevSlot] + rtt[prevSlot]);
            if (batchRun > 0 && moves > 0) {
                // The interval right after a batch: its excess is the stall's catch-up.
                double excess = moves - gap / TICK_NANOS;
                credit += Math.max(0.0, Math.min(Math.min(batchRun, 10), excess));
            }
            batchRun = moves == 0 && gap < 25_000_000L ? batchRun + 1 : 0;
        } else {
            batchRun = 0;
        }
        balance[slot] = flying - credit - (sentAt[slot] + rtt[slot]) / TICK_NANOS;
        size++;
        int n = Math.min(size, smooth);
        for (int k = 0; k < n; k++) {
            medianScratch[k] = balance[(head + size - 1 - k) % RING];
        }
        java.util.Arrays.sort(medianScratch, 0, n);
        smoothed[slot] = medianScratch[n / 2];
        evaluate();
    }

    private void evaluate() {
        if (size < 2 || data.isExempt()) {
            return;
        }
        if (size < smooth + 1) {
            return;
        }
        int newest = (head + size - 1) % RING;
        long rb = rtt[newest];
        double cb = smoothed[newest];
        long maxRtt = rb;
        long minRtt = rb;
        double worst = 0.0;
        double worstRise = 0.0;
        double worstTol = 0.0;
        int worstAge = 0;
        double maxRise = Double.NEGATIVE_INFINITY;
        double maxRaw = Double.NEGATIVE_INFINITY;
        int limit = Math.min(size - smooth, maxPongs);
        for (int age = 1; age <= limit; age++) {
            int i = (head + size - 1 - age) % RING;
            maxRtt = Math.max(maxRtt, rtt[i]);
            minRtt = Math.min(minRtt, rtt[i]);
            double rise = cb - smoothed[i];
            maxRaw = Math.max(maxRaw, balance[newest] - balance[i]);
            double tol = baseTolerance + (maxRtt - minRtt) / TICK_NANOS;
            maxRise = Math.max(maxRise, rise);
            double score = rise - Math.max(tol, minRise);
            if (score > worst) {
                worst = score;
                worstRise = rise;
                worstTol = tol;
                worstAge = age;
            }
        }
        if (telemetryEnabled() && (maxRise > 1.0 || maxRaw > 1.5)) {
            telemetry(json.begin().put("maxRise", maxRise, 2).put("maxRawRise", maxRaw, 2).put("credit", credit, 1)
                    .put("rttSpreadMs", (maxRtt - minRtt) / 1.0E6, 1).end());
        }
        // Cool down on the server's ping clock (send times), not on arrival order.
        long now = sentAt[newest];
        if (worst > 0.0 && now - lastFlagNanos > 500_000_000L) {
            lastFlagNanos = now;
            flag(Math.min(1.0, 0.5 + worst), json.begin()
                    .put("rise", worstRise, 2)
                    .put("tolerance", worstTol, 2)
                    .put("pongs", worstAge)
                    .put("credit", credit, 1)
                    .end());
        }
    }
}
