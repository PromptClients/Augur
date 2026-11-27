package dev.augur.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class RayTraceTest {

    private final AABB box = new AABB().setEntity(0.0, 0.0, 3.0, 0.6, 1.8);

    @Test
    void hitsFrontFace() {
        // Eye at height 1.62, looking straight along +Z at a player whose near face is at z = 2.7.
        double d = RayTrace.intersect(0.0, 1.62, 0.0, 0.0, 0.0, 1.0, box);
        assertEquals(2.7, d, 1.0E-12);
    }

    @Test
    void missesWhenLookingAway() {
        assertEquals(RayTrace.MISS, RayTrace.intersect(0.0, 1.62, 0.0, 0.0, 0.0, -1.0, box));
        assertEquals(RayTrace.MISS, RayTrace.intersect(0.0, 1.62, 0.0, 1.0, 0.0, 0.0, box));
        // Parallel ray outside the slab.
        assertEquals(RayTrace.MISS, RayTrace.intersect(0.0, 2.5, 0.0, 0.0, 0.0, 1.0, box));
    }

    @Test
    void originInsideReturnsZero() {
        assertEquals(0.0, RayTrace.intersect(0.0, 1.0, 3.0, 0.3, 0.2, 0.9, box), 1.0E-12);
    }

    @Test
    void obliqueRayMatchesGeometry() {
        Vec3 look = new Vec3();
        // Aim at the near-face corner region from an offset position.
        double yaw = MathUtil.yawTowards(0.25 - 1.0, 2.7 - 0.0);
        MathUtil.lookVector(yaw, 0.0, look);
        double d = RayTrace.intersect(1.0, 1.0, 0.0, look.x, look.y, look.z, box);
        double expected = Math.hypot(0.25 - 1.0, 2.7);
        assertEquals(expected, d, 1.0E-9);
    }

    @Test
    void closestPointDistance() {
        assertEquals(2.7, RayTrace.distanceToBox(0.0, 1.0, 0.0, box), 1.0E-12);
        assertEquals(Math.hypot(2.7, 0.2), RayTrace.distanceToBox(0.0, 2.0, 0.0, box), 1.0E-12);
        assertEquals(0.0, RayTrace.distanceToBox(0.1, 1.0, 3.1, box), 1.0E-12);
    }

    @Test
    void unionCoversBothBoxes() {
        AABB u = new AABB().clear().unionEntity(0, 0, 0, 0.6, 1.8).unionEntity(1, 0.5, 0, 0.6, 1.8);
        assertEquals(-0.3, u.minX, 1.0E-12);
        assertEquals(1.3, u.maxX, 1.0E-12);
        assertEquals(2.3, u.maxY, 1.0E-12);
    }
}
