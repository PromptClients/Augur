package dev.augur.check.impl.world;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;

/**
 * FastPlace / FastUse: block placements or item uses on every single client tick for a long run.
 *
 * <p>Holding the use key repeats every 4 ticks ({@code rightClickDelay}); only separate clicks can
 * go faster. Human clicking (even regular butterfly clicking near 20 CPS) drifts against the tick
 * clock, so some tick soon gets two clicks or none; exactly one interaction in each of 40
 * consecutive ticks is a zeroed delay (FastPlace / FastExp / FastThrow). Ticks with several
 * interactions end a run. This is a supporting signal: modules set to a 2-tick delay pass.</p>
 *
 * <p>Ticks are counted by movement packets, so a run is only kept while every tick of it sent one
 * (the player moved or turned each tick, with no idle gap): an idle tick would hide inside an
 * interval and make it look shorter.</p>
 */
public final class FastInteract extends Check {
    /** Arrival gap that may hide an idle tick (generous: jitter alone spreads 50 ms ticks a lot). */
    private static final long IDLE_GAP_NANOS = 150_000_000L;
    private final boolean placements;
    private final int minRun;
    private long lastTick = Long.MIN_VALUE / 2;
    private int run;
    private long lastNanos;
    private long gapTick = Long.MIN_VALUE / 2;

    private FastInteract(PlayerData data, CheckConfig config, String name, boolean placements) {
        super(data, name, "Interval", config, 2.0, 0.05);
        this.placements = placements;
        this.minRun = config.getInt("min-run", 40);
    }

    public static FastInteract place(PlayerData data, CheckConfig config) {
        return new FastInteract(data, config, "FastPlace", true);
    }

    public static FastInteract use(PlayerData data, CheckConfig config) {
        return new FastInteract(data, config, "FastUse", false);
    }

    @Override
    public void onPlace(Actions.Place p) {
        if (placements) {
            interact(p.tick);
        }
    }

    @Override
    public void onUseItem(Actions.Use u) {
        if (!placements) {
            interact(u.tick);
        }
    }

    @Override
    public void onFlying(FlyingContext c) {
        if (lastNanos != 0L && c.nanos - lastNanos > IDLE_GAP_NANOS) {
            gapTick = c.tick;
        }
        lastNanos = c.nanos;
        if (!c.positionChanged && !c.rotationChanged) {
            gapTick = c.tick;
        }
    }

    private void interact(long tick) {
        if (tick == lastTick) {
            run = 0;  // several clicks in one tick: human click timing, not a fixed per-tick repeat
            return;
        }
        boolean consecutive = tick - lastTick == 1 && gapTick < lastTick;
        run = consecutive ? run + 1 : 0;
        lastTick = tick;
        if (run >= minRun && !data.isExempt()) {
            flag(1.0, json.begin().put("run", run).put("interval", 1).end());
            run = 0;
        }
    }

    @Override
    public void onReset() {
        run = 0;
    }
}
