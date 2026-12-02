package dev.augur.sim;

import dev.augur.util.Mth;
import dev.augur.world.BlockTable;

/**
 * Per-player movement prediction.
 *
 * <p>For each movement packet the engine enumerates every hypothesis a legitimate client could
 * have acted on: the 9 movement-key combinations, jump, and every uncertain piece of state (sprint
 * and sneak around a toggle, item use, sprint-hit slowdown, knockback in flight, which version of
 * the server's attributes and effects the client had applied, whether its speed attribute holds the
 * sprint modifier, old or new block states around pending block changes). Each hypothesis is
 * simulated with {@link Simulator}, and the one whose end position is closest to the reported
 * position is taken. Its distance is the <em>offset</em>: zero (to floating point) for a vanilla
 * client, and anything above a small threshold means no legal input explains the movement.</p>
 *
 * <p>When the strict search fails, a few targeted relaxations are tried (no sprint-hit slowdown,
 * no item-use slowdown, sprint without forward input, jump in mid-air, ignored knockback). If one of
 * them explains the movement, the cheat is named precisely (KeepSprint, NoSlow, OmniSprint,
 * AirJump, Velocity).</p>
 *
 * <p>The state is re-anchored to the reported position every tick, so a single unexplained tick
 * never cascades into the following ones.</p>
 */
public final class PredictionEngine {
    /**
     * Environments outside the model. Fluids are not listed: water and lava are simulated (unless the
     * context turns fluid physics off). Cobwebs, berry bushes and honey are simulated, and since
     * 0.11.0 scaffolding, powder snow, bubble columns and plants with a render offset too.
     */
    private static final int UNSUPPORTED = BlockTable.DYNAMIC | BlockTable.SPECIAL_MOVEMENT;
    /** Crouch pose comes from the shift key (normal), is forced by a low ceiling, or either. */
    private static final int CROUCH_NORMAL = 0;
    private static final int CROUCH_FORCED = 1;
    private static final int CROUCH_EITHER = 2;
    private static final int GRACE_TICKS = 2;

    private final Simulator sim = new Simulator();
    private final CollisionSpace early = new CollisionSpace();
    private final CollisionSpace late = new CollisionSpace();
    private final SimState state = new SimState();
    private final SimState trial = new SimState();
    private final SimState best = new SimState();
    private final TickInput input = new TickInput();
    private final TickInput bestInput = new TickInput();
    private final SimState strictBest = new SimState();
    private final TickInput strictInput = new TickInput();
    private final SimState relaxedBest = new SimState();
    private final PredictionResult result = new PredictionResult();
    private final double threshold;
    private boolean legacyCollision = true;
    /** The confirmed scale at the previous movement packet (the client's box follows one tick late). */
    private double lastScale = Double.NaN;
    /** Extra tolerance on ticks explained with an entity push (interpolation uncertainty of the pusher). */
    private double pushTolerance = 0.01;
    /** Push added to every trial's start velocity during the push pass. */
    private double pushVX;
    private double pushVZ;
    private final SimState pushBest = new SimState();
    private final TickInput pushInput = new TickInput();

    private boolean initialised;
    private int grace;
    private boolean bestSkipped;
    private int bestVelocity;
    private double bestOffset;
    private double bestNoInput;
    private int hypotheses;
    private CollisionSpace bestSpace;

    // Relaxation switches for the current search.
    private boolean relaxSlowdown;
    private boolean relaxUseItem;
    private boolean relaxOmni;
    private boolean relaxAirJump;
    private boolean relaxVelocity;
    private boolean relaxStuck;
    private double heightOverride;
    private boolean bestGlide;
    private int bestBoosts;

    // Hidden start state the client may have carried out of the last tick.
    /** First tick after a teleport answer: vanilla keeps its onGround; ours may be stale. */
    private boolean groundAlternative;
    /**
     * Last tick ended inside a climbable without the 0.2 climb. Held jump gives exactly the same
     * movement that tick but sets it (travel's post-move check), so this tick may start from it.
     */
    private boolean climbAlternative;
    private double climbAlternativeVy;
    private final SimState altBest = new SimState();
    private final TickInput altInput = new TickInput();

    // Fluid ticks: hidden swimming / eye state options and the sprint state at baseTick.
    private boolean wetTick;
    private boolean prevSprint;
    private boolean prevSprintUncertain = true;
    private boolean curSprintBase;
    /** Some strict hypothesis within the threshold ended swimming / not swimming, eye wet / dry. */
    private boolean fitSwimTrue;
    private boolean fitSwimFalse;
    private boolean fitEyeTrue;
    private boolean fitEyeFalse;
    private boolean trackFits;
    /** This tick's fitting end states were collected (fluid ticks, sneak-edge ticks). */
    private boolean altScan;
    /**
     * Fluid ticks often have equally good hypotheses that end with different velocities (pressing
     * into a wall triggers the 0.3 jump out of water or lava, not pressing does not; the position
     * is the same). The first two distinct fitting end states are kept; if the best one fails next
     * tick, the other one is tried.
     */
    private static final int MAX_ALTS = 18;
    /** Hypotheses the start-state alternatives of one tick may spend (a full fluid search is ~1-3k). */
    private static final int ALT_HYPOTHESIS_BUDGET = 12_000;
    private final int[] fitAltClass = new int[3];
    /** Fit an end state must reach to be kept as an alternative (vanilla 1e-9, prismarine ~1e-5). */
    private static final double ALT_FIT = 2.0E-4;
    private final SimState[] fitAlts = newStates(MAX_ALTS);
    private int fitAltCount;
    /**
     * Fitting end states kept for the next tick (0.11.0: up to eight instead of two; sneaking on
     * a scaffolding bridge cuts every input's movement to zero, so all nine key combinations fit
     * and leave different velocities).
     */
    private boolean velAlternative;
    private final double[] velAltVx = new double[MAX_ALTS];
    private final double[] velAltVy = new double[MAX_ALTS];
    private final double[] velAltVz = new double[MAX_ALTS];
    private final boolean[] velAltGrounds = new boolean[MAX_ALTS];
    private int velAltCount;

    private static SimState[] newStates(int n) {
        SimState[] a = new SimState[n];
        for (int i = 0; i < n; i++) {
            a[i] = new SimState();
        }
        return a;
    }

    // Riptide (0.10.0): the boost is a hypothesis in the tick of a riptide release.
    private boolean riptideNow;
    private boolean riptideAllowed;
    private boolean bestRiptide;
    /** The start-of-tick box touched water last tick (the client's touchingWater at the release). */
    private boolean prevWet;

    /**
     * Crawl (0.10.0): {@code updatePlayerPose} forces the swimming pose (0.6 high) where even a crouch
     * does not fit; out of water that is crawling, which slows like sneaking. Forced in both world
     * views, possible in one of them, or not at all.
     */
    private static final int CRAWL_NONE = 0;
    private static final int CRAWL_FORCED = 1;
    private static final int CRAWL_EITHER = 2;
    private int crawlMode;
    private boolean crawlNow;
    /** Walking in the fall-flying pose a glide left (0.6 box, slowed like a crawl; 0.15.0). */
    private boolean glidePoseSlow;
    private boolean bestCrawl;

    // Per-tick environment around the start position.
    private int crouchMode;
    /** Stuck modes (CollisionSpace.STUCK_*) possible for the standing [0] and crouching [1] box. */
    private final int[][] stuckModes = new int[2][6];
    /** Stuck modes (standing, crouching box) at the position a teleport took the player from. */
    private final int[] carriedStuck = new int[2];
    private boolean carryStuck;
    private final int[] stuckCount = new int[2];
    private boolean anyStuck;

    /** Vanilla LocalPlayer.sendPosition: a position is sent once it moved more than 2e-4. */
    static final double NO_POSITION_EPSILON = 2.0E-4;

    public PredictionEngine(double threshold) {
        this.threshold = threshold;
    }

    public void setPushTolerance(double tolerance) {
        this.pushTolerance = tolerance;
    }

    /** Also accept pre-1.21 collision rules (ViaVersion legacy clients, prismarine-based clients). */
    public void setLegacyCollision(boolean enabled) {
        this.legacyCollision = enabled;
    }

    public SimState state() {
        return state;
    }

    public boolean initialised() {
        return initialised;
    }

    /** Forget everything (respawn, world change): the next packet re-initialises. */
    public void reset() {
        initialised = false;
    }

