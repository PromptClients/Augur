package dev.augur.sim;

import dev.augur.util.Mth;
import dev.augur.world.BlockTable;

/**
 * One client tick of vanilla 1.21.1 player movement on land / in air, reproduced from
 * {@code LocalPlayer.aiStep}, {@code LivingEntity.aiStep/travel}, {@code Entity.move/collide},
 * {@code Player.maybeBackOffFromEdge} and the block callbacks that change velocity (slime and bed
 * bounce, slime step slowdown, speed and jump factors).
 *
 * <p>Arithmetic follows vanilla's float/double mix exactly (float friction and speed, the Mth
 * sine table, {@code 0.98F} drag, float jump power) so that a vanilla client's movement is
 * reproduced to ~1e-9 blocks. The 1.21 step-up algorithm (candidate heights from shape
 * boundaries) is used, not the older "step up, then down" one.</p>
 *
 * <p>Cobwebs and sweet berry bushes (the stuck multiplier of the previous tick) and honey wall
 * slides are simulated. Water and lava follow {@code Entity.baseTick} (fluid contact, flow push,
 * eye submersion, swimming), {@code LocalPlayer.aiStep} (sinking while sneaking),
 * {@code LivingEntity.aiStep} (swimming up) and the water and lava branches of
 * {@code LivingEntity.travel} and {@code Player.travel}. Since 0.11.0 scaffolding and powder snow
 * (their entity-dependent collision, the powder-snow multiplier, climb and freezing slowdown) and
 * bubble columns are simulated too. Riding and creative flight are outside this model; the engine
 * detects those and does not predict them.</p>
 *
 * <p>Since 0.15.0 the rules of 1.21.2+ clients (newer clients joining the 1.21.1 server through
 * ViaVersion) are available with {@link #setModern}: see {@link #modern}.</p>
 */
public final class Simulator {
    /** {@code (double) 0.3F}: half of the 0.6F player width, as vanilla's float dimensions produce. */
    public static final double HALF_WIDTH = 0.3F;
    public static final double HEIGHT_STANDING = 1.8F;
    public static final double HEIGHT_CROUCHING = 1.5F;
    /** Fall-flying (and swimming) pose height. */
    public static final double HEIGHT_GLIDING = 0.6F;

    /**
     * The player's own dimensions (0.13.0): {@code LivingEntity.getDimensions} scales every pose's
     * width, height and eye height by the {@code scale} attribute in float arithmetic
     * ({@code EntityDimensions.scale}), and {@code makeBoundingBox} halves the float width. Step
     * height, jump strength and speed are separate attributes and do not scale.
     */
    private float scale = 1.0F;
    private double hw = HALF_WIDTH;
    private double hStand = HEIGHT_STANDING;
    private double hCrouch = HEIGHT_CROUCHING;
    private double hLow = HEIGHT_GLIDING;
    private double eyeStand = 1.62F;
    private double eyeCrouch = 1.27F;
    private double eyeLow = 0.4F;

    private final double[] box = new double[6];
    private final double[] box2 = new double[6];
    private final double[] stepRegion = new double[6];
    private final double[] scratch = new double[6];
    private final double[] collided = new double[3];
    private final double[] stepped = new double[3];
    private final float[] heights = new float[32];

    /** Use pre-1.21 collision (Y-X-Z order, step up then down), as older clients and prismarine do. */
    private boolean legacy;
    /** Simulate water and lava (otherwise the engine exempts ticks that start in a fluid). */
    private boolean fluidPhysics = true;
    private final FluidEnv[] envCache = {new FluidEnv(), new FluidEnv(), new FluidEnv(), new FluidEnv()};
    private int envNext;
    private final double[] fluidPush = new double[3];
    /**
     * {@code LivingEntity.fall}, called from {@code Entity.move}, re-runs the water check at the
     * moved position when the tick did not start touching water: stepping or falling into water
     * gets its flow push (and touches water) in the same tick.
     */
    private boolean moveWaterCheck;
    private final CollisionSpace.FluidScan moveScan = new CollisionSpace.FluidScan();
    private boolean steppedFlag;

    /**
     * 1.21.2+ client rules (0.15.0), read from the decompiled 1.21.4 client:
     * <ul>
     * <li>{@code LivingEntity.jumpFromGround} keeps a larger upward speed:
     * {@code max(jumpPower, vy)} instead of {@code jumpPower}.</li>
     * <li>{@code Entity.move} also applies a tiny move (below 1e-7 squared) that collisions did not
     * shorten.</li>
     * <li>{@code Entity.move} no longer calls {@code fall} for players: the client never accumulates the
     * local player's fall distance (only the server does), so powder snow never shows its falling
     * shape, the sneak edge test runs with a fall distance of 0, and there is no water re-check at the
     * moved position.</li>
     * <li>Block effects moved from the end of {@code Entity.move} to {@code Entity.tickBlockCollision}
     * at the end of {@code LivingEntity.aiStep}, after travel's friction and gravity: the stepped-on
     * block (slime slowdown, from the velocity after gravity), then the inside effects (bubble
     * columns; honey slides, which undo and redo gravity and drag themselves) of the blocks the
     * end-of-tick box shrunk by 1e-5 overlaps, x fastest, or for a move of a block or more also every
     * cell along the path.</li>
     * </ul>
     */
    private boolean modern;
    private final java.util.LinkedHashSet<Long> pathCells = new java.util.LinkedHashSet<>();

    private int posX;
    private int posY;
    private int posZ;

    /**
     * Simulates one tick from {@code s} (the end of the previous tick) with input {@code in}.
     * {@code s} is updated in place to the end of this tick.
     *
     * @param height bounding box height (standing or crouching)
     */
    public void setLegacyCollision(boolean legacy) {
        this.legacy = legacy;
    }

    public void setFluidPhysics(boolean enabled) {
        this.fluidPhysics = enabled;
    }

    /** Simulate a 1.21.2+ client (see {@link #modern}). */
    public void setModern(boolean modern) {
        this.modern = modern;
    }

    public boolean modern() {
        return modern;
    }

    /**
     * What {@code Entity.baseTick} finds at the start of a tick for one box: water and lava contact,
     * height and flow, whether the eye is in water, whether the feet cell holds water, and whether
     * the cell 0.9 above the feet holds any fluid ({@code Player.travel}'s swim test).
     */
    public static final class FluidEnv {
        CollisionSpace cs;
        double x;
        double y;
        double z;
        double height;
        boolean late;
        public final CollisionSpace.FluidScan water = new CollisionSpace.FluidScan();
        public final CollisionSpace.FluidScan lava = new CollisionSpace.FluidScan();
        public boolean eyeWater;
        public boolean waterAtFeet;
        public boolean headFluid;

        public boolean wet() {
            return water.touching || lava.height > 0.0;
        }
    }

    /** Sets the player's scale attribute (1 = the vanilla 0.6 x 1.8 box). */
    public void setScale(double attribute) {
        float f = (float) attribute;
        if (f == scale) {
            return;
        }
        scale = f;
        if (f == 1.0F) {
            hw = HALF_WIDTH;
            hStand = HEIGHT_STANDING;
            hCrouch = HEIGHT_CROUCHING;
            hLow = HEIGHT_GLIDING;
            eyeStand = 1.62F;
            eyeCrouch = 1.27F;
            eyeLow = 0.4F;
            return;
        }
        hw = (double) (0.6F * f / 2.0F);
        hStand = (double) (1.8F * f);
        hCrouch = (double) (1.5F * f);
        hLow = (double) (0.6F * f);
        eyeStand = (double) (1.62F * f);
        eyeCrouch = (double) (1.27F * f);
        eyeLow = (double) (0.4F * f);
    }

