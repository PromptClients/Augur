package dev.augur.data;

/**
 * Mutable per-movement-packet context handed to checks. One instance per player is reused for
 * every packet, so checks must copy anything they keep.
 */
public final class FlyingContext {
    public long tick;
    public long nanos;

    public double x;
    public double y;
    public double z;
    public double lastX;
    public double lastY;
    public double lastZ;
    public double dx;
    public double dy;
    public double dz;

    public double yaw;
    public double pitch;
    public double lastYaw;
    public double lastPitch;
    public double deltaYaw;
    public double deltaPitch;

    public boolean positionChanged;
    public boolean rotationChanged;
    /** The rotation delta compares two client rotations (not the first one, not a teleport answer). */
    public boolean rotationDeltaValid;
    public boolean onGround;
    public boolean lastOnGround;
    /** This packet is the client's answer to a server teleport; deltas are meaningless. */
    public boolean teleport;
    /**
     * The previous rotation came from a teleport answer. Vanilla's sendPosition compares with the
     * rotation of its last <em>regular</em> movement packet (the answer does not update it), so
     * this packet may legally repeat the answer's rotation.
     */
    public boolean afterTeleportRotation;
    public double regularYaw;
    public double regularPitch;
    /** dx/dy/dz describe real client movement since the previous packet. */
    public boolean validDelta;
    /**
     * The previous movement packet arrived more than 70 ms earlier: the client may have had idle
     * ticks (no movement packet) before this one, so an action resolved on this packet may have
     * used the previous packet's rotation.
     */
    public boolean idleGap;

    /** Attacks and swings received since the previous movement packet (i.e. during this client tick). */
    public int attacksThisTick;
    public int swingsThisTick;

    public long ackedSeq;
    public long sentSeq;

    /**
     * Combat target as the client was rendering it when it chose this packet's rotation: the
     * (late) interpolated view <em>before</em> this tick's interpolation step.
     */
    public boolean targetViewKnown;
    public int targetId;
    public double targetViewX;
    public double targetViewY;
    public double targetViewZ;
    /** Early-bound view of the same target (centre), for estimators that prefer the midpoint. */
    public double targetEarlyX;
    public double targetEarlyY;
    public double targetEarlyZ;
    /**
     * The same views without the aim probe's sideways shift (equal to the views when no probe runs).
     * Regressions of rotation on target motion use these: the probe's shifts are a random,
     * independent extra stimulus that would otherwise change the motion's statistics.
     */
    public double targetTrueX;
    public double targetTrueZ;
    public double targetTrueEarlyX;
    public double targetTrueEarlyZ;
}
