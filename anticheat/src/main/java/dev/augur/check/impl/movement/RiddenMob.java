package dev.augur.check.impl.movement;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import dev.augur.world.EntitySizes;
import java.util.Set;

/**
 * Ridden mobs: horses, donkeys, mules, skeleton and zombie horses, camels, pigs and striders.
 *
 * <p>The rider's client moves its mount itself ({@code LivingEntity.travelControlled}, then the
 * ordinary {@code travel}) and reports the result in a VEHICLE_MOVE every tick, right after the
 * tick's rotation packet. The vanilla server only refuses moves of more than 10 blocks or 0.25
 * blocks of disagreement with its own collision, and kicks a floating vehicle after 4 s only when
 * flight is disallowed, so mount speed and mount fly modules (EntitySpeed, HorseFly) pass
 * it. Augur's prediction engine simulates players, not mounts; these checks hold the
 * mount to the parts of {@code travel} that bound it whatever the rider pressed:</p>
 *
 * <ul>
 *   <li><b>Speed</b>: the horizontal move of a tick is at most the previous move times the
 *       friction applied after it ({@code slipperiness * 0.91} on the ground, {@code 0.91} in the
 *       air) and the 0.98 the client applies to a mob it controls before {@code travel}
 *       ({@code LivingEntity.tickMovement}: {@code canMoveVoluntarily()} is false on the client),
 *       plus the largest input acceleration ({@code speed * 0.216 / slipperiness^3} on the
 *       ground, {@code speed * 0.1} in the air), where {@code speed} is {@code getSaddledSpeed}
 *       from the mount's own attributes. A horse's jump adds 0.4 times its strength. Ridden mobs
 *       are never pushed ({@code Entity.pushAwayFrom} skips entities with passengers). Also: two
 *       VEHICLE_MOVEs without a tick's rotation packet between them.</li>
 *   <li><b>Fly</b>: in the air the vertical move follows gravity and both drags exactly,
 *       {@code (dy - 0.08) * 0.98 * 0.98}; leaving the ground it is at most the jump the mount's
 *       jump strength and the rider's START_RIDING_JUMP power allow (only after that packet,
 *       horses and camels only), and resting on a block it is at most the mount's step height.</li>
 * </ul>
 *
 * <p>Vanilla's {@code onGround} means "this tick's downward move was stopped". Y is resolved before
 * X and Z, so a mount walking off an edge keeps {@code dy = 0} against the block under where it
 * started, and a mount landing next to a fence post collides with the post under its start
 * position and slides off it in the same tick: supports count at the start and the end
 * footprint. A jump that ends on a block top and a step-up look the same in positions but differ
 * in {@code onGround}; such ticks are judged by whichever reading allows more. The slipperiness
 * comes from the supporting block (vanilla's {@code getVelocityAffectingPos}), which may be any
 * block under the start or end footprint: the bound takes the most lenient one.</p>
 *
 * <p>Ticks touching fluids, climbable blocks, cobwebs, powder snow, scaffolding, bubble columns,
 * honey, berry bushes or moving blocks are left out, as are ticks after a velocity the server sent
 * to the mount, slime and bed bounces, and mounts with changed gravity (slow falling, levitation,
 * no gravity). Boats are BoatFly's.</p>
 */
public final class RiddenMob {
    static final Set<String> TYPES = Set.of("horse", "donkey", "mule", "skeleton_horse", "zombie_horse", "camel",
            "pig", "strider");

    /** Ground state after a move, as vanilla's onGround would have it. */
    static final int AIR = 0;
    static final int GROUND = 1;
    static final int EITHER = 2;

    private RiddenMob() {
    }

    /** Environment of a mob's move: the box at the end position, supports under both footprints. */
    static final class Env {
        boolean known;
        boolean special;
        boolean supported;
        /** A collision top at the end height anywhere in the box swept from start to end (step-ups). */
        boolean swept;
        boolean bounce;
        float slipMin;
        float slipMax;

        private static final int SPECIAL = BlockTable.FLUID | BlockTable.CLIMBABLE | BlockTable.STUCK
                | BlockTable.POWDER_SNOW | BlockTable.SCAFFOLDING | BlockTable.BUBBLE_COLUMN | BlockTable.HONEY
                | BlockTable.BERRY | BlockTable.DYNAMIC | BlockTable.SPECIAL_MOVEMENT;