    public float scale() {
        return scale;
    }

    /** Half the box width ({@code 0.3F} at scale 1). */
    public double halfWidth() {
        return hw;
    }

    public double heightStanding() {
        return hStand;
    }

    public double heightCrouching() {
        return hCrouch;
    }

    /** Swimming, crawling, gliding and spin-attack pose height. */
    public double heightLow() {
        return hLow;
    }

    /** Eye height of the pose whose box is {@code height} high. */
    public double eyeHeight(double height) {
        if (height <= hLow + 1.0E-6) {
            return eyeLow;
        }
        return height <= hCrouch + 1.0E-6 ? eyeCrouch : eyeStand;
    }

    /** The fluid environment for a start position and box height (cached per tick and view). */
    public FluidEnv fluidEnv(CollisionSpace cs, double x, double y, double z, double height) {
        for (FluidEnv e : envCache) {
            if (e.cs == cs && e.late == cs.late && e.x == x && e.y == y && e.z == z && e.height == height) {
                return e;
            }
        }
        FluidEnv e = envCache[envNext];
        envNext = (envNext + 1) & 3;
        e.cs = cs;
        e.late = cs.late;
        e.x = x;
        e.y = y;
        e.z = z;
        e.height = height;
        cs.scanFluid(x - hw, y, z - hw, x + hw, y + height, z + hw, BlockTable.WATER, e.water);
        cs.scanFluid(x - hw, y, z - hw, x + hw, y + height, z + hw, BlockTable.LAVA, e.lava);
        e.eyeWater = cs.eyeInWater(x, y + eyeHeight(height), z);
        e.waterAtFeet = cs.fluidAt(Mth.floor(x), Mth.floor(y), Mth.floor(z), BlockTable.WATER);
        int hx = Mth.floor(x);
        int hy = Mth.floor(y + 1.0 - 0.1);
        int hz = Mth.floor(z);
        e.headFluid = cs.fluidAt(hx, hy, hz, BlockTable.WATER) || cs.fluidAt(hx, hy, hz, BlockTable.LAVA);
        return e;
    }

    /** Forget cached fluid environments (the world views were re-gathered). */
    public void clearFluidCache() {
        for (FluidEnv e : envCache) {
            e.cs = null;
        }
    }

    public void tick(SimState s, TickInput in, PhysicsParams p, CollisionSpace cs, double height) {
        double fromX = s.x;
        double fromY = s.y;
        double fromZ = s.z;
        if (fluidPhysics && (cs.envFlags & (BlockTable.WATER | BlockTable.LAVA)) != 0) {
            FluidEnv env = fluidEnv(cs, s.x, s.y, s.z, height);
            if (env.wet()) {
                fluidTick(s, in, p, cs, height, env);
                if (modern) {
                    tickBlockCollision(s, in, cs, height, fromX, fromY, fromZ);
                }
                return;
            }
        }
        s.swimming = false;
        s.eyeWater = false;
        s.inFluid = false;
        BlockTable t = cs.table();
        double vx = s.vx;
        double vy = s.vy;
        double vz = s.vz;
        s.bounced = false;
        s.stepped = false;
        s.honeySlide = false;
        s.bubble = false;

        // Attacks happen in handleKeybinds, before the player ticks.
        for (int i = 0; i < in.attackSlowdowns; i++) {
            vx *= 0.6;
            vz *= 0.6;
        }

        // LivingEntity.aiStep: negligible velocity.
        if (Math.abs(vx) < 0.003) {
            vx = 0.0;
        }
        if (Math.abs(vy) < 0.003) {
            vy = 0.0;
        }
        if (Math.abs(vz) < 0.003) {
            vz = 0.0;
        }

        // Jump (noJumpDelay is not modelled: allowing a jump whenever grounded is the lenient side).
        if (in.jump && s.onGround) {
            float power = (float) p.jumpStrength * 1.0F * jumpFactor(s, cs, t) + p.jumpBoostPower();
            if (power > 1.0E-5F) {
                vy = modern ? Math.max(power, vy) : power;
                if (in.sprint) {
                    float f1 = in.yaw * Mth.DEG_TO_RAD;
                    vx += (double) (-Mth.sin(f1)) * 0.2;
                    vz += (double) Mth.cos(f1) * 0.2;
                }
            }
        }

        // KeyboardInput.tick (sneak), LocalPlayer.aiStep (item use), LivingEntity.aiStep (0.98).
        float left = in.strafe;
        float fwd = in.forward;
        // shouldSlowDown: crouching, or crawling (swimming pose while not touching water).
        if (in.sneakSlow || in.swimPose) {
            float sneak = (float) p.sneakingSpeed;
            left *= sneak;
            fwd *= sneak;
        }
        if (in.useItem) {
            left *= 0.2F;
            fwd *= 0.2F;
        }
        float xxa = left * 0.98F;
        float zza = fwd * 0.98F;
        moveWaterCheck = !modern;
        landTravel(s, in, p, cs, height, vx, vy, vz, xxa, zza);
        if (modern) {
            tickBlockCollision(s, in, cs, height, fromX, fromY, fromZ);
        }
    }

    /**
     * Riptide lift ({@code TridentItem.releaseUsing}): a grounded player is moved up 1.1999999 blocks
     * with {@code Entity.move(SELF)} right after the boost, before the player ticks. A full move: block
     * collision (a ceiling stops it and zeroes the vertical velocity), the stuck multiplier, ground
     * state, and the block speed factor on the horizontal velocity.
     */
    public void riptideLift(SimState s, TickInput in, PhysicsParams p, CollisionSpace cs, double height,
                            boolean touchingWater) {
        boolean water = moveWaterCheck;
        // LivingEntity.fall re-checks water after the move unless the player already touches it
        // (1.21.1; 1.21.2+ clients do not call fall for the local player).
        moveWaterCheck = !touchingWater && !modern;
        entityMove(s, in, p, cs, height, s.vx, s.vy, s.vz, 0.0, (double) 1.1999999F, 0.0);
        moveWaterCheck = water;
        s.vx = ovx;
        s.vy = ovy;
        s.vz = ovz;
    }

