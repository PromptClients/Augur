package dev.augur.sim;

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
    private static final int UNSUPPORTED = BlockTable.FLUID | BlockTable.WATER | BlockTable.LAVA | BlockTable.STUCK
            | BlockTable.POWDER_SNOW | BlockTable.HONEY | BlockTable.SCAFFOLDING | BlockTable.BUBBLE_COLUMN
            | BlockTable.DYNAMIC | BlockTable.SPECIAL_MOVEMENT;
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

    public PredictionEngine(double threshold) {
        this.threshold = threshold;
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
        r.threshold = threshold;
        r.reportedOnGround = c.onGround;
        r.actualX = c.positionChanged ? c.x - state.x : 0.0;
        r.actualY = c.positionChanged ? c.y - state.y : 0.0;
        r.actualZ = c.positionChanged ? c.z - state.z : 0.0;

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
            // The answer to a teleport carries the teleport position and onGround=false; vanilla
            // zeroes velocity on absolute axes.
            anchor(c, 0.0, 0.0, 0.0);
            grace = GRACE_TICKS;
            r.exemptReason = "teleport";
            return r;
        }
        if (c.exempt) {
            resync(c);
            r.exemptReason = c.exemptReason;
            return r;
        }

        // ---- gather the world around the player once for every hypothesis ----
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
        double h = Simulator.HEIGHT_STANDING;
        double grow = maxH + 0.75;
        double minX = state.x - Simulator.HALF_WIDTH - grow;
        double maxX = state.x + Simulator.HALF_WIDTH + grow;
        double minZ = state.z - Simulator.HALF_WIDTH - grow;
        double maxZ = state.z + Simulator.HALF_WIDTH + grow;
        double minY = state.y - Math.max(0.0, -minVy) - 0.8;
        double maxY = state.y + h + Math.max(0.0, maxVy) + 1.2;
        double touch = maxH + 0.4;
        double tMinX = state.x - Simulator.HALF_WIDTH - touch;
        double tMaxX = state.x + Simulator.HALF_WIDTH + touch;
        double tMinZ = state.z - Simulator.HALF_WIDTH - touch;
        double tMaxZ = state.z + Simulator.HALF_WIDTH + touch;
        double tMinY = state.y - Math.max(0.0, -minVy) - 0.1;
        double tMaxY = state.y + h + Math.max(0.0, maxVy) + 0.1;
        early.gather(c.world, c.table, false, minX, minY, minZ, maxX, maxY, maxZ, tMinX, tMinY, tMinZ, tMaxX, tMaxY, tMaxZ);
        boolean twoViews = c.world.uncertainIn((int) Math.floor(minX), (int) Math.floor(minY) - 1, (int) Math.floor(minZ),
                (int) Math.floor(maxX), (int) Math.floor(maxY), (int) Math.floor(maxZ));
        if (twoViews) {
            late.gather(c.world, c.table, true, minX, minY, minZ, maxX, maxY, maxZ, tMinX, tMinY, tMinZ, tMaxX, tMaxY, tMaxZ);
        }

        int env = early.envFlags | (twoViews ? late.envFlags : 0);
        if (early.unloaded || (twoViews && late.unloaded)) {
            resync(c);
            r.exemptReason = "unloaded";
            return r;
        }
        if ((env & UNSUPPORTED) != 0) {
            resync(c);
            r.exemptReason = environmentName(env);
            return r;
        }
        if ((env & BlockTable.CLIMBABLE) != 0 && (env & BlockTable.TRAPDOOR) != 0) {
            resync(c);
            r.exemptReason = "trapdoor-ladder";
            return r;
        }
        for (int i = 0; i < c.versionCount; i++) {
            PhysicsParams p = c.versions[i];
            if (p.scale != 1.0 || p.flying || p.gameMode == 1 || p.gameMode == 3) {
                resync(c);
                r.exemptReason = p.flying ? "flying" : (p.scale != 1.0 ? "scale" : "gamemode");
                return r;
            }
        }

        // ---- strict search, then targeted relaxations ----
        relaxSlowdown = false;
        relaxUseItem = false;
        relaxOmni = false;
        relaxAirJump = false;
        relaxVelocity = false;
        double strict = search(c, twoViews);
        double strictNoInput = bestNoInput;
        boolean usedLegacy = false;
        if (strict > threshold && legacyCollision && (best.horizontalCollision || best.stepped || collided(c))) {
            // The pre-1.21 collision rules are a legitimate alternative; take them if they fit better.
            strictBest.copyFrom(best);
            strictInput.copyFrom(bestInput);
            int v0 = bestVelocity;
            boolean k0 = bestSkipped;
            CollisionSpace s0 = bestSpace;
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
                bestOffset = strict;
            }
        }
        r.pushPossible = c.pushPossible;
        double limit = threshold + (c.pushPossible ? 0.1 : 0.0) + (c.skippedTicksPossible ? 2.0E-4 : 0.0);

        boolean relaxedFits = false;
        if (c.positionChanged && strict > limit) {
            // Keep the strict best as the reported prediction; relaxations only name the cause
            // (and, when one fits, give the exact state to continue from).
            strictBest.copyFrom(best);
            strictInput.copyFrom(bestInput);
            int strictVel = bestVelocity;
            boolean strictSkip = bestSkipped;
            CollisionSpace strictSpace = bestSpace;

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
        r.bounced = best.bounced;
        r.climbing = best.climbing;
        r.stepped = best.stepped;
        r.predictedX = best.x - state.x;
        r.predictedY = best.y - state.y;
        r.predictedZ = best.z - state.z;

        if (!c.positionChanged) {
            // Rotation / ground-only packet: the client moved less than 2e-4 since its last
            // position. Advance velocity with the best hypothesis but keep the known position.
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

        if (bestOffset <= limit) {
            state.copyFrom(best);
            state.x = c.x;
            state.y = c.y;
            state.z = c.z;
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

    /** Best-hypothesis search; fills best/bestInput/bestVelocity and returns the offset. */
    private double search(PredictionContext c, boolean twoViews) {
        bestOffset = Double.MAX_VALUE;
        bestNoInput = Double.MAX_VALUE;
        bestVelocity = -1;
        bestSkipped = false;
        bestSpace = early;
        hypotheses = 0;
        double tx = c.positionChanged ? c.x : state.x;
        double ty = c.positionChanged ? c.y : state.y;
        double tz = c.positionChanged ? c.z : state.z;

        int views = twoViews ? 2 : 1;
        // velocity options: -2 = rest after skipped ticks, -1 = continuation, i = event i
        int velStart = c.skippedTicksPossible && state.onGround ? -2 : -1;
        for (int view = 0; view < views; view++) {
            CollisionSpace cs = view == 0 ? early : late;
            for (int vi = velStart; vi < c.velocityCount; vi++) {
                if (vi == -1 && c.velocityMandatory && !relaxVelocity) {
                    continue;
                }
                for (int pv = 0; pv < c.versionCount; pv++) {
                    PhysicsParams p = c.versions[pv];
                    for (int mi = 0; mi < c.modifierCount; mi++) {
                        for (int si = 0; si < (c.sprintUncertain ? 2 : 1); si++) {
                            boolean sprint = si == 0 ? c.sprinting : !c.sprinting;
                            int sneakOptions = (c.shiftUncertain || c.shiftDown != c.shiftPrevious) ? 2 : 1;
                            for (int ki = 0; ki < sneakOptions; ki++) {
                                boolean sneakSlow = ki == 0 ? c.shiftPrevious : !c.shiftPrevious;
                                for (int hi = 0; hi < sneakOptions; hi++) {
                                    boolean shift = hi == 0 ? c.shiftDown : !c.shiftDown;
                                    int useLo = c.useItemCertain && !relaxUseItem ? 1 : 0;
                                    int useHi = c.useItemPossible || c.useItemCertain ? 1 : 0;
                                    for (int ui = useLo; ui <= useHi; ui++) {
                                        int slowLo = relaxSlowdown ? 0 : c.attackSlowdownMin;
                                        for (int ai = slowLo; ai <= c.attackSlowdownMax; ai++) {
                                            for (int ji = 0; ji < 2; ji++) {
                                                boolean jump = ji == 1;
                                                if (jump && !state.onGround && !relaxAirJump && !maybeClimbing(cs)) {
                                                    continue;
                                                }
                                                for (int f = 1; f >= -1; f--) {
                                                    if (sprint && f != 1 && !relaxOmni) {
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
                                                        double off = trial(c, cs, p, vi, sneakSlow, tx, ty, tz);
                                                        if (f == 0 && s == 0 && off < bestNoInput) {
                                                            bestNoInput = off;
                                                        }
                                                        if (off < bestOffset) {
                                                            bestOffset = off;
                                                            best.copyFrom(trial);
                                                            bestInput.copyFrom(input);
                                                            bestVelocity = vi >= 0 ? vi : -1;
                                                            bestSkipped = vi == -2;
                                                            bestSpace = cs;
                                                            if (off < 1.0E-9 && (!c.needNoInputOffset || (f == 0 && s == 0))) {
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
        return bestOffset;
    }

    private double trial(PredictionContext c, CollisionSpace cs, PhysicsParams p, int vi, boolean crouch,
                         double tx, double ty, double tz) {
        hypotheses++;
        trial.copyFrom(state);
        if (vi == -2) {
            trial.vx = 0.0;
            trial.vz = 0.0;
            trial.vy = -p.gravity * (double) 0.98F;
        } else if (vi >= 0) {
            if (c.velMode[vi] == PredictionContext.VELOCITY_SET) {
                trial.vx = c.velX[vi];
                trial.vy = c.velY[vi];
                trial.vz = c.velZ[vi];
            } else {
                trial.vx += c.velX[vi];
                trial.vy += c.velY[vi];
                trial.vz += c.velZ[vi];
            }
        }
        sim.tick(trial, input, p, cs, crouch ? Simulator.HEIGHT_CROUCHING : Simulator.HEIGHT_STANDING);
        double dx = trial.x - tx;
        double dy = trial.y - ty;
        double dz = trial.z - tz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Some block box is close enough to the player for collisions to matter this tick. */
    private boolean collided(PredictionContext c) {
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

    private PredictionResult r() {
        return result;
    }

    private boolean groundAt(CollisionSpace cs, double x, double y, double z) {
        double top = cs.groundBelow(x - Simulator.HALF_WIDTH, z - Simulator.HALF_WIDTH,
                x + Simulator.HALF_WIDTH, z + Simulator.HALF_WIDTH, y, 1.0E-5);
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
