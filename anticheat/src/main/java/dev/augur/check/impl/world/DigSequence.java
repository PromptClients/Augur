package dev.augur.check.impl.world;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.PlayerData;

/**
 * Dig packets the vanilla client cannot send: STOP_DESTROY_BLOCK or ABORT_DESTROY_BLOCK for a
 * block it has no open dig on.
 *
 * <p>{@code MultiPlayerGameMode} sends START when it begins mining a block, then exactly one of
 * STOP (progress reached 1) or ABORT (key released, target changed) for that same block. It never
 * finishes or aborts anything else. Several public bypasses send finishing packets on their own:</p>
 * <ul>
 *   <li>velocity "duplicate exempt" modes: STOP at the player's own block after cancelling the
 *       knockback packet;</li>
 *   <li>NoWeb modes: START + ABORT + STOP on the cobweb every tick (the STOP follows the ABORT);</li>
 *   <li>instant re-break (SpeedMine "instant"): a lone STOP on a block that was broken there
 *       before, which the vanilla server accepts because it never clears {@code destroyPos};</li>
 *   <li>speed-mine "bypass" options: an ABORT for the block above the one being finished;</li>
 *   <li>ice speed exploits: STOP on the block under the feet before re-placing it as ice.</li>
 * </ul>
 *
 * <p>The dig model in {@link PlayerData} only stays open longer than the client's, so a legitimate
 * sequence is never rejected. No statistics, no threshold beyond tolerating a single stray packet.</p>
 */
public final class DigSequence extends Check {
    public DigSequence(PlayerData data, CheckConfig config) {
        super(data, "Dig", "Sequence", config, 2.0, 0.01);
    }

    @Override
    public void onDig(Actions.Dig d) {
        if (d.action != Actions.DIG_FINISH && d.action != Actions.DIG_CANCEL) {
            return;
        }
        if (d.validSequence || data.isExempt()) {
            return;
        }
        flag(1.0, json.begin()
                .put("action", d.action == Actions.DIG_FINISH ? "stop" : "abort")
                .put("reason", d.otherOpen ? "other-block" : "no-start")
                .put("x", d.x).put("y", d.y).put("z", d.z)
                .put("feet", (int) Math.floor(d.py) == d.y && (int) Math.floor(d.px) == d.x && (int) Math.floor(d.pz) == d.z)
                .end());
    }
}