    /** {@code LivingEntity.travel}, normal branch, from the post-input velocity. */
    private void landTravel(SimState s, TickInput in, PhysicsParams p, CollisionSpace cs, double height,
                            double vx, double vy, double vz, float xxa, float zza) {
        BlockTable t = cs.table();
        // ---- LivingEntity.travel (normal) ----
        double gravity = p.gravity;
        if (vy <= 0.0 && p.slowFalling) {
            gravity = Math.min(gravity, 0.01);
        }
        onPos(s, 0.500001F, cs, t);
        float friction = t.friction(cs.id(posX, posY, posZ));
        float inertia = s.onGround ? friction * 0.91F : 0.91F;
        float speed = s.onGround
                ? p.movementSpeed(in.sprintModifier, in.frostAdd) * (0.21600002F / (friction * friction * friction))
                : (in.sprint ? 0.025999999F : 0.02F);

        // moveRelative
        double ix = xxa;
        double iz = zza;
        double lenSq = ix * ix + iz * iz;
        if (lenSq >= 1.0E-7) {
            if (lenSq > 1.0) {
                double len = Math.sqrt(lenSq);
                ix /= len;
                iz /= len;
            }
            ix *= speed;
            iz *= speed;
            float sin = Mth.sin(in.yaw * Mth.DEG_TO_RAD);
            float cos = Mth.cos(in.yaw * Mth.DEG_TO_RAD);
            vx += ix * (double) cos - iz * (double) sin;
            vz += iz * (double) cos + ix * (double) sin;
        }

        // handleOnClimbable (pre-move position)
        s.climbing = false;
        if (onClimbable(s, cs, t)) {
            s.climbing = true;
            s.fallDistance = 0.0F;
            vx = Mth.clamp(vx, -0.15F, 0.15F);
            vz = Mth.clamp(vz, -0.15F, 0.15F);
            vy = Math.max(vy, -0.15F);
            if (vy < 0.0 && in.shiftDown && (t.flags(cs.id(blockX(s), blockY(s), blockZ(s))) & BlockTable.SCAFFOLDING) == 0) {
                vy = 0.0;
            }
        }

        // ---- Entity.move ----
        entityMove(s, in, p, cs, height, vx, vy, vz);
        vx = ovx;
        vy = ovy;
        vz = ovz;

        // ---- back in handleRelativeFrictionAndCalculateMovement / travel ----
        s.climbableAfter = onClimbable(s, cs, t);
        // Also inside powder snow (the post-move feet block) for a player who may walk on it.
        s.powderClimbAfter = in.powderWalk && inPowderSnow(s, cs, t);
        if ((s.horizontalCollision || in.jump) && (s.climbableAfter || s.powderClimbAfter)) {
            vy = 0.2;
        }
        double d8 = vy;
        if (p.levitation > 0) {
            d8 += (0.05 * p.levitation - vy) * 0.2;
        } else {
            d8 -= gravity;
        }
        s.vx = vx * (double) inertia;
        s.vy = d8 * (double) 0.98F;
        s.vz = vz * (double) inertia;
    }


    /**
     * One client tick that starts touching water, or inside lava. Vanilla order: attack slowdowns
     * (handleKeybinds), {@code baseTick} (water push 0.014, then lava push, eye submersion, swimming),
     * {@code LocalPlayer.aiStep} (sneaking sinks by 0.04), {@code LivingEntity.aiStep} (negligible
     * velocity, swim up or jump), {@code Player.travel} (swim steering) and the water or lava branch of
     * {@code LivingEntity.travel}.
     */
    private void fluidTick(SimState s, TickInput in, PhysicsParams p, CollisionSpace cs, double height,
                           FluidEnv env) {
        BlockTable t = cs.table();
        double vx = s.vx;
        double vy = s.vy;
        double vz = s.vz;
        s.bounced = false;
        s.stepped = false;
        s.honeySlide = false;
        s.bubble = false;
        s.inFluid = true;
        for (int i = 0; i < in.attackSlowdowns; i++) {
            vx *= 0.6;
            vz *= 0.6;
        }
        // A sprint-hit clears the sprint flag before the player ticks.
        boolean sprintBase = in.sprintBase && in.attackSlowdowns == 0;

        // ---- Entity.baseTick: updateInWaterStateAndDoFluidPushing ----
        if (pushFrom(env.water, 0.014, vx, vz)) {
            vx += fluidPush[0];
            vy += fluidPush[1];
            vz += fluidPush[2];
        }
        if (pushFrom(env.lava, cs.ultraWarm() ? 0.007 : 0.0023333333333333335, vx, vz)) {
            vx += fluidPush[0];
            vy += fluidPush[1];
            vz += fluidPush[2];
        }
        boolean touchingWater = env.water.touching;
        boolean inLava = env.lava.height > 0.0;
        boolean submerged = s.eyeWater && touchingWater;
        boolean swimming = s.swimming ? sprintBase && touchingWater
                : sprintBase && submerged && env.waterAtFeet;
        s.swimming = swimming;
        s.eyeWater = env.eyeWater;

        // ---- LocalPlayer.aiStep ----
        if (touchingWater && in.shiftDown) {
            vy += (double) -0.04F;
        }
        // ---- LivingEntity.aiStep ----
        if (Math.abs(vx) < 0.003) {
            vx = 0.0;
        }
        if (Math.abs(vy) < 0.003) {
            vy = 0.0;
        }
        if (Math.abs(vz) < 0.003) {
            vz = 0.0;
        }
        if (in.jump) {
            double g = inLava ? env.lava.height : env.water.height;
            boolean bl = touchingWater && g > 0.0;
            double swimHeight = 0.4;
            if (!bl || s.onGround && !(g > swimHeight)) {
                if (!inLava || s.onGround && !(g > swimHeight)) {
                    if (s.onGround || bl && g <= swimHeight) {
                        float power = (float) p.jumpStrength * 1.0F * jumpFactor(s, cs, t) + p.jumpBoostPower();
                        if (power > 1.0E-5F) {
                            vy = modern ? Math.max(power, vy) : power;
                            if (in.sprint) {
                                float f1 = in.yaw * Mth.DEG_TO_RAD;
                                vx += (double) (-Mth.sin(f1)) * 0.2;
                                vz += (double) Mth.cos(f1) * 0.2;
                            }
                        }
                    }
                } else {
                    vy += (double) 0.04F;
                }
            } else {
                vy += (double) 0.04F;
            }
        }
        float left = in.strafe;
        float fwd = in.forward;
        if ((in.sneakSlow && !swimming) || (in.swimPose && !touchingWater)) {
            float sneak = (float) p.sneakingSpeed;
            left *= sneak;
            fwd *= sneak;
        }
        if (in.useItem) {
            left *= 0.2F;
            fwd *= 0.2F;
        }
        float xxa = left * 0.98F;
        float zza = fwd * 0.98F;

        // ---- Player.travel: swimming steers along the look ----
        if (swimming) {
            double d = (double) -Mth.sin(in.pitch * Mth.DEG_TO_RAD);
            double e = d < -0.2 ? 0.085 : 0.06;
            if (d <= 0.0 || in.jump || env.headFluid) {
                vy += (d - vy) * e;
            }
        }

        // ---- LivingEntity.travel ----
        double gravity = p.gravity;
        boolean falling = vy <= 0.0;
        if (falling && p.slowFalling) {
            gravity = Math.min(gravity, 0.01);
        }
        s.climbing = false;
        s.climbableAfter = false;
        s.powderClimbAfter = false;
        moveWaterCheck = !touchingWater && !modern;
        if (touchingWater) {
            double startY = s.y;
            float f = in.sprint ? 0.9F : 0.8F;
            float g = 0.02F;
            float h = (float) p.waterEfficiency;
            if (!s.onGround) {
                h *= 0.5F;
            }
            if (h > 0.0F) {
                f += (0.54600006F - f) * h;
                g += (p.movementSpeed(in.sprintModifier, in.frostAdd) - g) * h;
            }
            if (p.dolphinsGrace) {
                f = 0.96F;
            }
            double[] v = moveRelative(vx, vz, xxa, zza, g, in.yaw);
            entityMove(s, in, p, cs, height, v[0], vy, v[1]);
            double nvx = ovx;
            double nvy = ovy;
            double nvz = ovz;
            if (s.horizontalCollision && onClimbable(s, cs, t)) {
                nvy = 0.2;
            }
            nvx *= (double) f;
            nvy *= (double) 0.8F;
            nvz *= (double) f;
            nvy = fluidFalling(gravity, falling, nvy, in.sprint);
            if (s.horizontalCollision && fluidFree(s, height, cs, nvx, nvy + (double) 0.6F - s.y + startY, nvz)) {
                nvy = (double) 0.3F;
            }
            s.vx = nvx;
            s.vy = nvy;
            s.vz = nvz;
        } else {
            // in lava (touching water takes precedence)
            double startY = s.y;
            double[] v = moveRelative(vx, vz, xxa, zza, 0.02F, in.yaw);
            entityMove(s, in, p, cs, height, v[0], vy, v[1]);
            double nvx = ovx;
            double nvy = ovy;
            double nvz = ovz;
            if (env.lava.height <= 0.4) {
                nvx *= 0.5;
                nvy *= (double) 0.8F;
                nvz *= 0.5;
                nvy = fluidFalling(gravity, falling, nvy, in.sprint);
            } else {
                nvx *= 0.5;
                nvy *= 0.5;
                nvz *= 0.5;
            }
            if (gravity != 0.0) {
                nvy += -gravity / 4.0;
            }
            if (s.horizontalCollision && fluidFree(s, height, cs, nvx, nvy + (double) 0.6F - s.y + startY, nvz)) {
                nvy = (double) 0.3F;
            }
            s.vx = nvx;
            s.vy = nvy;
            s.vz = nvz;
        }
    }

