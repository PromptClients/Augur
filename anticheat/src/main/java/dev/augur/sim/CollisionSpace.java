package dev.augur.sim;

import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;

/**
 * The block collision boxes around a player for one tick, gathered once from the
 * {@link ClientWorld} and then queried by every candidate simulation.
 *
 * <p>The collision arithmetic reproduces {@code VoxelShape.collideX} for box shapes exactly:
 * a shape only blocks movement along an axis if it overlaps the moving box on the two other axes
 * by more than {@code 1e-7}, lies ahead of it (again with a {@code 1e-7} tolerance), and moves of
 * less than {@code 1e-7} collapse to zero. Multi-box voxel shapes are equivalent to the union of
 * their {@code toAabbs()} boxes for this purpose.</p>
 */
public final class CollisionSpace {
    private static final double EPS = 1.0E-7;

    private double[] boxes = new double[6 * 128];
    private int[] blockX = new int[128];
    private int[] blockY = new int[128];
    private int[] blockZ = new int[128];
    private int count;

    /** OR of block flags of every gathered cell intersecting the touch region. */
    public int envFlags;
    /** Some gathered cell belongs to a chunk the client does not have. */
    public boolean unloaded;
    /**
     * 0.12.0: a shulker box in the region whose lid the client may be moving (its shape is not the
     * cube, and an opening lid pushes entities).
     */
    public boolean lidMoving;
    /** Block Y of solid-entity boxes, which {@code findSupportingBlock} never returns. */
    static final int ENTITY_Y = Integer.MIN_VALUE;
    /** Gathered with pending changes undone (oldest possible client view). */
    public boolean late;

    public double regionMinX;
    public double regionMinY;
    public double regionMinZ;
    public double regionMaxX;
    public double regionMaxY;
    public double regionMaxZ;

    private ClientWorld world;
    private BlockTable table;

    // ---- 0.11.0: entity-dependent collision (scaffolding, powder snow) ----
    /** Boxes gathered from ordinary blocks; context boxes follow them in {@link #boxes}. */
    private int baseCount;
    private int ctxCount;
    private int[] ctxX = new int[16];
    private int[] ctxY = new int[16];
    private int[] ctxZ = new int[16];
    private byte[] ctxKind = new byte[16];
    private boolean ctxValid;
    private double ctxBottom;
    private boolean ctxDescending;
    private boolean ctxFalling;
    private boolean ctxPowderWalk;
    /** The entity's collision context applies to some gathered block. */
    public boolean contextBlocks() {
        return ctxCount > 0;
    }

    public int size() {
        return count;
    }

    /**
     * Gathers collision boxes for every block cell overlapping the region, and environment flags
     * for cells overlapping the (smaller) touch region.
     */
    public void gather(ClientWorld w, BlockTable t, boolean lateView,
                       double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                       double tMinX, double tMinY, double tMinZ, double tMaxX, double tMaxY, double tMaxZ) {
        this.world = w;
        this.table = t;
        this.late = lateView;
        this.count = 0;
        this.ctxCount = 0;
        this.ctxValid = false;
        this.envFlags = 0;
        this.unloaded = false;
        this.lidMoving = false;
        this.regionMinX = minX;
        this.regionMinY = minY;
        this.regionMinZ = minZ;
        this.regionMaxX = maxX;
        this.regionMaxY = maxY;
        this.regionMaxZ = maxZ;
        int x0 = floor(minX - EPS);
        int x1 = floor(maxX + EPS);
        int y0 = floor(minY - EPS) - 1;
        int y1 = floor(maxY + EPS);
        int z0 = floor(minZ - EPS);
        int z1 = floor(maxZ + EPS);
        int worldMin = w.minY();
        int worldMax = w.maxY();
        for (int bx = x0; bx <= x1; bx++) {
            for (int bz = z0; bz <= z1; bz++) {
                for (int by = y0; by <= y1; by++) {
                    if (by < worldMin || by >= worldMax) {
                        continue;
                    }
                    int id = lateView ? w.idLate(bx, by, bz) : w.id(bx, by, bz);
                    boolean touch = bx + 1 > tMinX && bx < tMaxX && by + 1 > tMinY && by < tMaxY
                            && bz + 1 > tMinZ && bz < tMaxZ;
                    if (id == ClientWorld.UNLOADED) {
                        if (touch) {
                            unloaded = true;
                        }
                        continue;
                    }
                    int flags = t.flags(id);
                    if (touch) {
                        envFlags |= flags;
                        // 0.12.0: an open trapdoor above a ladder facing the same way is climbable
                        // (LivingEntity.onClimbable); the engine exempted these before.
                        byte trapdoor = t.trapdoorFacing(id);
                        if (trapdoor != 0 && t.ladderFacing(lateView ? w.idLate(bx, by - 1, bz) : w.id(bx, by - 1, bz)) == trapdoor) {
                            envFlags |= BlockTable.CLIMBABLE;
                        }
                    }
                    if (t.shulkerFacing(id) != 0 && w.shulkerLidMoving(bx, by, bz)) {
                        lidMoving = true;
                    }
                    byte kind = t.contextKind(id);
                    if (kind != BlockTable.CTX_NONE) {
                        addContextCell(bx, by, bz, kind);
                    }
                    if ((flags & BlockTable.NO_COLLISION) != 0) {
                        continue;
                    }
                    double[] shape = t.collision(id);
                    double ox = bx;
                    double oy = by;
                    double oz = bz;
                    if ((flags & BlockTable.OFFSET) != 0 && t.offsetMovesCollision(id)) {
                        ox += t.offsetX(id, bx, bz);
                        oy += t.offsetY(id, bx, bz);
                        oz += t.offsetZ(id, bx, bz);
                    }
                    for (int i = 0; i < shape.length; i += 6) {
                        double aMinX = ox + shape[i];
                        double aMinY = oy + shape[i + 1];
                        double aMinZ = oz + shape[i + 2];
                        double aMaxX = ox + shape[i + 3];
                        double aMaxY = oy + shape[i + 4];
                        double aMaxZ = oz + shape[i + 5];
                        if (aMaxX < minX || aMinX > maxX || aMaxY < minY || aMinY > maxY || aMaxZ < minZ || aMinZ > maxZ) {
                            continue;
                        }
                        add(aMinX, aMinY, aMinZ, aMaxX, aMaxY, aMaxZ, bx, by, bz);
                    }
                }
            }
        }
        baseCount = count;
    }

