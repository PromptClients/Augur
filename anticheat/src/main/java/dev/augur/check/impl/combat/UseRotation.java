package dev.augur.check.impl.combat;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.util.MathUtil;

/**
 * Item-use rotations (AutoPot, AutoSoup, AutoXP, pearl/wind-charge aim).
 *
 * <p>Since 1.21 USE_ITEM carries the rotation the client used ({@code getYRot()/getXRot()} at use
 * time). A tick's rotation is fixed before its actions run, so it must equal the rotation of the
 * same tick's movement packet bit for bit:</p>
 * <ul>
 *   <li><b>Mismatch</b>: spoofed use rotation (silent rotations that only rewrite the use packet);</li>
 *   <li><b>Snap</b>: the tick's rotation jumps far down (or anywhere) into the use and straight
 *       back on the next tick, the signature of throwing a potion at your feet and restoring the
 *       camera.</li>
 * </ul>
 */
public final class UseRotation extends Check {
    private final double snapDegrees;
    private boolean pendingSnap;
    private long pendingTick;
    private double inPitch;
    private double inYaw;
    private double usePitch;

    private UseRotation(PlayerData data, CheckConfig config, String type) {
        super(data, "UseRotation", type, config, type.equals("Mismatch") ? 2.0 : 3.0, 0.05);
        this.snapDegrees = config.getDouble("snap-degrees", 35.0);
    }

    public static UseRotation mismatch(PlayerData data, CheckConfig config) {
        return new UseRotation(data, config, "Mismatch");
    }

    public static UseRotation snap(PlayerData data, CheckConfig config) {
        return new UseRotation(data, config, "Snap");
    }

    @Override
    public void onUseResolved(Actions.Use u, FlyingContext c) {
        if (data.isExempt() || c.teleport) {
            return;
        }
        if (type().equals("Mismatch")) {
            double dy = Math.abs(MathUtil.wrapDegrees((double) u.yaw - c.yaw));
            double dp = Math.abs((double) u.pitch - c.pitch);
            // After possible idle ticks the use tick kept the previous packet's rotation.
            boolean pre = c.idleGap && Math.abs(MathUtil.wrapDegrees((double) u.yaw - u.preYaw)) <= 1.0E-3
                    && Math.abs((double) u.pitch - u.prePitch) <= 1.0E-3;
            if ((dy > 1.0E-3 || dp > 1.0E-3) && !pre) {
                flag(1.0, json.begin().put("useYaw", u.yaw, 3).put("usePitch", u.pitch, 3)
                        .put("tickYaw", c.yaw, 3).put("tickPitch", c.pitch, 3).end());
            }
            return;
        }
        // Snap: delta into the use tick, checked against the delta out of it on the next packet.
        double din = Math.hypot(MathUtil.wrapDegrees(c.deltaYaw), c.deltaPitch);
        if (c.rotationChanged && din >= snapDegrees) {
            pendingSnap = true;
            pendingTick = c.tick;
            inYaw = MathUtil.wrapDegrees(c.deltaYaw);
            inPitch = c.deltaPitch;
            usePitch = c.pitch;
        }
    }

    @Override
    public void onFlying(FlyingContext c) {
        if (!pendingSnap || !type().equals("Snap")) {
            return;
        }
        // onUseResolved runs before onFlying for the same packet; wait for the following one.
        if (c.tick == pendingTick) {
            return;
        }
        pendingSnap = false;
        if (!c.rotationChanged) {
            return;
        }
        double oy = MathUtil.wrapDegrees(c.deltaYaw);
        double op = c.deltaPitch;
        double out = Math.hypot(oy, op);
        double in = Math.hypot(inYaw, inPitch);
        double cos = (inYaw * oy + inPitch * op) / Math.max(1.0E-9, in * out);
        if (out >= snapDegrees && cos < -0.8 && out / in > 0.5 && out / in < 2.0) {
            flag(usePitch > 60.0 ? 1.0 : 0.75, json.begin().put("in", in, 2).put("out", out, 2)
                    .put("usePitch", usePitch, 2).put("cos", cos, 3).end());
        }
    }
}
