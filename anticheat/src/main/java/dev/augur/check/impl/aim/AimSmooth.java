package dev.augur.check.impl.aim;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.AttackRecord;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.data.TrackedEntity;
import dev.augur.util.MathUtil;
import dev.augur.util.OnlineRegression;

/**
 * Aim-assist detection from how rotation responds to target motion.
 *
 * <p>Every combat tick we split the change in the target's bearing into the part caused by the
 * <em>target</em> moving ({@code wT}) and the part caused by the <em>player</em> moving
 * ({@code wS}), using the target position the player's client was rendering when it chose this
 * tick's rotation (the interpolated view before this tick's interpolation step). We then fit</p>
 *
 * <pre>  deltaYaw(t) = a*e(t) + sum_k c_k*wT(t-k) + sum_k s_k*wS(t-k) + const</pre>
 *
 * <p>where {@code e(t)} is the bearing error against the previous rotation. The step response to
 * a target movement after {@code k} ticks is {@code a + c_k}. A human only sees the target after
 * a visuomotor delay (~150-250 ms), so the immediate response {@code R0 = a + c_0} is ~0, while
 * own movement is compensated immediately. An aim assist recomputes the rotation from the current
 * target position every tick, so {@code R0} equals its per-tick smoothing gain. The fit is kept as
 * exponentially forgotten sufficient statistics (~20 s memory) and flagged when {@code R0} is both
 * large and statistically significant.</p>
 *
 * <p>Under latency the server's estimate of which target frame the client rendered is uncertain
 * by about a tick, which smears an assist's same-tick response into lag 1. Human visuomotor delay
 * (3+ ticks) leaves lag 1 empty too, so the early response {@code R0 + R1} (both within 50 ms) is a
 * second verdict when a real same-tick component is present too ({@code R0 >= 0.3}): in the
 * harness, legit sessions reach ~0.71 on it only with R0 below 0.3, while a strong assist sits at
 * 0.86 or more with R0 above 0.5.</p>
 *
 * <p>Optionally ({@code exclude-knockback}) target motion right after the target was knocked back
 * is excluded: a hit pushes the target along the attacker's own aim, so that motion is partly a
 * consequence of the rotation rather than a stimulus for it. It costs a lot of samples against
 * players who hit often, so it is off by default.</p>
 *
 * <p>Also reported (telemetry): rotation smoothness (mean |acceleration| / mean |velocity|) and the
 * rate of small pre-attack micro-corrections that land the crosshair on the target centre.</p>
 */
public final class AimSmooth extends Check {
    private final boolean midpoint;
    private static final int K = 6;
    private static final int S = 2;
    private static final int IDX_E = 0;
    private static final int IDX_WT0 = 1;
    private static final int IDX_WS0 = IDX_WT0 + K + 1;
    private static final int P = IDX_WS0 + S + 1 + 1;

    private final int combatTicks;
    private final double maxDistance;
    private final int evaluateEvery;
    private final double minSamples;
    private final double minResponse;
    private final double minEarlyResponse;
    private final double minEarlyR0;
    private final double minDelayed;
    private final double minPersist;
    private static final int[] EARLY_IDX = {IDX_E, IDX_WT0, IDX_WT0 + 1};
    private static final double[] EARLY_W = {2.0, 1.0, 1.0};
    private final double minT;
    private final double minLockResponse;
    private final double minLockT;
    private final double minLockEarly;
    private final double maxError;
    private final double maxVelocity;
    private final boolean excludeKnockback;
    private final boolean trace;

    private final OnlineRegression regression;
    private final double[] x = new double[P];
    private final double[] wt = new double[K + 1];
    private final double[] ws = new double[S + 1];
    private int history;
    private int sinceEvaluate;

    private boolean haveLast;
    private long lastTick;
    private int lastTarget = -1;
    private double lastEyeX;
    private double lastEyeZ;
    private double lastTargetX;
    private double lastTargetZ;
    private double lastDeltaYaw;

    private double sumAbsAccel;
    private double sumAbsVel;
    private int attacksSeen;
    private int microCorrections;
    private long excluded;

