package dev.augur.check.impl.combat;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.AttackRecord;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.data.TickHistory;
import dev.augur.util.AABB;
import dev.augur.util.MathUtil;
import dev.augur.util.Vec3;
import dev.augur.world.BlockTable;
import dev.augur.world.RayCaster;

/**
 * Where the crosshair was when an entity was attacked.
 *
 * <p>Vanilla attacks the entity of the last frame's pick, which used the rotation the client sends in
 * the attack tick's own movement packet and an eye position on the segment between the previous two
 * tick positions. The pick returns an entity only if its hitbox is hit before any block outline.</p>
 * <ul>
 *   <li><b>Hitbox</b>: no possible view ray intersects any hitbox the client could have been
 *       rendering (killaura without aiming, rotation-less auras, hitbox expansion);</li>
 *   <li><b>WallHit</b>: every ray that reaches the target hits a block first (attacking through
 *       walls);</li>
 * </ul>
 */
public final class AttackGeometry {
    private static final double[] EYE_HEIGHTS = {1.62F, 1.27F};

    private AttackGeometry() {
    }

    abstract static class Base extends Check {
        protected final RayCaster ray = new RayCaster();
        protected final Vec3 look = new Vec3();
        protected final AABB box = new AABB();
        protected final double expand;

        Base(PlayerData data, String name, String type, CheckConfig config, double alertVl) {
            super(data, name, type, config, alertVl, 0.05);
            this.expand = config.getDouble("hitbox-expand", 0.1);
        }

        /** -1 if no sample ray hits; otherwise sets bestEye*, returns nearest hit distance. */
        protected double bestEyeX;
        protected double bestEyeY;
        protected double bestEyeZ;
        protected int hits;
        protected int clear;

        protected void cast(AttackRecord a, FlyingContext c, boolean checkWalls) {
            box.set(a.candidateBox.minX - expand, a.candidateBox.minY - expand, a.candidateBox.minZ - expand,
                    a.candidateBox.maxX + expand, a.candidateBox.maxY + expand, a.candidateBox.maxZ + expand);
            castAt(a, c, checkWalls);
        }

        /**
         * Casts the attack's possible view rays against {@link #box}: the rotation of the packet that
         * closes the attack's tick and, if the client may have idled before it (then the attack tick
         * sent no packet of its own and kept the previous rotation), the previous packet's rotation.
         */
        protected void castAt(AttackRecord a, FlyingContext c, boolean checkWalls) {
            hits = 0;
            clear = 0;
            castWith(a, (float) c.yaw, (float) c.pitch, checkWalls);
            if (c.idleGap) {
                castWith(a, (float) a.preYaw, (float) a.prePitch, checkWalls);
            }
        }

        private void castWith(AttackRecord a, float yaw, float pitch, boolean checkWalls) {
            RayCaster.viewVector(yaw, pitch, look);
            BlockTable table = BlockTable.get();
            double sc = data.eyeScale();
            for (double eye : EYE_HEIGHTS) {
                for (int s = 0; s <= 2; s++) {
                    double f = s / 2.0;
                    double ex = a.px + (a.x - a.px) * f;
                    double ey = a.py + (a.y - a.py) * f + eye * sc;
                    double ez = a.pz + (a.z - a.pz) * f;
                    double t = ray.intersect(ex, ey, ez, look.x, look.y, look.z,
                            box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
                    if (t < 0.0 || t > 6.0) {
                        continue;
                    }
                    hits++;
                    if (!checkWalls || table.size() <= 1) {
                        clear++;
                        continue;
                    }
                    double b = ray.clip(data.world, table, false, ex, ey, ez, look.x, look.y, look.z, t);
                    if (b < 0.0 || b >= t - 1.0E-3 || ray.hitUnloaded) {
                        clear++;
                        continue;
                    }
                    double b2 = ray.clip(data.world, table, true, ex, ey, ez, look.x, look.y, look.z, t);
                    if (b2 < 0.0 || b2 >= t - 1.0E-3) {
                        clear++;
                    }
                }
            }
        }
    }

