package dev.augur.check.impl.aim;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.util.MathUtil;

/**
 * Event-locked reaction to the target reversing its sideways motion (a strafe switch, a
 * knockback). A hand needs a visuomotor delay (~150-250 ms) before the rotation speed changes at
 * all; an aim assist that re-aims from the current target position responds in the very next
 * tick, however small and smooth its per-tick gain.
 *
 * <p>Found with a real client: Wurst's AimAssist feeds whole degrees into the mouse counts, so at
 * sensitivity 0.5 it closes only ~15% of the error per tick. That low-gain pursuit has no dead time,
 * but its smeared response looks like a human's delayed one in Aim/Smooth's regression and its
 * rotations sit on the sensitivity grid. Locked to reversals the difference is plain: the assist's
 * rotation speed has already changed 1-2 ticks after the target's did, a hand's has not.</p>
 *
 * <p>For each reversal (the target's bearing rate changes sign by at least {@code min-change}
 * degrees per tick after a steady stretch, the new motion persists, and the player's own motion
 * stays steady around it) the response ratio {@code r(k) = (v(t+k) - v_before) / dw} is taken,
 * where {@code v} is the yaw change per tick and {@code dw} the change of the target's bearing rate.
 * The early response is {@code r(0) + r(1)}; a delayed reaction leaves it at zero apart from noise.
 * Flagged when, over at least {@code min-events} reversals (exponentially forgotten), the mean early
 * response is above {@code min-early}, significant ({@code t >= min-t}) and not small against the
 * late response {@code r(3..6)}.</p>
 */
public final class AimReaction extends Check {
    private static final int H = 16;
    private static final int AFTER = 7;

    private final int combatTicks;
    private final double maxDistance;
    private final double minChange;
    private final int minEvents;
    private final double minEarly;
    private final double minT;
    private final double minLateFraction;
    private final double forget;

    private final double[] wT = new double[H];
    private final double[] wS = new double[H];
    private final double[] v = new double[H];
    private long count;

    private boolean haveLast;
    private long lastTick;
    private int lastTarget = -1;
    private double lastEyeX;
    private double lastEyeZ;
    private double lastTargetX;
    private double lastTargetZ;

    // Exponentially forgotten sums over events.
    private double w;
    private double sumEarly;
    private double sumEarly2;
    private double sumLate;
    private int events;
    private int sinceEvaluate;
    private int candidates;
    private int rejectedSteady;
    private int rejectedPersist;
    private int rejectedSelf;

    public AimReaction(PlayerData data, CheckConfig config) {
        super(data, "Aim", "Reaction", config, 1.5, 0.02);
        this.combatTicks = config.getInt("combat-ticks", 40);
        this.maxDistance = config.getDouble("max-distance", 6.0);
        this.minChange = config.getDouble("min-change", 1.5);
        this.minEvents = config.getInt("min-events", 30);
        this.minEarly = config.getDouble("min-early", 0.1);
        this.minT = config.getDouble("min-t", 3.5);
        this.minLateFraction = config.getDouble("min-late-fraction", 0.25);
        this.forget = 1.0 - 1.0 / Math.max(10.0, config.getDouble("memory-events", 80));
    }

    private int at(long i) {
        return (int) Math.floorMod(i, (long) H);
    }

