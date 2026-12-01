package dev.augur.world;

import java.util.Arrays;

/**
 * Immutable per-block-state properties, indexed by the global block state id that the server
 * writes into chunk and block-change packets.
 *
 * <p>The production table is built once at startup from the server's own block registry
 * ({@link NmsBlockTableLoader}), so collision shapes, friction and jump/speed factors are exactly
 * the vanilla values for every one of the ~27k states, with no hand-maintained shape list. Unit
 * tests build small synthetic tables with {@link Builder}.</p>
 *
 * <p>Shapes are flattened arrays of boxes in block-local coordinates:
 * {@code [minX, minY, minZ, maxX, maxY, maxZ, minX, ...]}.</p>
 */
public final class BlockTable {
    public static final int AIR = 1;
    /** Collision shape is exactly the unit cube. */
    public static final int FULL_COLLISION = 1 << 1;
    /** No collision boxes at all. */
    public static final int NO_COLLISION = 1 << 2;
    /** Shape depends on context we do not model (entity, position offset, block entity). */
    public static final int DYNAMIC = 1 << 3;
    public static final int CLIMBABLE = 1 << 4;
    public static final int WATER = 1 << 5;
    public static final int LAVA = 1 << 6;
    public static final int SLIME = 1 << 7;
    public static final int HONEY = 1 << 8;
    public static final int BED = 1 << 9;
    /** Cobweb / sweet berry bush: multiplies movement (stuck speed). */
    public static final int STUCK = 1 << 10;
    public static final int SCAFFOLDING = 1 << 11;
    public static final int BUBBLE_COLUMN = 1 << 12;
    /** Fences (tag), special-cased by {@code Entity.getOnPos} for small offsets. */
    public static final int FENCE = 1 << 13;
    /** Walls and fence gates, special-cased by {@code Entity.getOnPos} for every offset. */
    public static final int WALL_GATE = 1 << 20;
    public static final int TRAPDOOR = 1 << 14;
    public static final int POWDER_SNOW = 1 << 15;
    /** Interaction (outline) shape is exactly the unit cube. */
    public static final int FULL_OUTLINE = 1 << 16;
    /** Replaceable by placement (air, grass, fluids...). */
    public static final int REPLACEABLE = 1 << 17;
    /** Any fluid state (incl. waterlogged blocks). */
    public static final int FLUID = 1 << 18;
    /** Block applies special movement we do not simulate (soul sand bubble, magma column...). */
    public static final int SPECIAL_MOVEMENT = 1 << 19;
    /** Sweet berry bush (a {@link #STUCK} block with the 0.8/0.75/0.8 multiplier); cobweb otherwise. */
    public static final int BERRY = 1 << 21;
    /** Flowing fluid with {@code FALLING=true} (its flow turns downward next to solid faces). */
    public static final int FLUID_FALLING = 1 << 22;
    /** {@code BlockState.blocksMotion()}: fluid flow does not look below this neighbour. */
    public static final int BLOCKS_MOTION = 1 << 23;
    /** An {@code IceBlock}: never blocks a falling fluid's flow. */
    public static final int ICE = 1 << 24;
    /** {@code isFaceSturdy} (full square) for the north, east, south and west faces. */
    public static final int SOLID_NORTH = 1 << 25;
    public static final int SOLID_EAST = 1 << 26;
    public static final int SOLID_SOUTH = 1 << 27;
    public static final int SOLID_WEST = 1 << 28;
    /** Full opaque cube (canOcclude, full collision and outline): hides the faces of its neighbours. */
    public static final int OPAQUE = 1 << 29;
    /**
     * 0.11.0: shapes are moved by the block's random render offset (plants, bamboo, pointed
     * dripstone), which {@link #offsetX}/{@link #offsetY}/{@link #offsetZ} reproduce exactly from the
     * position. The stored shapes are the unmoved ones. Before 0.11.0 these states were
     * {@link #DYNAMIC}, and the engine exempted every tick near short grass or a flower.
     */
    public static final int OFFSET = 1 << 30;
    /** A bubble column with {@code DRAG_DOWN=true} (soul sand); otherwise it pushes up (magma). */
    public static final int BUBBLE_DOWN = 1 << 31;

