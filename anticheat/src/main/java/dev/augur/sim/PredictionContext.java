package dev.augur.sim;

import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;

/**
 * Everything the engine needs to know about one client tick, filled by {@code PlayerData}
 * from the packet stream (reused per player).
 */
public final class PredictionContext {
    public static final int VELOCITY_SET = 0;
    public static final int VELOCITY_ADD = 1;
    public static final int MAX_VELOCITIES = 4;

    public ClientWorld world;
    public BlockTable table;

    public long tick;
    public double x;
    public double y;
    public double z;
    public boolean positionChanged;
    public boolean onGround;
    public float yaw;
    public float pitch;
    /** Rotation of the previous movement packet (firework boosts use the previous tick's look). */
    public float prevYaw;
    public float prevPitch;

    /** Fall flying (elytra): not, certainly, or either (a start or stop in flight). */
    public static final int GLIDE_NONE = 0;
    public static final int GLIDE_CERTAIN = 1;
    public static final int GLIDE_EITHER = 2;
    public int glideMode;
    /** The pose at the start of this tick may be the 0.6-high fall-flying pose. */
    public boolean glideBoxPossible;
    /** The pose at the start of this tick may be a standing / crouching pose. */
    public boolean normalBoxPossible = true;
    /** Firework rockets that may have boosted the player at the end of the previous tick. */
    public int boostsMax;

    /**
     * Riptide (0.10.0): spin-attack strength of a riptide trident the client released this tick (0 =
     * none). {@code TridentItem.releaseUsing} runs in {@code handleKeybinds}, before the player
     * ticks: it adds {@code look * strength} to the velocity and, on the ground, moves the player
     * up 1.2 blocks. Only when the player touches water or is rained on.
     */
    public float riptideStrength;
    /** The client may have been rained on at the release (the boost may apply out of water). */
    public boolean riptideRain;
    /** The 0.6-high spin-attack pose may be active (the server's riptide flag may be applied). */
    public boolean spinBoxPossible;
    /** A spin attack may have hit an entity last tick, which multiplies the velocity by -0.2. */
    public boolean riptideBouncePossible;

    /** This packet answers a server teleport. */
    public boolean teleport;
    /** For a teleport answer: axes (1 x, 2 y, 4 z) that were relative and so kept velocity. */
    public int teleportRelative;
    /** Movement is outside the model (creative flight, elytra, vehicle, ...). */
    public boolean exempt;
    /**
     * Predict ticks that start in water or lava (vanilla 1.21 fluid physics). Off for clients whose
     * fluid physics differ (older versions through a protocol translator): those ticks are exempted.
     */
    public boolean fluidPhysics = true;
    /**
     * A 1.21.2+ client (0.15.0; newer clients join the 1.21.1 server through ViaVersion): its
     * movement follows the 1.21.2+ rules ({@link Simulator#setModern}).
     */
    public boolean modern;
    public String exemptReason;

    /**
     * The server's own copy of this player's shared flags (sprinting, swimming) may be applied by
     * the client before this tick: it overwrites the client's flags, so the sprint and swim state
     * at baseTick could be either.
     */
    public boolean selfFlagsUncertain;

    /** Sprint state after this tick's sprint packets, and whether it changed this or last tick. */
    public boolean sprinting;
    public boolean sprintUncertain;
    /** Shift key state now (edge back-off) and in the previous tick (crouch speed, hitbox). */
    public boolean shiftDown;
    public boolean shiftPrevious;
    public boolean shiftUncertain;

    public boolean useItemPossible;
    public boolean useItemCertain;

    /** Sprint-hits (0.6x slowdown) that may / must have happened this tick. */
    public int attackSlowdownMax;
    public int attackSlowdownMin;

    /** Velocity events the client may have processed before this tick. */
    public final double[] velX = new double[MAX_VELOCITIES];
    public final double[] velY = new double[MAX_VELOCITIES];
    public final double[] velZ = new double[MAX_VELOCITIES];
    public final int[] velMode = new int[MAX_VELOCITIES];
    public int velocityCount;
    /** Some velocity event must be applied this tick (its window closes now). */
    public boolean velocityMandatory;

    /** The client may have ticked without sending a packet since the last movement packet. */
    public boolean skippedTicksPossible;
    /** Another player's hitbox may overlap ours (diagnostic; the pushes themselves are below). */
    public boolean pushPossible;

    /**
     * Candidate entity pushes for this tick (blocks/tick added to the start velocity), from
     * vanilla's {@code Entity.push(Entity)} against the possible interpolated positions of each
     * overlapping player, once or twice (the local player's and the remote player's aiStep).
     */
    public static final int MAX_PUSHES = 24;
    public final double[] pushX = new double[MAX_PUSHES];
    public final double[] pushZ = new double[MAX_PUSHES];
    public int pushCount;

    /**
     * Two or more players overlap us: their pushes add up, and each one's exact amount depends on
     * where the client renders it. Bounds of the summed push per axis (each player's candidates and
     * no push at all).
     */
    public int pushers;
    public double crowdMinX;
    public double crowdMaxX;
    public double crowdMinZ;
    public double crowdMaxZ;

