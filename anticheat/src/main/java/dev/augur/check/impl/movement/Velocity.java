package dev.augur.check.impl.movement;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;

/**
 * Knockback (velocity) compliance, correlated through transactions.
 *
 * <p>When an {@code ENTITY_VELOCITY} for the player passes through the encoder it is tagged
 * with the sequence {@code T} of the last ping sent before it. Once the client acknowledges ping
 * {@code T} the velocity <em>may</em> have been applied; once it acknowledges {@code T + 1} it
 * definitely has. The movement packet on which it was applied must equal
 * {@code V + input acceleration}. We look across that window for a tick that explains 100% of the
 * velocity; if none does, the largest velocity scale that explains any tick in the window is the
 * player's effective knockback, and anything clearly below 100% is flagged.</p>
 */
public final class Velocity extends Check {
    private static final int MAX_PENDING = 4;

    private final double tolerance;
    private final double fitTolerance;
    private final double flagRatio;
    private final double minHorizontal;
    private final double verticalTolerance;
    private final double verticalFlagRatio;
    private final int maxWindowTicks;

    private final double[] pvx = new double[MAX_PENDING];
    private final double[] pvy = new double[MAX_PENDING];
    private final double[] pvz = new double[MAX_PENDING];
    private final long[] ptag = new long[MAX_PENDING];
    private final int[] pticks = new int[MAX_PENDING];
    private final double[] pbestK = new double[MAX_PENDING];
    private final double[] pbestRes = new double[MAX_PENDING];
    private final double[] pvertRatio = new double[MAX_PENDING];
    private int pHead;
    private int pCount;

    private final KnockbackFit fit = new KnockbackFit();

    public Velocity(PlayerData data, CheckConfig config) {
        super(data, "Velocity", "Horizontal", config, 3.0, 0.05);
        this.tolerance = config.getDouble("tolerance", 0.003);
        this.fitTolerance = config.getDouble("fit-tolerance", 0.006);
        this.flagRatio = config.getDouble("flag-ratio", 0.98);
        this.minHorizontal = config.getDouble("min-horizontal", 0.1);
        this.verticalTolerance = config.getDouble("vertical-tolerance", 0.003);
        this.verticalFlagRatio = config.getDouble("vertical-flag-ratio", 0.98);
        this.maxWindowTicks = config.getInt("max-window-ticks", 4);
    }

    @Override
    public void onVelocitySent(double vx, double vy, double vz, long tagSeq) {
        if (pCount == MAX_PENDING) {
            pop();
        }
        int i = (pHead + pCount) % MAX_PENDING;
        pvx[i] = vx;
        pvy[i] = vy;
        pvz[i] = vz;
        ptag[i] = tagSeq;
        pticks[i] = 0;
        pbestK[i] = Double.NaN;
        pbestRes[i] = Double.NaN;
        pvertRatio[i] = Double.NaN;
        pCount++;
    }

    @Override
    public void onReset() {
        pCount = 0;
    }

    private void pop() {
        pHead = (pHead + 1) % MAX_PENDING;
        pCount--;
    }

    /**
     * The engine saw a stuck-in-block multiplier, fall flying or fluid physics this tick (outside
     * the fit's land-only model; the engine simulates those ticks itself, knockback included).
     */
    private boolean modelledElsewhere;

    /**
     * The prediction engine explained this tick exactly with a knockback applied (its strict search,
     * pushes from overlapping players included): the client took the full knockback, whatever the
     * simple fit below would make of the movement.
     */
    private boolean engineExplained;

    /**
     * The previous tick was stuck (cobweb, berry bush, powder snow). Vanilla consumes the multiplier
     * one move after the tick that set it, so a web broken just as knockback arrives still slows the
     * next move although neither of the engine's views has the web any more (0.13.0; the bots'
     * cobweb-arena alerts of 0.8.0 and round 13).
     */
    private boolean prevStuck;

    @Override
    public void onPrediction(dev.augur.sim.PredictionResult r, FlyingContext c) {
        modelledElsewhere = r.stuck || prevStuck || r.glide || r.fluid;
        prevStuck = r.stuck;
        engineExplained = r.predicted && r.velocityUsed >= 0 && r.offset <= r.threshold
                && r.relaxation == dev.augur.sim.PredictionResult.Relaxation.NONE;
    }

