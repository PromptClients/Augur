package dev.augur.check.impl.probe;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.PlayerData;
import dev.augur.probe.OreProbe;
import dev.augur.util.BettingMartingale;

/**
 * X-ray probe: does the player mine toward ores it cannot see?
 *
 * <p>{@link OreProbe} keeps hidden decoys around the player, a fraction {@code q} of them sent to
 * the client as ores and the rest kept only on the server. A player who sees only visible faces
 * cannot tell them apart, so every decoy it reaches is a sent one with probability exactly
 * {@code q}, independent of how it mines. A player who sees ores through rock heads for the sent
 * ones.</p>
 *
 * <p>Each reached decoy multiplies a likelihood ratio by {@code p1/q} (sent) or {@code (1-p1)/(1-q)}
 * (shadow), and a CUSUM (the ratio restarted at 1 whenever it falls below) alarms at
 * {@code 1/alpha}. Under the null each factor has expectation 1, so a legitimate player reaches on
 * average at least {@code 1/alpha} decoys before a false alarm (Lorden's bound). The bound needs no
 * data about how people mine: it comes from the coin.</p>
 */
public final class ProbeOre extends Check {
    private final OreProbe probe;
    private final double p1;
    private final double alpha;
    private final double logThreshold;
    private final boolean[] buffer = new boolean[64];
    private double logK;
    private int sent;
    private int shadow;

    public ProbeOre(PlayerData data, CheckConfig config) {
        super(data, "Probe", "Ore", config, 1.0, 0.002);
        this.probe = data.oreProbe;
        this.p1 = config.getDouble("alt-rate", 0.7);
        this.alpha = config.getDouble("alpha", 1.0E-6);
        this.logThreshold = BettingMartingale.threshold(alpha);
    }

    @Override
    public void onDig(Actions.Dig dig) {
        if (probe == null || !probe.enabled() || dig.action != Actions.DIG_START) {
            return;
        }
        int n = probe.pollReached(buffer);
        double q = probe.sentProbability();
        for (int i = 0; i < n; i++) {
            if (buffer[i]) {
                sent++;
            } else {
                shadow++;
            }
            // CUSUM of the likelihood ratio: a long legitimate session builds no debt that would hide
            // later X-ray, and the average number of reached decoys before a false alarm is at least
            // 1/alpha (Lorden).
            logK = Math.max(0.0, logK + BettingMartingale.bernoulliLogFactor(buffer[i], q, p1));
            if (telemetryEnabled()) {
                telemetry(json.begin().put("sent", sent).put("shadow", shadow).put("logK", logK, 2)
                        .put("decoys", probe.size()).put("x", dig.x).put("y", dig.y).put("z", dig.z).end());
            }
            if (logK >= logThreshold) {
                flag(1.0, json.begin().put("sent", sent).put("shadow", shadow).put("q", q, 3)
                        .put("logK", logK, 2).put("alpha", alpha, 9).end());
                logK = 0.0;
                sent = 0;
                shadow = 0;
            }
        }
    }
}
