package dev.augur.check.impl.combat;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.data.TrackedEntity;
import dev.augur.util.AABB;
import dev.augur.util.Vec3;
import dev.augur.world.RayCaster;

/**
 * TriggerBot: attacks fired the instant the crosshair enters the target's hitbox, and never
 * otherwise.
 *
 * <p>Every tick we know the client's exact view ray (tick rotation, eye position) and the hitbox it
 * was rendering (interpolated view), so we know on which tick the crosshair entered the target.
 * Two statistics separate automation from people:</p>
 * <ul>
 *   <li><b>entry latency</b>: ticks from crosshair entry to the first attack of that on-target
 *       episode. Human visuomotor delay is 150-250 ms (3-5 ticks) for deliberate hits; a trigger
 *       fires on tick 0-1;</li>
 *   <li><b>miss rate</b>: swings while the crosshair is off the target. Spam-clicking humans also hit
 *       quickly after entry, but they swing at air constantly; a trigger never does.</li>
 * </ul>
 */
public final class TriggerBot extends Check {
    private static final int WINDOW = 12;

    private final RayCaster ray = new RayCaster();
    private final Vec3 look = new Vec3();
    private final AABB box = new AABB();

    private boolean onTarget;
    private long entryTick = Long.MIN_VALUE / 2;
    private boolean episodeAttacked;
    private final long[] latency = new long[WINDOW];
    private int count;
    private int next;
    private int swingsOff;
    private int swingsOn;

    public TriggerBot(PlayerData data, CheckConfig config) {
        super(data, "TriggerBot", "Latency", config, 1.0, 0.01);
    }

    @Override
    public void onFlying(FlyingContext c) {
        if (data.isExempt() || !c.targetViewKnown || c.teleport) {
            onTarget = false;
            return;
        }
        TrackedEntity t = data.entities.get(c.targetId);
        if (t == null || !t.player || !t.hasView()) {
            onTarget = false;
            return;
        }
        // Crosshair test for this tick: exact rotation, eye at the previous position.
        RayCaster.viewVector((float) c.yaw, (float) c.pitch, look);
        // The hitbox as rendered when this tick's rotation was chosen (before this tick's interpolation).
        box.setEntity(c.targetViewX, c.targetViewY - t.height * 0.5, c.targetViewZ, t.width, t.height);
        double d = ray.intersect(c.lastX, c.lastY + 1.62 * data.eyeScale(), c.lastZ, look.x, look.y, look.z,
                box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
        boolean now = d >= 0.0 && d <= 3.0;

        if (c.swingsThisTick > 0) {
            if (now) {
                swingsOn += c.swingsThisTick;
            } else if (c.attacksThisTick == 0) {
                swingsOff += c.swingsThisTick;
            }
        }
        if (now && !onTarget) {
            entryTick = c.tick;
            episodeAttacked = false;
        }
        if (now && c.attacksThisTick > 0 && !episodeAttacked) {
            episodeAttacked = true;
            // Only episodes that began while the player was not already in a clicking streak count.
            record(c.tick - entryTick);
        }
        onTarget = now;
    }

    private void record(long ticks) {
        latency[next] = ticks;
        next = (next + 1) % WINDOW;
        if (count < WINDOW) {
            count++;
        }
        if (count < WINDOW) {
            return;
        }
        int fast = 0;
        for (int i = 0; i < count; i++) {
            if (latency[i] <= 1) {
                fast++;
            }
        }
        double missRate = swingsOff / (double) Math.max(1, swingsOff + swingsOn);
        if (telemetryEnabled()) {
            telemetry(json.begin().put("fast", fast).put("of", count).put("missRate", missRate, 3).end());
        }
        if (fast >= WINDOW - 1 && missRate < 0.08) {
            flag(1.0, json.begin().put("fast", fast).put("of", count).put("missRate", missRate, 3).end());
            count = 0;
            swingsOff = 0;
            swingsOn = 0;
        }
    }
}