    @Override
    public void onFlying(FlyingContext c) {
        boolean explained = engineExplained;
        engineExplained = false;
        if (pCount == 0) {
            return;
        }
        // A newer velocity that is already possibly applied supersedes older unresolved ones.
        while (pCount > 1 && c.ackedSeq >= ptag[(pHead + 1) % MAX_PENDING]) {
            pop();
        }
        int i = pHead;
        if (c.ackedSeq < ptag[i]) {
            return;
        }
        boolean definite = c.ackedSeq >= ptag[i] + 1;

        if (data.isExemptMovement() || !c.validDelta || modelledElsewhere) {
            if (definite) {
                pop();
            }
            return;
        }
        if (explained) {
            if (telemetryEnabled()) {
                report(i, c, definite, true);
            }
            pop();
            return;
        }

        double vx = pvx[i];
        double vy = Math.abs(pvy[i]) < KnockbackFit.NEGLIGIBLE ? 0.0 : pvy[i];
        double vz = pvz[i];
        double vh = Math.hypot(vx, vz);

        // Horizontal collision zeroes an axis; the model does not cover it.
        if ((Math.abs(vx) > 0.02 && Math.abs(c.dx) < 1.0E-7) || (Math.abs(vz) > 0.02 && Math.abs(c.dz) < 1.0E-7)) {
            pop();
            return;
        }

        double base = data.movementSpeed() / (data.serverSprinting() ? 1.3 : 1.0);
        fit.fit(c.dx, c.dz, vx, vz, c.yaw, c.lastYaw, c.lastOnGround, base,
                data.blockFriction(), c.attacksThisTick > 0, fitTolerance);

        boolean verticalOk = vy <= 0.0
                || Math.abs(c.dy - vy) <= verticalTolerance
                || (c.lastOnGround && Math.abs(c.dy - 0.42) <= verticalTolerance);
        boolean horizontalOk = vh < minHorizontal || fit.fullResidual <= tolerance;

        if (horizontalOk && verticalOk) {
            if (telemetryEnabled()) {
                report(i, c, definite, true);
            }
            pop();
            return;
        }

        if (!Double.isNaN(fit.bestScale) && (Double.isNaN(pbestK[i]) || fit.bestScale > pbestK[i])) {
            pbestK[i] = fit.bestScale;
            pbestRes[i] = fit.bestScaleResidual;
        }
        if (vy > 0.1 && c.dy > 0.0) {
            double ratio = c.dy / vy;
            if (Double.isNaN(pvertRatio[i]) || Math.abs(ratio - 1.0) < Math.abs(pvertRatio[i] - 1.0)) {
                pvertRatio[i] = ratio;
            }
        }
        pticks[i]++;

        if (!definite && pticks[i] < maxWindowTicks) {
            return;
        }

        if (telemetryEnabled()) {
            report(i, c, definite, false);
        }
        double k = pbestK[i];
        if (vh >= minHorizontal && !Double.isNaN(k) && k < flagRatio) {
            flag(1.0, json.begin()
                    .put("axis", "horizontal")
                    .put("ratio", k, 4)
                    .put("residual", pbestRes[i], 5)
                    .put("velocity", vh, 4)
                    .put("ticks", pticks[i])
                    .end());
        }
        double vr = pvertRatio[i];
        if (vy > 0.1 && !Double.isNaN(vr) && vr < verticalFlagRatio) {
            flag(1.0, json.begin()
                    .put("axis", "vertical")
                    .put("ratio", vr, 4)
                    .put("velocity", vy, 4)
                    .put("ticks", pticks[i])
                    .end());
        }
        pop();
    }

    private void report(int i, FlyingContext c, boolean definite, boolean matched) {
        telemetry(json.begin()
                .put("matched", matched)
                .put("definite", definite)
                .put("vx", pvx[i], 5).put("vy", pvy[i], 5).put("vz", pvz[i], 5)
                .put("dx", c.dx, 5).put("dy", c.dy, 5).put("dz", c.dz, 5)
                .put("fullResidual", fit.fullResidual, 5)
                .put("bestK", pbestK[i], 4)
                .put("vertRatio", pvertRatio[i], 4)
                .put("ground", c.lastOnGround)
                .put("ticks", pticks[i])
                .end());
    }
}