    /**
     * The push {@code updateMovementInFluid} adds for one fluid: the mean flow times {@code speed},
     * raised to 0.0045 for an almost resting entity. Returns false when there is none.
     */
    private boolean pushFrom(CollisionSpace.FluidScan f, double speed, double vx, double vz) {
        double x = f.flowX;
        double y = f.flowY;
        double z = f.flowZ;
        if (!(Math.sqrt(x * x + y * y + z * z) > 0.0)) {
            return false;
        }
        if (f.count > 0) {
            double k = 1.0 / (double) f.count;
            x *= k;
            y *= k;
            z *= k;
        }
        x *= speed;
        y *= speed;
        z *= speed;
        if (Math.abs(vx) < 0.003 && Math.abs(vz) < 0.003 && Math.sqrt(x * x + y * y + z * z) < 0.0045000000000000005) {
            double len = Math.sqrt(x * x + y * y + z * z);
            if (len < 1.0E-4) {
                x = y = z = 0.0;
            } else {
                x /= len;
                y /= len;
                z /= len;
            }
            x *= 0.0045000000000000005;
            y *= 0.0045000000000000005;
            z *= 0.0045000000000000005;
        }
        fluidPush[0] = x;
        fluidPush[1] = y;
        fluidPush[2] = z;
        return true;
    }

    /** {@code LivingEntity.getFluidFallingAdjustedMovement}. */
    private static double fluidFalling(double gravity, boolean falling, double vy, boolean sprinting) {
        if (gravity != 0.0 && !sprinting) {
            if (falling && Math.abs(vy - 0.005) >= 0.003 && Math.abs(vy - gravity / 16.0) < 0.003) {
                return -0.003;
            }
            return vy - gravity / 16.0;
        }
        return vy;
    }