    public AimSmooth(PlayerData data, CheckConfig config) {
        super(data, "Aim", "Smooth", config, 1.5, 0.03);
        this.combatTicks = config.getInt("combat-ticks", 40);
        this.maxDistance = config.getDouble("max-distance", 6.0);
        this.evaluateEvery = config.getInt("evaluate-every", 40);
        this.minSamples = config.getDouble("min-samples", 200);
        this.minResponse = config.getDouble("min-response", 0.45);
        this.minEarlyResponse = config.getDouble("min-early-response", 0.85);
        this.minEarlyR0 = config.getDouble("min-early-r0", 0.3);
        this.minDelayed = config.getDouble("min-delayed-response", 0.2);
        this.minPersist = config.getDouble("min-persist", 0.6);
        this.minT = config.getDouble("min-t", 4.0);
        this.minLockResponse = config.getDouble("min-lock-response", 0.8);
        this.minLockT = config.getDouble("min-lock-t", 10.0);
        this.minLockEarly = config.getDouble("min-lock-early", 0.8);
        this.midpoint = config.getBoolean("view-midpoint", false);
        this.maxError = config.getDouble("max-error", 25.0);
        this.maxVelocity = config.getDouble("max-velocity", 20.0);
        this.excludeKnockback = config.getBoolean("exclude-knockback", false);
        this.trace = config.getBoolean("trace", false);
        double memory = config.getDouble("memory-ticks", 500);
        this.regression = new OnlineRegression(P, 1.0 - 1.0 / memory, 1.0E-6);
    }

    @Override
    public void onFlying(FlyingContext c) {
        if (data.isExempt() || c.teleport || data.ticksSinceAttack() > combatTicks || !c.targetViewKnown) {
            haveLast = false;
            return;
        }
        // The client's real view lies between the late and early interpolation bounds.
        // Without the aim probe's shifts (Probe/Aim tests the response to those itself).
        double tx = midpoint ? (c.targetTrueX + c.targetTrueEarlyX) * 0.5 : c.targetTrueX;
        double tz = midpoint ? (c.targetTrueZ + c.targetTrueEarlyZ) * 0.5 : c.targetTrueZ;
        // The rotation of this packet was chosen with the camera where the previous tick left it
        // (vanilla renders frames between ticks, before this tick's movement).
        double eyeX = c.validDelta ? c.lastX : c.x;
        double eyeY = c.validDelta ? c.lastY : c.y;
        double eyeZ = c.validDelta ? c.lastZ : c.z;
        double dx = tx - eyeX;
        double dz = tz - eyeZ;
        double dy = c.targetViewY - (eyeY + 1.62 * data.eyeScale());
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (dist > maxDistance || dist < 0.6) {
            haveLast = false;
            return;
        }

        if (trace && telemetryEnabled()) {
            telemetry(json.begin()
                    .put("trace", true)
                    .put("tick", c.tick)
                    .put("yaw", c.yaw, 5).put("pitch", c.pitch, 5)
                    .put("dYaw", c.deltaYaw, 5).put("dPitch", c.deltaPitch, 5)
                    .put("px", c.x, 4).put("pz", c.z, 4)
                    .put("lx", tx, 4).put("lz", tz, 4)
                    .put("dist", dist, 3)
                    .put("atk", c.attacksThisTick)
                    .put("ackLag", c.sentSeq - c.ackedSeq)
                    .end());
        }

        if (haveLast && c.tick == lastTick + 1 && c.targetId == lastTarget) {
            double bearing = MathUtil.yawTowards(dx, dz);
            double bearingOldEye = MathUtil.yawTowards(tx - lastEyeX, tz - lastEyeZ);
            double bearingOld = MathUtil.yawTowards(lastTargetX - lastEyeX, lastTargetZ - lastEyeZ);
            double wTarget = MathUtil.wrapDegrees(bearingOldEye - bearingOld);
            double wSelf = MathUtil.wrapDegrees(bearing - bearingOldEye);
            double error = MathUtil.wrapDegrees(bearing - c.lastYaw);

            System.arraycopy(wt, 0, wt, 1, K);
            System.arraycopy(ws, 0, ws, 1, S);
            wt[0] = wTarget;
            ws[0] = wSelf;
            history++;

            double v = c.deltaYaw;
            sumAbsAccel += Math.abs(v - lastDeltaYaw);
            sumAbsVel += Math.abs(v);

            // Only fine tracking is informative: an assist acts inside its FOV, and ballistic flicks
            // are large, delayed and nonlinear (they would dominate the residual variance).
            TrackedEntity target = excludeKnockback ? data.entities.get(c.targetId) : null;
            boolean knockback = target != null && c.tick <= target.knockbackUntilTick;
            if (knockback) {
                excluded++;
            }
            if (history > K && !knockback && Math.abs(v) < maxVelocity && Math.abs(error) < maxError) {
                x[IDX_E] = error;
                System.arraycopy(wt, 0, x, IDX_WT0, K + 1);
                System.arraycopy(ws, 0, x, IDX_WS0, S + 1);
                x[P - 1] = 1.0;
                regression.add(x, v);
                if (++sinceEvaluate >= evaluateEvery) {
                    sinceEvaluate = 0;
                    evaluate();
                }
            }
        } else {
            history = 0;
        }

        haveLast = true;
        lastTick = c.tick;
        lastTarget = c.targetId;
        lastEyeX = eyeX;
        lastEyeZ = eyeZ;
        lastTargetX = tx;
        lastTargetZ = tz;
        lastDeltaYaw = c.deltaYaw;
    }

