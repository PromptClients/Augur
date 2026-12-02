package dev.augur.check.impl.probe;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.PlayerData;
import dev.augur.probe.GhostProbe;
import dev.augur.util.BettingMartingale;

/**
 * Ghost probe (0.14.0): does the client's aim follow a player only it was shown, and that it cannot
 * see?
 *
 * <p>{@link GhostProbe} runs the rounds: an invisible player appears in front of the player, left or
 * right of where it looks by a fair coin, and the round's response in [-1, 1] is which of the two
 * mirror zones the camera reached first, an attack on the ghost, or the net turn when the window
 * closed. Vanilla renders nothing of it, so for a legitimate client the response is independent of
 * the coin and {@code x = coin * response} has conditional mean zero, whatever the player does and
 * however long the round lasts. An aura or aim assist without an invisibility filter turns toward
 * it (or attacks it) and makes {@code x} positive.</p>
 *
 * <p>The betting wealth (aGRAPA bets, {@link BettingMartingale}) is then a non-negative martingale
 * under the null, and Ville's inequality bounds the chance it ever reaches {@code 1/alpha} by
 * {@code alpha}. An aura that turns to the ghost in every round reaches 10^6 after about 25 rounds;
 * a slow assist that wins two rounds in three, after about a hundred.</p>
 *
 * <p>What it assumes: no legitimate client renders an invisible player (spectators, team mates with
 * {@code seeFriendlyInvisibles} and ESP mods do; the ghost is never put on a team). Clients whose
 * auras skip invisible entities are not separated by it.</p>
 */
public final class ProbeGhost extends Check {
    private final double alpha;
    private final double logThreshold;
    private final BettingMartingale martingale;
    private int rounds;
    private int responding;
    private int matches;
    private int zones;
    private int attacks;

    public ProbeGhost(PlayerData data, CheckConfig config) {
        super(data, "Probe", "Ghost", config, 1.0, 0.01);
        this.alpha = config.getDouble("alpha", 1.0E-6);
        this.logThreshold = BettingMartingale.threshold(alpha);
        this.martingale = new BettingMartingale(config.getDouble("max-bet", 0.8), 3, config.getDouble("warmup-bet", 0.3));
    }

    @Override
    public void onGhostProbeRound(GhostProbe.Round r) {
        rounds++;
        double x = r.side * r.response;
        if (r.response != 0.0) {
            responding++;
            if (x > 0.0) {
                matches++;
            }
        }
        if ("zone".equals(r.kind)) {
            zones++;
        } else if ("attack".equals(r.kind)) {
            attacks++;
        }
        double logK = martingale.observe(x);
        if (telemetryEnabled()) {
            telemetry(details().put("side", r.side).put("response", r.response, 3).put("kind", r.kind)
                    .put("angle", r.angle, 1).put("distance", r.distance, 2).put("moves", r.moves)
                    .put("pingMs", r.pingMillis, 1).end());
        }
        if (logK >= logThreshold) {
            flag(1.0, details().put("alpha", alpha, 9).end());
            martingale.reset();
            responding = 0;
            matches = 0;
            zones = 0;
            attacks = 0;
        }
    }

    private dev.augur.util.Json details() {
        return json.begin().put("rounds", rounds).put("responding", responding).put("matches", matches)
                .put("zones", zones).put("attacks", attacks).put("logK", martingale.logWealth(), 2);
    }
}
