package dev.augur.check.impl.world;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.util.Vec3;
import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import dev.augur.world.RayCaster;

/**
 * Geometry of block placement and digging (scaffold, nuker, ghost hand, far place, fake rotations).
 *
 * <p>Vanilla picks blocks once per frame: from {@code getEyePosition(partialTick)} (somewhere on the
 * segment between the previous two tick positions, at the standing or crouching eye height) along
 * {@code calculateViewVector} of the <em>current</em> rotation (LocalPlayer does not interpolate
 * its view rotation), against block outline shapes, up to the block interaction range. The rotation
 * of that tick is the one in the next movement packet. So for every placement:</p>
 * <ul>
 *   <li><b>Face</b>: the clicked face must face the eye (you cannot click the far side of a block);</li>
 *   <li><b>Reach</b>: the clicked point must be within range of some possible eye position;</li>
 *   <li><b>Ray</b>: a ray from some possible eye position along the tick's view vector must hit the
 *       clicked block first, without another block's outline in front of it, and on a full block the
 *       reported cursor must equal where that ray hits (vanilla sends the exact hit point).</li>
 * </ul>
 */
public final class BlockInteract {
    private static final double[] EYE_HEIGHTS = {1.62F, 1.27F};
    /** With the swimming, crawling, spin-attack or fall-flying pose possible (eye 0.4, 0.10.0). */
    private static final double[] EYE_HEIGHTS_LOW = {1.62F, 1.27F, 0.4F};

    private static double[] eyes(boolean lowPose, double scale) {
        double[] base = lowPose ? EYE_HEIGHTS_LOW : EYE_HEIGHTS;
        if (scale == 1.0) {
            return base;
        }
        // The player's own scale attribute (0.13.0) scales every eye height.
        double[] out = new double[base.length];
        for (int i = 0; i < base.length; i++) {
            out[i] = base[i] * scale;
        }
        return out;
    }

    private BlockInteract() {
    }

    /** Shared geometry helpers. */
    abstract static class Base extends Check {
        protected final RayCaster ray = new RayCaster();
        protected final Vec3 look = new Vec3();
        protected final double tolerance;
        protected final double range;

        Base(PlayerData data, String name, String type, CheckConfig config, double alertVl) {
            super(data, name, type, config, alertVl, 0.05);
            this.tolerance = config.getDouble("tolerance", 0.0005);
            this.range = config.getDouble("range", 4.5);
        }

        protected boolean tableReady() {
            return BlockTable.get().size() > 1;
        }

        /** Union of outline boxes of a block in world coordinates into out[6]; false if empty. */
        protected static boolean outlineBounds(int id, int x, int y, int z, double[] out) {
            BlockTable t = BlockTable.get();
            double[] b = t.outline(id);
            if (b.length == 0) {
                return false;
            }
            boolean moved = t.offsetMovesOutline(id);
            double bx = moved ? x + t.offsetX(id, x, z) : x;
            double by = moved ? y + t.offsetY(id, x, z) : y;
            double bz = moved ? z + t.offsetZ(id, x, z) : z;
            out[0] = Double.MAX_VALUE;
            out[1] = Double.MAX_VALUE;
            out[2] = Double.MAX_VALUE;
            out[3] = -Double.MAX_VALUE;
            out[4] = -Double.MAX_VALUE;
            out[5] = -Double.MAX_VALUE;
            for (int i = 0; i < b.length; i += 6) {
                out[0] = Math.min(out[0], bx + b[i]);
                out[1] = Math.min(out[1], by + b[i + 1]);
                out[2] = Math.min(out[2], bz + b[i + 2]);
                out[3] = Math.max(out[3], bx + b[i + 3]);
                out[4] = Math.max(out[4], by + b[i + 4]);
                out[5] = Math.max(out[5], bz + b[i + 5]);
            }
            return true;
        }

        /** Which side of the clicked face's plane the eye range lies; true if every eye is behind it. */
        protected static boolean faceHidden(int face, double[] box, double minEx, double minEy, double minEz,
                                            double maxEx, double maxEy, double maxEz, double tol) {
            return switch (face) {
                case 0 -> minEy > box[1] + tol;   // DOWN: eye must be below the bottom
                case 1 -> maxEy < box[4] - tol;   // UP: eye must be above the top
                case 2 -> minEz > box[2] + tol;   // NORTH (-Z)
                case 3 -> maxEz < box[5] - tol;   // SOUTH (+Z)
                case 4 -> minEx > box[0] + tol;   // WEST (-X)
                case 5 -> maxEx < box[3] - tol;   // EAST (+X)
                default -> false;
            };
        }
    }