    /**
     * 0.11.0: collision shapes that depend on the entity ({@code EntityCollisionContext}): the
     * table stores none for these states; {@code CollisionSpace} adds the right one per hypothesis.
     * Scaffolding: the stable shape when the entity's feet are above the block and it is not
     * descending; the bottom slab of an unsupported bottom scaffolding when the feet are above the
     * block below. Powder snow: a 0.9-high box after a fall over 2.5 blocks, the full block for an
     * entity in leather boots above it and not descending, nothing otherwise.
     */
    public static final byte CTX_NONE = 0;
    public static final byte CTX_SCAFFOLDING = 1;
    /** Scaffolding with {@code DISTANCE != 0} and {@code BOTTOM=true}: may also give the bottom slab. */
    public static final byte CTX_SCAFFOLDING_BOTTOM = 2;
    public static final byte CTX_POWDER_SNOW = 3;

    /** Vanilla's {@code ScaffoldingBlock.STABLE_SHAPE}, {@code UNSTABLE_SHAPE_BOTTOM} and powder snow's falling shape. */
    private static volatile double[] scaffoldingStable = {
            0, 0.875, 0, 1, 1, 1,
            0, 0, 0, 0.125, 1, 0.125,
            0.875, 0, 0, 1, 1, 0.125,
            0, 0, 0.875, 0.125, 1, 1,
            0.875, 0, 0.875, 1, 1, 1};
    private static volatile double[] scaffoldingBottom = {0, 0, 0, 1, 0.125, 1};
    private static volatile double[] powderSnowFalling = {0, 0, 0, 1, (double) 0.9F, 1};

    /** Offset types (vanilla {@code BlockBehaviour.OffsetType}). */
    public static final byte OFFSET_NONE = 0;
    public static final byte OFFSET_XZ = 1;
    public static final byte OFFSET_XYZ = 2;
    /** Which shapes the offset moves (short grass keeps its outline in place, flowers move it). */
    public static final byte OFFSET_MOVES_COLLISION = 1;
    public static final byte OFFSET_MOVES_OUTLINE = 2;

    /** Rock a decoy ore can replace: none, stone-like, deepslate-like, nether rock. */
    public static final byte HOST_NONE = 0;
    public static final byte HOST_STONE = 1;
    public static final byte HOST_DEEPSLATE = 2;
    public static final byte HOST_NETHER = 3;

    private static final double[] UNIT_CUBE = {0, 0, 0, 1, 1, 1};
    private static final double[] NONE = new double[0];

    private static volatile BlockTable active = defaultTable();

    private final int size;
    private final int[] flags;
    private final float[] friction;
    private final float[] speedFactor;
    private final float[] jumpFactor;
    private final double[][] collision;
    private final double[][] outline;
    private final float[] fluidHeight;
    private final String source;
    private final int fullCubeId;
    private final byte[] host;
    private final int[] decoyIds;
    private final byte[] offsetType;
    private final float[] offsetMaxH;
    private final float[] offsetMaxV;
    private final byte[] offsetShapes;
    private final byte[] contextKind;
    private final byte[] ladderFacing;
    private final byte[] anchorCharge;
    private final byte[] bedConnected;
    private final byte[] trapdoorFacing;
    private final byte[] shulkerFacing;

    private BlockTable(Builder b) {
        this.size = b.size;
        this.flags = b.flags;
        this.friction = b.friction;
        this.speedFactor = b.speedFactor;
        this.jumpFactor = b.jumpFactor;
        this.collision = b.collision;
        this.outline = b.outline;
        this.fluidHeight = b.fluidHeight;
        this.source = b.source;
        this.host = b.host;
        this.decoyIds = b.decoyIds.clone();
        this.offsetType = b.offsetType;
        this.offsetMaxH = b.offsetMaxH;
        this.offsetMaxV = b.offsetMaxV;
        this.offsetShapes = b.offsetShapes;
        this.contextKind = b.contextKind;
        this.ladderFacing = b.ladderFacing;
        this.trapdoorFacing = b.trapdoorFacing;
        this.shulkerFacing = b.shulkerFacing;
        this.anchorCharge = b.anchorCharge;
        this.bedConnected = b.bedConnected;
        int cube = -1;
        for (int i = 0; i < size && cube < 0; i++) {
            if ((flags[i] & (FULL_COLLISION | DYNAMIC)) == FULL_COLLISION) {
                cube = i;
            }
        }
        this.fullCubeId = cube;
    }

