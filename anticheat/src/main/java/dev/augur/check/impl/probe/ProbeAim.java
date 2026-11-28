package dev.augur.check.impl.probe;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.data.TrackedEntity;
import dev.augur.probe.AimProbe;
import dev.augur.util.BettingMartingale;
import dev.augur.util.MathUtil;

/**
 * Aim probe: does the player's rotation follow a random shift of the opponent faster than a human
 * can see it?
 *
 * <p>{@link AimProbe} moves the opponent, in this player's packets only, a small angle to one side
 * picked by a fair coin. A transaction ping follows the shifted packet at once, so the answer to it
 * proves the shift was processed, and arrives in the same client frame: the first movement packet
 * after that answer is the first tick that can show a response (window tick 1). The
 * response {@code R} is the rotation over window ticks 1 and 2, measured against the bearing to the
 * opponent as the client renders it <em>without</em> the probe (which follows from packets that do
 * not depend on the coin), optionally minus the same quantity over the two ticks before. Those two
 * ticks end at most ~50-100 ms after the shift could first be on the screen, before any human
 * visuomotor response, so for a human hand {@code R} is independent of the coin, whatever the aim
 * style, latency or skill. A client that aims from its world state follows the shift in those same
 * ticks.</p>
 *
 * <p>Which rendered view to measure against (the late, early or middle bound of the client's
 * interpolation) and whether to subtract the pre-window trend are chosen per player: the estimator
 * whose past responses followed the past coins most clearly. The choice uses earlier probes only,
 * so it cannot depend on the current coin.</p>
 *
 * <p>Each probe gives {@code X = coin * clip(R / (scale * shift))} in [-1, 1], with mean zero for
 * any human, and a {@link BettingMartingale} bets on {@code X > 0}. Ville's inequality bounds the
 * probability that a human player's wealth ever reaches {@code 1/alpha} by {@code alpha}, over the
 * whole session. That bound is the false-positive rate: it comes from the randomization, not from
 * calibration data.</p>
 *
 * <p>What it assumes: that no legitimate client turns the camera in response to another entity's
 * rendered position within ~100 ms. Vanilla never rotates the camera by itself in combat.</p>
 */
public final class ProbeAim extends Check {
    /**
     * Baseline variants: the bearing change of the late, early or middle interpolation bound, of
     * this tick or the one before (clients that aim before their entities interpolate).
     */
    private static final int VIEWS = 6;
    /** Estimators: baseline x (no trend, minus trend). */
    private static final int ESTIMATORS = VIEWS * 2;
    /** Movement that rules out an idle tick before a packet (a moving vanilla client sends every tick). */
    private static final double MOVING = 0.005;

    private final AimProbe probe;
    private final double scale;
    private final double logThreshold;
    private final double alpha;
    private final BettingMartingale test;

    // Per view: residual rotation of the last two movement packets and the bearing of the last one.
    private final double[] pre1 = new double[VIEWS];
    private final double[] pre2 = new double[VIEWS];
    private final double[] lastBearing = new double[3];
    private final double[] bearing = new double[3];
    private final double[] lastChange = new double[3];
    private boolean lastChangeKnown;
    private final double[] r = new double[VIEWS];
    private boolean lastMoving;
    private boolean pre1Valid;
    private boolean pre2Valid;
    private boolean lastBearingKnown;
    private int lastBearingTarget = -1;
    private long prevAcked = Long.MIN_VALUE;
    private long prevNanos = Long.MIN_VALUE;

    // Past squared responses (in shift sizes) of each estimator, for the choice.
    private final double[] sumSq = new double[ESTIMATORS];
    private final double[] sumSigned = new double[ESTIMATORS];
    private final double[] g = new double[ESTIMATORS];
    private int windowsSeen;

    // Active window.
    private boolean windowActive;
    private int windowSign;
    private double windowDelta;
    private int windowTicks;
    private final double[] windowSum = new double[VIEWS];
    private final double[] windowPre = new double[VIEWS];

