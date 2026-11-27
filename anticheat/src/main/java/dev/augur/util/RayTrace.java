package dev.augur.util;

/** Allocation-free ray / box geometry. */
public final class RayTrace {

    /** Returned by {@link #intersect} when the ray misses. */
    public static final double MISS = -1.0;

    private RayTrace() {
    }

    /**
     * Slab-method ray/AABB intersection.
     *
     * @param dirX ray direction; does not need to be normalised, distances are returned in units of
     *             the direction's length (pass a unit vector to get blocks)
     * @return distance to the entry point, {@code 0} if the origin is inside the box, or {@link #MISS}
     */
    public static double intersect(double originX, double originY, double originZ,
                                   double dirX, double dirY, double dirZ, AABB box) {
        double tMin = Double.NEGATIVE_INFINITY;
        double tMax = Double.POSITIVE_INFINITY;

        if (Math.abs(dirX) < 1.0E-12) {
            if (originX < box.minX || originX > box.maxX) {
                return MISS;
            }
        } else {
            double inv = 1.0 / dirX;
            double t1 = (box.minX - originX) * inv;
            double t2 = (box.maxX - originX) * inv;
            tMin = Math.max(tMin, Math.min(t1, t2));
            tMax = Math.min(tMax, Math.max(t1, t2));
        }

        if (Math.abs(dirY) < 1.0E-12) {
            if (originY < box.minY || originY > box.maxY) {
                return MISS;
            }
        } else {
            double inv = 1.0 / dirY;
            double t1 = (box.minY - originY) * inv;
            double t2 = (box.maxY - originY) * inv;
            tMin = Math.max(tMin, Math.min(t1, t2));
            tMax = Math.min(tMax, Math.max(t1, t2));
        }

        if (Math.abs(dirZ) < 1.0E-12) {
            if (originZ < box.minZ || originZ > box.maxZ) {
                return MISS;
            }
        } else {
            double inv = 1.0 / dirZ;
            double t1 = (box.minZ - originZ) * inv;
            double t2 = (box.maxZ - originZ) * inv;
            tMin = Math.max(tMin, Math.min(t1, t2));
            tMax = Math.min(tMax, Math.max(t1, t2));
        }

        if (tMax < tMin || tMax < 0.0) {
            return MISS;
        }
        return Math.max(tMin, 0.0);
    }

    /** Euclidean distance from a point to the closest point of a box (0 if inside). */
    public static double distanceToBox(double px, double py, double pz, AABB box) {
        double dx = Math.max(Math.max(box.minX - px, 0.0), px - box.maxX);
        double dy = Math.max(Math.max(box.minY - py, 0.0), py - box.maxY);
        double dz = Math.max(Math.max(box.minZ - pz, 0.0), pz - box.maxZ);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