        void classify(PlayerData data, double sx, double sz, double x, double y, double z, double hw, double h) {
            known = false;
            special = false;
            supported = false;
            swept = false;
            bounce = false;
            slipMin = 0.6F;
            slipMax = 0.6F;
            BlockTable t = BlockTable.get();
            if (t.size() <= 1) {
                return;
            }
            ClientWorld w = data.world;
            int y0 = (int) Math.floor(y - 0.5);
            int y1 = (int) Math.floor(y + h + 0.1);
            for (int bx = (int) Math.floor(x - hw - 0.1); bx <= (int) Math.floor(x + hw + 0.1); bx++) {
                for (int bz = (int) Math.floor(z - hw - 0.1); bz <= (int) Math.floor(z + hw + 0.1); bz++) {
                    for (int by = y0; by <= y1; by++) {
                        int id = w.id(bx, by, bz);
                        if (id == ClientWorld.UNLOADED) {
                            return;
                        }
                        if ((t.flags(id) & SPECIAL) != 0) {
                            special = true;
                        }
                    }
                }
            }
            slipMin = Float.MAX_VALUE;
            slipMax = 0.0F;
            if (!supports(t, w, x, y, z, hw) || !supports(t, w, sx, y, sz, hw)) {
                return;
            }
            swept = supported || sweptTop(t, w, Math.min(sx, x) - hw, Math.max(sx, x) + hw, Math.min(sz, z) - hw,
                    Math.max(sz, z) + hw, y);
            known = true;
        }

        /**
         * 1.21's step-up ({@code Entity.adjustMovementForCollisions}: {@code collectStepHeights})
         * lifts the box to a collision top found anywhere in the box swept along the move, and does
         * not drop it again: past a fence post the mount can end level with the post's top over air.
         */
        private static boolean sweptTop(BlockTable t, ClientWorld w, double minX, double maxX, double minZ, double maxZ,
                                        double y) {
            int top = (int) Math.floor(y);
            for (int bx = (int) Math.floor(minX); bx <= (int) Math.floor(maxX); bx++) {
                for (int bz = (int) Math.floor(minZ); bz <= (int) Math.floor(maxZ); bz++) {
                    for (int by = top - 1; by <= top; by++) {
                        int id = w.id(bx, by, bz);
                        if (id == ClientWorld.UNLOADED) {
                            continue;
                        }
                        double[] boxes = t.collision(id);
                        double ox = t.offsetMovesCollision(id) ? bx + t.offsetX(id, bx, bz) : bx;
                        double oy = t.offsetMovesCollision(id) ? by + t.offsetY(id, bx, bz) : by;
                        double oz = t.offsetMovesCollision(id) ? bz + t.offsetZ(id, bx, bz) : bz;
                        for (int i = 0; i < boxes.length; i += 6) {
                            if (Math.abs(oy + boxes[i + 4] - y) < 1.0E-5 && ox + boxes[i] < maxX
                                    && ox + boxes[i + 3] > minX && oz + boxes[i + 2] < maxZ && oz + boxes[i + 5] > minZ) {
                                return true;
                            }
                        }
                    }
                }
            }
            return false;
        }

