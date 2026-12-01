package dev.augur.sim;

/** One hypothesis about what the client did during a tick. */
public final class TickInput {
    /** -1, 0 or 1 (back / none / forward). */
    public int forward;
    /** -1, 0 or 1 (right / none / left), like {@code leftImpulse}. */
    public int strafe;
    public boolean jump;
    public boolean sprint;
    /** The movement_speed attribute currently includes the sprint modifier. */
    public boolean sprintModifier;
    /** Crouching pose: impulses scaled by the sneaking_speed attribute. */
    public boolean sneakSlow;
    /** Shift key held: edge back-off and no slime/bed bounce. */
    public boolean shiftDown;
    /** Using an item: impulses scaled by 0.2. */
    public boolean useItem;
    /** Number of 0.6x horizontal slowdowns applied by attacks before the move. */
    public int attackSlowdowns;
    /** Yaw used for movement (the tick's rotation). */
    public float yaw;
    /** Pitch of the tick (swimming steers vertically along the look). */
    public float pitch;
    /** Sprint state at the start of the tick (baseTick), before this tick's sprint changes. */
    public boolean sprintBase;
    /** The tick starts in the swimming pose (0.6 high): out of water that is crawling, which slows like sneaking. */
    public boolean swimPose;
    /** Crawling: the swimming pose forced on land by a ceiling too low for a crouch (0.10.0). */
    public boolean crawl;
    /** A riptide boost (and the lift on the ground) was applied before this tick (0.10.0). */
    public boolean riptide;
    /**
     * Stuck-in-block multiplier left by the previous tick's {@code checkInsideBlocks} (cobweb
     * 0.25/0.05/0.25, sweet berry bush 0.8/0.75/0.8); all zero when not stuck.
     */
    public double stuckX;
    public double stuckY;
    public double stuckZ;
    /**
     * 0.11.0: the player may walk on powder snow (leather boots): its collision context and the
     * 0.2 climb inside it.
     */
    public boolean powderWalk;
    /**
     * 0.11.0: the powder-snow freezing modifier of movement_speed the client applies this tick (an
     * ADD_VALUE amount, -0.05 x the frozen fraction; 0 for none). The client recomputes it from its
     * synced frozen ticks after every travel, and the server's attribute packets carry its own.
     */
    public double frostAdd;

    public void copyFrom(TickInput o) {
        forward = o.forward;
        strafe = o.strafe;
        jump = o.jump;
        sprint = o.sprint;
        sprintModifier = o.sprintModifier;
        sneakSlow = o.sneakSlow;
        shiftDown = o.shiftDown;
        useItem = o.useItem;
        attackSlowdowns = o.attackSlowdowns;
        yaw = o.yaw;
        pitch = o.pitch;
        sprintBase = o.sprintBase;
        swimPose = o.swimPose;
        crawl = o.crawl;
        riptide = o.riptide;
        stuckX = o.stuckX;
        stuckY = o.stuckY;
        stuckZ = o.stuckZ;
        powderWalk = o.powderWalk;
        frostAdd = o.frostAdd;
    }

    public boolean stuck() {
        return stuckX * stuckX + stuckY * stuckY + stuckZ * stuckZ > 1.0E-7;
    }

    public boolean hasMovementInput() {
        return forward != 0 || strafe != 0;
    }

    @Override
    public String toString() {
        return "f" + forward + " s" + strafe + (jump ? " jump" : "") + (sprint ? " sprint" : "")
                + (sprintModifier != sprint ? " mod=" + sprintModifier : "") + (sneakSlow ? " sneak" : "")
                + (shiftDown ? " shift" : "") + (useItem ? " use" : "")
                + (attackSlowdowns > 0 ? " hit" + attackSlowdowns : "") + (stuck() ? " stuck" : "")
                + (crawl ? " crawl" : "") + (riptide ? " riptide" : "") + (frostAdd != 0.0 ? " frost" : "");
    }
}