    /**
     * 0.12.0: adds solid entities' boxes ({@code Level.getEntityCollisions}: boats and shulkers),
     * 6 doubles each, after {@link #gather} and before any {@link #context} call. They block movement
     * and fill poses like blocks, but {@code findSupportingBlock} only looks at blocks.
     */
    public void addEntityBoxes(double[] b, int n) {
        for (int i = 0; i < n; i++) {
            int o = i * 6;
            if (b[o + 3] < regionMinX || b[o] > regionMaxX || b[o + 4] < regionMinY || b[o + 1] > regionMaxY
                    || b[o + 5] < regionMinZ || b[o + 2] > regionMaxZ) {
                continue;
            }
            add(b[o], b[o + 1], b[o + 2], b[o + 3], b[o + 4], b[o + 5], 0, ENTITY_Y, 0);
        }
        baseCount = count;
    }

    private void addContextCell(int bx, int by, int bz, byte kind) {
        if (ctxCount == ctxX.length) {
            int n = ctxCount * 2;
            ctxX = java.util.Arrays.copyOf(ctxX, n);
            ctxY = java.util.Arrays.copyOf(ctxY, n);
            ctxZ = java.util.Arrays.copyOf(ctxZ, n);
            ctxKind = java.util.Arrays.copyOf(ctxKind, n);
        }
        ctxX[ctxCount] = bx;
        ctxY[ctxCount] = by;
        ctxZ[ctxCount] = bz;
        ctxKind[ctxCount] = kind;
        ctxCount++;
    }

