package dev.augur.data;

import dev.augur.util.AABB;

/**
 * An attack ({@code INTERACT_ENTITY / ATTACK}) captured with the attacker's state at the moment
 * it arrived. Attacks are resolved on the next movement packet, which carries the post-attack
 * rotation needed for silent-aim and look-direction analysis. Pooled per player.
 */
public final class AttackRecord {
    public int targetId;
    public long tick;
    public long nanos;
    /** Transaction state when the attack arrived: what the attacker's client had processed. */
    public long ackedSeq;
    public long sentSeq;

    /** Attacker feet position (last movement packet before the attack). */
    public double x;
    public double y;
    public double z;
    /** Attacker position one movement packet earlier (vanilla picks from an interpolated eye). */
    public double px;
    public double py;
    public double pz;
    /** Transaction sequence after which the target was spawned for this observer. */
    public long targetSpawnSeq;

    /** Rotation of the last movement packet before the attack ("pre"). */
    public double preYaw;
    public double prePitch;
    /** Rotation delta carried by that pre-attack packet. */
    public double preDeltaYaw;
    public double preDeltaPitch;
    public boolean preHadRotation;
    /** Rotation before the pre-attack packet. */
    public double prevYaw;
    public double prevPitch;

    public boolean sneaking;
    /** Sprint state when the attack arrived (before this tick's sprint packets, as at vanilla attack time). */
    public boolean sprinting;
    /** Client ticks since the attack strength ticker was last reset (lower bound). */
    public long strengthTicks;
    /** The held slot at the attack differs from the slot held at the end of the previous tick. */
    public boolean slotDiffersFromTickEnd;
    /** The client attacked its own entity id. */
    public boolean self;
    public boolean targetIsPlayer;
    public boolean targetTracked;
    /** Entity type key of the target (e.g. "end_crystal"), or null if unknown. */
    public String targetType;

    /** Union of the target hitboxes the attacker's client could have been looking at. */
    public final AABB candidateBox = new AABB();
    public boolean targetKnown;
    /** The attacker skipped movement packets recently, so raw positions were included. */
    public boolean idleRecently;
    /** Target centre in the attacker's (late) interpolated view at attack time. */
    public double targetViewX;
    public double targetViewY;
    public double targetViewZ;
    public boolean targetViewKnown;
}