    /** {@code Entity.isFree(dx, dy, dz)}: the moved box collides with no block and holds no fluid. */
    private boolean fluidFree(SimState s, double height, CollisionSpace cs, double dx, double dy, double dz) {
        double minX = s.x - hw + dx;
        double minY = s.y + dy;
        double minZ = s.z - hw + dz;
        double maxX = s.x + hw + dx;
        double maxY = s.y + height + dy;
        double maxZ = s.z + hw + dz;
        return cs.noCollision(minX, minY, minZ, maxX, maxY, maxZ) && !cs.containsFluid(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private final double[] relative = new double[2];

    /** {@code Entity.moveRelative}: adds the input impulse to (vx, vz); returns the new pair. */
    private double[] moveRelative(double vx, double vz, float xxa, float zza, float speed, float yaw) {
        double ix = xxa;
        double iz = zza;
        double lenSq = ix * ix + iz * iz;
        if (lenSq >= 1.0E-7) {
            if (lenSq > 1.0) {
                double len = Math.sqrt(lenSq);
                ix /= len;
                iz /= len;
            }
            ix *= speed;
            iz *= speed;
            float sin = Mth.sin(yaw * Mth.DEG_TO_RAD);
            float cos = Mth.cos(yaw * Mth.DEG_TO_RAD);
            vx += ix * (double) cos - iz * (double) sin;
            vz += iz * (double) cos + ix * (double) sin;
        }
        relative[0] = vx;
        relative[1] = vz;
        return relative;
    }

    /** Post-move deltaMovement written by {@link #entityMove}. */
    private double ovx;
    private double ovy;
    private double ovz;

    /**
     * {@code Entity.move(SELF, deltaMovement)} for a player: stuck multiplier, sneak edge back-off,
     * collision with step-up, ground and fall state, horizontal-collision velocity zeroing,
     * {@code updateEntityAfterFallOn}, slime step slowdown, honey wall slides and the block speed
     * factor. {@code vx/vy/vz} is the deltaMovement (also the movement); the resulting
     * deltaMovement is left in {@code ovx/ovy/ovz}.
     */
    private void entityMove(SimState s, TickInput in, PhysicsParams p, CollisionSpace cs, double height,
                            double vx, double vy, double vz) {
        entityMove(s, in, p, cs, height, vx, vy, vz, vx, vy, vz);
    }

    /** {@code Entity.move} by (mx, my, mz) with the entity's velocity (vx, vy, vz). */
    private void entityMove(SimState s, TickInput in, PhysicsParams p, CollisionSpace cs, double height,
                            double vx, double vy, double vz, double mx, double my, double mz) {
        BlockTable t = cs.table();
        s.stuck = in.stuck();
        if (s.stuck) {
            // stuckSpeedMultiplier (cobweb / berry bush, set by last tick's checkInsideBlocks):
            // scales this move and zeroes the velocity.
            mx *= in.stuckX;
            my *= in.stuckY;
            mz *= in.stuckZ;
            vx = 0.0;
            vy = 0.0;
            vz = 0.0;
            s.fallDistance = 0.0F;
        }
        // CollisionContext.of(player) for this move (0.11.0): feet height before the move, the shift
        // key (isDescending), the fall distance and leather boots decide scaffolding and powder snow.
        cs.context(s.y, in.shiftDown, s.fallDistance, in.powderWalk);
        float step = (float) p.stepHeight;
        double preX = mx;
        double preZ = mz;
        if (!p.flying && my <= 0.0 && in.shiftDown && isAboveGround(s, step, cs, height)) {
            double d3 = Math.signum(mx) * 0.05;
            double d4 = Math.signum(mz) * 0.05;
            while (mx != 0.0 && canFallAtLeast(s, mx, 0.0, step, cs, height)) {
                if (Math.abs(mx) <= 0.05) {
                    mx = 0.0;
                    break;
                }
                mx -= d3;
            }
            while (mz != 0.0 && canFallAtLeast(s, 0.0, mz, step, cs, height)) {
                if (Math.abs(mz) <= 0.05) {
                    mz = 0.0;
                    break;
                }
                mz -= d4;
            }
            while (mx != 0.0 && mz != 0.0 && canFallAtLeast(s, mx, mz, step, cs, height)) {
                if (Math.abs(mx) <= 0.05) {
                    mx = 0.0;
                } else {
                    mx -= d3;
                }
                if (Math.abs(mz) <= 0.05) {
                    mz = 0.0;
                } else {
                    mz -= d4;
                }
            }
        }

        s.backedOff = mx != preX || mz != preZ;
        setBox(box, s.x, s.y, s.z, height);
        steppedFlag = false;
        collide(mx, my, mz, s.onGround, step, cs);
        s.stepped = steppedFlag;
        double cx = collided[0];
        double cy = collided[1];
        double cz = collided[2];
        double movedSq = cx * cx + cy * cy + cz * cz;
        if (movedSq > 1.0E-7 || modern && mx * mx + my * my + mz * mz - movedSq < 1.0E-7) {
            s.x += cx;
            s.y += cy;
            s.z += cz;
        }
        boolean xColl = !Mth.equal(mx, cx);
        boolean zColl = !Mth.equal(mz, cz);
        s.horizontalCollision = xColl || zColl;
        s.verticalCollision = my != cy;
        boolean below = s.verticalCollision && my < 0.0;
        s.onGround = below;
        // findSupportingBlock and later queries see the moved entity.
        cs.context(s.y, in.shiftDown, s.fallDistance, in.powderWalk);
        checkSupportingBlock(s, below, cx, cz, cs, height);

        // LivingEntity.fall: the water check at the new position (when not already touching water).
        if (moveWaterCheck && fluidPhysics && (cs.envFlags & BlockTable.WATER) != 0) {
            cs.scanFluid(s.x - hw, s.y, s.z - hw, s.x + hw, s.y + height, s.z + hw,
                    BlockTable.WATER, moveScan);
            if (moveScan.touching) {
                if (pushFrom(moveScan, 0.014, vx, vz)) {
                    vx += fluidPush[0];
                    vy += fluidPush[1];
                    vz += fluidPush[2];
                }
                s.fallDistance = 0.0F;
            }
        }
        // checkFallDamage (1.21.2+ clients keep no fall distance for the local player)
        if (below || modern) {
            s.fallDistance = 0.0F;
        } else if (cy < 0.0) {
            s.fallDistance -= (float) cy;
        }

        if (s.horizontalCollision) {
            if (xColl) {
                vx = 0.0;
            }
            if (zColl) {
                vz = 0.0;
            }
        }
        onPos(s, 0.2F, cs, t);
        int landedFlags = t.flags(cs.id(posX, posY, posZ));
        if (my != cy) {
            // Block.updateEntityAfterFallOn
            if ((landedFlags & (BlockTable.SLIME | BlockTable.BED)) != 0 && !in.shiftDown) {
                if (vy < 0.0) {
                    vy = (landedFlags & BlockTable.SLIME) != 0 ? -vy : -vy * (double) 0.66F;
                    s.bounced = true;
                }
            } else {
                vy = 0.0;
            }
        }
        if (!modern && s.onGround && (landedFlags & BlockTable.SLIME) != 0) {
            double ay = Math.abs(vy);
            if (ay < 0.1 && !in.shiftDown) {
                double e = 0.4 + ay * 0.2;
                vx *= e;
                vz *= e;
            }
        }
        // tryCheckInsideBlocks, cell by cell in x, y, z order: honey blocks slow a wall slide
        // (HoneyBlock.entityInside); bubble columns push the velocity up or down (0.11.0,
        // BubbleColumnBlock.entityInside: onAboveBubbleCol with air above the cell, otherwise
        // onInsideBubbleColumn), once per overlapped cell.
        if (!modern && (cs.envFlags & (BlockTable.HONEY | BlockTable.BUBBLE_COLUMN)) != 0) {
            setBox(box2, s.x, s.y, s.z, height);
            int x0 = Mth.floor(box2[0] + 1.0E-7);
            int x1 = Mth.floor(box2[3] - 1.0E-7);
            int y0 = Mth.floor(box2[1] + 1.0E-7);
            int y1 = Mth.floor(box2[4] - 1.0E-7);
            int z0 = Mth.floor(box2[2] + 1.0E-7);
            int z1 = Mth.floor(box2[5] - 1.0E-7);
            for (int bx = x0; bx <= x1; bx++) {
                for (int by = y0; by <= y1; by++) {
                    for (int bz = z0; bz <= z1; bz++) {
                        int cellFlags = t.flags(cs.id(bx, by, bz));
                        if ((cellFlags & BlockTable.BUBBLE_COLUMN) != 0) {
                            boolean down = (cellFlags & BlockTable.BUBBLE_DOWN) != 0;
                            if ((t.flags(cs.id(bx, by + 1, bz)) & BlockTable.AIR) != 0) {
                                vy = down ? Math.max(-0.9, vy - 0.03) : Math.min(1.8, vy + 0.1);
                            } else {
                                vy = down ? Math.max(-0.3, vy - 0.03) : Math.min(0.7, vy + 0.06);
                                s.fallDistance = 0.0F;
                            }
                            s.bubble = true;
                            continue;
                        }
                        if ((cellFlags & BlockTable.HONEY) == 0 || s.onGround
                                || s.y > (double) by + 0.9375 - 1.0E-7 || vy >= -0.08) {
                            continue;
                        }
                        double ddx = Math.abs((double) bx + 0.5 - s.x);
                        double ddz = Math.abs((double) bz + 0.5 - s.z);
                        double lim = 0.4375 + hw; // HoneyBlock: getBbWidth() / 2.0F
                        if (ddx + 1.0E-7 > lim || ddz + 1.0E-7 > lim) {
                            if (vy < -0.13) {
                                double k = -0.05 / vy;
                                vx *= k;
                                vz *= k;
                            }
                            vy = -0.05;
                            s.fallDistance = 0.0F;
                            s.honeySlide = true;
                        }
                    }
                }
            }
        }
        float sf = speedFactor(s, cs, t);
        vx *= sf;
        vz *= sf;
        s.mx = cx;
        s.my = cy;
        s.mz = cz;
        ovx = vx;
        ovy = vy;
        ovz = vz;
    }


    /**
     * One client tick while fall flying (elytra), {@code LivingEntity.travel}'s fall-flying branch:
     * no movement keys, gravity scaled by the pitch, dive acceleration, pitch-up lift, velocity
     * turned toward the look direction, 0.99/0.98 drag, then the normal entity move.
     *
     * @param boosts firework boosts applied at the end of the previous tick (look of that tick)
     */
    public void glideTick(SimState s, TickInput in, PhysicsParams p, CollisionSpace cs, double height,
                          float pitch, int boosts, float prevYaw, float prevPitch) {
        double fromX = s.x;
        double fromY = s.y;
        double fromZ = s.z;
        double vx = s.vx;
        double vy = s.vy;
        double vz = s.vz;
        s.bounced = false;
        s.stepped = false;
        s.honeySlide = false;
        s.bubble = false;
        s.swimming = false;
        s.eyeWater = false;
        s.inFluid = false;
        // FireworkRocketEntity.tick (after the player's tick): look of the previous tick.
        if (boosts > 0) {
            float pf = prevPitch * Mth.DEG_TO_RAD;
            float pg = -prevYaw * Mth.DEG_TO_RAD;
            double lx = Mth.sin(pg) * Mth.cos(pf);
            double ly = -Mth.sin(pf);
            double lz = Mth.cos(pg) * Mth.cos(pf);
            for (int i = 0; i < boosts; i++) {
                vx += lx * 0.1 + (lx * 1.5 - vx) * 0.5;
                vy += ly * 0.1 + (ly * 1.5 - vy) * 0.5;
                vz += lz * 0.1 + (lz * 1.5 - vz) * 0.5;
            }
        }
        for (int i = 0; i < in.attackSlowdowns; i++) {
            vx *= 0.6;
            vz *= 0.6;
        }
        if (Math.abs(vx) < 0.003) {
            vx = 0.0;
        }
        if (Math.abs(vy) < 0.003) {
            vy = 0.0;
        }
        if (Math.abs(vz) < 0.003) {
            vz = 0.0;
        }
        if (in.jump && s.onGround) {
            float power = (float) p.jumpStrength * 1.0F * jumpFactor(s, cs, cs.table()) + p.jumpBoostPower();
            if (power > 1.0E-5F) {
                vy = modern ? Math.max(power, vy) : power;
                if (in.sprint) {
                    float f1 = in.yaw * Mth.DEG_TO_RAD;
                    vx += (double) (-Mth.sin(f1)) * 0.2;
                    vz += (double) Mth.cos(f1) * 0.2;
                }
            }
        }
        double gravity = p.gravity;
        if (vy <= 0.0 && p.slowFalling) {
            gravity = Math.min(gravity, 0.01);
        }
        float f = pitch * Mth.DEG_TO_RAD;
        float g = -in.yaw * Mth.DEG_TO_RAD;
        double lx = Mth.sin(g) * Mth.cos(f);
        double ly = -Mth.sin(f);
        double lz = Mth.cos(g) * Mth.cos(f);
        double d2 = Math.sqrt(lx * lx + lz * lz);
        double d3 = Math.sqrt(vx * vx + vz * vz);
        double d4 = Math.sqrt(lx * lx + ly * ly + lz * lz);
        double d5 = Math.cos((double) f);
        d5 = d5 * d5 * Math.min(1.0, d4 / 0.4);
        vy += gravity * (-1.0 + d5 * 0.75);
        if (vy < 0.0 && d2 > 0.0) {
            double d6 = vy * -0.1 * d5;
            vx += lx * d6 / d2;
            vy += d6;
            vz += lz * d6 / d2;
        }
        if (f < 0.0F && d2 > 0.0) {
            double d6 = d3 * (double) (-Mth.sin(f)) * 0.04;
            vx += -lx * d6 / d2;
            vy += d6 * 3.2;
            vz += -lz * d6 / d2;
        }
        if (d2 > 0.0) {
            vx += (lx / d2 * d3 - vx) * 0.1;
            vz += (lz / d2 * d3 - vz) * 0.1;
        }
        vx *= (double) 0.99F;
        vy *= (double) 0.98F;
        vz *= (double) 0.99F;
        s.climbing = false;
        s.climbableAfter = false;
        s.powderClimbAfter = false;
        moveWaterCheck = !modern;
        entityMove(s, in, p, cs, height, vx, vy, vz);
        s.vx = ovx;
        s.vy = ovy;
        s.vz = ovz;
        if (modern) {
            tickBlockCollision(s, in, cs, height, fromX, fromY, fromZ);
        }
    }

    /**
     * 1.21.2+ {@code Entity.tickBlockCollision} at the end of the tick (see {@link #modern}): the
     * stepped-on block, then the inside effects of every cell the end-of-tick box (shrunk by 1e-5)
     * overlaps, preceded by the cells along the path for a move of a block or more
     * ({@code BlockView.collectCollisionsBetween}). Each cell once, in that order.
     */
    private void tickBlockCollision(SimState s, TickInput in, CollisionSpace cs, double height,
                                    double fromX, double fromY, double fromZ) {
        BlockTable t = cs.table();
        if (s.onGround) {
            // SlimeBlock.stepOn, from the landing position (getOnPos(0.2F)).
            onPos(s, 0.2F, cs, t);
            if ((t.flags(cs.id(posX, posY, posZ)) & BlockTable.SLIME) != 0 && !in.shiftDown) {
                double ay = Math.abs(s.vy);
                if (ay < 0.1) {
                    double e = 0.4 + ay * 0.2;
                    s.vx *= e;
                    s.vz *= e;
                }
            }
        }
        if ((cs.envFlags & (BlockTable.HONEY | BlockTable.BUBBLE_COLUMN)) == 0) {
            return;
        }
        double inset = (double) 1.0E-5F;
        double minX = s.x - hw + inset;
        double minY = s.y + inset;
        double minZ = s.z - hw + inset;
        double maxX = s.x + hw - inset;
        double maxY = s.y + height - inset;
        double maxZ = s.z + hw - inset;
        double dx = s.x - fromX;
        double dy = s.y - fromY;
        double dz = s.z - fromZ;
        pathCells.clear();
        float fast = 0.99999F;
        if (dx * dx + dy * dy + dz * dz >= (double) (fast * fast)) {
            collectPath(minX - dx, minY - dy, minZ - dz, minX, minY, minZ,
                    maxX - minX, maxY - minY, maxZ - minZ);
        }
        int x0 = Mth.floor(minX);
        int y0 = Mth.floor(minY);
        int z0 = Mth.floor(minZ);
        int x1 = Mth.floor(maxX);
        int y1 = Mth.floor(maxY);
        int z1 = Mth.floor(maxZ);
        if (pathCells.isEmpty()) {
            // BlockPos.betweenClosed: x fastest, then y, then z.
            for (int bz = z0; bz <= z1; bz++) {
                for (int by = y0; by <= y1; by++) {
                    for (int bx = x0; bx <= x1; bx++) {
                        insideEffect(s, cs, t, bx, by, bz);
                    }
                }
            }
            return;
        }
        for (int bz = z0; bz <= z1; bz++) {
            for (int by = y0; by <= y1; by++) {
                for (int bx = x0; bx <= x1; bx++) {
                    pathCells.add(cellKey(bx, by, bz));
                }
            }
        }
        for (long key : pathCells) {
            insideEffect(s, cs, t, cellX(key), cellY(key), cellZ(key));
        }
    }

    /** {@code BlockPos.asLong}'s packing: x in 26 bits, z in 26, y in 12, each sign-extended back. */
    static long cellKey(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) z & 0x3FFFFFFL) << 12 | ((long) y & 0xFFFL);
    }

