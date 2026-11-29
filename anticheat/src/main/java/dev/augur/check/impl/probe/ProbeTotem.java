package dev.augur.check.impl.probe;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.PlayerData;
import dev.augur.probe.TotemProbe;
import dev.augur.util.BettingMartingale;

/**
 * Totem probe: does the client refill its offhand when only the client was told it is empty?
 *
 * <p>{@link TotemProbe} runs rounds. In each, a coin {@code C} (stimulus with probability
 * {@code p}) decides whether this client alone is shown an empty offhand; the response {@code R} is
 * a totem moved into the offhand within the same window in both arms. For a human the window ends
 * before any reaction to the unannounced change is possible, so {@code R} is independent of
 * {@code C}: given a response, the round was a stimulus with probability exactly {@code p}.</p>
 *
 * <p>The test only looks at rounds with a response. Each multiplies the wealth by the likelihood
 * ratio {@code q/p} (stimulus) or {@code (1-q)/(1-p)} (placebo), where {@code q}, the alternative's
 * probability that a responding round was a stimulus, is estimated from earlier responding rounds
 * only (Laplace, clipped to [p, 0.95]). Under the null each factor has expectation one, so the
 * wealth is a non-negative martingale and Ville's inequality bounds the probability that it ever
 * reaches {@code 1/alpha} by {@code alpha}, whatever the player does. An AutoTotem that answers
 * every stimulus reaches {@code 1/alpha = 10^6} after about 12 stimuli at p = 0.25.</p>
 *
 * <p>What it assumes: no legitimate client moves a totem into the offhand within ~150 ms of an
 * unannounced change of its offhand slot. Vanilla never moves items by itself; inventory mods
 * that refill hands (Tweakeroo's hand restock, Inventory Profiles Next's auto refill, ClickCrystals'
 * AutoReplenish) are automation in this sense and are caught as such.</p>
 */
public final class ProbeTotem extends Check {
    private final double alpha;
    private final double logThreshold;
    private final double p;
    private double logWealth;
    private int responding;
    private int respondingStimuli;
    private int rounds;
    private int stimuli;

    public ProbeTotem(PlayerData data, CheckConfig config) {
        super(data, "Probe", "Totem", config, 1.0, 0.01);
        this.alpha = config.getDouble("alpha", 1.0E-6);
        this.logThreshold = BettingMartingale.threshold(alpha);
        this.p = data.totemProbe.stimulusProbability();
    }

    @Override
    public void onTotemProbeRound(TotemProbe.Round r) {
        rounds++;
        if (r.stimulus) {
            stimuli++;
        }
        if (r.response) {
            double q = (respondingStimuli + 1.0) / (responding + 2.0);
            q = Math.max(p, Math.min(0.95, q));
            logWealth += BettingMartingale.bernoulliLogFactor(r.stimulus, p, q);
            responding++;
            if (r.stimulus) {
                respondingStimuli++;
            }
        }
        if (telemetryEnabled()) {
            telemetry(details().put("stimulus", r.stimulus).put("response", r.response)
                    .put("kind", r.kind == null ? "" : r.kind).put("moves", r.responseMoves)
                    .put("pingMs", r.pingMillis, 1).end());
        }
        if (logWealth >= logThreshold) {
            flag(1.0, details().put("alpha", alpha, 9).end());
            logWealth = 0.0;
            responding = 0;
            respondingStimuli = 0;
        }
    }

    private dev.augur.util.Json details() {
        return json.begin().put("rounds", rounds).put("stimuli", stimuli).put("responding", responding)
                .put("respondingStimuli", respondingStimuli).put("logK", logWealth, 2);
    }
}
