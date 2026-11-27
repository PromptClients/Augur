package dev.augur.util;

/**
 * Bit-exact copies of the vanilla {@code net.minecraft.util.Mth} helpers that movement depends on.
 * Vanilla movement uses a 65536-entry float sine table, not {@link Math#sin}; the difference is
 * ~1e-4 relative, far above the precision a prediction engine needs.
 */
public final class Mth {
    private static final float[] SIN = new float[65536];
    /** {@code (float) (Math.PI / 180.0)}, as used by vanilla for yaw to radians. */
    public static final float DEG_TO_RAD = (float) (Math.PI / 180.0);

    static {
        for (int i = 0; i < SIN.length; i++) {
            SIN[i] = (float) Math.sin(i * Math.PI * 2.0 / 65536.0);
        }
    }

    private Mth() {
    }

    public static float sin(float value) {
        return SIN[(int) (value * 10430.378F) & 65535];
    }

    public static float cos(float value) {
        return SIN[(int) (value * 10430.378F + 16384.0F) & 65535];
    }

    public static int floor(double value) {
        int i = (int) value;
        return value < i ? i - 1 : i;
    }

    /** {@code Mth.equal}: |a - b| < 1e-5 (float epsilon). */
    public static boolean equal(double a, double b) {
        return Math.abs(b - a) < 1.0E-5F;
    }

    public static double clamp(double v, double min, double max) {
        return v < min ? min : Math.min(v, max);
    }
}
