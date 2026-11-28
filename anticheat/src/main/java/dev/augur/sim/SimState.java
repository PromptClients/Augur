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
    }
}
