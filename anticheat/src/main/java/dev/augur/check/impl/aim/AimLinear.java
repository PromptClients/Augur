package dev.augur.check.impl.aim;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;

/**
 * Rotation linearity.
 * <ul>
 *   <li><b>Zero-pitch drift:</b> long horizontal sweeps with exactly zero pitch change. A hand on a
 *       mouse always leaks some vertical counts during fast sweeps; yaw-only aim assists do not.</li>
 *   <li><b>Constant angular step:</b> the same non-trivial yaw delta repeated tick after tick
 *       (fixed-speed "step locking").</li>
 * </ul>
 */
public final class AimLinear extends Check {
    private final double sweepYaw;
    private final int zeroPitchStreak;
    private final double constantStepMin;
    private final int constantStepStreak;
    private final int combatTicks;

    private int zeroStreak;
    private int stepStreak;
    private double lastAbsYaw;

    public AimLinear(PlayerData data, CheckConfig config) {
        super(data, "Aim", "Linear", config, 3.0, 0.05);
        this.sweepYaw = config.getDouble("sweep-yaw", 2.5);
        this.zeroPitchStreak = config.getInt("zero-pitch-streak", 10);
        this.constantStepMin = config.getDouble("constant-step-min", 1.5);
        this.constantStepStreak = config.getInt("constant-step-streak", 6);
        this.combatTicks = config.getInt("combat-ticks", 60);
    }

    @Override
    public void onFlying(FlyingContext c) {
        if (!c.rotationChanged || data.isExempt()) {
            zeroStreak = 0;
            stepStreak = 0;
            return;
        }
        boolean inCombat = data.ticksSinceAttack() <= combatTicks;
        double ay = Math.abs(c.deltaYaw);
        double ap = Math.abs(c.deltaPitch);

        if (ay > sweepYaw && ap == 0.0 && Math.abs(c.pitch) < 89.0) {
            zeroStreak++;
            if (inCombat && zeroStreak >= zeroPitchStreak && zeroStreak % zeroPitchStreak == 0) {
                flag(1.0, json.begin()
                        .put("reason", "zero-pitch")
                        .put("streak", zeroStreak)
                        .put("deltaYaw", c.deltaYaw, 4)
                        .end());
            }
        } else {
            zeroStreak = 0;
        }

        if (ay >= constantStepMin && Math.abs(ay - lastAbsYaw) < 1.0E-4) {
            stepStreak++;
            if (inCombat && stepStreak >= constantStepStreak && stepStreak % constantStepStreak == 0) {
                flag(1.0, json.begin()
                        .put("reason", "constant-step")
                        .put("streak", stepStreak)
                        .put("deltaYaw", c.deltaYaw, 5)
                        .end());
            }
        } else {
            stepStreak = 0;
        }
        lastAbsYaw = ay;
    }

    @Override
    public void onReset() {
        zeroStreak = 0;
        stepStreak = 0;
    }
}
