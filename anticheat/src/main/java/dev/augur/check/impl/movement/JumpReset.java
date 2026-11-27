package dev.augur.check.impl.movement;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.sim.PredictionResult;

/**
 * Jump-reset automation: jumping on exactly the tick knockback is applied, almost every time.
 *
 * <p>Jumping on the knockback tick is vanilla-legal (the jump replaces the knockback's vertical
 * part and the next ground friction eats some horizontal speed), and good players hit it now and
 * then. The prediction engine tells us precisely which tick the knockback was applied on and
 * whether the client jumped on that tick, so we can measure the hit rate. Humans land a minority of
 * attempts; a velocity module lands nearly all of them.</p>
 *
 * <p>This is a supporting, statistical signal: skilled players jump-reset predictable face-to-face
 * trades at high rates, so only perfect windows count by default and two are needed for an alert.
 * Calibrate {@code jump-rate} against your players before lowering it.</p>
 */
public final class JumpReset extends Check {
    private static final int WINDOW = 16;
    private final boolean[] jumped = new boolean[WINDOW];
    private int count;
    private int next;
    private final double minRate;

    public JumpReset(PlayerData data, CheckConfig config) {
        super(data, "Velocity", "JumpReset", config, 2.0, 0.01);
        this.minRate = config.getDouble("jump-rate", 0.8);
    }

    @Override
    public void onPrediction(PredictionResult r, FlyingContext c) {
        if (!r.predicted || r.velocityUsed < 0 || r.offset > r.threshold) {
            return;
        }
        // Only knockback taken while standing, where a jump is possible.
        if (!c.lastOnGround) {
            return;
        }
        jumped[next] = r.input.jump;
        next = (next + 1) % WINDOW;
        if (count < WINDOW) {
            count++;
        }
        if (count < WINDOW) {
            return;
        }
        int n = 0;
        for (boolean j : jumped) {
            if (j) {
                n++;
            }
        }
        if (n >= Math.ceil(WINDOW * minRate - 1.0E-9)) {
            flag(1.0, json.begin().put("jumped", n).put("of", WINDOW).end());
            count = 0;
        }
    }
}