    static int cellX(long key) {
        return (int) (key >> 38);
    }

    static int cellY(long key) {
        return (int) (key << 52 >> 52);
    }

    static int cellZ(long key) {
        return (int) (key << 26 >> 38);
    }

    /** One cell's inside effect at the end of a 1.21.2+ tick: bubble columns and honey slides. */
    private void insideEffect(SimState s, CollisionSpace cs, BlockTable t, int bx, int by, int bz) {
        int cellFlags = t.flags(cs.id(bx, by, bz));
        if ((cellFlags & BlockTable.BUBBLE_COLUMN) != 0) {
            boolean down = (cellFlags & BlockTable.BUBBLE_DOWN) != 0;
            if ((t.flags(cs.id(bx, by + 1, bz)) & BlockTable.AIR) != 0) {
                s.vy = down ? Math.max(-0.9, s.vy - 0.03) : Math.min(1.8, s.vy + 0.1);
            } else {
                s.vy = down ? Math.max(-0.3, s.vy - 0.03) : Math.min(0.7, s.vy + 0.06);
            }
            s.bubble = true;
            return;
        }
        if ((cellFlags & BlockTable.HONEY) == 0 || s.onGround || s.y > (double) by + 0.9375 - 1.0E-7) {
            return;
        }
        // HoneyBlock (1.21.2+): the velocity before this tick's gravity and drag decides, and the
        // slide speed is given gravity and drag again.
        double pre = s.vy / (double) 0.98F + 0.08;
        if (pre >= -0.08) {
            return;
        }
        double ddx = Math.abs((double) bx + 0.5 - s.x);
        double ddz = Math.abs((double) bz + 0.5 - s.z);
        double lim = 0.4375 + hw;
        if (ddx + 1.0E-7 > lim || ddz + 1.0E-7 > lim) {
            if (pre < -0.13) {
                double k = -0.05 / pre;
                s.vx *= k;
                s.vz *= k;
            }
            s.vy = (-0.05 - 0.08) * (double) 0.98F;
            s.honeySlide = true;
        }
    }

