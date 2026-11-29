package dev.augur.check.impl.packet;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.AttackRecord;
import dev.augur.data.PlayerData;

/**
 * Attacks and interactions on entities the client cannot know about.
 *
 * <p>Every spawn and removal the server sends is tagged with the last transaction ping sent
 * before it. The connection is an ordered stream and the vanilla client answers pings on the
 * thread that processes all other play packets, so a client that has not yet answered ping
 * {@code T} has not yet processed anything sent after it. An attack that arrives before the
 * answer to its target's spawn tag was sent before the client knew the entity existed:</p>
 * <ul>
 *   <li><b>unknown</b>: the id was never sent to this client at all. Crystal auras with "ID
 *       predict" attack the next entity id the instant they place a crystal, before the server
 *       has even spawned it;</li>
 *   <li><b>not-yet</b>: the spawn was sent but cannot have been processed yet;</li>
 *   <li><b>removed</b>: the client processed the entity's removal at least two pings ago (one
 *       frame of stale crosshair target is allowed), yet still attacks it.</li>
 * </ul>
 * <p>None of these needs a threshold: a vanilla client can only target entities in its world.</p>
 */
public final class EntityVisibility extends Check {
    public EntityVisibility(PlayerData data, CheckConfig config) {
        // Every violation is a proof; two within ~12 s alert (2.0 was unreachable after decay).
        super(data, "BadPackets", "Entity", config, 1.75, 0.02);
    }

    @Override
    public void onAttack(AttackRecord a) {
        if (!a.self) {
            judge(a.targetId, "attack");
        }
    }

    @Override
    public void onInteract(int entityId) {
        if (entityId != data.selfEntityId()) {
            judge(entityId, "interact");
        }
    }

    private void judge(int id, String action) {
        int v = data.entityVisibility(id);
        if (v == PlayerData.ENTITY_VISIBLE) {
            return;
        }
        String reason = switch (v) {
            case PlayerData.ENTITY_UNKNOWN -> "unknown";
            case PlayerData.ENTITY_NOT_YET -> "not-yet";
            default -> "removed";
        };
        String details = json.begin()
                .put("reason", reason)
                .put("action", action)
                .put("entity", id)
                .put("acked", data.transactions.ackedSeq())
                .put("sent", data.transactions.sentSeq())
                .end();
        flag(v == PlayerData.ENTITY_REMOVED ? 0.5 : 1.0, details);
        if (v != PlayerData.ENTITY_REMOVED && !data.isExempt()) {
            // Proofs: the client cannot have seen this entity. The server never acts on it.
            data.guard.request(dev.augur.guard.Guard.ENTITY, details);
        }
    }
}
