package dev.augur.world;

import dev.augur.util.Mth;
import dev.augur.util.Vec3;

/**
 * Block ray casting against the client world replica, following vanilla picking:
 * {@code Entity.pick} clips from the eye position along {@code calculateViewVector} against block
 * <em>outline</em> shapes ({@code ClipContext.Block.OUTLINE}, fluids ignored).
 */
public final class RayCaster {
    /** Result of the last {@link #clip}: hit distance, block and face. */
    public double hitDistance;
    public int hitX;
    public int hitY;
    public int hitZ;
    /** Face id 0..5 (down, up, north, south, west, east) of the hit, or -1. */
    public int hitFace;
    public boolean hitUnloaded;

    /** Vanilla {@code Entity.calculateViewVector}: float trigonometry through the Mth table. */
    public static Vec3 viewVector(float yaw, float pitch, Vec3 out) {
        float f = pitch * Mth.DEG_TO_RAD;
        float g = -yaw * Mth.DEG_TO_RAD;
        float h = Mth.cos(g);
        float i = Mth.sin(g);
        float j = Mth.cos(f);
        float k = Mth.sin(f);
        return out.set(i * j, -k, h * j);
    }

    /**
     * Distance along a unit-length ray to the first block outline it hits within {@code max}, or -1.
     * Cells in unloaded chunks count as no hit but set {@link #hitUnloaded}.
     *
     * @param late use the oldest possible client view (pending changes undone)
     */
    public double clip(ClientWorld world, BlockTable table, boolean late,
                       double ox, double oy, double oz, double dx, double dy, double dz, double max) {
        hitDistance = -1.0;
        hitFace = -1;
        hitUnloaded = false;
        int x = Mth.floor(ox);
        int y = Mth.floor(oy);
        int z = Mth.floor(oz);
        int stepX = dx > 0 ? 1 : (dx < 0 ? -1 : 0);
        int stepY = dy > 0 ? 1 : (dy < 0 ? -1 : 0);
        int stepZ = dz > 0 ? 1 : (dz < 0 ? -1 : 0);
        double tDeltaX = stepX == 0 ? Double.MAX_VALUE : Math.abs(1.0 / dx);
        double tDeltaY = stepY == 0 ? Double.MAX_VALUE : Math.abs(1.0 / dy);
        double tDeltaZ = stepZ == 0 ? Double.MAX_VALUE : Math.abs(1.0 / dz);
        double tMaxX = stepX == 0 ? Double.MAX_VALUE : (stepX > 0 ? (x + 1 - ox) : (ox - x)) * tDeltaX;
        double tMaxY = stepY == 0 ? Double.MAX_VALUE : (stepY > 0 ? (y + 1 - oy) : (oy - y)) * tDeltaY;
        double tMaxZ = stepZ == 0 ? Double.MAX_VALUE : (stepZ > 0 ? (z + 1 - oz) : (oz - z)) * tDeltaZ;
        for (int guard = 0; guard < 64; guard++) {
            int id = late ? world.idLate(x, y, z) : world.id(x, y, z);
            if (id == ClientWorld.UNLOADED) {
                hitUnloaded = true;
            } else {
                double[] boxes = table.outline(id);
                double best = Double.MAX_VALUE;
                int bestFace = -1;
                double bx = x;
                double by = y;
                double bz = z;
                if (boxes.length > 0 && table.offsetMovesOutline(id)) {
                    bx += table.offsetX(id, x, z);
                    by += table.offsetY(id, x, z);
                    bz += table.offsetZ(id, x, z);
                }
                for (int i = 0; i < boxes.length; i += 6) {
                    double t = intersect(ox, oy, oz, dx, dy, dz,
                            bx + boxes[i], by + boxes[i + 1], bz + boxes[i + 2],
                            bx + boxes[i + 3], by + boxes[i + 4], bz + boxes[i + 5]);
                    if (t >= 0.0 && t < best) {
                        best = t;
                        bestFace = lastFace;
                    }
                }
                if (best <= max) {
                    hitDistance = best;
                    hitX = x;
                    hitY = y;
                    hitZ = z;
                    hitFace = bestFace;
                    return best;
                }
            }
            double next = Math.min(tMaxX, Math.min(tMaxY, tMaxZ));
            if (next > max) {
                return -1.0;
            }
            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                x += stepX;
                tMaxX += tDeltaX;
            } else if (tMaxY <= tMaxZ) {
                y += stepY;
                tMaxY += tDeltaY;
            } else {
                z += stepZ;
                tMaxZ += tDeltaZ;
            }
        }
        return -1.0;
    }

    private int lastFace;

    /** Slab intersection; returns entry distance (>= 0) and sets {@link #lastFace}, or -1. */
    public double intersect(double ox, double oy, double oz, double dx, double dy, double dz,
                            double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        double tMin = 0.0;
        double tMax = Double.MAX_VALUE;
        int face = -1;
        if (Math.abs(dx) < 1.0E-12) {
            if (ox < minX || ox > maxX) {
                return -1.0;
            }
        } else {
            double t1 = (minX - ox) / dx;
            double t2 = (maxX - ox) / dx;
            int f1 = 4;
            if (t1 > t2) {
                double t = t1;
                t1 = t2;
                t2 = t;
                f1 = 5;
            }
            if (t1 > tMin) {
                tMin = t1;
                face = f1;
            }
            tMax = Math.min(tMax, t2);
        }
        if (Math.abs(dy) < 1.0E-12) {
            if (oy < minY || oy > maxY) {
                return -1.0;
            }
        } else {
            double t1 = (minY - oy) / dy;
            double t2 = (maxY - oy) / dy;
            int f1 = 0;
            if (t1 > t2) {
                double t = t1;
                t1 = t2;
                t2 = t;
                f1 = 1;
            }
            if (t1 > tMin) {
                tMin = t1;
                face = f1;
            }
            tMax = Math.min(tMax, t2);
        }
        if (Math.abs(dz) < 1.0E-12) {
            if (oz < minZ || oz > maxZ) {
                return -1.0;
            }
        } else {
            double t1 = (minZ - oz) / dz;
            double t2 = (maxZ - oz) / dz;
            int f1 = 2;
            if (t1 > t2) {
                double t = t1;
                t1 = t2;
                t2 = t;
                f1 = 3;
            }
            if (t1 > tMin) {
                tMin = t1;
                face = f1;
            }
            tMax = Math.min(tMax, t2);
        }
        if (tMax < tMin) {
            return -1.0;
        }
        lastFace = face;
        return tMin;
    }
}