    /** Some solid full-cube state id (used to model the client's predicted block placements), or -1. */
    public int fullCubeId() {
        return fullCubeId;
    }

    /** Which rock family a state is, for decoy ores ({@link #HOST_NONE} if none). */
    public byte host(int id) {
        return known(id) ? host[id] : HOST_NONE;
    }

    /** Default state id of the decoy ore for a host kind (diamond, deepslate diamond, ancient debris), or -1. */
    public int decoyFor(byte hostKind) {
        return hostKind <= 0 || hostKind > 3 ? -1 : decoyIds[hostKind - 1];
    }

    /** The table currently in use. */
    public static BlockTable get() {
        return active;
    }

    public static void install(BlockTable table) {
        active = table;
    }

    public boolean known(int id) {
        return id >= 0 && id < size;
    }

    public int size() {
        return size;
    }

    public String source() {
        return source;
    }

    /** Unknown ids are reported as {@link #DYNAMIC} so callers stay conservative. */
    public int flags(int id) {
        return known(id) ? flags[id] : DYNAMIC;
    }

    public float friction(int id) {
        return known(id) ? friction[id] : 0.6F;
    }

    public float speedFactor(int id) {
        return known(id) ? speedFactor[id] : 1.0F;
    }

    public float jumpFactor(int id) {
        return known(id) ? jumpFactor[id] : 1.0F;
    }

    /**
     * {@code FluidState.getOwnHeight()} (amount / 9, so 8/9 for a source), 0 for no fluid. The
     * height a client uses is 1.0 instead when the cell above holds the same fluid.
     */
    public float fluidOwnHeight(int id) {
        return known(id) ? fluidHeight[id] : 0.0F;
    }

    /** Collision boxes in block-local coordinates (never null). */
    public double[] collision(int id) {
        if (!known(id)) {
            return UNIT_CUBE;
        }
        double[] c = collision[id];
        return c == null ? NONE : c;
    }

    /** Offset type of a state ({@link #OFFSET_NONE} unless flagged {@link #OFFSET}). */
    public byte offsetType(int id) {
        return known(id) ? offsetType[id] : OFFSET_NONE;
    }

    /** Vanilla {@code Mth.getSeed(x, 0, z)}, the seed of a block's render offset. */
    public static long offsetSeed(int x, int z) {
        long l = (long) (x * 3129871) ^ (long) z * 116129781L;
        l = l * l * 42317861L + l * 11L;
        return l >> 16;
    }

    /** Vanilla {@code Mth.clamp(double, double, double)}. */
    private static double clamp(double v, double min, double max) {
        return v < min ? min : Math.min(v, max);
    }

    /** Entity-dependent collision of a state ({@link #CTX_NONE} for ordinary blocks). */
    public byte contextKind(int id) {
        return known(id) ? contextKind[id] : CTX_NONE;
    }

    /**
     * 0.12.0: the facing of a ladder ({@code Direction.ordinal() + 1}), 0 for every other state.
     * Only {@code Blocks.LADDER} counts for vanilla's trapdoor rule, not vines or scaffolding.
     */
    public byte ladderFacing(int id) {
        return known(id) ? ladderFacing[id] : 0;
    }

    /**
     * 0.12.0: the facing of an <em>open</em> trapdoor ({@code Direction.ordinal() + 1}), 0 for closed
     * trapdoors and every other state. {@code LivingEntity.onClimbable}: an open trapdoor above a
     * ladder with the same facing is climbable (exempted before 0.12.0, see {@link #climbableAt}).
     */
    public byte trapdoorFacing(int id) {
        return known(id) ? trapdoorFacing[id] : 0;
    }