    /**
     * Sets the colliding entity's context ({@code CollisionContext.of(entity)}): its feet height
     * when the context is created, whether it is descending (the shift key), whether its fall
     * distance is above 2.5 and whether it may walk on powder snow (leather boots). Rebuilds the
     * boxes of scaffolding and powder snow cells; free when there are none.
     */
    public void context(double entityBottom, boolean descending, float fallDistance, boolean powderWalk) {
        if (ctxCount == 0) {
            return;
        }
        boolean falling = fallDistance > 2.5F;
        if (ctxValid && entityBottom == ctxBottom && descending == ctxDescending && falling == ctxFalling
                && powderWalk == ctxPowderWalk) {
            return;
        }
        ctxValid = true;
        ctxBottom = entityBottom;
        ctxDescending = descending;
        ctxFalling = falling;
        ctxPowderWalk = powderWalk;
        count = baseCount;
        for (int i = 0; i < ctxCount; i++) {
            int by = ctxY[i];
            double[] shape = null;
            switch (ctxKind[i]) {
                case BlockTable.CTX_SCAFFOLDING, BlockTable.CTX_SCAFFOLDING_BOTTOM -> {
                    // EntityCollisionContext.isAbove: bottom > y + shape.maxY - 1.0E-5F.
                    if (entityBottom > (double) by + 1.0 - (double) 1.0E-5F && !descending) {
                        shape = BlockTable.scaffoldingStableShape();
                    } else if (ctxKind[i] == BlockTable.CTX_SCAFFOLDING_BOTTOM && entityBottom > (double) by - (double) 1.0E-5F) {
                        shape = BlockTable.scaffoldingBottomShape();
                    }
                }
                case BlockTable.CTX_POWDER_SNOW -> {
                    if (falling) {
                        shape = BlockTable.powderSnowFallingShape();
                    } else if (powderWalk && entityBottom > (double) by + 1.0 - (double) 1.0E-5F && !descending) {
                        shape = UNIT;
                    }
                }
                default -> {
                }
            }
            if (shape == null) {
                continue;
            }
            int bx = ctxX[i];
            int bz = ctxZ[i];
            for (int k = 0; k < shape.length; k += 6) {
                double aMinX = bx + shape[k];
                double aMinY = by + shape[k + 1];
                double aMinZ = bz + shape[k + 2];
                double aMaxX = bx + shape[k + 3];
                double aMaxY = by + shape[k + 4];
                double aMaxZ = bz + shape[k + 5];
                if (aMaxX < regionMinX || aMinX > regionMaxX || aMaxY < regionMinY || aMinY > regionMaxY
                        || aMaxZ < regionMinZ || aMinZ > regionMaxZ) {
                    continue;
                }
                add(aMinX, aMinY, aMinZ, aMaxX, aMaxY, aMaxZ, bx, by, bz);
            }
        }
    }

    private static final double[] UNIT = {0, 0, 0, 1, 1, 1};

    private void add(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, int bx, int by, int bz) {
        if (count == blockX.length) {
            int n = count * 2;
            boxes = java.util.Arrays.copyOf(boxes, n * 6);
            blockX = java.util.Arrays.copyOf(blockX, n);
            blockY = java.util.Arrays.copyOf(blockY, n);
            blockZ = java.util.Arrays.copyOf(blockZ, n);
        }
        int o = count * 6;
        boxes[o] = minX;
        boxes[o + 1] = minY;
        boxes[o + 2] = minZ;
        boxes[o + 3] = maxX;
        boxes[o + 4] = maxY;
        boxes[o + 5] = maxZ;
        blockX[count] = bx;
        blockY[count] = by;
        blockZ[count] = bz;
        count++;
    }

    /** Block id at a position in the same view this space was gathered with. */
    public int id(int x, int y, int z) {
        return late ? world.idLate(x, y, z) : world.id(x, y, z);
    }

    public BlockTable table() {
        return table;
    }

    // ---------------------------------------------------------------------------------------
    // Axis collision (Shapes.collide / VoxelShape.collideX)
    // ---------------------------------------------------------------------------------------

    /** Collides {@code d} along X for the moving box {@code b} (6 doubles). */
    double collideX(double[] b, double d) {
        if (Math.abs(d) < EPS) {
            return 0.0;
        }
        for (int i = 0, o = 0; i < count; i++, o += 6) {
            if (Math.abs(d) < EPS) {
                return 0.0;
            }
            // Overlap on Y and Z.
            if (!(b[1] + EPS < boxes[o + 4] && b[4] - EPS >= boxes[o + 1]
                    && b[2] + EPS < boxes[o + 5] && b[5] - EPS >= boxes[o + 2])) {
                continue;
            }
            if (d > 0.0) {
                if (b[3] - EPS < boxes[o]) {
                    double f = boxes[o] - b[3];
                    if (f >= -EPS) {
                        d = Math.min(d, f);
                    }
                }
            } else if (b[0] + EPS >= boxes[o + 3]) {
                double g = boxes[o + 3] - b[0];
                if (g <= EPS) {
                    d = Math.max(d, g);
                }
            }
        }
        return Math.abs(d) < EPS ? 0.0 : d;
    }

    double collideY(double[] b, double d) {
        if (Math.abs(d) < EPS) {
            return 0.0;
        }
        for (int i = 0, o = 0; i < count; i++, o += 6) {
            if (Math.abs(d) < EPS) {
                return 0.0;
            }
            if (!(b[0] + EPS < boxes[o + 3] && b[3] - EPS >= boxes[o]
                    && b[2] + EPS < boxes[o + 5] && b[5] - EPS >= boxes[o + 2])) {
                continue;
            }
            if (d > 0.0) {
                if (b[4] - EPS < boxes[o + 1]) {
                    double f = boxes[o + 1] - b[4];
                    if (f >= -EPS) {
                        d = Math.min(d, f);
                    }
                }
            } else if (b[1] + EPS >= boxes[o + 4]) {
                double g = boxes[o + 4] - b[1];
                if (g <= EPS) {
                    d = Math.max(d, g);
                }
            }
        }
        return Math.abs(d) < EPS ? 0.0 : d;
    }