    /** Placement checks; one instance reports all three types through distinct checks below. */
    public static final class PlaceFace extends Base {
        private final double[] box = new double[6];

        public PlaceFace(PlayerData data, CheckConfig config) {
            super(data, "Place", "Face", config, 3.0);
        }

        @Override
        public void onPlace(Actions.Place p) {
            if (!tableReady() || data.isExempt() || p.face < 0) {
                return;
            }
            int id = p.clickedId;
            if (id == ClientWorld.UNLOADED || !outlineBounds(id, p.x, p.y, p.z, box)) {
                return;
            }
            double minEx = Math.min(p.px, p.ppx);
            double maxEx = Math.max(p.px, p.ppx);
            double minEy = Math.min(p.py, p.ppy) + (p.lowPose ? EYE_HEIGHTS_LOW[2] : EYE_HEIGHTS[1]) * data.eyeScale();
            double maxEy = Math.max(p.py, p.ppy) + EYE_HEIGHTS[0] * data.eyeScale();
            double minEz = Math.min(p.pz, p.ppz);
            double maxEz = Math.max(p.pz, p.ppz);
            // An eye inside the block can see any of its faces.
            if (maxEx >= box[0] && minEx <= box[3] && maxEy >= box[1] && minEy <= box[4] && maxEz >= box[2] && minEz <= box[5]) {
                return;
            }
            if (faceHidden(p.face, box, minEx, minEy, minEz, maxEx, maxEy, maxEz, 0.03)) {
                flag(1.0, json.begin().put("face", p.face).put("eyeY", maxEy, 3).put("blockY", p.y).end());
            }
        }
    }

    /**
     * Place/Exact: the reported cursor is exactly the centre of the clicked face.
     *
     * <p>Vanilla sends where the view ray hits the face, as floats relative to the block. Modules
     * that place without a crosshair (crystal auras, Surround, AutoTrap, scaffolds) build their
     * click from the block itself: the face centre ({@code pos + 0.5 + normal * 0.5}), often with a
     * rotation computed toward it. A hand-aimed ray lands within 1e-4 blocks of a given point of a
     * unit face with a probability of about {@code (2e-4)^2 = 4e-8} per placement. The only ray that
     * reaches a face centre exactly without being computed is an axis-aligned one through it (looking
     * straight down from exactly above the centre after a teleport, for example); such placements are
     * explained and skipped. Each unexplained exact click adds 1; three alert.</p>
     */
    public static final class PlaceExact extends Base {
        private static final double EPS = 1.0E-4;

        public PlaceExact(PlayerData data, CheckConfig config) {
            super(data, "Place", "Exact", config, 2.5);
        }

        @Override
        public void onPlaceResolved(Actions.Place p, FlyingContext c) {
            if (data.isExempt() || p.face < 0 || c.teleport) {
                return;
            }
            // In-plane cursor coordinates of the clicked face.
            double u;
            double v;
            switch (p.face) {
                case 0, 1 -> {
                    u = p.cursorX;
                    v = p.cursorZ;
                }
                case 2, 3 -> {
                    u = p.cursorX;
                    v = p.cursorY;
                }
                default -> {
                    u = p.cursorY;
                    v = p.cursorZ;
                }
            }
            if (Math.abs(u - 0.5) > EPS || Math.abs(v - 0.5) > EPS) {
                return;
            }
            if (axisAligned(p, c.yaw, c.pitch) || axisAligned(p, p.preYaw, p.prePitch)) {
                return;
            }
            flag(1.0, json.begin().put("face", p.face).put("cursorX", p.cursorX, 5).put("cursorY", p.cursorY, 5)
                    .put("cursorZ", p.cursorZ, 5).end());
        }

