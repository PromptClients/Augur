package dev.augur.check.impl.movement;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.sim.PredictionResult;

/**
 * Movement prediction offset: no legal input, knockback or server-state version explains the
 * position the client reported. Covers speed, fly, step, high jump, strafe, timer-less packet
 * movement exploits, criticals mini-jumps, mace fall-distance spoofing and walking on water (Jesus,
 * kind {@code jesus}: held above a fluid surface the box does not touch) in one model.
 *
 * <p>Ticks whose anomaly a more specific relaxation explains (KeepSprint, NoSlow, OmniSprint,
 * AirJump) are left to those checks so each cheat is named once.</p>
 */
public final class Simulation extends Check {
    private final double strong;
    private final int telemetryEvery;
    private int telemetryCounter;
    private long lastViolationTick = Long.MIN_VALUE / 2;

    public Simulation(PlayerData data, CheckConfig config) {
        super(data, "Simulation", "Offset", config, 3.0, 0.08);
        this.strong = config.getDouble("strong-offset", 0.1);
        this.telemetryEvery = config.getInt("telemetry-every", 20);
        this.trace = config.getBoolean("trace", false);
        if (trace) {
            dev.augur.sim.PredictionEngine.debugFluidCells = true;
        }
    }

    private final boolean trace;

    @Override
    public void onPrediction(PredictionResult r, FlyingContext c) {
        if (trace && telemetryEnabled()) {
            // Every movement packet, exempt ones included, for lining up with a client trace.
            telemetry(details(r, c, r.predicted ? kind(r, c) : "-")
                    .put("tick", c.tick)
                    .put("exempt", r.exemptReason == null ? "" : r.exemptReason)
                    .put("startGround", r.startOnGround)
                    .put("alt", r.startAlternative)
                    .put("x", c.x, 6).put("y", c.y, 6).put("z", c.z, 6)
                    .put("pos", c.positionChanged)
                    .put("tp", c.teleport)
                    .put("cells", r.fluidCells == null ? "" : r.fluidCells)
                    .end());
        }
        if (!r.predicted) {
            if (r.noPositionOffset > r.threshold && !data.isExempt()) {
                // A status / rotation packet in a tick where every legal hypothesis moves.
                double weight = r.noPositionOffset >= strong ? 1.0 : (r.noPositionOffset >= 0.02 ? 0.5 : 0.25);
                lastViolationTick = c.tick;
                data.markUnexplainedMove(r.noPositionOffset);
                flag(weight, json.begin()
                        .put("kind", "no-position")
                        .put("offset", r.noPositionOffset, 5)
                        .put("ox", r.offsetX, 5).put("oy", r.offsetY, 5).put("oz", r.offsetZ, 5)
                        .put("px", r.predictedX, 4).put("py", r.predictedY, 4).put("pz", r.predictedZ, 4)
                        .put("ground", r.reportedOnGround)
                        .put("predGround", r.predictedOnGround)
                        .put("input", r.input.toString())
                        .end());
            }
            return;
        }
        double limit = r.threshold;
        boolean violation = r.offset > limit;
        if (!trace && telemetryEnabled() && (violation || r.offset > 1.0E-4 || ++telemetryCounter >= telemetryEvery)) {
            telemetryCounter = 0;
            telemetry(details(r, c, kind(r, c)).end());
        }
        boolean ignoredVelocity = r.relaxation == PredictionResult.Relaxation.IGNORED_VELOCITY;
        if (!violation || (r.relaxation != PredictionResult.Relaxation.NONE && !ignoredVelocity)) {
            return;
        }
        String kind = ignoredVelocity ? "velocity" : kind(r, c);
        double weight = r.offset >= strong ? 1.0 : (r.offset >= 0.02 ? 0.5 : 0.25);
        boolean climbUp = r.climbing && r.offsetY > 0.0 && "vertical".equals(kind) && r.offset >= 0.02;
        if (c.tick - lastViolationTick <= 3 && r.offset < strong && !climbUp) {
            // Right after an unexplained tick the state was re-anchored from an estimated
            // velocity; small follow-up offsets are weaker evidence. Not rising faster than a
            // climb allows while on a ladder, vines or scaffolding (0.11.0): a fast-climb module
            // cancels the same gravity every tick, and a real Meteor FastClimb stayed below the
            // alert level over six-tick scaffolding climbs.
            weight = Math.min(weight, 0.25);
        }
        lastViolationTick = c.tick;
        data.markUnexplainedMove(r.offset);
        flag(weight, details(r, c, kind).end());
    }

    /** Best-effort description of what the unexplained movement looks like. */
    private static String kind(PredictionResult r, FlyingContext c) {
        double h = Math.hypot(r.offsetX, r.offsetZ);
        double v = Math.abs(r.offsetY);
        if (r.glide) {
            // ElytraFly / ElytraBoost: flight no glide, rocket or knockback explains.
            return r.offsetY > 0.0 && v >= h ? "elytra-up" : "elytra";
        }
        if (r.overFluid && r.offsetY > 0.0 && v >= h * 0.5) {
            // Held up above a water/lava surface the client is not touching: walking on fluid.
            return "jesus";
        }
        if (v >= h) {
            if (r.offsetY > 0.0) {
                if (c.attacksThisTick > 0 && r.actualY < 0.5 && r.predictedOnGround) {
                    return "criticals";
                }
                return r.predictedY <= 0.0 && r.actualY > 0.0 ? "fly-up" : "vertical";
            }
            if (r.actualY < -3.92) {
                return "fast-fall";
            }
            return "vertical-down";
        }
        double actualH = Math.hypot(r.actualX, r.actualZ);
        double predictedH = Math.hypot(r.predictedX, r.predictedZ);
        return actualH > predictedH ? "speed" : "horizontal";
    }

    private dev.augur.util.Json details(PredictionResult r, FlyingContext c, String kind) {
        return json.begin()
                .put("kind", kind)
                .put("offset", r.offset, 5)
                .put("ox", r.offsetX, 5).put("oy", r.offsetY, 5).put("oz", r.offsetZ, 5)
                .put("ax", r.actualX, 4).put("ay", r.actualY, 4).put("az", r.actualZ, 4)
                .put("px", r.predictedX, 4).put("py", r.predictedY, 4).put("pz", r.predictedZ, 4)
                .put("input", r.input.toString())
                .put("ground", r.reportedOnGround)
                .put("predGround", r.predictedOnGround)
                .put("vel", r.velocityUsed)
                .put("velOpts", r.velocityOptions)
                .put("svx", r.startVx, 4).put("svy", r.startVy, 4).put("svz", r.startVz, 4)
                .put("hit", r.attackMin + "-" + r.attackMax)
                .put("sprintUnc", r.sprintUncertain)
                .put("hcoll", r.horizontalCollision)
                .put("step", r.stepped)
                .put("legacy", r.legacyCollision)
                .put("stuck", r.stuck)
                .put("glide", r.glide)
                .put("glideUsed", r.glideUsed)
                .put("boosts", r.boostsUsed)
                .put("overFluid", r.overFluid)
                .put("fluid", r.fluid)
                .put("swim", r.swimming)
                .put("push", r.pushUsed, 4)
                .put("pushNear", r.pushPossible)
                .put("pushers", r.pushers)
                .put("attacks", c.attacksThisTick)
                .put("hyp", r.hypotheses);
    }
}
