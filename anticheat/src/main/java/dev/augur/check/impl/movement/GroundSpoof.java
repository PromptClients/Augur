package dev.augur.check.impl.movement;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.sim.PredictionResult;

/**
 * The client's onGround flag must equal the ground state its own move produced (vanilla sends
 * {@code onGround()} unmodified). Only ticks whose position the engine explained are judged, so
 * the predicted ground state is the one the client computed.
 *
 * <ul>
 *   <li><b>NoFall</b>: claims ground while airborne (cancels fall damage, resets mace fall
 *       distance tracking);</li>
 *   <li><b>NoGround</b>: claims to be airborne while standing (forces critical hits on the server,
 *       avoids ground-based checks).</li>
 * </ul>
 */
public final class GroundSpoof extends Check {
    private final boolean fake;

    private GroundSpoof(PlayerData data, CheckConfig config, String type, boolean fake) {
        super(data, "GroundSpoof", type, config, 3.0, 0.05);
        this.fake = fake;
    }

    public static GroundSpoof noFall(PlayerData data, CheckConfig config) {
        return new GroundSpoof(data, config, "NoFall", true);
    }

    public static GroundSpoof noGround(PlayerData data, CheckConfig config) {
        return new GroundSpoof(data, config, "NoGround", false);
    }

    @Override
    public void onPrediction(PredictionResult r, FlyingContext c) {
        // Step-up ticks are skipped: the 1.21 and pre-1.21 step algorithms disagree on the flag.
        if (!r.predicted || !r.groundReliable || r.offset > r.threshold || r.stepped) {
            return;
        }
        if (r.reportedOnGround == r.predictedOnGround) {
            return;
        }
        if (fake && r.reportedOnGround) {
            flag(1.0, json.begin()
                    .put("claimed", true)
                    .put("dy", r.actualY, 5)
                    .put("offset", r.offset, 5)
                    .end());
        } else if (!fake && !r.reportedOnGround) {
            flag(1.0, json.begin()
                    .put("claimed", false)
                    .put("dy", r.actualY, 5)
                    .put("attacks", c.attacksThisTick)
                    .end());
        }
    }
}