        /** Supports, bounce blocks and candidate slipperiness under one footprint at height y. */
        private boolean supports(BlockTable t, ClientWorld w, double x, double y, double z, double hw) {
            double minX = x - hw;
            double maxX = x + hw;
            double minZ = z - hw;
            double maxZ = z + hw;
            int top = (int) Math.floor(y);
            int velY = (int) Math.floor(y - 0.500001);
            for (int bx = (int) Math.floor(minX); bx <= (int) Math.floor(maxX); bx++) {
                for (int bz = (int) Math.floor(minZ); bz <= (int) Math.floor(maxZ); bz++) {
                    for (int by = top - 1; by <= top; by++) {
                        int id = w.id(bx, by, bz);
                        if (id == ClientWorld.UNLOADED) {
                            return false;
                        }
                        int f = t.flags(id);
                        if ((f & (BlockTable.SLIME | BlockTable.BED)) != 0) {
                            bounce = true;
                        }
                        if ((f & SPECIAL) != 0) {
                            special = true;
                        }
                        double[] boxes = t.collision(id);
                        double ox = t.offsetMovesCollision(id) ? bx + t.offsetX(id, bx, bz) : bx;
                        double oy = t.offsetMovesCollision(id) ? by + t.offsetY(id, bx, bz) : by;
                        double oz = t.offsetMovesCollision(id) ? bz + t.offsetZ(id, bx, bz) : bz;
                        for (int i = 0; i < boxes.length; i += 6) {
                            if (Math.abs(oy + boxes[i + 4] - y) < 1.0E-5 && ox + boxes[i] < maxX
                                    && ox + boxes[i + 3] > minX && oz + boxes[i + 2] < maxZ && oz + boxes[i + 5] > minZ) {
                                supported = true;
                            }
                        }
                    }
                    int vid = w.id(bx, velY, bz);
                    if (vid == ClientWorld.UNLOADED) {
                        return false;
                    }
                    float s = t.friction(vid);
                    slipMin = Math.min(slipMin, s);
                    slipMax = Math.max(slipMax, s);
                }
            }
            return true;
        }
    }

    /** Shared per-move bookkeeping: the last two moves of the same mount and their environments. */
    abstract static class Base extends Check {
        final Env env = new Env();
        final boolean trace;
        int vehicle = -1;
        int moves;
        double px;
        double py;
        double pz;
        double lastHorizontal;
        double lastDy;
        /** Ground state at the start of the last move (its friction), and its slipperiness. */
        int stateBefore = AIR;
        float slipBeforeMax = 0.6F;
        /** Ground state at the start of this move, and the candidate slipperiness under it. */
        int stateLast = AIR;
        float slipLastMin = 0.6F;
        float slipLastMax = 0.6F;
        boolean lastClean;
        int skip;
        long velocitySeq = -1L;
        int jumpPower = -1;
        int jumpAge;
        double heldSpeed;
        int heldSpeedMoves;
        long judged;
        long skipped;
        /** Largest excess over the bound, legit moves included; telemetry. */
        double maxExcess = Double.NEGATIVE_INFINITY;

        Base(PlayerData data, String type, CheckConfig config, double alertVl, double decay) {
            super(data, "Vehicle", type, config, alertVl, decay);
            this.trace = config.getBoolean("trace", false);
        }

        /** Strength the mount jumps with for the client's jump-bar power ({@code setJumpStrength}). */
        static double strength(int power) {
            return power >= 90 ? 1.0 : 0.4F + 0.4F * Math.max(0, power) / 90.0F;
        }

        /**
         * A riding jump may execute in this move. The client sets the mount's jump strength while
         * ticking the rider, after the mount, so the jump runs in the mount's next tick that starts
         * on the ground (age 2 on); age 1 is allowed too for packet-order slack.
         */
        boolean jumpPossible(String type) {
            return jumpPower >= 0 && jumpAge >= 1 && stateLast != AIR && !"pig".equals(type) && !"strider".equals(type);
        }

        /** Every VEHICLE_MOVE, of any vehicle, before the ridden-mob filter. */
        void beforeMove(String type) {
        }

