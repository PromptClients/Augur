package dev.augur.sim;

/** The client's physical state at the end of a tick (mutable, reused). */
public final class SimState {
    public double x;
    public double y;
    public double z;
    /** deltaMovement after the tick. */
    public double vx;
    public double vy;
    public double vz;
    public boolean onGround;
    public boolean horizontalCollision;
    public boolean verticalCollision;
    public float fallDistance;
    public boolean hasSupport;
    public boolean supportNoBlocks;
    public int supX;
    public int supY;
    public int supZ;
    /** Collided movement of the last simulated tick. */
    public double mx;
    public double my;
    public double mz;
    /** The last simulated tick was on a climbable block. */
    public boolean climbing;
    /** Inside a climbable block after the move (where travel decides the 0.2 climb). */
    public boolean climbableAfter;
    /** The last simulated tick bounced on a slime block or bed. */
    public boolean bounced;
    /** The last simulated tick stepped up a block edge. */
    public boolean stepped;
    /** The last simulated tick applied a stuck-in-block multiplier. */
    public boolean stuck;
    /** The last simulated tick slid down a honey block wall. */
    public boolean honeySlide;
    /** {@code Entity.isSwimming()} after the last tick's baseTick (decides the next pose). */
    public boolean swimming;
    /** The eye was in water at the start of the last tick ({@code isSubmergedInWater} one tick later). */
    public boolean eyeWater;
    /** {@link #swimming} / {@link #eyeWater} could be either (an exempt or ambiguous tick before). */
    public boolean swimUnknown;
    public boolean eyeUnknown;
    /** The last simulated tick used water or lava physics. */
    public boolean inFluid;
    /** The sneak edge back-off shortened the last tick's movement. */
    public boolean backedOff;
    /** The last simulated tick was pushed by a bubble column (0.11.0). */
    public boolean bubble;
    /** Inside powder snow after the move, wearing leather boots: the 0.2 climb applies like a ladder's. */
    public boolean powderClimbAfter;

    public void copyFrom(SimState o) {
        x = o.x;
        y = o.y;
        z = o.z;
        vx = o.vx;
        vy = o.vy;
        vz = o.vz;
        onGround = o.onGround;
        horizontalCollision = o.horizontalCollision;
        verticalCollision = o.verticalCollision;
        fallDistance = o.fallDistance;
        hasSupport = o.hasSupport;
        supportNoBlocks = o.supportNoBlocks;
        supX = o.supX;
        supY = o.supY;
        supZ = o.supZ;
        mx = o.mx;
        my = o.my;
        mz = o.mz;
        climbing = o.climbing;
        climbableAfter = o.climbableAfter;
        bounced = o.bounced;
        stepped = o.stepped;
        stuck = o.stuck;
        honeySlide = o.honeySlide;
        swimming = o.swimming;
        eyeWater = o.eyeWater;
        swimUnknown = o.swimUnknown;
        eyeUnknown = o.eyeUnknown;
        inFluid = o.inFluid;
        backedOff = o.backedOff;
        bubble = o.bubble;
        powderClimbAfter = o.powderClimbAfter;
    }
}
