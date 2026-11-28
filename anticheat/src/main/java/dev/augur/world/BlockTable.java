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
