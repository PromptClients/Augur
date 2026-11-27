package dev.augur.check.impl.combat;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.AttackRecord;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.data.TickHistory;
import dev.augur.util.AABB;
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
            for (double eye : EYE_HEIGHTS) {
                for (int s = 0; s <= 2; s++) {
                    double f = s / 2.0;
                    double ex = a.px + (a.x - a.px) * f;
                    double ey = a.py + (a.y - a.py) * f + eye;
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
            if (data.isExempt() || !a.targetKnown || !a.targetIsPlayer || c.teleport) {
                return;
            }
            // Only judge when the attack tick's movement packet really carried a fresh rotation, or
            // the rotation was unchanged (then the previous one is the tick's rotation).
            cast(a, c, false);
            if (hits == 0 && !Backtrack.explains(this, a, c, data)) {
                double angle = dev.augur.util.MathUtil.angleTo(c.yaw, c.pitch, a.x, a.y + 1.62, a.z,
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
            delays[next] = a.tick - visibleTick;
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