    public static final class Hitbox extends Base {
        public Hitbox(PlayerData data, CheckConfig config) {
            super(data, "Hitbox", "Aim", config, 3.0);
        }

        @Override
        public void onAttackResolved(AttackRecord a, FlyingContext c) {
            // Players, and end crystals (since 0.8.0): a crystal never moves after it spawns, so its
            // hitbox is exact; crystal auras that do not rotate (or rotate after the attack) miss it.
            if (data.isExempt() || !a.targetKnown || c.teleport
                    || !(a.targetIsPlayer || "end_crystal".equals(a.targetType))) {
                return;
            }
            // Only judge when the attack tick's movement packet really carried a fresh rotation, or
            // the rotation was unchanged (then the previous one is the tick's rotation).
            cast(a, c, false);
            if (hits == 0 && !Backtrack.explains(this, a, c, data)) {
                double angle = dev.augur.util.MathUtil.angleTo(c.yaw, c.pitch, a.x, a.y + 1.62 * data.eyeScale(), a.z,
                        a.candidateBox.centerX(), a.candidateBox.centerY(), a.candidateBox.centerZ());
                flag(angle > 30.0 ? 1.0 : 0.5, json.begin().put("angle", angle, 2).put("expand", expand, 2).end());
            }
        }
    }

    /**
     * Backtrack / fake lag on entity updates: the attack misses every hitbox the client could have
     * been rendering given what it acknowledged, but hits where the target was a few snapshots
     * <em>earlier</em>. The client was showing entities older than its transaction answers admit,
     * i.e. it held back entity packets while still answering pings.
     */
    public static final class Backtrack extends Base {
        /**
         * Attacks arriving within this span count once: a client catching up after a stall sends
         * several ticks' attacks together, all aimed at the same frozen view.
         */
        private static final long BURST_NANOS = 100_000_000L;
        private long lastFlagNanos = Long.MIN_VALUE / 2;

        public Backtrack(PlayerData data, CheckConfig config) {
            super(data, "Backtrack", "Stale", config, 3.0);
        }

        /** True if an older snapshot explains the attack (shared with Hitbox to avoid double naming). */
        static boolean explains(Base base, AttackRecord a, FlyingContext c, PlayerData data) {
            return olderHit(base, a, c, data) > 0;
        }

        /** Number of snapshots back that explain the attack, or 0. */
        static int olderHit(Base base, AttackRecord a, FlyingContext c, PlayerData data) {
            dev.augur.data.TrackedEntity t = data.entities.get(a.targetId);
            if (t == null) {
                return 0;
            }
            for (int back = 1; back <= 20; back++) {
                if (!t.olderBox(a.ackedSeq, back, base.box)) {
                    return 0;
                }
                base.box.expand(base.expand);
                base.castAt(a, c, false);
                if (base.hits > 0) {
                    return back;
                }
            }
            return 0;
        }

        @Override
        public void onAttackResolved(AttackRecord a, FlyingContext c) {
            if (data.isExempt() || !a.targetKnown || !a.targetIsPlayer || c.teleport) {
                return;
            }
            cast(a, c, false);
            if (hits > 0) {
                return;
            }
            int back = olderHit(this, a, c, data);
            if (back > 0 && a.nanos - lastFlagNanos >= BURST_NANOS) {
                lastFlagNanos = a.nanos;
                flag(back >= 4 ? 1.0 : 0.5, json.begin().put("snapshotsBack", back).end());
            }
        }
    }

    public static final class WallHit extends Base {
        public WallHit(PlayerData data, CheckConfig config) {
            super(data, "WallHit", "Blocks", config, 3.0);
        }

