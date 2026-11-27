package dev.augur.check.impl.inventory;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;

/**
 * AutoFish: reeling in on (almost) the frame a bite becomes visible.
 *
 * <p>The server's BITE event is tagged with the last transaction sent before the bobber's
 * "biting" entity data reaches the client; the client cannot see the bite before answering that
 * ping. The time from that answer to the reel-in (USE_ITEM), both measured on client-to-server
 * packets, is an upper bound on the client's reaction time. Humans react to the bobber dip or the
 * splash in roughly 200-300 ms; auto-fishers within a frame or two. Wants 4 of the last 6 bites
 * under the limit (default 100 ms), so lag bursts and lucky early clicks do not count.</p>
 */
public final class AutoFish extends Check {
    private static final long BITE_TIMEOUT_NANOS = 5_000_000_000L;
    private final double maxMillis;
    private final boolean[] fast = new boolean[6];
    private int count;
    private int next;
    private long biteSeq = -1L;
    private long visibleNanos;
    private long biteNanos;

    public AutoFish(PlayerData data, CheckConfig config) {
        super(data, "AutoFish", "Reaction", config, 2.0, 0.005);
        this.maxMillis = config.getDouble("reaction-millis", 100.0);
    }

    @Override
    public void onFishBite(long seq) {
        biteSeq = seq;
        visibleNanos = 0L;
        biteNanos = System.nanoTime();
        if (data.transactions.ackedSeq() >= seq) {
            visibleNanos = biteNanos;
        }
    }

    @Override
    public void onPong(boolean known, boolean inOrder) {
        if (biteSeq >= 0L && visibleNanos == 0L && data.transactions.ackedSeq() >= biteSeq) {
            visibleNanos = System.nanoTime();
        }
    }

    @Override
    public void onUseItem(Actions.Use u) {
        if (biteSeq < 0L) {
            return;
        }
        long now = System.nanoTime();
        long visible = visibleNanos;
        biteSeq = -1L;
        if (visible == 0L) {
            return;  // reeled in before the bite could be seen: not a reaction to it
        }
        double ms = (now - visible) / 1.0E6;
        fast[next] = ms < maxMillis;
        next = (next + 1) % fast.length;
        count = Math.min(count + 1, fast.length);
        int n = 0;
        for (int i = 0; i < count; i++) {
            if (fast[i]) {
                n++;
            }
        }
        if (telemetryEnabled()) {
            telemetry(json.begin().put("ms", ms, 1).put("fast", n).put("of", count).end());
        }
        if (fast[(next + fast.length - 1) % fast.length] && n >= 4) {
            flag(1.0, json.begin().put("ms", ms, 1).put("fast", n).put("of", count).end());
        }
    }

    @Override
    public void onFlying(FlyingContext c) {
        if (biteSeq >= 0L && System.nanoTime() - biteNanos > BITE_TIMEOUT_NANOS) {
            biteSeq = -1L;
        }
    }
}
