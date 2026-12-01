package dev.augur.check.impl.movement;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.sim.PredictionResult;
import dev.augur.util.BettingMartingale;
import dev.augur.util.MathUtil;

/**
 * Movement correction ("MoveFix", "movement correction: silent"): the keys a silent-rotation
 * client presses are re-chosen every tick relative to the yaw it sends.
 *
 * <p>A kill aura or scaffold that sends rotations the camera never had would fail any prediction
 * engine: the keys are pressed relative to the camera, the physics runs relative to the sent yaw.
 * So the clients translate the player's intended direction into the key combination that comes
 * closest to it relative to the <em>sent</em> yaw. Every packet is then physically perfect, which
 * is why the feature exists: it is what makes silent rotations pass simulation-based checks.</p>
 *
 * <p>It leaves a trace in the keys the engine recovers. The world direction a player keeps moving
 * in (yaw plus key angle, averaged over the last {@code history} ticks) and the yaw of this tick
 * determine which key combination would keep that direction. When that differs from the keys of
 * the previous tick, a re-choosing client switches to it in this very tick; a human keeps the keys
 * (the camera turned, the keys did not). In 14.7 h of recorded real players (OpenAI VPT, per-tick
 * keys and yaw) players switched to the re-chosen keys at 5% of such ticks (at most 17% in one
 * session).</p>
 *
 * <p>Each such tick is an event (switched or kept), scored by a likelihood-ratio CUSUM of rate
 * {@code alt-rate} against {@code null-rate}. Against the VPT recordings the worst session reached
 * a log-ratio of 3.5; the alarm is at {@code ln(1/alpha)} = 13.8. A second rule, <em>flicker</em> (a
 * one-sector key step and straight back on the next tick, both against the yaw: rotation jitter
 * around a sector boundary does that to re-chosen keys), occurred once in those 14.7 hours.</p>
 *
 * <p><b>Experimental, off by default.</b> The re-chosen keys depend on the intended direction,
 * which follows the camera, which the server never sees. When the camera tracks the same target
 * the sent rotation does (a closet aura), the intended direction moves with the sent yaw and the
 * re-chosen keys look like a human's; only a sent rotation that moves on its own (a 360-degree
 * aura, hitting backwards, switching targets) leaves the trace this check measures. The harness
 * bot with movement correction (camera tracking the target) is not separated; Aim/Smooth and
 * Probe/Aim catch it through its rotations.</p>
 *
 * <p>Only ticks whose keys the engine recovered unambiguously count: an exact fit (offset below
 * {@code max-offset}), no wall contact, no stuck block, no fluid, no slowed air movement, and turns
 * of at most {@code max-yaw} degrees (real players' keys do follow fast turns: looking around while
 * walking).</p>
 */
public final class MoveFix extends Check {
    private static final int[][] SECTORS = {{1, 0}, {1, -1}, {0, -1}, {-1, -1}, {-1, 0}, {-1, 1}, {0, 1}, {1, 1}};

    private final double maxOffset;
    private final double minYaw;
    private final double maxYaw;
    private final double p0;
    private final double p1;
    private final double logThreshold;
    private final int history;
    private final int flickerLimit;
    private final int flickerWindow;

    private boolean havePrev;
    private long prevTick;
    private int prevForward;
    private int prevStrafe;
    private double prevYaw;
    private final double[] worldDir = new double[32];
    private int worldCount;

    private double logK;
    private int events;
    private int switched;
    private int totalEvents;
    private int totalSwitched;

    private final long[] flickers = new long[16];
    private int flickerCount;
    private long lastStepTick = Long.MIN_VALUE / 2;
    private double lastStepAlpha;

    public MoveFix(PlayerData data, CheckConfig config) {
        super(data, "Input", "MoveFix", config, 1.0, 0.01);
        this.maxOffset = config.getDouble("max-offset", 5.0E-4);
        this.minYaw = config.getDouble("min-yaw", 1.0);
        this.maxYaw = config.getDouble("max-yaw", 10.0);
        this.p0 = config.getDouble("null-rate", 0.25);
        this.p1 = config.getDouble("alt-rate", 0.7);
        this.logThreshold = BettingMartingale.threshold(config.getDouble("alpha", 1.0E-6));
        this.history = Math.max(2, Math.min(worldDir.length, config.getInt("history", 8)));
        this.flickerLimit = config.getInt("flicker-limit", 4);
        this.flickerWindow = config.getInt("flicker-window-ticks", 400);
    }

    /** Key direction relative to the yaw, in degrees: 0 forward, -90 left, 90 right, 180 back. */
    static double keyAngle(int forward, int strafe) {
        return Math.toDegrees(Math.atan2(-strafe, forward));
    }