        @Override
        public final void onVehicleMove(double x, double y, double z, String type) {
            beforeMove(type);
            double[] size = type != null ? EntitySizes.get(type) : null;
            if (!TYPES.contains(type) || size == null || data.isExemptForVehicle() || !data.vehicleStateKnown()
                    || data.vehicleSaddledSpeed() <= 0.0) {
                reset();
                return;
            }
            if (data.vehicleId() != vehicle) {
                reset();
                vehicle = data.vehicleId();
            }
            // An attribute drop (an effect running out) reaches the client after the main thread
            // sees it: keep the higher speed for 40 moves.
            double current = data.vehicleSaddledSpeed();
            if (current >= heldSpeed || ++heldSpeedMoves > 40) {
                heldSpeed = current;
                heldSpeedMoves = 0;
            }
            boolean first = moves == 0;
            env.classify(data, first ? x : px, first ? z : pz, x, y, z, size[0] * 0.5, size[1]);
            boolean clean = env.known && !env.special && !data.vehicleGravityChanged();
            if (velocitySeq >= 0L) {
                if (data.transactions.ackedSeq() >= velocitySeq) {
                    velocitySeq = -1L;
                    skip = Math.max(skip, 2);
                } else {
                    clean = false;
                }
            }
            if (jumpPower >= 0) {
                jumpAge++;
            }
            double dx = x - px;
            double dy = y - py;
            double dz = z - pz;
            double horizontal = Math.sqrt(dx * dx + dz * dz);
            // The first moves after mounting carry the mob's own earlier motion.
            boolean judge = moves >= 4 && clean && lastClean && skip == 0;
            if (trace && telemetryEnabled()) {
                telemetry(json.begin().put("trace", true).put("mount", type).put("x", x, 5).put("y", y, 5).put("z", z, 5)
                        .put("h", horizontal, 5).put("dy", dy, 5).put("sup", env.supported).put("state", stateLast)
                        .put("before", stateBefore).put("slipMin", env.slipMin, 3).put("slipMax", env.slipMax, 3)
                        .put("special", env.special).put("known", env.known).put("bounce", env.bounce)
                        .put("jp", jumpPower).put("ja", jumpAge).put("judge", judge).put("skip", skip).end());
            }
            if (judge) {
                judge(type, horizontal, dy);
                if (++judged % 200 == 0 && telemetryEnabled()) {
                    telemetry(json.begin().put("mount", type).put("judged", judged).put("skipped", skipped)
                            .put("maxExcess", maxExcess, 5).end());
                }
            } else if (moves >= 2) {
                skipped++;
            }
            if (skip > 0) {
                skip--;
            }
            boolean jumped = jumpPossible(type) && dy > 0.0;
            // Vanilla clears the jump strength on every tick the mount starts on the ground.
            if (jumpPower >= 0 && jumpAge >= 2 && stateLast == GROUND) {
                jumpPower = -1;
            }
            int state;
            if (!env.supported) {
                // A step-up that ended level with a top it passed (requested downward: on ground).
                state = env.swept && dy > 1.0E-9 && !jumped && dy <= data.vehicleStepHeight() + 1.0E-4 ? GROUND : AIR;
            } else if (dy <= 1.0E-9) {
                state = startVelocity() < 0.0 ? GROUND : EITHER;
            } else {
                // Rose and rests on a block: a step-up (ground) or a jump landing on it (air).
                state = jumped || dy > data.vehicleStepHeight() + 1.0E-4 ? EITHER : GROUND;
            }
            stateBefore = stateLast;
            slipBeforeMax = slipLastMax;
            stateLast = state;
            slipLastMin = env.slipMin;
            slipLastMax = env.slipMax;
            lastClean = clean && !env.bounce;
            lastHorizontal = horizontal;
            lastDy = dy;
            px = x;
            py = y;
            pz = z;
            moves++;
        }

        /**
         * Vertical velocity this move starts with (before jumps): the last move's, zeroed by a
         * ground collision, minus gravity, times travel's 0.98 drag and the client's 0.98 for a mob
         * it controls, zeroed below 0.003 (LivingEntity.tickMovement). The larger reading when
         * the last move's ground state is ambiguous.
         */
        double startVelocity() {
            double ground = (0.0 - 0.08) * 0.98F * 0.98;
            double air = (lastDy - 0.08) * 0.98F * 0.98;
            if (Math.abs(air) < 0.003) {
                air = 0.0;
            }
            return switch (stateLast) {
                case GROUND -> ground;
                case AIR -> air;
                default -> Math.max(ground, air);
            };
        }

        abstract void judge(String type, double horizontal, double dy);

        @Override
        public void onRidingJump(int power) {
            // A negative power still jumps (setJumpStrength clamps it to 0: strength 0.4).
            jumpPower = Math.max(jumpPower, Math.max(0, power));
            jumpAge = 0;
        }

        @Override
        public void onVehicleVelocity() {
            velocitySeq = data.transactions.sentSeq() + 1L;
        }

        @Override
        public void onVehicleTeleport() {
            reset();
        }

        @Override
        public void onReset() {
            reset();
        }

        void reset() {
            moves = 0;
            skip = 0;
            vehicle = -1;
            jumpPower = -1;
            velocitySeq = -1L;
            lastClean = false;
            stateLast = AIR;
            stateBefore = AIR;
            heldSpeed = 0.0;
            heldSpeedMoves = 0;
        }
    }

