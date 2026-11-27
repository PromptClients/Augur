package dev.augur.check.impl.aim;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.util.SensitivityEstimator;

/**
 * GCD / sensitivity consistency.
 *
 * <p>Feeds every pitch delta into the shared {@link SensitivityEstimator}. A real mouse produces
 * deltas that sit on one sensitivity grid; trigonometrically computed rotations (aimbots and
 * silent aim without a GCD fix) do not. We flag when, during combat, too few deltas sit on the
 * best grid we can find.</p>
 */
public final class AimSensitivity extends Check {
    private final int evaluateEvery;
    private final int minSamples;
    private final double minOnGrid;
    private final int combatTicks;

    private int sinceEvaluate;
    private double lastStep = Double.NaN;

    public AimSensitivity(PlayerData data, CheckConfig config) {
        super(data, "Aim", "Sensitivity", config, 2.0, 0.02);
        this.evaluateEvery = config.getInt("evaluate-every", 40);
        this.minSamples = config.getInt("min-samples", 60);
        this.minOnGrid = config.getDouble("min-on-grid", 0.6);
        this.combatTicks = config.getInt("combat-ticks", 60);
    }

    @Override
    public void onFlying(FlyingContext c) {
        if (!c.rotationChanged || data.isExempt()) {
            return;
        }
        if (Math.abs(c.pitch) >= 89.9 || Math.abs(c.lastPitch) >= 89.9) {
            return;
        }
        double ap = Math.abs(c.deltaPitch);
        if (ap < 0.005) {
            return;
        }
        SensitivityEstimator est = data.sensitivity;
        est.add(ap);
        if (++sinceEvaluate < evaluateEvery) {
            return;
        }
        sinceEvaluate = 0;
        if (!est.evaluate(minSamples)) {
            return;
        }

        double step = est.step();
        boolean gridChanged = !Double.isNaN(step) && !Double.isNaN(lastStep)
                && Math.abs(step - lastStep) > lastStep * 0.02;
        if (telemetryEnabled()) {
            telemetry(json.begin()
                    .put("step", step, 6)
                    .put("sensitivity", est.sensitivity() * 200.0, 1)
                    .put("onGrid", est.onGridFraction(), 3)
                    .put("support", est.support(), 3)
                    .put("gridChanged", gridChanged)
                    .end());
        }
        lastStep = step;

        boolean inCombat = data.ticksSinceAttack() <= combatTicks;
        if (inCombat && est.onGridFraction() < minOnGrid) {
            flag(1.0, json.begin()
                    .put("onGrid", est.onGridFraction(), 3)
                    .put("step", step, 6)
                    .put("support", est.support(), 3)
                    .put("samples", est.size())
                    .end());
        }
    }

    @Override
    public void onReset() {
        sinceEvaluate = 0;
    }
}
