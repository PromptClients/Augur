package dev.augur.check.impl.packet;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.AttackRecord;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;

/**
 * Deterministic protocol invariants of the vanilla 1.21.1 client. Each nested check is a packet
 * (or packet combination) the vanilla client cannot produce; disablers, crashers and lazy cheat
 * modules do.
 */
public final class BadPackets {
    private BadPackets() {
    }

    /** {@code |pitch| > 90}: vanilla clamps pitch in {@code Entity.setXRot}. */
    public static final class Pitch extends Check {
        public Pitch(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "Pitch", config, 1.0, 0.01);
        }

        @Override
        public void onFlying(FlyingContext c) {
            if (c.rotationChanged && Math.abs(c.pitch) > 90.0) {
                flag(1.0, json.begin().put("pitch", c.pitch, 3).end());
            }
        }
    }

    /** Non-finite or out-of-world coordinates (crash / disabler attempts). */
    public static final class Position extends Check {
        public Position(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "Position", config, 1.0, 0.01);
        }

        @Override
        public void onFlying(FlyingContext c) {
            if (!c.positionChanged) {
                return;
            }
            boolean bad = !Double.isFinite(c.x) || !Double.isFinite(c.y) || !Double.isFinite(c.z)
                    || Math.abs(c.x) > 3.0E7 || Math.abs(c.z) > 3.0E7 || Math.abs(c.y) > 2.0E7
                    || !Double.isFinite(c.yaw) || !Double.isFinite(c.pitch);
            if (bad) {
                flag(1.0, json.begin().put("x", c.x, 2).put("y", c.y, 2).put("z", c.z, 2).end());
                return;
            }
            // A single movement packet moving more than 10 blocks without a teleport: packet
            // teleports, mace fall-distance spoofing (fake "up" packets), blink releases.
            if (c.validDelta && !c.teleport && !data.isExempt()) {
                double d = Math.sqrt(c.dx * c.dx + c.dy * c.dy + c.dz * c.dz);
                if (d > 10.0) {
                    flag(1.0, json.begin().put("distance", d, 3).put("dy", c.dy, 3).end());
                }
            }
        }
    }

    /** A rotation packet with exactly the previous rotation (vanilla only sends changed rotations). */
    public static final class DuplicateRotation extends Check {
        private int streak;

        public DuplicateRotation(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "DuplicateRotation", config, 5.0, 0.1);
        }

        @Override
        public void onFlying(FlyingContext c) {
            if (!c.rotationChanged) {
                return;
            }
            if (c.deltaYaw == 0.0 && c.deltaPitch == 0.0) {
                streak++;
                flag(streak >= 3 ? 1.0 : 0.5, json.begin().put("yaw", c.yaw, 3).put("pitch", c.pitch, 3).end());
            } else {
                streak = 0;
            }
        }
    }

    /**
     * Held-slot changes: vanilla only sends a slot when it differs from the last one it sent
     * ({@code ensureHasSentCarriedItem}), and only 0..8. A server-forced slot change is echoed
     * back once, which is allowed.
     */
    public static final class Slot extends Check {
        public Slot(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "Slot", config, 2.0, 0.02);
        }

        @Override
        public void onHeldSlot(int slot, int previous, boolean serverEcho) {
            if (slot < 0 || slot > 8) {
                flag(1.0, json.begin().put("slot", slot).put("reason", "out-of-range").end());
            } else if (slot == previous && !serverEcho) {
                flag(1.0, json.begin().put("slot", slot).put("reason", "duplicate").end());
            }
        }
    }

    /**
     * START/STOP_SPRINTING and sneaking are only sent when the state differs from the last one the
     * client sent ({@code sendIsSprintingIfNeeded}, {@code wasShiftKeyDown}), so a repeat is
     * impossible. Sprint-reset and "packet sprint" modules send them anyway.
     */
    public static final class DuplicateAction extends Check {
        public DuplicateAction(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "DuplicateAction", config, 3.0, 0.05);
        }

        @Override
        public void onEntityAction(int action, boolean duplicate) {
            if (duplicate) {
                flag(1.0, json.begin().put("action", action <= 1 ? (action == 0 ? "start-sneak" : "stop-sneak")
                        : (action == 3 ? "start-sprint" : "stop-sprint")).end());
            }
        }
    }

    /** Claims creative-style flight the server never allowed. */
    public static final class Abilities extends Check {
        public Abilities(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "Abilities", config, 1.0, 0.01);
        }

        @Override
        public void onAbilities(boolean flying) {
            if (flying && !data.clientState.latest().mayFly() && !data.clientState.confirmed().mayFly()
                    && !data.isExempt()) {
                flag(1.0, json.begin().put("flying", true).end());
            }
        }
    }

    /** Pongs for pings we never sent, or answered out of order (transaction disablers). */
    public static final class Transaction extends Check {
        public Transaction(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "Transaction", config, 2.0, 0.02);
        }

        @Override
        public void onPong(boolean known, boolean inOrder) {
            if (!known) {
                flag(1.0, json.begin().put("reason", "unknown-id").end());
            } else if (!inOrder) {
                flag(1.0, json.begin().put("reason", "out-of-order").end());
            }
        }
    }

    /** TELEPORT_CONFIRM without a pending server teleport. */
    public static final class Teleport extends Check {
        public Teleport(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "Teleport", config, 2.0, 0.02);
        }

        @Override
        public void onTeleportConfirm(boolean expected) {
            if (!expected) {
                flag(1.0, json.begin().put("reason", "unexpected-confirm").end());
            }
        }
    }

    /**
     * Packet floods (crashers, packet spammers, some disablers): more inbound play packets per
     * second than any vanilla client produces. A vanilla client sends one movement packet and one
     * transaction answer per tick plus its actions; even spam-clicking with an inventory burst stays
     * far below the default limit. Optionally disconnects above {@code kick-rate}.
     */
    public static final class Flood extends Check {
        private final double maxRate;
        private final double kickRate;

        public Flood(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "Flood", config, 2.0, 0.05);
            this.maxRate = config.getDouble("flood-rate", 600.0);
            this.kickRate = config.getDouble("flood-kick-rate", 2500.0);
        }

        @Override
        public void onInboundRate(int packets, long elapsedNanos) {
            double rate = packets / Math.max(1.0E-3, elapsedNanos / 1.0E9);
            if (rate > maxRate) {
                flag(1.0, json.begin().put("rate", rate, 1).put("packets", packets).end());
            }
            if (kickRate > 0.0 && rate > kickRate) {
                data.requestKick("Too many packets");
            }
        }
    }

    /** Attacking one's own entity id. */
    public static final class SelfHit extends Check {
        public SelfHit(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "SelfHit", config, 1.0, 0.01);
        }

        @Override
        public void onAttack(AttackRecord a) {
            if (a.self) {
                flag(1.0, json.begin().put("target", a.targetId).end());
            }
        }
    }
}