    public PredictionResult process(PredictionContext c) {
        PredictionResult r = result;
        r.clear();
        pushVX = 0.0;
        pushVZ = 0.0;
        r.threshold = threshold;
        r.reportedOnGround = c.onGround;
        r.actualX = c.positionChanged ? c.x - state.x : 0.0;
        r.actualY = c.positionChanged ? c.y - state.y : 0.0;
        r.actualZ = c.positionChanged ? c.z - state.z : 0.0;
        // 0.13.0: the player's own scale attribute is simulated (every box and eye height scales);
        // only the ticks of a change still in flight (old and new scale both possible) are exempt.
        boolean scaleInFlight = false;
        double scale = c.versionCount > 0 ? c.versions[0].scale : 1.0;
        for (int i = 1; i < c.versionCount; i++) {
            scaleInFlight |= c.versions[i].scale != scale;
        }
        // The client applies a new scale to its box one tick late: LivingEntity.tick runs aiStep (the
        // move) before refreshDirtyAttributes (which calls refreshDimensions), so the first tick after
        // the attribute packet still moves with the old box. That tick is exempt too (a real client
        // shrunk from 1.6x to 0.6x hit a wall its old box reached, round 14).
        if (!scaleInFlight && !Double.isNaN(lastScale) && scale != lastScale) {
            scaleInFlight = true;
        }
        lastScale = scale; // versions[0] is the confirmed version
        sim.setScale(scale);

        if (!initialised) {
            if (c.positionChanged) {
                // A grounded client rests with one tick of gravity in its velocity.
                anchor(c, 0.0, c.onGround ? -0.08 * (double) 0.98F : 0.0, 0.0);
                initialised = true;
                grace = GRACE_TICKS;
            }
            r.exemptReason = "init";
            return r;
        }
        if (c.teleport) {
            // The answer to a teleport carries the teleport position and onGround=false, but the
            // client's own onGround is untouched by the teleport (it only zeroes velocity on
            // absolute axes), so its next tick still uses the old ground state. Real clients show
            // it: a sprinting player keeps ground acceleration, and that tick's zero vertical
            // movement then leaves it airborne for one tick of air friction.
            boolean wasOnGround = state.onGround;
            // The stuck multiplier the last tick before the teleport left (cobweb, berry bush,
            // powder snow) is only consumed by the next move: it carries over the teleport
            // (0.11.0; a real client teleported out of powder snow moved 0.9x and stopped dead).
            double hw0 = sim.halfWidth();
            carriedStuck[0] = early.size() >= 0 && early.table() != null
                    ? early.stuckAt(state.x - hw0, state.y, state.z - hw0, state.x + hw0, state.y + sim.heightStanding(),
                    state.z + hw0, 1.0E-7) : CollisionSpace.STUCK_NONE;
            carriedStuck[1] = early.table() != null
                    ? early.stuckAt(state.x - hw0, state.y, state.z - hw0, state.x + hw0, state.y + sim.heightCrouching(),
                    state.z + hw0, 1.0E-7) : CollisionSpace.STUCK_NONE;
            carryStuck = carriedStuck[0] != CollisionSpace.STUCK_NONE || carriedStuck[1] != CollisionSpace.STUCK_NONE;
            anchor(c, (c.teleportRelative & 1) != 0 ? state.vx : 0.0, (c.teleportRelative & 2) != 0 ? state.vy : 0.0,
                    (c.teleportRelative & 4) != 0 ? state.vz : 0.0);
            state.onGround = wasOnGround;
            groundAlternative = true;
            climbAlternative = false;
            grace = GRACE_TICKS;
            r.exemptReason = "teleport";
            return r;
        }
        if (c.exempt) {
            resync(c);
            r.exemptReason = c.exemptReason;
            return r;
        }
        if (scaleInFlight) {
            resync(c);
            r.exemptReason = "scale-change";
            return r;
        }

        // ---- gather the world around the player once for every hypothesis ----
        sim.clearFluidCache();
        sim.setFluidPhysics(c.fluidPhysics);
        sim.setModern(c.modern);
        wetTick = false;
        double maxH = Math.max(Math.abs(state.vx), Math.abs(state.vz));
        double minVy = state.vy;
        double maxVy = state.vy;
        for (int i = 0; i < c.velocityCount; i++) {
            double vx = c.velX[i] + (c.velMode[i] == PredictionContext.VELOCITY_ADD ? state.vx : 0.0);
            double vz = c.velZ[i] + (c.velMode[i] == PredictionContext.VELOCITY_ADD ? state.vz : 0.0);
            double vy = c.velY[i] + (c.velMode[i] == PredictionContext.VELOCITY_ADD ? state.vy : 0.0);
            maxH = Math.max(maxH, Math.max(Math.abs(vx), Math.abs(vz)));
            minVy = Math.min(minVy, vy);
            maxVy = Math.max(maxVy, vy);
        }
        if (c.riptideStrength > 0.0F) {
            // The boost (up to the strength in any direction) and the 1.2-block lift on the ground.
            maxH += c.riptideStrength;
            minVy -= c.riptideStrength;
            maxVy += c.riptideStrength + 1.2;
        }
        double h = sim.heightStanding();
        double grow = maxH + 0.75;
        double minX = state.x - sim.halfWidth() - grow;
        double maxX = state.x + sim.halfWidth() + grow;
        double minZ = state.z - sim.halfWidth() - grow;
        double maxZ = state.z + sim.halfWidth() + grow;
        double minY = state.y - Math.max(0.0, -minVy) - 0.8;
        double maxY = state.y + h + Math.max(0.0, maxVy) + 1.2;
        double touch = maxH + 0.4;
        double tMinX = state.x - sim.halfWidth() - touch;
        double tMaxX = state.x + sim.halfWidth() + touch;
        double tMinZ = state.z - sim.halfWidth() - touch;
        double tMaxZ = state.z + sim.halfWidth() + touch;
        double tMinY = state.y - Math.max(0.0, -minVy) - 0.1;
        double tMaxY = state.y + h + Math.max(0.0, maxVy) + 0.1;
        early.gather(c.world, c.table, false, minX, minY, minZ, maxX, maxY, maxZ, tMinX, tMinY, tMinZ, tMaxX, tMaxY, tMaxZ);
        boolean twoViews = c.world.uncertainIn((int) Math.floor(minX), (int) Math.floor(minY) - 1, (int) Math.floor(minZ),
                (int) Math.floor(maxX), (int) Math.floor(maxY), (int) Math.floor(maxZ));
        if (twoViews) {
            late.gather(c.world, c.table, true, minX, minY, minZ, maxX, maxY, maxZ, tMinX, tMinY, tMinZ, tMaxX, tMaxY, tMaxZ);
        }
        // 0.12.0: boats and shulkers block movement like blocks (Entity.collide gathers entity
        // collisions too). Before 0.12.0 they were not modelled at all.
        if (c.solidCount > 0) {
            early.addEntityBoxes(c.solidBoxes, c.solidCount);
            if (twoViews) {
                late.addEntityBoxes(c.solidBoxes, c.solidCount);
            }
        }

        int env = early.envFlags | (twoViews ? late.envFlags : 0);
        if (early.unloaded || (twoViews && late.unloaded)) {
            resync(c);
            r.exemptReason = "unloaded";
            return r;
        }
        if (early.lidMoving || (twoViews && late.lidMoving)) {
            // A shulker box whose lid the client may be moving: its box grows by up to half a block
            // and pushes entities as it opens (0.12.0; every shulker box was exempt before).
            resync(c);
            r.exemptReason = "shulker-lid";
            return r;
        }
        for (int i = 0, o = 0; i < c.unsettledCount; i++, o += 6) {
            double[] u = c.unsettledBoxes;
            // Within reach of this tick's move (the touch region), or of a boat's 0.2-block push.
            if (u[o] - 0.25 <= tMaxX && u[o + 3] + 0.25 >= tMinX && u[o + 1] <= tMaxY && u[o + 4] >= tMinY
                    && u[o + 2] - 0.25 <= tMaxZ && u[o + 5] + 0.25 >= tMinZ) {
                // A moving boat or a peeking shulker that may touch the player this tick.
                resync(c);
                r.exemptReason = "solid-entity";
                return r;
            }
        }
        if ((env & UNSUPPORTED) != 0) {
            resync(c);
            r.exemptReason = environmentName(env);
            return r;
        }
        double hw = sim.halfWidth();
        double sx = state.x;
        double sy = state.y;
        double sz = state.z;
        if ((env & (BlockTable.WATER | BlockTable.LAVA)) != 0) {
            // Fluid physics apply when the start-of-tick box (baseTick) touches a fluid surface.
            boolean wet = early.inFluid(sx - hw, sy, sz - hw, sx + hw, sy + sim.heightStanding(), sz + hw)
                    || (twoViews && late.inFluid(sx - hw, sy, sz - hw, sx + hw, sy + sim.heightStanding(), sz + hw));
            if (wet && (!c.fluidPhysics || c.glideMode != PredictionContext.GLIDE_NONE)) {
                resync(c);
                r.exemptReason = "fluid";
                return r;
            }
            wetTick = wet;
            if (!wet) {
                r.overFluid = early.fluidBelow(sx - hw, sz - hw, sx + hw, sz + hw, sy, 1.2);
            }
        }

        // Pose: updatePlayerPose at the end of last tick forces a crouch under a low ceiling and a
        // crawl (swimming pose) where even a crouch does not fit. Its collision context (0.11.0:
        // scaffolding, powder snow) is the player at the end of last tick.
        poseContext(c, twoViews);
        boolean standFree = fits(early, sx, sy, sz, sim.heightStanding());
        boolean standFreeLate = !twoViews || fits(late, sx, sy, sz, sim.heightStanding());
        r.glide = c.glideMode != PredictionContext.GLIDE_NONE;
        crawlMode = CRAWL_NONE;
        if (c.glideBoxPossible && !(standFree && standFreeLate)) {
            // Fall-flying pose (0.6 high) under a low ceiling: no standing/crouching pose to force.
            crouchMode = CROUCH_NORMAL;
        } else if (standFree && standFreeLate) {
            crouchMode = CROUCH_NORMAL;
        } else {
            boolean crouchEarly = fits(early, sx, sy, sz, sim.heightCrouching());
            boolean crouchLate = !twoViews ? crouchEarly : fits(late, sx, sy, sz, sim.heightCrouching());
            crouchMode = standFree || standFreeLate ? CROUCH_EITHER : CROUCH_FORCED;
            if (!crouchEarly && !crouchLate && !(state.swimming && !state.swimUnknown)
                    && !fits(early, sx, sy, sz, sim.heightLow())
                    && (!twoViews || !fits(late, sx, sy, sz, sim.heightLow()))) {
                // Not even the swimming pose fits: the box starts inside blocks, which a
                // consistent world never shows (the client has not loaded those blocks yet, after
                // a join or teleport). Exempt as 0.9.0 did; a real crawl always has room for 0.6.
                // Except (0.11.0) inside a scaffolding or powder snow box the player's own context
                // created (the bottom slab of hanging scaffolding while passing up through it, a
                // top within 1e-5 of the feet): collisions ignore a box the player already
                // overlaps, and updatePlayerPose keeps the pose when none fits.
                if ((early.contextBlocks() || twoViews && late.contextBlocks())
                        && fitsIgnoringContext(early, sx, sy, sz, sim.heightLow())
                        && (!twoViews || fitsIgnoringContext(late, sx, sy, sz, sim.heightLow()))) {
                    crouchMode = CROUCH_EITHER;
                    crawlMode = CRAWL_EITHER;
                } else {
                    resync(c);
                    r.exemptReason = "embedded";
                    return r;
                }
            } else if (!crouchEarly || !crouchLate) {
                // Not even a crouch fits: the swimming pose (crawling). Since 0.10.0 simulated (0.6
                // box, crawl slowdown) rather than exempted: a plugin that forces the pose with a
                // client-side barrier over the head (GSit's /crawl) made every tick of it exempt.
                // (No crouch fit means no standing fit either: the standing box contains it.)
                crawlMode = !crouchEarly && !crouchLate ? CRAWL_FORCED : CRAWL_EITHER;
                if (crawlMode == CRAWL_FORCED) {
                    crouchMode = CROUCH_NORMAL;
                }
            }
        }
        // Stuck multiplier left by last tick's checkInsideBlocks (cobweb / berry bush / powder snow).
        anyStuck = false;
        boolean carried = carryStuck;
        carryStuck = false;
        for (int hc = 0; hc < 2; hc++) {
            stuckCount[hc] = 0;
            double bh = hc == 0 ? sim.heightStanding() : sim.heightCrouching();
            if (carried) {
                // First tick after a teleport: the multiplier from before it, or none.
                stuckModes[hc][stuckCount[hc]++] = CollisionSpace.STUCK_NONE;
                addStuck(hc, carriedStuck[hc]);
            }
            if ((env & (BlockTable.STUCK | BlockTable.POWDER_SNOW)) == 0) {
                if (!carried) {
                    stuckModes[hc][stuckCount[hc]++] = CollisionSpace.STUCK_NONE;
                }
                continue;
            }
            for (int v = 0; v < (twoViews ? 2 : 1); v++) {
                CollisionSpace cs = v == 0 ? early : late;
                // Vanilla (1e-7) and pre-1.13 / prismarine (0.001) contact tolerances.
                addStuck(hc, cs.stuckAt(sx - hw, sy, sz - hw, sx + hw, sy + bh, sz + hw, 1.0E-7));
                addStuck(hc, cs.stuckAt(sx - hw, sy, sz - hw, sx + hw, sy + bh, sz + hw, 0.001));
                if (c.modern) {
                    // 1.21.2+ Entity.tickBlockCollision shrinks the box by 1e-5F.
                    addStuck(hc, cs.stuckAt(sx - hw, sy, sz - hw, sx + hw, sy + bh, sz + hw, (double) 1.0E-5F));
                }
            }
        }
        r.stuck = anyStuck;
        // 0.12.0: trapdoor ladders are simulated (Simulator#onClimbable); every tick with a trapdoor
        // and a climbable block near the player was exempt before.
        for (int i = 0; i < c.versionCount; i++) {
            PhysicsParams p = c.versions[i];
            if (p.flying || p.gameMode == 1 || p.gameMode == 3) {
                resync(c);
                r.exemptReason = p.flying ? "flying" : "gamemode";
                return r;
            }
        }

        // ---- strict search, then targeted relaxations ----
        relaxSlowdown = false;
        relaxUseItem = false;
        relaxOmni = false;
        relaxAirJump = false;
        relaxVelocity = false;
        relaxStuck = false;
        fitSwimTrue = fitSwimFalse = fitEyeTrue = fitEyeFalse = false;
        fitAltCount = 0;
        java.util.Arrays.fill(fitAltClass, 0);
        // Only fluid ticks have hidden swim state worth tracking (and pay for the full search).
        // Also in the grace ticks after a teleport or re-anchor (0.11.0): a still first tick is
        // explained both by a zero velocity in the air and by resting on the ground, which part
        // ways on the next tick (a real client teleported onto scaffolding with jump held).
        trackFits = wetTick || grace > 0;
        // Riptide boosts only apply touching water (the client's touchingWater: this tick's start
        // box, or last tick's) or rained on (TridentItem.releaseUsing checks isTouchingWaterOrRain).
        riptideAllowed = c.riptideStrength > 0.0F && (c.riptideRain || wetTick || prevWet);
        double strict = search(c, twoViews);
        altScan = wetTick || grace > 0;
        if (!wetTick && strict <= threshold && best.backedOff) {
            // A sneak edge cut the movement: inputs that differ only in what was cut all fit, but
            // leave different velocities. Search again keeping every fitting end state.
            trackFits = true;
            altScan = true;
            fitAltCount = 0;
            java.util.Arrays.fill(fitAltClass, 0);
            strict = search(c, twoViews);
        }
        if (strict > threshold && groundAlternative) {
            state.onGround = !state.onGround;
            if (!retainAlternative(c, twoViews, strict)) {
                state.onGround = !state.onGround;
            } else {
                strict = bestOffset;
                r.startAlternative = "ground";
            }
        }
        if (strict > threshold && climbAlternative) {
            double vy = state.vy;
            state.vy = climbAlternativeVy;
            if (!retainAlternative(c, twoViews, strict)) {
                state.vy = vy;
            } else {
                strict = bestOffset;
                r.startAlternative = "climb";
            }
        }
        if (strict > threshold && velAlternative) {
            double vx = state.vx;
            double vy = state.vy;
            double vz = state.vz;
            boolean g = state.onGround;
            boolean kept = false;
            // Budgeted: a client that alternates fitting and failing ticks in water must not make
            // every failing tick cost eighteen extra searches.
            int budget = hypotheses + ALT_HYPOTHESIS_BUDGET;
            for (int ai = 0; ai < velAltCount && strict > threshold && hypotheses < budget; ai++) {
                state.vx = velAltVx[ai];
                state.vy = velAltVy[ai];
                state.vz = velAltVz[ai];
                state.onGround = velAltGrounds[ai];
                if (retainAlternative(c, twoViews, strict)) {
                    strict = bestOffset;
                    r.startAlternative = "fluid";
                    kept = true;
                    vx = state.vx;
                    vy = state.vy;
                    vz = state.vz;
                    g = state.onGround;
                }
            }
            state.vx = vx;
            state.vy = vy;
            state.vz = vz;
            state.onGround = g;
            if (kept) {
                strict = bestOffset;
            }
        }
        if (strict > threshold && c.riptideBouncePossible) {
            // LivingEntity.tickRiptide after last tick's move: a spin attack that touched a living
            // entity attacks it (Player.attack: a sprint-hit or knockback weapon first slows the
            // attacker to 0.6x horizontally, as real clients show with their STOP_SPRINTING), then
            // multiplies the velocity by -0.2. Pushes come after (the push pass).
            double vx = state.vx;
            double vy = state.vy;
            double vz = state.vz;
            // Both variants (with the sprint-hit slowdown and without it), keeping the better one.
            double keptSlow = 0.0;
            for (int k = 0; k < 2; k++) {
                double slow = k == 0 ? 0.6 : 1.0;
                state.vx = vx * slow * -0.2;
                state.vy = vy * -0.2;
                state.vz = vz * slow * -0.2;
                if (retainAlternative(c, twoViews, strict)) {
                    strict = bestOffset;
                    keptSlow = slow;
                    r.startAlternative = "riptide-hit";
                }
            }
            if (keptSlow == 0.0) {
                state.vx = vx;
                state.vy = vy;
                state.vz = vz;
            } else {
                state.vx = vx * keptSlow * -0.2;
                state.vy = vy * -0.2;
                state.vz = vz * keptSlow * -0.2;
            }
        }
        velAlternative = false;
        r.startOnGround = state.onGround;
        groundAlternative = false;
        boolean startOnGround = state.onGround;
        double strictNoInput = bestNoInput;
        boolean usedLegacy = false;
        if (strict > threshold && legacyCollision && (best.horizontalCollision || best.stepped || collided(c))) {
            // The pre-1.21 collision rules are a legitimate alternative; take them if they fit better.
            strictBest.copyFrom(best);
            strictInput.copyFrom(bestInput);
            int v0 = bestVelocity;
            boolean k0 = bestSkipped;
            CollisionSpace s0 = bestSpace;
            boolean g0 = bestGlide;
            int b0 = bestBoosts;
            sim.setLegacyCollision(true);
            double legacy = search(c, twoViews);
            sim.setLegacyCollision(false);
            if (legacy < strict) {
                usedLegacy = true;
                strict = legacy;
                strictNoInput = Math.min(strictNoInput, bestNoInput);
            } else {
                best.copyFrom(strictBest);
                bestInput.copyFrom(strictInput);
                bestVelocity = v0;
                bestSkipped = k0;
                bestSpace = s0;
                bestGlide = g0;
                bestBoosts = b0;
                bestOffset = strict;
            }
        }
        r.pushPossible = c.pushPossible;
        r.pushers = c.pushers;
        double pushSlack = 0.0;
        if (c.positionChanged && strict > threshold && c.pushCount > 0) {
            // Entity push (vanilla Entity.push): retry the whole search with each candidate push in
            // the start velocity, so input choice, friction and collisions see it exactly. A push
            // only ever points away from the other player's centre and is at most ~0.07 per
            // application, so speed added along the look direction near players stays visible.
            strictBest.copyFrom(best);
            strictInput.copyFrom(bestInput);
            int v0 = bestVelocity;
            boolean k0 = bestSkipped;
            CollisionSpace s0 = bestSpace;
            boolean g0 = bestGlide;
            int b0 = bestBoosts;
            double n0 = strictNoInput;
            double found = strict;
            int foundIndex = -1;
            int fv = v0;
            boolean fk = k0;
            CollisionSpace fs = s0;
            boolean fg = g0;
            int fb = b0;
            for (int pi = 0; pi < c.pushCount && found > 1.0E-6; pi++) {
                pushVX = c.pushX[pi];
                pushVZ = c.pushZ[pi];
                double off = search(c, twoViews);
                if (off < found) {
                    found = off;
                    foundIndex = pi;
                    pushBest.copyFrom(best);
                    pushInput.copyFrom(bestInput);
                    fv = bestVelocity;
                    fk = bestSkipped;
                    fs = bestSpace;
                    fg = bestGlide;
                    fb = bestBoosts;
                    strictNoInput = Math.min(strictNoInput, bestNoInput);
                }
            }
            boolean crowd = false;
            double crowdX = 0.0;
            double crowdZ = 0.0;
            if (found > threshold && c.pushers >= 2) {
                // A crowd whose rendered positions are uncertain: take the push this movement needs
                // (what the best hypothesis used plus what it leaves unexplained), clamped to the
                // bounds of the summed pushes, and search again; a few rounds let the input settle.
                double bx = foundIndex >= 0 ? c.pushX[foundIndex] : 0.0;
                double bz = foundIndex >= 0 ? c.pushZ[foundIndex] : 0.0;
                double rx = (foundIndex >= 0 ? pushBest : strictBest).x;
                double rz = (foundIndex >= 0 ? pushBest : strictBest).z;
                for (int round = 0; round < 3 && found > threshold; round++) {
                    pushVX = Math.max(c.crowdMinX, Math.min(c.crowdMaxX, bx + (c.x - rx)));
                    pushVZ = Math.max(c.crowdMinZ, Math.min(c.crowdMaxZ, bz + (c.z - rz)));
                    double off = search(c, twoViews);
                    if (off >= found) {
                        break;
                    }
                    found = off;
                    crowd = true;
                    crowdX = bx = pushVX;
                    crowdZ = bz = pushVZ;
                    rx = best.x;
                    rz = best.z;
                    pushBest.copyFrom(best);
                    pushInput.copyFrom(bestInput);
                    fv = bestVelocity;
                    fk = bestSkipped;
                    fs = bestSpace;
                    fg = bestGlide;
                    fb = bestBoosts;
                    strictNoInput = Math.min(strictNoInput, bestNoInput);
                }
                pushVX = crowdX;
                pushVZ = crowdZ;
            }
            if (crowd) {
                best.copyFrom(pushBest);
                bestInput.copyFrom(pushInput);
                bestVelocity = fv;
                bestSkipped = fk;
                bestSpace = fs;
                bestGlide = fg;
                bestBoosts = fb;
                bestOffset = found;
                strict = found;
                pushSlack = pushTolerance * c.pushers;
                r.pushUsed = Math.hypot(pushVX, pushVZ);
            } else if (foundIndex >= 0) {
                pushVX = c.pushX[foundIndex];
                pushVZ = c.pushZ[foundIndex];
                best.copyFrom(pushBest);
                bestInput.copyFrom(pushInput);
                bestVelocity = fv;
                bestSkipped = fk;
                bestSpace = fs;
                bestGlide = fg;
                bestBoosts = fb;
                bestOffset = found;
                strict = found;
                pushSlack = pushTolerance;
                r.pushUsed = Math.hypot(pushVX, pushVZ);
            } else {
                pushVX = 0.0;
                pushVZ = 0.0;
                best.copyFrom(strictBest);
                bestInput.copyFrom(strictInput);
                bestVelocity = v0;
                bestSkipped = k0;
                bestSpace = s0;
                bestGlide = g0;
                bestBoosts = b0;
                bestOffset = strict;
                strictNoInput = n0;
            }
        }
        double limit = threshold + pushSlack + (c.skippedTicksPossible ? 2.0E-4 : 0.0);
        r.threshold = threshold + pushSlack;
        trackFits = false;

        boolean relaxedFits = false;
        if (c.positionChanged && strict > limit) {
            // Keep the strict best as the reported prediction; relaxations only name the cause
            // (and, when one fits, give the exact state to continue from).
            strictBest.copyFrom(best);
            strictInput.copyFrom(bestInput);
            int strictVel = bestVelocity;
            boolean strictSkip = bestSkipped;
            CollisionSpace strictSpace = bestSpace;
            boolean strictGlide = bestGlide;
            int strictBoosts = bestBoosts;

            PredictionResult.Relaxation found = PredictionResult.Relaxation.NONE;
            double relaxed = Double.NaN;
            if (c.attackSlowdownMin > 0) {
                relaxSlowdown = true;
                relaxed = search(c, twoViews);
                relaxSlowdown = false;
                if (relaxed <= limit) {
                    found = PredictionResult.Relaxation.KEEP_SPRINT;
                }
            }
            if (found == PredictionResult.Relaxation.NONE && c.useItemCertain) {
                relaxUseItem = true;
                relaxed = search(c, twoViews);
                relaxUseItem = false;
                if (relaxed <= limit) {
                    found = PredictionResult.Relaxation.NO_SLOW;
                }
            }
            if (found == PredictionResult.Relaxation.NONE && c.velocityMandatory) {
                relaxVelocity = true;
                relaxed = search(c, twoViews);
                relaxVelocity = false;
                if (relaxed <= limit) {
                    found = PredictionResult.Relaxation.IGNORED_VELOCITY;
                }
            }
            if (found == PredictionResult.Relaxation.NONE && c.sprinting) {
                relaxOmni = true;
                relaxed = search(c, twoViews);
                relaxOmni = false;
                if (relaxed <= limit) {
                    found = PredictionResult.Relaxation.OMNI_SPRINT;
                }
            }
            if (found == PredictionResult.Relaxation.NONE && anyStuck) {
                relaxStuck = true;
                relaxed = search(c, twoViews);
                relaxStuck = false;
                if (relaxed <= limit) {
                    found = PredictionResult.Relaxation.NO_WEB;
                }
            }
            if (found == PredictionResult.Relaxation.NONE && !state.onGround && r.actualY > 0.0) {
                relaxAirJump = true;
                relaxed = search(c, twoViews);
                relaxAirJump = false;
                if (relaxed <= limit) {
                    found = PredictionResult.Relaxation.AIR_JUMP;
                }
            }
            r.relaxation = found;
            r.relaxedOffset = relaxed;
            if (found != PredictionResult.Relaxation.NONE) {
                relaxedFits = true;
                relaxedBest.copyFrom(best);
            }
            best.copyFrom(strictBest);
            bestInput.copyFrom(strictInput);
            bestVelocity = strictVel;
            bestSkipped = strictSkip;
            bestSpace = strictSpace;
            bestGlide = strictGlide;
            bestBoosts = strictBoosts;
            bestOffset = strict;
        }

        r.hypotheses = hypotheses;
        r.noInputOffset = strictNoInput;
        r.startVx = state.vx;
        r.startVy = state.vy;
        r.startVz = state.vz;
        r.velocityOptions = c.velocityCount;
        r.attackMin = c.attackSlowdownMin;
        r.attackMax = c.attackSlowdownMax;
        r.sprintUncertain = c.sprintUncertain;
        r.horizontalCollision = best.horizontalCollision;
        r.legacyCollision = usedLegacy;
        r.input.copyFrom(bestInput);
        r.velocityUsed = bestVelocity;
        r.usedSkippedTick = bestSkipped;
        r.predictedOnGround = best.onGround;
        r.glideUsed = bestGlide;
        r.boostsUsed = bestBoosts;
        r.bounced = best.bounced;
        r.climbing = best.climbing;
        r.stepped = best.stepped;
        r.predictedX = best.x - state.x;
        r.predictedY = best.y - state.y;
        r.predictedZ = best.z - state.z;
        r.fluid = best.inFluid;
        r.swimming = best.swimming;
        r.riptideUsed = bestInput.riptide;
        r.crawl = bestInput.crawl;
        prevWet = wetTick;
        if (debugFluidCells && !wetTick && bestOffset > threshold && bestSpace != null && bestSpace.contextBlocks()) {
            // 0.11.0 debugging: the boxes around the player (context boxes marked) for a failed tick.
            bestSpace.context(c.y - r.actualY, bestInput.shiftDown, state.fallDistance, bestInput.powderWalk);
            r.fluidCells = bestSpace.debugBoxes(state.x - 1.0, state.y - 1.0, state.z - 1.0, state.x + 1.0, state.y + 2.5, state.z + 1.0);
        }
        if (debugFluidCells && wetTick) {
            double dh = state.swimming ? sim.heightLow() : sim.heightStanding();
            r.fluidCells = early.debugFluidCells(state.x - sim.halfWidth(), state.y, state.z - sim.halfWidth(),
                    state.x + sim.halfWidth(), state.y + dh, state.z + sim.halfWidth());
        }
        if (altScan && bestOffset <= threshold) {
            velAltCount = 0;
            for (int ai = 0; ai < fitAltCount; ai++) {
                SimState alt = fitAlts[ai];
                if (velocityDiffers(alt, best)) {
                    velAltVx[velAltCount] = alt.vx;
                    velAltVy[velAltCount] = alt.vy;
                    velAltVz[velAltCount] = alt.vz;
                    velAltGrounds[velAltCount] = alt.onGround;
                    velAltCount++;
                }
            }
            velAlternative = velAltCount > 0;
        }
        if (wetTick) {
            // Hidden state for the next tick: certain only if every fitting hypothesis agrees.
            boolean anyFit = fitSwimTrue || fitSwimFalse;
            boolean nextSwimUnknown = !anyFit || (fitSwimTrue && fitSwimFalse);
            boolean nextEyeUnknown = !anyFit || (fitEyeTrue && fitEyeFalse);
            best.swimUnknown = nextSwimUnknown;
            best.eyeUnknown = nextEyeUnknown;
            if (anyFit && !nextSwimUnknown) {
                best.swimming = fitSwimTrue;
            }
            if (anyFit && !nextEyeUnknown) {
                best.eyeWater = fitEyeTrue;
            }
        } else {
            // Out of fluids both are false (the eye cannot be wet without the box touching water).
            best.swimUnknown = false;
            best.eyeUnknown = false;
        }
        prevSprintUncertain = c.sprintUncertain;
        prevSprint = c.sprinting;

        if (!c.positionChanged) {
            // Rotation / ground-only packet: vanilla's sendPosition omits the position only when
            // the player is within 2e-4 of the last position it sent. The search aimed at that
            // known position, so the best hypothesis' offset is how far the stillest legal tick
            // moves; beyond 2e-4 (+ tolerance) the packet is a lie (cancelled movement, NoFall
            // landing with a status packet). Advance velocity but keep the known position.
            if (grace == 0) {
                r.noPositionOffset = Math.max(0.0, bestOffset - NO_POSITION_EPSILON);
                r.offsetX = state.x - best.x;
                r.offsetY = state.y - best.y;
                r.offsetZ = state.z - best.z;
            }
            double ox = state.x;
            double oy = state.y;
            double oz = state.z;
            state.copyFrom(best);
            state.x = ox;
            state.y = oy;
            state.z = oz;
            r.exemptReason = "no-position";
            return r;
        }

        r.offsetX = c.x - best.x;
        r.offsetY = c.y - best.y;
        r.offsetZ = c.z - best.z;
        r.offset = bestOffset;
        r.predicted = grace == 0;
        r.groundReliable = grace == 0;
        if (r.predicted) {
            r.exemptReason = null;
        } else {
            r.exemptReason = "grace";
            grace--;
        }

        // Held jump is invisible in a tick that ends inside a climbable while airborne: the
        // movement is the same, only the climb set at the end differs. On the ground too (0.11.0):
        // a jump held during the 10-tick jump delay (noJumpDelay) does not jump but still sets the
        // climb (a real client walking into scaffolding with jump held climbed the next tick).
        climbAlternative = bestOffset <= limit && (best.climbableAfter || best.powderClimbAfter)
                && !bestInput.jump && !best.horizontalCollision && c.versionCount > 0
                && c.versions[0].levitation <= 0;
        if (climbAlternative) {
            climbAlternativeVy = (0.2 - c.versions[0].gravity) * (double) 0.98F;
        }
        if (bestOffset <= limit) {
            boolean carry = pushSlack > 0.0 && bestOffset > 1.0E-6;
            double ex = c.x - best.x;
            double ey = c.y - best.y;
            double ez = c.z - best.z;
            state.copyFrom(best);
            state.x = c.x;
            state.y = c.y;
            state.z = c.z;
            if (carry) {
                // A push explained the tick only approximately (where the client rendered the other
                // player is uncertain): the remainder is the better estimate of the real push.
                carryResidual(ex, ey, ez);
            }
        } else if (relaxedFits) {
            state.copyFrom(relaxedBest);
            state.x = c.x;
            state.y = c.y;
            state.z = c.z;
        } else {
            commitMismatch(c, bestSpace != null ? bestSpace : early);
        }
        return r;
    }