        @Override
        public void onAttackResolved(AttackRecord a, FlyingContext c) {
            if (data.isExempt() || !a.targetKnown || c.teleport || BlockTable.get().size() <= 1) {
                return;
            }
            cast(a, c, true);
            if (hits > 0 && clear == 0) {
                flag(1.0, json.begin().put("rays", hits).end());
            }
        }
    }

    /**
     * AutoCrystal/Exact: the rotation of a crystal attack points exactly at one of the crystal's
     * centre-line points (its base, centre or top), as a crystal aura computes it.
     *
     * <p>An end crystal never moves after it spawns and the client gets its position as doubles, so
     * the server knows the point a crystal aura aims at to float precision. Auras compute the
     * rotation from the eye straight to a fixed point of the target (Meteor: the yaw to the crystal's
     * position and the pitch to its feet), so the view ray passes through that point within the
     * float rounding of the sent rotation. A hand puts the crosshair somewhere on a 2 x 2 x 2 block
     * box: within 0.02 degrees of one given point with a probability of roughly
     * {@code pi * 0.02^2 / 1400 ~ 1e-6} per point at 3 blocks. The test tries 3 points, 3 eye
     * positions (the aura may compute before or after the tick's move), 2 eye heights and both
     * rotations around the attack (the tick's packet, or the one before when the attack follows the
     * movement packet): about 4e-5 per attack. Three exact attacks among a player's last 20 crystal
     * attacks are then ~7e-11 for a human. Auras that round their rotation to the mouse grid
     * ("GCD fix") miss by up to half a grid step and are left to the other checks.</p>
     */
    public static final class AutoCrystalExact extends Check {
        private static final int WINDOW = 20;
        private static final double[] EYES = {1.62F, 1.27F};
        private final boolean[] exact = new boolean[WINDOW];
        private int next;
        private int count;
        private final double maxDegrees;
        private final int needed;
        private final Vec3 look = new Vec3();

        public AutoCrystalExact(PlayerData data, CheckConfig config) {
            super(data, "AutoCrystal", "Exact", config, 1.0, 0.005);
            this.maxDegrees = config.getDouble("exact-degrees", 0.02);
            this.needed = Math.max(2, config.getInt("exact-needed", 3));
        }

        @Override
        public void onAttackResolved(AttackRecord a, FlyingContext c) {
            if (data.isExempt() || !a.targetKnown || c.teleport || !"end_crystal".equals(a.targetType)) {
                return;
            }
            double cx = a.candidateBox.centerX();
            double cz = a.candidateBox.centerZ();
            double base = a.candidateBox.minY;
            double best = Double.MAX_VALUE;
            int bestPoint = -1;
            double[][] eyes = {{a.px, a.py, a.pz}, {a.x, a.y, a.z}, {c.x, c.y, c.z}};
            double[][] rots = {{c.yaw, c.pitch}, {a.preYaw, a.prePitch}};
            for (double[] r : rots) {
                if (Math.abs(r[1]) >= 89.9) {
                    continue; // straight up or down: an axis-aligned ray, not a computed one
                }
                MathUtil.lookVector(r[0], r[1], look);
                for (double[] e : eyes) {
                    for (double h : EYES) {
                        for (int point = 0; point < 3; point++) {
                            double ang = angle(look, cx - e[0], base + point - (e[1] + h * data.eyeScale()), cz - e[2]);
                            if (ang < best) {
                                best = ang;
                                bestPoint = point;
                            }
                        }
                    }
                }
            }
            // The sent float rotation rounds the aura's double angle by one ulp of the yaw.
            double limit = Math.max(maxDegrees, 4.0 * Math.ulp((float) Math.abs(c.yaw)));
            boolean hit = best <= limit;
            exact[next] = hit;
            next = (next + 1) % WINDOW;
            if (count < WINDOW) {
                count++;
            }
            int n = 0;
            for (int i = 0; i < count; i++) {
                if (exact[i]) {
                    n++;
                }
            }
            if (telemetryEnabled()) {
                telemetry(json.begin().put("degrees", best, 5).put("point", bestPoint).put("exact", n).put("of", count).end());
            }
            if (hit && n >= needed) {
                flag(1.0, json.begin().put("degrees", best, 5).put("point", bestPoint == 0 ? "base" : bestPoint == 1 ? "centre" : "top")
                        .put("exact", n).put("of", count).end());
                java.util.Arrays.fill(exact, false);
                count = 0;
            }
        }

