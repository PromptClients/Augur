package dev.augur.check.impl.aim;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.AttackRecord;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.util.MathUtil;

/**
 * Post-attack snap-back (silent aim).
 *
 * <p>Silent aim sends one rotation packet pointing at the target, attacks, and restores the
 * camera rotation on the very next packet. Around the attack we therefore see a large rotation
 * into the target ({@code in}) immediately followed by a similarly large rotation back
 * ({@code out}). Evidence that it was spoofed rather than a human flick:</p>
 * <p>Two alignments exist: the spoofed rotation is sent in the packet <em>before</em> the attack
 * (and the attack tick's packet restores the camera), or in the attack tick's <em>own</em> packet
 * (restored one packet later). Both are evaluated.</p>
 * <ul>
 *   <li><b>accuracy spike</b>: the attack rotation is much closer to the target than both the
 *       rotation before and the rotation after it;</li>
 *   <li><b>GCD break</b>: the in/out deltas fall off the player's established sensitivity grid.</li>
 * </ul>
 */
public final class AimSnap extends Check {
    private final double minSnap;
    private final double reversalCos;
    private final double ratioMin;
    private final double ratioMax;
    private final double accurateDegrees;
    private final double spikeFactor;

    // Deferred evaluation of the "spoof in the attack tick's own packet" alignment.
    private boolean pending;
    private long pendingTick;
    private double pInYaw;
    private double pInPitch;
    private double pYaw;
    private double pPitch;
    private double pPrevYaw;
    private double pPrevPitch;
    private double pEyeX;
    private double pEyeY;
    private double pEyeZ;
    private double pTx;
    private double pTy;
    private double pTz;
    private boolean pTargetKnown;

    public AimSnap(PlayerData data, CheckConfig config) {
        super(data, "Aim", "Snap", config, 3.0, 0.1);
        this.minSnap = config.getDouble("min-snap", 6.0);
        this.reversalCos = config.getDouble("reversal-cos", -0.7);
        this.ratioMin = config.getDouble("ratio-min", 0.4);
        this.ratioMax = config.getDouble("ratio-max", 2.5);
        this.accurateDegrees = config.getDouble("accurate-degrees", 4.0);
        this.spikeFactor = config.getDouble("spike-factor", 2.5);
    }

    @Override
    public void onAttackResolved(AttackRecord a, FlyingContext c) {
        if (!data.isExempt() && c.rotationChanged && !pending) {
            // Alignment 2: remember this packet; the snap-back would come with the next one.
            pending = true;
            pendingTick = c.tick;
            pInYaw = MathUtil.wrapDegrees(c.deltaYaw);
            pInPitch = c.deltaPitch;
            pYaw = c.yaw;
            pPitch = c.pitch;
            pPrevYaw = c.lastYaw;
            pPrevPitch = c.lastPitch;
            pEyeX = a.x;
            pEyeY = a.y + 1.62 * data.eyeScale();
            pEyeZ = a.z;
            pTargetKnown = a.targetViewKnown;
            pTx = a.targetViewX;
            pTy = a.targetViewY;
            pTz = a.targetViewZ;
        }
        if (data.isExempt() || !a.preHadRotation || !c.rotationChanged) {
            return;
        }
        double inYaw = MathUtil.wrapDegrees(a.preDeltaYaw);
        double inPitch = a.preDeltaPitch;
        double outYaw = MathUtil.wrapDegrees(c.deltaYaw);
        double outPitch = c.deltaPitch;
        double magIn = MathUtil.hypot(inYaw, inPitch);
        double magOut = MathUtil.hypot(outYaw, outPitch);
        if (magIn < minSnap || magOut < minSnap) {
            return;
        }
        double cos = (inYaw * outYaw + inPitch * outPitch) / (magIn * magOut);
        double ratio = magOut / magIn;
        if (cos > reversalCos || ratio < ratioMin || ratio > ratioMax) {
            return;
        }

        double errPrev = Double.NaN;
        double errPre = Double.NaN;
        double errPost = Double.NaN;
        if (a.targetViewKnown) {
            double ex = a.x;
            double ey = a.y + 1.62 * data.eyeScale();
            double ez = a.z;
            double cx = a.targetViewX;
            double cy = a.targetViewY;
            double cz = a.targetViewZ;
            errPrev = MathUtil.angleTo(a.prevYaw, a.prevPitch, ex, ey, ez, cx, cy, cz);
            errPre = MathUtil.angleTo(a.preYaw, a.prePitch, ex, ey, ez, cx, cy, cz);
            errPost = MathUtil.angleTo(c.yaw, c.pitch, ex, ey, ez, cx, cy, cz);
        }
        boolean spike = !Double.isNaN(errPre) && errPre <= accurateDegrees
                && errPre * spikeFactor < Math.min(errPrev, errPost);

        boolean gcdBreak = false;
        if (data.sensitivity.isConfident()) {
            double ai = Math.abs(inPitch);
            double ao = Math.abs(outPitch);
            gcdBreak = (ai >= 0.005 && !data.sensitivity.isOnGrid(ai))
                    || (ao >= 0.005 && !data.sensitivity.isOnGrid(ao));
        }

        if (telemetryEnabled()) {
            telemetry(json.begin()
                    .put("in", magIn, 3).put("out", magOut, 3).put("cos", cos, 3).put("ratio", ratio, 3)
                    .put("errPrev", errPrev, 2).put("errPre", errPre, 2).put("errPost", errPost, 2)
                    .put("spike", spike).put("gcdBreak", gcdBreak)
                    .end());
        }

        if (spike || gcdBreak) {
            flag(spike && gcdBreak ? 1.5 : 1.0, json.begin()
                    .put("in", magIn, 3)
                    .put("out", magOut, 3)
                    .put("cos", cos, 3)
                    .put("errPrev", errPrev, 2)
                    .put("errPre", errPre, 2)
                    .put("errPost", errPost, 2)
                    .put("spike", spike)
                    .put("gcdBreak", gcdBreak)
                    .end());
        }
    }

