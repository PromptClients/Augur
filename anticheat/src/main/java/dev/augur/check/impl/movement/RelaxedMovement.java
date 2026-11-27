package dev.augur.check.impl.movement;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.sim.PredictionResult;

/**
 * Cheats the prediction engine identifies by name: the strict model failed, and exactly one
 * specific rule violation explains the movement.
 *
 * <ul>
 *   <li><b>KeepSprint</b>: a charged sprint-hit on a player always multiplies the attacker's
 *       horizontal velocity by 0.6 on the client (the client-side {@code RemotePlayer.hurt}
 *       returns true). Movement that only fits without it is KeepSprint.</li>
 *   <li><b>NoSlow</b>: while the server confirms an item is in use, movement impulses are scaled
 *       by 0.2.</li>
 *   <li><b>OmniSprint</b>: sprinting ends in the same tick forward input stops, so sprint
 *       acceleration sideways or backwards is impossible.</li>
 *   <li><b>AirJump</b>: a jump impulse while not on the ground (fly, air-jump, multi-jump).</li>
 *   <li><b>NoWeb</b>: a cobweb (or sweet berry bush) the box ended the last tick in scales the
 *       next move by 0.25/0.05/0.25 and zeroes the velocity; movement that only fits without it
 *       is NoWeb.</li>
 * </ul>
 */
public final class RelaxedMovement extends Check {
    private final PredictionResult.Relaxation relaxation;

    private RelaxedMovement(PlayerData data, CheckConfig config, String name, String type,
                            PredictionResult.Relaxation relaxation, double alertVl) {
        super(data, name, type, config, alertVl, 0.05);
        this.relaxation = relaxation;
    }

    public static RelaxedMovement keepSprint(PlayerData data, CheckConfig config) {
        return new RelaxedMovement(data, config, "KeepSprint", "Slowdown", PredictionResult.Relaxation.KEEP_SPRINT, 3.0);
    }

    public static RelaxedMovement noSlow(PlayerData data, CheckConfig config) {
        return new RelaxedMovement(data, config, "NoSlow", "ItemUse", PredictionResult.Relaxation.NO_SLOW, 3.0);
    }

    public static RelaxedMovement omniSprint(PlayerData data, CheckConfig config) {
        return new RelaxedMovement(data, config, "Sprint", "Omni", PredictionResult.Relaxation.OMNI_SPRINT, 3.0);
    }

    public static RelaxedMovement noWeb(PlayerData data, CheckConfig config) {
        return new RelaxedMovement(data, config, "NoWeb", "Stuck", PredictionResult.Relaxation.NO_WEB, 3.0);
    }

    public static RelaxedMovement airJump(PlayerData data, CheckConfig config) {
        return new RelaxedMovement(data, config, "Fly", "AirJump", PredictionResult.Relaxation.AIR_JUMP, 2.0);
    }

    @Override
    public void onPrediction(PredictionResult r, FlyingContext c) {
        if (!r.predicted || r.relaxation != relaxation) {
            return;
        }
        flag(1.0, json.begin()
                .put("offset", r.offset, 5)
                .put("explained", r.relaxedOffset, 6)
                .put("ax", r.actualX, 4).put("ay", r.actualY, 4).put("az", r.actualZ, 4)
                .put("input", r.input.toString())
                .end());
    }
}
