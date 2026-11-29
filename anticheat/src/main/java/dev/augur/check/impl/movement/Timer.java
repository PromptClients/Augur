package dev.augur.check.impl.movement;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.PacketKind;
import dev.augur.data.PlayerData;

/**
 * Transaction-clocked timer (game speed manipulation).
 *
 * <p>The client answers each ping the moment it processes it, and the inbound stream is
 * ordered. Between its answers to ping {@code j} and ping {@code k}, the client therefore sent
 * exactly the tick packets it produced while processing pings {@code j..k}. Those pings left the
 * server {@code S_k - S_j} apart (server clock), so a client running at 20 TPS produced at most
 * {@code (S_k - S_j) / 50 ms} ticks in that span, plus:</p>
 * <ul>
 *   <li>catch-up ticks owed from before ping {@code j} (vanilla runs at most 10 per frame and drops
 *       the rest), and</li>
 *   <li>the change in downstream delay between the two pings (bounded by the RTT spread).</li>
 * </ul>
 * <p>Upstream lag, packet bursts and server TPS drops cannot cause false flags because nothing
 * here depends on arrival times, only on stream order and the server's own send times. The check
 * evaluates several window lengths at once: short windows catch blatant timers within seconds,
 * long windows catch 1.02x timers that hide inside jitter.</p>
 */
public final class Timer extends Check {
    private static final int RING = 1024;
    private static final double TICK_NANOS = 50_000_000.0;

    private final long[] sentAt = new long[RING];
    private final long[] flyingAt = new long[RING];
    private final long[] rttAt = new long[RING];
    private int head;
    private int size;
    private long flying;

    private final double[] windows;
    private final double catchUp;
    private final double drift;
    private long lastFlagNanos;

    public Timer(PlayerData data, CheckConfig config) {
        super(data, "Timer", "Clock", config, 3.0, 0.05);
        this.windows = new double[] {
            config.getDouble("window-short", 3.0),
            config.getDouble("window-medium", 8.0),
            config.getDouble("window-long", 20.0),
            config.getDouble("window-very-long", 45.0),
        };
        this.catchUp = config.getDouble("catch-up-ticks", 11.0);
        this.drift = config.getDouble("drift", 0.004);
    }

    @Override
    public void onPacketOrder(int kind) {
        if (kind == PacketKind.FLYING) {
            flying++;
        }
    }

    @Override
    public void onReset() {
        // Teleports and world changes do not change the clock relation; keep history.
    }

    @Override
    public void onPong(boolean known, boolean inOrder) {
        if (!known) {
            return;
        }
        int slot = (head + size) % RING;
        if (size == RING) {
            head = (head + 1) % RING;
            size--;
            slot = (head + size) % RING;
        }
        sentAt[slot] = data.transactions.lastAckSentNanos();
        flyingAt[slot] = flying;
        rttAt[slot] = (long) (data.transactions.lastRttMillis() * 1.0E6);
        size++;
        evaluate();
    }

    private void evaluate() {
        if (size < 2) {
            return;
        }
        int newest = (head + size - 1) % RING;
        long sk = sentAt[newest];
        long fk = flyingAt[newest];
        double worstScore = 0.0;
        double worstExcess = 0.0;
        double worstTolerance = 0.0;
        double worstRatio = 0.0;
        double worstWindow = 0.0;
        long maxRtt = rttAt[newest];
        long minRtt = rttAt[newest];
        int w = 0;
        boolean telemetry = telemetryEnabled();
        // Walk back from the newest answer (index arithmetic without a modulo per step; this loop
        // covers up to 45 s of answers on every pong).
        long need = (long) (windows[0] * 1.0E9);
        int i = newest;
        for (int age = 1; age < size && w < windows.length; age++) {
            i = i == 0 ? RING - 1 : i - 1;
            long r = rttAt[i];
            if (r > maxRtt) {
                maxRtt = r;
            }
            if (r < minRtt) {
                minRtt = r;
            }
            double elapsed = sk - sentAt[i];
            if (sk - sentAt[i] < need) {
                continue;
            }
            double elapsedTicks = elapsed / TICK_NANOS;
            double packets = fk - flyingAt[i];
            double jitterTicks = (maxRtt - minRtt) / TICK_NANOS;
            double tolerance = catchUp + jitterTicks + elapsedTicks * drift;
            double excess = packets - elapsedTicks;
            double score = (excess - tolerance) / tolerance;
            if (telemetry && w == windows.length - 1) {
                telemetry(json.begin()
                        .put("window", windows[w], 1)
                        .put("ratio", packets / elapsedTicks, 4)
                        .put("excess", excess, 2)
                        .put("tolerance", tolerance, 2)
                        .end());
            }
            if (score > worstScore) {
                worstScore = score;
                worstExcess = excess;
                worstTolerance = tolerance;
                worstRatio = packets / elapsedTicks;
                worstWindow = windows[w];
            }
            w++;
            if (w < windows.length) {
                need = (long) (windows[w] * 1.0E9);
            }
        }
        long now = System.nanoTime();
        if (worstScore > 0.0 && now - lastFlagNanos > 1_000_000_000L) {
            lastFlagNanos = now;
            flag(Math.min(2.0, 0.75 + worstScore), json.begin()
                    .put("ratio", worstRatio, 4)
                    .put("excessTicks", worstExcess, 2)
                    .put("tolerance", worstTolerance, 2)
                    .put("window", worstWindow, 1)
                    .end());
        }
    }
}