    /**
     * {@code BlockView.collectCollisionsBetween} for one box corner moving from {@code (ox, oy, oz)}
     * to {@code (nx, ny, nz)}: every voxel the corner's segment enters, each widened to the cells the
     * box covers from the entry point.
     */
    private void collectPath(double ox, double oy, double oz, double nx, double ny, double nz,
                             double lx, double ly, double lz) {
        double vx = nx - ox;
        double vy = ny - oy;
        double vz = nz - oz;
        int i = Mth.floor(ox);
        int j = Mth.floor(oy);
        int k = Mth.floor(oz);
        int l = (int) Math.signum(vx);
        int m = (int) Math.signum(vy);
        int n = (int) Math.signum(vz);
        double d = l == 0 ? Double.MAX_VALUE : l / vx;
        double e = m == 0 ? Double.MAX_VALUE : m / vy;
        double f = n == 0 ? Double.MAX_VALUE : n / vz;
        double g = d * (l > 0 ? 1.0 - frac(ox) : frac(ox));
        double h = e * (m > 0 ? 1.0 - frac(oy) : frac(oy));
        double o = f * (n > 0 ? 1.0 - frac(oz) : frac(oz));
        int p = 0;
        double eps = (double) 1.0E-5F;
        while (g <= 1.0 || h <= 1.0 || o <= 1.0) {
            if (g < h) {
                if (g < o) {
                    i += l;
                    g += d;
                } else {
                    k += n;
                    o += f;
                }
            } else if (h < o) {
                j += m;
                h += e;
            } else {
                k += n;
                o += f;
            }
            if (p++ > 16) {
                break;
            }
            double hit = entry(i, j, k, i + 1, j + 1, k + 1, ox, oy, oz, vx, vy, vz);
            if (Double.isNaN(hit)) {
                continue;
            }
            double q = Mth.clamp(ox + hit * vx, i + eps, i + 1.0 - eps);
            double r = Mth.clamp(oy + hit * vy, j + eps, j + 1.0 - eps);
            double w0 = Mth.clamp(oz + hit * vz, k + eps, k + 1.0 - eps);
            int tx = Mth.floor(q + lx);
            int ty = Mth.floor(r + ly);
            int tz = Mth.floor(w0 + lz);
            for (int a = i; a <= tx; a++) {
                for (int b = j; b <= ty; b++) {
                    for (int c = k; c <= tz; c++) {
                        pathCells.add(cellKey(a, b, c));
                    }
                }
            }
        }
    }

    private static double frac(double v) {
        return v - Math.floor(v);
    }

    /** {@code Box.raycast}: the fraction where the segment enters the box through a face, or NaN. */
    static double entry(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                        double sx, double sy, double sz, double dx, double dy, double dz) {
        double best = 1.0;
        if (dx > 1.0E-7) {
            best = face(best, dx, dy, dz, minX, minY, maxY, minZ, maxZ, sx, sy, sz);
        } else if (dx < -1.0E-7) {
            best = face(best, dx, dy, dz, maxX, minY, maxY, minZ, maxZ, sx, sy, sz);
        }
        if (dy > 1.0E-7) {
            best = face(best, dy, dz, dx, minY, minZ, maxZ, minX, maxX, sy, sz, sx);
        } else if (dy < -1.0E-7) {
            best = face(best, dy, dz, dx, maxY, minZ, maxZ, minX, maxX, sy, sz, sx);
        }
        if (dz > 1.0E-7) {
            best = face(best, dz, dx, dy, minZ, minX, maxX, minY, maxY, sz, sx, sy);
        } else if (dz < -1.0E-7) {
            best = face(best, dz, dx, dy, maxZ, minX, maxX, minY, maxY, sz, sx, sy);
        }
        return best < 1.0 ? best : Double.NaN;
    }

    /** One face of {@code Box.traceCollisionSide}: its hit fraction if nearer than {@code best}. */
    private static double face(double best, double da, double db, double dc, double begin, double minB,
                               double maxB, double minC, double maxC, double sa, double sb, double sc) {
        double d = (begin - sa) / da;
        double e = sb + d * db;
        double f = sc + d * dc;
        if (0.0 < d && d < best && minB - 1.0E-7 < e && e < maxB + 1.0E-7 && minC - 1.0E-7 < f && f < maxC + 1.0E-7) {
            return d;
        }
        return best;
    }

    /**
     * Pre-1.21 {@code Entity.collide}: step up by the full step height, move, step back down.
     * Collision axes in the fixed Y, X, Z order.
     */
    private void collideLegacy(double mx, double my, double mz, boolean onGround, float step, CollisionSpace cs) {
        cs.collideWithShapesLegacy(mx, my, mz, box, scratch, collided);
        double cx = collided[0];
        double cy = collided[1];
        double cz = collided[2];
        boolean ground = onGround || (my != cy && my < 0.0);
        if (step <= 0.0F || !ground || (mx == cx && mz == cz)) {
            return;
        }
        // up by step with the movement
        cs.collideWithShapesLegacy(mx, step, mz, box, scratch, stepped);
        double ax = stepped[0];
        double ay = stepped[1];
        double az = stepped[2];
        // or: straight up first, then horizontally
        System.arraycopy(box, 0, box2, 0, 6);
        expandTowards(box2, mx, 0.0, mz);
        cs.collideWithShapesLegacy(0.0, step, 0.0, box2, scratch, stepped);
        double upY = stepped[1];
        if (upY < step) {
            System.arraycopy(box, 0, box2, 0, 6);
            box2[1] += upY;
            box2[4] += upY;
            cs.collideWithShapesLegacy(mx, 0.0, mz, box2, scratch, stepped);
            if (stepped[0] * stepped[0] + stepped[2] * stepped[2] > ax * ax + az * az) {
                ax = stepped[0];
                ay = upY;
                az = stepped[2];
            }
        }
        if (ax * ax + az * az > cx * cx + cz * cz) {
            System.arraycopy(box, 0, box2, 0, 6);
            box2[0] += ax;
            box2[3] += ax;
            box2[1] += ay;
            box2[4] += ay;
            box2[2] += az;
            box2[5] += az;
            cs.collideWithShapesLegacy(0.0, -ay + my, 0.0, box2, scratch, stepped);
            collided[0] = ax;
            collided[1] = ay + stepped[1];
            collided[2] = az;
            steppedFlag = true;
        }
    }

