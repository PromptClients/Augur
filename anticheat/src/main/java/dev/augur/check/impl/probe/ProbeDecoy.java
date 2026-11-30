package dev.augur.check.impl.probe;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.PlayerData;
import dev.augur.probe.DecoyProbe;
import dev.augur.util.BettingMartingale;

/**
 * Decoy probe (0.10.0): does the client turn to, or attack, a player only it was shown, behind its
 * back, before any hand could react?
 *
 * <p>{@link DecoyProbe} runs the rounds: a decoy appears at one of two mirror spots behind the
 * player, chosen by a fair coin, and the response is the direction of the first clear turn (or an
 * attack on the decoy), from the spawn until two movement packets after the client answered the first
 * per-tick ping sent after it. For a legitimate client that direction is independent of the coin, so a responding
 * round matches the decoy's side with probability exactly 1/2.</p>
 *
 * <p>The test only looks at responding rounds. Each multiplies the wealth by {@code q/0.5} on a
 * match and {@code (1-q)/0.5} otherwise, with {@code q} (the alternative's match rate) estimated
 * from earlier responding rounds only (Laplace, clipped to [0.5, 0.95]). Under the null every
 * factor has expectation one, the wealth is a non-negative martingale, and Ville's inequality bounds
 * the probability that it ever reaches {@code 1/alpha} by {@code alpha}, whatever the player does. A
 * kill aura with 360-degree targeting that answers every round reaches 10^6 after about 22 rounds.</p>
 *
 * <p>What it assumes: no legitimate client turns toward an entity behind its camera within ~100 ms
 * of first being able to draw it (there is no sound, the tab list does not show it). Mods that
 * turn the camera to new players by themselves are automation in this sense. Auras restricted to a
 * field of view in front of the player never see the decoy and are left to Probe/Aim and the aim
 * checks.</p>
 */
public final class ProbeDecoy extends Check {
    private final double alpha;
    private final double logThreshold;
    private double logWealth;
    private int responding;
    private int matches;
    private int rounds;
    private int attacks;

    public ProbeDecoy(PlayerData data, CheckConfig config) {
        super(data, "Probe", "Decoy", config, 1.0, 0.01);
        this.alpha = config.getDouble("alpha", 1.0E-6);
        this.logThreshold = BettingMartingale.threshold(alpha);
    }

    @Override
    public void onDecoyProbeRound(DecoyProbe.Round r) {
        rounds++;
        if (r.response) {
            double q = (matches + 1.0) / (responding + 2.0);
            q = Math.max(0.5, Math.min(0.95, q));
            logWealth += BettingMartingale.bernoulliLogFactor(r.match, 0.5, q);
            responding++;
            if (r.match) {
                matches++;
            }
            if ("attack".equals(r.kind)) {
                attacks++;
            }
        }
        if (telemetryEnabled()) {
            telemetry(details().put("response", r.response).put("match", r.match)
                    .put("kind", r.kind == null ? "" : r.kind).put("side", r.side)
                    .put("decoy", r.decoyKind == DecoyProbe.FIREBALL ? "fireball" : "player").put("turn", r.turnDegrees, 1)
                    .put("moves", r.responseMoves).put("pingMs", r.pingMillis, 1).end());
        }
        if (logWealth >= logThreshold) {
            flag(1.0, details().put("alpha", alpha, 9).end());
            logWealth = 0.0;
            responding = 0;
            matches = 0;
        }
    }

    private dev.augur.util.Json details() {
        return json.begin().put("rounds", rounds).put("responding", responding).put("matches", matches)
                .put("attacks", attacks).put("logK", logWealth, 2);
    }
}
