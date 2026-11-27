package dev.augur.check.impl.packet;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;

/**
 * Transaction withholding (disablers, ping spoof): holding back the answers to Augur's pings while
 * the rest of the connection keeps flowing, which would freeze every latency-compensated check on
 * a stale view (knockback never "arrives", old reach positions stay valid).
 *
 * <p>The vanilla client answers a KEEP_ALIVE on its network thread the moment it is decoded, and a
 * transaction PING on its main thread at the start of the next frame, before that frame's ticks.
 * Both share one ordered stream, so when a keepalive reply arrives every ping sent before that
 * keepalive is already queued on the client's main thread. At most one frame of ticks (vanilla
 * caps catch-up at 10 ticks per frame) can pass before those pings are answered. A client that
 * sends many more movement ticks after the keepalive reply without answering them is holding the
 * pings back on purpose.</p>
 */
public final class WithheldTransactions extends Check {
    private final int maxTicks;
    private long owed = -1L;
    private int ticks;
    private boolean flagged;

    public WithheldTransactions(PlayerData data, CheckConfig config) {
        super(data, "Disabler", "Transaction", config, 1.0, 0.01);
        this.maxTicks = config.getInt("max-ticks", 20);
    }

    @Override
    public void onKeepAlive(long precedingPingSeq) {
        if (precedingPingSeq >= 0L && data.transactions.ackedSeq() < precedingPingSeq && precedingPingSeq > owed) {
            owed = precedingPingSeq;
            ticks = 0;
            flagged = false;
        }
    }

    @Override
    public void onPong(boolean known, boolean inOrder) {
        if (owed >= 0L && data.transactions.ackedSeq() >= owed) {
            owed = -1L;
        }
    }

    @Override
    public void onFlying(FlyingContext c) {
        if (owed < 0L || c.teleport) {
            return;
        }
        if (++ticks > maxTicks && !flagged && !data.isExempt()) {
            flagged = true;
            flag(1.0, json.begin()
                    .put("ticks", ticks)
                    .put("owed", owed)
                    .put("acked", data.transactions.ackedSeq())
                    .put("pending", data.transactions.pendingCount())
                    .end());
        }
    }

    @Override
    public void onReset() {
        // Teleports and respawns do not affect transaction ordering; keep tracking.
    }
}