    @Override
    public void onAttackResolved(AttackRecord atk, FlyingContext c) {
        if (data.isExempt() || !atk.preHadRotation || !atk.targetViewKnown) {
            return;
        }
        double ex = atk.x;
        double ey = atk.y + 1.62 * data.eyeScale();
        double ez = atk.z;
        double errBefore = MathUtil.angleTo(atk.prevYaw, atk.prevPitch, ex, ey, ez,
                atk.targetViewX, atk.targetViewY, atk.targetViewZ);
        double errAt = MathUtil.angleTo(atk.preYaw, atk.prePitch, ex, ey, ez,
                atk.targetViewX, atk.targetViewY, atk.targetViewZ);
        double step = MathUtil.hypot(atk.preDeltaYaw, atk.preDeltaPitch);
        attacksSeen++;
        if (step > 0.0 && step < 1.5 && errAt < errBefore && errAt < 1.5) {
            microCorrections++;
        }
    }

    private void evaluate() {
        double n = regression.weight();
        if (n < minSamples || !regression.solve()) {
            return;
        }
        double r0 = regression.coefficient(IDX_E) + regression.coefficient(IDX_WT0);
        double se = regression.standardErrorOfSum(IDX_E, IDX_WT0);
        double t = se > 0.0 ? r0 / se : 0.0;
        double r1 = regression.coefficient(IDX_E) + regression.coefficient(IDX_WT0 + 1);
        double r4 = regression.coefficient(IDX_E) + regression.coefficient(IDX_WT0 + 4);
        double self0 = regression.coefficient(IDX_E) + regression.coefficient(IDX_WS0);
        double smoothness = sumAbsVel > 0.0 ? sumAbsAccel / sumAbsVel : Double.NaN;
        double microRate = attacksSeen > 0 ? (double) microCorrections / attacksSeen : Double.NaN;
        double early = r0 + r1;
        double seEarly = regression.standardErrorOfCombination(EARLY_IDX, EARLY_W);
        double tEarly = seEarly > 0.0 ? early / seEarly : 0.0;
        // Real tracking, human or assisted, still responds after 200 ms (lag 4). A large same-tick
        // "response" without that is coupling (e.g. self-motion the model attributes to the
        // target), not aim.
        boolean tracking = r4 >= minDelayed;
        // An assist recomputes its aim every tick, so its response persists into lag 1. A lag-0
        // "response" cancelled at lag 1 is a one-tick timing misalignment, not tracking.
        boolean verdict = tracking && ((r0 >= minResponse && early >= minPersist && t >= minT)
                || (early >= minEarlyResponse && r0 >= minEarlyR0 && tEarly >= minT));
        // An aim lock re-aims completely in the same tick: nothing is left to correct 200 ms later,
        // so the lag-4 test above does not apply. A near-complete, highly significant same-tick
        // response is a lock (legit players and opponents: r0 at most 0.66 with t 4 in the 0.6.0
        // runs; the aim-lock bot 0.89-0.98 with t 13-18).
        boolean lock = r0 >= minLockResponse && t >= minLockT && early >= minLockEarly;
        verdict |= lock;

        if (telemetryEnabled()) {
            telemetry(json.begin()
                    .put("r0", r0, 3)
                    .put("t", t, 2)
                    .put("r1", r1, 3)
                    .put("r4", r4, 3)
                    .put("early", early, 3)
                    .put("tEarly", tEarly, 2)
                    .put("self0", self0, 3)
                    .put("samples", n, 0)
                    .put("knockbackExcluded", excluded)
                    .put("smoothness", smoothness, 3)
                    .put("microRate", microRate, 3)
                    .put("verdict", verdict)
                    .put("lock", lock)
                    .end());
        }
        if (verdict) {
            flag(1.0, json.begin()
                    .put("response", r0, 3)
                    .put("t", t, 2)
                    .put("early", early, 3)
                    .put("tEarly", tEarly, 2)
                    .put("delayedResponse", r4, 3)
                    .put("samples", n, 0)
                    .put("smoothness", smoothness, 3)
                    .put("microRate", microRate, 3)
                    .end());
        }
    }

    @Override
    public void onReset() {
        haveLast = false;
        history = 0;
    }
}