    /**
     * 0.12.0: the facing of a shulker box ({@code Direction.ordinal() + 1}), 0 for every other state.
     * A closed shulker box is a full cube; while its lid moves (the block entity's animation, driven
     * by the block events the client received) the box grows and pushes entities, and the engine
     * leaves those ticks out. Every shulker box was dynamic before 0.12.0.
     */
    public byte shulkerFacing(int id) {
        return known(id) ? shulkerFacing[id] : 0;
    }

    /**
     * 0.13.0: a respawn anchor's charge plus one (1-5), 0 for every other state. A charged anchor
     * explodes when used where anchors do not work (everywhere but the Nether), and anchor optimizers
     * (HCsCR and others) drop the player's collision with it on the click, before the server answers.
     */
    public byte anchorCharge(int id) {
        return known(id) ? anchorCharge[id] : 0;
    }

    /**
     * 0.13.0: for a bed half, the direction of the other half ({@code Direction.ordinal() + 1},
     * {@code BedBlock.getConnectedDirection}), 0 for every other state.
     */
    public byte bedConnected(int id) {
        return known(id) ? bedConnected[id] : 0;
    }

    /** {@code LivingEntity.onClimbable} for the cell holding {@code id} with {@code below} under it. */
    public boolean climbableAt(int id, int below) {
        if ((flags(id) & CLIMBABLE) != 0) {
            return true;
        }
        byte f = trapdoorFacing(id);
        return f != 0 && ladderFacing(below) == f;
    }

    public static double[] scaffoldingStableShape() {
        return scaffoldingStable;
    }

    public static double[] scaffoldingBottomShape() {
        return scaffoldingBottom;
    }

    public static double[] powderSnowFallingShape() {
        return powderSnowFalling;
    }

    /** Installs the server's own context shapes (the defaults above are vanilla 1.21.1's). */
    public static void installContextShapes(double[] stable, double[] bottom, double[] falling) {
        if (stable != null && stable.length > 0) {
            scaffoldingStable = stable;
        }
        if (bottom != null && bottom.length > 0) {
            scaffoldingBottom = bottom;
        }
        if (falling != null && falling.length > 0) {
            powderSnowFalling = falling;
        }
    }

    /** Which shapes the offset moves ({@link #OFFSET_MOVES_COLLISION} | {@link #OFFSET_MOVES_OUTLINE}). */
    public byte offsetShapes(int id) {
        return known(id) ? offsetShapes[id] : 0;
    }

    public float offsetMaxH(int id) {
        return known(id) ? offsetMaxH[id] : 0.0F;
    }

    public float offsetMaxV(int id) {
        return known(id) ? offsetMaxV[id] : 0.0F;
    }

    /** The offset moves this state's collision shape (see {@link #OFFSET}). */
    public boolean offsetMovesCollision(int id) {
        return known(id) && (offsetShapes[id] & OFFSET_MOVES_COLLISION) != 0;
    }

    /** The offset moves this state's outline (interaction) shape. */
    public boolean offsetMovesOutline(int id) {
        return known(id) && (offsetShapes[id] & OFFSET_MOVES_OUTLINE) != 0;
    }

    /** X of the block's offset at a position (0 for states without one). */
    public double offsetX(int id, int x, int z) {
        return known(id) ? offsetX(offsetType[id], offsetMaxH[id], x, z) : 0.0;
    }

    /** Y of the block's offset at a position (only {@link #OFFSET_XYZ} states have one). */
    public double offsetY(int id, int x, int z) {
        return known(id) ? offsetY(offsetType[id], offsetMaxV[id], x, z) : 0.0;
    }

    /** Z of the block's offset at a position (0 for states without one). */
    public double offsetZ(int id, int x, int z) {
        return known(id) ? offsetZ(offsetType[id], offsetMaxH[id], x, z) : 0.0;
    }

    /** Vanilla's XZ/XYZ offset function, x part, for a block with the given maximum horizontal offset. */
    public static double offsetX(byte type, float maxHorizontal, int x, int z) {
        if (type == OFFSET_NONE) {
            return 0.0;
        }
        long l = offsetSeed(x, z);
        double f = maxHorizontal;
        return clamp(((double) ((float) (l & 15L) / 15.0F) - 0.5) * 0.5, -f, f);
    }