    @Override
    public void onPrediction(PredictionResult r, FlyingContext c) {
        boolean determinable = r.predicted && r.offset <= maxOffset && !r.horizontalCollision && !r.stuck
                && !r.fluid && !r.glideUsed && !c.teleport && !c.idleGap && !data.isExempt()
                && (r.predictedOnGround || !(r.input.sneakSlow || r.input.useItem));
        int f = r.input.forward;
        int s = r.input.strafe;
        boolean moving = f != 0 || s != 0;
        if (!determinable || !moving) {
            havePrev = false;
            worldCount = 0;
            return;
        }
        double yaw = r.input.yaw;
        double alpha = keyAngle(f, s);
        if (havePrev && c.tick == prevTick + 1) {
            double dYaw = MathUtil.wrapDegrees(yaw - prevYaw);
            double ay = Math.abs(dYaw);
            boolean changed = f != prevForward || s != prevStrafe;
            if (ay <= maxYaw && worldCount >= history) {
                // The keys that keep the recent world direction, relative to this tick's yaw.
                double sx = 0.0;
                double sz = 0.0;
                for (int i = 0; i < history; i++) {
                    double a = Math.toRadians(worldDir[(worldCount - 1 - i) % worldDir.length]);
                    sx += Math.cos(a);
                    sz += Math.sin(a);
                }
                double psi = Math.toDegrees(Math.atan2(sz, sx));
                int[] pred = nearest(MathUtil.wrapDegrees(psi - yaw));
                if (pred[0] != prevForward || pred[1] != prevStrafe) {
                    if (f == pred[0] && s == pred[1]) {
                        event(true, dYaw);
                    } else if (!changed) {
                        event(false, dYaw);
                    }
                }
            }
            if (changed && ay >= minYaw && ay <= maxYaw) {
                double dAlpha = MathUtil.wrapDegrees(alpha - keyAngle(prevForward, prevStrafe));
                if (Math.abs(Math.abs(dAlpha) - 45.0) < 1.0 && dAlpha * dYaw < 0.0) {
                    // Flicker: one sector step and straight back on the next tick, both against the yaw.
                    if (c.tick == lastStepTick + 1 && Math.abs(dAlpha + lastStepAlpha) < 1.0) {
                        flicker(c.tick, dAlpha, dYaw);
                    }
                    lastStepTick = c.tick;
                    lastStepAlpha = dAlpha;
                }
            }
        } else {
            worldCount = 0;
        }
        worldDir[worldCount % worldDir.length] = yaw + alpha;
        worldCount++;
        havePrev = true;
        prevTick = c.tick;
        prevForward = f;
        prevStrafe = s;
        prevYaw = yaw;
    }

    private static int[] nearest(double rel) {
        int[] best = SECTORS[0];
        double bestErr = Double.MAX_VALUE;
        for (int[] k : SECTORS) {
            double err = Math.abs(MathUtil.wrapDegrees(keyAngle(k[0], k[1]) - rel));
            if (err < bestErr) {
                bestErr = err;
                best = k;
            }
        }
        return best;
    }

    private void event(boolean switchedToRechosen, double dYaw) {
        events++;
        totalEvents++;
        if (switchedToRechosen) {
            switched++;
            totalSwitched++;
        }
        logK = Math.max(0.0, logK + BettingMartingale.bernoulliLogFactor(switchedToRechosen, p0, p1));
        if (telemetryEnabled() && totalEvents % 10 == 0) {
            telemetry(json.begin().put("events", totalEvents).put("switched", totalSwitched)
                    .put("rate", totalSwitched / (double) totalEvents, 3).put("logK", logK, 2).end());
        }
        if (logK >= logThreshold) {
            flag(1.0, json.begin().put("kind", "rechosen").put("events", events).put("switched", switched)
                    .put("rate", switched / (double) events, 3).put("logK", logK, 2).put("dYaw", dYaw, 2).end());
            logK = 0.0;
            events = 0;
            switched = 0;
        }
    }

    private void flicker(long tick, double dAlpha, double dYaw) {
        flickers[flickerCount % flickers.length] = tick;
        flickerCount++;
        int recent = 0;
        for (int i = 0; i < Math.min(flickerCount, flickers.length); i++) {
            if (tick - flickers[i] <= flickerWindow) {
                recent++;
            }
        }
        if (recent >= flickerLimit) {
            flag(1.0, json.begin().put("kind", "flicker").put("flickers", recent).put("window", flickerWindow)
                    .put("dKeys", dAlpha, 1).put("dYaw", dYaw, 2).end());
            flickerCount = 0;
        }
    }

    @Override
    public void onReset() {
        havePrev = false;
        worldCount = 0;
    }
}