    double collideZ(double[] b, double d) {
        if (Math.abs(d) < EPS) {
            return 0.0;
        }
        for (int i = 0, o = 0; i < count; i++, o += 6) {
            if (Math.abs(d) < EPS) {
                return 0.0;
            }
            if (!(b[0] + EPS < boxes[o + 3] && b[3] - EPS >= boxes[o]
                    && b[1] + EPS < boxes[o + 4] && b[4] - EPS >= boxes[o + 1])) {
                continue;
            }
            if (d > 0.0) {
                if (b[5] - EPS < boxes[o + 2]) {
                    double f = boxes[o + 2] - b[5];
                    if (f >= -EPS) {
                        d = Math.min(d, f);
                    }
                }
            } else if (b[2] + EPS >= boxes[o + 5]) {
                double g = boxes[o + 5] - b[2];
                if (g <= EPS) {
                    d = Math.max(d, g);
                }
            }
        }
        return Math.abs(d) < EPS ? 0.0 : d;
    }

    /**
     * {@code Entity.collideWithShapes}: Y first, then the larger horizontal axis last.
     * {@code box} is not modified; the result goes to {@code out[0..2]}.
     */
    void collideWithShapes(double dx, double dy, double dz, double[] box, double[] scratch, double[] out) {
        if (count == 0) {
            out[0] = dx;
            out[1] = dy;
            out[2] = dz;
            return;
        }
        System.arraycopy(box, 0, scratch, 0, 6);
        if (dy != 0.0) {
            dy = collideY(scratch, dy);
            if (dy != 0.0) {
                scratch[1] += dy;
                scratch[4] += dy;
            }
        }
        boolean zFirst = Math.abs(dx) < Math.abs(dz);
        if (zFirst && dz != 0.0) {
            dz = collideZ(scratch, dz);
            if (dz != 0.0) {
                scratch[2] += dz;
                scratch[5] += dz;
            }
        }
        if (dx != 0.0) {
            dx = collideX(scratch, dx);
            if (!zFirst && dx != 0.0) {
                scratch[0] += dx;
                scratch[3] += dx;
            }
        }
        if (!zFirst && dz != 0.0) {
            dz = collideZ(scratch, dz);
        }
        out[0] = dx;
        out[1] = dy;
        out[2] = dz;
    }

    /** Pre-1.14 / prismarine order: Y, then X, then Z, regardless of magnitudes. */
    void collideWithShapesLegacy(double dx, double dy, double dz, double[] box, double[] scratch, double[] out) {
        if (count == 0) {
            out[0] = dx;
            out[1] = dy;
            out[2] = dz;
            return;
        }
        System.arraycopy(box, 0, scratch, 0, 6);
        if (dy != 0.0) {
            dy = collideY(scratch, dy);
            scratch[1] += dy;
            scratch[4] += dy;
        }
        if (dx != 0.0) {
            dx = collideX(scratch, dx);
            scratch[0] += dx;
            scratch[3] += dx;
        }
        if (dz != 0.0) {
            dz = collideZ(scratch, dz);
        }
        out[0] = dx;
        out[1] = dy;
        out[2] = dz;
    }

    /**
     * {@code Entity.collectCandidateStepUpHeights}: distinct Y boundaries of shapes inside the step
     * region, relative to the box bottom, in [0, maxStep], excluding {@code exclude}. Ascending.
     *
     * @return number of candidates written to {@code out}
     */
    int stepHeights(double[] stepBox, double[] region, float maxStep, float exclude, float[] out) {
        int n = 0;
        for (int i = 0, o = 0; i < count; i++, o += 6) {
            // Only shapes that strictly intersect the step region (BlockCollisions semantics).
            if (!(boxes[o] < region[3] && boxes[o + 3] > region[0] && boxes[o + 1] < region[4] && boxes[o + 4] > region[1]
                    && boxes[o + 2] < region[5] && boxes[o + 5] > region[2])) {
                continue;
            }
            for (int k = 0; k < 2; k++) {
                float f2 = (float) (boxes[o + 1 + 3 * k] - stepBox[1]);
                if (f2 < 0.0F || f2 == exclude) {
                    continue;
                }
                if (f2 > maxStep) {
                    break;
                }
                boolean dup = false;
                for (int j = 0; j < n; j++) {
                    if (out[j] == f2) {
                        dup = true;
                        break;
                    }
                }
                if (!dup && n < out.length) {
                    out[n++] = f2;
                }
            }
        }
        // insertion sort (n is tiny)
        for (int i = 1; i < n; i++) {
            float v = out[i];
            int j = i - 1;
            while (j >= 0 && out[j] > v) {
                out[j + 1] = out[j];
                j--;
            }
            out[j + 1] = v;
        }
        return n;
    }