    /** Vanilla's XYZ offset function, y part (0 for XZ offsets). */
    public static double offsetY(byte type, float maxVertical, int x, int z) {
        if (type != OFFSET_XYZ) {
            return 0.0;
        }
        long l = offsetSeed(x, z);
        return ((double) ((float) (l >> 4 & 15L) / 15.0F) - 1.0) * (double) maxVertical;
    }

    /** Vanilla's XZ/XYZ offset function, z part. */
    public static double offsetZ(byte type, float maxHorizontal, int x, int z) {
        if (type == OFFSET_NONE) {
            return 0.0;
        }
        long l = offsetSeed(x, z);
        double f = maxHorizontal;
        return clamp(((double) ((float) (l >> 8 & 15L) / 15.0F) - 0.5) * 0.5, -f, f);
    }

    /** Interaction/outline boxes in block-local coordinates (never null). */
    public double[] outline(int id) {
        if (!known(id)) {
            return UNIT_CUBE;
        }
        double[] c = outline[id];
        return c == null ? NONE : c;
    }

    public static Builder builder(int size, String source) {
        return new Builder(size, source);
    }

    /**
     * Minimal table used until the NMS loader runs (and when it fails): id 0 is air, every other
     * id is an unknown, dynamic full cube. Prediction treats dynamic blocks as uncertain.
     */
    static BlockTable defaultTable() {
        Builder b = new Builder(1, "default");
        b.set(0, AIR | NO_COLLISION | REPLACEABLE, 0.6F, 1.0F, 1.0F, null, null);
        return b.build();
    }

    public static final class Builder {
        private final int size;
        private final int[] flags;
        private final float[] friction;
        private final float[] speedFactor;
        private final float[] jumpFactor;
        private final double[][] collision;
        private final double[][] outline;
        private final float[] fluidHeight;
        private final String source;
        private final byte[] host;
        private final int[] decoyIds = {-1, -1, -1};
        private final byte[] offsetType;
        private final float[] offsetMaxH;
        private final float[] offsetMaxV;
        private final byte[] offsetShapes;
        private final byte[] contextKind;
        private final byte[] ladderFacing;
        private final byte[] trapdoorFacing;
        private final byte[] shulkerFacing;
        private final byte[] anchorCharge;
        private final byte[] bedConnected;

        private Builder(int size, String source) {
            this.size = size;
            this.source = source;
            this.flags = new int[size];
            this.friction = new float[size];
            this.speedFactor = new float[size];
            this.jumpFactor = new float[size];
            this.collision = new double[size][];
            this.outline = new double[size][];
            this.fluidHeight = new float[size];
            this.host = new byte[size];
            this.offsetType = new byte[size];
            this.offsetMaxH = new float[size];
            this.offsetMaxV = new float[size];
            this.offsetShapes = new byte[size];
            this.contextKind = new byte[size];
            this.ladderFacing = new byte[size];
            this.trapdoorFacing = new byte[size];
            this.shulkerFacing = new byte[size];
            this.anchorCharge = new byte[size];
            this.bedConnected = new byte[size];
            Arrays.fill(friction, 0.6F);
            Arrays.fill(speedFactor, 1.0F);
            Arrays.fill(jumpFactor, 1.0F);
            Arrays.fill(flags, DYNAMIC);
        }

        /**
         * @param collisionBoxes flattened block-local boxes, or null for none
         * @param outlineBoxes   flattened block-local boxes, or null for none
         */
        public Builder set(int id, int stateFlags, float stateFriction, float stateSpeed, float stateJump,
                           double[] collisionBoxes, double[] outlineBoxes) {
            int f = stateFlags;
            if (collisionBoxes == null || collisionBoxes.length == 0) {
                f |= NO_COLLISION;
                collisionBoxes = null;
            } else if (isUnitCube(collisionBoxes)) {
                f |= FULL_COLLISION;
                collisionBoxes = UNIT_CUBE;
            }
            if (outlineBoxes != null && isUnitCube(outlineBoxes)) {
                f |= FULL_OUTLINE;
                outlineBoxes = UNIT_CUBE;
            } else if (outlineBoxes != null && outlineBoxes.length == 0) {
                outlineBoxes = null;
            }
            flags[id] = f;
            friction[id] = stateFriction;
            speedFactor[id] = stateSpeed;
            jumpFactor[id] = stateJump;
            collision[id] = collisionBoxes;
            outline[id] = outlineBoxes;
            if ((f & FLUID) != 0 && fluidHeight[id] == 0.0F) {
                fluidHeight[id] = 8.0F / 9.0F;
            }
            return this;
        }

