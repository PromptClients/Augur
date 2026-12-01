package dev.augur.check.impl.packet;

import dev.augur.check.Check;
import dev.augur.check.SameTickCheck;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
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
                    data.markUnexplainedMove(d);
                    flag(1.0, json.begin().put("distance", d, 3).put("dy", c.dy, 3).end());
                }
            }
        }
    }

    /**
     * 0.12.0: a steering input (PLAYER_INPUT while riding) that is not a finite number within
     * +-0.98. The vanilla client sends {@code xxa}/{@code zza} after {@code LivingEntity.aiStep}
     * damped them by 0.98, from keys worth at most 1.0. A public horse-fly addon sends NaN, which
     * slips through range checks written as {@code abs(v) > limit} and poisons prediction maths.
     * The packet is refused as well.
     */
    public static final class Steer extends Check {
        public Steer(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "Steer", config, 1.0, 0.01);
        }

        /** @return true if the input is impossible (the caller refuses the packet). */
        public boolean onSteer(float sideways, float forward) {
            if (validSteer(sideways) && validSteer(forward)) {
                return false;
            }
            flag(1.0, json.begin().put("sideways", Float.toString(sideways)).put("forward", Float.toString(forward)).end());
            return true;
        }

        static boolean validSteer(float v) {
            return Float.isFinite(v) && Math.abs(v) <= 0.98F + 1.0E-6F;
        }
    }

    /**
     * A rotation packet with exactly the previous rotation (vanilla only sends changed rotations).
     * Right after a teleport answer the reference is the last regular rotation: vanilla compares
     * with what its last movement packet sent, so a player who turned between that packet and the
     * teleport legally repeats the answer's rotation (seen with real clients).
     */
    public static final class DuplicateRotation extends Check {
        private int streak;
        private long ridingTick = Long.MIN_VALUE / 2;

        public DuplicateRotation(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "DuplicateRotation", config, 5.0, 0.1);
        }

        @Override
        public void onFlying(FlyingContext c) {
            // While riding, vanilla sends its rotation every tick whether it changed or not
            // (ClientPlayerEntity.tick: LookAndOnGround before the PLAYER_INPUT and VEHICLE_MOVE).
            if (data.vehicleId() >= 0) {
                ridingTick = c.tick;
            }
            if (c.tick - ridingTick <= 5) {
                streak = 0;
                return;
            }
            if (!c.rotationChanged || !c.rotationDeltaValid) {
                return;
            }
            boolean duplicate = c.afterTeleportRotation
                    ? c.yaw == c.regularYaw && c.pitch == c.regularPitch
                    : c.deltaYaw == 0.0 && c.deltaPitch == 0.0;
            if (duplicate) {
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

    /**
     * TELEPORT_CONFIRM without a pending server teleport, or a teleport the client processed
     * without confirming it. Vanilla confirms inside {@code handleMovePlayer}, before it handles
     * any later packet, so answering a ping sent after the teleport first is a cancelled confirm:
     * the server then drops every movement packet (the player looks frozen to everyone else and
     * can still hit within the server's 6-block interaction allowance of the frozen spot) while
     * the client walks on (a public bypass report).
     */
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

        @Override
        public void onTeleportSkipped(int pending) {
            flag(2.0, json.begin().put("reason", "unconfirmed").put("pending", pending).end());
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

    /**
     * The fixed fields of the item actions of PLAYER_ACTION. Vanilla builds RELEASE_USE_ITEM
     * ({@code LocalPlayer.releaseUsingItem}), DROP_ITEM / DROP_ALL_ITEMS ({@code LocalPlayer.drop})
     * and SWAP_ITEM_WITH_OFFHAND ({@code handleKeybinds}) with {@code BlockPos.ZERO},
     * {@code Direction.DOWN} and sequence 0: none of them is a block action. A release with another
     * face or position is a hand-built packet (NoSlow modes that mark their own releases, an idea
     * from another anticheat's protocol checks); no threshold.
     */
    public static final class Action extends Check {
        public Action(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "Action", config, 1.0, 0.01);
        }

        @Override
        public void onDig(Actions.Dig d) {
            if (d.action != Actions.DIG_RELEASE_USE && d.action != Actions.DIG_DROP
                    && d.action != Actions.DIG_DROP_ALL && d.action != Actions.DIG_SWAP_OFFHAND) {
                return;
            }
            if (d.x != 0 || d.y != 0 || d.z != 0 || d.face != 0 || d.sequence != 0) {
                flag(1.0, json.begin().put("action", d.action).put("x", d.x).put("y", d.y).put("z", d.z)
                        .put("face", d.face).put("sequence", d.sequence).end());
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

    /**
     * USE_ITEM while the client is still using an item. Vanilla's {@code handleKeybinds} skips
     * {@code startUseItem} entirely while {@code isUsingItem()}, so a second use can only follow a
     * RELEASE_USE_ITEM, a main-hand slot change or the natural end of a finite use (the client ends
     * eating a round trip before the server does, which the remaining-time margin covers).
     * NoSlow modes re-send USE_ITEM every few ticks (or for the empty offhand) to restart an
     * anticheat's item-use clock; Augur no longer restarts it, and flags the packet itself.
     */
    public static final class UseWhileUsing extends Check {
        public UseWhileUsing(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "UseWhileUsing", config, 2.0, 0.02);
        }

        @Override
        public void onUseItem(Actions.Use u) {
            if (u.whileUsing && !data.isExempt()) {
                flag(1.0, json.begin()
                        .put("hand", u.mainHand ? "main" : "off")
                        .put("activeHand", u.activeMainHand ? "main" : "off")
                        .put("serverRemaining", u.serverRemaining)
                        .end());
            }
        }
    }

    /**
     * More than two held-slot changes inside one client tick. Vanilla sends the slot from
     * {@code ensureHasSentCarriedItem} only when it changed: once from {@code gameMode.tick()}
     * (scroll-wheel changes since the last tick) and once more from {@code handleKeybinds} if a
     * number key or pick-block moved it before an action; a third change needs scroll, a number
     * key and pick-block while mining in the same 50 ms. Slot-switch NoSlow modes send three every
     * tick (slot+1, slot+2, back), silent-switch modules often more. Server echoes are excluded.
     */
    public static final class SlotBurst extends SameTickCheck {
        private int changes;

        public SlotBurst(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "SlotBurst", config, 3.0, 0.05);
        }

        @Override
        protected void resetSegment() {
            changes = 0;
        }

        @Override
        public void onHeldSlot(int slot, int previous, boolean serverEcho) {
            if (serverEcho || slot == previous) {
                return;
            }
            changes++;
            if (changes >= 3) {
                candidate(json.begin().put("changes", changes).put("slot", slot).end());
            }
        }
    }

    /**
     * START_FALL_FLYING the vanilla client cannot send. {@code LocalPlayer.aiStep} sends it only on
     * a jump-key press (so never in two consecutive ticks), only while airborne (never right after
     * reporting onGround), and only with a usable elytra in the chest slot. Elytra "fly" bypasses
     * send it every tick, often without an elytra, to make an anticheat assume glide physics; Augur
     * no longer grants glide physics for a start without a possible elytra.
     */
    public static final class FallFlying extends Check {
        public FallFlying(PlayerData data, CheckConfig config) {
            super(data, "BadPackets", "FallFlying", config, 2.0, 0.02);
        }

        @Override
        public void onStartFallFlying(boolean elytraPossible, boolean grounded, boolean repeat) {
            if (data.isExempt()) {
                return;
            }
            String reason = !elytraPossible ? "no-elytra" : (repeat ? "repeat" : (grounded ? "on-ground" : null));
            if (reason != null) {
                flag(1.0, json.begin().put("reason", reason).end());
            }
        }
    }
}