    /** Horizontal speed against vanilla's friction and acceleration bound, and extra moves per tick. */
    public static final class Speed extends Base {
        private final double tolerance;
        private int movesSinceFlying;
        private int ridingTicks;

        public Speed(PlayerData data, CheckConfig config) {
            super(data, "Speed", config, 3.0, 0.1);
            this.tolerance = config.getDouble("tolerance", 0.003);
        }

        @Override
        void judge(String type, double horizontal, double dy) {
            if ("camel".equals(type) && jumpPower >= 0) {
                return;  // a camel's dash pushes it forward by 22.2 x its speed: left out
            }
            float speed = (float) heldSpeed;
            // Friction of the last move (from its start state), acceleration of this one.
            float f = stateBefore == GROUND ? slipBeforeMax * 0.91F : 0.91F;
            float ground = speed * (0.21600002F / (slipLastMin * slipLastMin * slipLastMin));
            float air = speed * 0.1F;
            float accel = stateLast == GROUND ? ground : stateLast == AIR ? air : Math.max(ground, air);
            double bound = lastHorizontal * f * 0.98 + accel;
            if (jumpPossible(type)) {
                bound += 0.4 * strength(jumpPower);
            }
            double excess = horizontal - bound;
            maxExcess = Math.max(maxExcess, excess);
            if (excess > tolerance) {
                flag(Math.min(2.0, 0.5 + excess * 10.0), json.begin()
                        .put("mount", type)
                        .put("move", horizontal, 4)
                        .put("bound", bound, 4)
                        .put("excess", excess, 4)
                        .put("state", stateLast)
                        .put("slip", slipLastMin, 3)
                        .put("speedAttr", speed, 4)
                        .end());
            }
        }

        @Override
        public void onFlying(FlyingContext c) {
            movesSinceFlying = 0;
            if (data.vehicleId() >= 0) {
                ridingTicks++;
            } else {
                ridingTicks = 0;
            }
        }

        @Override
        public void onVehicleTeleport() {
            super.onVehicleTeleport();
            movesSinceFlying = 0;
        }

        /**
         * Vanilla sends exactly one VEHICLE_MOVE per tick, after the tick's rotation packet
         * ({@code ClientPlayerEntity.tick} while riding): a second one before the next tick is a
         * vehicle timer or packet fly.
         */
        @Override
        void beforeMove(String type) {
            if (++movesSinceFlying > 1 && ridingTicks >= 3 && !data.isExemptForVehicle()) {
                flag(1.0, json.begin().put("reason", "extra-move").put("mount", type).put("moves", movesSinceFlying).end());
            }
        }
    }

    /** Vertical moves against gravity, the mount's jump and its step height. */
    public static final class Fly extends Base {
        private final double tolerance;

        public Fly(PlayerData data, CheckConfig config) {
            super(data, "Fly", config, 3.0, 0.1);
            this.tolerance = config.getDouble("tolerance", 0.005);
        }

        @Override
        void judge(String type, double horizontal, double dy) {
            if ("camel".equals(type) && jumpPower >= 0) {
                return;  // a camel's dash has its own vertical impulse: left out
            }
            double allowed = startVelocity();
            String reason = stateLast == AIR ? "gravity" : "ground";
            if (jumpPossible(type)) {
                double jump = data.vehicleJumpStrength() * strength(jumpPower) + 0.1 * data.vehicleJumpBoost();
                if (jump > allowed) {
                    allowed = jump;
                    reason = "jump";
                }
            }
            if (env.swept && dy <= data.vehicleStepHeight() + 1.0E-4 && data.vehicleStepHeight() > allowed) {
                // Resting on a block: stepped up, walked off an edge (Y collides first), or landed.
                allowed = data.vehicleStepHeight();
                reason = "support";
            }
            double excess = dy - allowed;
            maxExcess = Math.max(maxExcess, excess);
            if (excess > tolerance) {
                flag(Math.min(2.0, 0.5 + excess * 10.0), json.begin()
                        .put("mount", type)
                        .put("dy", dy, 4)
                        .put("allowed", allowed, 4)
                        .put("excess", excess, 4)
                        .put("bound", reason)
                        .put("jumpPower", jumpPower)
                        .end());
            }
        }
    }
}