    /** Inserts a candidate at the front (tried first); drops the last one if the list is full. */
    public void prependPush(double px, double pz) {
        if (Math.abs(px) < 1.0E-7 && Math.abs(pz) < 1.0E-7) {
            return;
        }
        for (int i = 0; i < pushCount; i++) {
            if (Math.abs(pushX[i] - px) < 1.0E-6 && Math.abs(pushZ[i] - pz) < 1.0E-6) {
                return;
            }
        }
        int n = Math.min(pushCount, MAX_PUSHES - 1);
        System.arraycopy(pushX, 0, pushX, 1, n);
        System.arraycopy(pushZ, 0, pushZ, 1, n);
        pushX[0] = px;
        pushZ[0] = pz;
        pushCount = n + 1;
    }

    public void addPush(double px, double pz) {
        if (pushCount >= MAX_PUSHES || (Math.abs(px) < 1.0E-7 && Math.abs(pz) < 1.0E-7)) {
            return;
        }
        for (int i = 0; i < pushCount; i++) {
            if (Math.abs(pushX[i] - px) < 1.0E-6 && Math.abs(pushZ[i] - pz) < 1.0E-6) {
                return;
            }
        }
        pushX[pushCount] = px;
        pushZ[pushCount] = pz;
        pushCount++;
    }
    /**
     * 0.11.0: the player may walk on powder snow (leather boots, as the server sees them now), and
     * whether that changed recently enough that the client may still have the other value.
     */
    public boolean powderWalk;
    public boolean powderWalkUncertain;
    /**
     * 0.11.0: freezing modifiers of movement_speed (ADD_VALUE amounts, -0.05 x the frozen fraction)
     * the client may have applied this tick, besides none: one per frozen-ticks value the server
     * had during the last round trip. Empty unless the player was frozen recently.
     */
    public static final int MAX_FROST = 24;
    public final double[] frost = new double[MAX_FROST];
    public int frostCount;

    /** Adds a freezing-modifier candidate (no duplicates, no zero). */
    public void addFrost(double amount) {
        if (amount == 0.0 || frostCount >= MAX_FROST) {
            return;
        }
        for (int i = 0; i < frostCount; i++) {
            if (frost[i] == amount) {
                return;
            }
        }
        frost[frostCount++] = amount;
    }

    /** Evaluate the no-movement-keys hypotheses fully (an inventory screen may be open). */
    public boolean needNoInputOffset;

    public final PhysicsParams[] versions = new PhysicsParams[4];
    public int versionCount;
    public final boolean[] modifiers = new boolean[2];
    public int modifierCount;

    public void addVelocity(double vx, double vy, double vz, int mode) {
        if (velocityCount < MAX_VELOCITIES) {
            velX[velocityCount] = vx;
            velY[velocityCount] = vy;
            velZ[velocityCount] = vz;
            velMode[velocityCount] = mode;
            velocityCount++;
        }
    }

    /**
     * 0.12.0: solid entities the player collides with ({@code Entity.canBeCollidedWith}: boats and
     * shulkers) whose client box is known exactly, 6 doubles each (min xyz, max xyz).
     */
    public double[] solidBoxes = new double[6 * 8];
    public int solidCount;
    /**
     * Boxes of solid entities whose client box is not known exactly (a boat moving or interpolating,
     * a shulker peeking): the union of every box the client may show, 6 doubles each. A tick whose
     * move could reach one is left out (re-anchored), as every tick near one was before 0.12.0.
     */
    public double[] unsettledBoxes = new double[6 * 4];
    public int unsettledCount;

    public void addSolid(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, boolean exact) {
        if (exact) {
            if (solidCount * 6 == solidBoxes.length) {
                solidBoxes = java.util.Arrays.copyOf(solidBoxes, solidBoxes.length * 2);
            }
            put(solidBoxes, solidCount++, minX, minY, minZ, maxX, maxY, maxZ);
        } else {
            if (unsettledCount * 6 == unsettledBoxes.length) {
                unsettledBoxes = java.util.Arrays.copyOf(unsettledBoxes, unsettledBoxes.length * 2);
            }
            put(unsettledBoxes, unsettledCount++, minX, minY, minZ, maxX, maxY, maxZ);
        }
    }

    private static void put(double[] a, int i, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        int o = i * 6;
        a[o] = minX;
        a[o + 1] = minY;
        a[o + 2] = minZ;
        a[o + 3] = maxX;
        a[o + 4] = maxY;
        a[o + 5] = maxZ;
    }

    public void resetTick() {
        solidCount = 0;
        unsettledCount = 0;
        teleport = false;
        exempt = false;
        exemptReason = null;
        velocityCount = 0;
        velocityMandatory = false;
        attackSlowdownMax = 0;
        attackSlowdownMin = 0;
        skippedTicksPossible = false;
        pushPossible = false;
        pushCount = 0;
        pushers = 0;
        crowdMinX = crowdMaxX = crowdMinZ = crowdMaxZ = 0.0;
        needNoInputOffset = false;
        useItemPossible = false;
        useItemCertain = false;
        glideMode = GLIDE_NONE;
        glideBoxPossible = false;
        normalBoxPossible = true;
        boostsMax = 0;
        riptideStrength = 0.0F;
        riptideRain = false;
        spinBoxPossible = false;
        riptideBouncePossible = false;
        selfFlagsUncertain = false;
        frostCount = 0;
    }
}
