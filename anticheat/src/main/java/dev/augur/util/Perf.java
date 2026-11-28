package dev.augur.util;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Processing cost of Augur's packet handling (netty threads): count, total and worst time per
 * packet group. Cheap enough to leave on: two nanoTime calls per handled packet.
 */
public final class Perf {
    public static final int MOVEMENT = 0;
    public static final int OTHER_IN = 1;
    public static final int OUTBOUND = 2;
    private static final String[] NAMES = {"movement", "other-in", "outbound"};
    private static final LongAdder[] COUNT = {new LongAdder(), new LongAdder(), new LongAdder()};
    private static final LongAdder[] TOTAL = {new LongAdder(), new LongAdder(), new LongAdder()};
    private static final AtomicLong[] MAX = {new AtomicLong(), new AtomicLong(), new AtomicLong()};

    private Perf() {
    }

    public static void record(int group, long nanos) {
        COUNT[group].increment();
        TOTAL[group].add(nanos);
        AtomicLong m = MAX[group];
        long cur;
        while (nanos > (cur = m.get()) && !m.compareAndSet(cur, nanos)) {
            // retry
        }
    }

    /** One line per group since the last call, then resets. */
    public static String drain(double seconds) {
        StringBuilder b = new StringBuilder("perf over ").append(String.format(Locale.ROOT, "%.0f s:", seconds));
        for (int g = 0; g < NAMES.length; g++) {
            long n = COUNT[g].sumThenReset();
            long t = TOTAL[g].sumThenReset();
            long max = MAX[g].getAndSet(0L);
            b.append(String.format(Locale.ROOT, " %s %d (%.1f/s) avg %.1f us max %.2f ms, %.1f%% of one core;",
                    NAMES[g], n, n / seconds, n == 0 ? 0.0 : t / 1000.0 / n, max / 1.0E6, t / 1.0E7 / seconds));
        }
        return b.toString();
    }
}
