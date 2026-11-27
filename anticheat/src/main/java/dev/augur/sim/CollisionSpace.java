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
        this.envFlags = 0;
        this.unloaded = false;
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
                    }
                    if ((flags & BlockTable.NO_COLLISION) != 0) {
                        continue;
                    }
                    double[] shape = t.collision(id);
                    for (int i = 0; i < shape.length; i += 6) {
                        double aMinX = bx + shape[i];
                        double aMinY = by + shape[i + 1];
                        double aMinZ = bz + shape[i + 2];
                        double aMaxX = bx + shape[i + 3];
                        double aMaxY = by + shape[i + 4];
                        double aMaxZ = bz + shape[i + 5];
                        if (aMaxX < minX || aMinX > maxX || aMaxY < minY || aMinY > maxY || aMaxZ < minZ || aMinZ > maxZ) {
                            continue;
                        }
                        add(aMinX, aMinY, aMinZ, aMaxX, aMaxY, aMaxZ, bx, by, bz);
                    }
                }
            }
        }
    }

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

    /** True if no gathered box intersects the given box (strict overlap, like {@code noCollision}). */
    boolean noCollision(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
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
            if (!(boxes[o] < maxX && boxes[o + 3] > minX && boxes[o + 1] < maxY && boxes[o + 4] > minY
                    && boxes[o + 2] < maxZ && boxes[o + 5] > minZ)) {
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

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