        /**
         * True if a ray along this rotation from a possible eye position is parallel to the face
         * along both in-plane axes and starts on the centre's lines (the only uncomputed exact hit).
         */
        private boolean axisAligned(Actions.Place p, double yaw, double pitch) {
            dev.augur.util.MathUtil.lookVector(yaw, pitch, look);
            double cx = p.x + 0.5;
            double cy = p.y + 0.5;
            double cz = p.z + 0.5;
            double[][] feet = {{p.px, p.py, p.pz}, {p.ppx, p.ppy, p.ppz}};
            for (double[] f : feet) {
                for (double h : eyes(p.lowPose, data.eyeScale())) {
                    double ex = f[0];
                    double ey = f[1] + h;
                    double ez = f[2];
                    boolean ok = switch (p.face) {
                        case 0, 1 -> Math.abs(look.x) < 1.0E-6 && Math.abs(look.z) < 1.0E-6
                                && Math.abs(ex - cx) < EPS && Math.abs(ez - cz) < EPS;
                        case 2, 3 -> Math.abs(look.x) < 1.0E-6 && Math.abs(look.y) < 1.0E-6
                                && Math.abs(ex - cx) < EPS && Math.abs(ey - cy) < EPS;
                        default -> Math.abs(look.y) < 1.0E-6 && Math.abs(look.z) < 1.0E-6
                                && Math.abs(ey - cy) < EPS && Math.abs(ez - cz) < EPS;
                    };
                    if (ok) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    public static final class PlaceReach extends Base {
        public PlaceReach(PlayerData data, CheckConfig config) {
            super(data, "Place", "Reach", config, 3.0);
        }

        @Override
        public void onPlace(Actions.Place p) {
            if (data.isExempt() || p.face < 0) {
                return;
            }
            double hx = p.x + p.cursorX;
            double hy = p.y + p.cursorY;
            double hz = p.z + p.cursorZ;
            double best = Double.MAX_VALUE;
            for (double eye : eyes(p.lowPose, data.eyeScale())) {
                best = Math.min(best, dist(p.px, p.py + eye, p.pz, hx, hy, hz));
                best = Math.min(best, dist(p.ppx, p.ppy + eye, p.ppz, hx, hy, hz));
            }
            if (best > range + 0.03) {
                flag(Math.min(2.0, 1.0 + (best - range)), json.begin().put("distance", best, 3).put("range", range, 2).end());
            }
        }

        private static double dist(double ax, double ay, double az, double bx, double by, double bz) {
            double dx = ax - bx;
            double dy = ay - by;
            double dz = az - bz;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
    }

    /**
     * The tick's view ray must hit the clicked block (on a full block: at the reported cursor).
     * Scaffolds that place with fake or stale rotations, and ghost-hand placement through blocks,
     * fail this.
     */
    public static final class PlaceRay extends Base {
        private final double[] box = new double[6];
        private int obstructX;
        private int obstructY;
        private int obstructZ;

        public PlaceRay(PlayerData data, CheckConfig config) {
            super(data, "Place", "Rotation", config, 3.0);
        }

        @Override
        public void onPlace(Actions.Place p) {
            // If the placement tick turns out idle (no movement packet), it used this rotation;
            // judge that now, against the world before the server applies this very placement.
            p.rayCheckedAtArrival = false;
            p.rayVerdictAtArrival = null;
            if (!tableReady() || data.isExempt() || p.face < 0 || p.clickedId == ClientWorld.UNLOADED
                    || !outlineBounds(p.clickedId, p.x, p.y, p.z, box)) {
                return;
            }
            p.rayVerdictAtArrival = evaluate(p, p.preYaw, p.prePitch);
            p.rayCheckedAtArrival = true;
        }

        @Override
        public void onPlaceResolved(Actions.Place p, FlyingContext c) {
            if (!tableReady() || data.isExempt() || p.face < 0 || p.clickedId == ClientWorld.UNLOADED) {
                return;
            }
            if (!outlineBounds(p.clickedId, p.x, p.y, p.z, box)) {
                return;
            }
            String v = evaluate(p, (float) c.yaw, (float) c.pitch);
            if (v != null && c.idleGap) {
                // The placement tick may have been idle (no packet): it kept the previous rotation.
                // That case was judged when the packet arrived, before the server applied the
                // placement; the world now may already hold the placed block in front of the ray.
                String pre = p.rayCheckedAtArrival ? p.rayVerdictAtArrival : evaluate(p, p.preYaw, p.prePitch);
                if (pre == null) {
                    return;
                }
            }
            if (v != null) {
                flag(1.0, v);
            }
        }

        /** Null if the rotation explains the placement, else violation details. */
        private String evaluate(Actions.Place p, float yaw, float pitch) {
            RayCaster.viewVector(yaw, pitch, look);
            double bestMiss = Double.MAX_VALUE;
            double bestCursorErr = Double.MAX_VALUE;
            boolean hitBlock = false;
            boolean obstructed = false;
            boolean full = (BlockTable.get().flags(p.clickedId) & BlockTable.FULL_OUTLINE) != 0;
            double cx = p.x + p.cursorX;
            double cy = p.y + p.cursorY;
            double cz = p.z + p.cursorZ;
            BlockTable table = BlockTable.get();
            for (double eye : eyes(p.lowPose, data.eyeScale())) {
                for (int s = 0; s <= 4; s++) {
                    double f = s / 4.0;
                    double ex = p.ppx + (p.px - p.ppx) * f;
                    double ey = p.ppy + (p.py - p.ppy) * f + eye;
                    double ez = p.ppz + (p.pz - p.ppz) * f;
                    bestMiss = Math.min(bestMiss, missDistance(ex, ey, ez));
                    double tc = ray.intersect(ex, ey, ez, look.x, look.y, look.z, box[0], box[1], box[2], box[3], box[4], box[5]);
                    if (tc < 0.0 || tc > range + 0.5) {
                        continue;
                    }
                    double t = ray.clip(data.world, table, false, ex, ey, ez, look.x, look.y, look.z, range + 0.5);
                    boolean clicked = t >= 0.0 && ray.hitX == p.x && ray.hitY == p.y && ray.hitZ == p.z;
                    if (!clicked && t >= 0.0 && t < tc - 1.0E-3) {
                        // Another block is in front in the newest view; try the oldest view too.
                        double t2 = ray.clip(data.world, table, true, ex, ey, ez, look.x, look.y, look.z, range + 0.5);
                        clicked = t2 >= 0.0 && ray.hitX == p.x && ray.hitY == p.y && ray.hitZ == p.z;
                        if (clicked) {
                            t = t2;
                        } else if (t2 >= 0.0 && t2 < tc - 1.0E-3 && !ray.hitUnloaded) {
                            obstructed = true;
                            obstructX = ray.hitX;
                            obstructY = ray.hitY;
                            obstructZ = ray.hitZ;
                            continue;
                        }
                    }
                    hitBlock = true;
                    if (clicked && full) {
                        double hx = ex + look.x * t;
                        double hy = ey + look.y * t;
                        double hz = ez + look.z * t;
                        double err = Math.sqrt((hx - cx) * (hx - cx) + (hy - cy) * (hy - cy) + (hz - cz) * (hz - cz));
                        bestCursorErr = Math.min(bestCursorErr, err);
                    } else {
                        bestCursorErr = 0.0;
                    }
                }
            }
            if (!hitBlock) {
                if (obstructed) {
                    return json.begin().put("reason", "through-block")
                            .put("clicked", p.x + "," + p.y + "," + p.z).put("face", p.face)
                            .put("hit", obstructX + "," + obstructY + "," + obstructZ)
                            .put("hitNew", data.world.id(obstructX, obstructY, obstructZ))
                            .put("hitLate", data.world.idLate(obstructX, obstructY, obstructZ))
                            .put("hitServer", data.world.serverId(obstructX, obstructY, obstructZ))
                            .put("eye", String.format(java.util.Locale.ROOT, "%.3f,%.3f,%.3f", p.px, p.py, p.pz))
                            .put("yaw", yaw, 2).put("pitch", pitch, 2).end();
                } else if (bestMiss > 0.05) {
                    // Not looking at the clicked block from any possible eye position.
                    return json.begin().put("reason", "not-looking").put("miss", bestMiss, 3)
                            .put("pitch", pitch, 2).end();
                }
                return null;
            }
            // The cursor lies on the segment of hit points; sampling 5 eye positions bounds the
            // error by the hit-point spacing, so tolerate a fraction of the eye movement on top.
            double move = Math.sqrt((p.px - p.ppx) * (p.px - p.ppx) + (p.py - p.ppy) * (p.py - p.ppy)
                    + (p.pz - p.ppz) * (p.pz - p.ppz));
            if (full && bestCursorErr > tolerance + move * 0.25 + 1.0E-4) {
                return json.begin().put("reason", "cursor").put("error", bestCursorErr, 5).end();
            }
            return null;
        }

        /** Distance from the view ray (from an eye) to the clicked block's outline bounds. */
        private double missDistance(double ex, double ey, double ez) {
            // closest point on the box to the ray, approximated by sampling along the ray
            double best = Double.MAX_VALUE;
            for (int i = 0; i <= 45; i++) {
                double t = i * 0.1;
                double px = ex + look.x * t;
                double py = ey + look.y * t;
                double pz = ez + look.z * t;
                double dx = Math.max(Math.max(box[0] - px, 0.0), px - box[3]);
                double dy = Math.max(Math.max(box[1] - py, 0.0), py - box[4]);
                double dz = Math.max(Math.max(box[2] - pz, 0.0), pz - box[5]);
                best = Math.min(best, Math.sqrt(dx * dx + dy * dy + dz * dz));
            }
            return best;
        }
    }

    /** Placing against a cell with no outline (air or fluid): impossible to target in vanilla. */
    public static final class PlaceAir extends Base {
        public PlaceAir(PlayerData data, CheckConfig config) {
            super(data, "Place", "Air", config, 3.0);
        }

        @Override
        public void onPlace(Actions.Place p) {
            if (!tableReady() || data.isExempt() || p.face < 0) {
                return;
            }
            int early = data.world.id(p.x, p.y, p.z);
            int late = data.world.idLate(p.x, p.y, p.z);
            if (early == ClientWorld.UNLOADED || late == ClientWorld.UNLOADED) {
                return;
            }
            BlockTable t = BlockTable.get();
            if (t.outline(early).length == 0 && t.outline(late).length == 0) {
                flag(1.0, json.begin().put("x", p.x).put("y", p.y).put("z", p.z).end());
            }
        }
    }

    /** Digging a face that faces away from every possible eye position, or out of range. */
    public static final class DigGeometry extends Base {
        private final double[] box = new double[6];

        public DigGeometry(PlayerData data, CheckConfig config) {
            super(data, "Dig", "Geometry", config, 3.0);
        }

        @Override
        public void onDig(Actions.Dig d) {
            if (!tableReady() || data.isExempt() || d.action != Actions.DIG_START || d.face < 0) {
                return;
            }
            if (d.blockId == ClientWorld.UNLOADED || !outlineBounds(d.blockId, d.x, d.y, d.z, box)) {
                return;
            }
            double minEx = Math.min(d.px, d.ppx);
            double maxEx = Math.max(d.px, d.ppx);
            double minEy = Math.min(d.py, d.ppy) + (d.lowPose ? EYE_HEIGHTS_LOW[2] : EYE_HEIGHTS[1]) * data.eyeScale();
            double maxEy = Math.max(d.py, d.ppy) + EYE_HEIGHTS[0] * data.eyeScale();
            double minEz = Math.min(d.pz, d.ppz);
            double maxEz = Math.max(d.pz, d.ppz);
            if (maxEx >= box[0] && minEx <= box[3] && maxEy >= box[1] && minEy <= box[4] && maxEz >= box[2] && minEz <= box[5]) {
                return;
            }
            if (faceHidden(d.face, box, minEx, minEy, minEz, maxEx, maxEy, maxEz, 0.03)) {
                flag(1.0, json.begin().put("reason", "face").put("face", d.face).end());
                return;
            }
            // Closest point of the block to the nearest eye.
            double best = Double.MAX_VALUE;
            for (double eye : eyes(d.lowPose, data.eyeScale())) {
                best = Math.min(best, boxDistance(d.px, d.py + eye, d.pz));
                best = Math.min(best, boxDistance(d.ppx, d.ppy + eye, d.ppz));
            }
            if (best > range + 0.03) {
                flag(1.0, json.begin().put("reason", "reach").put("distance", best, 3).end());
            }
        }

        private double boxDistance(double x, double y, double z) {
            double dx = Math.max(Math.max(box[0] - x, 0.0), x - box[3]);
            double dy = Math.max(Math.max(box[1] - y, 0.0), y - box[4]);
            double dz = Math.max(Math.max(box[2] - z, 0.0), z - box[5]);
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
    }
}