    /** {@link #noCollision} against ordinary blocks only, without scaffolding and powder snow boxes. */
    public boolean noCollisionIgnoringContext(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        int n = count;
        count = Math.min(count, baseCount);
        boolean free = noCollision(minX, minY, minZ, maxX, maxY, maxZ);
        count = n;
        return free;
    }

    /** True if no gathered box intersects the given box (strict overlap, like {@code noCollision}). */
    public boolean noCollision(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        for (int i = 0, o = 0; i < count; i++, o += 6) {
            if (boxes[o] < maxX && boxes[o + 3] > minX && boxes[o + 1] < maxY && boxes[o + 4] > minY
                    && boxes[o + 2] < maxZ && boxes[o + 5] > minZ) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code Level.findSupportingBlock}: the colliding block (in the thin box) whose centre is
     * closest to the entity position; ties go to the larger {@code BlockPos}.
     *
     * @return box index whose block coordinates are the support, or -1
     */
    int findSupport(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                    double px, double py, double pz) {
        int best = -1;
        double bestD = Double.MAX_VALUE;
        for (int i = 0, o = 0; i < count; i++, o += 6) {
            if (blockY[i] == ENTITY_Y || !(boxes[o] < maxX && boxes[o + 3] > minX && boxes[o + 1] < maxY
                    && boxes[o + 4] > minY && boxes[o + 2] < maxZ && boxes[o + 5] > minZ)) {
                continue;
            }
            double cx = blockX[i] + 0.5 - px;
            double cy = blockY[i] + 0.5 - py;
            double cz = blockZ[i] + 0.5 - pz;
            double d = cx * cx + cy * cy + cz * cz;
            if (d < bestD || (d == bestD && best >= 0 && compare(best, i) < 0)) {
                best = i;
                bestD = d;
            }
        }
        return best;
    }

    /** {@code Vec3i.compareTo}: by y, then z, then x. */
    private int compare(int a, int b) {
        if (blockY[a] != blockY[b]) {
            return Integer.compare(blockY[a], blockY[b]);
        }
        if (blockZ[a] != blockZ[b]) {
            return Integer.compare(blockZ[a], blockZ[b]);
        }
        return Integer.compare(blockX[a], blockX[b]);
    }

    int blockX(int i) {
        return blockX[i];
    }

    int blockY(int i) {
        return blockY[i];
    }

    int blockZ(int i) {
        return blockZ[i];
    }

    /** Highest box top below {@code y} within {@code depth}, among boxes overlapping the footprint; NaN if none. */
    public double groundBelow(double minX, double minZ, double maxX, double maxZ, double y, double depth) {
        double best = Double.NaN;
        for (int i = 0, o = 0; i < count; i++, o += 6) {
            if (boxes[o] < maxX && boxes[o + 3] > minX && boxes[o + 2] < maxZ && boxes[o + 5] > minZ) {
                double top = boxes[o + 4];
                if (top <= y + 1.0E-9 && top >= y - depth && (Double.isNaN(best) || top > best)) {
                    best = top;
                }
            }
        }
        return best;
    }

    // ---------------------------------------------------------------------------------------
    // Environment tests on the gathered view (fluids, stuck blocks)
    // ---------------------------------------------------------------------------------------

    /**
     * {@code Entity.updateFluidHeightAndDoFluidPushing} contact test for water and lava: some fluid
     * cell inside the box (deflated by 0.001) whose surface reaches the box bottom. A cell's surface
     * is its own height (amount / 9), or the full cell when the same fluid is above it. Unloaded
     * cells count as contact (callers then exempt the tick).
     */
    public boolean inFluid(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        double x0 = minX + 0.001;
        double y0 = minY + 0.001;
        double z0 = minZ + 0.001;
        int i0 = floor(x0);
        int i1 = ceil(maxX - 0.001);
        int j0 = floor(y0);
        int j1 = ceil(maxY - 0.001);
        int k0 = floor(z0);
        int k1 = ceil(maxZ - 0.001);
        for (int x = i0; x < i1; x++) {
            for (int y = j0; y < j1; y++) {
                for (int z = k0; z < k1; z++) {
                    int id = id(x, y, z);
                    if (id == ClientWorld.UNLOADED) {
                        return true;
                    }
                    int f = table.flags(id);
                    int kind = f & (BlockTable.WATER | BlockTable.LAVA);
                    if ((f & BlockTable.FLUID) == 0 || kind == 0) {
                        continue;
                    }
                    int above = id(x, y + 1, z);
                    boolean same = above != ClientWorld.UNLOADED && (table.flags(above) & kind) != 0
                            && (table.flags(above) & BlockTable.FLUID) != 0;
                    float h = same ? 1.0F : table.fluidOwnHeight(id);
                    double surface = (double) ((float) y + h);
                    if (surface >= y0) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Some water or lava cell lies under the footprint within {@code depth} below {@code y}. */
    public boolean fluidBelow(double minX, double minZ, double maxX, double maxZ, double y, double depth) {
        int i0 = floor(minX);
        int i1 = floor(maxX - 1.0E-7);
        int k0 = floor(minZ);
        int k1 = floor(maxZ - 1.0E-7);
        int j0 = floor(y - depth);
        int j1 = floor(y - 1.0E-7);
        for (int x = i0; x <= i1; x++) {
            for (int z = k0; z <= k1; z++) {
                for (int yy = j0; yy <= j1; yy++) {
                    int id = id(x, yy, z);
                    if (id != ClientWorld.UNLOADED && (table.flags(id) & (BlockTable.WATER | BlockTable.LAVA)) != 0) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // ---------------------------------------------------------------------------------------
    // Fluid physics: Entity.updateMovementInFluid, FlowingFluid.getFlow, eye submersion
    // ---------------------------------------------------------------------------------------

    /** One fluid kind's contact with a box: touching, height above the box bottom, summed flow. */
    public static final class FluidScan {
        public boolean touching;
        public double height;
        public double flowX;
        public double flowY;
        public double flowZ;
        public int count;

        void clear() {
            touching = false;
            height = 0.0;
            flowX = flowY = flowZ = 0.0;
            count = 0;
        }
    }

    private static final int[] SIDE_DX = {0, 1, 0, -1};
    private static final int[] SIDE_DZ = {-1, 0, 1, 0};
    private static final int[] SIDE_FLAG = {BlockTable.SOLID_NORTH, BlockTable.SOLID_EAST, BlockTable.SOLID_SOUTH,
            BlockTable.SOLID_WEST};
    private final double[] flowTmp = new double[3];

    /** Block flags in this view; unloaded cells read as air (as the client's empty chunk does). */
    private int cellFlags(int x, int y, int z) {
        int id = id(x, y, z);
        return id == ClientWorld.UNLOADED ? BlockTable.AIR | BlockTable.NO_COLLISION : table.flags(id);
    }

    private float ownHeight(int x, int y, int z) {
        int id = id(x, y, z);
        return id == ClientWorld.UNLOADED ? 0.0F : table.fluidOwnHeight(id);
    }

    private static boolean isKind(int flags, int kind) {
        return (flags & BlockTable.FLUID) != 0 && (flags & kind) != 0;
    }

    /** {@code FluidState.getHeight(level, pos)}: 1 when the same fluid is above, else own height; 0 if not {@code kind}. */
    public float fluidHeight(int x, int y, int z, int kind) {
        if (!isKind(cellFlags(x, y, z), kind)) {
            return 0.0F;
        }
        return isKind(cellFlags(x, y + 1, z), kind) ? 1.0F : ownHeight(x, y, z);
    }

    /** The cell holds a fluid of {@code kind} (water or lava flag). */
    public boolean fluidAt(int x, int y, int z, int kind) {
        return isKind(cellFlags(x, y, z), kind);
    }

    /** {@code Level.containsAnyLiquid}: any fluid in the cells the box overlaps (floor to ceil, exclusive). */
    public boolean containsFluid(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        int i0 = floor(minX);
        int i1 = ceil(maxX);
        int j0 = floor(minY);
        int j1 = ceil(maxY);
        int k0 = floor(minZ);
        int k1 = ceil(maxZ);
        for (int x = i0; x < i1; x++) {
            for (int y = j0; y < j1; y++) {
                for (int z = k0; z < k1; z++) {
                    if ((cellFlags(x, y, z) & BlockTable.FLUID) != 0) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * {@code Entity.updateMovementInFluid} for one fluid kind over the entity box: cells from the box
     * contracted by 0.001 (floor..ceil exclusive, x then y then z) whose surface reaches the box
     * bottom. Each one adds its flow, scaled by the running maximum height while that is below 0.4.
     */
    public void scanFluid(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, int kind,
                          FluidScan out) {
        out.clear();
        double bMinX = minX + 0.001;
        double bMinY = minY + 0.001;
        double bMinZ = minZ + 0.001;
        double bMaxX = maxX - 0.001;
        double bMaxY = maxY - 0.001;
        double bMaxZ = maxZ - 0.001;
        int i = floor(bMinX);
        int j = ceil(bMaxX);
        int k = floor(bMinY);
        int l = ceil(bMaxY);
        int m = floor(bMinZ);
        int n = ceil(bMaxZ);
        double d = 0.0;
        for (int p = i; p < j; p++) {
            for (int q = k; q < l; q++) {
                for (int r = m; r < n; r++) {
                    if (!isKind(cellFlags(p, q, r), kind)) {
                        continue;
                    }
                    double e = (double) ((float) q + fluidHeight(p, q, r, kind));
                    if (e >= bMinY) {
                        out.touching = true;
                        d = Math.max(e - bMinY, d);
                        flow(p, q, r, kind, flowTmp);
                        double fx = flowTmp[0];
                        double fy = flowTmp[1];
                        double fz = flowTmp[2];
                        if (d < 0.4) {
                            fx *= d;
                            fy *= d;
                            fz *= d;
                        }
                        out.flowX += fx;
                        out.flowY += fy;
                        out.flowZ += fz;
                        out.count++;
                    }
                }
            }
        }
        out.height = d;
    }

    /** {@code FlowingFluid.getFlow}: the normalized flow of the fluid cell at (x, y, z), into {@code out}. */
    public void flow(int x, int y, int z, int kind, double[] out) {
        float own = ownHeight(x, y, z);
        double d = 0.0;
        double e = 0.0;
        for (int dir = 0; dir < 4; dir++) {
            int nx = x + SIDE_DX[dir];
            int nz = z + SIDE_DZ[dir];
            int nf = cellFlags(nx, y, nz);
            boolean nEmpty = (nf & BlockTable.FLUID) == 0;
            boolean nSame = isKind(nf, kind);
            if (!nEmpty && !nSame) {
                continue;
            }
            float f = nSame ? ownHeight(nx, y, nz) : 0.0F;
            float g = 0.0F;
            if (f == 0.0F) {
                if ((nf & BlockTable.BLOCKS_MOTION) == 0) {
                    int bf = cellFlags(nx, y - 1, nz);
                    if ((bf & BlockTable.FLUID) == 0 || isKind(bf, kind)) {
                        f = isKind(bf, kind) ? ownHeight(nx, y - 1, nz) : 0.0F;
                        if (f > 0.0F) {
                            g = own - (f - 0.8888889F);
                        }
                    }
                }
            } else if (f > 0.0F) {
                g = own - f;
            }
            if (g != 0.0F) {
                d += (float) SIDE_DX[dir] * g;
                e += (float) SIDE_DZ[dir] * g;
            }
        }
        double vx = d;
        double vy = 0.0;
        double vz = e;
        if ((cellFlags(x, y, z) & BlockTable.FLUID_FALLING) != 0) {
            for (int dir = 0; dir < 4; dir++) {
                int nx = x + SIDE_DX[dir];
                int nz = z + SIDE_DZ[dir];
                if (flowBlocked(nx, y, nz, dir, kind) || flowBlocked(nx, y + 1, nz, dir, kind)) {
                    double len = Math.sqrt(vx * vx + vy * vy + vz * vz);
                    if (len < 1.0E-4) {
                        vx = vy = vz = 0.0;
                    } else {
                        vx /= len;
                        vy /= len;
                        vz /= len;
                    }
                    vy += -6.0;
                    break;
                }
            }
        }
        double len = Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (len < 1.0E-4) {
            out[0] = out[1] = out[2] = 0.0;
        } else {
            out[0] = vx / len;
            out[1] = vy / len;
            out[2] = vz / len;
        }
    }

    /** Debugging: every water cell of a box with its height and flow, "x,y,z:h:fx,fy,fz;". */
    /** Debugging: boxes intersecting a region, relative to the region's block origin; '*' marks context boxes. */
    public String debugBoxes(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        StringBuilder b = new StringBuilder("ctx(" + ctxBottom + "," + ctxDescending + "," + ctxFalling + "," + ctxPowderWalk + ")");
        for (int i = 0, o = 0; i < count; i++, o += 6) {
            if (boxes[o] < maxX && boxes[o + 3] > minX && boxes[o + 1] < maxY && boxes[o + 4] > minY
                    && boxes[o + 2] < maxZ && boxes[o + 5] > minZ) {
                b.append(i >= baseCount ? " *" : " ").append('[');
                for (int k = 0; k < 6; k++) {
                    b.append(k == 0 ? "" : ",").append(Math.round(boxes[o + k] * 1000.0) / 1000.0);
                }
                b.append(']');
            }
        }
        for (int i = 0; i < ctxCount; i++) {
            b.append(" cell(").append(ctxX[i]).append(',').append(ctxY[i]).append(',').append(ctxZ[i]).append(':').append(ctxKind[i]).append(')');
        }
        return b.toString();
    }

    public String debugFluidCells(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        StringBuilder b = new StringBuilder();
        int i = floor(minX + 0.001);
        int j = ceil(maxX - 0.001);
        int k = floor(minY + 0.001);
        int l = ceil(maxY - 0.001);
        int m = floor(minZ + 0.001);
        int n = ceil(maxZ - 0.001);
        for (int p = i; p < j; p++) {
            for (int q = k; q < l; q++) {
                for (int r = m; r < n; r++) {
                    if (!isKind(cellFlags(p, q, r), BlockTable.WATER)) {
                        continue;
                    }
                    flow(p, q, r, BlockTable.WATER, flowTmp);
                    b.append(p).append(',').append(q).append(',').append(r).append(':')
                            .append(String.format(java.util.Locale.ROOT, "%.4f:%.4f,%.4f,%.4f;", fluidHeight(p, q, r, BlockTable.WATER),
                                    flowTmp[0], flowTmp[1], flowTmp[2]));
                }
            }
        }
        return b.toString();
    }

    /** {@code FlowingFluid.isSolidFace} for a horizontal direction. */
    private boolean flowBlocked(int x, int y, int z, int dir, int kind) {
        int f = cellFlags(x, y, z);
        if (isKind(f, kind) || (f & BlockTable.ICE) != 0) {
            return false;
        }
        return (f & SIDE_FLAG[dir]) != 0;
    }

    /** {@code Entity.updateFluidOnEyes} water test: the cell at the eye holds water whose surface is above the eye. */
    public boolean eyeInWater(double x, double eyeY, double z) {
        int bx = floor(x);
        int by = floor(eyeY);
        int bz = floor(z);
        int f = cellFlags(bx, by, bz);
        if ((f & BlockTable.FLUID) == 0 || (f & BlockTable.WATER) == 0) {
            return false;
        }
        double e = (double) ((float) by + fluidHeight(bx, by, bz, BlockTable.WATER));
        return e > eyeY;
    }

    public boolean ultraWarm() {
        return world != null && world.ultraWarm();
    }

    /** No stuck block. */
    public static final int STUCK_NONE = 0;
    public static final int STUCK_WEB = 1;
    public static final int STUCK_BERRY = 2;
    /** Powder snow (0.11.0): 0.9/1.5/0.9, only while the feet cell is powder snow. */
    public static final int STUCK_POWDER = 3;

    /**
     * The stuck multiplier {@code Entity.checkInsideBlocks} leaves behind for a box: cells from
     * {@code floor(min + eps)} to {@code floor(max - eps)}, iterated x, y, z, last stuck block wins.
     * Vanilla uses {@code eps = 1e-7}; pre-1.13 clients (and prismarine) contract the box by 0.001.
     */
    public int stuckAt(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double eps) {
        int result = STUCK_NONE;
        int i0 = floor(minX + eps);
        int i1 = floor(maxX - eps);
        int j0 = floor(minY + eps);
        int j1 = floor(maxY - eps);
        int k0 = floor(minZ + eps);
        int k1 = floor(maxZ - eps);
        for (int x = i0; x <= i1; x++) {
            for (int y = j0; y <= j1; y++) {
                for (int z = k0; z <= k1; z++) {
                    int id = id(x, y, z);
                    if (id == ClientWorld.UNLOADED) {
                        continue;
                    }
                    int f = table.flags(id);
                    if ((f & BlockTable.STUCK) != 0) {
                        result = (f & BlockTable.BERRY) != 0 ? STUCK_BERRY : STUCK_WEB;
                    } else if ((f & BlockTable.POWDER_SNOW) != 0) {
                        // PowderSnowBlock.entityInside: a living entity is only slowed while its
                        // feet block (getInBlockState) is powder snow.
                        int fid = id(floor((minX + maxX) * 0.5), floor(minY), floor((minZ + maxZ) * 0.5));
                        if (fid != ClientWorld.UNLOADED && (table.flags(fid) & BlockTable.POWDER_SNOW) != 0) {
                            result = STUCK_POWDER;
                        }
                    }
                }
            }
        }
        return result;
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }

    private static int ceil(double v) {
        int i = (int) v;
        return v > i ? i + 1 : i;
    }
}