        /** Fluid own height of a state (amount / 9); call after {@link #set}. */
        public Builder fluidHeight(int id, float height) {
            fluidHeight[id] = height;
            return this;
        }

        /** Marks a state that occludes its neighbours' faces; only full cubes count. Call after {@link #set}. */
        public Builder opaque(int id) {
            if ((flags[id] & (FULL_COLLISION | FULL_OUTLINE)) == (FULL_COLLISION | FULL_OUTLINE)) {
                flags[id] |= OPAQUE;
            }
            return this;
        }

        /**
         * Marks a state with vanilla's render offset; {@code movedShapes} names the shapes it moves
         * ({@link #OFFSET_MOVES_COLLISION}, {@link #OFFSET_MOVES_OUTLINE}), and those must have been
         * passed to {@link #set} unmoved. Call after {@link #set}.
         */
        public Builder offset(int id, byte type, byte movedShapes, float maxHorizontal, float maxVertical) {
            if (type == OFFSET_NONE) {
                return this;
            }
            flags[id] |= OFFSET;
            offsetType[id] = type;
            offsetShapes[id] = movedShapes;
            offsetMaxH[id] = maxHorizontal;
            offsetMaxV[id] = maxVertical;
            return this;
        }

        /** Marks a state whose collision depends on the entity ({@link #CTX_SCAFFOLDING} ...). Call after {@link #set}. */
        public Builder context(int id, byte kind) {
            contextKind[id] = kind;
            return this;
        }

        /** A ladder state facing {@code ordinal} ({@code Direction.ordinal()}). */
        public Builder ladder(int id, int ordinal) {
            ladderFacing[id] = (byte) (ordinal + 1);
            return this;
        }

        /** An open trapdoor state facing {@code ordinal} ({@code Direction.ordinal()}). */
        public Builder openTrapdoor(int id, int ordinal) {
            trapdoorFacing[id] = (byte) (ordinal + 1);
            return this;
        }

        /** A respawn anchor state with {@code charge} (0-4). */
        public Builder anchor(int id, int charge) {
            anchorCharge[id] = (byte) (charge + 1);
            return this;
        }

        /** A bed half whose other half lies toward {@code ordinal} ({@code Direction.ordinal()}). */
        public Builder bed(int id, int ordinal) {
            bedConnected[id] = (byte) (ordinal + 1);
            return this;
        }

        /** A shulker box state facing {@code ordinal}; its stored shapes are the closed full cube. */
        public Builder shulkerBox(int id, int ordinal) {
            shulkerFacing[id] = (byte) (ordinal + 1);
            return this;
        }

        /** Marks a state as rock a decoy ore may replace. */
        public Builder host(int id, byte kind) {
            host[id] = kind;
            return this;
        }

        /** Decoy ore state ids for stone-like, deepslate-like and nether hosts (-1 for none). */
        public Builder decoys(int stone, int deepslate, int nether) {
            decoyIds[0] = stone;
            decoyIds[1] = deepslate;
            decoyIds[2] = nether;
            return this;
        }

        /** Convenience for tests: a solid unit cube with the given friction. */
        public Builder solid(int id, float stateFriction) {
            return set(id, 0, stateFriction, 1.0F, 1.0F, UNIT_CUBE.clone(), UNIT_CUBE.clone());
        }

        public Builder air(int id) {
            return set(id, AIR | REPLACEABLE, 0.6F, 1.0F, 1.0F, null, null);
        }

        public BlockTable build() {
            return new BlockTable(this);
        }

        private static boolean isUnitCube(double[] b) {
            return b.length == 6 && b[0] == 0 && b[1] == 0 && b[2] == 0 && b[3] == 1 && b[4] == 1 && b[5] == 1;
        }
    }
}
