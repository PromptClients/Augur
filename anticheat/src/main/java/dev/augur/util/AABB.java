package dev.augur.util;

/** Mutable axis-aligned bounding box. Reused per check so the reach path never allocates. */
public final class AABB {
    public double minX;
    public double minY;
    public double minZ;
    public double maxX;
    public double maxY;
    public double maxZ;
    private boolean empty = true;

    public AABB set(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
        this.empty = false;
        return this;
    }

    /** Sets this box to an entity hitbox whose feet are at (x, y, z). */
    public AABB setEntity(double x, double y, double z, double width, double height) {
        double h = width / 2.0;
        return set(x - h, y, z - h, x + h, y + height, z + h);
    }

    public AABB clear() {
        empty = true;
        return this;
    }

    public boolean isEmpty() {
        return empty;
    }

    /** Grows this box so it also contains the entity hitbox at (x, y, z). */
    public AABB unionEntity(double x, double y, double z, double width, double height) {
        double h = width / 2.0;
        if (empty) {
            return set(x - h, y, z - h, x + h, y + height, z + h);
        }
        minX = Math.min(minX, x - h);
        minY = Math.min(minY, y);
        minZ = Math.min(minZ, z - h);
        maxX = Math.max(maxX, x + h);
        maxY = Math.max(maxY, y + height);
        maxZ = Math.max(maxZ, z + h);
        return this;
    }

    public AABB expand(double amount) {
        minX -= amount;
        minY -= amount;
        minZ -= amount;
        maxX += amount;
        maxY += amount;
        maxZ += amount;
        return this;
    }

    public double centerX() {
        return (minX + maxX) * 0.5;
    }

    public double centerY() {
        return (minY + maxY) * 0.5;
    }

    public double centerZ() {
        return (minZ + maxZ) * 0.5;
    }

    public boolean contains(double x, double y, double z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    @Override
    public String toString() {
        return "AABB[" + minX + ", " + minY + ", " + minZ + " -> " + maxX + ", " + maxY + ", " + maxZ + "]";
    }
}