        /** Angle (degrees) between a unit vector and a direction, robust for tiny angles. */
        private static double angle(Vec3 l, double dx, double dy, double dz) {
            double cxp = l.y * dz - l.z * dy;
            double cyp = l.z * dx - l.x * dz;
            double czp = l.x * dy - l.y * dx;
            double cross = Math.sqrt(cxp * cxp + cyp * cyp + czp * czp);
            double dot = l.x * dx + l.y * dy + l.z * dz;
            return Math.toDegrees(Math.atan2(cross, dot));
        }
    }

    /**
     * AutoCrystal: end crystals broken on (almost) the first tick they could be visible, with no
     * miss-clicks around them. Spam-clicking humans also break crystals fast, but swing at air
     * constantly; crystal auras send exactly one attack per crystal.
     */
    public static final class AutoCrystal extends Check {
        private static final int WINDOW = 12;
        private final long[] delays = new long[WINDOW];
        private int count;
        private int next;
        private int missSwings;
        private int attacks;
        private long lastAttackTick = Long.MIN_VALUE / 2;
        private long lastPlaceTick = Long.MIN_VALUE / 2;

        public AutoCrystal(PlayerData data, CheckConfig config) {
            super(data, "AutoCrystal", "Timing", config, 2.0, 0.02);
        }

        @Override
        public void onAttack(AttackRecord a) {
            attacks++;
            lastAttackTick = a.tick;
            if (!"end_crystal".equals(a.targetType)) {
                return;
            }
            long visibleTick = visibleSince(a.targetSpawnSeq);
            if (visibleTick == Long.MIN_VALUE) {
                return;
            }
            // Client ticks are counted by movement packets; a client standing still sends none, so a
            // slow break could look instant. Pings are answered every server tick regardless.
            long pings = a.ackedSeq - a.targetSpawnSeq;
            delays[next] = pings <= 3 ? a.tick - visibleTick : Long.MAX_VALUE / 4;
            next = (next + 1) % WINDOW;
            if (count < WINDOW) {
                count++;
            }
            if (count < WINDOW) {
                return;
            }
            int fast = 0;
            for (int i = 0; i < count; i++) {
                if (delays[i] <= 1) {
                    fast++;
                }
            }
            double missRate = missSwings / (double) Math.max(1, missSwings + attacks);
            if (telemetryEnabled()) {
                telemetry(json.begin().put("fast", fast).put("missRate", missRate, 3).end());
            }
            if (fast >= WINDOW - 2 && missRate < 0.15) {
                flag(1.0, json.begin().put("fast", fast).put("of", count).put("missRate", missRate, 3).end());
                count = 0;
                missSwings = 0;
                attacks = 0;
            }
        }

        @Override
        public void onPlace(dev.augur.data.Actions.Place p) {
            lastPlaceTick = p.tick;
        }

        @Override
        public void onSwing(long tick, long nanos) {
            // Placing a crystal swings too; only swings with no attack or placement are misses.
            if (tick != lastAttackTick && tick != lastPlaceTick) {
                missSwings++;
            }
        }

        /** Client tick at which the client could first have processed a packet tagged {@code seq}. */
        private long visibleSince(long seq) {
            TickHistory h = data.history;
            long found = Long.MIN_VALUE;
            for (int age = 0; age < h.size(); age++) {
                if (h.ackedSeq(age) >= seq) {
                    found = h.tick(age);
                } else {
                    break;
                }
            }
            return found;
        }
    }
}
