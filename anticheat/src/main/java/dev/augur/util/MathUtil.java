package dev.augur.util;

/**
 * Rotation / sensitivity math that mirrors the vanilla 1.21.1 client.
 *
 * <p>Vanilla {@code MouseHandler.turnPlayer} converts raw mouse counts into degrees with
 * {@code f = sens * 0.6 + 0.2; step = f^3 * 8.0 * 0.15}. Every legitimate rotation delta is
 * therefore (up to float rounding) an integer multiple of {@code step}.</p>
 */
public final class MathUtil {

    /** Degrees per mouse count at the lowest (0%) sensitivity. */
    public static final double MIN_SENSITIVITY_STEP = stepForSensitivity(0.0);
    /** Degrees per mouse count at the highest (200%) sensitivity. */
    public static final double MAX_SENSITIVITY_STEP = stepForSensitivity(1.0);

    private MathUtil() {
    }

    /** Degrees of rotation per mouse count for an options-file sensitivity value in [0, 1]. */
    public static double stepForSensitivity(double sensitivity) {
        double f = sensitivity * 0.6 + 0.2;
        return f * f * f * 8.0 * 0.15;
    }

    /** Inverse of {@link #stepForSensitivity(double)}; returns the options-file value (0.5 == "100%"). */
    public static double sensitivityForStep(double step) {
        return (Math.cbrt(step / 1.2) - 0.2) / 0.6;
    }

    /** Wraps an angle into [-180, 180). */
    public static double wrapDegrees(double degrees) {
        double d = degrees % 360.0;
        if (d >= 180.0) {
            d -= 360.0;
        }
        if (d < -180.0) {
            d += 360.0;
        }
        return d;
    }

    /**
     * Tolerant Euclidean GCD on non-negative reals. Stops once the remainder drops below
     * {@code epsilon}, which absorbs float rounding noise in the inputs.
     */
    public static double gcd(double a, double b, double epsilon) {
        a = Math.abs(a);
        b = Math.abs(b);
        if (a < b) {
            double t = a;
            a = b;
            b = t;
        }
        int guard = 0;
        while (b > epsilon && guard++ < 128) {
            double r = a % b;
            a = b;
            b = r;
        }
        return a;
    }

    /** Distance (in the same unit as the inputs) from {@code value} to the nearest multiple of {@code step}. */
    public static double gridResidual(double value, double step) {
        if (step <= 0.0) {
            return Math.abs(value);
        }
        double q = value / step;
        return Math.abs(q - Math.rint(q)) * step;
    }

    /** Vanilla yaw (degrees) that faces along (dx, dz). */
    public static double yawTowards(double dx, double dz) {
        return Math.toDegrees(Math.atan2(dz, dx)) - 90.0;
    }

    /** Vanilla pitch (degrees) that faces along (dx, dy, dz). Positive pitch looks down. */
    public static double pitchTowards(double dx, double dy, double dz) {
        return -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
    }

    /** Writes the vanilla view vector for a rotation into {@code out}. */
    public static Vec3 lookVector(double yaw, double pitch, Vec3 out) {
        double p = Math.toRadians(pitch);
        double y = Math.toRadians(-yaw);
        double cosPitch = Math.cos(p);
        return out.set(Math.sin(y) * cosPitch, -Math.sin(p), Math.cos(y) * cosPitch);
    }

    /**
     * Angular distance (degrees) between a rotation and the direction from an eye position to a point.
     */
    public static double angleTo(double yaw, double pitch, double eyeX, double eyeY, double eyeZ,
                                 double px, double py, double pz) {
        double dx = px - eyeX;
        double dy = py - eyeY;
        double dz = pz - eyeZ;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1.0E-9) {
            return 0.0;
        }
        double p = Math.toRadians(pitch);
        double y = Math.toRadians(-yaw);
        double cosPitch = Math.cos(p);
        double lx = Math.sin(y) * cosPitch;
        double ly = -Math.sin(p);
        double lz = Math.cos(y) * cosPitch;
        double dot = (lx * dx + ly * dy + lz * dz) / len;
        return Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0, dot))));
    }

    public static double clamp(double v, double min, double max) {
        return v < min ? min : (v > max ? max : v);
    }

    public static double hypot(double a, double b) {
        return Math.sqrt(a * a + b * b);
    }
}