    @Override
    public void onFlying(FlyingContext c) {
        if (data.isExempt() || c.teleport || data.ticksSinceAttack() > combatTicks || !c.targetViewKnown) {
            haveLast = false;
            return;
        }
        double tx = c.targetTrueX;
        double tz = c.targetTrueZ;
        double eyeX = c.validDelta ? c.lastX : c.x;
        double eyeZ = c.validDelta ? c.lastZ : c.z;
        double dx = tx - eyeX;
        double dz = tz - eyeZ;
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist > maxDistance || dist < 0.8 || !c.rotationChanged && c.deltaYaw != 0.0) {
            haveLast = false;
            return;
        }
        if (haveLast && c.tick == lastTick + 1 && c.targetId == lastTarget) {
            double bearing = MathUtil.yawTowards(dx, dz);
            double bearingOldEye = MathUtil.yawTowards(tx - lastEyeX, tz - lastEyeZ);
            double bearingOld = MathUtil.yawTowards(lastTargetX - lastEyeX, lastTargetZ - lastEyeZ);
            int i = at(count);
            wT[i] = MathUtil.wrapDegrees(bearingOldEye - bearingOld);
            wS[i] = MathUtil.wrapDegrees(bearing - bearingOldEye);
            v[i] = c.deltaYaw;
            count++;
            if (count >= 3 + 1 + AFTER) {
                examine(count - AFTER);
            }
        } else {
            count = 0;
        }
        haveLast = true;
        lastTick = c.tick;
        lastTarget = c.targetId;
        lastEyeX = eyeX;
        lastEyeZ = eyeZ;
        lastTargetX = tx;
        lastTargetZ = tz;
    }

    /** Is tick {@code t} (with 3 before and AFTER-1 after in the buffer) a clean reversal? */
    private void examine(long t) {
        double pre = (wT[at(t - 1)] + wT[at(t - 2)] + wT[at(t - 3)]) / 3.0;
        double now = wT[at(t)];
        double dw = now - pre;
        if (Math.abs(dw) < minChange || Math.signum(now) == Math.signum(pre) || Math.abs(pre) < 0.3) {
            return;
        }
        candidates++;
        // Sudden: steady before, and the new direction persists.
        double steady = 0.7 * Math.abs(dw);
        if (Math.abs(wT[at(t - 1)] - wT[at(t - 2)]) > steady || Math.abs(wT[at(t - 2)] - wT[at(t - 3)]) > steady) {
            rejectedSteady++;
            return;
        }
        for (int k = 1; k <= 2; k++) {
            if (Math.signum(wT[at(t + k)]) != Math.signum(now)) {
                rejectedPersist++;
                return;
            }
        }
        // The player's own motion must stay steady, or its compensation would mix in.
        double preS = (wS[at(t - 1)] + wS[at(t - 2)] + wS[at(t - 3)]) / 3.0;
        for (int k = -1; k <= 1; k++) {
            if (Math.abs(wS[at(t + k)] - preS) > 0.6 * Math.abs(dw)) {
                rejectedSelf++;
                return;
            }
        }
        double preV = (v[at(t - 1)] + v[at(t - 2)] + v[at(t - 3)]) / 3.0;
        double early = (v[at(t)] - preV) / dw + (v[at(t + 1)] - preV) / dw;
        double late = 0.0;
        for (int k = 3; k <= 6; k++) {
            late += (v[at(t + k)] - preV) / dw;
        }
        late /= 4.0;
        // Bound single events (flicks and misreads would dominate).
        early = Math.max(-2.0, Math.min(2.0, early));
        late = Math.max(-2.0, Math.min(2.0, late));

        w = w * forget + 1.0;
        sumEarly = sumEarly * forget + early;
        sumEarly2 = sumEarly2 * forget + early * early;
        sumLate = sumLate * forget + late;
        events++;
        if (++sinceEvaluate >= 5 && (events >= minEvents || telemetryEnabled())) {
            sinceEvaluate = 0;
            evaluate();
        }
    }

    private void evaluate() {
        double mean = sumEarly / w;
        double var = Math.max(1.0E-9, sumEarly2 / w - mean * mean);
        double nEff = w;
        double t = mean / Math.sqrt(var / nEff);
        double late = sumLate / w;
        if (telemetryEnabled()) {
            telemetry(json.begin().put("early", mean, 3).put("late", late, 3).put("t", t, 2)
                    .put("events", events).put("nEff", nEff, 1).put("candidates", candidates)
                    .put("rejSteady", rejectedSteady).put("rejPersist", rejectedPersist).put("rejSelf", rejectedSelf)
                    .end());
        }
        if (events >= minEvents && mean >= minEarly && t >= minT && mean >= minLateFraction * late) {
            flag(1.0, json.begin().put("early", mean, 3).put("late", late, 3).put("t", t, 2)
                    .put("events", events).end());
        }
    }

    @Override
    public void onReset() {
        haveLast = false;
        count = 0;
    }
}