    /**
     * Searches again from the (already altered) start state. Keeps the result if it explains the
     * movement better than {@code previous}; otherwise restores the previous best and returns false.
     */
    private boolean retainAlternative(PredictionContext c, boolean twoViews, double previous) {
        altBest.copyFrom(best);
        altInput.copyFrom(bestInput);
        int v0 = bestVelocity;
        boolean k0 = bestSkipped;
        CollisionSpace s0 = bestSpace;
        boolean g0 = bestGlide;
        int b0 = bestBoosts;
        double n0 = bestNoInput;
        int h0 = hypotheses;
        double alt = search(c, twoViews);
        hypotheses += h0;
        if (alt < previous) {
            return true;
        }
        best.copyFrom(altBest);
        bestInput.copyFrom(altInput);
        bestVelocity = v0;
        bestSkipped = k0;
        bestSpace = s0;
        bestGlide = g0;
        bestBoosts = b0;
        bestOffset = previous;
        bestNoInput = n0;
        return false;
    }

    /** Best-hypothesis search; fills best/bestInput/bestVelocity and returns the offset. */
    private boolean bestGroundMatch;
    /** Debugging: describe the water cells and their flows of every fluid tick (simulation trace). */
    public static volatile boolean debugFluidCells;

    private double search(PredictionContext c, boolean twoViews) {
        bestGroundMatch = false;
        bestOffset = Double.MAX_VALUE;
        bestNoInput = Double.MAX_VALUE;
        bestVelocity = -1;
        bestSkipped = false;
        bestSpace = early;
        bestGlide = false;
        bestBoosts = 0;
        hypotheses = 0;
        double tx = c.positionChanged ? c.x : state.x;
        double ty = c.positionChanged ? c.y : state.y;
        double tz = c.positionChanged ? c.z : state.z;
        if (c.glideMode != PredictionContext.GLIDE_NONE) {
            double g = Double.MAX_VALUE;
            for (int rp = 0; rp < (riptideAllowed ? 2 : 1) && g >= 1.0E-9; rp++) {
                // Riptide while gliding in rain is a vanilla boost too.
                riptideNow = rp == 1;
                g = Math.min(g, searchGlide(c, twoViews, tx, ty, tz));
            }
            riptideNow = false;
            if (g < 1.0E-9 || c.glideMode == PredictionContext.GLIDE_CERTAIN) {
                return g;
            }
        }
        boolean swim0 = state.swimming;
        boolean eye0 = state.eyeWater;
        // Hidden start state of a fluid tick: the swimming flag (and with it the 0.6 pose), the eye
        // submersion of the previous tick and the sprint flag at baseTick. Out of fluids only the
        // pose matters.
        boolean swimEither = wetTick && (state.swimUnknown || c.selfFlagsUncertain);
        int swimFrom = swimEither ? 0 : (swim0 ? 1 : 0);
        int swimTo = swimEither ? 1 : (swim0 ? 1 : 0);
        int eyeFrom = state.eyeUnknown && wetTick ? 0 : (eye0 ? 1 : 0);
        int eyeTo = state.eyeUnknown && wetTick ? 1 : (eye0 ? 1 : 0);
        boolean sprintBaseBoth = wetTick && (c.sprintUncertain || prevSprintUncertain || c.selfFlagsUncertain);
        try {
            for (int rp = 0; rp < (riptideAllowed ? 2 : 1); rp++) {
                // A riptide release: the boost is tried after the plain hypotheses (a client may
                // also release without the boost applying, e.g. at the edge of the rain).
                riptideNow = rp == 1;
                for (int sw = swimFrom; sw <= swimTo; sw++) {
                    state.swimming = sw == 1;
                    for (int ey = eyeFrom; ey <= eyeTo; ey++) {
                        state.eyeWater = ey == 1;
                        for (int sb = 0; sb < (sprintBaseBoth ? 2 : 1); sb++) {
                            curSprintBase = sprintBaseBoth ? sb == 1 : prevSprint;
                            // Pose boxes: the normal pose, a 0.6-high box that does not slow (fall
                            // flying, the spin attack), and crawling (0.6 high, slowed like sneaking).
                            boolean normalOpt = state.swimming || crawlMode != CRAWL_FORCED;
                            boolean lowOpt = !state.swimming && (c.glideBoxPossible || c.spinBoxPossible);
                            boolean crawlOpt = !state.swimming && crawlMode != CRAWL_NONE;
                            // 0.15.0: walking in the fall-flying pose left from a glide (the flag is
                            // off, the pose follows at the tick end) is crawling to vanilla:
                            // LivingEntity.isInSwimmingPose counts FALL_FLYING without the flag, so
                            // shouldSlowDown slows the input as sneaking does (and 1.21.2+ clients stop
                            // sprinting for it).
                            boolean glideLeftOpt = !state.swimming && c.glideBoxPossible;
                            for (int ho = 0; ho < 4; ho++) {
                                if ((ho == 0 && !normalOpt) || (ho == 1 && !lowOpt) || (ho == 2 && !crawlOpt)
                                        || (ho == 3 && !glideLeftOpt)) {
                                    continue;
                                }
                                heightOverride = state.swimming || ho >= 1 ? sim.heightLow() : 0.0;
                                crawlNow = ho == 2;
                                glidePoseSlow = ho == 3;
                                double off = searchNormal(c, twoViews, tx, ty, tz);
                                if (off < 1.0E-9 && !trackFits) {
                                    return off;
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            state.swimming = swim0;
            state.eyeWater = eye0;
            heightOverride = 0.0;
            crawlNow = false;
            glidePoseSlow = false;
            riptideNow = false;
        }
        return bestOffset;
    }

    /** Fall-flying hypotheses: no keys; velocity, server version, sprint-hits, rocket boosts, pose. */
    private double searchGlide(PredictionContext c, boolean twoViews, double tx, double ty, double tz) {
        int views = twoViews ? 2 : 1;
        int velStart = -1;
        for (int view = 0; view < views; view++) {
            CollisionSpace cs = view == 0 ? early : late;
            for (int vi = velStart; vi < velocityOptions(c); vi++) {
                if (vi == -1 && c.velocityMandatory && !relaxVelocity) {
                    continue;
                }
                for (int pv = 0; pv < c.versionCount; pv++) {
                    PhysicsParams p = c.versions[pv];
                    int slowLo = relaxSlowdown ? 0 : c.attackSlowdownMin;
                    for (int ai = slowLo; ai <= c.attackSlowdownMax; ai++) {
                        for (int bi = 0; bi <= c.boostsMax; bi++) {
                            for (int hi = 0; hi < 3; hi++) {
                                double h;
                                if (hi == 0) {
                                    if (!c.glideBoxPossible) {
                                        continue;
                                    }
                                    h = sim.heightLow();
                                } else {
                                    if (!c.normalBoxPossible) {
                                        continue;
                                    }
                                    boolean crouch = hi == 2;
                                    if (crouch != c.shiftPrevious && !c.shiftUncertain) {
                                        continue;
                                    }
                                    h = crouch ? sim.heightCrouching() : sim.heightStanding();
                                }
                                for (int ji = 0; ji < 2; ji++) {
                                    if (ji == 1 && !state.onGround) {
                                        continue;
                                    }
                                    input.forward = 0;
                                    input.strafe = 0;
                                    input.jump = ji == 1;
                                    input.sprint = c.sprinting;
                                    input.sprintModifier = c.modifiers[0];
                                    input.sneakSlow = false;
                                    input.shiftDown = false;
                                    input.useItem = false;
                                    input.attackSlowdowns = ai;
                                    input.yaw = c.yaw;
                                    input.crawl = false;
                                    input.riptide = riptideNow;
                                    input.powderWalk = c.powderWalk;
                                    input.frostAdd = 0.0;
                                    setStuck(input, CollisionSpace.STUCK_NONE, p);
                                    hypotheses++;
                                    trial.copyFrom(state);
                                    applyVelocity(c, p, vi);
                                    trial.vx += pushVX;
                                    trial.vz += pushVZ;
                                    if (riptideNow) {
                                        riptide(c, p, cs, h);
                                    }
                                    sim.glideTick(trial, input, p, cs, h, c.pitch, bi, c.prevYaw, c.prevPitch);
                                    double dx = trial.x - tx;
                                    double dy = trial.y - ty;
                                    double dz = trial.z - tz;
                                    double off = Math.sqrt(dx * dx + dy * dy + dz * dz);
                                    if (off < bestNoInput) {
                                        bestNoInput = off;
                                    }
                                    if (off < bestOffset) {
                                        bestOffset = off;
                                        bestGroundMatch = trial.onGround == c.onGround;
                                        best.copyFrom(trial);
                                        bestInput.copyFrom(input);
                                        bestVelocity = vi >= 0 ? Math.min(vi, c.velocityCount - 1) : -1;
                                        bestSkipped = false;
                                        bestSpace = cs;
                                        bestGlide = true;
                                        bestBoosts = bi;
                                        if (off < 1.0E-9) {
                                            return off;
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return bestOffset;
    }

    /** Velocity options: none (-1), each event, and all events together when there are several. */
    private static int velocityOptions(PredictionContext c) {
        return c.velocityCount >= 2 ? c.velocityCount + 1 : c.velocityCount;
    }

    private void applyOne(PredictionContext c, int i) {
        if (c.velMode[i] == PredictionContext.VELOCITY_SET) {
            trial.vx = c.velX[i];
            trial.vy = c.velY[i];
            trial.vz = c.velZ[i];
        } else {
            trial.vx += c.velX[i];
            trial.vy += c.velY[i];
            trial.vz += c.velZ[i];
        }
    }

    private void applyVelocity(PredictionContext c, PhysicsParams p, int vi) {
        if (vi == -2) {
            trial.vx = 0.0;
            trial.vz = 0.0;
            trial.vy = -p.gravity * (double) 0.98F;
        } else if (vi >= c.velocityCount) {
            // Several velocity packets processed in the same frame: all of them, in order.
            for (int i = 0; i < c.velocityCount; i++) {
                applyOne(c, i);
            }
        } else if (vi >= 0) {
            applyOne(c, vi);
        }
    }

    /** Walking / falling hypotheses. */
    private double searchNormal(PredictionContext c, boolean twoViews, double tx, double ty, double tz) {

        int views = twoViews ? 2 : 1;
        // velocity options: -2 = rest after skipped ticks, -1 = continuation, i = event i
        int velStart = c.skippedTicksPossible && state.onGround ? -2 : -1;
        for (int view = 0; view < views; view++) {
            CollisionSpace cs = view == 0 ? early : late;
            for (int vi = velStart; vi < velocityOptions(c); vi++) {
                if (vi == -1 && c.velocityMandatory && !relaxVelocity) {
                    continue;
                }
                for (int pv = 0; pv < c.versionCount; pv++) {
                    PhysicsParams p = c.versions[pv];
                    for (int mi = 0; mi < c.modifierCount; mi++) {
                        for (int si = 0; si < (c.sprintUncertain ? 2 : 1); si++) {
                            boolean sprint = si == 0 ? c.sprinting : !c.sprinting;
                            int sneakOptions = (c.shiftUncertain || c.shiftDown != c.shiftPrevious) ? 2 : 1;
                            int slowOptions = crouchMode == CROUCH_NORMAL ? sneakOptions : (crouchMode == CROUCH_FORCED ? 1 : 2);
                            for (int ki = 0; ki < slowOptions; ki++) {
                                // A pose forced to swimming by a low ceiling is not crouching (isCrouching
                                // reads the pose): no sneak slowdown even with shift held; out of water
                                // the crawl slows instead (swimPose), in water nothing does (0.11.0, real
                                // clients wading under a carpet over shallow water).
                                boolean sneakSlow = !crawlNow && !glidePoseSlow
                                        && (crouchMode == CROUCH_FORCED || (ki == 0 ? c.shiftPrevious : !c.shiftPrevious));
                                int hc = sneakSlow ? 1 : 0;
                                int stuckN = relaxStuck ? 1 : stuckCount[hc];
                                for (int ti = 0; ti < stuckN; ti++) {
                                int stuckMode = relaxStuck ? CollisionSpace.STUCK_NONE : stuckModes[hc][ti];
                                for (int hi = 0; hi < sneakOptions; hi++) {
                                    boolean shift = hi == 0 ? c.shiftDown : !c.shiftDown;
                                    int useLo = c.useItemCertain && !relaxUseItem ? 1 : 0;
                                    int useHi = c.useItemPossible || c.useItemCertain ? 1 : 0;
                                    for (int ui = useLo; ui <= useHi; ui++) {
                                        int slowLo = relaxSlowdown ? 0 : c.attackSlowdownMin;
                                        for (int ai = slowLo; ai <= c.attackSlowdownMax; ai++) {
                                            for (int ji = 0; ji < 2; ji++) {
                                                boolean jump = ji == 1;
                                                // In water or lava a held jump swims up in mid-air.
                                                if (jump && !state.onGround && !relaxAirJump && !maybeClimbing(cs) && !wetTick) {
                                                    continue;
                                                }
                                                for (int f = 1; f >= -1; f--) {
                                                    // A swimmer on the ground or sneaking keeps sprinting without forward input.
                                                    if (sprint && f != 1 && !relaxOmni && !wetTick) {
                                                        continue;
                                                    }
                                                    for (int s = 0; s >= -1; s = s == 0 ? 1 : (s == 1 ? -1 : -2)) {
                                                        input.forward = f;
                                                        input.strafe = s;
                                                        input.jump = jump;
                                                        input.sprint = sprint;
                                                        input.sprintModifier = c.modifiers[mi];
                                                        input.sneakSlow = sneakSlow;
                                                        input.shiftDown = shift;
                                                        input.useItem = ui == 1;
                                                        input.attackSlowdowns = ai;
                                                        input.yaw = c.yaw;
                                                        input.pitch = c.pitch;
                                                        input.sprintBase = curSprintBase;
                                                        input.swimPose = state.swimming || crawlNow || glidePoseSlow;
                                                        input.crawl = crawlNow;
                                                        input.riptide = riptideNow;
                                                        setStuck(input, stuckMode, p);
                                                        double off = trial(c, cs, p, vi, sneakSlow, tx, ty, tz);
                                                        if (f == 0 && s == 0 && off < bestNoInput) {
                                                            bestNoInput = off;
                                                        }
                                                        // Equal positions: prefer the ground state the client reports
                                                        // (resting on a pool floor while swimming down, for one).
                                                        boolean groundMatch = trial.onGround == c.onGround;
                                                        boolean better = off < bestOffset - 1.0E-9
                                                                || (off <= bestOffset + 1.0E-9 && (groundMatch && !bestGroundMatch
                                                                || groundMatch == bestGroundMatch && off < bestOffset));
                                                        if (better) {
                                                            bestGroundMatch = groundMatch;
                                                            bestOffset = off;
                                                            best.copyFrom(trial);
                                                            bestInput.copyFrom(input);
                                                            bestVelocity = vi >= 0 ? Math.min(vi, c.velocityCount - 1) : -1;
                                                            bestSkipped = vi == -2;
                                                            bestSpace = cs;
                                                            bestGlide = false;
                                                            bestBoosts = 0;
                                                            if (off < 1.0E-9 && groundMatch && !trackFits && (!c.needNoInputOffset || (f == 0 && s == 0))) {
                                                                return off;
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                }
                            }
                        }
                    }
                }
            }
        }
        return bestOffset;
    }

    private void addStuck(int hc, int mode) {
        if (mode != CollisionSpace.STUCK_NONE) {
            anyStuck = true;
        }
        for (int i = 0; i < stuckCount[hc]; i++) {
            if (stuckModes[hc][i] == mode) {
                return;
            }
        }
        stuckModes[hc][stuckCount[hc]++] = mode;
    }

    private static void setStuck(TickInput in, int mode, PhysicsParams p) {
        switch (mode) {
            case CollisionSpace.STUCK_WEB -> {
                if (p.weaving) {
                    in.stuckX = 0.5;
                    in.stuckY = 0.25;
                    in.stuckZ = 0.5;
                } else {
                    in.stuckX = 0.25;
                    in.stuckY = (double) 0.05F;
                    in.stuckZ = 0.25;
                }
            }
            case CollisionSpace.STUCK_BERRY -> {
                in.stuckX = (double) 0.8F;
                in.stuckY = 0.75;
                in.stuckZ = (double) 0.8F;
            }
            case CollisionSpace.STUCK_POWDER -> {
                in.stuckX = (double) 0.9F;
                in.stuckY = 1.5;
                in.stuckZ = (double) 0.9F;
            }
            default -> {
                in.stuckX = 0.0;
                in.stuckY = 0.0;
                in.stuckZ = 0.0;
            }
        }
    }

    /** {@link #fits} against ordinary blocks only (no scaffolding or powder snow boxes). */
    private boolean fitsIgnoringContext(CollisionSpace cs, double x, double y, double z, double height) {
        double hw = sim.halfWidth();
        return cs.noCollisionIgnoringContext(x - hw + 1.0E-7, y + 1.0E-7, z - hw + 1.0E-7, x + hw - 1.0E-7,
                y + height - 1.0E-7, z + hw - 1.0E-7);
    }

    /** {@code canPlayerFitWithinBlocksAndEntitiesWhen}: no block collision for the pose box (deflated 1e-7). */
    private boolean fits(CollisionSpace cs, double x, double y, double z, double height) {
        double hw = sim.halfWidth();
        return cs.noCollision(x - hw + 1.0E-7, y + 1.0E-7, z - hw + 1.0E-7, x + hw - 1.0E-7, y + height - 1.0E-7, z + hw - 1.0E-7);
    }

    /**
     * {@code TridentItem.releaseUsing} on the client, in {@code handleKeybinds} before the player
     * ticks: the velocity gains the look vector scaled to the spin-attack strength (float math with
     * MathHelper's sine table, normalised by its own length), then a grounded player is moved up
     * 1.1999999 blocks. The rotation is the tick's own: mouse turns happen in render frames, outside
     * the client tick.
     */
    private void riptide(PredictionContext c, PhysicsParams p, CollisionSpace cs, double h) {
        float yaw = c.yaw * Mth.DEG_TO_RAD;
        float pitch = c.pitch * Mth.DEG_TO_RAD;
        float j = -Mth.sin(yaw) * Mth.cos(pitch);
        float k = -Mth.sin(pitch);
        float l = Mth.cos(yaw) * Mth.cos(pitch);
        float m = (float) Math.sqrt(j * j + k * k + l * l);
        float f = c.riptideStrength;
        j *= f / m;
        k *= f / m;
        l *= f / m;
        trial.vx += j;
        trial.vy += k;
        trial.vz += l;
        if (trial.onGround) {
            sim.riptideLift(trial, input, p, cs, h, wetTick);
        }
    }

    private final SimState optionBest = new SimState();

    /**
     * One hypothesis, over the hidden client state that only matters in rare places (0.11.0): the
     * powder-snow freezing modifier the client applied (none, or one from a frozen-ticks value the
     * server sent recently) and, when it changed recently, whether the player wears leather boots.
     */
    private double trial(PredictionContext c, CollisionSpace cs, PhysicsParams p, int vi, boolean crouch,
                         double tx, double ty, double tz) {
        input.powderWalk = c.powderWalk;
        input.frostAdd = 0.0;
        int walkN = c.powderWalkUncertain && (cs.envFlags & BlockTable.POWDER_SNOW) != 0 ? 2 : 1;
        if (c.frostCount == 0 && walkN == 1) {
            return trialOnce(c, cs, p, vi, crouch, tx, ty, tz);
        }
        double bestOff = Double.MAX_VALUE;
        boolean bestWalk = c.powderWalk;
        double bestFrost = 0.0;
        outer:
        for (int w = 0; w < walkN; w++) {
            for (int f = -1; f < c.frostCount; f++) {
                input.powderWalk = w == 0 ? c.powderWalk : !c.powderWalk;
                input.frostAdd = f < 0 ? 0.0 : c.frost[f];
                double off = trialOnce(c, cs, p, vi, crouch, tx, ty, tz);
                if (off < bestOff) {
                    bestOff = off;
                    bestWalk = input.powderWalk;
                    bestFrost = input.frostAdd;
                    optionBest.copyFrom(trial);
                    if (off < 1.0E-9) {
                        break outer;
                    }
                }
            }
        }
        trial.copyFrom(optionBest);
        input.powderWalk = bestWalk;
        input.frostAdd = bestFrost;
        return bestOff;
    }

    private double trialOnce(PredictionContext c, CollisionSpace cs, PhysicsParams p, int vi, boolean crouch,
                             double tx, double ty, double tz) {
        hypotheses++;
        trial.copyFrom(state);
        if (vi == -2) {
            trial.vx = 0.0;
            trial.vz = 0.0;
            trial.vy = -p.gravity * (double) 0.98F;
        } else if (vi >= c.velocityCount) {
            // Several velocity packets processed in the same frame: all of them, in order.
            for (int i = 0; i < c.velocityCount; i++) {
                applyOne(c, i);
            }
        } else if (vi >= 0) {
            applyOne(c, vi);
        }
        trial.vx += pushVX;
        trial.vz += pushVZ;
        double h = heightOverride > 0.0 ? heightOverride : (crouch ? sim.heightCrouching() : sim.heightStanding());
        if (riptideNow) {
            riptide(c, p, cs, h);
        }
        sim.tick(trial, input, p, cs, h);
        double dx = trial.x - tx;
        double dy = trial.y - ty;
        double dz = trial.z - tz;
        double off = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (trackFits && off <= threshold) {
            // Alternatives only from (near-)exact fits: in water many inputs land within the
            // threshold, and their end states filled the list before the real one was reached.
            // At most six per start pose (box height), so a pose that only shows in the next tick
            // (a swimmer's 0.6 box overlaps fewer bubble-column cells than a standing one) is kept.
            int cls = h < 1.0 ? 0 : (h < 1.6 ? 1 : 2);
            if (fitAltCount < MAX_ALTS && off <= ALT_FIT && fitAltClass[cls] < 6) {
                boolean distinct = true;
                for (int ai = 0; ai < fitAltCount && distinct; ai++) {
                    distinct = velocityDiffers(trial, fitAlts[ai]);
                }
                if (distinct) {
                    fitAlts[fitAltCount++].copyFrom(trial);
                    fitAltClass[cls]++;
                }
            }
            if (trial.swimming) {
                fitSwimTrue = true;
            } else {
                fitSwimFalse = true;
            }
            if (trial.eyeWater) {
                fitEyeTrue = true;
            } else {
                fitEyeFalse = true;
            }
        }
        return off;
    }

    private static boolean velocityDiffers(SimState a, SimState b) {
        return Math.abs(a.vx - b.vx) > 1.0E-4 || Math.abs(a.vy - b.vy) > 1.0E-4 || Math.abs(a.vz - b.vz) > 1.0E-4
                || a.onGround != b.onGround;
    }

    /** The collision context of the player at the start of this tick, for pose and wall queries. */
    private void poseContext(PredictionContext c, boolean twoViews) {
        early.context(state.y, c.shiftPrevious, state.fallDistance, c.powderWalk);
        if (twoViews) {
            late.context(state.y, c.shiftPrevious, state.fallDistance, c.powderWalk);
        }
    }

    /** Some block box is close enough to the player for collisions to matter this tick. */
    private boolean collided(PredictionContext c) {
        early.context(state.y, c.shiftDown, state.fallDistance, c.powderWalk);
        // Anything beside or above the player (the floor alone does not count).
        return !early.noCollision(state.x - 0.65, state.y + 0.01, state.z - 0.65, state.x + 0.65, state.y + 1.9, state.z + 0.65);
    }

    private boolean maybeClimbing(CollisionSpace cs) {
        return (cs.envFlags & BlockTable.CLIMBABLE) != 0;
    }

    /**
     * No hypothesis explains the movement: adopt the reported position, and carry the part of the
     * movement the model did not predict into the velocity so the next tick starts from what the
     * client actually did.
     */
    private void commitMismatch(PredictionContext c, CollisionSpace cs) {
        double ex = c.x - best.x;
        double ey = c.y - best.y;
        double ez = c.z - best.z;
        // Velocity after a tick is the (collided) movement times speed factor and friction; reuse the
        // best hypothesis' ratio so the next tick continues from what the client actually did.
        double rx = Math.abs(best.mx) > 1.0E-6 && !best.horizontalCollision ? best.vx / best.mx : (best.onGround ? 0.546 : 0.91);
        double rz = Math.abs(best.mz) > 1.0E-6 && !best.horizontalCollision ? best.vz / best.mz : (best.onGround ? 0.546 : 0.91);
        state.copyFrom(best);
        state.x = c.x;
        state.y = c.y;
        state.z = c.z;
        state.vx += ex * rx;
        state.vy += ey * 0.98;
        state.vz += ez * rz;
        state.onGround = groundAt(cs, c.x, c.y, c.z) && r().actualY <= 1.0E-9;
        if (state.onGround) {
            state.fallDistance = 0.0F;
        }
    }

    /** Adds an unexplained part of the movement to the velocity carried into the next tick. */
    private void carryResidual(double ex, double ey, double ez) {
        double rx = Math.abs(best.mx) > 1.0E-6 && !best.horizontalCollision ? best.vx / best.mx : (best.onGround ? 0.546 : 0.91);
        double rz = Math.abs(best.mz) > 1.0E-6 && !best.horizontalCollision ? best.vz / best.mz : (best.onGround ? 0.546 : 0.91);
        state.vx += ex * rx;
        state.vz += ez * rz;
        state.vy += ey * 0.98;
    }

    private PredictionResult r() {
        return result;
    }

    private boolean groundAt(CollisionSpace cs, double x, double y, double z) {
        double top = cs.groundBelow(x - sim.halfWidth(), z - sim.halfWidth(),
                x + sim.halfWidth(), z + sim.halfWidth(), y, 1.0E-5);
        return !Double.isNaN(top);
    }

    /** Leaves the modelled regime for a tick: follow the client and start a grace period. */
    private void resync(PredictionContext c) {
        if (c.positionChanged) {
            double dx = c.x - state.x;
            double dy = c.y - state.y;
            double dz = c.z - state.z;
            anchor(c, dx, dy, dz);
        }
        grace = GRACE_TICKS;
    }

    private void anchor(PredictionContext c, double vx, double vy, double vz) {
        state.x = c.x;
        state.y = c.y;
        state.z = c.z;
        state.vx = vx;
        state.vy = vy;
        state.vz = vz;
        state.onGround = c.onGround;
        state.hasSupport = false;
        state.supportNoBlocks = false;
        state.fallDistance = 0.0F;
        state.horizontalCollision = false;
        state.verticalCollision = false;
        state.swimUnknown = true;
        state.eyeUnknown = true;
        prevSprintUncertain = true;
        velAlternative = false;
        // Unknown after a re-anchor: a riptide release right after it may be in water.
        prevWet = true;
    }

    private static String environmentName(int env) {
        if ((env & (BlockTable.WATER | BlockTable.LAVA | BlockTable.FLUID)) != 0) {
            return "fluid";
        }
        if ((env & BlockTable.STUCK) != 0) {
            return "cobweb";
        }
        if ((env & BlockTable.POWDER_SNOW) != 0) {
            return "powder-snow";
        }
        if ((env & BlockTable.HONEY) != 0) {
            return "honey";
        }
        if ((env & BlockTable.SCAFFOLDING) != 0) {
            return "scaffolding";
        }
        if ((env & BlockTable.BUBBLE_COLUMN) != 0) {
            return "bubble-column";
        }
        if ((env & BlockTable.DYNAMIC) != 0) {
            return "dynamic-block";
        }
        return "special";
    }
}
