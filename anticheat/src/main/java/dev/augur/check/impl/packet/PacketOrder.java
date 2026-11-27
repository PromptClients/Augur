package dev.augur.check.impl.packet;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.AttackRecord;
import dev.augur.data.FlyingContext;
import dev.augur.data.PacketKind;
import dev.augur.data.PlayerData;

/**
 * Packet-order invariants of the vanilla client tick.
 *
 * <p>The client answers pings when it processes packets at the start of a frame, then runs its
 * ticks; within a tick, every action (attack, swing, use, place, dig, slot, sprint/sneak) is sent
 * before that tick's movement packet. So "movement, action, pong" means the action was sent after
 * the tick ended. Typical sources: killaura/scaffold modules that act on the post-motion event, and
 * packet-sprint or swing-spoof modules.</p>
 *
 * <p>A 1.21.1 client sends no movement packet for a tick in which it neither moved nor rotated, so
 * an action in such an idle tick also lands after the previous movement packet. Flags are therefore
 * only kept when the movement packets on both sides show the player moving, which rules out an idle
 * tick in between.</p>
 */
public final class PacketOrder {
    private PacketOrder() {
    }

    public static final class Post extends Check {
        private static final double MOVING = 0.05;
        private boolean afterFlying;
        private int pending = -1;
        private int deferred = -1;
        private boolean movingBefore;

        public Post(PlayerData data, CheckConfig config) {
            super(data, "PacketOrder", "Post", config, 3.0, 0.05);
        }

        @Override
        public void onPacketOrder(int kind) {
            if (kind == PacketKind.FLYING) {
                afterFlying = true;
                pending = -1;
                return;
            }
            if (kind == PacketKind.PONG) {
                if (afterFlying && pending >= 0 && movingBefore) {
                    deferred = pending;
                }
                afterFlying = false;
                pending = -1;
                return;
            }
            if (afterFlying && pending < 0 && PacketKind.tickBound(kind)) {
                pending = kind;
            }
        }

        @Override
        public void onFlying(FlyingContext c) {
            boolean moving = c.validDelta && Math.hypot(c.dx, c.dz) >= MOVING;
            if (deferred >= 0) {
                if (moving) {
                    flag(1.0, json.begin().put("packet", PacketKind.name(deferred)).end());
                }
                deferred = -1;
            }
            movingBefore = moving;
        }
    }

    /** Attacks on two different entities within one client tick (multi-aura / switch aura). */
    public static final class MultiAura extends Check {
        private int firstTarget = -1;
        private boolean flaggedThisTick;
        private boolean moving;

        public MultiAura(PlayerData data, CheckConfig config) {
            super(data, "MultiAura", "Targets", config, 2.0, 0.05);
        }

        @Override
        public void onAttack(AttackRecord a) {
            if (firstTarget < 0) {
                firstTarget = a.targetId;
            } else if (a.targetId != firstTarget && !flaggedThisTick && moving) {
                flaggedThisTick = true;
                flag(1.0, json.begin().put("first", firstTarget).put("second", a.targetId).end());
            }
        }

        @Override
        public void onFlying(FlyingContext c) {
            firstTarget = -1;
            flaggedThisTick = false;
            // Two ticks' attacks can only merge if a movement packet was skipped (idle tick).
            moving = c.validDelta && Math.hypot(c.dx, c.dz) >= 0.05;
        }
    }

    /** Every vanilla attack is followed by an arm swing in the same tick ({@code startAttack}). */
    public static final class NoSwing extends Check {
        private boolean awaiting;

        public NoSwing(PlayerData data, CheckConfig config) {
            super(data, "NoSwing", "Attack", config, 3.0, 0.05);
        }

        @Override
        public void onPacketOrder(int kind) {
            if (kind == PacketKind.SWING) {
                awaiting = false;
                return;
            }
            if (awaiting && kind != PacketKind.ATTACK) {
                awaiting = false;
                flag(1.0, json.begin().put("next", PacketKind.name(kind)).end());
            } else if (awaiting) {
                flag(1.0, json.begin().put("next", "attack").end());
            }
            if (kind == PacketKind.ATTACK) {
                awaiting = true;
            }
        }
    }
}
