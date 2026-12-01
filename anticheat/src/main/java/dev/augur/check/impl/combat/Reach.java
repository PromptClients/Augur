package dev.augur.check.impl.combat;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.AttackRecord;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.util.AABB;
import dev.augur.util.MathUtil;
import dev.augur.util.RayTrace;
import dev.augur.util.Vec3;

/**
 * Latency-compensated reach.
 *
 * <p>When an attack arrives we snapshot the hitboxes the attacker's client could have been looking
 * at: the target's simulated interpolated view under early/late transaction-timing bounds, plus
 * the raw positions it was converging on (see {@code TrackedEntity#buildCandidateBox}). We then cast rays from both possible eye heights
 * along look directions interpolated between the pre-attack and post-attack rotations (vanilla
 * picks with the camera rotation of the render frame, which lies between the two). The shortest
 * ray hit is the reach; if no ray hits, the closest-point distance (a lower bound) is used so
 * mis-aimed hits can never inflate the result.</p>
 */
public final class Reach extends Check {
    private static final double[] EYE_HEIGHTS = {1.62, 1.27};
    private static final int LOOK_SAMPLES = 5;

    private final double maxReach;
    private final double threshold;
    private final double expansion;

    private final AABB box = new AABB();
    private final Vec3 look = new Vec3();

    public Reach(PlayerData data, CheckConfig config) {
        super(data, "Reach", "A", config, 2.0, 0.05);
        this.maxReach = config.getDouble("max-reach", 3.0);
        this.threshold = config.getDouble("threshold", 0.05);
        this.expansion = config.getDouble("hitbox-expansion", 0.0);
    }

    /** Eye heights for the guard: standing, sneaking, and swimming / crawling. */
    private static final double[] GUARD_EYE_HEIGHTS = {1.62, 1.27, 0.4};

    /**
     * Guard "reach" (0.9.0): decided when the attack arrives, before the server processes it. The
     * closest point of the candidate box is a lower bound for any ray hit, taken over every eye
     * position the client could have picked from, so a refused hit is one no view ray could make.
     */
    @Override
    public void onAttack(AttackRecord a) {
        if (a.self || !a.targetKnown || data.isExempt() || !data.guard.enabled(dev.augur.guard.Guard.REACH)) {
            return;
        }
        box.set(a.candidateBox.minX, a.candidateBox.minY, a.candidateBox.minZ,
                a.candidateBox.maxX, a.candidateBox.maxY, a.candidateBox.maxZ);
        if (expansion > 0.0) {
            box.expand(expansion);
        }
        double sc = data.ownScale();
        if (Double.isNaN(sc)) {
            return; // the player's own scale is changing: either eye height is possible
        }
        double closest = Double.MAX_VALUE;
        for (double eye0 : GUARD_EYE_HEIGHTS) {
            double eye = eye0 * sc;
            for (int s = 0; s <= 4; s++) {
                double g = s / 4.0;
                closest = Math.min(closest, RayTrace.distanceToBox(a.px + (a.x - a.px) * g,
                        a.py + (a.y - a.py) * g + eye, a.pz + (a.z - a.pz) * g, box));
            }
        }
        double limit = Math.max(maxReach, data.entityReach()) + data.guard.reachMargin;
        if (closest > limit) {
            data.guard.request(dev.augur.guard.Guard.REACH, json.begin()
                    .put("closest", closest, 4)
                    .put("limit", limit, 3)
                    .put("target", a.targetType == null ? "?" : a.targetType)
                    .end());
        }
    }

    @Override
    public void onAttackResolved(AttackRecord a, FlyingContext c) {
        if (data.isExempt()) {
            return;
        }
        if (!a.targetKnown) {
            return;
        }
        box.set(a.candidateBox.minX, a.candidateBox.minY, a.candidateBox.minZ,
                a.candidateBox.maxX, a.candidateBox.maxY, a.candidateBox.maxZ);
        if (expansion > 0.0) {
            box.expand(expansion);
        }

        double yawSpan = c.rotationChanged ? MathUtil.wrapDegrees(c.yaw - a.preYaw) : 0.0;
        double pitchSpan = c.rotationChanged ? c.pitch - a.prePitch : 0.0;

        double sc = data.ownScale();
        if (Double.isNaN(sc)) {
            return;
        }
        double bestRay = Double.MAX_VALUE;
        double bestClosest = Double.MAX_VALUE;
        // Vanilla picks from getEyePosition(partialTick): somewhere on the segment between the last
        // two tick positions. Walking, that is a few centimetres; a crystal explosion can push the
        // attacker more than a block in one tick (real crystal PvP clients, 0.8.0).
        for (double eye : EYE_HEIGHTS) {
            for (int s = 0; s <= 2; s++) {
                double g = s / 2.0;
                double ex = a.px + (a.x - a.px) * g;
                double ey = a.py + (a.y - a.py) * g + eye * sc;
                double ez = a.pz + (a.z - a.pz) * g;
                bestClosest = Math.min(bestClosest, RayTrace.distanceToBox(ex, ey, ez, box));
                for (int i = 0; i < LOOK_SAMPLES; i++) {
                    double f = i / (double) (LOOK_SAMPLES - 1);
                    MathUtil.lookVector(a.preYaw + yawSpan * f, a.prePitch + pitchSpan * f, look);
                    double d = RayTrace.intersect(ex, ey, ez, look.x, look.y, look.z, box);
                    if (d >= 0.0 && d < bestRay) {
                        bestRay = d;
                    }
                }
            }
        }

        boolean rayHit = bestRay != Double.MAX_VALUE;
        double distance = rayHit ? bestRay : bestClosest;
        double limit = Math.max(maxReach, data.entityReach()) + threshold;
        long ackLag = a.sentSeq - a.ackedSeq;

        if (telemetryEnabled()) {
            telemetry(json.begin()
                    .put("distance", distance, 4)
                    .put("closest", bestClosest, 4)
                    .put("rayHit", rayHit)
                    .put("limit", limit, 3)
                    .put("ackLag", ackLag)
                    .put("idle", a.idleRecently)
                    .put("ping", data.transactionPingMillis(), 1)
                    .put("target", a.targetType == null ? "?" : a.targetType)
                    .end());
        }

        if (distance > limit) {
            // Further beyond the limit is stronger evidence: 3.06 adds ~1.1, 3.15+ adds 2.
            double weight = Math.min(2.0, 1.0 + (distance - limit) * 10.0);
            flag(weight, json.begin()
                    .put("distance", distance, 4)
                    .put("limit", limit, 3)
                    .put("rayHit", rayHit)
                    .put("closest", bestClosest, 4)
                    .put("ackLag", ackLag)
                    .put("target", a.targetType == null ? "?" : a.targetType)
                    .end());
        }
    }
}
