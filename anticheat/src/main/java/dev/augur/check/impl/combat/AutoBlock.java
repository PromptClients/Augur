package dev.augur.check.impl.combat;

import dev.augur.check.Check;
import dev.augur.check.SameTickCheck;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.AttackRecord;
import dev.augur.data.PlayerData;

/**
 * AutoBlock: attacking with the shield up.
 *
 * <p>While the vanilla client is using an item, {@code handleKeybinds} discards every attack
 * click; in the tick the use key is released it sends RELEASE_USE_ITEM and still discards the
 * clicks. So a vanilla client can never attack while blocking, and never attacks in the tick it
 * lowers the shield. AutoBlock modules lower the shield, hit and raise it again in one tick, or
 * simply hit through it.</p>
 */
public final class AutoBlock {
    private AutoBlock() {
    }

    /** RELEASE_USE_ITEM followed by an attack inside the same client tick. */
    public static final class Release extends SameTickCheck {
        private boolean released;

        public Release(PlayerData data, CheckConfig config) {
            super(data, "AutoBlock", "Release", config, 3.0, 0.05);
        }

        @Override
        protected void resetSegment() {
            released = false;
        }

        @Override
        public void onDig(Actions.Dig d) {
            if (d.action == Actions.DIG_RELEASE_USE) {
                released = true;
            }
        }

        @Override
        public void onAttack(AttackRecord a) {
            if (released) {
                candidate(json.begin().put("order", "release-then-attack").put("target", a.targetId).end());
            }
        }
    }

    /**
     * The server processed an attack while it had the player blocking with a shield (started at
     * least two server ticks earlier, no shield cooldown recently, which the main thread checks).
     * Recent inventory activity can change the held items behind the server's back for a tick, so
     * it suppresses the flag.
     */
    public static final class Shield extends Check {
        public Shield(PlayerData data, CheckConfig config) {
            super(data, "AutoBlock", "Shield", config, 3.0, 0.05);
        }

        @Override
        public void onBlockingAttack(int targetId, int usedTicks) {
            if (data.isExempt() || data.tick() - data.lastInventoryActivityTick() <= 3) {
                return;
            }
            flag(1.0, json.begin().put("target", targetId).put("blockingTicks", usedTicks).end());
        }
    }
}
