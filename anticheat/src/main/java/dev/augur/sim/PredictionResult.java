package dev.augur.sim;

/** Outcome of predicting one client tick. Reused per player; consumers must copy what they keep. */
public final class PredictionResult {
    public enum Relaxation {
        NONE,
        /** Only explained without the mandatory 0.6x sprint-hit slowdown. */
        KEEP_SPRINT,
        /** Only explained without the mandatory 0.2x item-use slowdown. */
        NO_SLOW,
        /** Only explained by sprinting without forward input (omni-sprint). */
        OMNI_SPRINT,
        /** Only explained by jumping while not on the ground. */
        AIR_JUMP,
        /** Only explained without the knockback the client must have applied. */
        IGNORED_VELOCITY,
        /** Only explained without the cobweb / berry bush slowdown (NoWeb). */
        NO_WEB
    }

    /** False when the tick was not predicted (exempt environment, teleport, first tick...). */
    public boolean predicted;
    public String exemptReason;

    public double offset;
    public double offsetX;
    public double offsetY;
    public double offsetZ;
    public double predictedX;
    public double predictedY;
    public double predictedZ;
    public double actualX;
    public double actualY;
    public double actualZ;

    public boolean predictedOnGround;
    public boolean reportedOnGround;
    /** The ground state is certain (not after a teleport / exemption). */
    public boolean groundReliable;

    public final TickInput input = new TickInput();
    /** Index of the velocity event the best hypothesis used, or -1. */
    public int velocityUsed;
    public boolean usedSkippedTick;

    public Relaxation relaxation = Relaxation.NONE;
    /** Offset of the best hypothesis under the relaxation (NaN if none). */
    public double relaxedOffset;

    /** Best offset among hypotheses with no movement keys pressed (InventoryMove evidence). */
    public double noInputOffset;

    /**
     * A movement packet without a position (rotation or ground status only) claims the client
     * moved less than 2e-4 since the last position it sent. How far beyond that the closest
     * hypothesis moved (NaN if not evaluated): a positive value means no legal input keeps the
     * player that still (a cancelled movement packet, NoFall that lands with a status packet).
     */
    public double noPositionOffset;
    /** Push from overlapping entities the best hypothesis used (blocks this tick, 0 if none). */
    public double pushUsed;
    /** Players overlapping us this tick (their pushes add up). */
    public int pushers;

    // diagnostics
    /** Ground state the winning hypothesis started from (after any start-state alternative). */
    public boolean startOnGround;
    /** Which start-state alternative explained the tick: none, ground, climb. */
    public String startAlternative = "none";
    public double startVx;
    public double startVy;
    public double startVz;
    public int velocityOptions;
    public int attackMin;
    public int attackMax;
    public boolean sprintUncertain;
    public boolean horizontalCollision;
    public boolean legacyCollision;

    public boolean bounced;
    public boolean climbing;
    public boolean stepped;
    public boolean pushPossible;
    /** A stuck-in-block multiplier (cobweb / berry bush) applied to this tick. */
    public boolean stuck;
    /** The tick started right above a water or lava surface (not in it). */
    public boolean overFluid;
    /** The best hypothesis used water or lava physics, and whether it was swimming. */
    public boolean fluid;
    public boolean swimming;
    /** Debugging only: the water cells of a fluid tick with their flows (simulation trace). */
    public String fluidCells;
    /** Fall flying (elytra) was possible this tick; {@link #glideUsed} if the best hypothesis glided. */
    public boolean glide;
    public boolean glideUsed;
    public int boostsUsed;
    /** The best hypothesis applied a riptide boost this tick (0.10.0). */
    public boolean riptideUsed;
    /** The best hypothesis crawled (forced swimming pose on land, 0.10.0). */
    public boolean crawl;
    public int hypotheses;
    public double threshold;

    void clear() {
        riptideUsed = false;
        crawl = false;
        pushers = 0;
        startOnGround = false;
        startAlternative = "none";
        predicted = false;
        exemptReason = null;
        offset = 0.0;
        offsetX = 0.0;
        offsetY = 0.0;
        offsetZ = 0.0;
        velocityUsed = -1;
        usedSkippedTick = false;
        relaxation = Relaxation.NONE;
        relaxedOffset = Double.NaN;
        bounced = false;
        climbing = false;
        stepped = false;
        pushPossible = false;
        stuck = false;
        overFluid = false;
        fluid = false;
        swimming = false;
        fluidCells = null;
        glide = false;
        glideUsed = false;
        boostsUsed = 0;
        hypotheses = 0;
        groundReliable = false;
        noInputOffset = Double.NaN;
        noPositionOffset = Double.NaN;
        pushUsed = 0.0;
    }
}
