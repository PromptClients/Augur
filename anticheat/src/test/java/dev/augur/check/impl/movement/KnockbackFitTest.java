package dev.augur.check.impl.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class KnockbackFitTest {

    /** Vanilla moveRelative acceleration for (strafe, forward) in {-1,0,1}. */
    private static double[] input(double strafe, double forward, double speed, double yawDeg) {
        double ix = strafe * 0.98;
        double iz = forward * 0.98;
        double lenSq = ix * ix + iz * iz;
        if (lenSq < 1.0E-7) {
            return new double[] {0.0, 0.0};
        }
        double scale = speed / (lenSq > 1.0 ? Math.sqrt(lenSq) : 1.0);
        ix *= scale;
        iz *= scale;
        double yaw = Math.toRadians(yawDeg);
        return new double[] {ix * Math.cos(yaw) - iz * Math.sin(yaw), iz * Math.cos(yaw) + ix * Math.sin(yaw)};
    }

    @Test
    void fullKnockbackWithInputIsExplained() {
        KnockbackFit fit = new KnockbackFit();
        double vx = 0.31;
        double vz = -0.22;
        for (double yaw : new double[] {0, 37, 145, -100}) {
            double[] a = input(1, 1, 0.13, yaw);
            fit.fit(vx + a[0], vz + a[1], vx, vz, yaw, yaw - 3, true, 0.1, 0.6, false, 0.006);
            assertTrue(fit.fullResidual < 1.0E-6, "residual " + fit.fullResidual);
        }
    }

    @Test
    void reducedKnockbackIsMeasured() {
        KnockbackFit fit = new KnockbackFit();
        double vx = 0.36;
        double vz = 0.12;
        double yaw = 70.0;
        double[] a = input(0, 1, 0.13, yaw);
        double k = 0.92;
        fit.fit(k * vx + a[0], k * vz + a[1], vx, vz, yaw, yaw, true, 0.1, 0.6, false, 0.006);
        assertTrue(fit.fullResidual > 0.01, "residual " + fit.fullResidual);
        assertTrue(fit.bestScale >= 0.919 && fit.bestScale < 0.98, "scale " + fit.bestScale);
    }

    @Test
    void sprintHitSlowdownIsLegitimate() {
        KnockbackFit fit = new KnockbackFit();
        double vx = -0.4;
        double vz = 0.05;
        double yaw = 200.0;
        double[] a = input(0, 1, 0.13, yaw);
        double mx = 0.6 * vx + a[0];
        double mz = 0.6 * vz + a[1];
        fit.fit(mx, mz, vx, vz, yaw, yaw, true, 0.1, 0.6, true, 0.006);
        assertTrue(fit.fullResidual < 1.0E-6);
        fit.fit(mx, mz, vx, vz, yaw, yaw, true, 0.1, 0.6, false, 0.006);
        assertTrue(fit.fullResidual > 0.05, "without an attack the 0.6 slowdown is not allowed");
    }

    @Test
    void airborneUsesAirAcceleration() {
        KnockbackFit fit = new KnockbackFit();
        double vx = 0.2;
        double vz = 0.3;
        double[] a = input(-1, 0, 0.025999999, 10.0);
        fit.fit(vx + a[0], vz + a[1], vx, vz, 10.0, 10.0, false, 0.1, 0.6, false, 0.006);
        assertEquals(0.0, fit.fullResidual, 1.0E-6);
    }
}
