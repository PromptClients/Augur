package dev.augur.check.impl.probe;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.PlayerData;
import dev.augur.probe.DecoyProbe;
import dev.augur.util.BettingMartingale;

/**
 * Lag probe (0.11.0): does the client hold back what it sends when a player appears near it?
 *
 * <p>Fake-lag modules queue every packet the client sends (movement, actions and the answers to
 * the server's pings) while an enemy is within a few blocks, and release them a few hundred
 * milliseconds later, so opponents see and hit an old position. To the server that looks like an
 * ordinary lag spike. What tells it apart is when it happens: a network cannot know where an entity
 * the player cannot see stands.</p>
 *
 * <p>{@link DecoyProbe}'s lag rounds show a decoy player behind the player, near (3.0-3.8 blocks,
 * inside such modules' ranges) or far (7-8.5 blocks), by a fair coin drawn after all four
 * candidate spots passed the same test, and keep it until the client answered ten per-tick pings.
 * Each round gives {@code x = s * clip((E - floor) / scale, 0, 1)}, with {@code s = +1} for near and
 * {@code -1} for far, and {@code E} the largest excess of those answers' round trips over the
 * player's median before the round. Under the null (the excess does not depend on where the
 * unseen decoy stood) {@code x} has mean zero given the past, so the betting wealth (aGRAPA bets,
 * {@link BettingMartingale}) is a non-negative martingale and Ville's inequality bounds the chance it
 * ever reaches {@code 1/alpha} by {@code alpha}. The floor (80 ms) keeps sub-millisecond rendering
 * differences between a near and a far model out of the test.</p>
 *
 * <p>What it assumes: nothing a legitimate client does with an unseen entity 3 blocks away instead
 * of 8 delays its answers by 80 ms or more. Fake lag that holds all the time (a constant mode) is
 * not separated: it is indistinguishable from a slow connection, and its effect on reach and
 * velocity is already neutralised by the transaction-ordered checks.</p>
 */
public final class ProbeLag extends Check {
    private final double alpha;
    private final double logThreshold;
    private final double floor;
    private final double scale;
    private final BettingMartingale martingale;
    private int rounds;
    private int held;
    private int heldNear;

    public ProbeLag(PlayerData data, CheckConfig config) {
        super(data, "Probe", "Lag", config, 1.0, 0.01);
        this.alpha = config.getDouble("alpha", 1.0E-6);
        this.logThreshold = BettingMartingale.threshold(alpha);
        this.floor = Math.max(40.0, config.getDouble("hold-floor-ms", 80.0));
        this.scale = Math.max(50.0, config.getDouble("hold-scale-ms", 300.0));
        this.martingale = new BettingMartingale(config.getDouble("max-bet", 0.8), 3, config.getDouble("warmup-bet", 0.3));
    }

    @Override
    public void onDecoyProbeRound(DecoyProbe.Round r) {
        if (!r.lagRound || Double.isNaN(r.baselineMillis) || r.lagPongs == 0) {
            return;
        }
        rounds++;
        double f = Math.max(0.0, Math.min(1.0, (r.lagExcessMillis - floor) / scale));
        if (f > 0.0) {
            held++;
            if (r.near) {
                heldNear++;
            }
        }
        double logK = martingale.observe(r.near ? f : -f);
        if (telemetryEnabled()) {
            telemetry(details().put("near", r.near).put("excessMs", r.lagExcessMillis, 1)
                    .put("baselineMs", r.baselineMillis, 1).put("pongs", r.lagPongs).end());
        }
        if (logK >= logThreshold) {
            flag(1.0, details().put("alpha", alpha, 9).end());
            martingale.reset();
            held = 0;
            heldNear = 0;
        }
    }

    private dev.augur.util.Json details() {
        return json.begin().put("rounds", rounds).put("held", held).put("heldNear", heldNear)
                .put("logK", martingale.logWealth(), 2);
    }
}