    private int observations;
    private int dropped;
    private double sumGain;
    private double sumGain2;
    private int sinceTelemetry;
    private int lastEstimator;

    public ProbeAim(PlayerData data, CheckConfig config) {
        super(data, "Probe", "Aim", config, 1.0, 0.01);
        this.probe = data.aimProbe;
        this.scale = config.getDouble("response-scale", 1.5);
        this.alpha = config.getDouble("alpha", 1.0E-6);
        this.logThreshold = BettingMartingale.threshold(alpha);
        this.test = new BettingMartingale(config.getDouble("max-bet", 0.5), config.getInt("warmup", 8),
                config.getDouble("warmup-bet", 0.1));
    }

    @Override
    public void onFlying(FlyingContext c) {
        if (probe == null || !probe.enabled()) {
            return;
        }
        // Two window ticks must be two client ticks. A packet arriving late may follow an idle tick
        // (the client sent nothing); a client that moved in this packet and the previous one sent
        // every tick in between, however the network bunched them.
        double moved = c.validDelta ? Math.abs(c.dx) + Math.abs(c.dy) + Math.abs(c.dz) : 0.0;
        boolean moving = moved >= MOVING;
        boolean consecutive = !c.idleGap || (moving && lastMoving);
        lastMoving = moving;
        boolean usable = !c.teleport && consecutive && (!c.rotationChanged || c.rotationDeltaValid)
                && !data.isExempt();
        double d = c.rotationChanged ? c.deltaYaw : 0.0;

        // Residual rotation per view: the yaw change minus the change of the bearing to the
        // opponent's unshifted rendered position.
        int target = data.combatTargetId();
        TrackedEntity opp = target >= 0 ? data.entities.get(target) : null;
        boolean bearingKnown = false;
        if (opp != null && opp.hasView()) {
            double eyeX = c.validDelta ? c.lastX : c.x;
            double eyeZ = c.validDelta ? c.lastZ : c.z;
            double lx = opp.trueLateX() - eyeX;
            double lz = opp.trueLateZ() - eyeZ;
            double ex = opp.trueEarlyX() - eyeX;
            double ez = opp.trueEarlyZ() - eyeZ;
            if (lx * lx + lz * lz > 0.25 && ex * ex + ez * ez > 0.25) {
                bearing[0] = MathUtil.yawTowards(lx, lz);
                bearing[1] = MathUtil.yawTowards(ex, ez);
                bearing[2] = MathUtil.yawTowards(0.5 * (lx + ex), 0.5 * (lz + ez));
                bearingKnown = true;
            }
        }
        if (bearingKnown && lastBearingKnown && target == lastBearingTarget) {
            for (int v = 0; v < 3; v++) {
                double change = MathUtil.wrapDegrees(bearing[v] - lastBearing[v]);
                r[v] = d - change;
                r[3 + v] = d - (lastChangeKnown ? lastChange[v] : change);
                lastChange[v] = change;
            }
            lastChangeKnown = true;
        } else {
            usable = false;
            lastChangeKnown = false;
            for (int v = 0; v < VIEWS; v++) {
                r[v] = 0.0;
            }
        }
        lastBearingKnown = bearingKnown;
        System.arraycopy(bearing, 0, lastBearing, 0, 3);
        lastBearingTarget = target;

        if (windowActive) {
            if (!usable) {
                windowActive = false;
                dropped++;
            } else {
                for (int v = 0; v < VIEWS; v++) {
                    windowSum[v] += r[v];
                }
                windowTicks++;
                if (windowTicks == 2) {
                    finish();
                    windowActive = false;
                }
            }
        }
        if (!windowActive) {
            // A probe is armed at the later of two moments: the client answered the transaction
            // sent before it, and the probe was sent. The first movement packet after that is
            // window tick 1. A probe already armed at the previous packet is stale (its first tick
            // went by during another window) and is dropped, never moved to a later window.
            AimProbe.Event e;
            boolean armed = false;
            int sign = 0;
            double delta = 0.0;
            while ((e = probe.peek()) != null && e.seq < c.ackedSeq) {
                boolean stale = e.seq < prevAcked && e.createdNanos <= prevNanos;
                if (armed || stale) {
                    dropped++;
                }
                if (!stale) {
                    armed = true;
                    sign = e.sign;
                    delta = e.deltaDegrees;
                } else {
                    armed = false;
                }
                probe.pop();
            }
            if (armed) {
                if (usable && pre1Valid && pre2Valid && delta > 1.0E-6) {
                    windowActive = true;
                    windowSign = sign;
                    windowDelta = delta;
                    windowTicks = 1;
                    for (int v = 0; v < VIEWS; v++) {
                        windowPre[v] = pre1[v] + pre2[v];
                        windowSum[v] = r[v];
                    }
                } else {
                    dropped++;
                }
            }
        }
        System.arraycopy(pre1, 0, pre2, 0, VIEWS);
        System.arraycopy(r, 0, pre1, 0, VIEWS);
        pre2Valid = pre1Valid;
        pre1Valid = usable;
        prevAcked = c.ackedSeq;
        prevNanos = c.nanos;
    }