    /** {@code Entity.collide} (1.21 candidate step-up heights). Result in {@link #collided}. */
    private void collide(double mx, double my, double mz, boolean onGround, float step, CollisionSpace cs) {
        if (mx == 0.0 && my == 0.0 && mz == 0.0) {
            collided[0] = 0.0;
            collided[1] = 0.0;
            collided[2] = 0.0;
            return;
        }
        if (legacy) {
            collideLegacy(mx, my, mz, onGround, step, cs);
            return;
        }
        if (mx == 0.0 && my == 0.0 && mz == 0.0) {
            collided[0] = 0.0;
            collided[1] = 0.0;
            collided[2] = 0.0;
            return;
        }
        cs.collideWithShapes(mx, my, mz, box, scratch, collided);
        double cx = collided[0];
        double cy = collided[1];
        double cz = collided[2];
        boolean bx = mx != cx;
        boolean by = my != cy;
        boolean bz = mz != cz;
        boolean ground = onGround || by && my < 0.0;
        if (step > 0.0F && ground && (bx || bz)) {
            System.arraycopy(box, 0, box2, 0, 6);
            if (by) {
                box2[1] += cy;
                box2[4] += cy;
            }
            System.arraycopy(box2, 0, stepRegion, 0, 6);
            expandTowards(stepRegion, mx, step, mz);
            if (!by) {
                stepRegion[1] += -1.0E-5F;
            }
            int n = cs.stepHeights(box2, stepRegion, step, (float) cy, heights);
            double baseH = cx * cx + cz * cz;
            for (int i = 0; i < n; i++) {
                cs.collideWithShapes(mx, heights[i], mz, box2, scratch, stepped);
                if (stepped[0] * stepped[0] + stepped[2] * stepped[2] > baseH) {
                    double d = box[1] - box2[1];
                    collided[0] = stepped[0];
                    collided[1] = stepped[1] - d;
                    collided[2] = stepped[2];
                    steppedFlag = true;
                    return;
                }
            }
        }
    }

    private static void expandTowards(double[] b, double x, double y, double z) {
        if (x < 0.0) {
            b[0] += x;
        } else {
            b[3] += x;
        }
        if (y < 0.0) {
            b[1] += y;
        } else {
            b[4] += y;
        }
        if (z < 0.0) {
            b[2] += z;
        } else {
            b[5] += z;
        }
    }

    private boolean isAboveGround(SimState s, float step, CollisionSpace cs, double height) {
        return s.onGround || s.fallDistance < step && !canFallAtLeast(s, 0.0, 0.0, step - s.fallDistance, cs, height);
    }

    private boolean canFallAtLeast(SimState s, double ox, double oz, float f, CollisionSpace cs, double height) {
        double minX = s.x - hw;
        double minZ = s.z - hw;
        double maxX = s.x + hw;
        double maxZ = s.z + hw;
        return cs.noCollision(minX + ox, s.y - (double) f - (double) 1.0E-5F, minZ + oz,
                maxX + ox, s.y, maxZ + oz);
    }

    private void checkSupportingBlock(SimState s, boolean onGround, double cx, double cz, CollisionSpace cs,
                                      double height) {
        if (!onGround) {
            s.supportNoBlocks = false;
            s.hasSupport = false;
            return;
        }
        double minX = s.x - hw;
        double minZ = s.z - hw;
        double maxX = s.x + hw;
        double maxZ = s.z + hw;
        int idx = cs.findSupport(minX, s.y - 1.0E-6, minZ, maxX, s.y, maxZ, s.x, s.y, s.z);
        if (idx < 0 && !s.supportNoBlocks) {
            idx = cs.findSupport(minX - cx, s.y - 1.0E-6, minZ - cz, maxX - cx, s.y, maxZ - cz, s.x, s.y, s.z);
        }
        if (idx >= 0) {
            s.hasSupport = true;
            s.supX = cs.blockX(idx);
            s.supY = cs.blockY(idx);
            s.supZ = cs.blockZ(idx);
        } else {
            s.hasSupport = false;
        }
        s.supportNoBlocks = idx < 0;
    }

    /** {@code Entity.getOnPos(offset)} into posX/posY/posZ. */
    private void onPos(SimState s, float offset, CollisionSpace cs, BlockTable t) {
        if (s.hasSupport) {
            posX = s.supX;
            posY = s.supY;
            posZ = s.supZ;
            if (offset <= 1.0E-5F) {
                return;
            }
            int flags = t.flags(cs.id(s.supX, s.supY, s.supZ));
            if (((double) offset > 0.5 || (flags & BlockTable.FENCE) == 0) && (flags & BlockTable.WALL_GATE) == 0) {
                posY = Mth.floor(s.y - (double) offset);
            }
            return;
        }
        posX = Mth.floor(s.x);
        posY = Mth.floor(s.y - (double) offset);
        posZ = Mth.floor(s.z);
    }

    private float jumpFactor(SimState s, CollisionSpace cs, BlockTable t) {
        float f = t.jumpFactor(cs.id(blockX(s), blockY(s), blockZ(s)));
        onPos(s, 0.500001F, cs, t);
        float f1 = t.jumpFactor(cs.id(posX, posY, posZ));
        return (double) f == 1.0 ? f1 : f;
    }

    private float speedFactor(SimState s, CollisionSpace cs, BlockTable t) {
        int id = cs.id(blockX(s), blockY(s), blockZ(s));
        float f = t.speedFactor(id);
        if ((t.flags(id) & (BlockTable.WATER | BlockTable.BUBBLE_COLUMN)) != 0) {
            return f;
        }
        if ((double) f != 1.0) {
            return f;
        }
        onPos(s, 0.500001F, cs, t);
        return t.speedFactor(cs.id(posX, posY, posZ));
    }

    /** {@code getInBlockState().is(POWDER_SNOW)}: the feet cell holds powder snow. */
    private boolean inPowderSnow(SimState s, CollisionSpace cs, BlockTable t) {
        return (cs.envFlags & BlockTable.POWDER_SNOW) != 0
                && (t.flags(cs.id(blockX(s), blockY(s), blockZ(s))) & BlockTable.POWDER_SNOW) != 0;
    }

    /**
     * {@code LivingEntity.onClimbable}: the feet cell is in the climbable tag, or (0.12.0) is an open
     * trapdoor above a ladder facing the same way (exempted before 0.12.0).
     */
    private boolean onClimbable(SimState s, CollisionSpace cs, BlockTable t) {
        int bx = blockX(s);
        int by = blockY(s);
        int bz = blockZ(s);
        int id = cs.id(bx, by, bz);
        return (t.flags(id) & BlockTable.CLIMBABLE) != 0 || (t.trapdoorFacing(id) != 0 && t.climbableAt(id, cs.id(bx, by - 1, bz)));
    }

    private static int blockX(SimState s) {
        return Mth.floor(s.x);
    }

    private static int blockY(SimState s) {
        return Mth.floor(s.y);
    }

    private static int blockZ(SimState s) {
        return Mth.floor(s.z);
    }

    void setBox(double[] b, double x, double y, double z, double height) {
        b[0] = x - hw;
        b[1] = y;
        b[2] = z - hw;
        b[3] = x + hw;
        b[4] = y + height;
        b[5] = z + hw;
    }
}
