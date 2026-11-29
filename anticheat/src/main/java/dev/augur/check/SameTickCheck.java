package dev.augur.check;

import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PacketKind;
import dev.augur.data.PlayerData;
import dev.augur.sim.PredictionResult;

/**
 * Base for invariants about the order of packets <em>inside one client tick</em>.
 *
 * <p>The packets between two movement packets usually belong to one client tick, but a 1.21.1
 * client sends no movement packet for a tick in which it neither moved nor rotated, so two ticks
 * can share a segment. A pong also separates ticks: the client answers pings at the start of a
 * frame, never in the middle of a tick. A candidate found in a segment is therefore only flagged
 * when the segment provably holds a single tick: the player moved before it and the closing
 * movement packet is explained by exactly one simulated tick (no skipped-tick hypothesis).</p>
 *
 * <p>Moving means 0.05 blocks per tick horizontally or, since 0.9.0, vertically: a falling or
 * rising player changes height by at least 0.07 blocks per tick away from the apex, far above the
 * 2e-4 block threshold below which vanilla skips the movement packet, so a mace player dropping
 * straight onto a target gets the same proof as one running at it.</p>
 */
public abstract class SameTickCheck extends Check {
    private static final double MOVING = 0.05;

    private String candidate;
    private String closing;
    private boolean movingBefore;

    protected SameTickCheck(PlayerData data, String name, String type, CheckConfig config,
                            double defaultAlertVl, double defaultDecayPerSecond) {
        super(data, name, type, config, defaultAlertVl, defaultDecayPerSecond);
    }

    /** Records an impossible same-tick order (first one per segment wins). */
    protected final void candidate(String detailsJson) {
        if (candidate == null) {
            candidate = detailsJson;
        }
    }

    /** A new segment starts: forget per-tick state. */
    protected abstract void resetSegment();

    /** Any other packet kind of the segment, in stream order. */
    protected void observe(int kind) {
    }

    /** The segment's closing movement packet arrived: last chance to report a candidate. */
    protected void closeSegment() {
    }

    /** Horizontal or vertical motion that rules out an idle (packet-less) tick next to it. */
    protected static boolean moving(FlyingContext c) {
        return c.validDelta && (Math.hypot(c.dx, c.dz) >= MOVING || Math.abs(c.dy) >= MOVING);
    }

    @Override
    public final void onPacketOrder(int kind) {
        if (kind == PacketKind.FLYING) {
            closeSegment();
            closing = candidate;
            candidate = null;
            resetSegment();
        } else if (kind == PacketKind.PONG || kind == PacketKind.TELEPORT_FLYING) {
            candidate = null;
            resetSegment();
        } else {
            observe(kind);
        }
    }

    @Override
    public void onPrediction(PredictionResult r, FlyingContext c) {
        if (closing == null) {
            return;
        }
        String details = closing;
        closing = null;
        boolean moving = moving(c);
        boolean singleTick = r.predicted && r.offset <= r.threshold && !r.usedSkippedTick;
        if (movingBefore && moving && singleTick && !data.isExempt()) {
            flag(1.0, details);
        }
    }

    @Override
    public void onFlying(FlyingContext c) {
        movingBefore = moving(c);
        closing = null;
    }

    @Override
    public void onReset() {
        candidate = null;
        closing = null;
        movingBefore = false;
        resetSegment();
    }
}
