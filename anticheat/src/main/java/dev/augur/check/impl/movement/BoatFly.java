package dev.augur.check.impl.movement;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.PlayerData;
import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;

/**
 * BoatFly / vehicle fly for boats.
 *
 * <p>The rider's client simulates its boat ({@code Boat.floatBoat}): with no block under it and no
 * fluid around it the boat is IN_AIR, and its vertical velocity changes by exactly the boat gravity
 * (-0.04) per tick with no vertical drag. So between consecutive VEHICLE_MOVE packets of a boat that
 * is airborne at both ends, the vertical step must shrink by 0.04. A boat that hovers or climbs in
 * open air for several ticks is flying. Bubble columns, water, lava and any collision box near the
 * hull end the airborne state.</p>
 */
public final class BoatFly extends Check {
    private static final double HALF_WIDTH = 0.6875;
    private static final double HEIGHT = 0.5625;
    private boolean haveLast;
    private boolean haveDy;
    private boolean lastAir;
    private double lastY;
    private double lastDy;
    private int streak;

    public BoatFly(PlayerData data, CheckConfig config) {
        super(data, "BoatFly", "Gravity", config, 3.0, 0.05);
    }

    @Override
    public void onVehicleMove(double x, double y, double z, String type) {
        if (!("boat".equals(type) || "chest_boat".equals(type)) || data.isExemptForVehicle()) {
            reset();
            return;
        }
        boolean air = airborne(x, y, z);
        if (haveLast) {
            double dy = y - lastY;
            if (air && lastAir && haveDy) {
                double expected = lastDy - 0.04;
                if (dy > expected + 0.02) {
                    if (++streak >= 3) {
                        flag(1.0, json.begin().put("dy", dy, 4).put("expected", expected, 4).put("streak", streak).end());
                    }
                } else {
                    streak = 0;
                }
            } else {
                streak = 0;
            }
            lastDy = dy;
            haveDy = true;
        }
        lastAir = air;
        lastY = y;
        haveLast = true;
    }

    @Override
    public void onVehicleTeleport() {
        reset();
    }

    @Override
    public void onReset() {
        reset();
    }

    private void reset() {
        haveLast = false;
        haveDy = false;
        streak = 0;
    }

    /** No collision box within half a block under or inside the hull, no fluid or bubble column below. */
    private boolean airborne(double x, double y, double z) {
        BlockTable t = BlockTable.get();
        if (t.size() <= 1) {
            return false;
        }
        double minX = x - HALF_WIDTH;
        double maxX = x + HALF_WIDTH;
        double minZ = z - HALF_WIDTH;
        double maxZ = z + HALF_WIDTH;
        double minY = y - 0.5;
        double maxY = y + HEIGHT;
        ClientWorld w = data.world;
        for (int bx = (int) Math.floor(minX); bx <= (int) Math.floor(maxX); bx++) {
            for (int bz = (int) Math.floor(minZ); bz <= (int) Math.floor(maxZ); bz++) {
                for (int by = (int) Math.floor(y) - 3; by <= (int) Math.floor(maxY); by++) {
                    int id = w.id(bx, by, bz);
                    if (id == ClientWorld.UNLOADED) {
                        return false;
                    }
                    int f = t.flags(id);
                    if ((f & (BlockTable.FLUID | BlockTable.BUBBLE_COLUMN | BlockTable.DYNAMIC)) != 0) {
                        return false;
                    }
                    if (by < (int) Math.floor(minY)) {
                        continue;  // deeper cells only matter for fluids and bubble columns
                    }
                    double[] boxes = t.collision(id);
                    double ox = t.offsetMovesCollision(id) ? bx + t.offsetX(id, bx, bz) : bx;
                    double oy = t.offsetMovesCollision(id) ? by + t.offsetY(id, bx, bz) : by;
                    double oz = t.offsetMovesCollision(id) ? bz + t.offsetZ(id, bx, bz) : bz;
                    for (int i = 0; i < boxes.length; i += 6) {
                        if (ox + boxes[i] < maxX && ox + boxes[i + 3] > minX && oy + boxes[i + 1] < maxY
                                && oy + boxes[i + 4] > minY && oz + boxes[i + 2] < maxZ && oz + boxes[i + 5] > minZ) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }
}
