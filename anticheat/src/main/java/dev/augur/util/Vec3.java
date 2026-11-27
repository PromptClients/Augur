package dev.augur.util;

/** Small mutable vector, reused in hot paths to avoid allocation. */
public final class Vec3 {
    public double x;
    public double y;
    public double z;

    public Vec3 set(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
        return this;
    }

    public double length() {
        return Math.sqrt(x * x + y * y + z * z);
    }

    @Override
    public String toString() {
        return "(" + x + ", " + y + ", " + z + ")";
    }
}
