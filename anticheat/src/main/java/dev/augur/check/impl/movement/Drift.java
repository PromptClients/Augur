package dev.augur.check.impl.movement;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.sim.PredictionResult;

/**
 * Tolerance riding: movement that stays inside the engine's per-tick threshold but is always a
 * little <em>further</em> (or higher) than physics allows.
 *
 * <p>Simulation/Offset flags a tick whose offset exceeds the threshold (0.003 blocks by default,
 * set for the harness bots; vanilla clients match to ~1e-9). That leaves an envelope: a client
 * that adds 0.0029 blocks along its motion every tick is never flagged, the "keep it inside the
 * prediction's envelope" approach several clients take against prediction anticheats. The residual of a legitimate
 * client is noise without a direction; a rider's points the way it gains. A one-sided CUSUM sums
 * the residual along the horizontal motion (and upwards while airborne) minus an allowance, and
 * alarms once the excess passes {@code limit} blocks.</p>
 *
 * <p>Only ticks the engine explained without tolerance-carrying uncertainty count: no entity push,
 * no knockback, no glide or rocket, no relaxation, not right after an unexplained tick.</p>
 */
public final class Drift extends Check {
    private final double allowance;
    private final double limit;
    private final double minSpeed;
    private double sumH;
    private double sumV;
    private int ticksH;
    private int ticksV;
    private long lastUnexplainedTick = Long.MIN_VALUE / 2;

    public Drift(PlayerData data, CheckConfig config) {
        super(data, "Simulation", "Drift", config, 2.0, 0.01);
        this.allowance = config.getDouble("drift-allowance", 2.0E-4);
        this.limit = config.getDouble("drift-limit", 0.03);
        this.minSpeed = config.getDouble("drift-min-speed", 0.05);
    }

    @Override
    public void onPrediction(PredictionResult r, FlyingContext c) {
        if (!r.predicted) {
            return;
        }
        if (r.offset > r.threshold || r.relaxation != PredictionResult.Relaxation.NONE) {
            lastUnexplainedTick = c.tick;
            return;
        }
        if (c.tick - lastUnexplainedTick <= 3 || r.pushUsed > 0.0 || r.pushers > 0 || r.velocityUsed >= 0
                || r.glide || r.boostsUsed > 0 || !"none".equals(r.startAlternative) || data.isExempt()) {
            return;
        }
        double ah = Math.hypot(r.actualX, r.actualZ);
        if (ah >= minSpeed) {
            double along = (r.offsetX * r.actualX + r.offsetZ * r.actualZ) / ah;
            sumH = Math.max(0.0, sumH + along - allowance);
            ticksH = sumH > 0.0 ? ticksH + 1 : 0;
            if (sumH >= limit) {
                flag(1.0, json.begin().put("axis", "horizontal").put("excess", sumH, 4).put("ticks", ticksH)
                        .put("offset", r.offset, 5).put("along", along, 5).put("speed", ah, 4).end());
                sumH = 0.0;
                ticksH = 0;
            }
        }
        if (!r.reportedOnGround && !r.predictedOnGround && !r.climbing) {
            double up = r.offsetY;
            sumV = Math.max(0.0, sumV + up - allowance);
            ticksV = sumV > 0.0 ? ticksV + 1 : 0;
            if (sumV >= limit) {
                flag(1.0, json.begin().put("axis", "vertical").put("excess", sumV, 4).put("ticks", ticksV)
                        .put("offset", r.offset, 5).put("up", up, 5).put("vy", r.actualY, 4).end());
                sumV = 0.0;
                ticksV = 0;
            }
        }
    }

    @Override
    public void onReset() {
        sumH = 0.0;
        sumV = 0.0;
        ticksH = 0;
        ticksV = 0;
    }
}