    private void finish() {
        for (int v = 0; v < VIEWS; v++) {
            g[2 * v] = windowSum[v] / windowDelta;
            g[2 * v + 1] = (windowSum[v] - windowPre[v]) / windowDelta;
        }
        // Choose the estimator from earlier probes only: the one whose past responses followed the
        // coins most clearly (largest mean over spread). The middle view without trend at first.
        int k = 4 % ESTIMATORS;
        if (windowsSeen >= 30) {
            double best = -Double.MAX_VALUE;
            for (int i = 0; i < ESTIMATORS; i++) {
                double z = sumSigned[i] / Math.sqrt(sumSq[i] + 1.0E-9);
                if (z > best) {
                    best = z;
                    k = i;
                }
            }
        }
        lastEstimator = k;
        double gain = windowSign * g[k];
        double x = Math.max(-1.0, Math.min(1.0, gain / scale));
        double logK = test.observe(x);
        for (int i = 0; i < ESTIMATORS; i++) {
            double gi = Math.max(-10.0, Math.min(10.0, g[i]));
            sumSq[i] = sumSq[i] * 0.998 + gi * gi;
            sumSigned[i] = sumSigned[i] * 0.998 + windowSign * gi;
        }
        windowsSeen++;
        observations++;
        double gc = Math.max(-5.0, Math.min(5.0, gain));
        sumGain += gc;
        sumGain2 += gc * gc;
        if (telemetryEnabled() && ++sinceTelemetry >= 20) {
            sinceTelemetry = 0;
            telemetry(details(logK).end());
        }
        if (logK >= logThreshold) {
            flag(1.0, details(logK).put("alpha", alpha, 9).end());
            test.reset();
        }
    }

    private dev.augur.util.Json details(double logK) {
        double mean = observations == 0 ? 0.0 : sumGain / observations;
        double var = observations < 2 ? 0.0 : Math.max(0.0, sumGain2 / observations - mean * mean);
        double se = observations < 2 ? 0.0 : Math.sqrt(var / observations);
        return json.begin()
                .put("probes", observations)
                .put("dropped", dropped)
                .put("logK", logK, 2)
                .put("meanX", test.mean(), 3)
                .put("gain", mean, 3)
                .put("gainSe", se, 3)
                .put("estimator", lastEstimator)
                .put("bet", test.nextBet(), 3);
    }

    @Override
    public void onReset() {
        windowActive = false;
        pre1Valid = false;
        pre2Valid = false;
        lastBearingKnown = false;
        lastChangeKnown = false;
        lastMoving = false;
    }
}