    @Override
    public void onFlying(FlyingContext c) {
        if (!pending || c.tick == pendingTick) {
            return;
        }
        pending = false;
        if (data.isExempt() || !c.rotationChanged || c.teleport) {
            return;
        }
        double outYaw = MathUtil.wrapDegrees(c.deltaYaw);
        double outPitch = c.deltaPitch;
        double magIn = MathUtil.hypot(pInYaw, pInPitch);
        double magOut = MathUtil.hypot(outYaw, outPitch);
        if (magIn < minSnap || magOut < minSnap) {
            return;
        }
        double cos = (pInYaw * outYaw + pInPitch * outPitch) / (magIn * magOut);
        double ratio = magOut / magIn;
        if (cos > reversalCos || ratio < ratioMin || ratio > ratioMax || !pTargetKnown) {
            return;
        }
        double errPrev = MathUtil.angleTo(pPrevYaw, pPrevPitch, pEyeX, pEyeY, pEyeZ, pTx, pTy, pTz);
        double errAtk = MathUtil.angleTo(pYaw, pPitch, pEyeX, pEyeY, pEyeZ, pTx, pTy, pTz);
        double errPost = MathUtil.angleTo(c.yaw, c.pitch, pEyeX, pEyeY, pEyeZ, pTx, pTy, pTz);
        boolean spike = errAtk <= accurateDegrees && errAtk * spikeFactor < Math.min(errPrev, errPost);
        boolean gcdBreak = false;
        if (data.sensitivity.isConfident()) {
            double ai = Math.abs(pInPitch);
            double ao = Math.abs(outPitch);
            gcdBreak = (ai >= 0.005 && !data.sensitivity.isOnGrid(ai)) || (ao >= 0.005 && !data.sensitivity.isOnGrid(ao));
        }
        if (spike || gcdBreak) {
            flag(spike && gcdBreak ? 1.5 : 1.0, json.begin()
                    .put("alignment", "attack-tick")
                    .put("in", magIn, 3)
                    .put("out", magOut, 3)
                    .put("cos", cos, 3)
                    .put("errPrev", errPrev, 2)
                    .put("errAtk", errAtk, 2)
                    .put("errPost", errPost, 2)
                    .put("spike", spike)
                    .put("gcdBreak", gcdBreak)
                    .end());
        }
    }
}
